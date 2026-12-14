"""Independent REST client. Only --prepare-samples creates business fixtures, never feedback."""
import argparse
import json
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

LAB = Path(__file__).resolve().parents[2] / ".runtime/stage1"
BASE = "http://127.0.0.1:48085/admin-api"
UI = "http://127.0.0.1:5185/admin-api"
ORDER = "/mes/pro/work-order"
PERMISSION = "mes:pro-work-order:query"
FIELDS = ("id", "code", "quantity", "quantityProduced", "unitMeasureName")
TZ = timezone(timedelta(hours=8))
FAN = 972922
PROGRESS = 972915
QC_CODE = "S1-PQC-001"
MISSING = 999999999


def require(ok, message):
    if not ok:
        raise ValueError(message)


class LocalOnly(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise ValueError("Unexpected redirect from test environment")


http = build_opener(ProxyHandler({}), LocalOnly())


def exchange(path, token=None, method="GET", payload=None, base=BASE):
    headers = {"tenant-id": "1", "Accept": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        body = json.dumps(payload).encode()
    try:
        response = http.open(Request(base + path, body, headers, method=method), timeout=35)
    except HTTPError as error:
        response = error
    with response:
        return response.status, json.load(response, parse_float=Decimal)


def call(path, token=None, **kwargs):
    status, envelope = exchange(path, token, **kwargs)
    require(status == 200 and envelope["code"] == 0,
            f"{path}: HTTP {status}, code={envelope.get('code')}, msg={envelope.get('msg')}")
    return envelope["data"]


@contextmanager
def login(user):
    accounts = json.loads((LAB / "accounts.local.json").read_text(encoding="utf-8"))
    token = call("/system/auth/login", method="POST",
                 payload={"username": user, "password": accounts[user]})["accessToken"]
    try:
        info = call("/system/auth/get-permission-info", token)
        require(info["user"]["username"] == user, "Unexpected logged-in user")
        require((PERMISSION in info["permissions"]) == (user == "stage1admin"), "Permission mismatch")
        yield token
    finally:
        call("/system/auth/logout", token, method="POST")


def page(token, path, base=BASE, **params):
    query = urlencode(dict(pageNo=1, pageSize=50, **params))
    result = call(path + "/page?" + query, token, base=base)
    require(len(result["list"]) == result["total"], f"{path}: incomplete fixture page")
    return result["list"]


def pick(data, fields):
    return {key: data[key] for key in fields}


def query(token, order_id, case):
    path = f"{ORDER}/get?id={order_id}"
    status, envelope = exchange(path, token)
    result = pick(envelope, ("code", "msg", "data"))  # explicit null must be present
    if result["data"] is not None:
        result["data"] = pick(result["data"], FIELDS + ("status", "requestDate"))
    expected = 403 if case == "denied" else 0
    require(status == 200 and type(result["code"]) is int and result["code"] == expected,
            f"{case}: HTTP {status}, code={result['code']}")
    require((result["data"] is not None) == (case == "allowed"), f"{case}: unexpected data")
    return {"case": case, "authenticated": True, "hasQueryPermission": case != "denied",
            "request": {"method": "GET", "url": BASE + path, "headers": {
                "tenant-id": "1", "Accept": "application/json", "Authorization": "Bearer <redacted>"}},
            "http": status, "response": result}


def prepare_samples(token):
    """The existing six-unit inspection order is fully pending. Keep it intact."""
    fan = call(f"{ORDER}/get?id={FAN}", token)
    require(fan["code"] == "TST-BROKY-ORDER-A" and fan["status"] == 1
            and fan["productId"] == 972101, "Wrong test baseline")
    qc = [r for r in page(token, ORDER, code=QC_CODE) if r["code"] == QC_CODE]
    if not qc:
        template = call(f"{ORDER}/get?id=972939", token)
        require(template["productId"] == 981023, "Unexpected inspection product")
        created = call(ORDER + "/create", token, method="POST", payload={
            "code": QC_CODE, "name": "工单验收 · 需检验", "type": 1, "orderSourceType": 2,
            "productId": template["productId"], "quantity": "4.000000", "clientId": template["clientId"],
            "requestDate": "2026-12-21T16:00:00"})
        qc = [call(f"{ORDER}/get?id={created}", token)]
    require(len(qc) == 1 and qc[0]["productId"] == 981023 and Decimal(qc[0]["quantity"]) == 4,
            "Unexpected inspection fixture")
    if qc[0]["status"] == 0:
        call(f"{ORDER}/confirm?id={qc[0]['id']}", token, method="PUT")
    for order, station, route, process in ((fan, 972101, 972101, 972101), (qc[0], 980007, 972104, 972112)):
        if not page(token, "/mes/pro/task", workOrderId=order["id"], processId=process):
            call("/mes/pro/task/create", token, method="POST", payload={
                "workOrderId": order["id"], "workstationId": station, "routeId": route, "processId": process,
                "itemId": order["productId"], "quantity": "4.000000",
                "startTime": "2026-12-14T08:00:00", "duration": 1})


def check_task(token, order, process, key, check):
    rows = page(token, "/mes/pro/task", workOrderId=order["id"], processId=process, status=0)
    require(len(rows) == 1, f"Expected one open task for process {process}")
    task_id = rows[0]["id"]
    context = call(f"/mes/pro/workbench/context?taskId={task_id}", token)
    task = context["task"]
    station_id = task["workstationId"]
    station = call(f"/mes/md-workstation/get?id={station_id}", token)
    workshop = call(f"/mes/md-workshop/get?id={station['workshopId']}", token)
    listed = call(f"/mes/pro/workbench/tasks?workstationId={station_id}", token)
    route = call(f"/mes/pro/route-process/get-by-route-and-process?routeId={task['routeId']}"
                 f"&processId={process}", token)
    require(context["approvers"] and order["status"] == 1 and task["workOrderId"] == order["id"] and task["processId"] == process
            and task["workOrderCode"] == order["code"] and task["itemId"] == order["productId"]
            and station["available"] and workshop["status"] == 0 and any(t["id"] == task_id for t in listed)
            and route["keyFlag"] is key and route["checkFlag"] is check and task["checkFlag"] is check,
            f"Task {task_id}: order, workstation, route or inspection mismatch")
    sources = call(f"/mes/pro/feedback/source-options?taskId={task_id}", token)
    available = [pick(row, ("id", "available")) for row in sources["options"] if Decimal(row["available"]) > 0]
    require(sources["firstProcess"] or available, "No upstream report available")
    sop = call(f"/mes/sop/task?taskId={task_id}", token)
    confirmed = {r["stepId"] for r in sop["records"] if r.get("confirmedAt")}
    outstanding = [s["id"] for s in sop["steps"] if s["required"] and s["id"] not in confirmed]
    require(not key or not outstanding, f"Required SOP steps still open on key task {task_id}")
    reports = page(token, "/mes/pro/feedback", workOrderId=order["id"])
    require(not any(r["taskId"] == task_id and r["status"] in (2, 3) for r in reports),
            f"Pending reports for task {task_id}")
    require(Decimal(task["quantity"]) > Decimal(task["producedQuantity"])
            and Decimal(order["quantity"]) > Decimal(order["quantityProduced"]), "No remaining quantity")
    return {"workOrder": pick(order, FIELDS + ("requestDate", "status")),
            "workshop": pick(workshop, ("id", "name")),
            "task": pick(task, ("id", "workstationId", "workstationName", "routeId", "processId", "processName",
                                "quantity", "producedQuantity", "startTime", "checkFlag")),
            "keyFlag": key, "stationAvailable": station["available"], "firstProcess": sources["firstProcess"],
            "availableSources": available, "unconfirmedRequiredSteps": outstanding}


def compare_page(token, detail):
    rows = page(token, ORDER, base=UI, code=detail["code"])
    row, = [r for r in rows if r["id"] == detail["id"]]
    via_proxy = call(f"{ORDER}/get?id={detail['id']}", token, base=UI)
    require(pick(row, FIELDS) == pick(via_proxy, FIELDS) == pick(detail, FIELDS), "Page/detail mismatch")
    return row


def main(prepare):
    with login("stage1admin") as admin, login("stage1guest") as guest:
        if prepare:
            prepare_samples(admin)
        cases = [query(admin, PROGRESS, "allowed"), query(guest, PROGRESS, "denied"),
                 query(admin, MISSING, "missing")]
        detail = cases[0]["response"]["data"]
        require(type(detail["id"]) is int and detail["id"] == PROGRESS and detail["code"] == "TST-MFG-PROGRESS"
                and detail["unitMeasureName"] == "件", "Unexpected production order")
        for field, expected in (("quantity", "30.000000"), ("quantityProduced", "5.000000")):
            require(isinstance(detail[field], str) and detail[field] == expected,
                    f"{field}: expected exact decimal string")
        row = compare_page(admin, detail)
        fan = call(f"{ORDER}/get?id={FAN}", admin)
        require(fan["code"] == "TST-BROKY-ORDER-A" and fan["unitMeasureName"] == "台"
                and Decimal(fan["quantity"]) == 100 and Decimal(fan["quantityProduced"]) == 0, "Unexpected fan order")
        compare_page(admin, fan)
        qc, = [r for r in page(admin, ORDER, code=QC_CODE) if r["code"] == QC_CODE]
        compare_page(admin, call(f"{ORDER}/get?id={qc['id']}", admin))
        require(qc["quantity"] == "4.000000" and qc["quantityProduced"] == "0.000000"
                and qc["unitMeasureName"] == "件", "Unexpected inspection order")
        samples = [check_task(admin, row, 900002, True, False), check_task(admin, qc, 972112, True, True),
                   check_task(admin, fan, 972101, False, False)]
        report = {"checkedAt": datetime.now(TZ).isoformat(timespec="seconds"),
                  "sourceCommit": (LAB / "src.commit").read_text().strip(), "permission": PERMISSION,
                  "cases": cases, "pageViaProxy": pick(row, FIELDS), "samples": samples}
    output = LAB / "verified.json"
    output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: authorized / denied / missing; page, detail and independent client match")
    print(json.dumps(report["pageViaProxy"], ensure_ascii=False))
    print(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--prepare-samples", action="store_true", help="prepare lab work orders and tasks only")
    main(parser.parse_args().prepare_samples)

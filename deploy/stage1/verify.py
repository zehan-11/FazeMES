"""Stage 1 REST checks. Only explicit --prepare-* options write fixtures, never feedback."""
import argparse
import hashlib
import json
import re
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
ISSUE = "/mes/wm/product-issue"
ISSUE_CODE = "S1-ISS-PQC-002"
RECEIPT = "/mes/wm/item-receipt"
RECEIPT_CODE = "S1-RCV-PQC-001"
RAW, PHYSICAL, WIP = 900101, 900001, 900002
PICK_QTY = Decimal("4.000000")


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
    require(context["approvers"] and order["status"] == 1 and task["id"] == task_id
            and task["workOrderId"] == order["id"] and task["processId"] == process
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
    if key:
        saved_task = call(f"/mes/pro/task/get?id={task_id}", token)
        require(Decimal(saved_task["changedQuantity"]) == 0 and Decimal(order["quantityChanged"]) == 0
                and saved_task["quantity"] == task["quantity"]
                and saved_task["producedQuantity"] == task["producedQuantity"],
                f"Task {task_id}: quantity adjustment or inconsistent task snapshot")
    if check:
        require(not reports, "Inspection fixture already used. Do not replenish it automatically.")
    require(Decimal(task["quantity"]) > Decimal(task["producedQuantity"])
            and Decimal(order["quantity"]) > Decimal(order["quantityProduced"]), "No remaining quantity")
    return {"workOrder": pick(order, FIELDS + ("requestDate", "status")),
            "workshop": pick(workshop, ("id", "name")),
            "task": pick(task, ("id", "itemId", "workstationId", "workstationName", "routeId", "processId", "processName",
                                "quantity", "producedQuantity", "startTime", "checkFlag")),
            "keyFlag": key, "stationAvailable": station["available"], "firstProcess": sources["firstProcess"],
            "availableSources": available, "unconfirmedRequiredSteps": outstanding}


def stock_rows(token, item, warehouse, order=None):
    params = {"workOrderId": order} if order is not None else {}
    rows = page(token, "/mes/wm/material-stock", itemId=item, warehouseId=warehouse, **params)
    # In this fixture warehouse, location and area have the same ID. Reject other orders and holds.
    return [r for r in rows if r["itemId"] == item and r["workOrderId"] == order
            and r["warehouseId"] == r["locationId"] == r["areaId"] == warehouse
            and r["frozen"] is False and r["qualityHold"] is False and Decimal(r["quantity"]) > 0]


def total(rows):
    return sum((Decimal(r["quantity"]) for r in rows), Decimal("0.000000"))


def check_inspection(token, product):
    # The pinned product has a dedicated type 5 (finished product) IPQC template.
    base = "/mes/qc/template"
    matches = []
    for template in page(token, base, status=0):
        if template["status"] != 0 or 2 not in template["types"] or 5 not in (template["ipqcTypes"] or []):
            continue
        if any(row["itemId"] == product for row in page(token, base + "/item", templateId=template["id"])):
            matches.append(template["id"])
    require(matches == [986004], f"Expected one type 5 IPQC template for product {product}, got {matches}")
    indicators = page(token, base + "/indicator", templateId=matches[0])
    require([r["indicatorId"] for r in indicators] == [986006], "Unexpected IPQC measurement")
    return {"ipqcType": 5, "templateId": matches[0], "indicatorId": indicators[0]["indicatorId"]}


def kitting(token, order_id):
    analysis = call(f"/mes/pro/kitting/analyze?workOrderId={order_id}", token)
    rows = analysis["materials"]
    require(analysis["workOrderId"] == order_id and len(rows) == 1 and rows[0]["itemId"] == RAW
            and Decimal(rows[0]["requiredQuantity"]) == PICK_QTY, "Unexpected fixture requirements")
    return rows[0]


def receive_blanks(token, existing):
    """Use the batch returned by the receipt line, never the reserved stock's batch."""
    if existing:
        require(len(existing) == 1 and existing[0]["code"] == RECEIPT_CODE and existing[0]["vendorId"] == 900001
                and existing[0]["status"] == 0, "Unexpected test receipt. No duplicate created.")
        receipt = existing[0]["id"]
    else:
        receipt = call(RECEIPT + "/create", token, method="POST", payload={
            "code": RECEIPT_CODE, "name": "工单验收 · 需检毛坯补入", "vendorId": 900001,
            "receiptDate": datetime.now(TZ).strftime("%Y-%m-%dT%H:%M:%S")})
        call(RECEIPT + "-line/create", token, method="POST", payload={
            "receiptId": receipt, "itemId": RAW, "lotNumber": "S1-PQC-LOT-001", "receivedQuantity": str(PICK_QTY)})
    line, = page(token, RECEIPT + "-line", receiptId=receipt)
    require(line["receiptId"] == receipt and line["itemId"] == RAW and Decimal(line["receivedQuantity"]) == PICK_QTY
            and line["batchId"] and not call(f"{RECEIPT}-detail/list-by-line?lineId={line['id']}", token),
            "Unexpected test receipt line")
    require(not any(s["batchId"] == line["batchId"] for s in stock_rows(token, RAW, PHYSICAL)),
            "New receipt must use a separate batch")
    call(f"{RECEIPT}/submit?id={receipt}", token, method="PUT")
    call(RECEIPT + "-detail/create", token, method="POST", payload={
        "receiptId": receipt, "lineId": line["id"], "itemId": RAW, "quantity": str(PICK_QTY),
        "batchId": line["batchId"], "warehouseId": PHYSICAL, "locationId": PHYSICAL, "areaId": PHYSICAL})
    call(f"{RECEIPT}/stock?id={receipt}", token, method="PUT")
    call(f"{RECEIPT}/finish?id={receipt}", token, method="PUT")


def receipt_batch(token):
    receipt, = page(token, RECEIPT, code=RECEIPT_CODE)
    require(receipt["code"] == RECEIPT_CODE and receipt["vendorId"] == 900001 and receipt["status"] == 4,
            "Unexpected test receipt")
    line, = page(token, RECEIPT + "-line", receiptId=receipt["id"])
    require(line["receiptId"] == receipt["id"] and line["itemId"] == RAW and line["batchId"]
            and Decimal(line["receivedQuantity"]) == PICK_QTY, "Unexpected test batch")
    return receipt["id"], line["batchId"]


def active_issues(token, order_id):
    return [r for r in page(token, ISSUE, workOrderId=order_id) if r["status"] != 5]


def issue_raw(token, sample):
    """Prepare only this untouched test order. Never release any other order's reservations."""
    order_id = sample["workOrder"]["id"]
    task = sample["task"]
    require((order_id, sample["workOrder"]["code"], task["id"], task["workstationId"], task["itemId"])
            == (972977, QC_CODE, 76, 980007, 981023), "Not the isolated inspection fixture")
    profile = json.loads((LAB / "application-stage1.yaml").read_text(encoding="utf-8"))
    database = profile["spring"]["datasource"]["dynamic"]["datasource"]["master"]
    require(profile["server"]["address"] == "127.0.0.1" and profile["server"]["port"] == 48085
            and database["url"].split("?")[0] == "jdbc:mysql://127.0.0.1:3325/fazemes_stage1",
            "Wrong lab profile. Refusing material changes.")
    snapshot = LAB / "baseline.sql"
    with snapshot.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    require(digest == (LAB / "baseline.sql.sha256").read_text().strip().lower(), "Damaged lab baseline")
    require(not active_issues(token, order_id) and not page(token, ISSUE, code=ISSUE_CODE),
            "Existing or interrupted issue. Inspect before proceeding. No duplicate created.")
    require(not page(token, "/mes/wm/material-stock", itemId=RAW, warehouseId=WIP, workOrderId=order_id),
            "Unexpected line stock. Do not add material twice.")
    before = kitting(token, order_id)
    require(Decimal(before["issuedQuantity"]) == 0 and Decimal(before["reservedQuantity"]) == 0,
            "Inspection fixture already issued or reserved")
    receipts = page(token, RECEIPT, code=RECEIPT_CODE)
    if not receipts or receipts[0]["status"] != 4:
        require(Decimal(before["shortageQuantity"]) == PICK_QTY and Decimal(before["availableQuantity"]) == 0,
                "Expected all original stock to be reserved. Refusing an unnecessary receipt.")
        receive_blanks(token, receipts)
    _, batch_id = receipt_batch(token)
    ready = kitting(token, order_id)
    require(Decimal(ready["availableQuantity"]) == PICK_QTY
            and ready["otherReservedQuantity"] == before["otherReservedQuantity"], "Not enough unreserved blanks")
    stock, = [s for s in stock_rows(token, RAW, PHYSICAL) if s["batchId"] == batch_id]
    require(Decimal(stock["quantity"]) == PICK_QTY and stock["vendorId"] == 900001, "Unexpected lot balance")
    issue_id = pick_blanks(token, order_id, task["workstationId"], stock)
    call(f"{ISSUE}/finish?id={issue_id}", token, method="PUT")
    after = kitting(token, order_id)
    require(Decimal(ready["physicalQuantity"]) - Decimal(after["physicalQuantity"]) == PICK_QTY
            and after["otherReservedQuantity"] == before["otherReservedQuantity"], "Physical stock delta mismatch")
    print(f"{ISSUE_CODE}: unreserved {ready['availableQuantity']} -> {after['availableQuantity']}")


def pick_blanks(token, order_id, station, stock):
    issue_id = call(ISSUE + "/create", token, method="POST", payload={
        "code": ISSUE_CODE, "name": "工单验收 · 需检工序备料", "workOrderId": order_id,
        "workstationId": station, "requiredTime": datetime.now(TZ).strftime("%Y-%m-%dT%H:%M:%S")})
    line_id = call(ISSUE + "-line/create", token, method="POST", payload={
        "issueId": issue_id, "itemId": RAW, "quantity": str(PICK_QTY)})
    call(f"{ISSUE}/submit?id={issue_id}", token, method="PUT")
    call(ISSUE + "-detail/create", token, method="POST", payload={
        "issueId": issue_id, "lineId": line_id, "itemId": RAW, "materialStockId": stock["id"],
        "quantity": str(PICK_QTY), **pick(stock, ("batchId", "batchCode", "warehouseId", "locationId", "areaId"))})
    call(f"{ISSUE}/stock?id={issue_id}", token, method="PUT")
    return issue_id


def check_materials(token, sample, prepare=False):
    order, task = sample["workOrder"], sample["task"]
    qc = task["checkFlag"]
    item, per_unit = (RAW, 1) if qc else (900102, 4)
    bom = call("/mes/pro/route-product-bom/list?" + urlencode({
        "routeId": task["routeId"], "processId": task["processId"], "productId": task["itemId"]}), token)
    require(len(bom) == 1 and bom[0]["itemId"] == item and Decimal(bom[0]["quantity"]) == per_unit,
            f"Task {task['id']}: unexpected process BOM")
    remaining = min(Decimal(order["quantity"]) - Decimal(order["quantityProduced"]),
                    Decimal(task["quantity"]) - Decimal(task["producedQuantity"]))
    result = {"itemId": item, "perUnit": bom[0]["quantity"], "remaining": str(remaining)}
    if qc:
        require(sample["firstProcess"] and remaining == PICK_QTY, "Unexpected inspection capacity")
        result.update(check_inspection(token, task["itemId"]))
    else:
        sources = sample["availableSources"]
        require(remaining == 25 and not sample["firstProcess"] and len(sources) == 1 and sources[0]["id"] == 29
                and Decimal(sources[0]["available"]) == 5, "Expected five units from source 29")
        remaining = min(remaining, Decimal(sources[0]["available"]))
    rows = stock_rows(token, item, WIP, order["id"])
    if qc and not rows and prepare:
        issue_raw(token, sample)
        rows = stock_rows(token, item, WIP, order["id"])
    stock = total(rows)
    hint = " For a fresh inspection fixture run --prepare-materials." if qc else ""
    require(stock >= remaining * per_unit,
            f"Task {task['id']}: usable WIP {stock}, need {remaining * per_unit} of {item}.{hint}")
    if qc:
        issues = active_issues(token, order["id"])
        receipt_id, batch_id = receipt_batch(token)
        balance = kitting(token, order["id"])
        require(len(rows) == 1 and rows[0]["batchId"] == batch_id
                and Decimal(balance["issuedQuantity"]) == PICK_QTY and Decimal(balance["shortageQuantity"]) == 0,
                "Batch or issued quantity mismatch")
        require(stock == PICK_QTY and len(issues) == 1 and issues[0]["code"] == ISSUE_CODE
                and issues[0]["status"] == 4 and issues[0]["workstationId"] == task["workstationId"],
                "Unexpected inspection stock or issue")
        result.update(issueId=issues[0]["id"], issueCode=ISSUE_CODE, receiptId=receipt_id, batchId=batch_id,
                      receiptCode=RECEIPT_CODE, otherReservedQuantity=balance["otherReservedQuantity"])
    result.update(usableWip=str(stock), maxSampleQuantity=str(remaining))
    return result


def compare_page(token, detail):
    rows = page(token, ORDER, base=UI, code=detail["code"])
    row, = [r for r in rows if r["id"] == detail["id"]]
    via_proxy = call(f"{ORDER}/get?id={detail['id']}", token, base=UI)
    require(pick(row, FIELDS) == pick(via_proxy, FIELDS) == pick(detail, FIELDS), "Page/detail mismatch")
    return row


def check_samples(admin, row, args):
    require(row["quantityProduced"] == "5.000000", "Baseline changed. For a live comparison use --query-only.")
    fan = call(f"{ORDER}/get?id={FAN}", admin)
    require(fan["code"] == "TST-BROKY-ORDER-A" and fan["unitMeasureName"] == "台"
            and Decimal(fan["quantity"]) == 100 and Decimal(fan["quantityProduced"]) == 0, "Unexpected fan order")
    compare_page(admin, fan)
    qc, = [r for r in page(admin, ORDER, code=QC_CODE) if r["code"] == QC_CODE]
    compare_page(admin, call(f"{ORDER}/get?id={qc['id']}", admin))
    require(qc["quantity"] == "4.000000" and qc["quantityProduced"] == "0.000000"
            and qc["unitMeasureName"] == "件", "Unexpected inspection order")
    direct = check_task(admin, row, 900002, True, False)
    inspection = check_task(admin, qc, 972112, True, True)
    fan_sample = check_task(admin, fan, 972101, False, False)
    if not args.prepare_samples:  # First setup must allow saving the pre-issue baseline.
        direct["materials"] = check_materials(admin, direct)
        inspection["materials"] = check_materials(admin, inspection, args.prepare_materials)
    return [direct, inspection, fan_sample]


def main(args):
    with login("stage1admin") as admin, login("stage1guest") as guest:
        if args.prepare_samples:
            prepare_samples(admin)
        cases = [query(admin, PROGRESS, "allowed"), query(guest, PROGRESS, "denied"),
                 query(admin, MISSING, "missing")]
        detail = cases[0]["response"]["data"]
        require(type(detail["id"]) is int and detail["id"] == PROGRESS and detail["code"] == "TST-MFG-PROGRESS"
                and detail["unitMeasureName"] == "件", "Unexpected production order")
        require(detail["quantity"] == "30.000000" and isinstance(detail["quantityProduced"], str)
                and re.fullmatch(r"[0-9]+\.[0-9]{6}", detail["quantityProduced"]), "Expected exact decimal strings")
        row = compare_page(admin, detail)
        samples = [] if args.query_only else check_samples(admin, row, args)
        report = {"checkedAt": datetime.now(TZ).isoformat(timespec="seconds"),
                  "sourceCommit": (LAB / "src.commit").read_text().strip(), "permission": PERMISSION,
                  "cases": cases, "pageViaProxy": pick(row, FIELDS), "samples": samples}
    output = LAB / ("query.json" if args.query_only else "verified.json")
    if args.prepare_samples:
        output = LAB / "prepared.json"
    output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("PASS: authorized / denied / missing; page, detail and independent client match")
    print(json.dumps(report["pageViaProxy"], ensure_ascii=False))
    if args.prepare_samples:
        print("Orders and tasks only. Save the baseline before running --prepare-materials.")
    elif samples:
        for sample in samples[:2]:
            print(f"Task {sample['task']['id']}: {sample['materials']}")
        print(f"Fan for query only. Outstanding SOP: {samples[2]['unconfirmedRequiredSteps']}")
    print(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--query-only", action="store_true", help="compare live REST and page without production checks")
    mode.add_argument("--prepare-samples", action="store_true", help="prepare lab work orders and tasks only")
    mode.add_argument("--prepare-materials", action="store_true", help="receive and issue four test blanks once")
    try:
        main(parser.parse_args())
    except ValueError as error:
        raise SystemExit(f"FAIL: {error}") from error

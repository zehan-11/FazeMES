"""Offline acceptance client. Creates and revokes only short-lived lab login sessions."""
import json
from contextlib import contextmanager
from datetime import datetime, timezone
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

from prepare import LAB, TENANT, USERS, check_instance, sql

API = "http://127.0.0.1:48086/admin-api"
PROXY = "http://127.0.0.1:5186/admin-api"
ENTRY = "/infra/ops/bootstrap"
MONITOR = "infra:ops:monitor"
ALL = {f"infra:ops:{name}" for name in ("monitor", "log", "performance", "alert", "rule", "agent", "report")}
TABLES = {"infra_ops_" + name for name in ("metric_snapshot", "database_snapshot", "service", "service_check",
                                         "api_statistics", "alert_rule", "alert_checkpoint", "alert_event", "diagnosis", "report")}


def expect(ok, message):
    if not ok:
        raise RuntimeError(message)


class StayLocal(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise RuntimeError("Unexpected redirect from local application")


http = build_opener(ProxyHandler({}), StayLocal())


def request(path, token=None, payload=None, base=API, expected=0):
    headers = {"tenant-id": "1", "Accept": "application/json", "Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    body = json.dumps(payload).encode() if payload is not None else None
    try:
        response = http.open(Request(base + path, body, headers), timeout=45)
    except HTTPError as e:
        response = e
    with response:
        envelope = json.load(response)
        code = envelope.get("code")
        expect(response.status in {200, expected} and code == expected,
               f"{path}: HTTP {response.status}, expected code {expected}, got {code}")
        if expected:
            expect(envelope.get("data") is None, "Denied response leaked data")
        return envelope.get("data")


@contextmanager
def login(user):
    accounts = json.loads((LAB / "accounts.local.json").read_text(encoding="ascii"))
    token = request("/system/auth/login", payload={"username": user, "password": accounts[user]})["accessToken"]
    try:
        yield token
    finally:
        request("/system/auth/logout", token, payload={})


def menu_paths(menus, base=""):
    for menu in menus or []:
        path = menu["path"]
        path = path if path.startswith("/") else f"{base}/{path}"
        if menu.get("visible", True):
            yield path
            yield from menu_paths(menu.get("children"), path)


def verify():
    check_instance()
    # Use one JSON value per query. Do not infer records from platform-specific output line endings.
    table_names = json.loads(sql("SELECT COALESCE(JSON_ARRAYAGG(table_name), JSON_ARRAY()) "
                                 "FROM information_schema.tables WHERE table_schema=DATABASE() "
                                 "AND table_type='BASE TABLE' AND LEFT(table_name,10)='infra_ops_'"))
    expect(sorted(TABLES) == sorted(table_names), f"Operations table mismatch: {sorted(table_names)}")
    recorded = json.loads(sql("SELECT COALESCE(JSON_ARRAYAGG(permission), JSON_ARRAY()) "
                              "FROM system_menu WHERE deleted=0 AND status=0 AND permission LIKE 'infra:ops:%'"))
    expect(sorted(recorded) == sorted(ALL), "Incorrect or duplicate operations permissions")
    grants = json.loads(sql("SELECT COALESCE(JSON_ARRAYAGG(menu_id), JSON_ARRAY()) FROM system_role_menu "
                            "WHERE tenant_id=1 AND role_id=2 AND deleted=0"))
    expect(sorted(grants) == [2, 981600], "Unexpected observer grants")
    results = {"time": datetime.now(timezone.utc).isoformat(), "tables": len(table_names), "accounts": []}
    for base in (API, PROXY):
        tenant = request("/system/tenant/get-by-website?website=127.0.0.1:5186", base=base)
        expect(tenant["name"] == TENANT and tenant["id"] == 1, "Wrong tenant or proxy")
        request(ENTRY, base=base, expected=401)
    results["unauthenticated"] = 401
    print("PASS isolated database, menu registration, tenant and anonymous denial")
    for user, allowed in zip(USERS, (ALL, {MONITOR}, set()), strict=True):
        with login(user) as token:
            info = request("/system/auth/get-permission-info", token)
            expect(info["user"]["username"] == user, f"{user}: login mismatch")
            permissions = {key for key in info.get("permissions") or [] if key and key.startswith("infra:ops:")}
            expect(permissions == allowed, f"{user}: role permissions mismatch")
            visible = ENTRY.rsplit("/", 1)[0] in menu_paths(info.get("menus"))
            expect(visible == bool(allowed), f"{user}: menu visibility mismatch")
            for base in (API, PROXY):
                data = request(ENTRY, token, base=base, expected=0 if allowed else 403)
                if allowed:
                    expect(set(data) == {"instanceId", "checkedAt", "databaseAvailable", "redisAvailable",
                                         "readyTables", "expectedTables", "permissions"}, "Unexpected response fields")
                    expect(data["instanceId"] == "ops-local-01" and data["databaseAvailable"] and data["redisAvailable"]
                           and data["readyTables"] == data["expectedTables"] == len(TABLES) and int(data["checkedAt"]) > 0,
                           f"{user}: dependency checks failed")
                    expect(set(data["permissions"]) == allowed, f"{user}: incorrect permission disclosure")
            if user == "opsadmin":
                page = request("/mes/pro/work-order/page?pageNo=1&pageSize=10", token, base=PROXY)
                expect(isinstance(page["list"], list) and page["total"] >= 0, "Work-order query failed")
                results["workOrderPage"] = "ok"
            else:
                request("/infra/monitor/server", token, expected=403)
            results["accounts"].append({"user": user, "menu": visible, "permissionCount": len(allowed),
                                        "directAndProxyCode": 0 if allowed else 403})
            print(f"PASS {user}: menu={visible} permissions={len(allowed)} code={0 if allowed else 403}")
    (LAB / "verified.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
    print("PASS ops stage 1. Sanitized results in .runtime/ops/verified.json")


if __name__ == "__main__":
    verify()

"""Real HTTP, access-log, permission and database checks for the operations performance page."""
import json
import time
from urllib.parse import urlencode

from benchmark import PERF
from performance_data import DASH, verify_business
from verify import PROXY, USERS, LAB, check_instance, expect, login, request, sql
from verify_logs import history

ROUTE = "/admin-api/mes/dashboard/production"
HISTORY = "/admin-api/infra/ops/history"
SEARCH = "/admin-api/infra/ops/logs/search"


def endpoint(token, route, method="GET", window="15m"):
    return request(PERF + "?" + urlencode({"range": window, "method": method, "route": route}), token)


def stored():
    return int(sql("SELECT COALESCE(SUM(requests),0) FROM infra_ops_api_statistics WHERE tenant_id=1 "
                   "AND instance_id='ops-local-01' AND method='GET' AND route='" + ROUTE + "'"))


def verify():
    check_instance()
    request(PERF, base=PROXY, expected=401)
    request(PERF, expected=401)
    for user in USERS[1:]:
        with login(user) as token:
            request(PERF, token, expected=403)
            request(PERF, token, base=PROXY, expected=403)
    print("PASS authenticated monitor + performance permission, anonymous and proxy denials")
    with login(USERS[0]) as token:
        for suffix in ["?range=all", "?method=GET", "?route=bad", "?route=" + "x" * 241 + "&method=GET"]:
            request(PERF + suffix, token, expected=400)
        view = request(PERF, token, base=PROXY)
        expect(view["instance"] == "ops-local-01" and not view["delayed"] and not view["dropped"], "Writer health")
        for window, points in (("15m", 15), ("1h", 60), ("6h", 360)):
            overview = request(PERF + "?range=" + window, token)
            expect(len(overview["trend"]) == points and overview["resources"], "Missing time series")
            expect(all(overview["from"] <= row["at"] <= overview["to"] for row in overview["resources"]),
                   "Resource timestamps outside the selected range")
            print("PASS", window, "minutes", points, "resource minutes", len(overview["resources"]))
        # Avoid removing an old minute between the before and after reads.
        if time.time() % 60 > 51:
            time.sleep(61 - time.time() % 60)
        before = endpoint(token, HISTORY)["summary"]
        history(token, "stage-four-check", "unsupported", 400)
        history(token, "stage-four-check", "cpu", 0)
        after = endpoint(token, HISTORY)["summary"]
        expect(after["requests"] == before["requests"] + 2 and
               after["businessErrors"] == before["businessErrors"] + 1 and
               after["systemErrors"] == before["systemErrors"], "HTTP 200 business result classification")
        previous = endpoint(token, SEARCH, "POST")["summary"]["denied"]
        request("/infra/ops/logs/search", payload={}, expected=401)
        with login(USERS[1]) as viewer:
            request("/infra/ops/logs/search", viewer, {}, expected=403)
        expect(endpoint(token, SEARCH, "POST")["summary"]["denied"] == previous + 2, "Denial classification")
        print("PASS HTTP 200 business failure, success, 401 and 403 counters")
        count = stored()
        controls = verify_business(token, request)
        request(DASH, token)
        for _ in range(16):
            if stored() >= count + 4:
                break
            time.sleep(1)
        expect(stored() >= count + 4, "Dashboard samples not persisted")
        detail = endpoint(token, ROUTE)
        stats = detail["summary"]
        trend = [p["stats"] for p in detail["trend"] if p.get("stats")]
        expect(sum(row["requests"] for row in trend) == stats["requests"], "Window totals disagree")
        expect(stats["sqlCount"] > 0 and stats["sqlMs"] > 0 and
               stats["p50"] <= stats["p95"] <= stats["p99"] <= stats["maxMs"], "SQL or quantiles")
        expect(abs(stats["qps"] * (detail["to"] - detail["from"]) / 1000 - stats["requests"]) < .01, "QPS")
        expect(abs(stats["errorRate"] - 100 * (stats["systemErrors"] + stats["businessErrors"] +
                                              stats["denied"]) / stats["requests"]) < .0001, "Error rate")
        order = [e["stats"]["p95"] for e in detail["ranking"]]
        expect(order == sorted(order, reverse=True), "Ranking order")
        trace = stats["worstTrace"]
        result = request("/infra/ops/logs/search", token, {"traceId": trace, "category": "access"})
        expect(any(r["entry"]["durationMs"] == stats["maxMs"] and r["entry"]["sqlCount"] > 0
                   for r in result["rows"]), "Slowest request log mismatch")
        expect(token not in json.dumps(detail) and "SELECT " not in json.dumps(detail), "Sensitive fields")
        report = {"legacy": detail["legacyDashboard"], "controls": controls, "stored": stored(),
                  "dashboard": stats, "resourceMinutes": len(detail["resources"])}
        (LAB / "performance-verified.json").write_text(json.dumps(report, indent=2), encoding="ascii")
        print("PASS ranking, SQL, latency, QPS, resource series, persistence, log correlation and business controls",
              "legacy" if report["legacy"] else "optimized", "stored", report["stored"])


if __name__ == "__main__":
    verify()

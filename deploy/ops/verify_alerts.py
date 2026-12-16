"""Live checks in the isolated lab. Never issue remote commands or write artificial metric rows."""
import argparse
import subprocess
import time
from datetime import datetime
from pathlib import Path

from probe import INSTANCE, measure, mysql, query
from verify import API, PROXY, USERS, check_instance, expect, login, request

BASE = "/infra/ops/alerts"
DEMO = "demoRedis"
ROUTE = "GET /admin-api/infra/ops/history"


def wait_for(read, seconds=50):
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        data = read()
        if data:
            return data
        time.sleep(1)
    raise RuntimeError("No matching incident transition before timeout")


def detail(token, event_id):
    return request(f"{BASE}/detail?id={event_id}", token)["event"]


def matching(token, metric, subject, history=False):
    page = request(BASE + ("?history=true" if history else ""), token)
    return [row for row in page["items"]
            if row["evidence"]["metric"] == metric and row["evidence"]["subject"] == subject]


def trace(token, event, actions):
    def search():
        page = request("/infra/ops/logs/search", token, {"category": "alert", "source": "all",
                       "traceId": event["evidence"]["traceId"], "pageSize": 100})
        rows = [hit["entry"] for hit in page["rows"]]
        return rows if actions.issubset({row["message"] for row in rows}) else None

    rows = wait_for(search, 20)
    expect(sum(row["message"] == "告警触发" for row in rows) == 1, "Repeated notification")
    expect(all(row["traceId"] == event["evidence"]["traceId"] for row in rows), "Wrong alert trace")
    return len(rows)


def permissions():
    checks = [(BASE, None), (BASE + "/detail?id=1", None), (BASE + "/acknowledge?id=0", {}),
              (BASE + "/rules", None), (BASE + "/rules?id=0", {})]
    for base in (API, PROXY):
        for path, data in checks:
            request(path, payload=data, base=base, expected=401)
    for user in USERS[1:]:
        with login(user) as token:
            for base in (API, PROXY):
                for path, data in checks:
                    request(path, token, data, base=base, expected=403)
    with login(USERS[0]) as token:
        live = request(BASE, token)
        expect(live["instance"] == INSTANCE and 0 <= live["now"] - live["evaluatedAt"] < 15000, "Stale evaluator")
        rules = request(BASE + "/rules", token, base=PROXY)
        expect({r["metric"] for r in rules} == {"cpu", "memory", "heap", "disk", "poolUsage", "gcRatio",
                "deadlocked", "service", "p95", "errorRate"} and len(rules) == 10, "Incorrect rule set")
        request(BASE + "?page=0", token, expected=400)
        request(BASE + "/detail?id=0", token, expected=400)
        request(BASE + "/acknowledge?id=0", token, {}, expected=400)
        request(BASE + "/rules?id=0", token, rules[0]["policy"], expected=400)
        request(BASE + "/rules?id=" + str(rules[0]["id"]), token,
                rules[0]["policy"] | {"recoveries": 1}, expected=400)
        for event in live["items"]:
            expect(event["recoveredAt"] is None, "Recovered event in active list")
            request(BASE + "/rules?id=" + str(event["ruleId"]), token, event["evidence"]["policy"], expected=400)
            if event["evidence"]["metric"] == "disk":
                first = event["evidence"]["trigger"]
                expect(first["value"] > event["evidence"]["policy"]["threshold"], "Disk below threshold")
                print("PASS disk alert", event["id"], round(first["value"], 2), "percent")
        print("PASS 10 rules, role boundaries, scoped details, policy validation and active-event protection")


def next_minute():
    time.sleep(60 - time.time() % 60 + 1)


def test_api():
    with login(USERS[0]) as token:
        expect(not matching(token, "errorRate", ROUTE), "First restore previous API incident")
        policy = next(r["policy"] for r in request(BASE + "/rules", token) if r["metric"] == "errorRate")
        expect(policy == dict(threshold=5, seconds=0, minimum=20, failures=1, recoveries=2), "Expected lab defaults")
        if time.time() % 60 > 43:
            next_minute()
        start = int(time.time() // 60) * 60000
        for _ in range(24):
            request("/infra/ops/history?metric=unsupported&range=15m", token, expected=400)
        print("Sent 24 invalid metric requests", datetime.now().isoformat(timespec="seconds"), flush=True)
        for i in range(2):
            next_minute()
            for _ in range(24):
                request("/infra/ops/history?metric=cpu&range=15m", token)
            print("Sent 24 healthy requests for minute", i + 1, flush=True)
        rows = wait_for(lambda: [r for r in matching(token, "errorRate", ROUTE, True)
                                 if r["startedAt"] == start + 60000], 100)
        expect(len(rows) == 1, "Wrong error-rate event count")
        event = rows[0]
        evidence = event["evidence"]
        trigger = evidence["trigger"]
        expect(trigger["errors"] >= 24 and trigger["value"] > 5 and trigger["requestTrace"]
               and abs(trigger["value"] - trigger["errors"] * 100 / trigger["requests"]) < 0.001,
               "Incorrect observed minute or trace")
        expect(evidence["healthy"] == 2 and evidence["latest"]["value"] <= 5
               and event["recoveredAt"] == start + 180000, "Incorrect API recovery window")
        trace(token, event, {"告警触发", "恢复观察", "告警恢复"})
        print("PASS API minute", event["id"], trigger["errors"], "/", trigger["requests"],
              "errors, recovered after 2 valid minutes", event["recoveredAt"])


def check_recovery():
    # Negative permission and validation tests can legitimately trip these read-only routes.
    # Only replay known, local reads. Never turn a stored request path into an executable command.
    with login(USERS[0]) as token:
        rows = request(BASE, token)["items"]
        paths = {
            ROUTE: ("/infra/ops/history?metric=cpu&range=15m", None),
            "POST /admin-api/infra/ops/logs/search": ("/infra/ops/logs/search", {"category": "alert", "source": "active"}),
            "GET /admin-api/infra/ops/alerts/detail": (BASE + "/detail?id=", None),
        }
        events = [r for r in rows if r["evidence"]["metric"] == "errorRate" and r["evidence"]["subject"] in paths]
        if not events:
            print("No current read-only test route needs verification")
            return
        for r in events:
            p = r["evidence"]["policy"]
            expect(p["minimum"] == 20 and p["recoveries"] == 2, "Expected lab defaults")
        next_minute()
        for i in range(2):
            for event in events:
                subject = event["evidence"]["subject"]
                path, data = paths[subject]
                if path.endswith("?id="):
                    path += str(int(event["id"]))
                for _ in range(20):
                    request(path, token, data)
                print("PASS minute", i + 1, subject, "20 successful reads", flush=True)
            if i == 0:
                next_minute()
        for event in events:
            event_id = event["id"]
            wait_for(lambda: detail(token, event_id)["recoveredAt"], 100)
            print("PASS recovered incident", event_id)


def demo(action):
    subprocess.run(["pwsh", "-NoProfile", "-File", str(Path(__file__).with_name("lab.ps1")), "demo-" + action],
                   check=True, timeout=50)


def exercise(browser):
    with login(USERS[0]) as token:
        rule = next(r for r in request(BASE + "/rules", token) if r["metric"] == "service")
        expect(rule["policy"] == dict(threshold=0, seconds=0, failures=3, recoveries=3, minimum=0), "Expected lab defaults")
        expect(measure(DEMO)[3] == "OK" and measure("redis")[3] == "OK", "Start both isolated Redis instances first")
        expect(not matching(token, "service", DEMO), "First wait for the previous outage to recover")
        ident = int(query(f"SELECT id FROM infra_ops_service WHERE tenant_id=1 AND instance_id='{INSTANCE}:{DEMO}'"))
        start = int(time.time() * 1000)
        try:
            demo("stop")
            expect(measure(DEMO)[3] != "OK" and measure("redis")[3] == "OK", "Wrong outage scope")
            rows = wait_for(lambda: matching(token, "service", DEMO))
            expect(len(rows) == 1, "Unexpected duplicate open incidents")
            event = rows[0]
            event_id = int(event["id"])
            evidence = event["evidence"]
            expect(event["startedAt"] >= start and evidence["trigger"]["reason"] in {"CONNECTION_FAILED", "TIMEOUT"}
                   and event["state"] == "OPEN", "Unexpected failure cause or state")
            first_at = int(event["startedAt"])
            trigger_at = int(evidence["trigger"]["at"])
            count = int(query(f"""SELECT COUNT(*) FROM infra_ops_service_check WHERE service_id={ident}
                    AND tenant_id=1 AND status='DOWN' AND checked_at BETWEEN FROM_UNIXTIME({first_at}/1000)
                    AND FROM_UNIXTIME({trigger_at}/1000)"""))
            expect(count == 3, "Incorrect trigger point")
            reason = query(f"""SELECT reason FROM infra_ops_service_check WHERE tenant_id=1 AND service_id={ident}
                    AND checked_at=FROM_UNIXTIME({trigger_at}/1000)""")
            expect(reason == evidence["trigger"]["reason"], "Probe and alert evidence differ")
            if browser:
                subprocess.run(["node", str(Path(__file__).with_name("browser-check.cjs")), "--demo", str(event_id)],
                               check=True, timeout=150)
            else:
                request(f"{BASE}/acknowledge?id={event_id}", token, {})
            ack = detail(token, event_id)
            expect(ack["state"] == "ACKNOWLEDGED" and ack["acknowledgedAt"] and not ack["recoveredAt"],
                   "Acknowledgement must not resolve the incident")
            again = request(f"{BASE}/acknowledge?id={event_id}", token, {}, base=PROXY)
            expect(again["acknowledgedAt"] == ack["acknowledgedAt"], "Repeated acknowledgement changed time")

            def still_down():
                row = detail(token, event_id)
                return row if row["occurrences"] >= ack["occurrences"] + 2 else None

            current = wait_for(still_down)
            expect(current["state"] == "ACKNOWLEDGED" and len(matching(token, "service", DEMO)) == 1
                   and current["lastSeenAt"] > ack["lastSeenAt"], "Subsequent failures lost or duplicated")
            print("PASS demo Redis down, single incident", event_id, "failures", current["occurrences"], flush=True)
        finally:
            demo("start")
        expect(measure(DEMO)[3] == "OK" and measure("redis")[3] == "OK", "Redis not restored")
        seen = set()

        def restored():
            row = detail(token, event_id)
            seen.add(row["state"])
            return row if row["recoveredAt"] else None

        done = wait_for(restored)
        steps = [s["action"] for s in done["evidence"]["steps"]]
        expect("RECOVERING" in seen and steps == ["异常观察", "告警触发", "告警确认", "恢复观察", "告警恢复"],
               "Incomplete transition history")
        expect(done["evidence"]["healthy"] == 3 and done["evidence"]["latest"]["reason"] == "OK"
               and done["acknowledgedBy"] == ack["acknowledgedBy"] and done["state"] == "RECOVERED"
               and done["recoveredAt"] > done["lastSeenAt"], "Incorrect recovery evidence")
        expect(not matching(token, "service", DEMO) and matching(token, "service", DEMO, True)[0]["id"] == event_id,
               "Incident not moved into history")
        request(f"{BASE}/acknowledge?id={event_id}", token, {}, expected=400)
        total = int(query(f"""SELECT COUNT(*) FROM infra_ops_alert_event WHERE tenant_id=1 AND instance_id='{INSTANCE}'
                    AND rule_id={int(rule['id'])} AND started_at>=FROM_UNIXTIME({start}/1000)
                    AND evidence->>'$.subject'='{DEMO}'"""))
        expect(total == 1, "Duplicate incident in history")
        count = trace(token, done, set(steps))
        print("PASS recovered", event_id, "failures", done["occurrences"], "healthy", done["evidence"]["healthy"],
              "duration", done["recoveredAt"] - done["startedAt"], "ms, log entries", count)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--api", action="store_true", help="Run a three-minute real HTTP error and recovery exercise")
    mode.add_argument("--check-recovery", action="store_true", help="Recheck known read routes after negative tests")
    mode.add_argument("--outage", action="store_true", help="Stop and restore only the owned demo Redis")
    mode.add_argument("--browser", action="store_true", help="Same outage with acknowledgement via Playwright")
    args = parser.parse_args()
    check_instance()
    expect(mysql(), "Wrong database")
    if args.api:
        test_api()
    elif args.check_recovery:
        check_recovery()
    elif args.outage or args.browser:
        exercise(args.browser)
    else:
        permissions()

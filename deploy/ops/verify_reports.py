"""Stage seven acceptance against the isolated instance only. No imported data is persisted."""
import argparse
import copy
import hashlib
import json
import math
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request

from probe import INSTANCE, measure, mysql, query
from verify import API, PROXY, USERS, check_instance, expect, http, login, request
from verify_agent import ask
from verify_alerts import DEMO, demo, detail, matching, trace, wait_for

BASE = "/infra/ops/reports"
LIMIT = 1024 * 1024


def binary(token, path, body=None, base=API, expected=0):
    headers = {"tenant-id": "1", "Content-Type": "application/octet-stream"}
    if token:
        headers["Authorization"] = "Bearer " + token
    try:
        response = http.open(Request(base + BASE + path, body, headers), timeout=45)
    except HTTPError as e:
        response = e
    with response:
        if body is None and not expected:
            expect(response.status == 200 and response.headers.get_content_type() == "application/octet-stream",
                   "Missing binary download")
            expect("attachment;" in response.headers["Content-Disposition"], "Missing file name")
            data = response.read(LIMIT + 1)
            expect(0 < len(data) <= LIMIT, "Unexpected download size")
            return data
        envelope = json.load(response)
        expect(envelope.get("code") == expected, "Unexpected file access code")
        if expected:
            expect(envelope.get("data") is None, "Protected file data leaked")
        return envelope.get("data")


def permissions(token, expected):
    for base in (API, PROXY):
        for suffix, body in [("?type=MONITOR", None), ("/sources", None), ("/detail?id=1", None),
                             ("", {"type": "MONITOR"})]:
            request(BASE + suffix, token, body, base=base, expected=expected)
        binary(token, "/file?id=1", base=base, expected=expected)
        binary(token, "/verify", b"{}", base=base, expected=expected)


def count():
    return int(query("SELECT COUNT(*) FROM infra_ops_report"))


def encoded(value):
    return json.dumps(value, ensure_ascii=False, indent=2, sort_keys=True).encode()


def round_trip(token, payload):
    live = "/infra/ops/monitor"
    monitor = payload["type"] == "MONITOR"
    prior = request(live, token)["sample"] if monitor else None
    detail = request(BASE, token, payload, base=PROXY)
    rid = int(detail["id"])
    doc = detail["document"]
    report = doc["report"]
    kind = payload["type"]
    if monitor:
        # Bracket generation in case a new five-second sample arrives during the request.
        sample = report["monitor"]
        candidates = [prior, request(live, token)["sample"]]
        expect(any(s and s["sampledAt"] == sample["sampledAt"] and s["metrics"] == sample["metrics"]
                   and s["diskAt"] == sample["diskAt"] and s["databaseAt"] == sample["databaseAt"]
                   for s in candidates), "Report differs from live sample")
    expect(report["schemaVersion"] == 1 and report["type"] == kind and report["instance"] == INSTANCE,
           "Wrong scope or version")
    expect(request(f"{BASE}/detail?id={rid}", token) == detail, "Saved data changed")
    rows = request(f"{BASE}?type={kind}&page=1", token, base=PROXY)["items"]
    expect(rows[0]["id"] == rid and rows[0]["sha256"] == doc["sha256"], "Missing history record")
    raw = binary(token, f"/file?id={rid}")
    expect(raw == binary(token, f"/file?id={rid}", base=PROXY), "Proxy changed download")
    expect(json.loads(raw) == doc, "File differs from saved report")
    # Jackson emits the properties in sorted order. Hash the actual report bytes independently.
    part = raw.removeprefix(b'{"report":').rsplit(b',"sha256":', 1)[0]
    expect(hashlib.sha256(part).hexdigest() == doc["sha256"], "Independent SHA-256 mismatch")
    for field in [token, "password", "authorization", "jdbc:", "api_key", "acknowledgedBy", "creator"]:
        expect(field.lower().encode() not in raw.lower(), "Unexpected sensitive data")
    before = count()
    checked = binary(token, "/verify", raw, base=PROXY)
    expect(checked["valid"] and checked["document"] == doc, "Verification changed saved data")
    expect(count() == before, "Preview created a report")
    print("PASS", kind, "report", rid, len(raw), "bytes", doc["sha256"][:12], flush=True)
    return doc


def rejects(token, doc):
    before = count()
    cases = [b"{bad", b"{}{}", b"x" * (LIMIT + 1), b"[" * 20 + b"]" * 20,
             encoded(doc).replace(b'"schemaVersion": 1', b'"schemaVersion": 1,"schemaVersion": 1')]
    for key, value in [("schemaVersion", 7), ("instance", "renamed"), ("type", "UNKNOWN"),
                       ("generatedAt", None), ("extra", True)]:
        altered = copy.deepcopy(doc)
        altered["report"][key] = value
        cases.append(encoded(altered))
    altered = copy.deepcopy(doc)
    altered["report"]["monitor"]["metrics"]["threads"] += 1
    cases.append(encoded(altered))
    for case in cases:
        data = binary(token, "/verify", case)
        expect(not data["valid"] and not data.get("document") and data.get("message"), "Unsafe file accepted")
    expect(count() == before, "Invalid report persisted")
    print("PASS", len(cases), "invalid files rejected without persistence")


def verify_permissions():
    previous = count()
    permissions(None, 401)
    for user in USERS[1:]:
        with login(user) as token:
            permissions(token, 403)
    expect(count() == previous, "Unauthorized report generated")
    print("PASS all six endpoints, three unauthorized roles, direct and proxy")


def verify():
    previous = count()
    with login(USERS[0]) as token:
        for bad in [{"type": "OTHER"}, {"type": "DIAGNOSIS"}, {"type": "DIAGNOSIS", "diagnosisId": -1},
                    {"type": "PERFORMANCE", "range": "24h"}, {"type": "MONITOR", "range": "1h"}]:
            request(BASE, token, bad, expected=400)
        request(BASE + "?type=MONITOR&page=0", token, expected=400)
        request(BASE + "/detail?id=0", token, expected=400)
        expect(count() == previous, "Invalid report generated")
        sources = request(BASE + "/sources", token)
        expect(sources, "First diagnose an actual alert in the assistant")
        source = next((s for s in sources if s["status"] == "AI" and "故障诊断" in s["title"]), sources[0])
        event_id = int(source["alertId"])
        agent_id = int(source["id"])
        event = request(f"/infra/ops/alerts/detail?id={event_id}", token)["event"]
        answer = request(f"/infra/ops/agent/detail?id={agent_id}", token)
        host = round_trip(token, {"type": "MONITOR"})
        sample = host["report"]["monitor"]
        stored = json.loads(query("SELECT metrics FROM infra_ops_metric_snapshot WHERE tenant_id=1 AND "
                                  f"instance_id='{INSTANCE}' AND interval_seconds=5 AND "
                                  f"UNIX_TIMESTAMP(sampled_at)*1000={int(sample['sampledAt'])} LIMIT 1"))
        # The sampler embeds the two source timestamps in the database metrics object.
        # The portable schema keeps them separately so that they are not treated as gauges.
        expect(stored.pop("diskSampleAt") == sample["diskAt"], "Disk sample time mismatch")
        expect(stored.pop("poolSampleAt") == sample["databaseAt"], "Pool sample time mismatch")
        # Native MySQL JSON may round a double by one ULP. This tolerance applies only to
        # the separate sampler table. The live, report, download and preview checks are exact.
        metrics = sample["metrics"]
        expect(stored.keys() == metrics.keys() and sample["pools"]
               and all(abs(stored[k] - value) <= math.ulp(value) for k, value in metrics.items()),
               "Historical sample mismatch")
        expect(any(s["key"] == "replica" and s["status"] == "NOT_CONFIGURED" for s in sample["services"]),
               "Unconnected target was reported as live")
        perf = round_trip(token, {"type": "PERFORMANCE", "range": "30m"})["report"]["performance"]
        stats = perf["summary"]
        expect(perf["range"] == "30m" and perf["resources"] and perf["ranking"], "No live performance data")
        expect(sum(m["requests"] for m in perf["minutes"]) == stats["requests"] > 0, "Request total mismatch")
        expect(sum(m["slowRequests"] for m in perf["minutes"]) == stats["slowRequests"], "Slow count mismatch")
        bench = Path(__file__).resolve().parents[2] / "frontend/src/views/infra/ops/dashboard-benchmark.json"
        expect(perf["benchmark"] == json.loads(bench.read_text(encoding="utf8")), "Stale benchmark")
        fault = round_trip(token, {"type": "DIAGNOSIS", "diagnosisId": agent_id})["report"]["diagnosis"]
        # The assistant API includes null optional values. The portable schema omits these fields.
        analysis = {k: v for k, v in answer["result"].items() if v is not None}
        facts = [{k: v for k, v in fact.items() if v is not None} for fact in answer["evidence"]["facts"]]
        expect(fault["alert"]["id"] == event_id and fault["analysis"] == analysis
               and fault["facts"] == facts, "Lost source evidence")
        expect(fault["alert"]["traceId"] == event["evidence"]["traceId"]
               and fault["alert"].get("recoveredAt") == event.get("recoveredAt"), "Wrong alert or recovery")
        if event.get("recoveredAt"):
            expect(fault["alert"]["healthy"] == fault["alert"]["required"], "Missing recovery samples")
        expect(any(row["message"] == "告警触发" for row in fault["logs"]), "Choose a current event with retained logs")
        rejects(token, host)
        after = request(f"/infra/ops/alerts/detail?id={event_id}", token)["event"]
        expect(after["state"] == event["state"] and after.get("recoveredAt") == event.get("recoveredAt")
               and request(f"/infra/ops/agent/detail?id={agent_id}", token) == answer, "Live incident or answer changed")
        expect(count() == previous + 3, "Unexpected history change")
        print("PASS metrics", len(stored), "requests", stats["requests"], "slow", stats["slowRequests"],
              "resources", len(perf["resources"]), "benchmark groups", len(perf["benchmark"]),
              "alert", event_id, "diagnosis", agent_id, "log records", len(fault["logs"]))


def outage():
    """Opt in to a reversible demo. Never stop the Redis used by login or touch shared services."""
    with login(USERS[0]) as token:
        expect(not matching(token, "service", DEMO) and measure(DEMO)[3] == measure("redis")[3] == "OK",
               "Both isolated Redis services must start healthy")
        try:
            demo("stop")
            events = wait_for(lambda: matching(token, "service", DEMO))
            expect(len(events) == 1 and measure("redis")[3] == "OK", "Unexpected outage scope")
            event = events[0]
            incident = int(event["id"])
            trace(token, event, {"告警触发"})
            first = ask(token, "Redis 演练实例为什么连接失败？", event=incident)
            expect(first["evidence"]["plan"]["incident"] == incident and "尚未恢复" in first["evidence"]["summary"],
                   "Missing incident diagnosis")
            payload = {"type": "DIAGNOSIS", "diagnosisId": first["id"]}
            before = round_trip(token, payload)
            row = request(BASE + "?type=DIAGNOSIS", token)["items"][0]
            fault = before["report"]["diagnosis"]
            expect(row["sha256"] == before["sha256"] and fault["alert"]["id"] == incident
                   and fault["alert"]["state"] == "OPEN" and not fault["alert"].get("recoveredAt")
                   and fault["analysis"]["checks"] and any(log["message"] == "告警触发" for log in fault["logs"]),
                   "Incomplete report during outage")
        finally:
            demo("start")
        wait_for(lambda: detail(token, incident)["recoveredAt"])
        done = detail(token, incident)
        expect(measure(DEMO)[3] == measure("redis")[3] == "OK" and not matching(token, "service", DEMO),
               "Redis not restored")
        logs = trace(token, done, {"告警触发", "恢复观察", "告警恢复"})
        follow = ask(token, "它现在恢复了吗？", first["id"])
        expect(follow["evidence"]["plan"]["incident"] == incident
               and "连续正常 3/3" in follow["evidence"]["verification"], "Missing fresh recovery evidence")
        after = round_trip(token, payload)["report"]["diagnosis"]
        restored = after["alert"]
        expect(restored["id"] == incident and restored["state"] == "RECOVERED" and restored["healthy"] == 3
               and restored["recoveredAt"] == done["recoveredAt"] and restored["traceId"] == fault["alert"]["traceId"]
               and any(log["message"] == "告警恢复" for log in after["logs"])
               and after["analysis"] == fault["analysis"] and after["facts"] == fault["facts"],
               "Recovered report lost the original evidence")
        expect(request(f"{BASE}/detail?id={row['id']}", token)["document"] == before, "Old report overwritten")
        print("PASS incident", incident, "failures", restored["occurrences"], "logs", logs,
              "healthy 3/3, one trigger, original report unchanged")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--suite", choices=["all", "permissions", "reports", "outage"], default="all",
                        help="Only 'outage' temporarily stops and restores the isolated demo Redis on 6397")
    suite = parser.parse_args().suite
    check_instance()
    expect(mysql(), "Unexpected MySQL instance")
    if suite == "outage":
        outage()
        raise SystemExit(0)
    if suite != "reports":
        verify_permissions()
    if suite == "all":
        print("Separating denied and valid requests into different monitoring windows", flush=True)
        time.sleep(63)
    if suite != "permissions":
        verify()

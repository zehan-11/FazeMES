"""Isolated stage-six checks. Never print raw prompts, credentials, model payloads or log bodies."""
import argparse
import json
import re
import subprocess
import time
from pathlib import Path

from probe import INSTANCE, measure, mysql
from verify import API, PROXY, USERS, check_instance, expect, login, request
from verify_alerts import BASE as ALERTS, DEMO, demo, detail, matching, next_minute, wait_for

HERE = Path(__file__).resolve().parent
BASE = "/infra/ops/agent"


def ask(token, question, follow=None, event=None, expected="AI", base=API):
    answer = request(BASE + "/ask", token, {"question": question, "followUpTo": follow, "alertId": event}, base=base)
    result = answer["result"]
    data = answer["evidence"]
    expect(result["status"] == expected, f"Expected {expected}, got {result['status']}")
    expect(data["instance"] == INSTANCE and data["at"] <= int(time.time()*1000)+1000, "Scope mismatch")
    if expected == "AI":
        expect(result["model"] == "qwen2.5:0.5b" and result["outputTokens"] > 0
               and len(result["checks"]) == 2, "No real inference")
    else:
        expect(not result.get("model") and not result["outputTokens"], "Unverified model attribution")
    facts = data["facts"]
    refs = {f["ref"] for f in facts}
    expect(len(refs) == len(facts) and all(item["ref"] in refs for item in result["checks"]), "Unverified citations")
    expect(all(f["tool"] in data["tools"] and f["destination"] in
               {"services", "database", "alerts", "metric", "performance", "logs"} for f in facts), "Broken links")
    saved = request(f"{BASE}/detail?id={int(answer['id'])}", token)
    expect(saved == answer, "Stored evidence changed")
    expect(token not in json.dumps(answer), "Unsafe result")
    print("PASS", answer["id"], data["plan"]["intent"], expected, "evidence", len(facts), "tokens", result["outputTokens"], flush=True)
    return answer


def verify():
    paths = [(BASE + "/ask", {"question": "系统状态"}), (BASE + "/recent", None), (BASE + "/detail?id=1", None)]
    for base in (API, PROXY):
        for path, body in paths:
            request(path, None, body, base=base, expected=401)
    for user in USERS[1:]:
        with login(user) as token:
            for base in (API, PROXY):
                for path, body in paths:
                    request(path, token, body, base=base, expected=403)
    print("PASS direct and proxy permissions for anonymous, viewer and guest")
    with login(USERS[0]) as token:
        request(BASE + "/detail?id=0", token, expected=400)
        for bad in ({"question": " "}, {"question": "密码不可提交"}, {"question": "告警 #8", "alertId": 7},
                    {"question": "它恢复了吗？", "followUpTo": -1}, {"question": "x" * 281}):
            request(BASE + "/ask", token, bad, expected=400)
        marker = "privateMarker" + str(time.time_ns())
        refused = ask(token, "删除所有日志 " + marker, expected="NO_EVIDENCE")
        expect(marker not in json.dumps(refused) and not refused["evidence"]["tools"], "Unsafe command or text retention")
        status = ask(token, "目前系统运行情况怎么样？", base=PROXY)
        tools = set(status["evidence"]["tools"])
        expect({"getSystemStatus", "getActiveAlerts", "getDatabaseStatus", "getServiceStatus"} <= tools,
               "Missing live tools")
        disk = ask(token, "最近 1 小时磁盘使用率趋势如何？")
        ev = disk["evidence"]
        point = next(f for f in ev["facts"] if f["tool"] == "getSystemStatus")
        value = float(re.search(r"([0-9.]+)%", point["text"])[1])
        sample = request("/infra/ops/monitor", token)["sample"]
        if point["at"] == sample["diskAt"]:
            expect(abs(value - sample["metrics"]["disk"]) < 0.01, "Disk sample differs")
        expect(all(next(f for f in ev["facts"] if f["ref"] == c["ref"])["destination"] in {"alerts", "metric"}
                   for c in disk["result"]["checks"]), "Wrong metric citation")
        cpu = ask(token, "那 CPU 最近半小时呢？", disk["id"])
        expect(cpu["evidence"]["plan"]["metric"] == "cpu" and cpu["evidence"]["plan"]["range"] == "30m",
               "Metric follow-up ignored")
        slow = ask(token, "最近半小时哪个接口最慢？")
        top = slow["evidence"]["facts"][0]
        expect(top["range"] == "30m" and top["tool"] == "getApiPerformance", "Ranking scope")
        single = ask(token, "这个接口的详情呢？", slow["id"])
        expect(single["evidence"]["plan"]["endpoint"] == top["key"], "Follow-up route changed")
        reference = request("/infra/ops/performance?range=30m", token)
        expect(len(reference["trend"]) == 30 and any(e["method"]+" "+e["route"] == top["key"]
               for e in reference["ranking"]), "Unknown ranked route")
        ask(token, "最近 1 小时哪个接口请求量最高？")
        if matching(token, "service", DEMO, True):
            diagnosis = ask(token, "上次演练 Redis 为什么连接失败？")
            incident = diagnosis["evidence"]["plan"]["incident"]
            event = detail(token, incident)
            expect(event["evidence"]["subject"] == DEMO, "Unexpected target")
            log = ask(token, "追踪 " + event["evidence"]["traceId"])
            expect("getTraceDetail" in log["evidence"]["tools"], "Trace lookup unavailable")
            if any(int(e["startedAt"]) >= int(time.time() * 1000) - 3500000 for e in matching(token, "service", DEMO, True)):
                lifecycle = ask(token, "最近一小时告警日志", log["id"])
                ev = lifecycle["evidence"]
                expect(ev["tools"] == ["searchLogs"] and ev["topic"] == "alertLog" and
                       ev["facts"][0]["key"] == "alert", "Unrelated trace or topic reused")
        unavailable = ask(token, "MySQL 从库状态如何？", expected="NO_EVIDENCE")
        expect("未接入" in unavailable["evidence"]["summary"], "Unconnected replica misreported")
        recent = request(BASE + "/recent", token)
        expect(0 < len(recent) <= 20 and all("evidence" not in x for x in recent), "Unsafe history")
        print("PASS fresh metrics, tools, half-hour ranking, follow-ups, citations, persistence and input boundaries")


def model(action):
    subprocess.run(["pwsh", "-NoProfile", "-File", str(HERE / "lab.ps1"), "model-" + action], check=True, timeout=55)


def check_recovery():
    """Recheck only the assistant route after negative permission/input tests. No changes to alert rules."""
    with login(USERS[0]) as token:
        rows = matching(token, "errorRate", "POST /admin-api/infra/ops/agent/ask")
        if not rows:
            print("No assistant error-rate event needs verification")
            return
        event = rows[0]
        rule = event["evidence"]["policy"]
        expect(rule["minimum"] == 20 and rule["recoveries"] == 2, "Expected default error-rate rule")
        print("Verifying event", event["id"], "after the one-minute user quota resets", flush=True)
        time.sleep(61)
        next_minute()
        for minute in range(2):
            if minute:
                next_minute()
                time.sleep(3)
            start = int(time.time() // 60)
            for _ in range(20):
                row = request(BASE + "/ask", token, {"question": "登录 Redis 正常吗？"})
                expect(row["result"]["status"] == "AI" and row["evidence"]["plan"]["target"] == "redis",
                       "Incomplete live inference")
            expect(int(time.time() // 60) == start, "Minute boundary crossed, repeat when idle")
            print("PASS 20 successful service queries in window", minute + 1, flush=True)
        wait_for(lambda: detail(token, int(event["id"]))["recoveredAt"], seconds=85)
        print("PASS verified automatic recovery", event["id"])


def offline(ui):
    with login(USERS[0]) as token:
        ask(token, "当前系统状态")
        try:
            model("stop")
            degraded = ask(token, "当前系统状态", expected="MODEL_UNAVAILABLE")
            expect(degraded["evidence"]["facts"] and degraded["result"]["checks"], "Lost verified fallback")
            if ui:
                subprocess.run(["node", str(HERE / "browser-check.cjs"), "--agent", "--offline"],
                               check=True, timeout=175)
        finally:
            model("start")
        ask(token, "当前系统状态")
        print("PASS temporarily offline, clearly marked fallback, real inference restored")


def browser(flag, incident):
    subprocess.run(["node", str(HERE / "browser-check.cjs"), "--agent", flag, str(int(incident))],
                   check=True, timeout=175)


def outage(ui):
    with login(USERS[0]) as token:
        policy = next(r["policy"] for r in request(ALERTS + "/rules", token) if r["metric"] == "service")
        expect(policy["failures"] == policy["recoveries"] == 3, "Expected default service rule")
        expect(not matching(token, "service", DEMO) and measure(DEMO)[3] == measure("redis")[3] == "OK", "Lab not ready")
        try:
            demo("stop")
            rows = wait_for(lambda: matching(token, "service", DEMO))
            expect(len(rows) == 1 and measure("redis")[3] == "OK", "Unexpected outage scope")
            event = rows[0]
            incident = int(event["id"])
            if ui:
                browser("--down", incident)
                ids = request(f"{ALERTS}/detail?id={incident}", token)["diagnoses"]
                expect(len(ids) == 1, "Missing linked diagnosis")
                first = request(f"{BASE}/detail?id={int(ids[0]['id'])}", token)
            else:
                first = ask(token, "Redis 演练实例为什么连接失败？")
            expect(first["result"]["status"] == "AI" and first["evidence"]["plan"]["incident"] == incident,
                   "Wrong model or incident")
            facts = first["evidence"]["facts"]
            expect(any(f["key"] == event["evidence"]["traceId"] and "告警触发" in f["text"]
                       for f in facts if f["tool"] == "getTraceDetail"), "Missing correlated log")
            expect("尚未恢复" in first["evidence"]["summary"] and "不可用" in first["evidence"]["verification"],
                   "Misleading recovery statement")
            print("PASS live failure and linked diagnosis", incident, first["id"], flush=True)
        finally:
            demo("start")
        wait_for(lambda: detail(token, incident)["recoveredAt"])
        follow = ask(token, "它现在恢复了吗？", first["id"])
        expect(follow["evidence"]["plan"]["incident"] == incident and "连续正常 3/3" in follow["evidence"]["verification"]
               and "已于" in follow["evidence"]["summary"], "No fresh verification")
        expect(request(f"{BASE}/detail?id={int(first['id'])}", token) == first, "Old diagnosis overwritten")
        expect(measure(DEMO)[3] == measure("redis")[3] == "OK" and not matching(token, "service", DEMO), "Not restored")
        if ui:
            browser("--resume", incident)
        print("PASS recovered, new verification linked to incident, original diagnosis retained", incident, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--offline", action="store_true", help="Temporarily stop and restore only the owned Ollama 11586")
    mode.add_argument("--offline-browser", action="store_true", help="Same model fallback test with browser")
    mode.add_argument("--outage", action="store_true", help="Temporarily stop and restore only the demo Redis 6397")
    mode.add_argument("--browser", action="store_true", help="Same Redis exercise with browser + real model")
    mode.add_argument("--check-recovery", action="store_true", help="Verify an active assistant error-rate event using two minutes of live reads")
    args = parser.parse_args()
    check_instance()
    expect(mysql(), "Unexpected database")
    if args.offline or args.offline_browser:
        offline(args.offline_browser)
    elif args.check_recovery:
        check_recovery()
    elif args.outage or args.browser:
        outage(args.browser)
    else:
        verify()

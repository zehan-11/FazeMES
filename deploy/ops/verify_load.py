"""A short, bounded exercise of the real production dashboard on the private lab only."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
import json
import math
import os
import statistics
import zlib
import time

from performance_data import DASH, EXPECTED
from probe import INSTANCE, mysql, query
from verify import LAB, USERS, check_instance, expect, login, request
from verify_alerts import BASE, matching, detail, wait_for
from verify_performance import ROUTE, endpoint, stored

CLIENTS = 40
SECONDS = 24
DEFAULT = dict(threshold=85, seconds=60, failures=1, recoveries=3, minimum=0)
EXERCISE = dict(threshold=35, seconds=0, failures=2, recoveries=3, minimum=0)


def cpu_rule(token):
    return next(r for r in request(BASE + "/rules", token) if r["metric"] == "cpu")


def set_rule(token, old, new):
    rule = cpu_rule(token)
    expect(rule["policy"] == old, "Unexpected CPU configuration. Leave manual settings untouched.")
    request(BASE + "/rules?id=" + str(int(rule["id"])), token, new)
    expect(cpu_rule(token)["policy"] == new, "CPU rule update not applied")


def restore(token):
    if cpu_rule(token)["policy"] == DEFAULT:
        return
    # Active events are deliberately protected by the production API. Wait for real good samples.
    wait_for(lambda: not matching(token, "cpu", INSTANCE), seconds=150)
    set_rule(token, EXERCISE, DEFAULT)
    print("PASS restored original CPU policy", flush=True)


def observations(table, step, start, end):
    rows = query(f"""SELECT CAST(UNIX_TIMESTAMP(sampled_at)*1000 AS UNSIGNED),metrics
        FROM infra_ops_{table}_snapshot WHERE tenant_id=1 AND instance_id='{INSTANCE}'
        AND interval_seconds={step} AND sampled_at BETWEEN FROM_UNIXTIME({start}/1000)
        AND FROM_UNIXTIME({end}/1000) ORDER BY sampled_at""")
    result = []
    for line in rows.splitlines():
        if line.strip():
            at, data = line.split("\t")
            result.append((int(at), json.loads(data)))
    return result


def timestamp():
    return time.time_ns() // 1_000_000


def save_record(label, record):
    save = LAB / "stage8"
    save.mkdir(exist_ok=True)
    out = save / (label + "-" + datetime.now().strftime("%Y%m%d-%H%M%S") + ".json")
    with out.open("x", encoding="utf-8") as f:
        json.dump(record, f, ensure_ascii=False, indent=2)
    print(json.dumps(record), out.name, flush=True)


def cpu_exercise(token):
    expect(cpu_rule(token)["policy"] == DEFAULT, "Existing CPU rule is not the lab default")
    expect(not matching(token, "cpu", INSTANCE), "CPU incident already open")
    base = request("/infra/ops/monitor", token)["sample"]["metrics"]["cpu"]
    expect(base < 30, "Wait for idle CPU")
    # Compress a fixed in-memory buffer for a short interval. Never issue work to another machine.
    workers = min(14, max(1, (os.cpu_count() or 2) // 2))
    block = bytes(range(256)) * 2048
    start = timestamp()
    try:
        set_rule(token, DEFAULT, EXERCISE)
        stop = time.monotonic() + 22

        def compress(_):
            while time.monotonic() < stop:
                zlib.compress(block)

        with ThreadPoolExecutor(max_workers=workers) as executor:
            list(executor.map(compress, range(workers)))
        end = timestamp()
        time.sleep(6)
    finally:
        restore(token)
    samples = [{"at": at, "cpu": round(m["cpu"], 2)} for at, m in observations("metric", 5, start, end)]
    print("CPU samples", samples, flush=True)
    recovered = [r for r in matching(token, "cpu", INSTANCE, True) if r["startedAt"] >= start]
    expect(recovered, "No measured threshold crossing and recovery")
    event = detail(token, recovered[0]["id"])
    e = event["evidence"]
    expect(e["policy"] == EXERCISE and e["healthy"] == 3 and e["trigger"]["value"] > EXERCISE["threshold"]
           and e["latest"]["value"] <= EXERCISE["threshold"] and event["recoveredAt"],
           "Missing CPU trigger or recovery evidence")
    save_record("cpu", {"instance": INSTANCE, "startedAt": start, "endedAt": end, "workers": workers,
                        "initialCpu": round(base, 2), "cpuSamples": samples, "policy": EXERCISE,
                        "eventId": event["id"], "trigger": round(e["trigger"]["value"], 2),
                        "healthy": e["healthy"], "recoveredAt": event["recoveredAt"], "restored": DEFAULT})
    print("PASS actual CPU alarm and automatic recovery")


def dashboard(token):
    base = request("/infra/ops/monitor", token)["sample"]
    pool = base["pools"][0]["values"]
    expect(pool["active"] < pool["maxActive"] and pool["waiting"] == 0, "Connection pool already busy")
    expect(request(DASH, token)["shortageWorkOrderCount"] == len(EXPECTED), "Check dashboard fixture")
    time.sleep(6)  # let the warm-up request reach the statistics writer
    before = stored()
    start = timestamp()
    stop = time.monotonic() + SECONDS

    def client(_):
        latency = []
        while time.monotonic() < stop and len(latency) < 200:
            t = time.monotonic()
            data = request(DASH, token)
            expect(data["shortageWorkOrderCount"] == len(EXPECTED), "Business result changed")
            latency.append((time.monotonic() - t) * 1000)
        return latency

    with ThreadPoolExecutor(max_workers=CLIENTS) as executor:
        times = sorted(t for result in executor.map(client, range(CLIENTS)) for t in result)
    end = timestamp()
    print("Completed", len(times), "real reads in", round((end - start)/1000, 2), "seconds", flush=True)
    time.sleep(6)
    wait_for(lambda: stored() >= before + len(times), seconds=20)
    expect(stored() - before == len(times), "Other production dashboard traffic detected")
    host = observations("metric", 5, start, end)
    db = observations("database", 10, start, end)
    expect(host and db, "Missing physical samples")
    stats = endpoint(token, ROUTE)["summary"]
    record = {
        "instance": INSTANCE, "startedAt": start, "endedAt": end, "route": ROUTE,
        "clients": CLIENTS, "requests": len(times), "errors": 0,
        "clientMeanMs": round(statistics.mean(times), 2),
        "clientP95Ms": round(times[math.ceil(len(times) * 0.95) - 1], 2),
        "clientMaxMs": round(times[-1], 2), "initialCpu": round(base["metrics"]["cpu"], 2),
        "cpuSamples": [{"at": at, "cpu": round(m["cpu"], 2)} for at, m in host],
        "initialPool": {k: pool[k] for k in ("active", "waiting", "waitCount", "maxActive")},
        "poolSamples": [{"at": at, **{k: p[k] for k in ("active", "waiting", "waitCount", "maxActive",
                                                         "peakActive", "sqlErrors")}} for at, p in db],
        "server15m": {k: stats[k] for k in ("requests", "p95", "maxMs", "slowRequests", "sqlCount")},
    }
    save_record("load", record)
    expect(any(m["peakActive"] == m["maxActive"] and m["waitCount"] > pool["waitCount"] for _, m in db),
           "Pool did not reach capacity or record any additional waits")
    expect(all(p["sqlErrors"] == pool["sqlErrors"] for _, p in db), "Unexpected SQL errors")
    print("PASS pool pressure, successful business responses and persistence")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--dashboard", action="store_true", help="40 local clients for 24 s, reads only")
    mode.add_argument("--cpu", action="store_true", help="22 s of compression and temporary CPU rule")
    mode.add_argument("--restore", action="store_true", help="Restore only the known exercise rule after interruption")
    args = parser.parse_args()
    check_instance()
    expect(mysql(), "Not the isolated MySQL instance")
    with login(USERS[0]) as current:
        if args.restore:
            restore(current)
        elif args.cpu:
            cpu_exercise(current)
        else:
            dashboard(current)

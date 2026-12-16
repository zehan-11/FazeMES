"""Read-only checks of real stage-two samples, including an optional lab restart comparison."""
import argparse
import json
import math
import re
import time

from probe import INSTANCE, TARGETS, mysql, query
from verify import API, PROXY, LAB, USERS, expect, login, request

OVERVIEW = "/infra/ops/monitor"
HISTORY = "/infra/ops/history"
RANGES = {"15m": 5, "1h": 5, "24h": 60, "7d": 900}
METRICS = ("cpu processCpu memory disk heap heapUsed nonHeapUsed threads blocked deadlocked gcDelta gcTimeDelta "
           "connections waiting poolUsage sqlCount sqlErrors redisMemory redisClients redisHitRate").split()
BASELINE = LAB / "before-restart.json"


def live(token):
    result = request(OVERVIEW, token)
    expect(result["instanceId"] == INSTANCE, "Unexpected instance")
    sample = result.get("sample")
    expect(sample and 0 <= result["now"] - sample["sampledAt"] < 15000, "No fresh sample")
    expect(not sample["unavailable"], "Unavailable sources: " + str(sample["unavailable"]))
    actual = {s["key"]: s for s in result["services"]}
    for name in TARGETS:
        expect(actual[name]["status"] == "UP" and actual[name]["checks"][0]["reason"] == "OK",
               name + " has no healthy check")
    for name in ("nginx", "rabbitmq", "replica"):
        expect(actual[name]["status"] == "NOT_CONFIGURED" and not actual[name]["checks"], "Placeholder data")
    return sample


def series(token, metric, period):
    data = request(f"{HISTORY}?metric={metric}&range={period}", token)
    points = data["points"]
    times = [p["at"] for p in points]
    expect(data["stepSeconds"] == RANGES[period] and data["metric"] == metric and data["range"] == period
           and times == sorted(set(times)) and times and times[-1] <= data["to"], "Invalid history for " + metric)
    expect(any(p.get("value") is not None for p in points)
           and all(math.isfinite(p["value"]) for p in points if p.get("value") is not None), "Invalid " + metric)
    return points


def stamp(sample):
    return {"started": sample["server"]["startedTime"], "at": sample["sampledAt"], "heap": sample["metrics"]["heapUsed"]}


def compare_minute(token):
    # Use a closed bucket from the current run. Recompute from raw heap bytes in SQL,
    # then compare the persisted rollup and the value delivered to the chart.
    row = query(f"""
        SELECT UNIX_TIMESTAMP(m.sampled_at)*1000,
               JSON_UNQUOTE(JSON_EXTRACT(m.metrics,'$.heapUsed')),
               AVG(JSON_EXTRACT(r.metrics,'$.heapUsed') + 0), COUNT(*)
        FROM infra_ops_metric_snapshot m JOIN infra_ops_metric_snapshot r
          ON m.tenant_id=r.tenant_id AND m.instance_id=r.instance_id
         AND r.interval_seconds=5 AND r.sampled_at >= m.sampled_at
         AND r.sampled_at < m.sampled_at + INTERVAL 1 MINUTE
        WHERE m.tenant_id=1 AND m.instance_id='{INSTANCE}' AND m.interval_seconds=60
          AND m.sampled_at > NOW() - INTERVAL 15 MINUTE
        GROUP BY m.id ORDER BY m.sampled_at DESC LIMIT 1
    """)
    expect(row, "Wait for a completed minute before verifying rollups")
    at, saved, raw_mean, count = row.split("\t")
    point = next(p for p in series(token, "heapUsed", "24h") if p["at"] == int(float(at)))
    expect(math.isclose(float(raw_mean), float(saved), abs_tol=0.01) and
           math.isclose(point["value"], float(saved), abs_tol=0.01), "Inconsistent minute mean")
    return {"at": point["at"], "rawCount": int(count), "meanHeapBytes": point["value"]}


def restart(token, after):
    before = json.loads(BASELINE.read_text(encoding="utf-8"))
    expect(after["started"] > before["started"] and after["at"] > before["at"], "No JVM restart")
    observed = series(token, "heapUsed", "15m")
    expect(any(p["at"] == before["at"] and p.get("value") == before["heap"] for p in observed),
           "Pre-restart sample unavailable. Run the restart test within 15 minutes.")
    events = query(f"""
        SELECT c.status,c.reason,c.checked_at,CAST(UNIX_TIMESTAMP(c.checked_at)*1000 AS UNSIGNED)
        FROM infra_ops_service_check c
        JOIN infra_ops_service s ON s.id=c.service_id AND s.tenant_id=c.tenant_id
        WHERE c.tenant_id=1 AND s.instance_id='{INSTANCE}:backend'
          AND c.checked_at>FROM_UNIXTIME({int(before['at'])}/1000) ORDER BY c.checked_at
    """)
    checks = [line.split("\t") for line in events.splitlines() if line.strip()]
    down = [c for c in checks if c[0] == "DOWN"]
    expect(down and checks[-1][0] == "UP", "No independent outage and recovery evidence")
    recovered = next(c for c in checks if c[0] == "UP" and c[2] > down[-1][2])
    expect(not any(int(down[0][3]) < p["at"] < int(down[-1][3]) for p in observed),
           "Unexpected JVM samples in the confirmed outage")
    return {"before": before, "after": after, "unavailable": len(down),
            "firstFailure": down[0][:3], "recovery": recovered[:3], "historicMatch": True}


def verify(mode):
    expect(mysql(), "Wrong MySQL instance")
    paths = (OVERVIEW, HISTORY + "?metric=cpu&range=15m")
    with login(USERS[0]) as token:
        first = live(token)
        if mode == "before":
            BASELINE.write_text(json.dumps(stamp(first)), encoding="utf-8")
            print("PASS recorded real pre-restart sample")
            return
        report = {}
        if mode == "after":
            report["restart"] = restart(token, stamp(first))
            print("PASS independent outage, recovery and persisted JVM sample", report["restart"])
        reference = request("/infra/monitor/server", token)
        expect(first["server"]["startedTime"] == reference["startedTime"]
               and first["server"]["processors"] == reference["processors"]
               and first["server"]["physicalMemoryTotal"] == reference["physicalMemoryTotal"]
               and first["server"]["disks"], "Live JVM or OS source mismatch")
        expect(first["pools"] and any(p["sql"] and p["sqlEnabled"] for p in first["pools"]), "No Druid statistics")
        for pool in first["pools"]:
            expect(set(pool) == {"id", "type", "enabled", "sqlEnabled", "values", "sql"}, "Unexpected pool data")
            for item in pool["sql"]:
                expect(re.fullmatch("[0-9a-f]{16}", item["digest"]) and set(item) == {
                    "digest", "operation", "id", "executeCount", "errorCount", "totalMillis", "maxMillis",
                    "fetchedRows", "updatedRows"}, "Unsafe SQL summary")
        for path in ("?metric=missing", "?metric=cpu&range=all"):
            request(HISTORY + path, token, expected=400)
        report["ranges"] = {key: len(series(token, "heapUsed", key)) for key in RANGES}
        report["minute"] = compare_minute(token)
        for key in METRICS:
            series(token, key, "15m")
        print("PASS real JVM, disk, Druid, Redis and 20 metrics", report["ranges"])
        # Wait for an independent sampler tick without any overview or history request.
        time.sleep(11)
        last = live(token)
        expect(last["sampledAt"] > first["sampledAt"] and last["databaseAt"] > first["databaseAt"]
               and last["metrics"]["sqlCount"] > first["metrics"]["sqlCount"], "Sampling did not advance")
        saved = series(token, "heapUsed", "15m")
        expect(any(p["at"] == first["sampledAt"] and p["value"] == first["server"]["heapUsed"] for p in saved),
               "API and stored heap differ")
        for name, step in (("metric", 5), ("database", 10)):
            rows = query(f"""SELECT interval_seconds,COUNT(*) FROM infra_ops_{name}_snapshot
                    WHERE tenant_id=1 AND instance_id='{INSTANCE}' GROUP BY interval_seconds""")
            counts = dict(tuple(map(int, row.split())) for row in rows.splitlines() if row.strip())
            expect(counts.get(step, 0) > 1 and counts.get(60, 0) > 0, "Need a full minute of " + name + " data")
            report[name] = counts
        report["sample"] = stamp(last)
        report["observed"] = {key: last["metrics"].get(key) for key in METRICS}
        print("PASS headless sampling and persisted minute averages", report["metric"], report["database"])
    for base in (API, PROXY):
        for path in paths:
            request(path, base=base, expected=401)
    for user, code in zip(USERS[1:], (0, 403), strict=True):
        with login(user) as token:
            for base in (API, PROXY):
                for path in paths:
                    request(path, token, base=base, expected=code)
    print("PASS viewer, guest, anonymous, invalid parameters and direct/proxy access")
    (LAB / "monitor-verified.json").write_text(json.dumps(report, indent=2), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--restart", choices=("before", "after"))
    verify(parser.parse_args().restart)

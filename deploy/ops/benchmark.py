"""Non-GUI JMeter experiment against the isolated lab. Never store authentication in the plan or JTL."""
import argparse
import csv
import gzip
import json
import math
import os
import re
import statistics
import subprocess
import time
from pathlib import Path

from performance_data import dataset, verify_business
from verify import LAB, USERS, check_instance, expect, login, request, sql

HERE = Path(__file__).resolve().parent
PERF = "/infra/ops/performance"
FIELDS = ["start", "elapsed", "status", "code", "shortage", "ok", "serverMs", "sqlCount", "sqlMicros", "sqlErrors"]
RESOURCES = ["cpu", "processCpu", "memory", "heap", "gcTimeDelta", "gcDelta", "connections", "poolUsage", "waiting"]


def run_jmeter(token, users, seconds, folder):
    home = Path(os.environ.get("JMETER_HOME", "D:/soft/apache-jmeter-5.6.3"))
    jar = home / "bin/ApacheJMeter.jar"
    expect(jar.is_file(), "Set JMETER_HOME to the JMeter installation")
    plan = HERE / "dashboard.jmx"
    jtl = folder / "samples.jtl"
    command = ["java", "-Xms128m", "-Xmx512m", "-Dfile.encoding=UTF-8", "-jar", str(jar),
               "-n", "-t", str(plan), "-l", str(jtl), "-j", str(folder / "jmeter.log"),
               "-Jjmeterengine.nongui.port=0", "-Jjmeter.save.saveservice.output_format=csv",
               "-Jjmeter.save.saveservice.print_field_names=true", "-Jjmeter.save.saveservice.timestamp_format=ms",
               "-Jsampleresult.timestamp.start=true", "-Jjmeter.save.saveservice.response_data=false",
               "-Jjmeter.save.saveservice.requestHeaders=false", "-Jjmeter.save.saveservice.responseHeaders=false",
               "-Jjmeter.save.saveservice.samplerData=false", "-Jsample_variables=trace,business,shortage",
               f"-Jusers={users}", f"-Jseconds={seconds}"]
    result = subprocess.run(command, env={**os.environ, "OPS_JM_SESSION": token}, cwd=folder,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=seconds + 160)
    expect(not result.returncode and jtl.exists(), "JMeter failed. Inspect the local runner log.")
    expect(token.encode() not in jtl.read_bytes(), "Unexpected session in JTL")
    with jtl.open(encoding="utf8", newline="") as source:
        rows = list(csv.DictReader(source))
    expect(rows and {"trace", "business", "shortage", "elapsed", "timeStamp"} <= rows[0].keys(),
           "Missing JMeter output")
    return rows


def access_records(traces, since):
    log = LAB / "logs"
    found = {}
    for path in [log / "access.log", *(log / "archive").glob("access-*.log")]:
        if path.stat().st_mtime < since / 1000 - 2:
            continue
        with path.open("rb") as source:
            for line in source:
                if b"/mes/dashboard/production" not in line:
                    continue
                item = json.loads(line)
                key = item.get("traceId")
                if key in traces:
                    expect(key not in found, "Duplicate access trace")
                    found[key] = item
    return found


def resource_records(start, end):
    data = sql(f"""SELECT ROUND(UNIX_TIMESTAMP(sampled_at)*1000),metrics
        FROM infra_ops_metric_snapshot WHERE tenant_id=1 AND instance_id='ops-local-01' AND interval_seconds=5
        AND sampled_at>=FROM_UNIXTIME({start}/1000) AND sampled_at<FROM_UNIXTIME({end}/1000)
        ORDER BY sampled_at""")
    records = []
    for row in data.splitlines():
        if not row.strip():
            continue
        stamp, payload = row.split("\t")
        values = json.loads(payload)
        records.append({"at": int(stamp), **{key: values.get(key) for key in RESOURCES}})
    return records


def summarize(rows, resources, seconds):
    expect(rows, "No completed requests in this window")
    latencies = sorted(r["elapsed"] for r in rows)
    n = len(rows)
    stats = {"n": n, "failed": sum(1 - r["ok"] for r in rows),
             "avg": statistics.mean(latencies), "max": max(latencies), "throughput": n / seconds,
             "sql": statistics.mean(r["sqlCount"] for r in rows),
             "sqlMs": statistics.mean(r["sqlMicros"] for r in rows) / 1000,
             "sqlErrors": sum(r["sqlErrors"] for r in rows), "samples": len(resources)}
    stats["errorRate"] = 100 * stats["failed"] / n
    for p in (50, 95, 99):
        stats[f"p{p}"] = latencies[math.ceil(p * n / 100) - 1]
    for name in RESOURCES:
        values = [r[name] for r in resources if r.get(name) is not None]
        aggregate = sum if name.startswith("gc") else max if name in {"connections", "poolUsage", "waiting"} else statistics.mean
        stats[name] = aggregate(values) if values else None
    return {key: round(v, 4) if isinstance(v, float) else v for key, v in stats.items()}


def analyze(rows, folder, warmup, seconds, rounds):
    start = min(int(r["timeStamp"]) for r in rows) + warmup * 1000
    end = start + rounds * seconds * 1000
    def finish(r):
        return int(r["timeStamp"]) + int(r["elapsed"])
    expect(max(map(finish, rows)) >= end, "JMeter stopped before the end of the last measurement")
    measured = [r for r in rows if start <= finish(r) < end]
    traces = {r["trace"] for r in measured}
    expect(len(traces) == len(measured) and all(re.fullmatch("[a-f0-9]{32}", trace) for trace in traces),
           "Incomplete request correlation, inspect the local JTL")
    logs = access_records(traces, min(int(r["timeStamp"]) for r in measured))
    expect(len(logs) == len(measured), "Missing access records")
    samples = []
    for r in measured:
        item = logs[r["trace"]]
        expect(item["httpStatus"] == int(r["responseCode"]) and item["code"] == int(r["business"]),
               "Client/server outcome mismatch")
        samples.append(dict(zip(FIELDS, [int(r["timeStamp"]), int(r["elapsed"]), int(r["responseCode"]),
                       int(r["business"]), int(r["shortage"] or -1), int(r["success"] == "true"),
                       item["durationMs"], item["sqlCount"], item["sqlMicros"], item["sqlErrors"]], strict=True)))
    resources = resource_records(start, end)
    with gzip.open(folder / "requests.csv.gz", "wt", encoding="ascii", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=FIELDS)
        writer.writeheader()
        writer.writerows(samples)
    (folder / "resources.json").write_text(json.dumps(resources, indent=2), encoding="ascii")
    results = []
    for i in range(rounds):
        left = start + i * seconds * 1000
        right = left + seconds * 1000
        results.append(summarize([r for r in samples if left <= r["start"] + r["elapsed"] < right],
                                 [r for r in resources if left <= r["at"] < right], seconds))
    return {"start": start, "end": end, "rounds": results, "overall": summarize(samples, resources, rounds * seconds)}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("variant", choices=["before", "after"])
    parser.add_argument("--run", default="dashboard")
    parser.add_argument("--users", type=int, nargs="+", choices=[1, 10, 30, 50], default=[1, 10, 30, 50])
    parser.add_argument("--warmup", type=int, default=30)
    parser.add_argument("--seconds", type=int, default=60)
    parser.add_argument("--rounds", type=int, default=3)
    args = parser.parse_args()
    expect(re.fullmatch("[A-Za-z0-9_-]{1,32}", args.run) and 1 <= args.rounds <= 5 and
           0 <= args.warmup <= 120 and 5 <= args.seconds <= 120, "Invalid run settings")
    check_instance()
    fingerprint = dataset()
    with login(USERS[0]) as token:
        perf = request(PERF, token)
        expect(perf["instance"] == "ops-local-01" and perf["legacyDashboard"] == (args.variant == "before"),
               "Wrong backend variant. Check -LegacyDashboard.")
        controls = verify_business(token, request)
    for users in args.users:
        folder = LAB / "benchmarks" / args.run / args.variant / str(users)
        folder.mkdir(parents=True, exist_ok=False)
        print("Starting", args.variant, users, "users", flush=True)
        with login(USERS[0]) as token:
            raw = run_jmeter(token, users, args.warmup + args.seconds * args.rounds + 4, folder)
            result = analyze(raw, folder, args.warmup, args.seconds, args.rounds)
            status = request(PERF, token)
            expect(status["legacyDashboard"] == (args.variant == "before") and status["slowMs"] == perf["slowMs"]
                   and not status["delayed"] and not status["dropped"], "Sampling status changed during run")
        result.update({"variant": args.variant, "users": users, "warmup": args.warmup,
                       "seconds": args.seconds, "fingerprint": fingerprint, "controls": controls, "slowMs": perf["slowMs"]})
        (folder / "summary.json").write_text(json.dumps(result, indent=2), encoding="ascii")
        print("Measured", users, result["overall"], flush=True)
        expect(result["overall"]["sql"] > 0 and all(v["n"] for v in result["rounds"]), "Missing data")
        expect(not result["overall"]["failed"] and not result["overall"]["sqlErrors"], "Unexpected errors")
    expect(dataset() == fingerprint, "Business dataset changed during benchmark")


if __name__ == "__main__":
    main()

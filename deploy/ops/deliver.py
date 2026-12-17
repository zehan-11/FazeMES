"""Check or package the fixed, sanitized operations acceptance records. No live service is needed."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
import zipfile

OPS = Path(__file__).resolve().parent
SOURCE = OPS / "delivery"
EVIDENCE = SOURCE / "evidence"
REPORTS = SOURCE / "reports"
SECTIONS = ("design", "start", "database", "api", "tests", "performance", "incident", "json",
            "components", "handoff", "defense")
ATTACHMENTS = {
    3: ("../schema.sql", "../menu.sql", "../services.sql", "../alerts.sql"),
    5: ("evidence/acceptance.json", "evidence/cpu.json", "evidence/load.json", "evidence/load-pilot.json",
        "evidence/dashboard.json", "evidence/fallback.png"),
    6: ("../dashboard.jmx", "../results/comparison.svg", "../results/requests.csv.gz",
        "../results/resources.csv", "../results/summary.json"),
    7: ("evidence/incident.png", "evidence/recovered.png", "evidence/verified.png"),
    8: ("reports/monitor.json", "reports/performance.json", "reports/diagnosis.json", "reports/recovery.json"),
}
LINK = re.compile(r"\]\(([^)]+)\)")


def check(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def verify_records():
    docs = {}
    for name in ATTACHMENTS[8]:
        raw = (SOURCE / name).read_bytes()
        check(0 < len(raw) <= 1048576 and raw.startswith(b'{"report":'), name)
        doc = json.loads(raw)
        content = raw[len(b'{"report":'):].rsplit(b',"sha256":', 1)[0]
        report = doc["report"]
        check(sha(content) == doc["sha256"] and json.loads(content) == report, "Changed report " + name)
        check(report["instance"] == "ops-local-01" and report["schemaVersion"] == 1, name)
        check(not re.search(rb'password|authorization|api[_-]?key|jdbc:|bearer |acknowledgedBy|creator|[a-z]+://',
                            raw, re.I), "Unexpected field in " + name)
        docs[Path(name).stem] = report
    monitor = docs["monitor"]["monitor"]
    check(len(monitor["metrics"]) == 20 and sum(s["status"] == "UP" for s in monitor["services"]) == 5,
          "Monitor scope")
    perf = docs["performance"]["performance"]
    check(sum(m["requests"] for m in perf["minutes"]) == perf["summary"]["requests"] == 2858 and
          sum(m["slowRequests"] for m in perf["minutes"]) == perf["summary"]["slowRequests"] == 159,
          "Performance totals")
    incident, recovery = (docs[k]["diagnosis"] for k in ("diagnosis", "recovery"))
    check(incident["alert"] == recovery["alert"] and incident["alert"]["id"] == 33
          and incident["diagnosedAt"] < incident["alert"]["recoveredAt"] < recovery["diagnosedAt"],
          "Incident and recovery do not match")
    for data in (incident, recovery):
        check(data["analysis"]["status"] == "AI" and len(data["facts"]) == 6 and len(data["logs"]) == 4
              and len(data["analysis"]["checks"]) == 2, "Incomplete diagnosis")
    evidence = {p.stem: json.loads(p.read_bytes()) for p in EVIDENCE.glob("*.json")
                if "evidence/" + p.name in ATTACHMENTS[5]}
    events = {e["id"]: e for e in evidence["acceptance"]["alerts"]}
    check(set(events) == {31, 32, 33, 34} and all(e["state"] == "RECOVERED" for e in events.values())
          and events[33]["recoveredAt"] == incident["alert"]["recoveredAt"]
          and evidence["acceptance"]["restart"]["historicMatch"] and
          not evidence["acceptance"]["logging"]["credentialsFound"], "Recovery evidence")
    cpu = evidence["cpu"]
    check(cpu["eventId"] == 34 and cpu["trigger"] > cpu["policy"]["threshold"]
          and cpu["restored"]["threshold"] == 85 and cpu["restored"]["seconds"] == 60
          and cpu["recoveredAt"] == events[34]["recoveredAt"], "CPU rule or recovery")
    reads = evidence["dashboard"]["minutes"]
    for label, rows in (("load-pilot", reads[:2]), ("load", reads[2:])):
        run = evidence[label]
        check(sum(r["requests"] for r in rows) == run["requests"] + 1 and not run["errors"]
              and not any(r["errors"] for r in rows)
              and max(s["peakActive"] for s in run["poolSamples"]) == run["initialPool"]["maxActive"]
              and max(s["waitCount"] for s in run["poolSamples"]) > run["initialPool"]["waitCount"],
              "Dashboard requests or pool pressure")
    trace = evidence["dashboard"]["trace"]
    check({e["category"] for e in trace} == {"access", "application", "performance"}
          and all(e["durationMs"] == reads[-1]["maxMs"] and e["sqlCount"] == 16 for e in trace
                  if e["category"] != "application"), "Trace mismatch")
    print("PASS four original reports, incident timing, recovery, CPU, pool pressure and request trace")


def materials():
    chapters, targets, files = [], {}, {}
    for i, name in enumerate(SECTIONS, 1):
        md = f"{i:02}-{name}.md"
        title, body = (SOURCE / md).read_text(encoding="utf8").split("\n", 1)
        check(title.startswith("# "), "Missing title in " + md)
        folder = f"{i:02}-" + title[2:]
        chapters.append(dict(id=f"s{i:02}", title=title[2:], body=body.strip(), folder=folder))
        targets[md] = folder + "/README.md"
        for src in ATTACHMENTS.get(i, ()):
            dst = folder + "/" + Path(src).name
            targets[src] = dst
            files[dst] = (SOURCE / src).read_bytes()
    used = set()

    def link(target, html):
        if target == "http://127.0.0.1:5186/infra/ops":
            return target
        check(target in targets, "Missing local link " + target)
        used.add(target)
        if html and target.endswith(".md"):
            return "#s" + target[:2]
        return ("" if html else "../") + targets[target]

    for c in chapters:
        markdown = LINK.sub(lambda m: "](" + link(m[1], False) + ")", c["body"])
        files[c["folder"] + "/README.md"] = ("# " + c["title"] + "\n\n" + markdown + "\n").encode()
        c["body"] = LINK.sub(lambda m: "](" + link(m[1], True) + ")", c["body"])
    check(all(name in used for paths in ATTACHMENTS.values() for name in paths), "Unlinked attachment")
    check(len(re.findall(r"^\| (?:GET|POST) \|", chapters[3]["body"], re.M)) == 20, "API inventory")
    print("PASS 11 chapters, 20 API entries and", len(files) - len(chapters), "linked attachments")
    return chapters, files


def split_measurements(files, folder):
    for name, stem in (("requests.csv.gz", "requests"), ("resources.csv", "resources")):
        original = files[folder + "/" + name]
        if name.endswith(".gz"):
            original = gzip.decompress(original)
        rows = original.splitlines(keepends=True)
        check(rows[0].startswith(b"variant,users,"), "Unexpected dataset format")
        count = 0
        for variant in ("before", "after"):
            body = [row for row in rows[1:] if row.startswith(variant.encode() + b",")]
            check(body, "Missing comparison group")
            count += len(body)
            content = rows[0] + b"".join(body)
            if name.endswith(".gz"):
                content = gzip.compress(content, mtime=0)
            files[folder + "/" + variant + "/" + name] = content
            print(stem, variant, len(body))
        check(count == len(rows) - 1 == (157496 if stem == "requests" else 280), "Incomplete split")


def build(root, chapters, files):
    root = root.resolve()
    archive = root.with_name(root.name + ".zip")
    check(not root.exists() and not archive.exists(), "Choose a new delivery folder to keep prior outputs")
    files["index.html"] = subprocess.check_output(
        ["node", str(SOURCE / "handbook.cjs")], input=json.dumps(chapters, ensure_ascii=False).encode(), cwd=OPS)
    check(files["index.html"].count(b'<section id="s') == len(chapters), "Missing HTML chapter")
    files["SHA256SUMS.txt"] = "".join(f"{sha(data)}  {name}\n" for name, data in sorted(files.items())).encode()
    root.mkdir(parents=True)
    with zipfile.ZipFile(archive, "x", compression=zipfile.ZIP_DEFLATED) as bundle:
        for name, data in sorted(files.items()):
            path = root / name
            path.parent.mkdir(exist_ok=True, parents=True)
            with path.open("xb") as out:
                out.write(data)
            bundle.writestr(root.name + "/" + name, data)
    with zipfile.ZipFile(archive) as bundle:
        check(len(files) == len(bundle.namelist()) and bundle.testzip() is None, "Archive verification failed")
        for name, data in files.items():
            check((root / name).read_bytes() == bundle.read(root.name + "/" + name) == data, "Mismatch " + name)
    print("PASS", len(files), "files and ZIP verified", archive, archive.stat().st_size)


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--build", type=Path, help="New folder and sibling ZIP. Without it only run offline checks.")
    args = cli.parse_args()
    subprocess.run([sys.executable, "-B", "-X", "utf8", str(OPS / "performance_report.py")], check=True)
    verify_records()
    chapters, files = materials()
    split_measurements(files, chapters[5]["folder"])
    if args.build:
        build(args.build, chapters, files)

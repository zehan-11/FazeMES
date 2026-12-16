"""Controlled end-to-end Log4j2 checks. Do not print login data, request bodies or raw log lines."""
import argparse
import json
import re
import time
import uuid
from urllib.request import Request

from verify import API, PROXY, LAB, USERS, check_instance, expect, http, login, request

BASE = "/infra/ops/logs/"
SEARCH, EXPORT = BASE + "search", BASE + "export"
LOG = LAB / "logs"
CATEGORIES = ("application", "access", "error", "performance", "alert")
ARCHIVE = re.compile(r"(?:application|access|error|performance|alert)-\d{4}-\d\d-\d\d-\d+\.log")
PATH = "/infra/ops/history"


def history(token, marker, metric, expected):
    # Only a controlled non-secret sentinel goes into the test cookie and query string.
    headers = {"tenant-id": "1", "Authorization": "Bearer " + token, "Cookie": "test=" + marker,
               "X-Trace-Id": "untrusted", "Accept": "application/json"}
    with http.open(Request(API + PATH + "?metric=" + metric + "&range=15m&probe=" + marker, headers=headers),
                   timeout=30) as reply:
        trace = reply.getheader("X-Trace-Id", "")
        expect(reply.status == 200 and json.load(reply)["code"] == expected, "Business response changed")
        expect(re.fullmatch("[0-9a-f]{32}", trace), "Missing server-generated trace ID")
        return trace


def checked_files(secrets):
    paths = [LOG / (name + ".log") for name in CATEGORIES]
    archives = [f for f in (LOG / "archive").glob("*.log") if ARCHIVE.fullmatch(f.name)]
    for path in paths + archives:
        expect(path.is_file() and not path.is_symlink(), "Missing or redirected log file")
        content = path.read_bytes()
        expect(not any(s in content for s in secrets), "Sensitive material found in " + path.name)
        for line in content.splitlines():
            row = json.loads(line)
            expect(path.stem.split("-")[0] == row["category"] and row["category"] in CATEGORIES
                   and row["instance"] == "ops-local-01", "Invalid log routing")
            expect(not set(row) & {"body", "headers", "params", "password", "token", "cookie"}, "Unexpected fields")
    return len(archives)


def verify(rollover):
    check_instance()
    marker = "ops-check-" + uuid.uuid4().hex
    secrets = [value.encode() for value in json.loads((LAB / "accounts.local.json").read_text()).values()]
    secrets.append(marker.encode())
    denial_start = int(time.time() * 1000) - 1000
    for endpoint in (SEARCH, EXPORT):
        request(endpoint, payload={}, expected=401)
    for user in USERS[1:]:
        with login(user) as token:
            secrets.append(token.encode())
            for endpoint in (SEARCH, EXPORT):
                request(endpoint, token, {}, expected=403)
                request(endpoint, token, {}, base=PROXY, expected=403)
    print("PASS log permission, anonymous denial and proxy checks")
    with login(USERS[0]) as token:
        secrets.append(token.encode())
        for endpoint in (SEARCH, EXPORT):
            denied = request(SEARCH, token, {"category": "access", "level": "WARN",
                                            "route": endpoint, "from": denial_start})
            expect({401, 403}.issubset({row["entry"].get("code") for row in denied["rows"]}),
                   "Rejected request must have its route and actual business code")
        print("PASS early security responses retain their actual 401/403 business codes")
        start = int(time.time() * 1000) - 1000
        good = history(token, marker, "cpu", 0)
        bad = history(token, marker, "unsupported", 400)
        expect(good != bad, "Trace IDs reused")
        query = {"traceId": bad, "pageSize": 100, "source": "all"}
        entries = {}
        for _ in range(8):
            result = request(SEARCH, token, query, base=PROXY)
            entries = {item["entry"]["category"]: item["entry"] for item in result["rows"]}
            if {"access", "error", "application"}.issubset(entries):
                break
            time.sleep(0.4)
        expect({"application", "access", "error"}.issubset(entries), "Incomplete trace: " + str(sorted(entries)))
        expect(all(v["traceId"] == bad for v in entries.values()), "Mixed traces")
        access = entries["access"]
        expect(access["httpStatus"] == 200 and access["code"] == 400 and access["durationMs"] >= 0
               and access["route"].endswith(PATH), "Incorrect HTTP status, business code or route")
        error = entries["error"]
        expect(error["rootCause"].endswith("ServiceException") and error["stack"], "Missing root cause or stack")
        verified = query | {"from": start, "to": result["until"], "category": "error", "level": "WARN",
                            "instance": "ops-local-01", "route": PATH, "keyword": "ServiceException"}
        matches = request(SEARCH, token, verified)
        expect(matches["total"] == 1, "Filters not applied")
        exported = request(EXPORT, token, verified)
        expect(exported["rows"] == matches["rows"], "Export mismatch")
        expect(not any(secret in json.dumps(exported, ensure_ascii=False).encode() for secret in secrets),
               "Sensitive export")
        for change in ({"level": "INFO"}, {"instance": "different"}, {"keyword": "no-match"},
                       {"route": "/none"}, {"from": 0, "to": start}):
            expect(request(SEARCH, token, verified | change)["total"] == 0, "Incorrect negative filter")
        for invalid in ({"source": "unknown"}, {"archive": "../server.log"}, {"pageSize": 200}, {"traceId": "short"}):
            request(SEARCH, token, invalid, expected=400)
        print("PASS HTTP 200/code 400, stack, root cause, trace, filters, export and invalid query rejection")
        if rollover:
            for _ in range(70):
                history(token, marker, "threads", 0)
            archive_page = request(SEARCH, token, {"source": "archive", "category": "access"})
            expect(archive_page["total"] and archive_page["archives"], "No access archive. Use -LogRollKiB 16")
            name = archive_page["rows"][0]["file"]
            records = request(SEARCH, token, {"source": "archive", "archive": name})["rows"]
            expect(records and all(row["file"] == name for row in records), "Archive selection mismatch")
            expect(request(SEARCH, token, {"category": "performance", "route": PATH})["total"] > 0,
                   "No slow request. Use -SlowMs 1")
            print("PASS rollover, named archive query and real duration threshold")
        page = request(SEARCH, token, {"category": "access", "pageSize": 2})
        second = request(SEARCH, token, {"category": "access", "pageSize": 2, "pageNo": 2, "to": page["until"]})
        expect(len(page["rows"]) == 2 and len(second["rows"]) == 2 and
               page["rows"][1]["entry"]["time"] >= second["rows"][0]["entry"]["time"], "Pagination mismatch")
        archives = checked_files(secrets)
        report = {"time": result["until"], "case": "Invalid metric", "traceId": bad, "categories": sorted(entries),
                  "httpStatus": 200, "code": 400, "rootCause": error["rootCause"], "frames": len(error["stack"]),
                  "archiveCount": archives, "rolloverTest": rollover, "exportMatched": True, "credentialsFound": False}
        file = "logs-rollover-verified.json" if rollover else "logs-verified.json"
        (LAB / file).write_text(json.dumps(report, indent=2), encoding="utf-8")
        print("PASS five file categories, pagination and redaction. Archive count:", archives)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--rollover", action="store_true")
    verify(parser.parse_args().rollover)

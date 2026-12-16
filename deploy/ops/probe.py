"""Independent local service probes. No process control, dynamic URLs or remote commands."""
import concurrent.futures
import json
import socket
import subprocess
import sys
import time
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import HTTPRedirectHandler, ProxyHandler, build_opener

from build import LAB, setup
from prepare import PORT, SCHEMA, TENANT

HOST = "127.0.0.1"
INSTANCE = "ops-local-01"
PERIOD = 5
QUEUE = LAB / "probe.pending.json"


class LocalOnly(HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise ValueError("Unexpected HTTP redirect")


def backend():
    with build_opener(ProxyHandler({}), LocalOnly()).open(
            "http://127.0.0.1:48086/admin-api/system/tenant/get-by-website?website=127.0.0.1:5186",
            timeout=2.5) as reply:
        body = json.loads(reply.read(65536))
        tenant = body.get("data") or {}
        return reply.status == 200 and body.get("code") == 0 and tenant.get("id") == 1 and tenant.get("name") == TENANT


def frontend():
    with socket.create_connection((HOST, 5186), timeout=1.5):
        return True


def redis():
    config = json.loads((LAB / "application-ops.yaml").read_text(encoding="utf-8"))
    password = config["spring"]["data"]["redis"]["password"].encode()
    return ping(6396, password)


def demo_redis():
    lines = (LAB / "demo-redis.conf").read_text(encoding="utf-8").splitlines()
    password = next((line[12:] for line in lines if line.startswith("requirepass ")), "")
    return len(password) == 48 and ping(6397, password.encode())


def ping(port, password):
    with socket.create_connection((HOST, port), timeout=1.5) as sock:
        sock.sendall(b"*2\r\n$4\r\nAUTH\r\n$" + str(len(password)).encode() + b"\r\n" + password
                     + b"\r\n*1\r\n$4\r\nPING\r\n")
        with sock.makefile("rb") as reader:
            return reader.readline(64) == b"+OK\r\n" and reader.readline(64) == b"+PONG\r\n"


def query(statement, timeout=2.5):
    cmd = ["mysql.exe", f"--defaults-file={LAB / 'ops.ini'}", "--protocol=tcp", "--host=" + HOST,
           f"--port={PORT}", "--user=ops", "--batch", "--skip-column-names", "--raw", "--connect-timeout=2", SCHEMA]
    result = subprocess.run(cmd, input=(statement + "\n").encode("utf-8"), stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL, timeout=timeout, check=True,
                            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return result.stdout.decode("utf-8").strip().replace("\r\r\n", "\n").replace("\r\n", "\n")


def mysql():
    statement = "SELECT @@port,DATABASE(),@@datadir,@@bind_address,1;"
    start = time.monotonic()
    reply = query(statement)
    # Retry an empty client pipe within the original deadline. Never accept an
    # identity mismatch or issue writes to an unverified database.
    remaining = 2.5 - (time.monotonic() - start)
    if not reply and remaining > 0:
        reply = query(statement, timeout=remaining)
    fields = reply.split("\t")
    return (len(fields) == 5 and fields[:2] == [str(PORT), SCHEMA]
            and Path(fields[2]).resolve() == LAB / "mysql" and fields[3:] == [HOST, "1"])


TARGETS = {"backend": backend, "frontend": frontend, "mysql": mysql, "redis": redis, "demoRedis": demo_redis}
REASONS = {"OK", "INVALID_RESPONSE", "TIMEOUT", "CONNECTION_FAILED", "HTTP_ERROR", "CHECK_FAILED"}


def measure(key):
    at = time.time_ns() // 1_000_000
    start = time.perf_counter()
    try:
        reason = "OK" if TARGETS[key]() else "INVALID_RESPONSE"
    except (socket.timeout, TimeoutError, subprocess.TimeoutExpired):
        reason = "TIMEOUT"
    except HTTPError:
        reason = "HTTP_ERROR"
    except (OSError, subprocess.CalledProcessError):
        reason = "CONNECTION_FAILED"
    except (ValueError, KeyError, TypeError, AttributeError):
        reason = "CHECK_FAILED"
    elapsed = round((time.perf_counter() - start) * 1000)
    return [key, at, elapsed, reason]


def save(rows):
    # Never treat queued files as SQL. Validate enums, convert timestamp/latency to integers.
    statements = ["START TRANSACTION;"]
    for key, at, ms, reason in rows:
        if key not in TARGETS or reason not in REASONS or type(at) is not int or type(ms) is not int:
            raise ValueError("Invalid sample")
        status = "UP" if reason == "OK" else "DOWN"
        statements.append(f"""
INSERT INTO infra_ops_service_check (tenant_id,service_id,checked_at,status,latency_ms,reason)
SELECT 1,s.id,FROM_UNIXTIME({at}/1000),'{status}',{ms},'{reason}'
FROM infra_ops_service s
WHERE s.tenant_id=1 AND s.instance_id='{INSTANCE}:{key}' AND s.enabled=1 AND s.deleted=0
AND NOT EXISTS (SELECT 1 FROM infra_ops_service_check c WHERE c.tenant_id=1
                AND c.service_id=s.id AND c.checked_at=FROM_UNIXTIME({at}/1000));""")
    if query("\n".join(statements) + "\nCOMMIT;\nSELECT 'ops_saved';", timeout=5) != "ops_saved":
        raise OSError("Missing commit acknowledgement")


def run():
    from retention import enforce

    pending = json.loads(QUEUE.read_text(encoding="ascii")) if QUEUE.exists() else []
    heartbeat = LAB / "probe.heartbeat"
    cleanup = None
    next_cleanup = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as workers:
        while True:
            start = time.monotonic()
            current = list(workers.map(measure, TARGETS))
            pending.extend(current)
            # A database outage must not wipe out the evidence. Retry a bounded batch on recovery.
            if any(key == "mysql" and reason == "OK" for key, _, _, reason in current):
                try:
                    save(pending[:240])
                    pending = pending[240:]
                except (OSError, subprocess.SubprocessError) as error:
                    print("Deferred service checks:", type(error).__name__, flush=True)
            if pending or QUEUE.exists():
                temp = QUEUE.with_suffix(".part")
                temp.write_text(json.dumps(pending), encoding="ascii")
                temp.replace(QUEUE)
            heartbeat.write_text(str(len(pending)), encoding="ascii")
            if cleanup is not None and cleanup.done():
                try:
                    stats = cleanup.result()
                    print("Retention completed:", stats, flush=True)
                except Exception as error:
                    print("Retention deferred:", type(error).__name__, flush=True)
                cleanup = None
            if not pending and cleanup is None and start >= next_cleanup:
                next_cleanup = start + 3600
                cleanup = workers.submit(enforce)
            time.sleep(max(0, PERIOD - (time.monotonic() - start)))


if __name__ == "__main__":
    setup()
    if len(sys.argv) != 2 or Path(sys.argv[1]).resolve() != LAB:
        raise SystemExit("This probe is restricted to the isolated operations instance")
    run()

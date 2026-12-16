"""Retention for this isolated instance. Running the CLI only previews eligible records."""
import json
import re
import time

from build import LAB, setup
from probe import INSTANCE, TARGETS, mysql, query

MAX_BYTES = 200 * 1024 * 1024
WEEK = 7 * 86400
ARCHIVE = LAB / "logs/archive"
ARCHIVE_NAME = re.compile(r"(?:application|access|error|performance|alert)-\d{4}-\d{2}-\d{2}-\d{1,12}\.log")


def windows():
    services = ",".join(f"'{INSTANCE}:{name}'" for name in TARGETS)
    for table, seconds in (("metric", 5), ("database", 10)):
        for interval, cutoff in ((seconds, "24 HOUR"), (60, "30 DAY")):
            yield f"{table}_{interval}s", f"""infra_ops_{table}_snapshot
                WHERE tenant_id=1 AND instance_id='{INSTANCE}' AND interval_seconds={interval}
                AND sampled_at < NOW(3) - INTERVAL {cutoff}"""
    yield "api_60s", f"""infra_ops_api_statistics
        WHERE tenant_id=1 AND instance_id='{INSTANCE}' AND window_start < NOW(3) - INTERVAL 30 DAY"""
    yield "service_check", f"""infra_ops_service_check
        WHERE tenant_id=1 AND service_id IN (SELECT id FROM infra_ops_service
            WHERE tenant_id=1 AND instance_id IN ({services}))
        AND checked_at < NOW(3) - INTERVAL 7 DAY"""


def counts():
    if not mysql():
        raise RuntimeError("Cannot verify isolated MySQL")
    selects = [f"SELECT '{name}',COUNT(*) FROM {scope}" for name, scope in windows()]
    rows = query(" UNION ALL ".join(selects) + ";", timeout=15).splitlines()
    if len(rows) != len(selects):
        raise RuntimeError("Incomplete count result")
    return {name: int(n) for name, n in (row.split("\t") for row in rows)}


def select_expired(files, now):
    """Input tuples are (last modified, size, path). Preserve the newest files first."""
    total = sum(size for _, size, _ in files)
    expired = []
    for modified, size, path in sorted(files):
        if modified >= now - WEEK and total <= MAX_BYTES:
            break
        expired.append(path)
        total -= size
    return expired


def expired_archives():
    setup()
    if not ARCHIVE.exists():
        return []
    if ARCHIVE.is_symlink() or ARCHIVE.is_junction() or ARCHIVE.resolve() != ARCHIVE:
        raise RuntimeError("Unexpected archive path")
    files = []
    for file in ARCHIVE.iterdir():
        if (ARCHIVE_NAME.fullmatch(file.name) and file.is_file() and not file.is_symlink()
                and not file.is_junction() and file.resolve() == file):
            stat = file.stat()
            files.append((stat.st_mtime, stat.st_size, file))
    return select_expired(files, time.time())


def enforce():
    """Called by the lab probe only. Bound each SQL transaction and recheck the age at write time."""
    expired = counts()
    removed = 0
    for name, scope in windows():
        remaining = expired[name]
        while remaining > 0:
            batch = min(remaining, 2000)
            affected = int(query(f"DELETE FROM {scope} LIMIT {batch}; SELECT ROW_COUNT();", timeout=15))
            removed += affected
            if affected < batch:
                break
            remaining -= affected
    files = expired_archives()
    for file in files:
        if file.resolve() != file or file.parent != ARCHIVE or file.is_symlink() or not ARCHIVE_NAME.fullmatch(file.name):
            raise RuntimeError("Unexpected archive path")
        file.unlink()
    return {"rows": removed, "archives": len(files)}


if __name__ == "__main__":
    setup()
    print(json.dumps({"instanceId": INSTANCE, "readOnly": True, "expired": counts(),
                      "expiredArchives": len(expired_archives())}, indent=2))

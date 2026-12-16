"""Read-only counts for the lab's configured retention windows. No cleanup operation."""
import json

from build import setup
from probe import INSTANCE, TARGETS, mysql, query


def counts():
    if not mysql():
        raise RuntimeError("Cannot verify isolated MySQL")
    services = ",".join(f"'{INSTANCE}:{name}'" for name in TARGETS)
    selects = []
    for table, seconds in (("metric", 5), ("database", 10)):
        for interval, cutoff in ((seconds, "24 HOUR"), (60, "30 DAY")):
            selects.append(f"""
                SELECT '{table}_{interval}s',COUNT(*) FROM infra_ops_{table}_snapshot
                WHERE tenant_id=1 AND instance_id='{INSTANCE}' AND interval_seconds={interval}
                  AND sampled_at < NOW(3) - INTERVAL {cutoff}""")
    selects.append(f"""
        SELECT 'service_check',COUNT(*) FROM infra_ops_service_check c
        JOIN infra_ops_service s ON c.service_id=s.id AND c.tenant_id=s.tenant_id
        WHERE c.tenant_id=1 AND s.instance_id IN ({services})
          AND c.checked_at < NOW(3) - INTERVAL 7 DAY""")
    rows = query(" UNION ALL ".join(selects) + ";", timeout=15).splitlines()
    if len(rows) != len(selects):
        raise RuntimeError("Incomplete count result")
    return {name: int(n) for name, n in (row.split("\t") for row in rows)}


if __name__ == "__main__":
    setup()
    print(json.dumps({"instanceId": INSTANCE, "readOnly": True, "expired": counts()}, indent=2))

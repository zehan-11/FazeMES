"""Exercise the real lab predicates on connection-local tables. No persistent rows are touched."""
import re
import uuid

from prepare import check_instance, sql
from probe import INSTANCE
from retention import windows
from verify import expect


def verify():
    check_instance()
    prefix = "tmp_retention_" + uuid.uuid4().hex[:10] + "_"
    statements = []
    for key, step in (("metric", 5), ("database", 10)):
        name = prefix + key + "_snapshot"
        statements.extend([f"""CREATE TEMPORARY TABLE {name} (
            id INT, tenant_id INT, instance_id VARCHAR(80), interval_seconds INT, sampled_at DATETIME(3));""",
            f"""INSERT INTO {name} VALUES
            (1,1,'{INSTANCE}',{step},NOW(3) - INTERVAL 25 HOUR),
            (2,1,'{INSTANCE}',{step},NOW(3) - INTERVAL 23 HOUR),
            (3,1,'{INSTANCE}',60,NOW(3) - INTERVAL 31 DAY),
            (4,1,'{INSTANCE}',60,NOW(3) - INTERVAL 29 DAY),
            (5,2,'{INSTANCE}',{step},NOW(3) - INTERVAL 25 HOUR),
            (6,1,'other',{step},NOW(3) - INTERVAL 25 HOUR);"""])
    statements.extend([f"""CREATE TEMPORARY TABLE {prefix}api_statistics (
        id INT, tenant_id INT, instance_id VARCHAR(80), window_start DATETIME);""",
        f"""INSERT INTO {prefix}api_statistics VALUES
        (1,1,'{INSTANCE}',NOW() - INTERVAL 31 DAY), (2,1,'{INSTANCE}',NOW() - INTERVAL 29 DAY),
        (3,2,'{INSTANCE}',NOW() - INTERVAL 31 DAY), (4,1,'other',NOW() - INTERVAL 31 DAY);""",
        f"""CREATE TEMPORARY TABLE {prefix}service (
        id INT, tenant_id INT, instance_id VARCHAR(80));""",
        f"""INSERT INTO {prefix}service VALUES (1,1,'{INSTANCE}:backend'),(2,1,'other:backend');""",
        f"""CREATE TEMPORARY TABLE {prefix}service_check (
        id INT, tenant_id INT, service_id INT, checked_at DATETIME(3));""",
        f"""INSERT INTO {prefix}service_check VALUES
        (1,1,1,NOW(3) - INTERVAL 8 DAY), (2,1,1,NOW(3) - INTERVAL 6 DAY),
        (3,2,1,NOW(3) - INTERVAL 8 DAY), (4,1,2,NOW(3) - INTERVAL 8 DAY);"""])
    for _, scope in windows():
        target = scope.replace("infra_ops_", prefix)
        expect(re.match(prefix + r"(metric_snapshot|database_snapshot|api_statistics|service_check)\s+WHERE", target)
               and "infra_ops_" not in target and ";" not in target, "Unexpected temporary scope")
        statements.append(f"DELETE FROM {target} LIMIT 2000; SELECT ROW_COUNT();")
    for table in ("metric_snapshot", "database_snapshot", "api_statistics", "service_check"):
        statements.append(f"SELECT GROUP_CONCAT(id ORDER BY id) FROM {prefix}{table};")
    results = sql("\n".join(statements), "temporary retention verification")
    expect(results.split() == ["1"] * 6 + ["2,4,5,6", "2,4,5,6", "2,3,4", "2,3,4"], "Unexpected retention boundary")
    print("PASS 6 expired samples selected, 14 recent or out-of-scope rows retained in temporary tables")


if __name__ == "__main__":
    verify()

"""Unit tests use no sockets, login sessions, database writes or target changes."""
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import patch

import probe
import retention


class ProbeTests(unittest.TestCase):
    @patch("probe.query")
    def test_empty_client_result_retries_within_deadline(self, query):
        query.side_effect = ["", f"{probe.PORT}\t{probe.SCHEMA}\t{probe.LAB / 'mysql'}\t127.0.0.1\t1"]
        self.assertTrue(probe.mysql())
        self.assertEqual(query.call_count, 2)
        self.assertLessEqual(query.call_args.kwargs["timeout"], 2.5)

    @patch("probe.query")
    def test_unexpected_instance_is_rejected(self, query):
        query.return_value = f"{probe.PORT}\tother\t{probe.LAB / 'mysql'}\t127.0.0.1\t1"
        self.assertFalse(probe.mysql())
        query.assert_called_once()

    @patch("probe.query", return_value="")
    def test_unconfirmed_write_is_not_acknowledged(self, query):
        with self.assertRaises(OSError):
            probe.save([["redis", 1000, 10, "OK"]])
        query.assert_called_once()
        self.assertIn("NOT EXISTS", query.call_args.args[0])

    @patch("probe.query")
    def test_invalid_queued_rows_never_reach_mysql(self, query):
        for row in (["missing", 1, 2, "OK"], ["redis", 1, 2, "unknown"], ["mysql", "1", 2, "OK"]):
            with self.assertRaises(ValueError):
                probe.save([row])
        query.assert_not_called()

    @patch("retention.mysql", return_value=True)
    @patch("retention.query")
    def test_retention_only_counts_expired_samples(self, query, _mysql):
        query.return_value = "metric_5s\t2\nmetric_60s\t1\ndatabase_10s\t4\ndatabase_60s\t3\napi_60s\t1\nservice_check\t5"
        self.assertEqual(sum(retention.counts().values()), 16)
        statement = query.call_args.args[0]
        self.assertEqual(statement.count("COUNT(*)"), 6)
        self.assertNotRegex(statement, r"(?i)\b(DELETE|UPDATE|TRUNCATE|DROP|INSERT)\b")
        for window in ("24 HOUR", "30 DAY", "7 DAY"):
            self.assertIn("INTERVAL " + window, statement)

    def test_archive_selection_obeys_age_and_total_capacity(self):
        now = retention.WEEK + 100
        files = [(99, 1, "expired"), (100, 1, "oldest"), (now, retention.MAX_BYTES, "newest")]
        self.assertEqual(retention.select_expired(files, now), ["expired", "oldest"])
        self.assertEqual(retention.select_expired([(100, retention.MAX_BYTES, "boundary")], now), [])
        self.assertIsNone(retention.ARCHIVE_NAME.fullmatch("application.log"))
        self.assertIsNone(retention.ARCHIVE_NAME.fullmatch("server.log.2026-12-01.1.log"))
        self.assertIsNotNone(retention.ARCHIVE_NAME.fullmatch("access-2026-12-01-1.log"))

    @patch("retention.setup")
    @patch("retention.counts", return_value={name: 0 for name, _ in retention.windows()})
    def test_archive_cleanup_ignores_active_files_and_other_names(self, _counts, _setup):
        with tempfile.TemporaryDirectory() as folder:
            archive = Path(folder).resolve()
            old = time.time() - retention.WEEK - 60
            expired = "access-2026-12-01-1.log"
            recent = "application-2026-12-16-1.log"
            untouched = {"access.log", "other-2026-12-01-1.log", "report.json"}
            for name in untouched | {expired, recent}:
                path = archive / name
                path.write_bytes(b"test")
                if name != recent:
                    os.utime(path, (old, old))
            with patch.object(retention, "ARCHIVE", archive):
                self.assertEqual(retention.enforce(), {"rows": 0, "archives": 1})
                self.assertEqual({p.name for p in archive.iterdir()}, untouched | {recent})
                self.assertEqual(retention.enforce(), {"rows": 0, "archives": 0})

    @patch("retention.expired_archives", return_value=[])
    @patch("retention.query", side_effect=["2000", "1", "1", "1"])
    @patch("retention.counts", return_value={"metric_5s": 2001, "metric_60s": 0, "database_10s": 0,
                                            "database_60s": 0, "api_60s": 1, "service_check": 1})
    def test_retention_limits_every_write_to_an_expired_lab_scope(self, _counts, query, _archives):
        self.assertEqual(retention.enforce(), {"rows": 2003, "archives": 0})
        self.assertEqual(query.call_count, 4)
        for call in query.call_args_list:
            sql = call.args[0]
            self.assertIn("tenant_id=1", sql)
            self.assertIn(probe.INSTANCE, sql)
            self.assertIn("NOW(3) - INTERVAL", sql)
            self.assertRegex(sql, r"LIMIT (1|2000);")
            self.assertNotRegex(sql, r"alert|diagnosis|report|system_|mes_")


if __name__ == "__main__":
    unittest.main()

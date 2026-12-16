"""Unit tests use no sockets, login sessions, database writes or target changes."""
import unittest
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
        query.return_value = "metric_5s\t2\nmetric_60s\t1\ndatabase_10s\t4\ndatabase_60s\t3\nservice_check\t5"
        self.assertEqual(sum(retention.counts().values()), 15)
        statement = query.call_args.args[0]
        self.assertEqual(statement.count("COUNT(*)"), 5)
        self.assertNotRegex(statement, r"(?i)\b(DELETE|UPDATE|TRUNCATE|DROP|INSERT)\b")
        for window in ("24 HOUR", "30 DAY", "7 DAY"):
            self.assertIn("INTERVAL " + window, statement)


if __name__ == "__main__":
    unittest.main()

#!/usr/bin/env python3
"""Unit tests for T28 backup/restore safety guards and secret redaction."""

from __future__ import annotations

import unittest

import db_backup_restore as dbr


class DbBackupRestoreUnitTests(unittest.TestCase):
    def test_rejects_benchmark_and_system_databases(self) -> None:
        for forbidden in (
            "heartlink_t25_abc123",
            "heartlink_bench",
            "kaggle_benchmark_db",
            "heartlink_t19_matrix",
            "heartlink_t20_probe",
            "postgres",
        ):
            with self.assertRaisesRegex(dbr.BackupRestoreError, r"\[T28-DB-GUARD\]"):
                dbr.validate_db_name(forbidden, "backup source")

    def test_allows_isolated_staging_database_names(self) -> None:
        dbr.validate_db_name("heartlink_staging", "backup source")
        dbr.validate_distinct_restore_target("heartlink_staging", "heartlink_staging_restored_20261212")

    def test_rejects_in_place_restore_onto_same_source_database(self) -> None:
        with self.assertRaisesRegex(dbr.BackupRestoreError, "Refusing in-place overwrite"):
            dbr.validate_distinct_restore_target("heartlink_staging", "heartlink_staging")

    def test_redacts_secrets_in_command_journal(self) -> None:
        journal = dbr.CommandJournal(secrets_to_redact=["super-secret-db-pass", "jwt-secret-key-32b"])
        journal.record(
            "demo_step",
            "PGPASSWORD=super-secret-db-pass pg_dump -d heartlink_staging",
            "2026-12-12T05:00:00Z",
            "2026-12-12T05:00:01Z",
            120.0,
            0,
            "JWT=jwt-secret-key-32b",
        )
        rendered = journal.render_log_lines()
        self.assertNotIn("super-secret-db-pass", rendered)
        self.assertNotIn("jwt-secret-key-32b", rendered)
        self.assertIn("[REDACTED]", rendered)


if __name__ == "__main__":
    unittest.main()


#!/usr/bin/env python3
"""Unit and negative-case tests for T25-B query-plan and evidence validator."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import shutil
import tempfile
import unittest

import audit_t25b_query_plans_and_evidence as t25b


HEARTLINK_DIR = Path(__file__).resolve().parent.parent
REPO_ROOT = HEARTLINK_DIR.parent
REAL_BUNDLE = HEARTLINK_DIR / "benchmark/results/t25-final"


def recompute_manifest(bundle: Path) -> None:
    hashes = {}
    for path in sorted(bundle.iterdir(), key=lambda p: p.name):
        if path.is_file() and path.name != "evidence_manifest.json":
            with path.open("rb") as fh:
                hashes[path.name] = hashlib.file_digest(fh, "sha256").hexdigest()
    (bundle / "evidence_manifest.json").write_bytes((json.dumps(hashes, indent=2) + "\n").encode("utf-8"))


class AuditT25BTests(unittest.TestCase):
    def test_real_t25_bundle_passes_all_gates(self) -> None:
        index = t25b.audit_bundle(REAL_BUNDLE, HEARTLINK_DIR, REPO_ROOT)
        self.assertEqual(index["reconciliation_summary"]["raw_request_records"], 944810)
        self.assertEqual(index["reconciliation_summary"]["summary_rows"], 54)
        self.assertEqual(index["reconciliation_summary"]["explain_plan_files"], 9)
        self.assertTrue(index["recommendation_query_plan_audit"]["cold_vs_resume_strictly_separated"])
        self.assertTrue(index["index_hygiene_gate"]["no_unproven_index_added"])

    def test_detects_missing_resume_query_plan(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            copied = Path(tmp) / "bundle"
            shutil.copytree(REAL_BUNDLE, copied)
            (copied / "phase2-2-resume-plan.json").unlink()
            recompute_manifest(copied)
            with self.assertRaises(t25b.AuditError):
                t25b.audit_bundle(copied, HEARTLINK_DIR, None)

    def test_detects_cold_resume_conflation_in_cold_plan(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            copied = Path(tmp) / "bundle"
            shutil.copytree(REAL_BUNDLE, copied)
            # Overwrite phase2-1-cold-plan.json with a resume plan (illegal cold/resume conflation!)
            shutil.copyfile(copied / "phase2-1-resume-plan.json", copied / "phase2-1-cold-plan.json")
            recompute_manifest(copied)
            with self.assertRaisesRegex(t25b.AuditError, "cold/resume conflation"):
                t25b.audit_bundle(copied, HEARTLINK_DIR, None)

    def test_detects_manifest_sha256_tampering(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            copied = Path(tmp) / "bundle"
            shutil.copytree(REAL_BUNDLE, copied)
            p = copied / "phase2-1-chat.json"
            data = json.loads(p.read_text(encoding="utf-8"))
            data["note"] = "tampered"
            p.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
            with self.assertRaisesRegex(t25b.AuditError, "SHA-256 mismatch"):
                t25b.audit_bundle(copied, HEARTLINK_DIR, None)

    def test_detects_unproven_index_in_migrations(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            fake_hl = Path(tmp) / "heartlink"
            (fake_hl / "src/main/resources/db").mkdir(parents=True)
            shutil.copytree(HEARTLINK_DIR / "src/main/resources/db/migration", fake_hl / "src/main/resources/db/migration")
            (fake_hl / "src/main/java/com/example/heartlink/repository").mkdir(parents=True)
            shutil.copyfile(
                HEARTLINK_DIR / "src/main/java/com/example/heartlink/repository/UserRepository.java",
                fake_hl / "src/main/java/com/example/heartlink/repository/UserRepository.java",
            )
            v3 = fake_hl / "src/main/resources/db/migration/V3__create_swipe_idempotency_keys.sql"
            v3.write_text(
                v3.read_text(encoding="utf-8") + "\nCREATE INDEX idx_unproven_users_bio ON users (name);\n",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(t25b.AuditError, "Unapproved/unproven database index"):
                t25b.check_migrations_and_repository_queries(fake_hl)


if __name__ == "__main__":
    unittest.main()


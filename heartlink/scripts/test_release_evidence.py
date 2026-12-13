"""Reject incomplete or mismatched release evidence."""

import json
from pathlib import Path
import tempfile
import unittest

from release_evidence import build_index


class ReleaseEvidenceTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.staging = self.root / "smoke.json"
        self.recovery = self.root / "release.json"
        self.staging.write_text(json.dumps({"state": "passed", "cleanup": "passed",
                                           "revision": "abc", "image_id": "sha256:one"}))
        self.recovery.write_text(json.dumps({"state": "passed", "cleanup": "passed", "images": {
            "candidate": {"revision": "abc", "image_id": "sha256:one"}}}))
        for name, count in (("surefire", 78), ("failsafe", 71)):
            directory = self.root / f"{name}-reports"
            directory.mkdir()
            (directory / "TEST-example.xml").write_text(f'<testsuite tests="{count}" failures="0" errors="0" skipped="0"/>')

    def test_accepts_complete_evidence_and_hashes_inputs(self):
        result = build_index(self.staging, self.recovery, self.root)
        self.assertEqual("passed", result["status"])
        self.assertEqual(4, len(result["files"]))

    def test_rejects_different_image(self):
        document = json.loads(self.staging.read_text())
        document["image_id"] = "sha256:other"
        self.staging.write_text(json.dumps(document))
        with self.assertRaisesRegex(RuntimeError, "different candidates"):
            build_index(self.staging, self.recovery, self.root)

    def test_rejects_skipped_integration_tests(self):
        (self.root / "failsafe-reports/TEST-example.xml").write_text('<testsuite tests="71" skipped="1"/>')
        with self.assertRaisesRegex(RuntimeError, "test gate failed"):
            build_index(self.staging, self.recovery, self.root)

    def test_rejects_missing_reports(self):
        (self.root / "failsafe-reports/TEST-example.xml").unlink()
        with self.assertRaisesRegex(RuntimeError, "Missing failsafe"):
            build_index(self.staging, self.recovery, self.root)

    def test_rejects_failed_cleanup(self):
        document = json.loads(self.recovery.read_text())
        document["cleanup"] = "failed"
        self.recovery.write_text(json.dumps(document))
        with self.assertRaisesRegex(RuntimeError, "T32 did not pass"):
            build_index(self.staging, self.recovery, self.root)


if __name__ == "__main__":
    unittest.main()

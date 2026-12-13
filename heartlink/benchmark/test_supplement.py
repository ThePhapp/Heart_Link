"""Reject incomplete supplemental benchmark evidence before reporting improvements."""

import tempfile
import json
from pathlib import Path
import unittest

from summarize_supplement import validate


class SupplementTests(unittest.TestCase):
    def test_complete_raw_evidence_and_corruption(self):
        rows, raw = [], []
        for version in ('main', 'candidate'):
            for run in (1, 2, 3):
                for case, kind in (('correctness', 'swipe'), ('uniform', 'swipe'),
                                   ('hot', 'swipe'), ('mixed', 'swipe'), ('mixed', 'chat_read')):
                    group = dict(version=version, run=run, case=case, kind=kind)
                    status = 200 if kind == 'chat_read' else 201
                    raw.append({**group, 'status': status, 'latency_ms': 5})
                    rows.append({**group, 'status_counts': {str(status): 1},
                                 'requests': 1, 'seconds': 30, 'successful_rps': 1 / 30, 'p95_ms': 5})
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory)
            (path / 'raw_requests.json').write_text(json.dumps(raw))
            self.assertEqual(30, validate(path, rows))
            for invalid_duration in (0, 29, 38, float('nan'), float('inf')):
                rows[1]['seconds'] = invalid_duration
                with self.assertRaisesRegex(ValueError, 'duration'):
                    validate(path, rows)
            rows[1]['seconds'] = 30
            for invalid_latency in (-1, float('nan'), float('inf')):
                raw[0]['latency_ms'] = invalid_latency
                (path / 'raw_requests.json').write_text(json.dumps(raw))
                with self.assertRaisesRegex(ValueError, 'latency'):
                    validate(path, rows)
            raw[0]['latency_ms'] = 5
            (path / 'raw_requests.json').write_text(json.dumps(raw))
            rows[0]['p95_ms'] = 10
            with self.assertRaisesRegex(ValueError, 'p95'):
                validate(path, rows)
            rows[0]['p95_ms'] = 5
            raw[0]['status'] = 500
            (path / 'raw_requests.json').write_text(json.dumps(raw))
            with self.assertRaisesRegex(ValueError, 'response counts'):
                validate(path, rows)
            raw[0]['status'] = 201
            raw[1]['status'] = 0
            rows[1]['status_counts'] = {'0': 1}
            rows[1]['successful_rps'] = 0
            (path / 'raw_requests.json').write_text(json.dumps(raw))
            with self.assertRaisesRegex(ValueError, 'response counts'):
                validate(path, rows)
            self.assertEqual(30, validate(path, rows, allow_transport_errors=True))

    def test_partial_run_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(ValueError, 'three complete'):
                validate(Path(directory), [])

    def test_duplicate_groups_are_rejected(self):
        row = {'version': 'main', 'run': 1, 'case': 'uniform', 'kind': 'swipe'}
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(ValueError, 'three complete'):
                validate(Path(directory), [row] * 30)


if __name__ == '__main__':
    unittest.main()

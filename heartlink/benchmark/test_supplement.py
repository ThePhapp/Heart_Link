"""Reject incomplete supplemental benchmark evidence before reporting improvements."""

import tempfile
from pathlib import Path
import unittest

from summarize_supplement import validate


class SupplementTests(unittest.TestCase):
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

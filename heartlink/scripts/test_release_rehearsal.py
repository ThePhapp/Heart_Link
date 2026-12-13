"""Guard restore parity against data, schema and sequence corruption."""

import copy
import unittest

from release_rehearsal import PARITY_FIELDS, assert_parity


class ReleaseRehearsalTests(unittest.TestCase):
    def test_accepts_identical_snapshot_from_different_database(self):
        before = {field: {"value": 1} for field in PARITY_FIELDS}
        after = copy.deepcopy(before)
        before["database"] = "source"
        after["database"] = "restored"
        assert_parity(before, after)

    def test_rejects_each_corrupt_parity_field(self):
        before = {field: {"value": 1} for field in PARITY_FIELDS}
        for field in PARITY_FIELDS:
            with self.subTest(field=field):
                after = copy.deepcopy(before)
                after[field] = {"value": 2}
                with self.assertRaisesRegex(RuntimeError, field):
                    assert_parity(before, after)


if __name__ == "__main__":
    unittest.main()

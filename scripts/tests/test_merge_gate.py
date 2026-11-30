import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("merge_gate", Path(__file__).parents[2] / "ci/merge-gate.py")
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)


class MergeGateTest(unittest.TestCase):
    def valid(self):
        return {job: {"result": "success"} for job in gate.REQUIRED}

    def test_all_success(self):
        self.assertTrue(gate.evaluate(self.valid()))

    def test_one_failure(self):
        needs = self.valid(); needs["quality"]["result"] = "failure"
        self.assertFalse(gate.evaluate(needs))

    def test_multiple_failures(self):
        needs = self.valid()
        for job in ("quality", "contract"):
            needs[job]["result"] = "failure"
        self.assertFalse(gate.evaluate(needs))

    def test_skip_cancel_timeout_and_unknown_never_pass(self):
        for result in ("skipped", "cancelled", "timed_out", "neutral", "", None):
            with self.subTest(result=result):
                needs = self.valid(); needs["integration"]["result"] = result
                self.assertFalse(gate.evaluate(needs))

    def test_missing_dependency(self):
        needs = self.valid(); del needs["contract"]
        self.assertFalse(gate.evaluate(needs))

    def test_missing_result(self):
        needs = self.valid(); needs["integration"] = {}
        self.assertFalse(gate.evaluate(needs))

    def test_untracked_extra_dependency(self):
        needs = self.valid(); needs["unchecked"] = {"result": "failure"}
        self.assertFalse(gate.evaluate(needs))

    def test_malformed_payload(self):
        for needs in (None, [], "success", {}):
            self.assertFalse(gate.evaluate(needs))


if __name__ == "__main__":
    unittest.main()

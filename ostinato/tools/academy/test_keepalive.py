"""Tests for keepalive.py's checks: python3 -m unittest tools/academy/test_keepalive.py"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keepalive  # noqa: E402


class Stranded(unittest.TestCase):
    ON = {"id": "G1", "connected": True}
    OFF = {"id": "G2", "connected": False}

    def test_some_on_is_fine_and_clears_the_mark(self):
        self.assertEqual((False, None), keepalive.stranded([self.ON, self.OFF], 100.0, 500.0))

    def test_all_off_is_restarted_only_after_the_grace(self):
        restart, since = keepalive.stranded([self.OFF, self.OFF], None, 1000.0)
        self.assertEqual((False, 1000.0), (restart, since))
        self.assertEqual((False, 1000.0), keepalive.stranded([self.OFF], since, 1030.0))
        self.assertEqual((True, 1000.0), keepalive.stranded([self.OFF], since, 1060.0))

    def test_no_bots_is_not_stranded(self):
        self.assertEqual((False, None), keepalive.stranded([], None, 5.0))

    def test_connected_counts(self):
        self.assertEqual(1, keepalive.connected([self.ON, self.OFF, "junk"]))


class NextPart(unittest.TestCase):
    def test_a_finished_run_counts_every_stage_done(self):
        with tempfile.TemporaryDirectory() as tmp:
            master = os.path.join(tmp, "master.json")
            with open(master, "w") as f:
                json.dump({"stages": [{"mode": "tune"}, {"mode": "eval"}]}, f)
            part = os.path.join(tmp, "runs", "r")
            os.makedirs(part)
            with open(os.path.join(part, "plan.json"), "w") as f:
                json.dump({"stages": [{"mode": "tune", "_stage": 0}, {"mode": "eval", "_stage": 1}]}, f)
            with open(os.path.join(part, "matrix.jsonl"), "w") as f:
                for i in range(2):
                    f.write(json.dumps({"index": i, "state": "done"}) + "\n")
            run = {"runId": "r", "dir": os.path.join(tmp, "runs"), "masterPlan": master}
            self.assertEqual((None, 2, 2), keepalive.next_part(run))


if __name__ == "__main__":
    unittest.main()

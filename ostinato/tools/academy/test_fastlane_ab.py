import gzip
import math
import os
import tempfile
import unittest

import fastlane_ab as ab


class StatsTest(unittest.TestCase):
    def test_mean_ci_matches_hand_value(self):
        m, lo, hi = ab.mean_ci([1.0, 2.0, 3.0, 4.0])
        self.assertAlmostEqual(m, 2.5)
        half = ab.Z * math.sqrt(5 / 3) / 2  # sd = sqrt(5/3), n = 4
        self.assertAlmostEqual(lo, 2.5 - half)
        self.assertAlmostEqual(hi, 2.5 + half)

    def test_wilson_stays_inside_zero_one(self):
        p, lo, hi = ab.wilson(6, 6)
        self.assertEqual(p, 1.0)
        self.assertLess(lo, 1.0)
        self.assertLessEqual(hi, 1.0 + 1e-12)
        p, lo, hi = ab.wilson(0, 10)
        self.assertGreaterEqual(lo, -1e-12)
        self.assertGreater(hi, 0.0)

    def test_rate_ratio_and_significance(self):
        r, lo, hi = ab.rate_ratio_ci(100, 3600, 400, 3600)
        self.assertAlmostEqual(r, 4.0)
        self.assertTrue(ab.significant(lo, hi, 1.0))
        r, lo, hi = ab.rate_ratio_ci(100, 3600, 105, 3600)
        self.assertFalse(ab.significant(lo, hi, 1.0))

    def test_difference_holding_zero_is_not_significant(self):
        d, lo, hi = ab.diff_ci([1.0, 2.0, 3.0] * 10, [1.1, 2.0, 2.9] * 10)
        self.assertFalse(ab.significant(lo, hi))
        d, lo, hi = ab.prop_diff_ci(10, 100, 60, 100)
        self.assertTrue(ab.significant(lo, hi))


class LogTest(unittest.TestCase):
    def test_acs_fight_parsed_and_flagged_fights_dropped(self):
        lines = [
            "@55 acs-fight ctx=sword/player stance=base has=- end=win wall=54 n=54 score=0.239 foes=1.000 mine=0.761 "
            "least=0.19 kills=1 spent=0\n",
            "@60 acs-fight ctx=sword/player stance=base has=- end=draw wall=60 n=60 score=0.0 foes=0 mine=0 least=1 "
            "kills=0 spent=0 unsynced\n",
            "@61 acs ctx=sword/player set=base n=20\n",
        ]
        with tempfile.TemporaryDirectory() as d:
            p = os.path.join(d, "fight-x.log.gz")
            with gzip.open(p, "wt", encoding="utf-8") as f:
                f.writelines(lines)
            self.assertEqual(ab.list_logs(d), {p})
            rows = ab.fights_in([p])
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["end"], "win")
        self.assertAlmostEqual(rows[0]["score"], 0.239)
        self.assertAlmostEqual(rows[0]["wall"], 54.0)


class SummaryTest(unittest.TestCase):
    def test_rate_uses_wall_seconds_not_academy_game_time(self):
        # In-process lockstep: 60 matches took 12 s of wall time but 93 s of game time.
        rec = {"pollWallSecs": 12.0, "fights": [],
               "cells": [{"matches": 60, "decided": 60, "timeouts": 0, "durationMs": 93000}]}
        s = ab.summary(rec)
        self.assertAlmostEqual(s["secs"], 12.0)
        self.assertAlmostEqual(s["gameSecs"], 93.0)


if __name__ == "__main__":
    unittest.main()

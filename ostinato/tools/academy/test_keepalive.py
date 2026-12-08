#!/usr/bin/env python3
"""Tests for keepalive.py: its checks, and its fleet command (a Paper config keeps its RCON wiring, an in-process
config runs the vanilla server inside the fleet and hands it no password).
Run: python3 -m unittest tools/academy/test_keepalive.py"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keepalive  # noqa: E402


def cfg(**top):
    c = {"java": "java",
         "paper": {"serverPort": 25566, "rconPort": 25576},
         "fleet": {"controlPort": 18085, "bots": 8, "xmx": "3g", "configRoot": "cfg", "props": {"a.b": 1}}}
    c.update(top)
    return c


def flag(cmd, name):
    return [cmd[i + 1] for i, v in enumerate(cmd) if v == name]


class FleetCommand(unittest.TestCase):
    def test_paper_mode_points_the_fleet_at_paper_and_passes_the_password(self):
        os.environ["OSTINATO_RCON_PASSWORD"] = "x-test-only"
        cmd, env = keepalive.fleet_command(cfg(), "cp.jar", 18085)
        self.assertEqual(flag(cmd, "--port"), ["25566"])
        self.assertEqual(flag(cmd, "--server"), [])
        self.assertEqual(env, {"OSTINATO_RCON_PASSWORD": "x-test-only"})
        self.assertIn("-Da.b=1", cmd)

    def test_inprocess_mode_runs_the_server_in_the_fleet_with_no_password(self):
        os.environ.pop("OSTINATO_RCON_PASSWORD", None)
        c = cfg(server="inprocess", arena={"dir": "/tmp/arena", "rules": ["time set noon", "weather clear"],
                                           "properties": {"view-distance": 6}})
        del c["paper"]
        cmd, env = keepalive.fleet_command(c, "cp.jar", 18085)
        self.assertEqual(flag(cmd, "--server"), ["inprocess"])
        self.assertEqual(flag(cmd, "--arena-dir"), ["/tmp/arena"])
        self.assertEqual(flag(cmd, "--arena-rule"), ["time set noon", "weather clear"])
        self.assertEqual(flag(cmd, "--arena-prop"), ["view-distance=6"])
        self.assertEqual(flag(cmd, "--port"), [])
        self.assertEqual(env, {})
        self.assertEqual(cmd[cmd.index("-cp") + 2], "baritone.headless.HeadlessMultiLauncher")

    def test_an_unknown_server_mode_is_refused(self):
        with self.assertRaises(ValueError):
            keepalive.inprocess(cfg(server="spigot"))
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

#!/usr/bin/env python3
"""Self-test of keepalive.py's fleet command: a Paper config keeps its RCON wiring, an in-process config runs the
vanilla server inside the fleet and hands it no password. Run: python tools/academy/test_keepalive.py"""
import os
import sys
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


if __name__ == "__main__":
    unittest.main()

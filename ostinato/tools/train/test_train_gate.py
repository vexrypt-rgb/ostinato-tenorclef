#!/usr/bin/env python3
"""Self-test of train_gate.py on made-up fights: the stage is a plain function of two features; the trainer must learn
it, keep fights whole in the split, and write a file in CombatGateModel's format."""
import gzip
import json
import os
import struct
import sys
import tempfile

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import train_gate  # noqa: E402

FEATS = ["a", "b", "c"]


def write_fight(d, name, rng, kit="k1", tag=None):
    rows = []
    for t in range(200):
        f = rng.uniform(-1, 1, len(FEATS))
        stage = "eat" if f[0] < -0.3 else ("close" if f[1] > 0.2 else "melee")
        rows.append({"t": t, "stage": stage, "dec": "-", "f": [round(float(v), 4) for v in f]})
    with gzip.open(os.path.join(d, name), "wt") as out:
        man = {"kind": "manifest", "schema": 1, "hash": "abc", "features": FEATS, "kit": kit}
        if tag:
            man["tag"] = tag
        out.write(json.dumps(man) + "\n")
        for r in rows:
            out.write(json.dumps(r) + "\n")
        out.write(json.dumps({"kind": "result", "result": "win", "ticks": len(rows)}) + "\n")


def main():
    rng = np.random.default_rng(3)
    with tempfile.TemporaryDirectory() as d:
        for i in range(30):
            write_fight(d, "fight-%02d.jsonl.gz" % i, rng)
        write_fight(d, "fight-hold.jsonl.gz", rng, kit="k2")
        out = os.path.join(d, "gate.bin")
        rep = train_gate.main(["--data", d, "--out", out, "--epochs", "40", "--hidden", "16", "--holdout-kit", "k2", "--all-ticks"])
        assert rep["val"]["accuracy"] > 0.9, rep["val"]
        assert rep["fights"]["holdout"] == 1 and rep["rows"]["holdout"] == 200, rep["fights"]
        assert rep["fights"]["train"] + rep["fights"]["val"] == 30
        with open(out, "rb") as f:
            b = f.read()
        assert b[:8] == train_gate.MAGIC
        assert struct.unpack(">i", b[8:12])[0] == 1
        # by default only the ticks where a stage starts are rows: the gate never decides on a continuing stage
        assert train_gate.onsets(["guard", "guard", None, "melee", "melee", "guard", None, None]) == \
            [True, False, False, True, False, True, False, False]
        on = train_gate.main(["--data", d, "--out", os.path.join(d, "onset.bin"), "--epochs", "40", "--hidden", "16",
                              "--holdout-kit", "k2"])
        assert on["rows_are"] == "onsets"
        assert 0 < on["rows"]["holdout"] < 200, on["rows"]
        # --tag: the academy's run/cell tags; a run id takes all its cells, other runs and untagged fights stay out
        assert train_gate.tag_matches("run1/dataset-1v1-sword", ["run1"])
        assert not train_gate.tag_matches("run10/x", ["run1"])
        assert not train_gate.tag_matches(None, ["run1"])
        assert train_gate.tag_matches(None, [])
        tagged = os.path.join(d, "tagged")
        os.makedirs(os.path.join(tagged, "run1", "cell"))
        os.makedirs(os.path.join(tagged, "old"))
        for i in range(12):
            write_fight(os.path.join(tagged, "run1", "cell"), "fight-t%02d.jsonl.gz" % i, rng, tag="run1/cell")
        for i in range(5):
            write_fight(os.path.join(tagged, "old"), "fight-o%02d.jsonl.gz" % i, rng)
        tg = train_gate.main(["--data", tagged, "--out", os.path.join(d, "tag.bin"), "--epochs", "5", "--hidden", "8",
                              "--all-ticks", "--tag", "run1"])
        assert tg["fights"]["train"] + tg["fights"]["val"] == 12, tg["fights"]
        print("ok: val accuracy %.3f, on onsets %.3f" % (rep["val"]["accuracy"], on["val"]["accuracy"]))


if __name__ == "__main__":
    main()

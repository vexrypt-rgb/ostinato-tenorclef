#!/usr/bin/env python3
"""Train the PvP gate model (Ostinato Phase 4) from the fight dataset.

Reads every fight-*.jsonl.gz under --data (the format CombatDataset writes: a manifest line, one line per tick, a
result line), keeps the ticks where a stage of the decision chain started acting (by default; --all-ticks keeps every tick a stage
acted, but the gate never decides on a continuing stage, so those rows only teach it to recognise actions already
under way and to veto their first tick), and trains a small MLP to say which stage acts
from the tick's feature vector. Behaviour cloning of the heuristic: expect it to agree with the heuristic, not to beat
it (HEADLESS_PVP_PLAN 7.3).

Writes the model in the binary format CombatGateModel reads (big-endian; see that class) and a JSON report beside it:
data counts, the split, accuracy, per-stage recall, the veto rate at the threshold (how often the gate would say no to
what the heuristic did), and self-check vectors with their probabilities for the Java side to reproduce.

  python3 train_gate.py --data DIR --out gate.bin [--hidden 64,64] [--epochs 30] [--threshold 0.02]
                        [--val 0.2] [--holdout-kit KIT] [--winners-only] [--balanced] [--all-ticks] [--seed 1]

Only numpy is needed.
"""
import argparse
import glob
import gzip
import hashlib
import json
import os
import struct
import sys
import time

import numpy as np

MAGIC = b"OSTGATE1"


def tag_matches(tag, prefixes):
    """A fight's manifest tag against --tag prefixes: no prefixes takes every fight; a prefix takes its tag and every
    tag under it (academy cells are tagged run/cell, so the run's id takes the whole run)."""
    if not prefixes:
        return True
    if not tag:
        return False
    return any(tag == p or tag.startswith(p.rstrip("/") + "/") for p in prefixes)


def load(data_dir, winners_only=False, tags=None):
    """Fights as dicts: name, kit, result, X (ticks x features), stages (list of str or None). {tags}: only fights whose
    manifest tag is one of these or under one (see tag_matches)."""
    fights, schema = [], None
    for path in sorted(glob.glob(os.path.join(data_dir, "**", "fight-*.jsonl.gz"), recursive=True)):
        with gzip.open(path, "rt", encoding="utf-8") as f:
            lines = f.read().splitlines()
        if len(lines) < 3:
            continue
        man, res = json.loads(lines[0]), json.loads(lines[-1])
        if man.get("kind") != "manifest" or res.get("kind") != "result":
            continue
        if not tag_matches(man.get("tag"), tags):
            continue  # before the schema check: other runs' fights in the same tree do not count
        key = (man["schema"], man["hash"], tuple(man["features"]))
        if schema is None:
            schema = key
        elif key != schema:
            raise SystemExit("mixed feature schemas in %s: %s vs %s" % (data_dir, key[:2], schema[:2]))
        if man.get("exploring"):
            continue  # exploration ticks are never trained on
        if winners_only and res.get("result") != "win":
            continue
        rows = [json.loads(l) for l in lines[1:-1]]
        fights.append({"name": os.path.basename(path), "kit": man.get("kit"), "bot": man.get("bot"),
                       "result": res.get("result"),
                       "X": np.array([r["f"] for r in rows], dtype=np.float32),
                       "stages": [r["stage"] for r in rows],
                       "onset": onsets([r["stage"] for r in rows])})
    if schema is None:
        raise SystemExit("no fights under " + data_dir)
    return fights, schema


def onsets(stages):
    """True where a stage acts that did not act the tick before. PvpProcess never vetoes the stage that acted last tick
    (a shield held, a bite being chewed), so these are the only ticks the gate decides on."""
    out, prev = [], None
    for s in stages:
        out.append(s is not None and s != prev)
        prev = s
    return out


def split(fights, val, holdout_kit, seed):
    """By whole fight (a fight's ticks are never on both sides); a held-out kit is in neither train nor val."""
    train, valid, hold = [], [], []
    for f in fights:
        if holdout_kit and f["kit"] == holdout_kit:
            hold.append(f)
            continue
        h = int(hashlib.sha1((str(seed) + f["name"]).encode()).hexdigest(), 16) % 10000
        (valid if h < val * 10000 else train).append(f)
    return train, valid, hold


def stack(fights, stage_index, onset_only):
    xs, ys = [], []
    for f in fights:
        for x, s, o in zip(f["X"], f["stages"], f["onset"]):
            if s is not None and s in stage_index and (o or not onset_only):
                xs.append(x)
                ys.append(stage_index[s])
    if not xs:
        return np.zeros((0, 0), np.float32), np.zeros(0, np.int64)
    return np.stack(xs), np.array(ys, dtype=np.int64)


class MLP:
    def __init__(self, sizes, rng):
        self.W, self.b = [], []
        for a, c in zip(sizes[:-1], sizes[1:]):
            self.W.append((rng.standard_normal((c, a)) * np.sqrt(2.0 / a)).astype(np.float32))
            self.b.append(np.zeros(c, np.float32))

    def forward(self, x):
        acts = [x]
        for l, (W, b) in enumerate(zip(self.W, self.b)):
            z = acts[-1] @ W.T + b
            acts.append(np.maximum(z, 0) if l < len(self.W) - 1 else z)
        return acts

    @staticmethod
    def softmax(z):
        z = z - z.max(axis=1, keepdims=True)
        e = np.exp(z)
        return e / e.sum(axis=1, keepdims=True)

    def probs(self, x):
        return self.softmax(self.forward(x)[-1])


def train(model, X, y, k, epochs, lr, batch, rng, weights):
    m = [np.zeros_like(p) for p in model.W + model.b]
    v = [np.zeros_like(p) for p in model.W + model.b]
    step = 0
    for ep in range(epochs):
        order = rng.permutation(len(X))
        loss_sum = 0.0
        for i in range(0, len(X), batch):
            idx = order[i:i + batch]
            xb, yb = X[idx], y[idx]
            acts = model.forward(xb)
            p = model.softmax(acts[-1])
            w = weights[yb]
            loss_sum += float(-(np.log(p[np.arange(len(yb)), yb] + 1e-9) * w).sum())
            g = p.copy()
            g[np.arange(len(yb)), yb] -= 1
            g *= (w / w.sum())[:, None]
            grads_W, grads_b = [None] * len(model.W), [None] * len(model.b)
            for l in range(len(model.W) - 1, -1, -1):
                grads_W[l] = g.T @ acts[l]
                grads_b[l] = g.sum(axis=0)
                if l > 0:
                    g = (g @ model.W[l]) * (acts[l] > 0)
            step += 1
            for j, (param, grad) in enumerate(zip(model.W + model.b, grads_W + grads_b)):
                m[j] = 0.9 * m[j] + 0.1 * grad
                v[j] = 0.999 * v[j] + 0.001 * grad * grad
                mh, vh = m[j] / (1 - 0.9 ** step), v[j] / (1 - 0.999 ** step)
                param -= (lr * mh / (np.sqrt(vh) + 1e-8)).astype(np.float32)
        print("epoch %d loss %.4f" % (ep + 1, loss_sum / max(1, len(X))), flush=True)


def evaluate(model, X, y, stages, threshold):
    if len(X) == 0:
        return {"rows": 0}
    p = model.probs(X)
    pred = p.argmax(axis=1)
    recall = {}
    for i, s in enumerate(stages):
        n = int((y == i).sum())
        if n:
            recall[s] = {"rows": n, "recall": float((pred[y == i] == i).mean())}
    veto = p[np.arange(len(y)), y] < threshold
    return {"rows": int(len(y)), "accuracy": float((pred == y).mean()), "veto_rate": float(veto.mean()),
            "recall": recall}


def write_utf(out, s):
    b = s.encode("utf-8")
    out.write(struct.pack(">H", len(b)))
    out.write(b)


def export(path, schema, stages, threshold, mean, scale, model):
    with open(path, "wb") as out:
        out.write(MAGIC)
        out.write(struct.pack(">i", schema[0]))
        write_utf(out, schema[1])
        out.write(struct.pack(">i", len(stages)))
        for s in stages:
            write_utf(out, s)
        out.write(struct.pack(">f", threshold))
        out.write(struct.pack(">i", len(mean)))
        out.write(struct.pack(">%df" % len(mean), *mean))
        out.write(struct.pack(">%df" % len(scale), *scale))
        out.write(struct.pack(">i", len(model.W)))
        for W, b in zip(model.W, model.b):
            out.write(struct.pack(">ii", W.shape[1], W.shape[0]))
            out.write(W.astype(">f4").tobytes())
            out.write(b.astype(">f4").tobytes())


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--data", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--hidden", default="64,64")
    ap.add_argument("--epochs", type=int, default=30)
    ap.add_argument("--lr", type=float, default=1e-3)
    ap.add_argument("--batch", type=int, default=512)
    ap.add_argument("--threshold", type=float, default=0.02)
    ap.add_argument("--val", type=float, default=0.2)
    ap.add_argument("--holdout-kit")
    ap.add_argument("--winners-only", action="store_true")
    ap.add_argument("--balanced", action="store_true", help="weight stages by inverse frequency")
    ap.add_argument("--all-ticks", action="store_true",
                    help="train on every tick a stage acted, not only where it started (the gate never sees the rest)")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--tag", action="append", default=[],
                    help="only fights whose manifest tag is this or under it (repeatable; the combat academy tags run/cell)")
    a = ap.parse_args(argv)
    t0 = time.time()
    rng = np.random.default_rng(a.seed)
    fights, schema = load(a.data, a.winners_only, a.tag)
    tr, va, ho = split(fights, a.val, a.holdout_kit, a.seed)
    counts = {}
    onset_only = not a.all_ticks
    for f in tr:
        for s, o in zip(f["stages"], f["onset"]):
            if s is not None and (o or not onset_only):
                counts[s] = counts.get(s, 0) + 1
    stages = sorted(counts)
    index = {s: i for i, s in enumerate(stages)}
    Xtr, ytr = stack(tr, index, onset_only)
    Xva, yva = stack(va, index, onset_only)
    Xho, yho = stack(ho, index, onset_only)
    if len(Xtr) == 0:
        raise SystemExit("no training rows")
    mean = Xtr.mean(axis=0)
    scale = Xtr.std(axis=0)
    scale[scale < 1e-6] = 1.0
    norm = lambda X: (X - mean) / scale if len(X) else X
    sizes = [Xtr.shape[1]] + [int(h) for h in a.hidden.split(",") if h] + [len(stages)]
    model = MLP(sizes, rng)
    freq = np.bincount(ytr, minlength=len(stages)).astype(np.float32)
    weights = (freq.sum() / (len(stages) * np.maximum(freq, 1))) if a.balanced else np.ones(len(stages), np.float32)
    train(model, norm(Xtr), ytr, len(stages), a.epochs, a.lr, a.batch, rng, weights.astype(np.float32))
    # the exported model normalises inside: fold nothing, write mean and scale as they are
    export(a.out, schema, stages, a.threshold, mean.astype(np.float32), scale.astype(np.float32), model)
    checks = []
    for x in (Xva if len(Xva) else Xtr)[:3]:
        checks.append({"x": [float(v) for v in x], "p": [float(v) for v in model.probs(norm(x[None, :]))[0]]})
    report = {
        "model": os.path.basename(a.out), "schema": schema[0], "hash": schema[1], "stages": stages,
        "threshold": a.threshold, "sizes": sizes, "rows_are": "every acting tick" if a.all_ticks else "onsets", "args": vars(a), "seconds": round(time.time() - t0, 1),
        "fights": {"train": len(tr), "val": len(va), "holdout": len(ho), "results_train": {
            r: sum(1 for f in tr if f["result"] == r) for r in sorted({f["result"] for f in tr})}},
        "rows": {"train": int(len(Xtr)), "val": int(len(Xva)), "holdout": int(len(Xho))},
        "stage_counts_train": counts,
        "train": evaluate(model, norm(Xtr), ytr, stages, a.threshold),
        "val": evaluate(model, norm(Xva), yva, stages, a.threshold),
        "holdout": evaluate(model, norm(Xho), yho, stages, a.threshold),
        "selfcheck": checks,
    }
    with open(os.path.splitext(a.out)[0] + ".report.json", "w") as f:
        json.dump(report, f, indent=1)
    print(json.dumps({k: report[k] for k in ("fights", "rows")}), flush=True)
    for part in ("train", "val", "holdout"):
        r = report[part]
        if r.get("rows"):
            print("%-8s rows %7d accuracy %.3f veto rate at %.3f: %.4f" % (part, r["rows"], r["accuracy"], a.threshold, r["veto_rate"]))
    return report


if __name__ == "__main__":
    main(sys.argv[1:])

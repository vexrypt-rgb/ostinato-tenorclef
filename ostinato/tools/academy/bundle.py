#!/usr/bin/env python3
"""Bundle a trained combat model and the fleet's autotune into the mod's resources, for a release.

    python3 tools/academy/bundle.py --tune <run>/tune/autotune.txt --model <cell>/gate.bin \
        --source "train-1v1-10 (build abc1234)" [--out src/main/resources/baritone/pvp]

Writes gate.bin, autotune.txt and bundle.json to --out. A client with pvpModel on and no pvpModelFile loads the
bundled model; a client with no autotune.txt of its own starts from the bundled one (in force with pvpAutotune on and
pvpAutotuneMode spsa, the mode the fleet learns in).

The fleet learns under kit labels ("sword#sword.diamond_iron/player@1") when a plan sets kitContexts; a client has
no kit label and looks up the plain context ("sword/player@1"). For each plain context this keeps the most trained
candidate (most pairs, k=): the plain one itself or any labelled one with the same weapons, kind of foe and lag band.
Labelled contexts are kept too: a client never reads them, and a fleet seeded from the bundle carries them on.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import sys

CTX = re.compile(r"^sctx=(\S+)")
K = re.compile(r"\bk=(\d+)")


def plain(ctx):
    """'sword+axe#uhc_iron/player@2' -> 'sword+axe/player@2'; a plain context is itself."""
    slash = ctx.find("/")
    head, tail = (ctx, "") if slash < 0 else (ctx[:slash], ctx[slash:])
    return head.split("#", 1)[0] + tail


def derive(lines):
    """The autotune's lines with each plain context replaced by its most trained candidate. Returns (lines, picks)."""
    out, ctx_lines, best = [], {}, {}
    for line in lines:
        m = CTX.match(line)
        if not m:
            out.append(line)
            continue
        ctx = m.group(1)
        ctx_lines[ctx] = line
        k = int(K.search(line).group(1)) if K.search(line) else 0
        p = plain(ctx)
        if p not in best or k > best[p][1] or (k == best[p][1] and ctx == p):
            best[p] = (ctx, k)
    picks = {}
    for p, (ctx, k) in sorted(best.items()):
        picks[p] = {"from": ctx, "pairs": k}
        out.append("sctx=" + p + ctx_lines[ctx][len("sctx=" + ctx):])
    for ctx, line in ctx_lines.items():
        if ctx != plain(ctx):
            out.append(line)
    return out, picks


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--tune", required=True)
    ap.add_argument("--model", required=True)
    ap.add_argument("--source", required=True, help="where they came from, for bundle.json")
    ap.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "..", "..", "src", "main", "resources",
                                                  "baritone", "pvp"))
    a = ap.parse_args(argv)
    lines = open(a.tune, encoding="utf-8").read().splitlines()
    if not lines or not lines[0].startswith("spsa"):
        sys.exit("not a fleet autotune (no spsa line): " + a.tune)
    tuned, picks = derive(lines)
    os.makedirs(a.out, exist_ok=True)
    with open(os.path.join(a.out, "autotune.txt"), "w", encoding="utf-8") as f:
        f.write("\n".join(tuned) + "\n")
    shutil.copyfile(a.model, os.path.join(a.out, "gate.bin"))
    sha = hashlib.sha256(open(a.model, "rb").read()).hexdigest()
    info = {"source": a.source, "model": os.path.basename(a.model), "modelSha256": sha,
            "clientContexts": picks}
    with open(os.path.join(a.out, "bundle.json"), "w", encoding="utf-8") as f:
        json.dump(info, f, indent=1)
        f.write("\n")
    print("bundled %d client contexts and %s (sha256 %s) into %s" % (len(picks), a.model, sha[:12], a.out))


if __name__ == "__main__":
    main()

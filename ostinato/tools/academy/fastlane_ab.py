#!/usr/bin/env python3
"""A/B of the fast lane against Paper: the same academy plan, kit by kit, on a fleet already running.

  run      plays every kit as its own academy run on the fleet at --control-port, one after another, and keeps for
           each kit the academy's matrix line and the fight logs that appeared while it ran:
             fastlane_ab.py run --control-port 18192 --pvplogs <cfg-root> --out <dir> --kits sword,axe \
                 --matches 60 --origin 1000,-60,1000 --max-pads 10 --label inprocess
  compare  reads two such directories and writes a markdown table: fights per hour, outcomes and CombatOutcome
           fight value per kit, each with a 95% interval, and the difference with "not significant" where its
           interval holds zero:
             fastlane_ab.py compare <paper-dir> <inprocess-dir> > report.md

No password or secret is read or written here; the fleet holds its own.
"""
import argparse
import gzip
import json
import math
import os
import re
import sys
import time
import urllib.request

Z = 1.959963984540054


# ---------------------------------------------------------------- statistics

def mean_ci(xs):
    """Mean and its 95% interval (normal; t would barely differ at the sizes used here, n >= 30)."""
    n = len(xs)
    if n == 0:
        return float("nan"), float("nan"), float("nan")
    m = sum(xs) / n
    if n < 2:
        return m, float("nan"), float("nan")
    sd = math.sqrt(sum((x - m) ** 2 for x in xs) / (n - 1))
    h = Z * sd / math.sqrt(n)
    return m, m - h, m + h


def diff_ci(a, b):
    """b - a with Welch's 95% interval (normal quantile)."""
    na, nb = len(a), len(b)
    if na < 2 or nb < 2:
        return float("nan"), float("nan"), float("nan")
    ma, mb = sum(a) / na, sum(b) / nb
    va = sum((x - ma) ** 2 for x in a) / (na - 1)
    vb = sum((x - mb) ** 2 for x in b) / (nb - 1)
    se = math.sqrt(va / na + vb / nb)
    d = mb - ma
    return d, d - Z * se, d + Z * se


def wilson(k, n):
    """A proportion and its Wilson 95% interval."""
    if n == 0:
        return float("nan"), float("nan"), float("nan")
    p = k / n
    den = 1 + Z * Z / n
    c = (p + Z * Z / (2 * n)) / den
    h = Z * math.sqrt(p * (1 - p) / n + Z * Z / (4 * n * n)) / den
    return p, c - h, c + h


def prop_diff_ci(k1, n1, k2, n2):
    """p2 - p1 with Newcombe's hybrid-score 95% interval (from the two Wilson intervals)."""
    p1, l1, u1 = wilson(k1, n1)
    p2, l2, u2 = wilson(k2, n2)
    d = p2 - p1
    lo = d - math.sqrt((p2 - l2) ** 2 + (u1 - p1) ** 2)
    hi = d + math.sqrt((u2 - p2) ** 2 + (p1 - l1) ** 2)
    return d, lo, hi


def rate_ci(count, seconds):
    """Events per hour and a 95% interval treating the count as Poisson (log scale)."""
    if count == 0 or seconds <= 0:
        return 0.0, float("nan"), float("nan")
    r = count / seconds * 3600
    h = Z / math.sqrt(count)
    return r, r * math.exp(-h), r * math.exp(h)


def rate_ratio_ci(c1, s1, c2, s2):
    """(rate2 / rate1) with a 95% interval on the log ratio of two Poisson rates."""
    if c1 == 0 or c2 == 0:
        return float("nan"), float("nan"), float("nan")
    ratio = (c2 / s2) / (c1 / s1)
    h = Z * math.sqrt(1 / c1 + 1 / c2)
    return ratio, ratio * math.exp(-h), ratio * math.exp(h)


def significant(lo, hi, null=0.0):
    return not (math.isnan(lo) or math.isnan(hi)) and (lo > null or hi < null)


# ---------------------------------------------------------------- fight logs

ACS = re.compile(r"\bacs-fight\b(.*)$")


def parse_acs_fight(line):
    """The fields of one acs-fight line, numbers as floats, or None."""
    m = ACS.search(line)
    if not m:
        return None
    out = {}
    for tok in m.group(1).split():
        if "=" not in tok:
            out.setdefault("flags", []).append(tok)
            continue
        k, v = tok.split("=", 1)
        try:
            out[k] = float(v)
        except ValueError:
            out[k] = v
    return out


def fights_in(paths):
    """Every acs-fight record of the given fight logs (gzip or plain) that is judged (no unsynced/mixed flag)."""
    rows = []
    for p in paths:
        opener = gzip.open if p.endswith(".gz") else open
        try:
            with opener(p, "rt", encoding="utf-8", errors="replace") as f:
                for line in f:
                    r = parse_acs_fight(line)
                    if r is not None and not r.get("flags"):
                        rows.append(r)
        except (OSError, EOFError):
            pass  # a log cut short by a fleet stop: keep what the others hold
    return rows


def list_logs(root):
    out = set()
    for d, _, files in os.walk(root):
        for f in files:
            if f.startswith("fight-") and (f.endswith(".log.gz") or f.endswith(".log")):
                out.add(os.path.join(d, f))
    return out


# ---------------------------------------------------------------- run

def http(base, path, body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(base + path, data=data, method="POST" if body is not None else "GET",
                                 headers={"Content-Type": "application/json"})
    return json.loads(urllib.request.urlopen(req, timeout=60).read() or b"{}")


def cmd_run(a):
    base = "http://127.0.0.1:%d" % a.control_port
    os.makedirs(a.out, exist_ok=True)
    origin = [int(x) for x in a.origin.split(",")]
    t0 = time.time()
    while True:
        try:
            b = http(base, "/bots")
            n = len(b) if isinstance(b, list) else len(b.get("bots", []))
            if n >= a.min_bots:
                break
        except Exception:
            pass
        if time.time() - t0 > a.wait_secs:
            sys.exit("fleet never reached %d bots" % a.min_bots)
        time.sleep(1)
    for kit in a.kits.split(","):
        tag = re.sub(r"[^a-z0-9]+", "_", kit.lower()).strip("_")
        run_id = "%s-%s-%d" % (a.label, tag, int(time.time()))
        stage = {"mode": "fight", "formats": [a.format], "kits": kit, "matches": a.matches}
        if a.timeout_ms:
            stage["timeoutMs"] = a.timeout_ms
        plan = {"runId": run_id, "dir": a.academy_dir, "origin": origin, "concurrent": 1, "maxPads": a.max_pads,
                "stages": [stage]}
        before = list_logs(a.pvplogs)
        started = time.time()
        print("[ab] %s: start %s" % (a.label, json.dumps(plan)), flush=True)
        http(base, "/academy/start", plan)
        time.sleep(2)
        while True:
            s = http(base, "/academy")
            if not s.get("running", False):
                break
            if time.time() - started > a.limit_secs:
                http(base, "/academy/stop", {"abort": True})
                print("[ab] %s: aborted after %ds" % (kit, a.limit_secs), flush=True)
                time.sleep(5)
                break
            time.sleep(2)
        wall = time.time() - started
        time.sleep(3)  # the last fight logs are closed a moment after the match ends
        new = sorted(list_logs(a.pvplogs) - before)
        matrix = os.path.join(a.academy_dir, run_id, "matrix.jsonl")
        cells = []
        if os.path.exists(matrix):
            with open(matrix, encoding="utf-8") as f:
                cells = [json.loads(l) for l in f if l.strip()]
        rec = {"label": a.label, "kit": kit, "runId": run_id, "plan": plan, "pollWallSecs": round(wall, 1),
               "cells": cells, "fights": fights_in(new), "fightLogs": len(new)}
        with open(os.path.join(a.out, tag + ".json"), "w", encoding="utf-8") as f:
            json.dump(rec, f, indent=1)
        dec = sum(c.get("decided", 0) for c in cells)
        print("[ab] %s %s: %.0fs, %d decided, %d fight records" % (a.label, kit, wall, dec, len(rec["fights"])),
              flush=True)


# ---------------------------------------------------------------- compare

def load_dir(d):
    out = {}
    for f in sorted(os.listdir(d)):
        if f.endswith(".json"):
            with open(os.path.join(d, f), encoding="utf-8") as fh:
                r = json.load(fh)
            out[r["kit"]] = r
    return out


def summary(rec):
    cells = rec["cells"]
    matches = sum(c.get("matches", 0) for c in cells)
    decided = sum(c.get("decided", 0) for c in cells)
    timeouts = sum(c.get("timeouts", 0) for c in cells)
    # Throughput is wall-clock time. The academy's cell durationMs follows the server clock, which in a
    # lockstep in-process server is game time (50 ms per tick), not wall time, so it is reported only as
    # game seconds. pollWallSecs is measured here, at 2 s polling resolution.
    secs = rec.get("pollWallSecs", 0) or sum(c.get("durationMs", 0) for c in cells) / 1000.0
    game = sum(c.get("durationMs", 0) for c in cells) / 1000.0
    f = rec["fights"]
    return {"matches": matches, "decided": decided, "timeouts": timeouts, "secs": secs, "gameSecs": game,
            "score": [r["score"] for r in f if isinstance(r.get("score"), float)],
            "margin": [abs(r["score"]) for r in f if isinstance(r.get("score"), float)],
            "dealt": [r["foes"] for r in f if isinstance(r.get("foes"), float)],
            "ticks": [r["wall"] for r in f if isinstance(r.get("wall"), float)],
            "least": [r["least"] for r in f if isinstance(r.get("least"), float)],
            "ends": [r.get("end") for r in f]}


def fmt(m, lo, hi, d=2):
    if math.isnan(m):
        return "-"
    if math.isnan(lo):
        return ("%." + str(d) + "f") % m
    return ("%." + str(d) + "f [%." + str(d) + "f, %." + str(d) + "f]") % (m, lo, hi)


def sig(lo, hi, null=0.0):
    return "" if significant(lo, hi, null) else " (not significant)"


def cmd_compare(a):
    A, B = load_dir(a.a), load_dir(a.b)
    la, lb = a.label_a, a.label_b
    kits = [k for k in A if k in B]
    w = sys.stdout.write
    w("# Fast lane A/B: %s vs %s\n\n" % (la, lb))
    w("95%% intervals in brackets. Differences are %s minus %s; rate ratios are %s over %s.\n\n" % (lb, la, lb, la))
    w("## Fights per hour (wall clock)\n\n`matches / s` is matches over wall seconds; `game s` is the academy's own "
      "cell time, which follows the server clock (game time on a lockstep server).\n\n"
      "| Kit | %s matches / s | %s game s | %s /h | %s matches / s | %s game s | %s /h | ratio |\n"
      "|---|---|---|---|---|---|---|---|\n" % (la, la, la, lb, lb, lb))
    tot = [0, 0.0, 0, 0.0]
    for k in kits:
        sa, sb = summary(A[k]), summary(B[k])
        tot[0] += sa["matches"]; tot[1] += sa["secs"]; tot[2] += sb["matches"]; tot[3] += sb["secs"]
        ra, rb = rate_ci(sa["matches"], sa["secs"]), rate_ci(sb["matches"], sb["secs"])
        rr = rate_ratio_ci(sa["matches"], sa["secs"], sb["matches"], sb["secs"])
        w("| %s | %d / %.0f | %.0f | %s | %d / %.0f | %.0f | %s | %s%s |\n" % (k, sa["matches"], sa["secs"],
          sa["gameSecs"], fmt(*ra, d=0), sb["matches"], sb["secs"], sb["gameSecs"], fmt(*rb, d=0), fmt(*rr),
          sig(rr[1], rr[2], 1.0)))
    rr = rate_ratio_ci(tot[0], tot[1], tot[2], tot[3])
    w("| **all** | %d / %.0f | | %s | %d / %.0f | | %s | %s%s |\n\n" % (tot[0], tot[1],
      fmt(*rate_ci(tot[0], tot[1]), d=0), tot[2], tot[3], fmt(*rate_ci(tot[2], tot[3]), d=0), fmt(*rr),
      sig(rr[1], rr[2], 1.0)))
    w("## Outcomes\n\n| Kit | %s decided | %s decided | difference | %s timeouts | %s timeouts |\n|---|---|---|---|---|---|\n"
      % (la, lb, la, lb))
    for k in kits:
        sa, sb = summary(A[k]), summary(B[k])
        pa, pb = wilson(sa["decided"], sa["matches"]), wilson(sb["decided"], sb["matches"])
        d = prop_diff_ci(sa["decided"], sa["matches"], sb["decided"], sb["matches"])
        w("| %s | %d/%d %s | %d/%d %s | %s%s | %d | %d |\n" % (k, sa["decided"], sa["matches"], fmt(*pa),
          sb["decided"], sb["matches"], fmt(*pb), fmt(*d), sig(d[1], d[2]), sa["timeouts"], sb["timeouts"]))
    w("\n## Fight value (CombatOutcome acs-fight, one record per bot per fight)\n\n")
    w("`margin` is |score| (how one-sided a fight was, in health bars), `dealt` the foe health taken (`foes`), "
      "`ticks` the fight length, `least` the lowest own health. `score` itself sums to zero over the two sides.\n\n")
    for metric in ("margin", "dealt", "ticks", "least", "score"):
        w("| Kit | n %s | %s %s | n %s | %s %s | difference |\n|---|---|---|---|---|---|\n" % (la, la, metric, lb, lb, metric))
        for k in kits:
            xa, xb = summary(A[k])[metric], summary(B[k])[metric]
            d = diff_ci(xa, xb)
            dd = 1 if metric == "ticks" else 3
            w("| %s | %d | %s | %d | %s | %s%s |\n" % (k, len(xa), fmt(*mean_ci(xa), d=dd), len(xb),
              fmt(*mean_ci(xb), d=dd), fmt(*d, d=dd), sig(d[1], d[2])))
        w("\n")
    w("## How fights ended (acs-fight `end`)\n\n| Kit | %s | %s |\n|---|---|---|\n" % (la, lb))
    for k in kits:
        def ends(s):
            c = {}
            for e in s["ends"]:
                c[e] = c.get(e, 0) + 1
            return " ".join("%s=%d" % kv for kv in sorted(c.items()))
        w("| %s | %s | %s |\n" % (k, ends(summary(A[k])), ends(summary(B[k]))))


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("run")
    r.add_argument("--control-port", type=int, required=True)
    r.add_argument("--pvplogs", required=True, help="folder the bots' fight logs land under (walked)")
    r.add_argument("--out", required=True)
    r.add_argument("--label", required=True)
    r.add_argument("--kits", required=True, help="comma list; each runs as its own academy run")
    r.add_argument("--format", default="1v1")
    r.add_argument("--matches", type=int, default=60)
    r.add_argument("--max-pads", type=int, default=10)
    r.add_argument("--origin", default="1000,-60,1000")
    r.add_argument("--academy-dir", default="academy-out")
    r.add_argument("--timeout-ms", type=int, default=0)
    r.add_argument("--min-bots", type=int, default=2)
    r.add_argument("--wait-secs", type=int, default=300)
    r.add_argument("--limit-secs", type=int, default=1800)
    c = sub.add_parser("compare")
    c.add_argument("a")
    c.add_argument("b")
    c.add_argument("--label-a", default="paper")
    c.add_argument("--label-b", default="inprocess")
    a = p.parse_args(argv)
    (cmd_run if a.cmd == "run" else cmd_compare)(a)


if __name__ == "__main__":
    main()

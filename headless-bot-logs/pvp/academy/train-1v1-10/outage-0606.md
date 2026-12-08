# Run 10: the 06:06 outage and the voided cells

At 06:06:40 UTC the container ran out of memory and the kernel killed Paper (`Memory cgroup out of memory: Killed
process 252 (java) ... anon-rss:4002264kB`). Keepalive restarted Paper. The fleet's control port still answered, so
keepalive treated the fleet as up. All 64 bots stayed disconnected until 06:23, when I restarted the fleet by hand.
In that window every match timed out without a fight.

The cause: a 4-bot smoke fleet for the mobs work (3 GB heap) and a Gradle test run on top of Paper and the 64-bot
fleet. The smoke fleet now runs at 1 GB, and never beside Gradle.

## What was voided

Part 4 cells marked `done` that had any match end after 06:06:40 were set to `"state": "void"` in
`runs/train-1v1-10-p4/matrix.jsonl`, with `voidReason`; the original is kept as `matrix.before-void.jsonl`:

- c020–c023 (validate: ranked_smp, ranked_pot, ranked_nethpot, ranked_mace);
- c024–c027 (eval: sword, axe, uhc, ranked_smp).

c028–c032 (the other evals) were still running and never marked done. Keepalive re-ran all 13 stages as part 5
(`train-1v1-10-p5`), with the learner seeded from part 4's `tune/autotune.txt`. The `@trained` evals use part 4's
model (keepalive's rule for an eval with no train cell before it in its part). The learner lost nothing: no fight
took place in the window, so nothing was reported to it.

The dataset fill cells in the window (f080–f109) recorded only timeouts, which hold no fight ticks.

## keepalive fix

`keepalive.ensure_fleet` now counts connected bots. A fleet with bots but none of them connected, on two checks at
least 60 s apart, is restarted (`stranded()`, tests in `tools/academy/test_keepalive.py`).

# train-1v1-7

The seventh long 1v1 academy run, on local Paper 26.3 (Easy, no anticheat). All 132 of 132 plan cells are done and
0 failed. Its learner was seeded from train-1v1-6. The run had three parts, because the fleet was restarted twice
with new settings:

| Part | Time (UTC, 2026-12-07) | Fleet | Cells at once | Notes |
|---|---|---|---|---|
| `train-1v1-7` | 07:50 to 08:12 | 60 bots | 24 | |
| `train-1v1-7-p2` | 08:12 to 09:06 | 90 bots | 36 | |
| `train-1v1-7-p3` | 09:08 to 09:40 | 90 bots | 36 | code a658146: growing cells and a `fill` block (`../fill-grow/README.md`) |

- Each part is the plan's unfinished cells. A cell that was running at a restart ran again from the start, and the
  learner was copied from the previous part.
- Plan cells: 2512 matches (2427 decided, 85 timeouts).
- Fill: 1614 filler cells and 3301 recorded 1v1 matches (3237 decided), tagged for the last training step.

## How it was run

```
./gradlew runHeadlessMulti -PmultiXmx=10g -PmultiArgs="--bots 90 --prefix G --host 127.0.0.1 --port 25566 --control-port 18085 --no-stdin --seconds 43200 --config-root $S/acad/config" \
    -Dostinato.pvp.logdir=$S/acad/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=pvpfleet -Dostinato.spsa.batch=40
curl -X POST -H 'Content-Type: application/json' --data-binary @<part>/plan.json localhost:18085/academy/start
```

The plan has 4 rounds. Each round is:

1. shared tune cells that also record the dataset;
2. a train cell (the gate, on every run-7 fight recorded so far);
3. validation cells (tuned values against the baselines);
4. model-vs-bot eval cells, one per kit;
5. kit-vs-kit fight cells.

## Results

`rounds.md` has both tables in full, and `kitvskit.md` has every matchup.

**Model vs bot** (W-L-D per round): r1 27-34-5, r2 22-41-3, r3 21-39-6, **r4 36-30-0**.
- Only the last round is above half, at 0.545 (z = +0.74, not significant).
- Rounds 2 and 3 were significantly below half (z = -2.39 and -2.32).
- Over the whole run the model was ahead only in ranked:pot (15-9-0).
- It was clearly behind in ranked:nethpot (3-12-9), ranked:mace (8-16-0) and both crystal kits (4-11-1 and 3-13-0).

**Autotune:**
- Trusted changes kept: sword 2, sword+axe+shield 3, axe 4. The mace kit's learner made 4 tests and kept nothing.
- Validation (trusted values against the baselines, all 4 rounds):
  - ranked:smp is ahead every round: 7-3, 8-2, 6-4, 7-3 (28-12 in all).
  - axe is 23-17 and uhc 20-16.
  - sword is 20-19, pot 13-11 and nethpot 8-11.
  - mace is 10-14.

**Kit vs kit:**
- Both crystal kits won every decided fight against uhc, smp, pot and mace (4-0 each, except crystal.ht against
  smp at 3-0 in part 1).
- Against nethpot, crystal.lt went 2-2 and crystal.ht 3-1.
- nethpot beat pot (2-0 with 1 draw, then 4-0).
- Mace beat pot 4-0 and split 2-2 with nethpot.

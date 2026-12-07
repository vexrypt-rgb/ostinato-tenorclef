# train-1v1-8

The eighth long 1v1 academy run, on local Paper 26.3 (Easy, no anticheat), 64 bots. 132 of 132 plan cells done, 0
failed. Learner seeded from run 7's `tune-final`. Master plan: `master-plan.json` (run 7's plan: 4 rounds of tune with
dataset, train, validate, eval, kit-vs-kit fights).

| Part | Time (UTC, 2026-12-07) | Fleet build (snapshot) | What ran |
|---|---|---|---|
| `train-1v1-8` | 15:13 to 15:23 | `f770309` | kit-vs-kit fights, a few tune cells |
| `train-1v1-8-p2` | 15:23 to 15:44 | `2c4935e` | tune cells, fights |
| `train-1v1-8-p3` | 15:46 to 16:10 | `2c4935e` | tune cells |
| `train-1v1-8-p4` | 19:32 to 20:15 | `caadf2a` (includes `f8c67bf` no flee, `ac15e21` Strength from 2 blocks) | all 4 train cells, all validate and eval cells |

The run was paused from 16:10 to 19:32 for the behaviour A/Bs (`../../combat-theory/ab/`). Each part takes the plan's
unfinished cells; the learner and the recorded fights carry over.

## Model vs bot

```
python3 rounds.py 33 train-1v1-8 train-1v1-8-p2 train-1v1-8-p3 train-1v1-8-p4
```

Model wins, losses, timeouts, eval cells only (66 matches a round), output in `rounds.txt`. Rate = wins of decided,
Wilson 95% interval.

| Round | Run 7 | Run 8 | Run 8 rate (95%) |
|---|---|---|---|
| 1 | 27-34-5 | 39-25-2 | 0.609 (0.487 to 0.719) |
| 2 | 22-41-3 | 31-30-5 | 0.508 (0.386 to 0.629) |
| 3 | 21-39-6 | 28-37-1 | 0.431 (0.318 to 0.552) |
| 4 | 36-30-0 | 32-28-6 | 0.533 (0.409 to 0.654) |
| all | 106-144-14 (0.424) | 130-120-14 (0.520, 0.458 to 0.581) | |

Run 8 against run 7, all rounds: +0.096 (95% 0.009 to 0.183), two-proportion z = 2.15, p = 0.03. **Significant, but
not a measure of learning speed**, for two reasons:

1. In run 8, every train and eval cell ran in part 4, after all four rounds' tune cells had recorded their fights in
   parts 1 to 3. So round 1's model already trained on nearly all of the run's data, and the rounds are not a learning
   curve. No round differs from the next significantly.
2. Both sides of an eval play the heuristic of the fleet's build, which changed between the runs (fleeing off,
   Strength from 2 blocks). The rate is the model against a different bot.

By kit, all rounds (model wins of decided, Wilson 95%, exact binomial p against 0.5):

| Kit | Model wins | Rate | 95% interval | p |
|---|---:|---:|---|---:|
| sword | 22 of 40 | 0.550 | 0.398 to 0.693 | 0.64 |
| axe | 17 of 40 | 0.425 | 0.285 to 0.578 | 0.43 |
| uhc | 24 of 40 | 0.600 | 0.446 to 0.737 | 0.27 |
| ranked:smp | 25 of 40 | 0.625 | 0.470 to 0.758 | 0.15 |
| ranked:pot | 11 of 23 | 0.478 | 0.292 to 0.670 | 1.0 |
| ranked:nethpot | 7 of 13 (11 timeouts) | 0.538 | 0.291 to 0.768 | 1.0 |
| ranked:mace | 14 of 24 | 0.583 | 0.388 to 0.755 | 0.54 |
| ranked:crystal.lt | 3 of 14 | 0.214 | 0.076 to 0.476 | 0.057 |
| ranked:crystal.ht | 7 of 16 | 0.438 | 0.231 to 0.668 | 0.80 |

**No kit is significant on its own** (crystal.lt comes closest, p = 0.057, against the model).

Run 9 (`../../difficulty/`) runs in order, round by round, on one build, so its rounds can be compared with run 7's.

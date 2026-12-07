# Academy A/B tests of behaviour changes (combat theory gaps G2, G3, G5)

Each test runs one academy plan with `"sideTraits": [[trait], []]`. In every match one side fights with the trait
and the other without it. Which side gets the trait rotates by match (`(side + match id) % 2`, the same way kits
rotate), so seats, spawn pads and seeds are balanced. Both sides run the same build and the same autotuned numbers
(the fleet's learners, seeded from run 7's `tune-final`). The arena writes each match's traits to `results.jsonl`.

Score, per cell and in total:

```
python3 ostinato/tools/academy/abtest.py runs/<runId> --json runs/<runId>/abtest.json
```

`abtest.py` counts decided matches only. It prints the wins of the first trait set in sort order (`-` is the side
without the trait), with a Wilson 95% interval and a two-sided exact binomial p against 0.5. Each test was set up in
advance with a fixed match count and is read once at the end. Rates below are given **for the trait side**.

Start a test (fleet of 64 bots, Paper on Easy, as in `../fixes/`):

```
curl -s -X POST 127.0.0.1:18085/academy/start -H 'Content-Type: application/json' --data-binary @<plan>.json
```

The plans and score files are in this folder (`*.plan.json`, `*.abtest.json`).

## G2: `aircrit`, hold a slow weapon's swing for the fall (run `ab-aircrit-1`, build `5ba5858`)

The trait keeps an axe from swinging on the way up or from a sprint-knockback hit while airborne, and arms the crit
jump earlier on the run-in.

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| axe mirror | 158 of 300 | 0.527 | 0.470 to 0.582 | 0.39 | 0 |
| uhc mirror | 79 of 149 | 0.530 | 0.450 to 0.609 | 0.51 | 1 |
| ranked:smp mirror | 32 of 60 | 0.533 | 0.409 to 0.654 | 0.70 | 0 |
| **all** | **269 of 509** | **0.528** | **0.485 to 0.571** | **0.22** | 1 |

**Not significant.** The trait did what it was meant to do: in the axe mirror the trait side's crit share went
from 5.2% to 15.9% of swings (fight logs matched to the matches, 256 and 259 logs). But its sprint-knockback share
fell from 63.8% to 56.4%, and damage dealt per fight hardly moved (19.9 against 19.4). In these bots, a crit bought
by giving up a knockback hit is about an even trade. **Kept off** (the default fight is unchanged).

## G3: `noflee`, no fleeing without heals (run `ab-noflee-1`, build `5ba5858`)

The default bot runs away at 6 health or less when it has no heal left and the foe has more than 6 (`PvpProcess`,
stage `flee`). Theory A8: without saturation, natural regeneration is 1 health in 80 ticks, so running buys
nothing a chasing foe does not take back.

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| sword mirror | 152 of 300 | 0.507 | 0.450 to 0.563 | 0.86 | 0 |
| axe mirror | 184 of 300 | 0.613 | 0.557 to 0.667 | 0.0001 | 0 |
| **all** | **336 of 600** | **0.560** | **0.520 to 0.599** | **0.004** | 0 |

**Significant in the axe mirror**, not in the sword mirror. Before changing the client's default, the axe result
is replicated on fresh matches (`ab-noflee-2`, below).

### Replication (run `ab-noflee-2`, build `ffa5868` (the fleet snapshot of its source before the commit), fresh matches)

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| axe mirror | 235 of 400 | 0.588 | 0.539 to 0.635 | 0.0005 | 0 |

**Replicated.** Both axe runs together: 419 of 700 (0.599, 95% 0.562 to 0.634). In the sword mirror it made no
difference. Fleeing is now **off by default** (commit marked "shared: changes client #pvp"); the academy trait
`flee` turns it back on for later A/Bs. Test: `HeadlessPvpTest.aBotWithNoHealLeftKeepsFightingAtLowHealth`. On the
old code the bot at 5 health with no heal picks `flee` and never swings at a foe in reach.

## G5: `cryeat`, a crystal fighter starts an apple at 10 instead of 16 (run `ab-cryeat-1`, build `ffa5868`)

Scored with `abtest.py runs/ab-cryeat-1 --fights fights` (the log lines come from each side's own fight logs).

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| crystal.lt mirror | 38 of 68 | 0.559 | 0.441 to 0.671 | 0.40 | 82 of 150 |
| crystal.ht mirror | 74 of 132 | 0.561 | 0.475 to 0.642 | 0.19 | 17 of 150 |
| **all** | **112 of 200** | **0.560** | **0.491 to 0.627** | **0.10** | 99 |

| side (logs) | eating, share of ticks | apples a fight | dealt per 100 ticks | swings per 100 ticks |
|---|---:|---:|---:|---:|
| lt, default (148) | 0.366 | 83.2 | 10.63 | 0.22 |
| lt, cryeat (150) | 0.340 | 89.2 | 11.10 | 0.39 |
| ht, default (149) | 0.359 | 69.9 | 10.85 | 0.20 |
| ht, cryeat (150) | 0.351 | 71.7 | 11.00 | 0.21 |

One `.ht` match ended with both fighters dead (decided, no winner) and is not scored.

**Not significant; kept off.** The trait hardly changed how much the bots eat: the blast line it lowers is not what
keeps them eating. Crystal bots eat on the general health lines (`heal.eatNear`, `eatFar`) and spend a third of every
fight eating, 70 to 89 apples a fight. On Easy a crystal deals about a third of its Normal damage (theory A7), so the
mirror rarely ends: 82 of 150 `.lt` fights reached the 240 s limit. A crystal fight on Easy mostly measures the eating,
not the crystals.

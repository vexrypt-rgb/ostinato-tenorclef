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

## N2: `boostnear`, throw Strength from 2 blocks when none is on (run `ab-boostnear-1`, build `343965e`)

The default bot renews a boost potion only with the foe more than 5.5 blocks away (`pots.boostDist`); run 8's nethpot
fighters stood 3.3 apart on average and a landed hit dealt 2.3. With the trait, Strength (and only Strength) is thrown
from outside 2 blocks once none is on. `ranked:nethpot` mirror, 160 matches, 300 s limit.

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| nethpot mirror | 93 of 140 | 0.664 | 0.583 to 0.737 | 0.0001 | 20 of 160 |

| side (160 logs each) | Strength, share of ticks | dealt per 100 ticks | swings per 100 ticks | eating, share of ticks | apples a fight |
|---|---:|---:|---:|---:|---:|
| default | 0.598 | 8.44 | 4.00 | 0.195 | 29.4 |
| boostnear | 0.758 | 9.72 | 4.26 | 0.163 | 35.3 |

Strength uptime is read from the fight logs' `eff` notes (commit `93161a6`). **Significant**, and the logs show the
reason given for the change: more Strength, more damage. A replication (`ab-boostnear-2`) decides the default.

## G7: `breachfollow`, replication (run `ab-breach-2`, build `a6392fb`, fresh matches)

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| mace mirror | 69 of 116 | 0.595 | 0.504 to 0.680 | 0.051 | 44 of 160 |

Same direction, **not significant on its own** (p = 0.051). Both runs together: 132 of 214 (0.617, 95% 0.55 to 0.68).
The noflee default needed each run to be significant by itself; the same rule holds here, so a third run
(`ab-breach-3`) is queued before breachfollow can become a default.

## G7b: `breacharm` on top of `breachfollow` (run `ab-breacharm-1`, build `a6392fb`)

`"sideTraits": [["breachfollow", "breacharm"], ["breachfollow"]]`: both sides follow a breach; one also takes the axe up
a tick before reach.

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| mace mirror | 62 of 125 | 0.496 | 0.410 to 0.582 | 1.0 | 35 of 160 |

**No effect; kept off.**

### Replication (run `ab-boostnear-2`, build `a6392fb`, fresh matches)

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| nethpot mirror | 85 of 142 | 0.599 | 0.516 to 0.676 | 0.023 | 18 of 160 |

| side (160 logs each) | Strength, share of ticks | dealt per 100 ticks | swings per 100 ticks | eating, share of ticks | apples a fight |
|---|---:|---:|---:|---:|---:|
| default | 0.700 | 9.00 | 4.04 | 0.195 | 35.5 |
| boostnear | 0.779 | 9.93 | 4.26 | 0.171 | 40.4 |

**Replicated.** Both runs together: 178 of 282 (0.631, 95% 0.573 to 0.685). Throwing Strength from 2 blocks is now **the default**
(commit marked "shared: changes client #pvp"); the academy trait `boostfar` keeps the old 5.5 for later A/Bs. Test:
`HeadlessPvpTest.strengthIsThrownWithTheFoeAt2Point6` fails on the old code (no throw in the default fight).

## G7: `breachfollow`, third run (run `ab-breach-3`, build `a6392fb`, fresh matches)

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| mace mirror | 64 of 121 | 0.529 | 0.440 to 0.616 | 0.59 | 39 of 160 |

**Not significant.** The three runs: 63 of 98 (p = 0.006), 69 of 116 (p = 0.051), 64 of 121 (p = 0.59); together 196 of
335 (0.585, 95% 0.532 to 0.637). The first run overstated the effect. One run in three was significant on its own, so
by the rule the noflee default met (each run significant), breachfollow **stays off**. It is the strongest open
candidate: the follow-up smash lands almost every time it is made, but it is made after few breaches (see
`../mace/README.md`), so the gain per fight is small.

## G5 on Hard: `cryeat` (run `ab-cryeat-hard-1`, build `4898683`, Paper on **Hard**)

The Easy run (`ab-cryeat-1`) was mostly timeouts. Here the plan sets `"difficulty": "hard"` (with `kitContexts` and
`difficultyContexts`), 150 mirror matches per kit, 600 s limit. Scored with `abtest.py runs/ab-cryeat-hard-1 --fights
fights`.

| cell | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| crystal.lt mirror | 67 of 146 | 0.459 | 0.380 to 0.540 | 0.36 | 3 of 150 |
| crystal.ht mirror | 70 of 149 | 0.470 | 0.391 to 0.550 | 0.51 | 0 of 150 |
| **all** | **137 of 295** | **0.464** | **0.408 to 0.521** | **0.24** | 3 |

| side (150 logs each) | eating, share of ticks | apples a fight | dealt per 100 ticks |
|---|---:|---:|---:|
| lt, default | 0.516 | 62.8 | 13.11 |
| lt, cryeat | 0.519 | 62.7 | 12.97 |
| ht, default | 0.572 | 34.3 | 14.97 |
| ht, cryeat | 0.581 | 33.6 | 15.03 |

**Not significant; stays off.** On Hard the fights end (median 108 s `.lt`, 56 s `.ht`), but the trait changes nothing
the logs can see: both sides eat for more than half of every fight. As on Easy, the blast line is not what keeps a
crystal fighter eating; the general lines (`heal.eatNear`, `eatFar`) are, and run 9 tunes those per difficulty
(`crystal.*.hard` contexts).

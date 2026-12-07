# train-1v1-9

The ninth long 1v1 academy run, on local Paper 26.3, 64 bots, one build for the whole run (`4898683`, snapshot
`e6-difficulty`). 180 of 180 stages done in 12 parts, 0 failed cells, 20:16 to 23:19 UTC on 2026-12-07. Learner seeded
from run 8's last part. Plan: `../../difficulty/train-1v1-9.json` (made by `make-run9.py` there).

Each of the 4 rounds is run 7's and run 8's round on **Easy** (33 stages: tune with dataset, train, validate, eval,
kit-vs-kit fights), then a **Normal** and a **Hard** block of 6 stages for the crystal kits (tune with dataset, sword vs
crystal fights, eval). keepalive runs each block as its own part (`-p2` Normal, `-p3` Hard, `-p4` round 2 Easy, ...) and
sets the difficulty over RCON at its start. `"kitContexts": true, "difficultyContexts": true`: the learner kept
`crystal.lt.normal`, `crystal.lt.hard`, `crystal.ht.normal` and `crystal.ht.hard` apart (`tune-final/autotune.txt`).
Training ran at nice 19 (`python-nice`); no train cell raised a tick alert (run 8's train cells took the server P95 to
52.7 ms).

## Model vs bot, Easy rounds (the comparison with run 7)

```
python3 rounds.py 45 $(ls -d train-1v1-9* | sort -V)
```

Model wins, losses, timeouts in each round's Easy eval cells (66 matches a round, the same cells as run 7); output in
`rounds.txt`. Rate = wins of decided, Wilson 95% interval.

| Round | Run 7 | Run 9 | Run 9 rate (95%) |
|---|---|---|---|
| 1 | 27-34-5 | 30-34-2 | 0.469 (0.352 to 0.589) |
| 2 | 22-41-3 | 32-31-3 | 0.508 (0.388 to 0.627) |
| 3 | 21-39-6 | 34-32-0 | 0.515 (0.397 to 0.632) |
| 4 | 36-30-0 | 39-27-0 | 0.591 (0.470 to 0.701) |
| all | 106-144-14 (0.424) | 135-124-5 (0.521, 0.461 to 0.581) | |

- Run 9 against run 7, all rounds: +0.097 (95% 0.011 to 0.184), two-proportion z = 2.20, p = 0.028. **Significant.**
- Round 1 alone: +0.026 (p = 0.77); round 4 alone: +0.045 (p = 0.60). **Not significant.**
- Within run 9, round 1 to round 4: 0.469 to 0.591, +0.122 (95% -0.048 to 0.293), p = 0.16. **Not significant.**
- Run 7 fell to 43 of 123 (0.35) in rounds 2 and 3; run 9 held 66 of 129 (0.51), +0.162 (p = 0.0095). This split
  was chosen after seeing the data, so it is a lead, not a result.

Not a clean measure of training speed: the bot the model plays is the build's heuristic, and run 9's has fleeing off
(`f8c67bf`) and Strength from 2 blocks (`ac15e21`); run 7's had neither. The model gained on a stronger bot, so the gap
is not explained by a weaker opponent, but the two runs do not isolate the training changes.

By kit, Easy evals, all rounds:

| Kit | Model wins | Rate | 95% interval | p |
|---|---:|---:|---|---:|
| sword | 26 of 40 | 0.650 | 0.495 to 0.779 | 0.08 |
| axe | 23 of 40 | 0.575 | 0.422 to 0.715 | 0.43 |
| uhc | 23 of 40 | 0.575 | 0.422 to 0.715 | 0.43 |
| ranked:smp | 16 of 40 | 0.400 | 0.263 to 0.554 | 0.27 |
| ranked:pot | 10 of 24 | 0.417 | 0.245 to 0.612 | 0.54 |
| ranked:nethpot | 12 of 20 (4 timeouts) | 0.600 | 0.387 to 0.781 | 0.50 |
| ranked:mace | 9 of 24 | 0.375 | 0.212 to 0.573 | 0.31 |
| ranked:crystal.lt | 8 of 15 (1 timeout) | 0.533 | 0.301 to 0.752 | 1.0 |
| ranked:crystal.ht | 8 of 16 | 0.500 | 0.280 to 0.720 | 1.0 |

No kit is significant on its own. Crystal.lt, 3 of 14 for the model in run 8, is 8 of 15 here (not significant).

## Crystal by difficulty

All crystal cells of the run, by difficulty (`matrix.jsonl` of each part):

| Difficulty | Kit | Cells | Matches | Timeouts | Mean decided fight |
|---|---|---|---:|---:|---:|
| easy | crystal.lt | eval (mirror) | 16 | 1 | 216 s |
| easy | crystal.ht | eval (mirror) | 16 | 0 | 202 s |
| normal | crystal.lt | tune + eval (mirror) | 80 | 1 | 188 / 176 s |
| normal | crystal.ht | tune + eval (mirror) | 80 | 3 | 131 / 132 s |
| hard | crystal.lt | tune + eval (mirror) | 80 | 3 | 104 / 105 s |
| hard | crystal.ht | tune + eval (mirror) | 80 | 0 | 63 / 50 s |
| easy | sword vs crystal | fight | 60 | 2 | 37 to 60 s |
| normal, hard | sword vs crystal | fight | 64 | 0 | 0.6 to 1.1 s |

Crystal mirrors end, and end faster as explosions hit harder (theory A7). In `ab-cryeat-1` on Easy, 82 of 150 `.lt`
mirrors reached the 240 s limit; here 600 s limits were used and timeouts are rare at every difficulty.

**Sword against crystal on Normal and Hard is a one-shot, not a fight.** Fight log
`fight-20261207-205216-G38-145-G37` (sword side): the crystal fighter selects a respawn anchor at tick 3, places it,
charges it with glowstone at tick 6 and uses it at tick 8; the sword fighter (iron armour, no Blast Protection, no totem)
goes from 20 health to dead at tick 9. On every pad both bots play the same opening, so all four matches of a cell end
on the same tick (619 ms). On Easy the same anchor does about a third of the damage and these fights lasted 37 to 60 s.
These cells measure nothing and their 64 recorded fights are a small part of the dataset; later plans should leave
sword against crystal out of the Normal and Hard blocks.

Model against bot in the crystal evals (W-L-D, mirrors, 16 matches each): Easy lt 8-7-1, ht 8-8-0; Normal lt 8-8-0, ht
7-7-2; Hard lt 7-8-1, ht 11-5-0. None differs from half significantly (the largest, Hard ht 11 of 16, p = 0.21).

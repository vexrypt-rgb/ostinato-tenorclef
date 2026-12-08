# train-1v1-10

The tenth long 1v1 academy run, on local Paper 26.3 with 64 bots, from 05:03 to 08:19 UTC on 2026-12-08. All 180
stages finished in 13 parts with 0 failed cells.

- **Plan:** `../../difficulty/train-1v1-10.json`, made by `make-run10.py`. It is run 9's plan with one change: in the
  Normal and Hard blocks, crystal.lt fights crystal.ht in place of sword against crystal.
- **Build:** snapshot `e7-ping` (`7f9803a`). This is run 9's build plus artificial ping: each bot is given 0 to 120 ms
  by its name (`-Dostinato.headless.pingMs=0-120`; see `../../ping/README.md`). Runs 7 and 9 had no ping.
- **Learner:** seeded from run 9's last part. Each train cell also reads run 9's recorded fights (keepalive `extraTags`).
- **Copies:** `plan.json` and `matrix.jsonl` of every part are copied here. `tune-final/autotune.txt` is the learner
  after the last part.
- **Earlier start:** an attempt without ping (`runs/noping-train-1v1-10`, 32 of 33 stages) was stopped when the ping
  build was ready. It is not counted here.

Parts: `-p1` to `-p3` are round 1 (Easy, Normal, Hard). Round 2 is `-p4` to `-p7`: `-p5` re-ran 13 stages of `-p4`
after the outage below. Round 3 is `-p8` to `-p10` and round 4 is `-p11` to `-p13`.

## Outage at 06:06 (part 4)

The container ran out of memory and Paper was killed. The bots stayed off the server for 17 minutes, so every match in
that window timed out without a fight. The 8 part-4 cells it touched were marked `void`; the original matrix is kept
as `train-1v1-10-p4/matrix.before-void.jsonl`. Keepalive re-ran those stages as part 5. Details and the keepalive fix
are in `outage-0606.md`. The learner lost nothing, because no fight in the window was reported to it.

## Model vs bot, Easy rounds (compared with runs 7 and 9)

```
python3 rounds.py 45 $(ls -d train-1v1-10* | sort -V)
```

The table counts model wins, losses and timeouts in each round's Easy eval cells: 66 matches a round, the same cells as
in runs 7 and 9. `rounds.py` counts only cells marked `done`, so the voided part-4 cells are skipped and part 5's
re-runs count in their place. Output is in `rounds.txt`. Rate is wins out of decided matches, with a Wilson 95% interval.

| Round | Run 7 | Run 9 | Run 10 | Run 10 rate (95%) |
|---|---|---|---|---|
| 1 | 27-34-5 | 30-34-2 | 33-29-4 | 0.532 (0.410 to 0.651) |
| 2 | 22-41-3 | 32-31-3 | 33-31-2 | 0.516 (0.396 to 0.634) |
| 3 | 21-39-6 | 34-32-0 | 27-37-2 | 0.422 (0.309 to 0.544) |
| 4 | 36-30-0 | 39-27-0 | 35-29-2 | 0.547 (0.426 to 0.663) |
| all | 106-144-14 (0.424) | 135-124-5 (0.521) | 128-126-10 (0.504) | 0.504 (0.443 to 0.565) |

Two-proportion z tests on the pooled rates:

- **Run 10 against run 9:** −0.017 (95% −0.104 to +0.069), p = 0.70. **Not significant.**
- **Run 10 against run 7:** +0.080 (95% −0.007 to +0.167), p = 0.072. **Not significant.**
- **Run 10, round 1 against round 4:** +0.015 (95% −0.159 to +0.189), p = 0.87. **Not significant.**

So with 0 to 120 ms of ping, the model holds run 9's level against the bot: about even, with no sign of loss. It shows
no gain across the run either. Ping applies to both sides of every match, the model's and the bot's, so these numbers
say the model copes with lag as well as the bot does. They do not say how the model would do against an opponent
without lag.

By kit, Easy evals, all rounds (exact two-sided binomial test against 0.5):

| Kit | Model wins | Rate | 95% interval | p |
|---|---:|---:|---|---:|
| sword | 20 of 40 | 0.500 | 0.352 to 0.648 | 1.0 |
| axe | 21 of 40 | 0.525 | 0.375 to 0.671 | 0.88 |
| uhc | 28 of 40 | 0.700 | 0.546 to 0.819 | 0.017 |
| ranked:smp | 16 of 40 | 0.400 | 0.263 to 0.554 | 0.27 |
| ranked:pot | 14 of 22 (2 timeouts) | 0.636 | 0.430 to 0.803 | 0.29 |
| ranked:nethpot | 8 of 18 (6 timeouts) | 0.444 | 0.246 to 0.663 | 0.82 |
| ranked:mace | 10 of 24 | 0.417 | 0.245 to 0.612 | 0.54 |
| ranked:crystal.lt | 4 of 14 (2 timeouts) | 0.286 | 0.117 to 0.546 | 0.18 |
| ranked:crystal.ht | 7 of 16 | 0.438 | 0.231 to 0.668 | 0.80 |

uhc's p = 0.017 is the smallest of 9 tests. That is **not significant** once corrected for the 9 kits (Bonferroni
threshold 0.0056). In run 9 uhc was 23 of 40.

## Crystal blocks (Normal and Hard)

These rows cover all crystal cells of the Normal and Hard parts. Model results are model W-L-D in mirrors of 16
matches. lt vs ht pools both side orders: 32 matches per difficulty.

| Difficulty | Cell | Matches | Timeouts | Mean decided fight | Result |
|---|---|---:|---:|---:|---|
| normal | tune crystal.lt | 64 | 2 | 190 s | |
| normal | tune crystal.ht | 64 | 1 | 121 s | |
| normal | lt vs ht | 32 | 0 | 138 to 143 s | lt 15, ht 17 |
| normal | eval crystal.lt | 16 | 0 | 182 s | model 14-2-0 |
| normal | eval crystal.ht | 16 | 0 | 115 s | model 9-7-0 |
| hard | tune crystal.lt | 64 | 1 | 105 s | |
| hard | tune crystal.ht | 64 | 0 | 62 s | |
| hard | lt vs ht | 32 | 0 | 66 to 81 s | lt 18, ht 14 |
| hard | eval crystal.lt | 16 | 0 | 105 s | model 9-7-0 |
| hard | eval crystal.ht | 16 | 0 | 60 s | model 7-7-2 |

- **lt against ht** is even at both difficulties: lt won 33 of 64 overall (Wilson 95% 0.39 to 0.64). **Not
  significant.** These cells replace run 9's sword-against-crystal cells, which were a one-tick anchor kill.
- **Normal crystal.lt eval, model 14-2:** exact binomial p = 0.004. That passes a Bonferroni correction over the 6
  crystal evals (threshold 0.0083). In run 9 the same cell was 8-8. On Easy in this run the model went 4-10, and on
  Hard 9-7. Treat it as one cell to replicate, not a result. A rerun of that eval on run 10's model would settle it.
- Fights end faster as difficulty rises, as in run 9 (theory A7).

## Nethpot timeouts

The nethpot mirror cells (tune, validate and eval) have a 240 s limit:

- Run 10: 31 of 88 matches timed out (0.35).
- Run 9: 22 of 88 timed out (0.25).
- The difference is +0.10, p = 0.14. **Not significant.** Ping may play a part, but this run cannot tell.

A timed-out match is a real fight that runs out of time, not a stuck bot. Example:
`fights/G31/fight-20261208-073259-G31-141-G32.log.gz` (not committed), round 4 tune cell, match 1.

- It ran the full 4,800 ticks, and the bots' health went up and down for the whole of it.
- G31 dealt 421.8 damage and took 456.2 over 169 attacks.
- Both bots kept healing with potions and food (`dec=eat`, `dec=mend` near the end).
- Decided nethpot mirrors last 165 to 192 s on average, so a 240 s limit cuts off the long tail. Later plans should
  give nethpot mirrors 480 s, the way run 9 gave crystal mirrors 600 s.

## Open: weapon kits against crystal on Easy

In this run, sword, axe and uhc against crystal on Easy ended in 1 to 3 s (4 matches per cell, sides 2-2). In run 9
the same cells took 37 to 60 s. That looks like the anchor one-shot run 9 saw on Normal and Hard, now on Easy too. The
fight logs need reading before these cells are used for anything. Until then they measure nothing.

## Server and fleet

- Server tick P95 stayed under 40 ms, except for two single readings of 41.1 and 44.1 ms. The checks right after each
  read about 25 ms.
- Training ran at nice 19, as in run 9.

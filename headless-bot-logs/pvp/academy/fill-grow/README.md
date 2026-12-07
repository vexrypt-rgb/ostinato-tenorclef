# Growing cells, handing bots back, and fill batches (run 7, live)

Code: a658146 ("academy: grow running cells onto free bots, hand back idle ones, and fill idle bots with short
recorded fights"). Paper 26.3 on 127.0.0.1:25566, a 90-bot fleet, concurrent 36, maxPads 8, on a 4-core machine.

## What was wrong

At 09:00 UTC, run 7 part 2 (`train-1v1-7-p2`) had 90 bots ready but only 14 fights running. At 09:06
(`before-academy-summary.json`), 4 cells were running and 1 was training:

- 43 cells pending behind a `train` cell (`c026-train-gate`), which waits for every cell before it.
- The cells it waited for were long: two `ranked:mace` tune cells (16 matches, up to 10 min each) and a 80-match
  `uhc@iron` tune cell, each on **1 pad**. Pads were fixed when a cell was seated, at a busy moment.
- The rest of the fleet sat idle.

## What changed

The fleet was stopped at 09:06 and restarted on a658146. Part 3 (`train-1v1-7-p3`, the 48 cells left) was started with:

```
"fill": {"mode": "dataset", "kits": "sword,axe,uhc", "timeoutMs": 120000, "matchesPerPad": 2}
```

- About a minute after the start, the long cells (`c011`/`c030` mace, `c029` uhc 80 matches) ran on **8 pads** each
  (`maxPads`), up from 1.
- About 15 fillers were running on the bots that were left.

## Numbers

Fights in progress, averaged over 15-minute buckets. Computed by `occupancy.py` from each cell's `results.jsonl`, as
the interval `endMs - fightMs .. endMs`. A fight counts only once it has ended, so the last bucket is partial
(`occupancy.txt`):

| UTC bucket | plan cells | fill | total |
|---|---|---|---|
| 08:30 | 15.1 | 0 | 15.1 |
| 08:45 | 19.3 | 0 | 19.3 |
| 09:00 (restart at 09:06) | 19.7 | 3.7 | 23.4 |
| 09:15 | 20.3 | 19.1 | **39.5** |

- **Plan progress.** Part 3 finished 43 of its 48 cells in 28 minutes (09:08 to 09:36). Part 2 finished 55 cells
  in about 1 h 50 min.
- **Fill.** 1291 filler cells and 2635 recorded 1v1 fights (sword, axe and uhc) by 09:36, all tagged
  `train-1v1-7-p3/f…` for the next `train` cell.
- **Filler overhead.** A filler cell on 1 pad with 2 matches lasted 25.0 s on average, with 20.6 s of fighting, so
  about 18% went to setup. Later parts use `matchesPerPad: 6`.
- **Server and fleet health at 09:36, with 33 cells running** (`after-tick.txt`, `after-health.json`,
  `after-top.txt`):
  - Paper `tick query`: average 20.0 ms, P95 26.2 ms, P99 37.7 ms.
  - Host CPU 47% busy; fleet tick work 17.0 ms of the 50 ms budget on 4 tick threads.

## Reproduce

```
python3 occupancy.py <runs>/train-1v1-7 <runs>/train-1v1-7-p2 <runs>/train-1v1-7-p3
```

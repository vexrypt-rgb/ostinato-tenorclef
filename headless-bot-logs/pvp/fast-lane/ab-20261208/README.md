# Stage 1 A/B, 8 Dec 2026: Paper vs in-process server

Same plan, same fleet code, same academy, two servers:

- **paper**: a local Paper 26.3 server on 127.0.0.1, bots over TCP, academy admin over RCON.
- **inprocess**: `--server inprocess`, the vanilla 26.3 server inside the fleet JVM, bots over in-memory links, lockstep.

Plan for each arm: kits `sword, axe, uhc, ranked:smp, ranked:pot`, 60 matches per kit, 8 bots, at most 4 pads,
2700 s limit per kit. Ping 0 in both arms (local Paper has sub-millisecond ping; in-process ping is whole ticks).

Files:

| Path | What |
|---|---|
| `paper/<kit>.json` | Paper arm: wall time, game time, matches, academy outcome, every `acs-fight` record |
| `inprocess/<kit>.json` | In-process arm, exact lockstep (`--arena-jitter 0`) |
| `inprocess-jitter-uhc25/uhc.json` | In-process, uhc only, jitter 0.25, seed 1 (first check of the fix) |
| `inprocess-jitter-all25/<kit>.json` | In-process, all kits, jitter 0.25, seed 1 (the shipped default) |
| `report.md` | `fastlane_ab.py compare paper inprocess` |
| `report-jitter.md` | `fastlane_ab.py compare paper inprocess-jitter-all25` |

## Results

Fights per hour are matches over **wall** seconds. 95% intervals in brackets (Poisson rate ratio; Wilson for
proportions, Newcombe for their differences; Welch for differences of means).

| Kit | Paper /h | In-process /h, jitter 0 | ratio | In-process /h, jitter 0.25 | ratio |
|---|---|---|---|---|---|
| sword | 2494 [1937, 3212] | 13416 [10417, 17279] | 5.38 [3.76, 7.69] | 13416 [10417, 17279] | 5.38 [3.76, 7.69] |
| axe | 2099 [1630, 2704] | 17851 [13860, 22991] | 8.50 [5.95, 12.16] | 18000 [13976, 23183] | 8.58 [6.00, 12.26] |
| uhc | 765 [594, 986] | 3364 [2612, 4333] | 4.40 [3.07, 6.29] | 7176 [5572, 9242] | 9.38 [6.56, 13.41] |
| ranked:smp | 313 [243, 403] | 2766 [2147, 3562] | 8.83 [6.17, 12.63] | 3364 [2612, 4333] | 10.74 [7.51, 15.36] |
| ranked:pot | 118 [92, 152] | 1267 [984, 1632] | 10.71 [7.49, 15.32] | 1330 [1033, 1713] | 11.24 [7.86, 16.08] |
| **all** | 362 [323, 405] | 3167 [2828, 3547] | **8.76 [7.46, 10.28]** | 3792 [3386, 4246] | **10.49 [8.94, 12.31]** |

Sword gains least. Its fights are the shortest (about 55 ticks), so per-match work outside the fight (the academy's
setup, kit and teleport round trips) is a larger share; that explanation is not yet measured.

### Outcomes (jitter 0.25 against Paper)

- Decided fights: 60/60 in both arms for sword, axe, uhc and smp. Pot: 1/60 on Paper, 0/60 in-process; both arms
  run out the 2400-tick clock almost every time. That is the pot kit's bots, not the server: it happens on Paper too.
- Fight value (`acs-fight`, one record per bot per fight), differences in-process minus Paper. Significant at 95%:
  - smp `margin` +0.038 [0.009, 0.067] (fights a little more one-sided)
  - axe `ticks` −4.8 [−9.0, −0.6]
  - sword `ticks` +10.8 [7.2, 14.5]
  - pot `least` +0.008 [0.001, 0.015]
- Everything else (margin, dealt, ticks, least, score for every kit) is not significant. Full tables in
  `report-jitter.md`.
- Some in-process kits have 117 or 118 records instead of 120: one or two fights ended in a way that left one side's
  record unwritten (the academy still counted the match). Not seen on Paper. Not yet explained.

These remaining differences are why the fast lane only tunes and trains: anything it finds must be confirmed on Paper
before it counts.

### The uhc livelock (why the default jitter is 0.25)

With exact lockstep, 23 of 60 uhc fights ran out the clock (decided 0.62 [0.49, 0.73] vs 1.00 on Paper). Fight logs
show both bots, mirrored and in phase, repeating one loop: shield up, the other swaps to axe, shield drops before the
axe lands, swap back to sword, repeat. On Paper, packets that a client sends just before a server tick sometimes land
just after it, which breaks the phase lock within a few rounds. In lockstep they never do.

`LockstepLink` now holds a whole round's frames one extra tick, each way, with chance p (seeded per link, order kept).
At p = 0.25 uhc decided 60/60 and the uhc margin difference became not significant (−0.075 [−0.152, 0.002]).

The loop itself is a weakness of the shared `#pvp` code (two identical bots can phase-lock); the jitter does not fix
it, it only restores the timing noise a real server has. It is reported, not changed here.

## How it was run

Memory gates: each arm started only with at least 2200 MB (Paper arm) or 1900 MB (in-process arm) of free commit.
Arms ran one at a time, with nothing else heavy running. Paper `-Xmx1024m`, Paper-arm fleet `-Xmx700m`, in-process
fleet `-Xmx1500m`.

Paper arm (RCON password from an environment variable, never on disk in the repo):

```
java -Xms512m -Xmx1024m -XX:+UseG1GC -jar server.jar nogui
# rcon: whitelist off, gamerule spawn_mobs false, gamerule spawn_monsters false,
#       gamerule advance_time false, gamerule advance_weather false, time set noon, weather clear
java -Xmx700m -XX:+UseG1GC -Djava.awt.headless=true -Dostinato.runMode=headless --enable-native-access=ALL-UNNAMED \
  -Dostinato.rcon.port=25592 -Dostinato.pvp.logdir=fights -cp <headless classpath> \
  baritone.headless.HeadlessMultiLauncher --host 127.0.0.1 --port 25591 --bots 8 --prefix A --no-stdin \
  --seconds 14400 --control-port 18194 --config-root cfg
python tools/academy/fastlane_ab.py run --control-port 18194 --pvplogs <fleet dir> --out paper --label paper \
  --kits sword,axe,uhc,ranked:smp,ranked:pot --matches 60 --max-pads 4 --min-bots 8 \
  --academy-dir <fleet dir>/academy-out --limit-secs 2700
```

In-process arm (jitter 0.25 shown; the `inprocess/` run used `--arena-jitter 0`, before the option existed):

```
java -Xmx1500m -XX:+UseG1GC -Djava.awt.headless=true -Dostinato.runMode=headless --enable-native-access=ALL-UNNAMED \
  -Dostinato.pvp.logdir=fights -cp <headless classpath> \
  baritone.headless.HeadlessMultiLauncher --server inprocess --arena-dir arena --arena-jitter 0.25 --arena-seed 1 \
  --bots 8 --prefix B --no-stdin --seconds 14400 --control-port 18196 --config-root cfg
python tools/academy/fastlane_ab.py run --control-port 18196 --pvplogs <fleet dir> --out inprocess-jitter-all25 \
  --label inprocess-jitter-0.25 --kits sword,axe,uhc,ranked:smp,ranked:pot --matches 60 --max-pads 4 --min-bots 8 \
  --academy-dir <fleet dir>/academy-out --limit-secs 2700
```

Reports:

```
python tools/academy/fastlane_ab.py compare paper inprocess > report.md
python tools/academy/fastlane_ab.py compare paper inprocess-jitter-all25 > report-jitter.md
```

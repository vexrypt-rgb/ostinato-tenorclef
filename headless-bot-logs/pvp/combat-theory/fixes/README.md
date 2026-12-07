# Part 1 fixes found while watching run 8

Run 8 (`train-1v1-8`, the run-7 plan of 132 cells, base code `f770309`) on this container. These were found in its
first 25 minutes (15:13 to 15:37 UTC, 2026-12-07). Each fix has a test that fails on the old code.

## 1. A bot in lava stopped fighting (headless only)

**Seen.** In UHC, half of the fight logs ended "lost" after a median of 2 to 5 seconds while both fighters were
healthy and within 4 blocks (136 of 272 UHC logs, against 141 of 1,485 in the sword kit). After the log ended, the bot
stood still until the other bot killed it.

**Cause.** The fleet log has the same error 234 times from 15:13:10 to 15:36:24, and no other fight error:

```
[HeadlessPvp] cancelled after fight error: java.lang.NullPointerException: Cannot invoke
  "EnvironmentAttributeSystem.getDimensionValue(EnvironmentAttribute)" because the return value of
  "Level.environmentAttributes()" is null
    at Entity.updateFluidInteraction(Entity.java:1866)
    at Entity.baseTick ... Player.tick
    at baritone.headless.HeadlessSelfMirror.tick(HeadlessSelfMirror.java:121)
    at baritone.headless.HeadlessLiveDriver.pvpTickBody(HeadlessLiveDriver.java:1331)
```

In lava, the 26.3 entity tick reads the dimension's `FAST_LAVA` attribute (checked with `javap` on
`Entity.updateFluidInteraction`). `HeadlessLevel.environmentAttributes()` returned null, so the bot's own physics
mirror threw on its first tick in lava. `HeadlessLiveDriver.pvpTick` caught it and cancelled the fight. UHC is the only
kit in the plan with a lava bucket. The first error was 10 s after run 8 started, so UHC fights in run 7 (same
`HeadlessLevel`) were very likely hit too. Its UHC numbers (eval 16-20-4, 13% tune timeouts) were measured on bots
that stopped fighting when they touched lava.

**Fix.** `HeadlessLevel` builds its attribute system from its dimension type's constant attributes, as vanilla's levels
start from (`EnvironmentAttributeSystem.addDimensionLayer`). It is per level, so there is no shared state.
`FAST_LAVA` reads false, as in the Overworld the arenas are in.

**Test.** `HeadlessPvpTest.aFightInLavaKeepsGoing`: a bot standing in lava fights for 30 ticks. On the old code it
fails with the same NullPointerException; with the fix it passes.

**After.** The fleet was restarted on `2c4935e` at 15:45:28 UTC (run 8 part 3). Fleet log, fight errors: 292 before
the restart (all this one), 0 after (to 15:57). UHC fight logs, from `fightlog.py summary fights --since <time>`:

| | logs | ending "lost" | median length | swings a fight | dealt a fight |
|---|---:|---:|---:|---:|---:|
| before (15:13 to 15:37, base code) | 272 | 136 (50%) | 98 ticks | 2.0 | 15.8 |
| after (15:46 to 15:57, fix) | 524 | 34 (6.5%) | 280 ticks | 10.6 | 36.5 |

The "after" logs also carry the fixed death result (251 deaths against 218 wins; the rest are cut short at a stop).

## 2. The fight log and the dataset said "lost" for most deaths (headless only)

**Seen.** Pairing the two logs of each fleet fight (same two bots, opened within 2 s) in this run's logs:

| loser's log says | winner's log says | fights |
|---|---|---:|
| lost | win | 683 |
| death | win | 202 |
| lost | lost | 385 (mostly benchmark fights stopped at their time limit) |
| death | lost | 5 |

The academy's own results were right: the arena counts the server's death messages. But the fight logs, and the
dataset result that `train_gate.py --winners-only` filters on, called three deaths in four "lost", the stop's reason.

**Cause.** A headless bot keeps its player object across a respawn. The death's stop reaches `PvpProcess` before the
fight's next tick, so `PvpRecorder.end` never sees the bot at 0 health. `PvpProcess` already counted the death for the
fleet learner (the server's PlayerCombatKill count, `ICombatWorld.deaths`), but did not tell the recorder.

**Fix.** `PvpRecorder.markDeath()`, called where `PvpProcess` counts a death from the server's count. On a client the
count is -1 and nothing changes. `tools/academy/fightlog.py` reads logs written before the fix by pairing them: a "lost"
whose other side says "win" counts as a death (`--no-pair` turns that off).

**Test.** `HeadlessPvpTest.aFightStoppedRightAfterTheDeathIsLoggedAsADeath`: on the old code the log ends
`#end result=lost`; with the fix it ends in `death`, and so does the dataset's result line.

**What it changed in the analysis.** Before pairing, "the fighter who dealt the first damage won" read 0.30 in the
sword kit (wrong: most losses were not counted). After pairing it is 685 of 1,336 = 0.51 (95% interval 0.49 to 0.54):
**not significant**. Dealing the first damage does not predict the winner of a sword mirror between these bots.

## 3. Learner contexts per academy kit (opt-in; Part 3 candidate)

See `../part3/` once its A/B is run. Off unless a plan says `"kitContexts": true`.

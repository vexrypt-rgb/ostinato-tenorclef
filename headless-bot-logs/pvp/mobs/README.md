# Mobs in the academy: smoke checks

The `pve` format (`HeadlessArena.Format.PVE`): one bot against one mob that the server summons on the pad. The bot
fights it with `pvp mob <name>` (`PvpProcess.attackMob`). These are smoke checks that the format works end to end.
They are not measurements of fighting skill.

## Setup

- A separate 4-bot fleet (`M1`–`M4`, control port 18086), built from the working tree at `62c025b` plus the pve
  changes (snapshot `e8-mobs`). It ran beside run 10 on the same Paper server, on its own pads at z = 9000. No
  artificial ping. Server difficulty was whatever run 10's part had set (Easy or Normal).
- Kit `sword` (diamond sword, iron armour) in every match. Plans: `mobsmoke-1.plan.json` and `mobsmoke-3.plan.json`;
  they were sent straight to the fleet's `/academy/start`, not through keepalive, so as not to touch run 10's
  difficulty.

## mobsmoke-1: one fight against each default mob (fight mode, 17 matches)

Results: `mobsmoke-1.results.jsonl`.

| Outcome | Mobs |
|---|---|
| bot won (15) | zombie, husk, skeleton, stray, spider, creeper, witch, vindicator, pillager, wither skeleton, piglin brute, wolf, polar bear, zombified piglin, piglin |
| mob won (1) | iron golem (8.3 s) |
| timeout (1) | enderman (60 s) |

- Decided matches: 16 of 17. The bot won 15 of the 16 decided matches (Wilson 95% interval 72%–99%). With one fight
  per mob, the per-mob results are anecdotes.
- One fight log was read in full (`fights/M4/fight-20261208-060308-M4-1-m4x1384z9000.log.gz`, a zombie). It shows a
  real fight: 54 ticks, 3 swings, 2 hits, 17.4 damage dealt, 0.9 taken, `result=win`.
- **Fix that came out of it:** the enderman teleports up to 32 blocks when hit, past the pad's wall, so the match can
  only time out. It is no longer in `DEFAULT_MOBS` (a test asserts this).

## mobsmoke-2: lost to an outage (void)

A tune cell started at 06:05. At 06:06:40 the container ran out of memory and the kernel killed Paper, which keepalive
restarted. Neither fleet reconnected, and every match after that point timed out with no bot on the server. The cause
was memory: Paper (4 GB), run 10's fleet (3 GB heap), this smoke fleet (3 GB heap) and a Gradle test run together.
mobsmoke-3 repeats it with the smoke fleet at a 1 GB heap and no Gradle run beside it. The same outage voided cells of
run 10 part 4; see that run's README.

**keepalive fix:** before this, keepalive only checked that the fleet's control port answered. It now also counts
connected bots. A fleet whose bots are all off the server on two checks a minute apart is restarted
(`keepalive.stranded`, tests in `tools/academy/test_keepalive.py`).

## mobsmoke-3: autotune on mobs (tune mode, 60 matches)

Mobs in turn: zombie, skeleton, spider, husk, wolf, vindicator. Results: `mobsmoke-3.results.jsonl`.

- 60 of 60 matches decided, no timeouts. The bot won all 60 (Wilson 95% interval 94%–100%).
- The shared learner opened a `sword/mob` context: `k=26` completed pairs after 60 fights, no test yet
  (`mobsmoke-3.tune-mob-contexts.txt`). Mob fights are tuned apart from player fights, as designed.
- **Open:** one fight was counted under `sword/mob@6`, a 6-tick lag band, with no ping set. CombatLag measures the
  round trip from the fight itself and is still uncalibrated. Against a mob, whose hurt and knockback timing differs
  from a player's, it can misread. Calibrate it before a long pve run, or keep mob fights out of lag bands.
- **Signal:** a diamond sword in iron armour beats every one of these mobs, so the learner has only the fight value
  (damage dealt and taken, time) to go on, never a win or a loss. A run meant to teach should mix in harder mobs (iron
  golem, piglin brute, wither skeleton, vindicator in numbers) and weaker kits.

## Commands

```
python3 tools/academy/keepalive.py <smoke keepalive.json>    # ensure_fleet only, from a short script
curl -X POST localhost:18086/academy/start -d @mobsmoke-1.plan.json
python3 -m unittest tools/academy/test_keepalive.py
```

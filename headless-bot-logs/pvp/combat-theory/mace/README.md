# Mace: the breach slam that the mace never followed (combat theory M4, gap G7)

## What the logs show (run 8, before any change)

`breach.py` reads PvpRecorder v2 fight logs. A breach is a swing made in the air with an axe in hand while the foe's
flags on the tick before read B (blocking with a shield). For each breach the script records which side of the foe it
came from, whether the shield read down within 3 and 6 ticks, and what happened next.

```
python3 headless-bot-logs/pvp/combat-theory/mace/breach.py /home/user/pvp-train/fights --until $(date -d '2026-12-07 16:11 UTC' +%s)   # run 8
python3 headless-bot-logs/pvp/combat-theory/mace/breach.py /home/user/pvp-train/fights --since $(date -d '2026-12-07 17:22 UTC' +%s)   # ab-breach-1
```

Output in `breach-run8.txt`, 324 mace logs from run 8 (15:13 to 16:11 UTC, builds `f770309` and `2c4935e`):

| | count |
|---|---:|
| breach hits | 625 |
| from in front of the shield / behind / beside | 590 / 32 / 3 |
| shield read down within 3 ticks after | 593 |
| then: landed with no swing | 604 |
| then: a mace swing | 2 (0.1 damage on average) |

The axe does its job (26.3: an axe hit on a blocking shield disables it for 5 s, `Player.blockUsingItem` and
`Weapon.disableBlockingForSeconds`, checked with `javap`), but the mace never lands afterwards. In the code
(`CombatMace`, dive phase 2): after the axe hit, the swap back to the mace zeroes the attack charge. The landing gate
then wants `mace.landingCharge` (default 0.40, tuned range 0.2 to 0.9), and the bot reaches the ground first. Also,
the swing waits for our view of the shield to drop, which lags the server.

26.3 adds the smash bonus after the charge scales the base damage (`Player.attack`: `getAttackStrengthScale` and the
multiplies at offsets 48 to 73, `Item.getAttackDamageBonus` added at 154 to 157). So a mace swing at almost no charge
still carries the whole fall bonus.

## The change and its A/B

Trait `breachfollow` (commit `4f1d657`): for 6 ticks after an axe hit, while still falling more than 1.5, the mace
swings at any charge and does not wait for the shield to read down. Off by default.

Run `ab-breach-1` (fleet snapshot of `343965e`, 64 bots, Paper on Easy): `ranked:mace` mirror, 160 matches, 300 s limit,
`"sideTraits": [["breachfollow"], []]`. Plan in `../ab/ab-breach-1.plan.json`.

```
python3 ostinato/tools/academy/abtest.py runs/ab-breach-1 --json runs/ab-breach-1/abtest.json --fights fights
```

| | trait wins of decided | rate | 95% interval | p | timeouts |
|---|---:|---:|---|---:|---:|
| mace mirror | 63 of 98 | 0.643 | 0.544 to 0.731 | 0.006 | 62 of 160 |

**Significant.** How it wins, from the logs of the same 160 matches (`breach-ab-breach-1.txt`, both sides together, and a
per-side count of killing blows):

- The trait side followed a breach with the mace 80 times (both sides had 975 breaches between them; before the
  change, 2 of 625). 77 of the 80 follow-ups damaged the foe within 3 ticks, 4.9 a hit on average.
- The default side died to an airborne mace 45 times, the trait side 21 times.
- Damage dealt per 100 ticks moved little (3.27 against 3.40): the follow-ups are rare but they finish fights.

**Still left on the table.** 883 of the 975 breaches still ended in a landing with no swing. Of the trait side's
unfollowed breaches, the mace was not back in hand before the ground in 512, the bot landed the next tick in 283, and
the mace was in hand and in reach without a swing in 95. Falling about 0.9 a tick, a dive is in reach for 2 or 3 ticks,
and the bot spends a tick on each swap (`PvpProcess.select` reports the slot only once the game has applied it):
swap, axe, swap, mace needs 4. Next to try: hold the axe one tick before reach on a dive onto a raised shield.

Replication `ab-breach-2`: 69 of 116 (0.595, p = 0.051), not significant on its own; third run `ab-breach-3`: 64 of
121 (p = 0.59). 196 of 335 together (0.585); kept off (see `../ab/README.md`). The axe-early trait `breacharm` showed no effect (62 of 125 on top of breachfollow).

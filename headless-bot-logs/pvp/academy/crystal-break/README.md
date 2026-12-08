# crystal-break: why crystal fights were all draws

Every crystal fight in the training runs timed out. `train-crystal-mirrors.txt` covers the 48 crystal-mirror fight logs
still in the training fleet's log folder, 3.4 minutes on average. In them the sword did 119.6 health a fight and
everything else, crystals included, 19.6. Each side ate 10.1 golden apples a fight, and the median of the lowest health
a side reached was 9.65. The bots picked "crystal" on 54% of their ticks, but almost no crystal went off.

Two causes were found.

1. **The bot never hit a crystal it had chosen to break** (fixed in shared code; the client's #pvp changes too).
   `CombatExplosives.crystals()` looked at the crystal's foot (`position()`). It then checked the aim against the
   crystal's box centre, a block higher, with a 6 degree tolerance. From 2 to 3 blocks away those two directions are
   15 to 20 degrees apart, so the check never passed and the attack key was never pressed. The bot stared at the crystal
   until its 40-tick no-progress timer gave up, then went back to the sword for 60 ticks.
   Now `breakPoint()` picks a point on the crystal that the crosshair reaches: the ray hits the crystal's box before any
   other body or block, within interaction range. The look and the aim check both use that point. A crystal with no
   such point is skipped rather than stared at. Tests: `CombatCrystalBreakTest`.
2. **Easy difficulty makes a crystal weak against this armour.** This is a setting; nothing in the bot was changed for
   it. Explosion damage scales with difficulty: `explosion.json` and `player_explosion.json` both say
   `"scaling": "always"`, and `Player.hurtServer` halves it on Easy (`damage / 2 + 1`) before armour. Player melee is
   `when_caused_by_living_non_player`, so it is not scaled. The armour formula then takes a bigger share of a smaller
   hit. Against netherite with 20 protection points, a crystal one block from the feet does 3.89 on Easy, 11.94 on
   Normal and 18.85 on Hard (`damage-table.txt`, `blasttable.py`). The largest explosion drop in the logs is 4.58, and
   the Easy maximum is 4.77.

The bot's own blast estimate (`CombatGeometry.blast`) already uses this order: difficulty, then armour, then
protection. `worth-replay-train.txt` replays the placement rule (`worth()`) on the logged positions of every crystal
tick. On Easy, 88.8% of those ticks had a base the rule accepts, so the placement rule was not what stopped crystals.
On Normal only 3.1% would have one: the rule refuses any self-damage over 3 (with a totem) unless the blast kills, and
on Normal every flat-ground spot within reach costs 5 to 8. Running crystal on Normal or Hard would also need that
rule revisited.

## How it was run

The training fleet (20 bots, `--control-port 18085`, run train-1v1-6) was left running. A second fleet of 2 bots was
started from a separate git worktree of this commit, on the same Paper server, with its arena at x=6000, z=6000:

    ./gradlew --offline runHeadlessMulti -PmultiXmx=2g -PmultiArgs="--bots 2 --prefix D --host 127.0.0.1 --port 25566 --control-port 18086 --no-stdin --seconds 5400 --config-root $S/diagcfg" -Dostinato.pvp.logdir=$S/diagfights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=pvpfleet
    curl -X POST --data-binary @plan-before.json localhost:18086/academy/start

The plans differ only in the run id. Each is one `fight` cell: ranked:crystal.lt mirror, 3 matches, 3-minute limit.
The before batch ran with only the branch note added. The note is a log-only marker in the decision column of the fight
log, saying which branch the crystal code took (`@hit~` = a crystal chosen but the aim check failed, `@put-aim` = placing,
waiting for the crosshair, `@idle` = the 40-tick give-up, and so on). The after batch ran with the fix as well.

    python3 crystalnotes.py <logs>    # branch share of all ticks, explosion-like target drops
    python3 crystallife.py <logs>     # per log: lowest own health, damage taken, golden apples; decision mix
    python3 crystalhits.py <fights-root> <since> <until>   # the training fleet's crystal-kit logs
    python3 crystalworth.py <fights-root> easy|normal|hard  # worth() replayed on logged positions

## Results

| | before | after |
|---|---|---|
| matches decided (matrix) | 0 of 3 | 0 of 3 |
| ticks stuck aiming at a crystal (`@hit~`) | 55.4% | 0 |
| ticks in the 40-tick give-up (`@idle`) | 26.6% | 1.9% |
| explosion-like target drops a minute | 2.6 | 56.6 |
| explosion damage a minute | 4.7 | 128.2 |
| damage taken a fight log, median | 126.8 | 400.6 |
| lowest own health in a fight log | 6.76 to 9.97 | 0.20 to 1.46 |
| golden apples a fight log | 7 to 9 | 27 to 39 |

The crystals now go off: about 27 times as much explosion damage. The fights still reach the 3-minute limit. Each side
now takes about 400 in a fight, gets down to its last heart or two, and eats a golden apple every 5 to 7 seconds to
stay up. In a mirror on Easy the two sides trade evenly, and 64 golden apples plus 14 totems outlast 3 minutes.

`logs/` has one before log (`fight-20261207-061415-D1-2-D2`) and one after log (`fight-20261207-062457-D1-2-D2`).

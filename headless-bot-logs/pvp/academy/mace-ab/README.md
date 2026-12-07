# mace-ab: dive aim and dive charge, before and after

Ranked mace fights ended in draws: in train-1v1-4 (4-minute limit) 190 of 224 mace fight logs timed out. The bots dealt
about 113 a fight and ate about a dozen golden apples each, so the damage never got ahead of the healing.
`train-1v1-4-mace.txt` has the breakdown. Two causes were found in the logs and fixed:

1. **The dive aimed over the head** (commit f5a1ee6). The dive led its look by one tick of its own fall, for a click the
   client handles next tick, after the move. The headless input handles the click in the same tick, before the move.
   `diveray.py` replays each dive swing's ray from the logged eye and look against the target's box. The ray result
   predicts the damage: in run 4, 1507 rays hit and landed, 1468 missed and did nothing, and 229 disagreed.
   Fight `logs/fight-20261207-013409-G11-163-G19.log.gz` tick 343 is the example in `CombatMaceDiveLookTest`.
2. **The dive arrived under-charged** (commit 8a4e2e2, shared code: the client's #pvp hop changes too). The hop took the
   wind charge from the hotbar and went back to the mace in the air. Each change of held item restarts the mace's
   33-tick charge. Now the wind charge is thrown from the offhand and the mace stays in the hand.

## How it was run

Paper on 127.0.0.1:25566, no anticheat, 20 headless bots:

    ./gradlew runHeadlessMulti -PmultiXmx=6g -PmultiArgs="--bots 20 --prefix G --host 127.0.0.1 --port 25566 --control-port 18085 --no-stdin --seconds 43200 --config-root $S/acad/config" -Dostinato.pvp.logdir=$S/acad/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=pvpfleet -Dostinato.spsa.batch=40
    curl -X POST -H 'Content-Type: application/json' --data-binary @plan-before.json localhost:18085/academy/start

`plan-before.json` and `plan-after.json` are the same apart from the run id. Each has 8 plain bot-vs-bot `fight` cells of
ranked:mace, 4 matches each, with a 10-minute limit. The before batch ran on the fleet with 1522584 loaded. The fleet
was then restarted on 8a4e2e2 for the after batch. `before.txt` and `after.txt` are the three scripts over the fight
logs in each batch's time window. They count fight logs, two per match, one from each side.

    python3 macehits.py <fights> <since> <until>     # target health drops by what we did, attacks, dive charge
    python3 macecharge.py <fights> <since> <until>   # dive mace swings: landed share and size by charge and fall
    python3 diveray.py <fights> <since> <until>      # dive mace swings: does the ray from this tick's eye hit the box

## Results

| | before (1522584) | after (8a4e2e2) |
|---|---|---|
| matches decided (matrix) | 27 of 39, 12 timeouts | 32 of 32, 0 timeouts |
| dive mace swings | 1040 | 882 |
| ray from this tick's eye misses the box | 529 (51%) | 3 (0.3%) |
| dive swings that did damage | 463 (45%) | 746 (85%) |
| charge at the dive swing, median | 0.69 | 1.0 |
| dive swings at charge 0.9 or more | 8.75% | 76% |
| target health drop per landed dive, median | 5.9 | 6.3 |
| dive damage per fight log | 44.0 | 76.2 |

The dive mostly gained by landing: twice the share of swings now do damage. Each landed dive gained little, median
5.9 to 6.3. In the before batch the few full-charge dives averaged 11.2. That was a selected sample: those 95 swings
fell a median of 8.7 blocks, against 6.1 for the rest. After the fix most full-charge dives come from a hop, with a
median fall of 5.2 blocks, and the landed ones average 7.3.

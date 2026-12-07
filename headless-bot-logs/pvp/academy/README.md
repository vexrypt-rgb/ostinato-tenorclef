# Combat academy: live evidence

Paper 26.3 on 127.0.0.1:25566 (RCON 25576), no anticheat plugins, Easy difficulty with the mob gamerules off.
16 headless bots. Every run below used the same fleet command; the fleet was restarted on new code between runs:

```
cd ostinato && ./gradlew runHeadlessMulti -PmultiXmx=6g \
  -PmultiArgs="--bots 16 --prefix G --host 127.0.0.1 --port 25566 --control-port 18085 --no-stdin --seconds 14400 --config-root $R/config" \
  -Dostinato.pvp.logdir=$R/fights -Dostinato.rcon.port=25576 -Dostinato.rcon.password=...
curl -X POST 127.0.0.1:18085/academy/start -H 'Content-Type: application/json' --data-binary @<plan>.json
```

Each run folder holds `plan.json`, `matrix.jsonl` (one summary per cell), `report.md`, and per cell
`results.jsonl` (one line per match). The training cell also has `train.log` and `gate.report.json`; the model file
itself is not committed (`gate.bin.txt` gives its size). The per-bot fight logs and datasets stayed in the scratch
directory and are not committed.

## 1. kitcheck-everything: every kit, 624 of 624

Plan: `{"mode":"kitcheck","kits":"everything"}`. Every family at every tier and in every armour (624 kits) was handed
out by RCON, one kit per side, 8 pads at a time.

- **Result:** 624 matches; 1246 item checks with 0 failures; 0 admin errors; 137.5 s. The bare@none kit has no items to
  check, so there are 1246 checks rather than 1248.
- **Negative controls:** run by hand against the same server. Each of these replies is caught as an admin error by
  `HeadlessArena.adminError`, and `HeadlessArenaTest.adminRepliesThatMeanAFailedCommandAreErrors` pins them:
  - a misspelt item: `Unknown item ...<--[HERE]`
  - a slot that does not exist: `Can't find element 'minecraft:hotbar.9'`
  - an absent player: `No entity was found`
  - an over-stacked pearl: `minecraft:ender_pearl can only stack up to 16`
  
  The accepted reply (`Replaced 1 slot(s) on G1 with [...]`) is not an error. Separately, a refused `item replace`
  leaves the item out of the bot's inventory, which the inventory check (`kitMissing`) reports.

## 2. curriculum-1: formats, kits, matchups, dataset, training, evaluation (55 cells, 0 failed)

Plan: `plan2.json`, with a 90 s timeout and a 360 s budget per cell.

**Formats, diamond sword in iron armour, 6 matches each.** Every match was decided. Mean fight length:

| 1v1 | 2v2 | 3v3 | 4v4 | 2v2v2 | 2v2v2v2 | ffa4 | ffa8 | uneven:1v2 |
|---|---|---|---|---|---|---|---|---|
| 3.5 s | 5.0 s | 5.4 s | 10.0 s | 7.4 s | 14.5 s | 8.8 s | 15.3 s | 4.5 s (the 2-side won 6 of 6) |

**Every family, sword tier and armour tier, in 1v1 mirrors, 4 matches each.** All 4 were decided except in these cells:

| Kit | Decided | Cause (from the per-bot fight logs) |
|---|---|---|
| sword.copper | 0/4 | `CombatInventory.SWORDS`/`AXES` had no copper tier: 1800 of 1800 ticks decided `swap` |
| bare, bow, crossbow, trident | 0/4 each | no sword, axe, spear or mace: `CombatMelee.prepare` selected slot -1, `swap` on every tick, and the bots stood 6 blocks apart. The trident bots threw their tridents in the first 11 ticks, then froze the same way |
| crystal | 0/4 | not frozen: 586 crystal, 581 strafe, 369 eat and 138 hit decisions; with 3 totems and 16 apples each, 90 s is too short |
| spear | 1/4 | not frozen: flee 656, spear_back 585, spear_charge 244, spear_close 105; slow |

**Matchups (8 each), wins per side.**

| Matchup | Wins |
|---|---|
| sword vs axe | 6 / 2 |
| shield vs mace | 8 / 0 |
| sword vs spear | 8 / 0 |
| sword vs bow | 8 / 0 |
| shield vs crossbow | 8 / 0 |
| axe vs trident | 8 / 0 |
| netherite sword vs wooden sword | 8 / 0 |

**Dataset, then training.** The dataset cells were 1v1 and 2v2, sword and axe, 8 matches each; all 32 were decided.
Training used `train_gate.py --tag curriculum-1 --epochs 20` on 96 fights (147 train rows, 42 validation rows). Loss
fell from 1.325 to 0.379. Train accuracy was 0.878; validation accuracy 0.786.

**Evaluation of the trained model (`@trained`).** One random side of each match used the model; 10 matches per format.

| Format | W-L | Rate [95%] | Fair share | Lift |
|---|---|---|---|---|
| 1v1 | 3-7 | 0.30 [0.11, 0.60] | 0.50 | 0.60 |
| 2v2 | 4-6 | 0.40 [0.17, 0.69] | 0.50 | 0.80 |
| 2v2v2 | 2-8 | 0.20 [0.06, 0.51] | 0.33 | 0.60 |

Every interval contains the fair share, so these results show no evidence that this model helps or hurts. A model
trained on 96 fights is not enough; the pipeline works from end to end, but the model needs far more data.

## 3. copper-fix-1: copper swords and axes after the fix

The fix adds copper to `SWORDS`/`AXES` and to the headless `weaponScore`. Plan: `plan-copper.json`.

- **Kit check:** 16 of 16 copper kits passed (sword and axe, every armour).
- **Fights:**

| Kit | 1v1 | 2v2 |
|---|---|---|
| sword.copper | 8/8, 6.3 s (was 0/4) | 8/8, 11.8 s |
| axe.copper | 8/8, 6.0 s | 8/8, 7.9 s |
| sword.stone (control) | 8/8, 7.0 s | 7/8, 13.2 s |
| axe.stone (control) | 8/8, 7.1 s | 8/8, 10.2 s |

- **Matchups:** copper sword vs stone sword 3/5; copper axe vs copper sword 4/4.

## 4. unarmed-fix-1: no melee weapon after the fix

The fix: `CombatMelee.prepare` fights with whatever is in hand when there is no weapon. Plan: `plan-unarmed.json`.

| Cell | Before (curriculum-1) | After |
|---|---|---|
| 1v1 bare | 0/4 | 8/8, 40.9 s |
| 1v1 bow | 0/4 | 8/8, 40.5 s |
| 1v1 crossbow | 0/4 | 8/8, 38.9 s |
| 1v1 trident | 0/4 | 8/8, 26.3 s |
| 1v1 sword (control) | 4/4, 2.8 s | 8/8, 3.5 s |
| 2v2 bare | - | 4/8 (4 timeouts), 52.7 s |
| 2v2 trident | - | 6/8 (2 timeouts), 25.0 s |
| trident vs axe | 0/8 wins | 6/8 wins |
| bow vs sword | 0/8 wins | 1/8 wins |
| bare@iron vs bare@none | - | 8/0 |

## Unit tests for the fixes

- `CombatWeaponTiersTest` checks that the tier lists match every `*_sword`, `*_axe` and `*_spear` in the item
  registry.
- `HeadlessPvpTest.aFighterWithNoMeleeWeaponStillFights` failed before the fix ("holding minecraft:air: it hit the foe
  (0 attacks)") and passes after it.

## Still open, from these runs

- Crystal 1v1 mirrors last longer than 90 s.
- Spear mirrors are slow.
- Bow and crossbow lose to melee (bow vs sword 1/8).
- 2v2 bare fights often time out.
- The thrown trident is never picked up again.

## 5. ranked-kits-1 and ranked-kits-2: the ranked kits

The `ranked:` kits copy PvPTiers' published testing kits (pvptiers.com `/api/tierlists`, fetched 2026-12-06): pot,
nethpot, smp, mace, crystal.lt and crystal.ht. Their contents and the differences from the published lists are in
`ostinato/docs/combat-academy.md`. Both runs used 20 bots and `"concurrent": 8`.

- **Kit check (ranked-kits-1, `plan-ranked.json`).** 6 of 6 kits passed: every enchanted item and potion was accepted
  by the server and reached every fighter, with 0 admin errors. Separately, `KitCatalogueTest` parses every item with
  the game's own `ItemParser`.
- **Fights with a 120 s timeout (ranked-kits-1).** Only SMP was decided: 6/6 in 1v1 (36.6 s mean) and 6/6 in 2v2
  (57.6 s). Pot, nethpot, mace and both crystal kits timed out in every match, in 1v1 and 2v2 (5 of 5 each). These are
  real fights: the logs show 132 hits, 57 potions and 43 eats in one 120 s pot fight. Healing potions, totems and
  golden apples simply last longer than 120 s.
- **Fights with a 300 s timeout (ranked-kits-2, `plan-ranked2.json`), 1v1, 4 matches each:**

| Kit | Decided | Mean decided fight |
|---|---|---|
| ranked:pot | 4/4 | 194.7 s |
| ranked:nethpot | 4/4 | 242.2 s |
| ranked:smp | 4/4 | 42.9 s |
| ranked:mace | 1/4 | 155.5 s |
| ranked:crystal.lt | 0/4 | - |
| ranked:crystal.ht | 0/4 | - |

In the crystal fights, both fighters' health drops to 1-1.7 (a G6 vs G7 log: 3177 crystal decisions, 1296 eat, 216
mend), but 8 or 14 totems, golden apples and Mending outlast 300 s. The ranked preset now uses a 300 s timeout.

## 6. mixed-c1, mixed-c8, mixed-c8b: several cells at once

The same plan was run three ways: 1v1, 2v2, uneven:2v3, 3v3 and uneven:4v4v5, diamond sword, 6 matches each,
20 bots. Wall time runs from the first match's start to the last match's end, read from `results.jsonl`.

| Run | `concurrent` | Seating | Decided | Wall time |
|---|---|---|---|---|
| mixed-c1 | 1 | one cell at a time | 29/30 (1 timeout in 3v3) | 270.0 s |
| mixed-c8 | 8 | plan order | 30/30 | 199.5 s |
| mixed-c8b | 8 | largest formats first | 30/30 | 142.5 s |

- **mixed-c8.** The four small cells started together on lanes 0-3. The 4v4v5 (13 players) waited for their bots and
  was the critical path.
- **mixed-c8b.** The 4v4v5 and the 3v3 started together (19 of 20 bots); the smaller cells followed as bots came free.
- **Caveat.** mixed-c1 lost about 90 s to its one timeout, so the speed-up of seating side by side for this plan is
  about 1.4× to 1.9×.

Unit tests:
- `CombatAcademyTest.mixedFormatsFightSideBySideOnTheirOwnPadsAndBots`: a 1v1, a 2v3 and a 4v4v5 at once, on 3 rows
  of pads with 20 distinct bots, and no fighter in two matches.
- `largeFormatsAreSeatedFirstAndACellThatDoesNotFitHoldsItsPlace`
- `trainingWaitsForEveryEarlierCellAndTheEvalForTraining`

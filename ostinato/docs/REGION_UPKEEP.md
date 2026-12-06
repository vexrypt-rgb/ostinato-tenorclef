# Region upkeep (`#baseline`)

First playable slice of "repair the damage to this saved wall, but keep the doorway I added". Static masonry,
pre-stocked materials, a baseline the player approves and that survives restarts. Minecraft Java 26.3 Fabric client.

## Player flow

```
#baseline save wall 4,-60,6:13,-57,6      snapshot the loaded region (or select it with #sel first)
#baseline accept wall cells=7,-60,6;7,-59,6   "this doorway is intended" (box=x1,y1,z1:x2,y2,z2 also works)
#baseline exclude wall cells=...          unmanaged: never compared, restored or reported
#baseline policy wall restore-missing-masonry cap=16 supply=4,-60,2 [interval=5s]
#baseline policy wall restore-approved-families families=masonry,timber cap=16 supply=4,-60,2
#baseline policy wall manual-review-only | box=... | clear
#baseline supply wall 4,-60,2 | clear     designate supply chest for automatic material withdrawal
#baseline watch wall [on|off]             toggle scheduled background checks for this saved region
#baseline resume [wall] | status [wall]   clear cap/shortage pause or inspect upkeep status
#baseline check wall                      matched / needs review / would restore / materials / unknown
#baseline repair wall [box=...|confirm]   restore authorized damage (withdraws from supply chest if needed)
#baseline stop | list
```

`#baseline` is owner-only; a baseline is what the player approved, so no roster member can change or apply one.

## What a baseline is

`RegionBaseline` (pure Java, `baritone.swarm.rts`) stored as text in `<swarmCenterDir>/baselines/<name>.baseline`:
world id (save folder, or server address) and dimension, the region, the managed cells with structural state, accepted
edits (a cell approved as air for a doorway, or as another block), explicit exclusions and standing zones. It is bounded
to 64 blocks an edge and 20 000 managed cells, and `check` / `repair` refuse a baseline saved in another world or
dimension.

Only structural state is recorded and compared: log axis, slab bottom/top, straight-stair facing and half (the same set
`BlockStateSpec` can place). Waterlogging, stair shape and other neighbour-derived or transient state is ignored.
Anything with a block entity (chests, barrels, furnaces, signs) is recorded as an exclusion at save time, and is never
overwritten, refilled or cleared later; fluids, plants and other non-masonry in the box are not managed.

## Diff rules

Using only client-visible state, every managed cell is exactly one of:

| verdict | meaning |
| --- | --- |
| match | in its approved state |
| unknown | its chunk is not loaded on the client; stays unknown until revisited, never "missing" |
| restore | differs, and an explicit selection or a standing zone authorizes it |
| review | differs and nothing authorizes it (a client cannot tell a player edit from an explosion), or it is an accepted opening that was filled, or a container is involved |

`repair` first checks the inventory (a repair needs the blocks it restores, pre-stocked; it refuses with the exact shortage
such as `stone_bricks 4 short (has 2, needs 6)` instead of searching), then hands only the `restore` cells to
`BlueprintBehavior.repairCells`, which reuses the Phase 2 settle-verified `BlueprintRepairSession` (bounded retries,
cancellation via `#baseline stop`) and adds:

* a guard (`AltoClefSettings.ostinatoGuard`) that keeps the builder and pathfinder from breaking or placing into any other
  cell of the saved region for as long as the repair runs, so approved masonry, the doorway and the unclassified opening
  are untouched;
* a no-progress limit (`DEFAULT_STALL_TICKS`, 60 s) that fails the remaining cells when the builder never finishes (no
  route). Previously a builder that searched forever was only stopped by the player;
* scaffolding cleanup: `ScaffoldTracker` remembers which cells within 6 blocks of the region were air when the repair began.
  When the repair ends, every such cell that now holds a throwaway block (or the repair's own material) outside the region
  is taken down by the builder with an air-only schematic, re-read until gone, and bounded (600 ticks without progress, 3
  starts). The result is reported (`took down N scaffolding blocks`, or what was left). A repair stopped with
  `#baseline stop` skips the cleanup.

## Chunk checks

26.3 `ClientLevel.hasChunk` is always true. `BlueprintStateHelper.observe` (Phase 2) used it, so unloaded cells read as
air and never as `UNLOADED`. It now asks `getChunkSource().hasChunk`, which also corrects `#blueprint verify` and
`#blueprint repair`.

## Live fixture

`RegionUpkeepLiveTest`, two client launches (a real restart between them):

```
-Dostinato.testHarness=true -Dostinato.upkeeptest=setup  -Dostinato.upkeeptest.world=NAME -Dostinato.upkeeptest.exit=true
-Dostinato.testHarness=true -Dostinato.upkeeptest=verify -Dostinato.upkeeptest.world=NAME -Dostinato.upkeeptest.exit=true
```

Run through `:fabric:runClient`. `setup` builds a 10x4 stone-brick wall with a chest, saves a baseline, registers a doorway,
removes an approved patch and opens a second, unregistered gap. `verify` reopens the world, teleports 600 blocks away
(everything unknown), returns (review list), repairs the patch by explicit selection, then a second gap via a standing
zone, then a third gap with no bricks in the inventory (refused with the exact shortage) and again after restocking. It
saves a second baseline from a `#sel` selection, visits the Nether (every command is refused, the world is untouched) and
returns. Every repair is checked independently on the integrated server's world, including that no scaffolding is left. Results append to `upkeeptest-result.txt`.

## Standing repair policies & supply chest (Wave 2)

Per-region standing policies persist in `<swarmCenterDir>/baselines/<name>.baseline`:

* `manual-review-only` (default): every diff requires an explicit selection (or legacy `box=` zone).
* `restore-missing-masonry`: authorizes missing (air) static masonry cells up to `cap` (default 16); non-air player replacements, non-masonry cells, containers and accepted openings stay `review`.
* `restore-approved-families`: authorizes missing or wrong-state cells matching configured `families=` (e.g. `masonry`, `timber`, `stairs`, `slab`, or exact block IDs) up to `cap`; different-block replacements and containers stay `review`.
* Cycle safety cap (`cap=N`): if standing-policy candidates exceed `N`, zero blocks are auto-restored and upkeep pauses for player review until confirmed (`#baseline repair <name> confirm`), accepted, or resumed.
* Automatic supply (`supply=x,y,z`): `RegionSupplyPlan` computes the exact bill of materials. When player inventory is short, `RegionUpkeepBehavior` acquires a Phase 3 cooperative chest lease (`ChestLeaseTable`), walks to the designated chest, opens it as an ordinary player, verifies live contents before taking any item (zero partial claims on shortfall), withdraws exact missing counts via `ContainerWithdrawPlanner`, closes the chest, releases the lease, re-verifies the diff and inventory, and launches the settle-verified repair session.
* Background checks are scheduled (`interval=`, default 100 ticks / 5 s) and bounded strictly to saved baselines in the current world and dimension, with bounded retries and immediate cancellation via `#baseline stop`.

## Wave 2 live fixture

`RegionUpkeepV2LiveTest`:

```
-Dostinato.testHarness=true -Dostinato.upkeeptest=v2 -Dostinato.upkeeptest.world=NAME -Dostinato.upkeeptest.exit=true
```

Runs through `:fabric:runClient` and verifies all four Wave 2 pass cases independently against the integrated server world and containers (small 6-block masonry patch with empty bot inventory and exact supply withdrawal, container + out-of-policy edits untouched/reviewed, 24-block removal paused by cap 16, and short supply chest reporting exact deficit with zero partial withdrawal). Results append to `upkeeptest-v2-result.txt`.

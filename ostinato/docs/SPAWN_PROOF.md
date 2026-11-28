# Spawn-proofing (`#spawnproof` / `@spawnproof`)

Finds the floor in one `#sel` region where an ordinary hostile could spawn in the dark, lights it with torches placed
only inside the region, and reports exactly what it could verify. Minecraft Java 26.3, interactive Fabric client only.

```
#sel pos1 / #sel pos2     mark the room and its cave (exactly one selection), stand on a walkable cell inside it
#spawnproof survey        read-only: classify, plan torches, no edits
#spawnproof light         place torches, wait for the light to settle, reread, report
#spawnproof report | status | cancel
```

## Rule scope (verified against the 26.3 bytecode, `javap -c` of `minecraft-merged.jar`)

Mobs registered with `Monster.checkMonsterSpawnRules` and `SpawnPlacementTypes.ON_GROUND` (zombie, zombie villager,
skeleton, creeper, spider, witch, enderman...), natural spawning, overworld. A feet cell `P` is eligible when:

1. `P.below()` passes `BlockState.isValidSpawn` (default: sturdy UP face and light emission < 14; bottom slabs, glass,
   leaves are not valid floors).
2. `P` and `P.above()` pass `NaturalSpawner.isValidEmptySpawnBlock` (no full collision, not a signal source, no fluid,
   not rails, not fire/wither rose/berry bush/cactus/powder snow).
3. The spawn box (zombie or spider) at `P` is collision free.
4. `Monster.isDarkEnoughToSpawn`: with the overworld `monster_spawn_block_light_limit` of 0, any block light above 0
   makes the cell deterministically safe; block light 0 is treated as eligible whatever the sky light (sky-lit cells
   spawn at night, so no daylight reading certifies a cell).

Rules 1-3 are evaluated by calling vanilla's own methods on the client's blocks (`SpawnWorldProbe`), not re-encoded.
**Not certified:** spawners, slimes, husk/stray/parched surface spawns (`checkSurfaceMonstersSpawnRules`), drowned,
phantoms, nether/end rules, world-generation spawns, patrols, and the player-distance, difficulty and mob-cap gates.

## Report

Four groups that never overlap: **verified safe** (block light read > 0 after the light settled), **remaining eligible
dark** (reachable, still 0), **unresolved** (eligible dark cells in unreachable pockets, grouped and bounded) and
**unknown** (unloaded chunk, unreadable or unsettled light). Surfaces vanilla never spawns on (bottom slab, glass...)
are counted apart and certified as nothing. The scope line is part of the report. A fixed-grid torch count that lights
the same verified cells (best offset, and anchored at the selection corner) is reported for comparison; it is a model
count, not placed.

## Safety and bounds

- Reads: the selection plus one floor and one head layer, one snapshot per survey (`SpawnGrid`); volume cap 120,000.
- Placement: a `TorchSchematic` that refuses any cell outside the selection; a place-avoider denies placement outside the
  selection widened by that layer; `allowBreak` is off and throwaway items are cleared for the run; all restored on
  finish, cancel or lost control. A wall torch counts as the torch (clicking a wall side places one; same light).
- Nothing is assumed: a torch counts only when its block is in the world; light counts as settled when every placed torch
  reads 14 and the block light of the whole selection is unchanged for 20 ticks (the client light engine's
  `hasLightWork()` can stay true for good, so it is not the gate). Unsettled cells that were dark are reported unknown.
- Bounded: 3 rounds, 3 placement retries per round, 300-tick settle limit, 256 torches planned.

## Tests

- Unit: `SpawnProofPlannerTest` (shared `SpawnFixture`, independent whole-world reference light) and
  `SpawnProofRandomCaveTest` (six seeded 48x48 irregular caves with natural shadows and sealed pockets; the plan lights
  every reachable eligible cell by the reference light; torches planner 67 vs best-offset fixed grid 128 vs corner-anchored
  grid 256 over the seeds. On the small hand-built live fixture all three need 3.)
- Live (real 26.3 Fabric client, launched with `scripts\spawntest-launch.ps1`): `-Dostinato.testHarness=true -Dostinato.spawntest=true [-Dostinato.spawntest.exit=true]
  [-Dostinato.spawntest.only=FULL|SHORT]`. Builds the room, doorway, tunnel, cave, slab and glass patches, light wall,
  terrace, pit and one sealed pocket (scenarios FULL and SHORT), plus a MOVES layout whose dark floor is reachable only by
  climbing a ladder and swimming a flooded tunnel; drives `#sel`, `#spawnproof survey`, `#spawnproof light`; the verdict comes from an
  observer on the integrated server using vanilla `ON_GROUND` + `Monster.isDarkEnoughToSpawn` and a torch count over a
  margin of 12 blocks. Results append to `spawntest-result.txt`.

## Known limits

- Eligible cells in a sealed pocket cannot be lit or checked by an ordinary player; they are reported unresolved.
- Reachability is Ostinato's own movement set: `SpawnReach` flood-fills the selection with `Moves` costed in the
  approach context (no digging, no placing, no parkour), so walking, climbs, drops, ladders, vines, doors and swimming all
  count. Only destinations inside the selection are followed, so a route that must leave the selection is not used, and
  the movement costing reads the blocks next to each node. The flood has a 4 s cap; if it is hit the report says so
  (it can only under-claim). The plain walk model in `SpawnSurvey` remains as the pure-test fallback.
- Sky-lit cells with block light 0 are treated as eligible (they spawn at night), so open-sky areas get torches too.

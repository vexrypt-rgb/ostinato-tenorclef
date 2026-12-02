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
  Reachability (`SpawnReach`) also travels through cells within 16 blocks sideways / 8 vertically of the selection, because
  travel is not scanning, but only cells inside the selection are ever reported, lit or dug.
- Movement: Ostinato's own `Moves` (walking, parkour, climbs, falls, ladders, vines, doors, swimming, digging), costed as the
  pathfinder costs them. Placing (scaffolds, bridges, water, boats, clutches) is off, so a torch is the only block placed.
- Digging is on, within rules (`SpawnDigPolicy`): only natural terrain (stone family, dirt family, sand, gravel, clay) and
  only inside the selection. Everything a player could have built or placed (bricks, planks, glass, chests, doors, rails,
  ladders, ores, obsidian, spawners...) is protected and is never broken. The guard goes in the project's `ostinatoGuard`
  slot composed with whatever guard was there, so the engine's own protections (`blocksToDisallowBreaking`, the AltoClef
  avoiders, lava and ice adjacency) stay in force on top. The guard is installed before the reachability flood, so the plan
  only counts cells the run may really get to. A cell needing more than 8 dig moves is out of reach; a run stops after 24
  blocks dug.
- Digging watch: Baritone's own breaks raise no player event, so the run compares every block of the selection with a
  baseline every few ticks. A natural block that became air counts as dug; a protected block that changed stops the run and is
  reported. The report states blocks dug, how many dark cells were reachable only by digging, and protected-break attempts.
- Placement: a `TorchSchematic` that refuses any cell outside the selection; a place-avoider denies placement outside the
  selection widened by that layer; no throwaway items. All settings and guards are restored on finish, cancel or lost
  control. A wall torch counts as the torch (clicking a wall side places one; same light).
- Nothing is assumed: a torch counts only when its block is in the world; light counts as settled when every placed torch
  reads 14 and the block light of the whole selection is unchanged for 20 ticks (the client light engine's
  `hasLightWork()` can stay true for good, so it is not the gate). Unsettled cells that were dark are reported unknown.
- Bounded: 3 rounds, 3 placement retries per round, 300-tick settle limit, 256 torches planned.
- Engine fix: `MovementSwim.dig` (underwater digging) never asked the break guard or avoiders that every other digging move
  asks, so a swim could plan through a protected block. It now asks `CalculationContext.breakCostMultiplierAt` like the rest.

## Tests

- Unit: `SpawnProofPlannerTest` (shared `SpawnFixture`, independent whole-world reference light) and
  `SpawnProofRandomCaveTest` (six seeded 48x48 irregular caves with natural shadows and sealed pockets; the plan lights
  every reachable eligible cell by the reference light; torches planner 67 vs best-offset fixed grid 128 vs corner-anchored
  grid 256 over the seeds. On the small hand-built live fixture all three need 3.)
- Live (real 26.3 Fabric client, launched with `scripts\spawntest-launch.ps1`): `-Dostinato.testHarness=true -Dostinato.spawntest=true [-Dostinato.spawntest.exit=true]
  [-Dostinato.spawntest.only=FULL|SHORT]`. Builds the room, doorway, tunnel, cave, slab and glass patches, light wall,
  terrace, pit and one brick-walled pocket (scenarios FULL and SHORT), a MOVES layout whose dark floor is reachable only by
  climbing a ladder and swimming a flooded tunnel, and a DIG layout with a pocket behind natural stone (must be dug into) and
  one behind bricks (must not); every scenario also diffs the whole world server-side and fails on any change that is not a
  torch or a natural block dug inside the selection; drives `#sel`, `#spawnproof survey`, `#spawnproof light`; the verdict comes from an
  observer on the integrated server using vanilla `ON_GROUND` + `Monster.isDarkEnoughToSpawn` and a torch count over a
  margin of 12 blocks. Results append to `spawntest-result.txt`.

## Known limits

- Eligible cells behind protected blocks (a player-built wall) or beyond the dig budget cannot be lit or checked without
  breaking something they must not; they are reported unresolved. A pocket behind natural stone is reachable by digging and
  gets lit.
- Only moves that end within 16/8 blocks of the selection are followed, and the flood has a 4 s cap (if it is hit the report
  says so; it can only under-claim). The plain walk model in `SpawnSurvey` remains as the pure-test fallback.
- Sky-lit cells with block light 0 are treated as eligible (they spawn at night), so open-sky areas get torches too.

## Wave 2: Base-wide minimum-torch planning & multi-bot swarm division (`@swarm spawnproof`)

- **Base-wide minimum-torch planning (`TorchPlanner` + `GridBaseline`)**: adds a 2-for-1 local consolidation pass after lazy greedy set cover + backward redundancy prune (reducing random-cave total torches from 67 to 55 vs 128 best-offset fixed grid and 256 corner-anchored grid), plus a naive one-by-one lighting baseline alongside both fixed-grid baselines.
- **Public API (`baritone.api.process.ISpawnProofProcess`)**: exposes pure-data `Snapshot` / `PocketInfo`, `ruleScope()`, `surveyBox(...)`, `lightRegion(..., plannedTorchesXYZ, allowLocalFallback)`, `lastSnapshot()`, `isRunning()`, and `torchCount()` so TenorClef coordinates multi-bot spawn-proofing strictly through `baritone.api.*`.
- **Multi-bot coordination (TenorClef `swarm/spawnproof/`)**:
  - `@swarm spawnproof [x1 y1 z1 x2 y2 z2]` (default `#sel`), `@swarm spawnproof status [id]`, `@swarm spawnproof report [id]`, `@swarm spawnproof stop [id]` (and `@spawnproof swarm ...`).
  - Partitions the base into strictly non-overlapping, jointly exhaustive 3D sub-regions (`SpawnProofPartitioner`) with leases (`SpawnProofBoard` + `SwarmCoordinator`, reusing Phase 9.1 assignment/heartbeat/failover primitives).
  - Reassigns unfinished sub-regions on bot disconnect, lease stall, or `OUT_OF_TORCHES` depletion, handles cross-seam light re-verification (`AWAITING_PEER`), and produces one merged verification report (`SpawnProofMergedReport`) preserving the explicit MC 26.3 rule scope, zero out-of-selection placements, and merged unreachable pockets.
- **Live 2-client 26.3 Fabric acceptance fixture (`@test spawnproof_v2_duo_leader_exit` + `@test spawnproof_v2_duo_worker`)**:
  - Multi-room base + open-sky courtyard + connected cave with bottom slabs, glass, opaque walls/pillars, and 1 brick-walled sealed pocket (754 reachable dark cells + 9-cell pocket).
  - Case 1 (2 live Fabric clients): 0 server-observed remaining dark cells outside pocket, 9-cell pocket unresolved, 0 torches outside selection, 8 torches placed vs 12 fixed-grid best / 24 anchored / 13 naive one-by-one, 0.0 duplicate travel, 25.6 s.
  - Case 2 (worker killed mid-run at +4.4 s): remaining sub-region reassigned to surviving client (`reassignments=1`), 0 server-observed remaining dark cells outside pocket, 8 total torches (0 duplicates, 0 outside selection), 56.1 s.

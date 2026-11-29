# Live blueprints: block states (wave 2)

A blueprint cell is a block name plus optional explicit state, `oak_door[facing=south,half=lower,hinge=left,open=false]`.
A name-only cell (`oak_door`) still matches any state of that block, and Phase 2.1 files (logs, slabs, stairs) load and
verify exactly as before. The model lives in `BlockStateSpec` (pure JDK, shared with the command center); the bot
(`BlueprintRepairSession`, `BlueprintBehavior`, `BlueprintAdjustProcess`) only uses client-visible state and ordinary
clicks.

## Property kinds

| Kind | What it is | What the bot does |
|---|---|---|
| placement | fixed when the block is placed: log axis, slab type, facing, half, hinge, lever/button face | breaks and places again, aiming so vanilla produces that state |
| adjust | changed after placement by a right-click: repeater `delay`, comparator `mode`, door / trapdoor / gate `open` | walks up, aims, right-clicks, rereads after every click |
| derived | computed by the game from neighbours: stair `shape`, wall / fence / pane connections, gate `in_wall`, double-chest `type` | waits until the neighbours match, then judges; never places for it |
| dynamic | runtime state: `powered`, `lit`, `triggered`, `extended`, `locked`, `enabled`, barrel `open`, iron door `open` | kept in the file, never compared, never repaired |

Because dynamic state is ignored, a running circuit cannot start a repair loop. Everything else is compared.

## Families

Logs / pillars, slabs, stairs (straight and corner), doors, trapdoors, fence gates, chests (single and double), barrels,
furnaces / blast furnaces / smokers, hoppers, dispensers / droppers, pistons, observers, repeaters, comparators, levers,
buttons, walls, fences, panes / bars. Dry blocks only: `waterlogged=true` is unsupported.

## Still unresolved on purpose

An unknown property or value (`repeater[delay=7]`), a block with no state model (`oak_sign[rotation=3]`), a wet block,
an upper door half without a lower half below it, a double-chest half without its other half. These show as
`UNSUPPORTED` in verify, in the status file and in the editor, are never built, and are never counted as placed.

## Repair order

1. Cells wait for the cell they stand on or hang from (repeater, comparator, door, lever, button).
2. Placement first (the builder, support first); the upper door half is placed with the lower half.
3. Then right-click adjustments.
4. Derived state is read last, after its neighbours settle. Two unmerged single chests are broken and placed again once.
5. Every cell must read right for 5 ticks; at the end every confirmed cell is read once more, so a neighbour update that
   undid one is repaired instead of reported as success.
6. Retries are bounded per cell, a repair that makes no progress for 60 s gives up, `#blueprint stop` cancels, and a
   live edit of the blueprint file drops or rewrites the affected pending targets at once.

`#blueprint live` places, and once the builder has nothing left to place it right-clicks cells whose block and placement
are right but whose delay, mode or `open` differ (at most 3 times per cell, so a cell that will not turn cannot loop).
`#blueprint repair` (or the editor's Repair button) does the same inside a settle-verified session.

## Requirements and known limits

- The builder keeps its items in the nine hotbar slots. With about ten kinds of block to place again plus tools it stood
  on a valid stand holding the wrong item until the 60 s stall limit, so a repair hands the builder at most
  `MAX_KINDS_PER_BATCH` (5) kinds at a time and moves to the next kinds once a batch is confirmed or failed.
- The builder only swaps items up from the main inventory with `allowInventory`, so a repair turns it on while it runs
  (and logs that) and puts the old value back when it ends, is stopped or is cancelled.
- The right-click adjuster takes the nearest waiting cell first, and when another block (a door in the way) stays under
  the crosshair for 15 ticks it walks right up to the cell. The live fixture repair went from 46 s to 24 s with these.
- Placement of look-dependent blocks (pistons, observers, chests) only uses a click point whose state holds with the aim
  4 degrees off, so a diagonal stand cannot flip the facing; a stand with no such point is ruled out after 1 s.
- A broken wrong block drops its item. Before the builder gives up for missing materials it walks over a needed item
  lying within 16 blocks (at most 20 s per build); the live fixture carries no spare sticky piston to prove it.
- Carry an axe / pickaxe in the hotbar; hand-breaking a furnace takes about 17 s and a stall-breaker has to finish it.
- Orientation relies on the exact vanilla `getStateForPlacement` run at the aim and sneak state the builder will use, so a
  cell is only placed from a stand where that state comes out right (a door's facing and hinge, a chest's merge, a
  piston's or observer's facing).

## Live fixture

`scripts/blueprinttest-launch.ps1 -tag <tag>` runs `BlueprintStateLiveTest` on the real 26.3 client: a contraption room
with 16 wrong cells across nine kinds that must be placed again (a live edit lands mid-repair) and a running observer clock, then the legacy / Phase 2.1 /
unsupported cases and a `#blueprint live` right-click case, all judged from the integrated server's own block states. Results:
`fabric/run/client/bpstate-result.txt`. `-Dostinato.blueprinttest.only=main,legacy,odd,live` picks the cases.

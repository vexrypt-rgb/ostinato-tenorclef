Ostinato v1.30.0 for Minecraft 26.3 (Fabric, Java 25). Pair it with
[TenorClef v0.30.0](https://github.com/vexrypt-rgb/ostinato-tenorclef/releases/tag/tenorclef-v0.30.0).

For a normal install, put `ostinato-mc26.3-unoptimized-fabric-1.30.0.jar` in `mods/` with Fabric Loader. The
`standalone` jar is obfuscated, and `api` keeps the public API for other mods. Every jar carries the Rust library for
six platforms.

## Highlights

- **Command center and in-game UI**: Danger overlay, Why-Stuck panel, command palette (Ctrl+P in game), flavor themes
  with a live theme editor, schematic export to `.nbt`, bot POV switching, Y-level map cut, radial menu, in-game command
  forms desk, Replay, Ops drawer, alert toasts, a path-failure log and per-server settings overrides.
- **Headless engine and swarm**: multi-instance headless engine with fleet control, an in-JVM swarm coordinator, an
  adaptive per-server chat budget and a coordinated chunk survey of a marked area (`@swarm survey`).
- **Live blueprints, wave 2**: state model for doors, trapdoors, chests, pistons, observers, repeaters, comparators,
  levers, buttons, corner stairs and walls; scoped repair that is settle-verified and about twice as fast on the live
  fixture (46 s to about 24 s); repairs pick up what they break; placement only clicks when the facing holds 4 degrees
  off the aim.
- **Building and surveying tools**: spawn-proofing (`#spawnproof`) with verified 26.3 spawn rules and a torch planner,
  a terrain-aware 2-wide road planner (`#road`), region upkeep against a player-approved baseline (`#baseline`), and a
  shopping-list catalog (`#shop`).
- **Race collector and maze**: a controls-only live `every_block_item` collector that mines a job under Grim, fixed-seed
  enchant, netherite and interaction worlds, an opt-in dry farm room in the maze, weighted natural-looking loot, and
  server-claimed cells are skipped before claiming.

## Notes

- Several of the newer tools were verified in unit tests and simulation, or on the live client fixtures named in their
  commits; they are not all proven under an anti-cheat. Swarm features stay off until you turn them on.
- Full notes are in [`ostinato/RELEASE_NOTES.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.30.0/ostinato/RELEASE_NOTES.md).
  The older Minecraft lines (1.21.11, 1.21.4, 1.16.1) have no changes and stay in
  [vexrypt-rgb/Ostinato](https://github.com/vexrypt-rgb/Ostinato/releases).
- Please report problems with the jar name and `latest.log`. Ostinato is LGPL-3.0, like Baritone.

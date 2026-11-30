Ostinato v1.30.0 for Minecraft 26.3 (Fabric, Java 25). Pair it with
[TenorClef v0.29.0](https://github.com/vexrypt-rgb/ostinato-tenorclef/releases/tag/tenorclef-v0.29.0)
(unchanged in this release).

For a normal install, put `ostinato-mc26.3-unoptimized-fabric-1.30.0.jar` in `mods/` with Fabric Loader. The
`standalone` jar is obfuscated, and `api` keeps the public API for other mods. Every jar carries the Rust library for
six platforms.

## Highlights

- **Fights tab** in the command center (`#center layout fights`, or `--layout fights` on the standalone window).
  It is a read-only scoreboard for a combat-matrix directory: fights, wins, losses, partials, stalls, the current
  kit and group size, and HBotAc flags from Grim, NoCheatPlus, Spartan, and LightAntiCheat. Foe flags are not
  counted. The tab does not send commands.
- v1.29.0's RTS mode, 3D schematic editor, and open-sky place fix are still in this release.
- This jar also contains Ostinato work already on `main` after v1.29.0: live blueprints and faster repairs,
  spawn-proof digging, region upkeep, terrain roads, the shop panel, and the command-center ops desk.
- This tag does not publish a new TenorClef jar. TenorClef stays at v0.29.0.

## Notes

- Full notes are in [`ostinato/RELEASE_NOTES.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.30.0/ostinato/RELEASE_NOTES.md).
  The older Minecraft lines (1.21.11, 1.21.4, 1.16.1) have no changes and stay in
  [vexrypt-rgb/Ostinato](https://github.com/vexrypt-rgb/Ostinato/releases).
- Please report problems with the jar name and `latest.log`. Ostinato is LGPL-3.0, like Baritone.

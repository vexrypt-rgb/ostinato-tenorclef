Ostinato v1.32.0 for Minecraft 26.3 (Fabric, Java 25). Pair it with
[TenorClef v0.30.0](https://github.com/vexrypt-rgb/ostinato-tenorclef/releases/tag/tenorclef-v0.30.0)
(unchanged in this release).

For a normal install, put `ostinato-mc26.3-unoptimized-fabric-1.32.0.jar` in `mods/` with Fabric Loader. The
`standalone` jar is obfuscated, and `api` keeps the public API for other mods. Every jar carries the Rust library for
six platforms.

## Highlights

- **Headless PvP training.** A fleet of headless bots fights on your Paper server with the same combat code as
  `#pvp`, sending only the vanilla client's packets. Through the fleet's control port and the Command Center, the
  fleet can:
  - tune the bots' combat settings;
  - record fights and train the combat model;
  - test the model against the bots, kit by kit.
- **Train from the Command Center** (`--layout academy`): pick a plan and press Start. The plans are "AI: dataset,
  train, evaluate" and "Tune: duels per weapon".
- **Machine benchmark**: finds how many bots and fights at once this machine can run. It watches CPU, the server's
  tick time, the fleet's late ticks and its heap. Every limit can be set by hand.
- **Training Desktop shortcut** (`.lnk`, `.desktop` or `.command`). You set bots, tick threads, fleet RAM, fights at
  once, the server, and whether to benchmark first. No shortcut stores the RCON password: it comes from
  `OSTINATO_RCON_PASSWORD` or `~/.ostinato-center/rcon-password`.
- **Shorter rounds while long ones finish**:
  - long cells spread onto free bots;
  - finished cells hand their bots back at once;
  - a `fill` block keeps idle bots fighting short recorded 1v1s.

  On a 90-bot run, fights in progress went from 15-19 at once to 39.5.
- **PvP fixes shared with the client's `#pvp`**:
  - crystal breaks aim at the point they check;
  - the mace dive arrives charged;
  - combat no longer opens the inventory on a tick with a click pending.

## How to train

1. Run a 26.3 server on Easy with RCON on.
2. Set `OSTINATO_RCON_PASSWORD`.
3. Start the fleet with `scripts/start-headless-multi.sh` (or `.bat`), or with a training shortcut.
4. Open the Command Center with `--layout academy`.
5. Press **Benchmark**, then **Apply**, then **Start**.

The full guide is
[`ostinato/docs/combat-academy.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.32.0/ostinato/docs/combat-academy.md)
("Training from the Command Center").

## Notes

- Full notes are in [`ostinato/RELEASE_NOTES.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.32.0/ostinato/RELEASE_NOTES.md).
  The older Minecraft lines (1.21.11, 1.21.4, 1.16.1) have no changes and stay in
  [vexrypt-rgb/Ostinato](https://github.com/vexrypt-rgb/Ostinato/releases).
- Please report problems with the jar name and `latest.log`. Ostinato is LGPL-3.0, like Baritone.

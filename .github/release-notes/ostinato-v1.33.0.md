Ostinato v1.33.0 for Minecraft 26.3 (Fabric, Java 25). Pair it with
[TenorClef v0.30.0](https://github.com/vexrypt-rgb/ostinato-tenorclef/releases/tag/tenorclef-v0.30.0)
(unchanged in this release).

For a normal install, put `ostinato-mc26.3-unoptimized-fabric-1.33.0.jar` in `mods/` with Fabric Loader. The
`standalone` jar is obfuscated, and `api` keeps the public API for other mods. Every jar carries the Rust library for
six platforms.

## Highlights

- **The trained combat model and autotune ship in the jar.** They come from academy run 9, 180 cells on Easy,
  Normal and Hard. Both stay off by default:
  - `#set pvpModel true` with `pvpModelFile` empty loads the bundled model;
  - `#set pvpAutotune true` and `#set pvpAutotuneMode spsa` start from the fleet's tuned values, until you have learned
    your own (`baritone/autotune.txt`).

  In run 9 the model won 135 of 259 decided fights against the plain bot (0.521, 95% 0.461 to 0.581), against 106 of
  250 in run 7 (p = 0.028). No single kit is significant on its own.
- **PvP changes shared with the client's `#pvp`**, each kept only after two A/B runs that were each significant:
  - no fleeing at low health when no heal is left (axe mirror: 419 of 700 fights won, 0.599);
  - Strength is thrown from 2 blocks once none is on, not only from 5.5 (nethpot mirror: 178 of 282, 0.631).
  - The fight log also notes the player's own effects when they change.
- **Training on every difficulty but Peaceful**: a plan sets `"difficulty"`, and crystal and anchor kits learn apart
  per difficulty (`"difficultyContexts"`).
- **Artificial ping for headless bots**: `-Dostinato.headless.pingMs=80`, or `0-120` to spread the fleet, so the
  autotune learns every lag band, not only "no lag".
- Academy A/B traits (`"sideTraits"`), learner contexts per kit (`"kitContexts"`), headless fights that keep going in
  lava and log deaths as deaths, and training at low CPU priority (`"python"`).

## Notes

- Guide: [`ostinato/docs/combat-academy.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.33.0/ostinato/docs/combat-academy.md)
  ("Difficulty", "Ping", "Shipping the model and autotune in a release"). Combat theory and every A/B:
  [`ostinato/docs/combat-theory.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.33.0/ostinato/docs/combat-theory.md)
  and `headless-bot-logs/pvp/`.
- Full notes are in [`ostinato/RELEASE_NOTES.md`](https://github.com/vexrypt-rgb/ostinato-tenorclef/blob/ostinato-v1.33.0/ostinato/RELEASE_NOTES.md).
  The older Minecraft lines (1.21.11, 1.21.4, 1.16.1) have no changes and stay in
  [vexrypt-rgb/Ostinato](https://github.com/vexrypt-rgb/Ostinato/releases).
- Please report problems with the jar name and `latest.log`. Ostinato is LGPL-3.0, like Baritone.

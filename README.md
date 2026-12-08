# Ostinato + TenorClef (Minecraft 26.3)

A two-module monorepo for the Minecraft 26.3 line:

- `ostinato/`: the pathing and movement engine, a [Baritone](https://github.com/cabaletta/baritone) fork (LGPL-3.0;
  see `ostinato/LICENSE`). Start with `ostinato/README.md` and `ostinato/USAGE.md`.
- `tenorclef/`: the agent mod that plays the game on top of it, an [AltoClef](https://github.com/MiranCZ/altoclef)
  fork (MIT; see `tenorclef/LICENSE`). Start with `tenorclef/README.md`.

See [LICENSING.md](LICENSING.md) for how the two licences fit together, and [IMPORTED_FROM.md](IMPORTED_FROM.md) for
the source commits of this snapshot.

The two keep their own Gradle builds and licences. They are not merged into one source tree. TenorClef's 26.3 module
compiles against the Ostinato jar built from `ostinato/` in the same checkout, so an API change and its consumer
change land in one commit. TenorClef may only use `baritone.api.*`; `tenorclef/scripts/check-baritone-imports.sh`
enforces this.

The older lines (1.21.11, 1.21.4, 1.16.1) are out of scope here. They stay in the separate Ostinato branches and the
TenorClef repo, and use pinned jars in `tenorclef/libs/`.

## Install (players)

Download the 26.3 jars from this repository's [releases](https://github.com/vexrypt-rgb/ostinato-tenorclef/releases).
Current pair: **Ostinato v1.33.0** (tag `ostinato-v1.33.0`) and **TenorClef v0.30.0** (tag `tenorclef-v0.30.0`,
unchanged). You need Fabric Loader, Java 25, `ostinato-mc26.3-unoptimized-fabric-1.33.0.jar` and
`tenorclef-mc26.3-v0.30.0.jar` in `mods/`. Older Minecraft lines are still in the
[Ostinato](https://github.com/vexrypt-rgb/Ostinato/releases) and
[TenorClef](https://github.com/vexrypt-rgb/TenorClef/releases) repositories.

## Combat academy: training loop (headless, in progress)

- A training round tunes and records in the same fights: a `tune` stage with `"dataset": true, "shared": true`
  tunes the run's own learner and records the fights for the AI.
- A `train` cell trains the model on everything recorded so far.
- The round's check has two parts:
  - a `tune` stage with `"validate": true` plays the tuned values against the baseline;
  - an `eval` stage with `"model": "@trained"` plays the model against the heuristic bot, one cell per kit.
- Arena walls are now 64 high and two thick.
- Headless bots now ease out of blocks the way the 26.3 client does.
- The crystal and mace fixes are listed in `HEADLESS_PVP_PLAN.md` section 18. Some of them change shared combat code,
  so they also apply to the client's `#pvp`.
- Details: `ostinato/docs/combat-academy.md` ("Cell flags").

## What's new in Ostinato v1.33.0

- The trained combat model and the fleet's autotune ship in the jar (off by default: `pvpModel`, and `pvpAutotune`
  with `pvpAutotuneMode spsa`).
- Two A/B-tested `#pvp` changes: no fleeing without heals, and Strength thrown from 2 blocks.
- Academy training on every difficulty but Peaceful, and artificial ping for the headless fleet. TenorClef stays at
  v0.30.0.

## What's new in Ostinato v1.32.0

- **Headless PvP training**: a fleet of headless bots fights on a Paper server with the same combat code as `#pvp`,
  using only vanilla client packets. It can tune the bots, record fights, train the combat model and test the model
  against the bots, kit by kit.
- Run it from the Command Center (`--layout academy`), with a **machine benchmark** that sizes the fleet and a
  **training Desktop shortcut**. Guide: `ostinato/docs/combat-academy.md` ("Training from the Command Center").
- Crystal, mace and inventory-click fixes, shared with the client's `#pvp`. TenorClef stays at v0.30.0.

## What's new in Ostinato v1.31.0

- **Fights tab** in the command center (`#center layout fights`, `--layout fights`). It is a read-only scoreboard
  for a combat-matrix directory: fights, kit, group size, and HBotAc flags from Grim, NoCheatPlus, Spartan, and
  LightAntiCheat. It does not send commands.
- TenorClef stays at v0.30.0. v1.30.0's command center, live blueprints, spawn-proofing, roads, region upkeep, and
  race collector are still in this release.

## What's new in Ostinato v1.30.0 / TenorClef v0.30.0

- Larger command center and in-game UI (Danger overlay, Why-Stuck panel, palette, themes, Replay, Ops drawer),
  multi-instance headless engine, live blueprints wave 2, spawn-proofing, road planner, region upkeep and a live race
  collector (Ostinato).
- Potion brewing recipe graph and `@potionkit`, multi-courier worksite replenishment, villager trading, `@breed`,
  `@teach`, `@swarm survey` (TenorClef).

Full notes: `ostinato/RELEASE_NOTES.md` and `tenorclef/CHANGELOG.md`.

## What's new in Ostinato v1.29.0

- **RTS mode** in the command-center map: assign farmer, miner, storage organizer and armor maker roles; region and
  chest leases; split a live blueprint across several bots; paint more than one layer; erase a cell while they build.
  Proven on Paper 26.3 with Grim 2.3.75, **0 flags and 0 deaths**, controls-only (`ostinato/docs/rts-mode.md`).
- **3D schematic editor** (`--layout editor`): Design mode (orbit, place/erase per layer, palette, save/load `.ost`,
  import `.litematic` and Sponge `.schem`) and Live mode (the same view of in-world progress; edits go to the bots as
  blueprint changes). A 2-bot Live build with a mid-build erase finished 11/11 with the erased cell left air, Grim 0,
  deaths 0 (`ostinato/docs/schematic-editor.md`).
- **Builder open-sky place fix**: a stacked cell with air above can be placed from y-1 against the support, so a
  one-column strip still finishes after a mid-build erase removes the only same-Y stand.
- TenorClef is unchanged at v0.29.0. v1.28.0's controls-only input, true headless bot, swarm/command center and
  Microsoft sign-in are still in this release.

Full notes: `ostinato/RELEASE_NOTES.md` and `tenorclef/CHANGELOG.md`.

## Experimental features

Everything experimental ships **off**. Nothing below changes behaviour unless you turn it on:

- Ostinato settings: `presto`, `legato`, `legatoSearch`, `maestro`, `cadenza*`, `secondoEnabled`, `unifiedExecutor`,
  `inputArbitration`, `simEdgeSearch`, `pathingStateIdCache`, `pathingHierarchical`, `verifiedGetToBlock`,
  `predictionTolerance`, `latticeExperiment`, `swarmCommandProtocol` (all `false`).
- Grace Note (fall rescue) runs in `observe` mode unless started with `-Dostinato.graceNote=live`.
- TenorClef: Fugue is opt-in (`@fugue`), and its stall recovery stays off.

Each one has a pre-registered evaluation and a decision record in `ostinato/docs/ostinato2/` (DECISIONS, STATUS) or
the handoff files in `tenorclef/`.

## Build

You need JDK 21 (to run Gradle) and JDK 25 (the 26.3 toolchain).

```bash
# Run Gradle with JDK 21; tell it where JDK 25 is:
export JAVA_HOME=/path/to/jdk-21
GRADLE_ARGS="-Porg.gradle.java.installations.paths=/path/to/jdk-25" scripts/build-263.sh
```

On Windows, run the same script from Git Bash, or the steps by hand:

```powershell
cd ostinato
.\gradlew.bat --no-daemon --max-workers=2 :fabric:build -x test
cd ..\tenorclef
.\gradlew.bat --no-daemon --max-workers=2 "-Porg.gradle.java.installations.paths=C:\path\to\jdk-25" `
  "-PostinatoJar.26.3=..\ostinato\fabric\build\libs\baritone-unoptimized-fabric-<version>.jar" :26.3:build
```

The script does three things:
1. Builds `ostinato` with `:fabric:build` and picks up `baritone-unoptimized-fabric-*.jar`. Proguard needs a JDK with
   `jmods/` (CI has one; some local JDK 25 builds do not). If it fails, the unoptimized jar is still produced and the
   script continues.
2. Runs TenorClef's Baritone import gate.
3. Runs `:26.3:compileJava :26.3:test` in `tenorclef` with `-PostinatoJar.26.3=<that jar>`.

To get the TenorClef mod jar, set `TC_TASKS=":26.3:build"`.

The first TenorClef build downloads `versions/mapping-26.3-1.21.11.txt` (not committed; derived from Mojang's names)
from a pinned TenorClef commit and checks its SHA-256. Offline, copy it in by hand or pass `-Ptc.mapping263.url=<url>`.

Gradle runs with `--no-daemon --max-workers=2`.

## Tests

- Ostinato: `cd ostinato && ./gradlew test -x nativeHost` (about 2,400 headless tests; no Minecraft client).
- TenorClef: `:26.3:test` through the script above.

Live harnesses (lap courses, maze, allblocks) start a real client and are documented next to their results in
`ostinato/docs/` and `tenorclef/docs/`.

## CI

`.github/workflows/release.yml` publishes a GitHub release for each `ostinato-v*` or `tenorclef-v*` tag (notes in
`.github/release-notes/`).

`.github/workflows/ci.yml` runs on every push and PR to `main`:
- Ostinato tests.
- The full script above.

## Contributing

Issues and pull requests are welcome. Keep Baritone-derived changes marked with `// Ostinato:` comments, keep new
experimental behaviour behind a default-off setting, and keep TenorClef on `baritone.api.*`.

## Why not one Gradle composite build

Ostinato and TenorClef use different plugin stacks (TenorClef: Loom + replaymod preprocessor). TenorClef takes
Ostinato as a flat file dependency, not a Maven coordinate, so `includeBuild` dependency substitution has nothing to
replace. Building the jar first, then passing its path to TenorClef, gives the same from-source coupling without
reconciling the two plugin stacks. Switching to a true composite build would mean publishing Ostinato's fabric jar as
a coordinate. That's a possible follow-up.
# Imported from

Both trees are snapshots without history. The full history stays in the two source repositories, which remain
the place to read it (`git log`, blame) and to build the older Minecraft lines.

| Directory    | Source repository                                   | Ref                                   | Commit      |
|--------------|-----------------------------------------------------|---------------------------------------|-------------|
| `ostinato/`  | https://github.com/vexrypt-rgb/Ostinato             | local `release/v1.28.0` (main + client/controls-only + headless-bot/main) | `521cdc906` |
| `tenorclef/` | https://github.com/vexrypt-rgb/TenorClef            | `main` (PR #45)                       | `5c18e626`  |

The 2026-11-25 sync (Ostinato v1.28.0, TenorClef v0.29.0) came in as one snapshot commit per feature: swarm Phase 2/3
and command center (standalone main @ `20a35ebba`), controls-only input (`9c091796b`), then the true headless bot and
release notes (`521cdc906`). The monorepo's own swarm branches (phase 1, legit, hidden, headless client mode, spawn,
command center, Azure client id) are kept with their history.

Earlier snapshots: 2026-11-10 v1.27.0/v0.28.0 (`ffdcad248`, `58d49f64`); 2026-11-10 integration branches (`ostinato/` @ `05c0ba160`, `tenorclef/` @ `1a9688b0`);
2026-11-07 (`ostinato/` @ `170d5c70`, `tenorclef/` @ `0f32e2c5`).

Changes made on import:
- Only tracked files are copied (`git archive`), so local run output (logs, `altoclef/` run folders) never comes in.
- Removed `tenorclef/libs/baritone-unoptimized-fabric-ostinato-26.3.jar` and its `.sha256`. Here 26.3 always builds
  against `ostinato/`.
- `.idea/` is not imported.
- Local Windows user paths in docs, raw logs and scripts read `C:\Users\<user>\...` (text-only replacement).
- `tenorclef/versions/mapping-26.3-1.21.11.txt` (derived from Mojang's names) is not committed. On the first build
  `tenorclef/root.gradle.kts` fetches it from a pinned TenorClef commit and checks its SHA-256; see
  `tenorclef/docs/DEVELOPMENT.md`.
- The `.github/` folders inside each subdirectory are kept for reference only. GitHub runs only the root
  `.github/workflows/`.

From this import on, new 26.3 work lands here first. The source repositories keep the 1.21.11, 1.21.4 and 1.16.1
lines and the release workflow that builds them.

v1.33.0 ships the trained combat model and autotune in the jar, two A/B-tested `#pvp` changes, difficulty
training and artificial ping for the headless fleet. It does not publish a new TenorClef jar.

v1.32.0 adds headless PvP training (the combat academy, machine benchmark and training shortcut). It does not
publish a new TenorClef jar.

v1.31.0 adds the command-center Fights tab on `main`. This tag does not publish a new TenorClef jar. TenorClef
stays at v0.30.0.

v1.30.0 (2026-11-30) shipped the Ostinato and TenorClef work merged after v1.29.0 / v0.29.0 (tags
`ostinato-v1.30.0` and `tenorclef-v0.30.0`).

v1.29.0 (2026-11-25) was developed on this monorepo: `swarm/rts-mode` (`029359b3d`) and `swarm/schematic-editor`
(`186e3a335`, which contains rts-mode), then merged to `main` with a version and notes commit. TenorClef was not
changed and stays at v0.29.0.

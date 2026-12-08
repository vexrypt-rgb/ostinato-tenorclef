Ostinato is a Baritone fork built for [TenorClef](https://github.com/vexrypt-rgb/TenorClef): AltoClef
integration hooks, a kinematic travel controller, and an encrypted multi-bot swarm link.

## Downloads

One set of jars per Minecraft version (`ostinato-mc<version>-*`). For a normal install use
`ostinato-mc<version>-unoptimized-fabric-*.jar` with Fabric Loader; `standalone` is obfuscated and
`api` keeps the public API for other mods.

v1.33.0 is a 26.3 release (Java 25). It ships the trained combat model and autotune in the jar, two A/B-tested
changes to `#pvp`, training on every difficulty and artificial ping for the headless fleet. Everything in "New in
v1.33.0", "New in v1.32.0", "New in v1.31.0", "New in v1.30.0", "New in v1.29.0" and "New in v1.28.0" (and
the two beta sections) is 26.3 only. Source and releases for 26.3 live in the monorepo
[vexrypt-rgb/ostinato-tenorclef](https://github.com/vexrypt-rgb/ostinato-tenorclef) (tag `ostinato-v1.33.0`). The
older Minecraft lines have no changes since v1.27.0. TenorClef stays at v0.30.0.

## New in v1.33.0

26.3 only.

### Combat model and autotune in the jar

- The jar carries the latest academy model and the fleet's autotune (`baritone/pvp/` in the jar; where each came from
  is in `bundle.json`). This release's come from academy run 9 (build `4898683`).
- `pvpModel` on with `pvpModelFile` empty loads the bundled model. A model trained on other features than the build
  reads is refused, and the build's tests check the bundled one loads.
- A player with no `baritone/autotune.txt` yet starts from the bundled autotune, in force with `pvpAutotune` on and
  `pvpAutotuneMode spsa` (the fleet learns in that mode). A player's own file always wins.
- `pvpModel` and `pvpAutotune` stay off by default.

### PvP bots (shared with client `#pvp`)

- No fleeing at low health when no heal is left: running buys nothing a chasing foe does not take back. Axe mirror,
  two A/B runs: 184 of 300 and 235 of 400 fights won (each p < 0.001); no difference in the sword mirror.
- Strength is thrown from 2 blocks once none is on (other boosts still wait for 5.5). Nethpot mirror: 93 of 140 and
  85 of 142 (p = 0.0001 and 0.023); Strength uptime rose from about 60 to 70% of the fight to 76 to 78%.
- The fight log notes our own effects when they change (`@tick eff ...`).

### Combat academy

- `"difficulty"` (easy, normal or hard) sets the server over RCON at the start of a run; `"difficultyContexts"`
  keeps what crystal and anchor kits learn apart per difficulty (26.3 scales explosion damage by difficulty and
  nothing else between players). keepalive splits a master plan into parts by stage difficulty.
- `"kitContexts"`: one learner context per kit. `"sideTraits"`: A/B tests of behaviour changes, scored by
  `tools/academy/abtest.py`.
- `"python"`: the trainer's interpreter, for example a wrapper that runs it at low CPU priority, so training does
  not push the server's tick time over budget.
- Headless fights keep going when a bot touches lava, and fight logs end in a death as a death.

### Headless fleet

- Artificial ping: `-Dostinato.headless.pingMs=80` for every bot, or `0-120` to spread the bots over a range. Each
  bot's own connection holds its traffic half the round trip each way; the server reads it as the bot's ping.

## New in v1.32.0

26.3 only. Training PvP bots and the combat model with a headless fleet, from the Command Center or a Desktop icon.
The full guide is `docs/combat-academy.md` ("Training from the Command Center"). The build log, with every phase's
evidence, is `HEADLESS_PVP_PLAN.md` at the monorepo root.

### Headless PvP fleet

- Headless bots run the same combat code as the client's `#pvp`. They send only what the 26.3 client would send for
  the same keys and mouse: no silent rotation, no extra reach, and inventory clicks only with a container open.
- **Arena** (`POST /arena/start` on the fleet's control port): 1v1 to team and free-for-all fights on pads, with the
  server operated over RCON (kit, heal, teleport, teams). Each match is one JSON line.
- **Fleet autotune**: every bot shares one learner per kit. Head-to-head pairs and a GSPRT confirm step decide which
  setting changes to keep. `autotune.txt` loads unchanged into a client.
- **Combat model**: fights are recorded per bot (`pvpDatasetTag`), and `tools/train/train_gate.py` trains a gate that
  can veto optional combat stages. With no model loaded, nothing changes.
- **Anticheat runs** (50 bots, 10 minutes each):
  - GrimAC 2.3.75: up to 7 GroundSpoof flags per run, on the arena's teleport of a bot that had just respawned.
    Also a rare AntiKB/Simulation flag on a death tick, about 1 in 1300 fights.
  - Spartan 4.0.9.0: 0 detections and 0 kicks in 1349 fights.
  - NoCheatPlus needs ProtocolLib 5.5, which was not available, and LightAntiCheat does not load on Paper 26.3.
- **Combat academy** (`POST /academy/start`, Command Center `--layout academy`):
  - It runs a plan of cells: format × kit × mode, where the mode is kit check, fight, dataset, train, eval or tune.
  - Kits cover every weapon family, tier and armour set, plus the ranked kits (smp, pot, nethpot, mace, crystal).
  - It runs several cells at once, each on its own pads and bots.

### Train from the Command Center

1. Run a 26.3 server on Easy with RCON on and `max-players` above your bot count.
2. Put the RCON password in the `OSTINATO_RCON_PASSWORD` environment variable, or on the first line of
   `~/.ostinato-center/rcon-password`. No launcher or script stores it.
3. Start the fleet: double-click a training shortcut (below), or run
   `scripts/start-headless-multi.sh --bots 40 --prefix Trainee --host <server> --port <port> --control-port 18085 --tick-threads 4 --seconds 0 --no-stdin`
   with `HEAP_MAX=6g` and `OSTINATO_JVM_PROPS="-Dostinato.rcon.port=<rcon port> -Dostinato.pvp.logdir=headless-bot-logs/pvp/fights"`
   (`start-headless-multi.bat` on Windows).
4. Open the Command Center: `./gradlew -p center-app run --args="--control-port 18085 --layout academy"`.
5. Press **Benchmark**, then **Apply** to size the fleet and the plan to this machine.
6. Pick a plan ("AI: dataset, train, evaluate" trains the model; "Tune: duels per weapon" tunes the bots) and press
   **Start**. Results and models land in `headless-bot-logs/pvp/academy/<runId>/`.

### Machine benchmark

- **Benchmark** in the academy view (or `POST /benchmark/start` on the fleet's control port) climbs a ladder of bot
  counts under real 1v1 fight load in every ranked kit.
- Each step is judged on host CPU (85%), the server's tick P95 over RCON (40 ms), the fleet's late ticks (5%) and its
  heap after GC (80%). The first failing step ends the climb, and the gap below it is then narrowed.
- It recommends bots, fights at once and a fleet heap, and puts the fleet back to its bot count when done.
- Every limit and the ladder (from, to, step, warm-up, sample time) can be set by hand.

### Training Desktop shortcut

- **Training shortcut** on the academy toolbar makes a Desktop icon (`.lnk`, `.desktop` or `.command`).
- You set bots, tick threads, fleet RAM (`-Xmx`), fights at once, the server and its RCON host and port, whether to
  benchmark first, and whether to open the Command Center. **Use benchmark** fills them from the benchmark's answer.
- A second double-click while the fleet is up only opens the Command Center.

### Shorter rounds while the long ones finish

- A running cell takes free bots as extra pads while nothing is waiting, the longest cells first.
- A cell that has started its last match hands its idle bots back at once.
- A plan's optional `"fill"` block keeps idle bots fighting short recorded 1v1 batches (for example while the model
  trains or the last mace cells finish). Fillers stop as soon as a plan cell needs the bots.

### Fleet and scripts

- `start-headless-multi.sh` and `.bat` pass `OSTINATO_JVM_PROPS` (`-Dostinato.*` entries) to the fleet.
- The fleet reads the RCON password from `OSTINATO_RCON_PASSWORD` when no `-Dostinato.rcon.password` is given.
- `-Dostinato.academy.concurrent` sets the academy's default cells at once.
- `/health` now reports the fleet's tick threads and total tick work.

### PvP bots (shared with client `#pvp`)

- Crystal: the bot looks at and aim-checks the same point on a crystal, so breaks land. Before the fix, 11964 of 21610
  break ticks aimed at a point the crosshair did not pick.
- Mace: the dive is aimed from the eye the click is handled at, and the kit hops from the offhand so the dive arrives
  charged. In the before/after run, 32 of 32 mace fights were decided.
- Combat no longer opens the inventory on a tick with a click pending.

## New in v1.31.0

26.3 only.

### Command center Fights tab

- Header layout **Fights** (`#center layout fights`, or `--layout fights` on the standalone window).
- Reads `state.json` and the tail of `matrix.log` from `--fight-dir`, `ostinato.combatMatrix`, or the local gate
  audit folder when that directory exists.
- Shows fights, wins, losses, partials, stalls, the current kit and group size, and HBotAc flags from Grim,
  NoCheatPlus, Spartan, and LightAntiCheat. Foe flags are not counted. The tab does not send commands.
- TenorClef stays at v0.30.0. This tag does not publish a new TenorClef jar.

| Minecraft | Branch | Java | This tag |
| --- | --- | --- | --- |
| 26.3 | monorepo `main` | 25 | `ostinato-mc26.3-*` |
| 1.21.11 | `1.21.11` | 21 | Unchanged since v1.27.0 |
| 1.21.4 | `1.21.4` | 21 | Unchanged since v1.27.0 |
| 1.16.1 | `1.16.1` | 8 | Unchanged since v1.27.0 |

## New in v1.30.0

26.3 only. See the release page for the highlights; the per-feature handoff documents are under `docs/`.

- **Command center and in-game UI**: Danger overlay, Why-Stuck panel, command palette (Ctrl+P in game), flavor themes
  and a live theme editor, `.nbt` schematic export, bot POV switching, Y-level map cut, radial menu, command forms desk,
  Replay, Ops drawer, alert toasts, path-failure log, per-server settings overrides.
- **Headless engine and swarm**: multi-instance headless engine with fleet control, in-JVM swarm coordinator,
  adaptive chat budget, coordinated chunk survey (`@swarm survey`; simulation and unit tests only).
- **Live blueprints wave 2**: more block states, settle-verified scoped repair (46 s to about 24 s on the live fixture),
  repairs pick up what they break, placement clicks only when the facing holds 4 degrees off the aim.
- **Tools**: `#spawnproof`, `#road`, `#baseline` region upkeep, `#shop`.
- **Race collector and maze**: controls-only live `every_block_item` collector, fixed-seed enchant, netherite and
  interaction worlds, opt-in dry farm room, weighted loot, server-claimed cells skipped.

## New in v1.29.0

26.3 only.

### RTS mode (command-center map)

- **Roles**: farmer, miner, storage organizer and armor maker, assigned from the map panel. The farmer and miner
  loops deposit into a leased chest. The storage organizer sorts a chest bank from a `StoragePlan`. The armor maker
  crafts, equips and gathers through open-screen clicks (`ArmorPlan`).
- **Leases**: region and chest leases in the role loops, so two bots do not fight over the same chest or plot. Walking
  stays allowed outside a region lease; place and break stay fenced to the reservation.
- **Split live blueprints**: *Build live* with several selected bots uses `RtsOrders.splitBlueprint` — one column
  strip and one region lease each, one shared `.ost` file.
- **Multi-layer painting**: the map (and the editor) can paint more than one Y layer (`h` / Y-step).
- **Mid-build erase**: deleting a cell while a live build is running bumps the blueprint version; bots finish the
  rest and leave the erased cell air.

Proven on Paper 26.3 with Grim 2.3.75, controls-only: storage, armor, split build and mid-erase, and a 2-layer
window-painted wall (15/15, erased cell air) all ran at **0 Grim flags and 0 deaths**. Notes: `docs/rts-mode.md`.

### 3D schematic editor

A third command-center layout (`--layout editor`, `#center layout editor`). Design mode is an offline 3D edit:
orbit, place or erase per layer, pick a block type, save and load portable `ost1` schematics, and import
`.litematic` and Sponge `.schem` (block ids only; classic `.schematic` is refused). Live mode is the same view of
in-world progress; edits are written to the shared blueprint and picked up by the bots through the existing
`blueprint live` / lease path.

Proven on Paper 26.3 with Grim 2.3.75, controls-only: a 2-bot Live build of a 2-layer 12-cell wall, with one cell
erased mid-build, finished **11/11**, the erased cell left air, **0 Grim flags and 0 deaths**. Notes:
`docs/schematic-editor.md`.

### Behaviour changes (on by default)

- **Open-sky second-layer place.** If the support below a schematic cell is a legal against-block, the builder's
  place goal stands at y-1 and will click that support. Stock Baritone forbade that stand whenever the cell had air
  above, skipped the head-height click, and could hang after a mid-build erase removed the only same-Y stand in a
  one-column lease. The Cadenza cell filter (off unless you enable Cadenza) follows the same rule.

### Known limits

- The Windows Grim live harness still uses a machine-local `client-gate.py` (spawn wipe, `respawn_radius`,
  `setworldspawn`) that is not in this repository.
- Microsoft sign-in still needs Mojang's approval of the app id (see v1.28.0).
- The headless bot still can't join online-mode servers.

## New in v1.28.0

26.3 only.

### Behaviour changes (on by default)

- **Controls-only input.** The bot now plays only through vanilla key presses and one visible mouse step per tick,
  the same inputs a person uses. Baritone no longer turns the player server-side only, swaps movement or jump yaw,
  writes sprint or flight state, hurries position packets, or calls attack, use, break and hotbar actions directly.
  Vanilla sends every gameplay packet itself. Container clicks still happen, but only in the matching open screen with
  movement released. Clicks wait until the view has settled, and a bridge holds sneak until the server keeps the
  block. Because silent look is gone, `freeLook`, `blockFreeLook` and `antiCheatCompatibility` no longer change how
  the bot looks. Audit: `docs/CONTROLS_ONLY_AUDIT.md`.
- **Anticheat results** (Paper 26.3, free anticheats, default configs, full course: ladder, stairs, parkour, walk,
  long goto, 14-block bridge, 5-block pillar, mining, melee): Grim 2.3.75, NoCheatPlus Updated b286 and
  LightAntiCheat+ 2.0.2 (with PacketEvents 2.14.0) gave **0 flags**. Spartan 4.0.9.0's gravity check flags plain
  vanilla 26.3 (no mods) the same way it flags the bot, so those flags are a Spartan false positive.
- No sprint on or just above a ladder or vine. A parkour jump is no longer taken as a sprint-jump.
- **Swarm Phase 2 and 3** (all behind the existing default-off swarm settings): coordinator leases and resource
  reservations, shared world observations (walk to a far report, verify it, then act), crash-safe retries that check
  the world first, chest and container leases, region-leased mining and tunnels, `#swarm` build from a schematic
  across the roster, and automatic reports of veins, structures and nearby entities.
- **Command center**: a read API and authenticated loopback command path, plus a standalone window
  (`center-app/`). It has a war room map with bot markers and terrain, leases and observations, bot selection and
  control groups, area orders, tile details and focus mode, core themes, and the layout remembered per user
  (`docs/command-center.md`).
- **Microsoft sign-in** for bot accounts uses Ostinato's own Azure app id
  (`f941c94f-04b8-41d2-ba08-5a0318811df1`, personal accounts, device code). It can still be overridden with
  `-Dostinato.azureClientId` or `azure-client-id.txt`. **This app id is waiting for Mojang's approval.** Until Mojang
  approves it, sign-in gets through Microsoft and Xbox, then stops at the Minecraft step with "app ID awaiting
  Mojang approval". Offline accounts and launcher token import still work (`docs/bot-accounts.md`).
- `#stop` and `#cancel` release forced clicks even with no path segment. A process going idle no longer counts as
  success.

### New, experimental

- **True headless bot** (`src/headless`, `gradlew runHeadlessBot -PbotArgs="<host> <port> <name> <seconds>"`): a
  plain-JVM 26.3 protocol client with no Minecraft client JVM (about 330 to 385 MB per bot). It moves with PlayerSim,
  plans with Ostinato's A*, and can goto, mine, place, bridge, pillar, fight, craft, smelt, use chests, pick up items
  and equip armor. It sends only the packets vanilla `LocalPlayer` would send for the same inputs, and passed the
  same Grim and NoCheatPlus course with 0 flags. It joins **offline-mode servers only** and runs from source, not
  from the mod jar. Notes: `HEADLESS_BOT_NOTES.md`.
- `-Dostinato.packetLog` and the Phase 0 fidelity sampler (`-Dostinato.phase0=<file>`), both flag-gated diagnostics.

### Known limits

- Microsoft sign-in needs Mojang's approval of the app id (see above).
- The headless bot can't join online-mode servers yet.
- Hidden or headless client modes and `#swarm spawn` are tested on Windows only.

## New in v1.28.0-beta.2

Beta, 26.3 only. A small API follow-up to beta.1; no behaviour changes.

- **`ISwarm.localAt(line, body)`** (public API): runs a local player `@` chat line through the unified command
  registry that the command center window uses. It returns true when the registry handled the line and false when no
  registry is installed, in which case the caller runs the command itself. It works while the swarm link is offline.
  TenorClef now uses it instead of calling the internal `UnifiedChat` class by reflection.

## New in v1.28.0-beta.1

Beta: try it on a test world or a spare account first. Everything in this section is 26.3 only.

### Behaviour changes (on by default)

- **Legit mode** (`legitMode`, default `auto`): on a remote multiplayer server, ore targets are limited to blocks the
  bot could have seen, and ore is gathered by caving, branch mining and water. Off in singleplayer and LAN. Turn it off
  with `#set legitMode off`, or on everywhere with `#set legitMode on` (`docs/legit-mode.md`).
- **`#center`** opens the command center window (second monitor, never steals focus): a wall of bot tiles with health
  and food, a focus panel with actions, spawn and stop-all, and an accounts panel (offline accounts, launcher token
  import, save this session, Microsoft sign-in). Tokens are encrypted at rest and never logged (`docs/bot-accounts.md`).
- **`#theme`** and the header picker switch the command center between Default dark, Light, High contrast and
  Colorblind safe, live, saved per user. All four meet WCAG AA, status never relies on color alone, and custom themes
  are JSON files in `config/themes` (see `#help theme`).
- `swarmMaxChunks` default raised from 8 to 32 so signed cancel frames fit on the wire.

### New, off by default

- **Signed swarm command protocol** (`swarmCommandProtocol`): `#swarm send <bot> <command>`, `#swarm outcome <id>`,
  `#swarm cancel <id>`, with outcomes reported back to the sender, Ed25519 signets, and a same-PC local spool
  (`swarmLocalRouting`) (`docs/swarm/PHASE1.md`).
- **`#swarm spawn`** launches extra bot clients from your client using stored accounts.
- **Hidden and headless run modes** (`runMode`): a bot client runs with no visible window; headless also skips world
  rendering, the GPU device and audio (`docs/hidden-mode.md`).
- `-Dostinato.commandInbox` file drain for unattended tests.

### Known limits

- The command center's war room view is a placeholder.
- Changing theme during a Microsoft sign-in resets the sign-in; start it again.
- Hidden/headless and spawn are tested on Windows only.

## New in v1.27.0

Everything in this section is 26.3 only.

### Behaviour changes (on by default)

- **Magma no longer leaves you sneaking.** `AirProcess` released its forced SNEAK only on some paths; after walking off
  magma an idle player could stay crouched with the keyboard ignored. Fixed (STUCK 2/2 before, clear 12/12 after).
- **Maze / backrooms builder** (`#maze`): connected backrooms joined by lit 3x3 tunnels, seed-deterministic room
  variants and five new themes, `mazeDepthY` to pin connected levels at an absolute Y (deepslate), tuff palette for
  deep tunnels, many dig-stall and ceiling/seal fixes in `BuilderProcess` (false in-reach, boxed-in stands, pillar
  escalation, never breaking correct schematic blocks).
- **Pathing**: nodes sit beside fence and gate posts, not inside them, and no diagonals go into closed gates; place
  goals ignore the player's own body.
- **Hand look speed**: yaw cap 90 and pitch cap 90 degrees per tick (was 60 / 45).
- **`#allblocks`**: Ostinato side of TenorClef's survival collection run, plus the tour views.
- **Faster A***: the neighbor loop skips move families whose flags are off (parkour, slime, jump, climb, chain, TAS).
  1.15x nodes/s on the 60-query PathBench with identical paths and costs (`docs/performance/HYPEROPT_HANDOFF.md`).
- **Physics follows 26.3**: PlayerSim, the native sim and the predictors match 26.3 movement.

### New, off by default

- PPE predictive physics service (`IPredictivePhysics`: living, projectile and explosion sims). Prediction only.
- Grace Note fall/water rescue: `observe` by default; `-Dostinato.graceNote=live` to act.
- Threat assessment, Bombard (TNT, `-Dostinato.bombard`), Scherzo predictive melee (`-Dostinato.scherzo`, default
  off; Bombard's spear needs OBSERVE).
- Cadenza aim/placement planner (`cadenza*`), Presto, Legato, Maestro, `kinematicLine`: frozen, no measured gain.
- Secondo companion foundation (`secondoEnabled`).
- Ostinato 2.0 study flags, each with a pre-registered A/B and a decision in `docs/ostinato2/DECISIONS.md`:
  `inputArbitration`, `predictionTolerance`, `simEdgeSearch`, `unifiedExecutor`, `pathingStateIdCache`,
  `verifiedGetToBlock`, `latticeExperiment`. None changed a default.
- Container observation behind a version adapter and request outcomes on `GetToBlockProcess` (recorded always, no
  behaviour change unless `verifiedGetToBlock`).

### Studies and harnesses (no production change)

- Ostinato 2.0 Phases 00 to 10: `docs/ostinato2/` (STATUS, DECISIONS, BENCHMARKS, FINAL_REPORT, raw evidence).
- OAP planner budget and CPU-aware scheduling: `docs/performance/` (result: no scheduling change; workers already
  run below normal priority).
- Live harnesses: InteractLiveTest, LegatoLiveTest `planload` arm, ScherzoSparTest, lap courses.

### Tests

1,618 headless tests, 0 failed, 26 skipped (`gradlew test -x nativeHost`).

## New in v1.24.0

Everything in this section is 26.3 only.

- **Combat tuning defaults.** The footing guard is on by default: in fights it picks keys that keep the next hit from
  knocking the bot into lava (on the lava-ring bench, damage taken 27.9 vs 31.5 per round over 192
  rounds). `hiddenShield` is off by default (65/96 wins vs 44/96 against the SMP bots with it off). Details in
  `docs/ACS_TUNING.md`.
- **Spectator learning** (`spectateLearn`, off by default). The bot watches fights between other players near it and
  works out which keys they press, how fast they click, and when they eat, pearl or back off. Then it compares what
  winners do with what losers do. It runs on its own low-priority thread with a time budget (`spectateBudgetMs`).
- **Watched fights only seed priors.** What the bot learns from watching only gives the Autotune Combat System a place
  to start and tells it how an opponent fights. It never puts a combat value in force: the bot's own fights decide
  what is kept.
- **Kit detection.** Each watched fighter gets a kit label with a confidence: sword, axe+shield, mace, crystal, pot,
  netherite-pot, smp, uhc, ranged, or unknown. The label comes from what can be seen: armor and its material, glint,
  trims and dye, the items in each hand and how they swap, what they eat, drink, throw and pop, and their potion
  particles. The label goes into each fight log, and learning is kept apart per kit, so the bot uses the priors for
  the kit it is wearing. The kits are a plain table (`assets/baritone/ostinato/spectate-kits.txt` in the jar); a copy at
  `baritone/spectate-kits.txt` in the game folder replaces it.
- **Learned kits.** A loadout that fits none of the kits becomes a new kit (`learned-1`, `learned-2`, ...) with a short
  description such as "chainmail + iron sword". It is kept in `baritone/spectate-kits-learned.txt`. Loadouts seen
  later that are close to it join it, and a learned kit gets its own priors once it has the fights.
- **Fight types.** Every watched fight is tagged 1v1, FFA or team, from scoreboard teams, name colours, dyed armor,
  kits, and who never hits whom. Every hit is kept with its attacker and victim. FFA and team fights are kept out of
  1v1 learning and stored for multi-opponent skills.
- **Health estimator** (`healthEstimator`, on). Keeps an estimate of every nearby player's and mob's health. It uses
  what the server shows (synced health, scoreboard, boss bars) or, where the server hides it, the hits, potions,
  apples, effects and totems it sees. Combat and mob fighting pick and finish targets by it.
- **Regression suite.** `./gradlew regress` (or `scripts/regress.sh` over a range of commits) runs the unit tests and
  the headless parkour and pathfinding stages and compares them with a stored baseline. See `docs/REGRESSION.md`.

### How to gather fight data

1. `#spectateLearn true`
2. On a multiplayer server, also `#spectateLearnOnServers true`.
3. To keep the fights on disk, `#spectateSaveLogs true`.
4. Watch fights, in spectator mode or standing nearby (within `spectateRadius`, 48 blocks by default).

`#spectateKitDetect`, `#spectateLearnKits` and `#spectateFightTypes` are on by default. They only act while
`spectateLearn` is on.

Logs are saved in the game folder (for example `.minecraft`):
- `pvplogs/spectate/fight-*.log.gz`: one per watched pair fight, in the fight recorder's format (read with
  `tools/pvplog.py`), with its type and both kits at the end.
- `pvplogs/spectate/group-*.log.gz`: one per FFA or team fight, with every hit.
- `baritone/spectate-kits-learned.txt`: the learned kits.

### Also new since v1.23.0

- **Singularity theme.** A new `guiTheme` setting (Interface page): `classic` (default, unchanged) or
  `singularity`. In singularity mode the menu's pages orbit a black hole, with lensing on hover, a spiral on open
  and close, and the classic header, rows and footer in a darker panel. Every Ostinato HUD card (path, Autotune,
  freecam inventory) follows the setting through a shared `Skin`, so new cards follow it too. The path and
  Autotune cards become orbit gauges: a black hole whose photon ring fills with progress, and for Autotune the
  values it can stand on laid out as stops on an orbit. The black hole is
  computed once off the render thread, then drawn from a texture.
- **Tungsten support removed.** The optional bridge to the Tungsten mod (`TungstenMovementBackend`) and the
  `movementBackend` setting are gone; Ostinato's own kinematic and physics travel drive every goto. A
  `movementBackend` line left in a settings file is skipped with an "Unable to parse line" message. `IMovementBackend` and `MovementBackendSelector` left
  the API with it, and `MovementBackendKind` is just `BARITONE`. TenorClef's `MovementBackends.engine` /
  `preference` and `IMovementEngine` entry points are unchanged.
- **Rust jump search.** `TasBrute`, the brute-force jump search behind parkour frontiers and head-hitter jumps, runs
  in a Rust library carried in the 26.3 jars for Windows, Linux and macOS (x64 and arm64). It returns the same plan
  as the Java search, bit for bit; tests compare the two on every course and on random worlds. On an Intel Core
  i5-1145G7 laptop it was 3.1x to 4.9x faster on the test courses (median of 5, up to 4 threads). Pathfinding (A*)
  is unchanged and stays in Java. The Java search runs whenever the library cannot load or with
  `#set nativeAcceleration false`. See `docs/RUST_NATIVE.md`.
- **More of the sim searches in Rust.** The physics travel planner, the full jump-plan grid (behind template, chain
  and climb jumps and their executors) and the momentum-hop search also run in the library, with the same answers
  bit for bit. Measured on the same laptop: 1.4x to 1.9x for the physics planner, 2.4x to 3.7x for the jump grid
  (split over up to 4 threads), 2.4x to 3.0x for momentum hops. The small local and straight jump searches were not
  faster and stay in Java.
- **Momentum TAS jumps.** `allowTasJumps` (on with `experimentalMovement`) now does something: after a path search
  that cannot reach its goal, a background search brute-forces jumps from the explored blocks nearest the goal, and
  the next path takes them. A jump that no standstill reaches is searched again from a run-up straight back of 5, 4,
  9 or 3 blocks, where chained hops build the speed: the aligned triple neo (one-wide runway round a three-long wall)
  needs about 4.2 blocks of reach, and a sprint jump off a plain run carries 3.63. The bot walks back to the run-up
  start first. The sim, both searches and the executors handle W+A / W+D (strafe; vanilla scales it to full speed
  where W alone is 0.98). The movers use it to step in after landing; it is off in the searches for now, since it
  thins the beam.
- **Standing on a sliver.** Any part of the hitbox over a block holds the player up, and the jump planners now count
  that as a landing (the movers then step to the block's centre), so edge landings on blocks and slabs are no longer
  thrown away.
- `PlayerSim` now uses `StrictMath` for sine and cosine, and the jump search breaks score ties by state instead of
  by hash-map order, so both searches agree. A plan can rarely differ from v1.23.0's (a last-bit trig difference, or
  a different pick between candidates with equal scores).
- **Long-horizon planning.** Far path segments use weighted A* (`pathingFarSegmentWeight`, default 2). An optional
  section hierarchy (`#set pathingHierarchical true`, off by default) plans long trips over 16-block sections first,
  then searches blocks only along that corridor. On the headless PathBench (60 queries, 3 reps) it removed every
  failure and cut p95 planning time from about 10 s to 3.6 s, but its routes ran about 4% longer than weighted A*,
  so it stays off. Its route search now runs from both ends (`pathingHierarchyBidirectional`, on), which found the
  same route cost and cut the hierarchy's median from 253.7 to 153.3 ms. Results: `docs/pathbench/LONG_HORIZON.md`.
- **Planning past render distance.** With the hierarchy on, sections the client has never loaded are routed through
  at a flat cost (`pathingHierarchyFarTerrain`, `pathingHierarchyUnknownCost` 6 ticks per block) instead of
  falling back to plain A*; the block path stops at the loaded edge and is replanned as chunks arrive.
- **Seed planning (off by default).** `#set seedPlanning true` predicts unloaded terrain from the world seed so the
  hierarchy can price far sections from real heights. In singleplayer it uses the world's own generator; on a
  server set `seedPlanningSeed`. It predicts base noise terrain only (no caves, trees or structures), and loaded or
  cached chunks always win. A predicted column cost about 1 ms cold and 0.43 ms warm in `SeedTerrainTest`.

## New in v1.23.0

Everything in this section is 26.3 only. Pictures are in the README under Freecam and Studio; they are real
frames from the 26.3 dev client.

- **Freecam body.** The camera walks, swims, and slime-jumps with the game's own movement. Double-tap jump flies;
  flight phases the camera, and the bot on a singleplayer world, through blocks, and landing puts collision back
  for both. The hotbar, hearts, and first-person arm stay on screen, F5 shows the bot's body, and the bot's hotbar
  (and an open container's slots) is drawn above its head. A container the bot opens no longer covers the view;
  the survival and creative inventories still draw with the doll. `freecamGhostOpacity` is kept and ignored on
  this line: the body is drawn solid.
- **Spar.** `#freecam spar` adds a client-only ghost that fights with the bot's melee timing. Its hits only change
  a local health count. It has no picture yet.
- **Studio.** Every block in the game is in the block list, with item icons and a filter box, and the orbit view
  draws real block textures. Tools: brush, select, fill, replace, line, sphere, hollow, wall, copy, paste,
  rotate, flip, with undo. `.ostinato` saves store block names with any non-default state; v1.22.0 saves load.
- **Flat canvas.** `#freecam flat` puts a 32×16×32 client-only superflat pad under the camera. You build there
  with the Studio tools while the bot keeps its task. `#freecam apply` or `done` hands only the added blocks to
  the builder at that spot.
- **Edit mode.** `#freecam edit` copies the selection, or 16×12×16 around the build you look at. Edits show as
  textured ghosts and red outlines and reach the world only through `#freecam apply` / `done` (later, the
  default) or `#freecam live` (the builder follows each edit and takes over building). Apply also breaks removed
  blocks. The edit tools are covered by unit tests; the edit ghost and an apply carried out by the builder were
  not photographed.
- Limits: on a server, flight does not phase the bot (it is pulled back). Landing inside a block can leave the
  camera stuck.

## New in v1.22.0

`main` is the Minecraft 26.3 line (Java 25). 1.21.11 stays on branch `1.21.11`. Pictures of the menu and of the
path view are in the README. The menu, the path view, the parkour work, and the zero-cycle geometry below are
26.3 only.

- **Menu.** Right Control opens it (`guiKeybind`). Settings stay, with search. Studio is a schematic editor:
  drag orbits, shift-drag or middle-drag pans, scroll zooms, left click places, right click erases, Ctrl+Z
  undoes, Ctrl+S saves. The volume starts at 24×12×24 and stops at 32 on a side. Saves are
  `schematics/<name>.ostinato`. Build starts the builder at your feet and leaves the menu open. Arcade adds
  Slide, Mines, and Motif. The menu was opened in a world for the README pictures. The builder was not watched
  placing that house into the world. The orbit view draws the blocks; a frame drawn after the raster had been
  painting over them.
- **Path view.** While kinematic or physics travel drives, the plan is drawn in the world and Baritone's path
  ribbon is hidden. Kinematic: corridor, rollout fan, jump marks. Physics: speed trail (blue slow, red fast),
  input marks, and the search with a purple replan diamond. Six settings, on by default:
  `renderKinCorridor`, `renderKinRollouts`, `renderKinJumps`, `renderPhysSpeedTrail`, `renderPhysInputs`,
  `renderPhysSearch`. The README pictures are from a dev client on a parkour course.
- **Parkour and pathfinding.** The search prices surfaces, doors, falls, and mobs while it runs, reuses a route
  when the goal moves, and slews a kinematic takeoff toward the plan before it snaps. Knight-move corridors and
  each move's cost scale are taken once per search. A 2-by-1 refuses a door, a gate, or a climb. A standstill
  jump the yaw grid cannot fly gets one beam search, 2500 by 22. An overhanging landing steps back onto the
  block. Honey slabs and honey carpet can still have no path. An aligned 3-wall neo from a fast straight
  approach can still fail. The separate TAS jump search is not called.
- **Zero-cycle geometry.** The dragon's 24 path nodes, the pillar ring, the bed rig, and the end crystal one
  block above its pillar. On a flat podium the common holding target is the back diagonal and the rare one is
  the south straight. The perch roll is one chance in the living crystals plus three, and it happens after a
  path finishes. Nothing in this release places the bed, and a player has not stood on the rig.
- **Soprano.** A* search speedups (open-set heap, cell node map, mining-cost memo, favoring cache) and the boat
  steering controller, ported from [Soprano](https://github.com/AverWasTaken/soprano) by AverWasTaken. See
  CREDITS.md.
- **Autotune Combat System** (26.3 and 1.21.11; `#pvp`, setting `pvpAutotune`, off by default): learns the combat timing numbers and
  the healing, totem and reserve numbers on its own, one at a time, against the baseline, keeping a change only
  when it does better and never when the damage-taken guard is breached. `#pvp tune` shows and sets them; the HUD
  card shows what it is trying. Gear is picked by wear as well as tier, and spares replace worn pieces before they
  break. Learned values are not claimed as improvements: the learners have run live against one bot only.
- **Bastions** (26.3 and 1.21.11; `#bastion`, `#structures`): bastion layouts recognised from loaded blocks; fights with brutes from
  behind walls, towers and slits; piglin bartering camps; lava and fire recovery; water-pocket escapes; and a
  lava-flow forecast priced into paths.
- **Command execution guard** (API, 26.3 and 1.21.11): `ICommandManager.setExecutionGuard` lets another mod be
  asked before any command runs, from chat, the GUI, or code. With no guard set, nothing changes. The Conductor
  module edition is the separate `conductor-module` jar. It is not inside the plain 26.3 jar or the plain 1.21.11 jar.

Autotune, bastions, and the command guard are on 26.3 and on 1.21.11. The other bullets in this section are 26.3 only.

## New in v1.20.0

- **Nether portal at a lava pool** (all versions): `#portal build` makes a portal out of a lava pool with a
  water bucket, an empty bucket and flint and steel, the way speedrunners do. It picks a shore where four
  lava sources lie against solid ground (any side, mirrored where only one hand has room), sets the base
  with water, raises the two shapes, casts the frame from the pool with the bucket, lights it and refills
  the bucket. `#portal build enter` then walks in; `#portal find` only lists the shores; `#portal status`
  and `#portal cancel` do what they say. Each step waits for the blocks it expects and digs out cobblestone
  that set where obsidian should be. About 20 seconds with a pickaxe, about 30 without; a one-deep pool
  needs the pickaxe.
- **Humanized look on 1.21.4 and 1.16.1**: the hand-like aim the other lines already had (limited
  acceleration, whole mouse steps) is there too, and the portal builder aims with it on every line.
- Built in the dev client on every line: test pools in a flat world everywhere, natural lakes on 1.16.1 and
  1.21.11. Walking into the portal (`enter`) and the recovery from a wrong flow were not played.

## New in v1.19.2

A second review pass. Mostly fixes; the kinematic simulation learns a few blocks and potion effects.

- **Combat** (1.21.11, 26.3): looking up an item no longer moves it. Items are pulled into the hotbar only when
  they are about to be held, so a fight that carries more than nine useful things no longer shuffles them in
  and out with the inventory screen flashing. An inventory screen the fight opened and then had no use for is
  closed again; one the player opened is left alone. Digging through to a walled-off opponent respects `allowBreak`.
- **Kinematic simulation** (all versions): soul sand and honey slow the simulated walk as they do the real
  one, honey halves the jump and slows a fall down its side, and Speed, Slowness, Jump Boost and Soul Speed
  are followed. The planner's and the driver's views of the world answer the same questions. Under Levitation
  or Slow Falling the look-ahead drivers stand down and no gap jumps are planned; under Slowness the longer
  jumps (four-block gaps, neos, climb and momentum jumps) are left out.
- **Kinematic fixes** (1.21.11, 26.3): the mid-air extension check judged every jump against the first
  destination it was ever asked about, and the parkour landing check never dropped its cached collision boxes.
- **Pathing**: a look-ahead mover that holds one path position too long steps aside for classic movement on
  1.21.11 and 26.3 as well (physics and kinematic drivers only). The physics mover leaves digging, bridging and
  drops deeper than three blocks to Baritone. A drop into shallow water next to deep water costs more instead
  of being refused, which left no way down under some cliffs.
- **`maxPathLengthBlocks`** (all versions; ported from xiaoka6666/baritone by way of the 26.3 line): throws
  away a path longer than this many positions and leaves that goal alone for five seconds. Off by default
  (`0`), because it also refuses long routes that are fine. On 26.3, where it was added at 150, it is now off
  as well.
- **Lanterns**: a lantern standing on the ground can be walked on, as the low floor it is (no pillaring from
  it, no jump from it onto a full block).
- **GUI**: the reset button says what it will reset, and the task panel no longer lists the task folder on
  every frame.
- The fault event file stops growing at 4 MB.
- Checked by unit tests and builds on every line, not played live.

## New in v1.19.1

A review pass over the fork's own code. Fixes only, no new features.

- **Pathing**: the planner and the executor now give the same answer for cells an add-on (TenorClef) asks the bot
  to keep out of or vouches for as footing, so a path no longer runs into a cell the executor refuses and then
  tries to mine air. Jump, chain-jump, climb-jump, slime and parkour movements start afresh when the executor
  runs them again after a setback. The swimming and failed-jump lookups the planner repeats at every node are cached.
- **Look-ahead movers** (1.21.4): a physics or kinematic mover that holds one path position for too long now steps
  aside for classic movement instead of circling with every timeout switched off.
- **Tungsten backend**: retargeting waits for the cancelled search to wind down instead of falling back to
  classic pathing on every new goal.
- **Combat**: checking whether an item is carried no longer moves it into the hotbar; the totem keeps the offhand
  while it is what keeps the bot alive; timers survive a respawn or dimension change (fights, boats, boat clutch);
  spectators are not targeted. PvP on 1.21.4 digs through to an opponent that is right there but walled off.
- **PvE**: a mob that despawns is no longer counted as a kill, marked mobs are fought alongside the filter, and the
  per-mob bookkeeping is pruned.
- **Swarm**: a build stop names its job, so a late stop cannot end the next job; an S2S endpoint refuses unsigned
  tokens; two signet records naming one member with different keys are refused; the spool transport no longer
  loses lines when a file is briefly held open; a settings change restarts the link.
- **GUI**: an open dropdown is closed when the list is rebuilt, a letter bound to the screen can be typed into
  the search box, and the version chip shows the game version.
- **Air process**: an air pocket found in one world is not carried into the next.
- 1.21.11 and 26.3 receive all of this except the look-ahead mover and PvP changes (their executor and combat
  code differ); 1.16.1 receives the swarm fixes. Checked by unit tests and builds on every line, not played live.

## New in v1.19.0

- **PvE combat** (`#pve [hostiles|<mob id>|stats|clear]`): mobs now have their own combat process instead of
  borrowing the player-fight one. Each mob gets a profile (melee, ranged, bomb, avoid) and the bot picks tactics
  from it: charged swings with back-off during recharge, a shield guard against hard hitters, a weaving charge at
  skeletons and other shooters, creeper clearance, eating only when no shooter has line of sight, ignoring mobs it
  cannot reach (burrowed silverfish), and running from Wardens, Guardians, Withers, Ender Dragons, Evokers and Ravagers.
- `#pvp hostiles` and freecam mob enemies now route to `#pve`; `#pvp` is players only.
- Trained live against about 30 mob scenarios on hard (single mobs, mixed groups, hordes, weak kit). The 1.21.4 and
  26.3 builds compile but have not been played yet.

## New in v1.18.0

- **Add-on messages on the swarm link**: `SwarmControl.registerHandler(type, handler)` lets another mod send
  its own message types over the same sealed, signed link and roster. [TenorClef](https://github.com/vexrypt-rgb/TenorClef)'s
  swarm (`@swarm`) now rides it instead of a separate transport. See `docs/guides/swarm-and-region-builds.md`.
- **User guides** (`docs/guides/`): getting started, commands, settings, movement, combat and clutch, mining and
  building, GUI/freecam/tasks, and swarm and region builds.
- **Combat**: the bot eats during a fight, wall clutch is calmer, and the ladder pillar is steadier.
- **Movement**: forced keys are released when a path finishes or fails; freecam applies landing and
  stuck-block effects.
- Live-tested over the swarm link with three clients: assignment, reassignment after a worker dies, cancel,
  `#swarm build` placing blocks, and signed (S2S) mode. The 1.16.1 and 26.3 builds of the hook compile but have not been run in a client.

## Highlights

- **Swarm link** (`#swarm`): sealed, signed chat messages between bots in a roster group (sigil S2S,
  Ed25519 per member), with `#swarm ping`, `status`, `reload`, `build` and `stop`. Settings `swarm*`,
  off by default (`swarmEnabled`).
- **Coordinated region builds** (`#swarm build <group> <file> [x y z]`): the group lead splits a
  schematic into one region per member (`strips`, `grid`, or bottom-up `layers`); every member builds
  only its own region. See `docs/REGION_BUILD.md`.
- **PvP** (`#pvp <name|players|hostiles>`): crits, W-taps, shield/axe play, bow, crossbow, cobwebs, potions,
  crystals, anchors, TNT carts, and every mace style, plus multi-opponent retargeting and automatic fight
  recording (`pvplogs/`, read with `tools/pvplog.py`).
- **Freecam enemy list**: toggle freecam with `freecamKey` (F8), middle-click a player to mark an enemy; anyone who
  hits the bot in freecam is added. Mobs only with `enemyMobs`.
- **Kinematic travel, parkour and swimming** improvements, pitfall avoidance.
- **Soprano-style movement** (ideas from [Soprano](https://github.com/AverWasTaken/soprano) by AverWasTaken; ladder clutch ported from it) found by simulation: ladder and vine jumps (`allowClimbJumps`), chained
  jumps through a pad, ladder clutch (`allowLadderClutch`, `pickupLadders`) and the
  `experimentalMovement` preset. Not yet tried in a live game.
- **Minecraft 26.3 now carries the full Ostinato feature set** (GUI, PvP, kinematic travel, boats, freecam, swarm). Not yet played in a world; `freecamGhostOpacity` has no effect there.
- **Stuck forward key fixed**: when a path finished or failed, the kinematic controller's last forced MOVE_FORWARD was never released, so W stayed held with nothing driving. Forced keys are now cleared when a path ends.
- **Freecam physics** (1.21.4 and 1.21.11; 1.16.1 already had it): the freecam camera now moves like a player: ice and slime slipperiness, slime bounce, soul sand, cobwebs, ladders and vines, swimming in water and lava, and a 0.6 step-up.
- **Per-version overlay system** (`versions/<mc>/`, `scripts/use-version.sh`): one base tree with a small set of
  files overridden per Minecraft version, with a CI matrix that builds each one.
- **Kinematic driving** now flies standing jumps and plain parkour itself (takeoff search), finishes each
  stretch end on its own, and swims along the surface with a breathing latch and bank hop-out.
- **26.3** support (unobfuscated Minecraft), merged from upstream Baritone 26.2.

## Notes

- Not every build has been tested in a live game; please report problems with the Minecraft version,
  the jar name and `latest.log`.
- Ostinato is LGPL-3.0, like Baritone. The 1.16.1 jars include BouncyCastle's Ed25519 classes (MIT).

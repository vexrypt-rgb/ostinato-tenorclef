# TenorClef 0.30.0

Pairs with Ostinato v1.30.0 (26.3). Also new since 0.29.0 and documented in the commits and notes of the monorepo: villager
trading (multi-merchant acquisition), `@breed`, `@teach`/`@demo`, `@shop`, `@road` and `@spawnproof`.

- **`@brew` recipe graph and `@potionkit` combat-kit restocking** (26.3): `@brew` now brews any standard 26.3 potion,
  not just ordinary Healing: extended (redstone), strong (glowstone), corrupted (fermented spider eye), splash (gunpowder)
  and lingering (dragon's breath), e.g. `@brew splash healing II 3 + extended fire_resistance 3`. Recipes are data, not
  code: `brewing_recipes_26.3.tsv` is generated from the game's own `data/minecraft/recipe/brewing/*.json` (279 recipes), and
  the live fixture proves it equals the running game's recipe manager for every (bottle, reagent) pair. A request is
  validated against that graph before anything starts, so "extended and strong together", an extended Healing, a strong
  Fire Resistance, or a Luck potion is rejected naming the rule, with no ingredient touched. Every stage is read back
  from the stand (`StageVerifier`): the timer ending is not success, each bottle must be exactly the form and potion type
  the recipe promised. Resume reads progress from what is held, so a stand left at any intermediate stage (or bottles in the
  inventory at a later stage) is finished without paying for a completed stage again; an occupied or foreign stand is
  refused with the slot and potion named. The supply count and the live policy share one batching rule, so what is fetched
  up front is exactly what gets loaded, and a missing modifier ingredient is reported (`glowstone_dust x1`) before the first
  click. Dragon's breath leaves a glass bottle in the ingredient slot; it is collected.
  `@potionkit add <potion> below=<n> target=<m>` configures the potions a combat kit carries (stored in
  `~/.tenorclef/combat-potion-kit.properties`, override `-Dtenorclef.kit.file`); `@potionkit stock` brews only the
  missing batch of potions that fell below their threshold, up to their target, and stops; `@potionkit watch` keeps checking.
  Ostinato's combat process throws splash and lingering potions from anywhere in the inventory, so holding them is
  "stocked". Live fixture: `@test potion_brew_v2_fixture_exit` (cases A-I, report in
  `versions/26.3/run/potion-brewing-v2-fixture-report.txt`; `-Dtenorclef.brewV2.only=A,B` picks cases).
  Not covered: obtaining raw materials or filling bottles (supplies must be in the inventory or a nearby chest/barrel/shulker).

- **`@replenish ... craft=<cap>`, multi-courier worksite replenishment** (26.3): several couriers may run the same
  rule (or rules sharing a home chest). They share a claim ledger (`CourierClaimLedger`, default
  `~/.tenorclef/courier-claims.txt`, override `-Dtenorclef.courier.ledger=<file>`), so the deficit is fetched once,
  nothing is delivered twice and the source reserve is never promised twice. A courier that stops heartbeating or stops
  making progress loses its reservation after 15 s / 90 s and a peer covers the freshly verified deficit. When the home
  chest cannot cover the deficit above its reserve, `craft=<cap>` lets the courier craft only the shortfall through the
  normal catalogue crafting path from inventory plus dropped items in reach (never from the source or destination
  chest); the cap is a lifetime budget for the rule. Missing inputs are reported exactly (`missing 13 coal, 14 stick`)
  and the courier backs off. Cost metrics add crafts, peer-covered orders, duplicate travel and stale claims expired.
  A courier that finds the home chest at its reserve publishes that to the ledger for 20 s; a peer then skips the walk
  there (a courier that may craft goes straight to crafting, one that may not stands down), so only one courier makes
  the empty trip. A courier never trusts its own old observation to skip its own re-check after a backoff.
  The replenishment journal is now per courier (`replenish-journal-<player>.properties`), so clients sharing a game
  directory cannot restore each other's in-transit order. Live fixtures: `@test worksite_replenish_v2_fixture_exit`
  (real client plus a scripted peer) and `worksite_replenish_duo_leader_exit` / `worksite_replenish_duo_worker` (two real
  clients over LAN, including killing the worker process mid-transit; see `WorksiteReplenishmentDuoFixture`).

- **`@swarm survey` & construction-integrated corridor scouting** (26.3): scouts that joined a leader survey a marked area
  or prioritize unknown chunks ahead of a planned build/road corridor (`@swarm survey corridor [x1 z1 x2 z2 [hw]]`,
  `@swarm corridor [x1 z1 x2 z2 [hw]]`, `@swarm corridor status [id]`). Priority corridor frontier chunks outrank background
  regions in progression order (`prio` mask), and verified client-visible chunk observations publish event-driven `upd` unlocks
  so `CAN_BUILD` workers (`CorridorBuilder` / `AltoClefCorridorBuilderPort`, strictly via `baritone.api.*`) unlock progressively
  with zero blind stalls while reporting unreachable pockets cleanly. Benchmarked central Scheduler vs. opt-in bounded distributed
  bidding (`@swarm survey mode central|bidding`, default `central`) at 4–6 scouts with disconnect/rejoin churn; central wins on
  median duplicate travel, time to 95%, assignment latency, CPU, and traffic, so central stays the default. See
  [SWARM_SURVEY_NOTES.md](../SWARM_SURVEY_NOTES.md). Verified by 69 `:26.3:test` swarm unit/simulation tests plus a live 26.3
  Fabric loopback fixture (`@test swarm_exploration_v2_fixture_exit`).

- **Brewing follow-ups**: opt-in acquisition of raw materials, kit watch and PvP restock, and held-potion conversion tests.
  Bottle filling is not yet live-verified.

# TenorClef 0.29.0

Pairs with Ostinato v1.28.0 (26.3). Released from the monorepo
[vexrypt-rgb/ostinato-tenorclef](https://github.com/vexrypt-rgb/ostinato-tenorclef) (tag `tenorclef-v0.29.0`), built
against `ostinato/` from the same commit. The 1.21.11, 1.21.4 and 1.16.1 jars are unchanged since 0.28.0 and stay in
the TenorClef repository.

- **Swarm commands** (26.3, with Ostinato's `swarmCommandProtocol` on): `@swarm send <bot> <command>`,
  `@swarm outcome <id>` and `@swarm cancel <id>`, with the outcome reported back to the sender.
- **`@` chat through the command center registry**: local `@` lines go through Ostinato's public
  `ISwarm.localAt` hook, so the chat, the command center window and the AI share one command registry. TenorClef no
  longer reflects into Ostinato internals, and on older Ostinato builds it runs the command itself as before.
- Works with Ostinato v1.28.0's controls-only input. Every action Ostinato performs for TenorClef now goes through
  vanilla key presses and mouse look.

# TenorClef 0.28.0

Pairs with Ostinato v1.27.0 (26.3): `libs/baritone-unoptimized-fabric-ostinato-26.3.jar` is the v1.27.0 release jar. New 26.3 work
now happens in the monorepo [vexrypt-rgb/ostinato-tenorclef](https://github.com/vexrypt-rgb/ostinato-tenorclef).

- **`@allblocks` / Ostinato `#allblocks`** (26.3): a survival collection run. One of every obtainable item goes into
  labeled chests and one of every placeable block onto a grid next to them, from the bot's own gathering (never a
  command). Progress is saved per world and a restart resumes from the next missing item; `status`, `report`, `stop`,
  `reset` and `tour` (walks to the chest-room and grid views). Before each gather it checks a kit: a pickaxe (copper,
  then iron, then stone), food and armor. See [docs/guides/allblocks.md](docs/guides/allblocks.md).
- **Generated catalogue fallback** (26.3): `allblocks/catalogue-26.3.txt`, made from the 26.3 client jar by
  `tools/allblocks/gen_catalogue.py`, adds vanilla crafting and smelting recipes, natural blocks to mine (including
  ones that drop another item, like chorus fruit and glow berries), blocks to shear (leaves, bushes, dry grass) and
  mob drops for items the hand-written catalogue does not cover. Copper tools and armor come from it. Hand-written
  entries always win.
- **Concrete**: new `CollectConcreteTask` places powder next to water and mines the concrete it hardens into (16
  colors, and with them the 26.x concrete slabs and stairs).
- **26.3 `runClient`** runs on the JDK 25 toolchain (Gradle stays on 21); before, the client would not start.
- Tools: `tools/allblocks/verify_world.py` checks a run against the save (chest contents, grid blocks, cheats off);
  `tools/allblocks/render_area.py` draws the chest room and grid from the save with the game's textures.
- **Maze furnishing** with Ostinato's `#maze`: survival palette, deepslate and tuff blocks, ceiling lights and seals
  from reachable stands (pillar and dig-out fallbacks, boxed-in dig-out), containers and barrels, tunnel
  provisioning, pocket opening, junk-drop guard, tree replanting with clearance.
- **Speedrun 26.3 fixes** (S294 to S314): water and lava escape bounds, portal lava site rules, iron and tool stall
  watchdogs, emergency food at hunger 6 or less, resume after a chain interrupt, AutoWorld on 26.3.
- **Correctness**: a golden pickaxe counts as wood tier only; copper pickaxes count as stone tier. A cancel that lands
  on the tick a child failed reports CANCELLED. `@goal` ends on any terminal status (it used to tick a failed goal
  forever). Death-menu handling moved off the render thread.
- **Performance**: cheaper block scanning, entity tracking, inventory snapshots and slot mapping each tick.
- **Grace Note gate**: chains pause while Ostinato's Grace Note owns input (only when Grace Note is live).
  `@threat` prints Ostinato's threat view.
- **Fugue** (opt-in `@fugue`, `@fuguebench`): dependency-aware sub-task coordination. Evaluated as inconclusive (v1)
  and its stall recovery as a regression (v1.1), so recovery stays off. See `FUGUE_V1_HANDOFF.md`,
  `FUGUE_V11_HANDOFF.md`.
- **26.3 `runClient`** runs on the JDK 25 toolchain.
- **Build**: `versions/mapping-26.3-1.21.11.txt` is no longer committed; `root.gradle.kts` fetches it from a pinned commit and checks its SHA-256.
- **Experimental features stay off**: Fugue is opt-in (`@fugue`) and its recovery is off; the Grace Note gate does
  nothing unless Ostinato's Grace Note runs live.

# TenorClef 0.26.2

Pairs with Ostinato v1.19.2. A second review pass: fixes only.

- **Ostinato v1.19.2** underneath: items are pulled into the hotbar only when they are about to be held, the kinematic simulation follows soul sand, honey, Speed, Slowness, Jump Boost and Soul Speed, and no gap jumps are planned under Levitation or Slow Falling. See the Ostinato release notes.
- **Server messages**: the bed task's "Respawn point set" check and the queue detector now read the lines the server writes through a typed event. The bed task listened for player chat, which a server message is not, and the queue detector looked the chat window up by name, which fails in a release jar.
- **Compositions**: a failure that reaches the root in the tick it happens is given a few ticks to be answered by the task above it (another target, another route) before the run is failed.
- **Plans**: a step that finished by giving up no longer advances the plan, and the BLOCKED a plan reports while its goal is paused ends with the pause.
- **Swarm**: a worker whose leader restarted registers again when the leader asks who it is; a worker that dies drops its work instead of picking it up after the respawn in competition with whoever was handed it; a worker still busy with work that is over, or that was given to someone else while it was silent, is told to stop; leading again does not start a second coordinator; a fleet request that arrives while another task runs is answered "busy" instead of replacing it.
- **Menu**: text fields hold 2048 characters, so a long key or token is not cut short and saved back that way.
- The "script" test hook follows a file with one thread, not one per call.
- Checked by the unit tests and by compiling 1.21.11, 1.21.4 and 1.16.1 against the Ostinato v1.19.2 jars. Nothing in this release was played live.

# TenorClef 0.26.1

Pairs with Ostinato v1.19.1. A review pass over the fork's own code: fixes only, no new features.

- **Features that only worked in the dev environment now work in the release jars.** A lot of the newer code looked Minecraft classes and methods up by name at run time; a release jar is remapped, so every such lookup failed quietly. It is now ordinary compiled code on every version:
  - the TenorClef menu opens and closes, and its text fields, composition editor and copy-to-clipboard work (the editor needs 1.20.2 or newer);
  - the Segno split overlay draws (once a run clock has started);
  - `@headless` applies its options;
  - block placement in `@mapart`, `@groundzero` and `@escape`;
  - the unstick and nudge routines really press forward and jump, and turning, closing a screen and item, block and biome lookups work;
  - furnace, brewing stand and container screens are recognised, so the stall watchdog stands down while the bot smelts;
  - crossbow charge and firework detection, weapon damage for weapons outside the built-in table, and the zero-cycle's dragon perch, dragon head and bed checks;
  - schematic builds start, pause and finish through Ostinato's builder API.
- **Tasks**: a parent task that took over a failed child's result no longer keeps reporting that failure after it moves on to something else.
- **Positions**: converting a position to a block now rounds down instead of toward zero, which was one block off at negative coordinates (following a player, projectile walls, block boxes); the "looking at an interactable block" check uses the block that was hit instead of the hit point.
- **End fight**: the dragon-breath cells the path planner reads from its own thread are swapped in whole instead of being cleared and refilled under it.
- **Swarm**: a stalled worker cancels its goal before reporting the stall; a repeated offer for work already held is accepted again instead of timing out; a timed-out offer is cancelled on the helper; the chat echo of ledger events no longer stops once the ledger is full; control characters in message values are escaped.
- **Butler**: "sealed only" now also covers fleet command lines, not just butler commands.
- **Watchdog**: the deadman switch only exits the game and re-installs the driver in unattended runs (`autoRunCommand` / `autoLoadWorld`); with a person at the keyboard it never restarts a stopped run or closes the game.
- The nether-portal lake timer no longer carries over into the next world.
- Removed stray backup files from the source tree.
- Checked by the unit tests and by compiling 1.16.1, 1.21.4, 1.21.11 and 26.3. Nothing in this release was played live, and the versions between 1.16.5 and 1.21.1 were not compiled.

# TenorClef 0.26.0

Pairs with Ostinato v1.19.0.

- **PvE**: hostile mobs are fought by Ostinato's new `#pve` process (mob profiles, shield guard, charging shooters, creeper clearance, running from Wardens and other mobs not worth fighting). `@pvp mobs` and the showcase combat demos use it. The 1.16.1 build has no PvE and still uses PvP for mobs.
- The 1.21.11 and 26.3 jars are fetched from the Ostinato v1.19.0 release.

# TenorClef 0.25.2

Pairs with Ostinato v1.18.0.

- An empty `altoclef/altoclef_settings.json` (left behind when a crash interrupts a save) is now treated as defaults and rewritten, instead of failing every later launch.

# TenorClef 0.25.1

Pairs with Ostinato v1.18.0. Fixes the 1.16.1 and 26.3 jars of 0.25.0, which did not start. 1.21.4 and 1.21.11 are unchanged.

- **26.3**: two mixins no longer match 26.3's classes. The camera-angle hook is now optional (it was a no-op), and the chunk-load hook uses the 26.3 `ClientboundLevelChunkPacketData` signature, so chunk events work again.
- **1.16.1**: the mixin config no longer claims Java 21 (downgraded builds declare Java 8/17), and the bundled downgrader API is updated to 1.2.2 so `System.getProperty` and other downgraded calls resolve.
- Every release jar now joins a world and runs 45 s without a crash (smoke-tested with the released Ostinato jars; 1.16.1 on Java 8, the others on their own Java). Swarm features were not re-run in this smoke test.

# TenorClef 0.25.0

Pairs with Ostinato v1.18.0. The swarm needs this Ostinato: it uses the new `registerHandler` hook.

- **The swarm now rides Ostinato's swarm link.** `@swarm` uses the same sealed, signed chat link and roster (`swarm.txt`, `lead=`) as `#swarm`, so there is one swarm, not two. `dlead`/`djoin` and the separate whisper transport are gone.
- **Swarm tab in the TenorClef menu**: lead, join or leave the swarm, hand out gather and build jobs, and stop everything, with a plain-language status of every helper and job.
- `@swarm cancel` with no id cancels every active job. `@swarm lead` is refused on a member that is not the roster leader.
- Dead helpers respawn on their own (the autorun respawn counter bug is fixed) and report back to the leader.
- Heartbeats are slower (12 s) and link timeouts wider (40 s / 30 s), so signed (S2S) mode stays inside the link's rate limit.
- The Butler ignores swarm link traffic instead of answering "not authorized".
- Verified live with three clients: assignment, verified completion, stall diagnosis, reassignment to a second helper after the first died, cancel, `#swarm build` placing blocks, and signed S2S mode. Clicking the Swarm tab buttons has not been tried by hand.
- Guides rewritten: `docs/guides/swarm-and-fleet.md`.

# TenorClef 0.24.0

Pairs with Ostinato v1.1.4.

- Swarm system: `@swarm lead|join|acquire|status|why|cancel`. TenorClef decides what, Ostinato decides how. Assignments carry a lifecycle, agents a registry and capability scoring; every outcome is verified against inventory evidence, and `@swarm why <id>` explains it from the event ledger. Lost agents' work is requeued. Verified live with one and two clients.
- `@goal`/swarm tasks survive Mob Defense interruptions (the goal used to be cancelled), and a retried goal no longer reuses the dead task of its previous run.
- Showcase course offset works on 1.16.1.

# TenorClef 0.23.3

Pairs with Ostinato v1.0.8.

- Elytra mace modes now work: the elytra is equipped from the hotbar by inventory swap, takeoff uses a wind-charge boost when there are no rockets, gliding starts with a real jump press, and the chestplate is swapped back after landing.
- All combat actions go through real mouse/keyboard inputs (from v1.0.7).

# TenorClef 0.23.2

Pairs with Ostinato v1.0.7.

- Target velocity is derived from per-tick position deltas (remote players report zero), so shield/deflect counters against mace dives now fire.
- Pearl strike throws with lead on the target; the wind-charge pop of the pearl is kept.
- No jump-crits while the target is diving.

# TenorClef 0.23.1

Every build runs on [Ostinato](https://github.com/vexrypt-rgb/Ostinato) (the Baritone fork); 1.21.11 and 26.3 pair with Ostinato v1.0.5.

- PvP: raises the shield between its own swings, and follows an axe shield-breach with a fast sword hit.
- PvP: the crossbow now loads properly and aims over arrow drop instead of firing into the ground; the bow aims the same way.
- Fight recorder: counts landed hits from the hurt flash when a server hides player health, and no longer logs a death or a vanished target as a win.

# TenorClef 0.23.0

Every build runs on [Ostinato](https://github.com/vexrypt-rgb/Ostinato) v1.0.3.

- Ostinato PvP (`#pvp`): sword, axe, shield, bow, crossbow, cobweb, potion, crystal, anchor and mace styles,
  multi-opponent retargeting and automatic fight recording.
- Freecam enemy list: middle-click a player in freecam to mark an enemy.
- 1.21.4 build updated to the new Ostinato jar; 1.21.11 and 26.3 builds pair with Ostinato v1.0.4.

# TenorClef 0.22.2

Every build runs on [Ostinato](https://github.com/vexrypt-rgb/Ostinato) (the Baritone fork), not upstream Baritone.
Fixes on top of 0.22.0. (0.22.1 was tagged with incomplete notes; use 0.22.2.)

## Downloads

| Minecraft | TenorClef jar | Ostinato |
|---|---|---|
| 1.21.4 | `tenorclef-mc1.21.4-v0.22.2.jar` | Ostinato v1.0.2 `ostinato-mc1.21.4-*.jar` |
| 1.16.1 | `tenorclef-mc1.16.1-v0.22.2.jar` | Ostinato v1.0.2 `ostinato-mc1.16.1-*.jar` |
| 1.21.11 (experimental) | `tenorclef-mc1.21.11-v0.22.2.jar` | Ostinato v1.0.2 `ostinato-mc1.21.11-*.jar` |
| 26.3 (experimental) | `tenorclef-mc26.3-v0.22.2.jar` | Ostinato v1.0.2 `ostinato-mc26.3-*.jar` (Java 25) |

Install Fabric Loader, Fabric API, the TenorClef jar and the matching Ostinato jar. Do not add a second Baritone jar.

## Fixes

- Dive: the bot sinks under a roof edge instead of jumping into it, and no longer freezes against it.
- Swimming out onto a shallow shore ledge climbs it instead of sinking.
- Chat logs a "swim stall" line when a swim movement is stuck, to make reports easier to diagnose.

# TenorClef 0.22.0

This release rolls up everything since 0.20.0 (the 0.21.0 tag was never published).

## Highlights

- Freecam: `#freecam` with a GUI toggle, a ghost of the bot showing its current task, and an opacity slider. Includes fixes for respawn and a ghost mixin crash.
- Showcase command and tab: parkour, swim, dive, boat, kinematic and physics demos, with a sealed pool corridor so the bot has to swim.
- Movement fixes from the bundled Ostinato jars: swim entry off shallow ledges, waterfall swimming, boat placement, robust jump templates, scissor underflow.
- Starts on quick-play worlds; 1.21.4 GUI and dropdown fixes.

## Experimental builds

- 1.21.11 and 26.3 compile and package from the same source, but have not been played in-game. Treat them as previews.

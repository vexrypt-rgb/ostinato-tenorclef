# Headless PvP training: Phase 0 audit and plan

Branch `feat/headless-pvp-training` (from `main` at `ac4bfa0`). Written 2026-11-30 22:50 MST. **Docs only, no code changed.**

## 0. How to read this

- **Source of every statement:** reading the code at `ac4bfa0` with `rg` and `sed`, from a Linux container. Paths are
  relative to `ostinato/src/` unless they start with `ostinato/` or `docs/`. Line numbers are at `ac4bfa0`.
- **Nothing was built, run or measured.** The MinecraftDev folder on the Windows machine was not attached (the machine
  offered only `System32` and `Documents`, and neither can be used from a cloud session). This container has no Gradle
  cache and the Minecraft Maven hosts answer 403, so `gradlew test` cannot run here either. `headless-bot-logs/` is not in
  the repo (it lives on the Windows machine), so no earlier log was read.
- Every number is tagged **[measured]** (from a doc in the repo, with its source), **[derived]** (arithmetic on measured
  numbers, shown), or **[estimate]** / **[hypothesis]** (mine, to be replaced by a measurement named in section 8).
- **Hard blocker for Phase 1 onward:** every commit must pass `gradlew test`, and that can only run on the Windows
  machine. Phase 1 starts when the folder is attached.

## 1. The brief's "already known" list, checked

| Claim | Verdict | Evidence |
|---|---|---|
| Tuner side has 0 client references | **Confirmed** for `CombatSpsa`, `CombatTuner`, `CombatFightTuner`, `PvpRecorder`, `CombatPolicy`, `PvpOpponent`, and also `CombatOutcome`, `CombatLag` | `rg -c 'net\.minecraft\.client\|Minecraft\b\|KeyMapping\|ctx\.minecraft\|IPlayerContext'` gives 0 on each |
| "`CombatOutcome` uses ctx twice" | **Misread.** `ctx` there is a `String` local, the context key (`CombatOutcome.java:296,419,432`), not an `IPlayerContext` | same grep: 0 hits |
| Client coupling is in four places | **Wrong, it is about 50 call sites in 14 files**, plus transitive ones outside `process/` (section 2) | `rg` counts: `keyUse` 24, `keyAttack` 3, `keyHotbarSlots` 1, `hitResult` 4, `gui.screen/setScreen` 14, `ClientPacketListener/PlayerInfo` 2, `Minecraft`-typed constructor 1 |
| `HeadlessBaritone.getPvpProcess()` is null; `HeadlessCombat` ~300 lines with no tuner, recorder or model | **Confirmed** (`HeadlessBaritone.java:376-377`; `HeadlessCombat.java` 303 lines). Worse: `HeadlessPlayerContext.minecraft()` returns null (`HeadlessPlayerContext.java:37`), so every one of the 28 key sites would throw NPE if `PvpProcess` ran headless today | read |
| `autotune.txt` and static tuner state are a concurrency hazard with 50 bots | **Partly.** Combat/tuner classes have **no mutable statics** (section 3). The file is per bot: `tunerFile = baritone.getDirectory().resolve("autotune.txt")` (`PvpProcess.java:651`) and the fleet gives each bot `configRoot/<username>` (`HeadlessFleetController.java:172`). So no write race by default, but (a) 50 independent learners each see 1/50 of the fights, (b) bots sharing a config dir would race on `autotune.txt.tmp` (`PvpProcess.java:564-570`), (c) the real hazards are elsewhere: `ControlInput` statics, the `SpectatePriors` singleton, `PvpRecorder`'s CWD-relative `pvplogs/` with second-resolution file names, and `new Random(7)` / name-only `OstinatoRandom` seeds (section 3) | read. `getDirectory()` for a headless host is **unverified**: no such host exists yet |
| No learned model exists; `ITrainingModel` is for PvE circuits | **Confirmed.** `TrainingModels.load` returns only `HeuristicModel` and throws `IllegalArgumentException` for any other id (`TrainingModels.java:24-32`). `ITrainingModel.decide(ITaskView)` returns a `TaskDecision` (PvE tasks). No ML library is in any `build.gradle`. `trainingModel`/`trainingModelFile` are settings (`Settings.java:2838,2841`) read only by the PvE circuit runner | read |
| v1.28.0: 0 flags from the headless bot on the movement course, not under combat | **Mostly.** `RELEASE_NOTES.md:110-114`: Grim 2.3.75, NCP Updated b286, LightAntiCheat+ 2.0.2 (PacketEvents 2.14.0) gave 0 flags on the full course, **which included a "melee" step**. That melee was `HeadlessCombat`, not `PvpProcess`, and no bot-vs-player fight is recorded. Spartan 4.0.9.0's gravity check flagging plain vanilla 26.3 is confirmed (`RELEASE_NOTES.md:113-114`). `HEADLESS_BOT_NOTES.md` section 26 says NCP's ladder model also rejects vanilla-legal moves "for the real client too" | read |

**Things the brief did not mention that change the work** (details in the sections named):

1. `HeadlessCombat` **snaps the view** (`HeadlessCombat.java:129-130` writes `setYRot/setXRot` directly). That bypasses the
   GCD quantisation and 32 deg/tick slew that `HeadlessLookBehavior` enforces, so it is already outside your hard rules.
   Any flag recorded under it is not evidence about the new path. (section 4)
2. The headless side has **no handler at all** for equipment, animate, hurt, damage-event, tab-list (player info) or
   team/scoreboard packets, and creates remote players named `player-<id>`. `#pvp <name>` could not match anyone, and the
   hurt flash, swing and shield state that `CombatLag`/`CombatOutcome`/`CombatShield` read would never be set. (section 5)
3. `dec=` is **an output label written by whichever module acted**, not a choice made by a selector, so "an
   `ICombatModel` that picks among the `dec=` tokens" has no place to plug in as stated. (section 7)
4. Autotune contexts are keyed by **kit, foe kind and lag band** (`CombatOutcome.context(kit, foePlayer, lag)`). Loopback
   bots sit in lag band 0; a client at a real ping reads a different context, so fleet-tuned numbers will not reach it
   unless it is in the same band. (section 6)
5. `CombatOutcome.Rules` and `CombatLag.Rules` say "PROVISIONAL, PENDING IN-GAME CALIBRATION ... not checked on a remote
   server" (`CombatOutcome.java:51-55`, `CombatLag.java:16-18`). Fleet fights on Paper are exactly that untested case.
6. Under `-Dostinato.seed`, `OstinatoRandom.create("pvp.spsa")` depends on the **name only**, so all 50 bots draw
   identical streams, and `PvpProcess.rng = new Random(7)` (`PvpProcess.java:76`) is the same for every bot always.

## 2. Client dependencies reachable from `PvpProcess`, with the headless replacement

`PvpProcess` extends `BaritoneProcessHelper` and takes the concrete `Baritone` (`PvpProcess.java:94`). It owns about 25
sub-modules (`CombatShield`, `CombatMace`, `CombatPearl`, ...). The audit covers all of them plus what they call.

| # | Dependency | Where | What it does on the client | Headless replacement |
|---|---|---|---|---|
| D1 | Key presses: `press(options.keyUse)` ×24, `keyAttack` ×3 (`CombatClick:47,61`, `CombatBombard:121`), hotbar key ×1 (`PvpProcess:910`) | 14 files (`CombatPearl` 5, `CombatBuckets` 4, `CombatWind` 3, ...) | `CombatAim.press` → static `ControlInput.press` → `KeyMapping.click`, handled by vanilla `handleKeybinds` | `ICombatInput.use()/attack()/hotbar()`. Headless implementation sends the vanilla packets (D5, D6) |
| D2 | **`ControlInput` itself** (not on the brief's list): ~12 static mutable fields, `Minecraft.getInstance()` everywhere, `beginTick()/flush()` gating (settle-two-ticks rule after a flick, `FLICK_DEG=10`, click queue ≤64, inventory pause) | `utils/player/ControlInput.java:25-35,117-118` | The controls-only mailbox | Move the pure decision logic (flick/settle gating, click queue, ownership) into an **instance** `ControlMailbox` with a small sink interface. Client keeps a static facade over one instance, so client behaviour is unchanged. Headless gets one instance per bot. Do not fork the rules |
| D3 | Held use key: `options.keyUse.setDown` (`PvpProcess:925`) and `options != null` (`:974`) | `PvpProcess` | Hold-to-eat/block/charge | `ICombatInput.holdUse(boolean)`, mapped to `HeadlessPlayerController.useHeldItem/releaseUseItem` (`:105,110`) |
| D4 | **Crosshair pick** `mc.hitResult` ×4 | `CombatClick:46,69`, `CombatMace:256`, `CombatExplosives:267` | Entity or block under the crosshair this tick; `clickOn` refuses to click unless the crosshair is on the entity | `ICombatInput.crosshairEntity()` / `crosshairBlock()`. Entity: the ray from the eye along the view already sent, `entityInteractionRange` long, must enter the target's box **at both its latest and previous position** (this is `HeadlessCombat.crosshairOn`, written after Grim Reach/Hitboxes flags). Block: `HeadlessPlayerContext.objectMouseOver()` already exists |
| D5 | Screens: `gui.screen()` ×~8, `setScreen` ×~6, `new InventoryScreen(me)` | `CombatInventory:552-584`, `CombatBombard:77`, `CombatBombardRod:73`, `PvpProcess:431,972` | Opens the inventory screen on one tick, clicks on a later one, closes it | `ICombatInput.openInventory()/closeInventory()/containerOpen()`; clicks via `HeadlessPlayerController.windowClick` (`:207`, exists). **Unverified:** which packets vanilla 26.3 sends on open and close of the player's own inventory. Must be read from the decompiled client, not assumed |
| D6 | Attack execution | via D1 | `Minecraft.startAttack` → `MultiPlayerGameMode.attack` → attack, swing, reset charge. Spear jab goes through `piercingAttack` (`AttackFeasibility.java:13` cites it) | Headless must reproduce the vanilla sequence. Known from `HeadlessCombat.flushAttack`: `ServerboundAttackPacket`, then `ServerboundPunchPacket`, then `resetAttackStrengthTicker`, **sent at the head of the next tick, before the move packet** (Grim PacketOrderB). **Unverified:** the piercing (spear) path and entity-interact (`useEntity`) packets |
| D7 | Latency: `ClientPacketListener`, `PlayerInfo.getLatency()` | `PvpProcess:453-458` | Server-reported ping for the lag band | `ICombatWorld.latencyMs(uuid)` from a new tab-list tracker (`ClientboundPlayerInfoUpdate/Remove`: **0 handlers today**) |
| D8 | Remote entities as real `LivingEntity` objects | everywhere (`target.getHealth/hurtTime/getUseItem/isBlocking/getMainHandItem/isSwinging/...`) | Client entity with synced data | `HeadlessEntityTracker` already builds real `Entity` objects but is missing most state (section 5) |
| D9 | Remote entity **interpolation** | `CombatTargeting.track` derives velocity from per-tick `position()` change | Client lerps remote players over 3 ticks | `HeadlessEntityTracker.Tracked.setPos` snaps. Remote players need ticking as the client's `RemotePlayer` does, or `tv()`, the crosshair and parity all differ. **Needs a decompile check of 26.3 `InterpolationHandler`** |
| D10 | `Baritone` concrete + `BaritoneProcessHelper` | `PvpProcess:94`, `BaritoneProcessHelper.java:25-31` | `getPlayerContext`, `getInputOverrideHandler`, `getLookBehavior` (+`human()`), `getGameEventHandler` (Bombard listener), `getPredictivePhysics`, `getGraceNote`, `getDirectory`, `Baritone.settings()` | All of these except `getDirectory` are on `IBaritone` (`IBaritone.java:128,175,183`) and `ILookBehavior.human()` has a default no-op (`ILookBehavior.java:34`). Seam: a `PvpHost` interface (or `IBaritone` + directory), and `PvpProcess` stops requiring the concrete class. `HeadlessBaritone` returns null for several of them today and must supply them (Bombard registers a listener in its constructor) |
| D11 | `PathingCommand` result | `onTick` returns `REQUEST_PAUSE` or a `SET_GOAL_AND_PATH` command (`approach.close`) | The client's `PathingControlManager` applies it | Headless has no control manager. A small driver in `HeadlessLiveDriver` must call `onTick` each tick, apply goal commands to `HeadlessPathingBehavior`, and treat pvp as a mode the way `combat.active()` is treated now (`HeadlessLiveDriver.java:158,202,449,456,522,541`) |
| D12 | Settings | `Baritone.settings()` → `BaritoneAPI.getSettings()` (`Baritone.java:524`) | Per-bot only if called inside a `BotContextScope` | OK: `HeadlessTickScheduler.tickOneBot` wraps each tick in the bot's scope. **But `PvpProcess`'s field initialisers run at construction**, so construct it inside the scope |
| D13 | Health estimate | `Hp.of` → `getPrimaryBaritone().getHealthEstimator()`; client `HealthEstimator` reads `Minecraft.getInstance()` (`HealthEstimator.java:155-200,694`) | Boss bars, scoreboard, damage maths | Headless gets the `IBaritone` default (synced values, `IBaritone.java:190`), so no exception on the hot path. **Parity difference:** client uses the estimator when `healthEstimator` is on. Parity runs must set it off, or the estimator is ported later |
| D14 | `CombatClick(Minecraft mc, ...)` constructor | `CombatClick:35`, `PvpProcess:691` | Holds a `Minecraft` | Takes `ICombatInput` instead |
| D15 | Entity scans | `ctx.world().getEntitiesOfClass(...)` in `CombatTargeting` (pick every tick, retarget every 5, others every tick) | Client level index | `HeadlessLevel` implements it by iterating `commonEntities()`, which **allocates a new list per call** (`HeadlessEntityTracker.java:142-149`). Fine at 2 players, a hot spot with many entities (section 8) |
| D16 | Lock-step parity tooling | `ParityTrace`, `Lockstep`, `tools/paritydiff.py`, `-Dostinato.seed` (`docs/ACS_TUNING.md`, "Parity") | Client-side only | Reused for the Phase 1 parity check. Lockstep needs the integrated server, so parity is run against it, not Paper |

**Already fine headless** (checked, no work): `PlayerSim`-based footing (`CombatFooting`), Scherzo, Bombard physics (no
client types in `scherzo/` or `bombard/` outside tests), `CombatTargeting`, `CombatPolicy`, `CombatOutcome`,
`PvpOpponent`, all tuners.

## 3. Static and shared mutable state

**Combat and tuner classes: none.** `rg` for non-primitive `static` fields in `process/Combat*.java` and `Pvp*.java`
finds only immutable constants (`SWORDS`, `AXES`, `SPEARS`, `BODY`, `BOOSTS`, `CARRIED`, `FUTILE`). All learner state is
instance state of one `PvpProcess`. The hazards are one layer out:

| # | State | Where | Hazard with N bots in one JVM | Disposition |
|---|---|---|---|---|
| S1 | `ControlInput`: `slot, attack, use, attackPulse, usePulse, drop, ownedAttack, ownedUse, inventoryPause, openedInventory, attackEntity, useEntity, attackBlock, useBlock, owner, clicks, settledTicks, vanillaTicks, vanillaKeys` | `ControlInput.java:25-35,117-118` | Every bot would share one mailbox; `Minecraft.getInstance()` is null headless | **Per bot** (D2): `ControlMailbox` instance in `BotContext` attachment. Client keeps the static facade |
| S2 | `SpectatePriors` singleton, plain `HashMap`s, global `ownKit` | `spectate/SpectatePriors.java:23-26,39-43`; written at `PvpProcess.java:245-246` when `spectateLearn` is on | Bots with different kits overwrite one `ownKit`; unsynchronised maps | Keep `spectateLearn` off in the fleet (it is a per-bot setting). Add a test that fails if a fleet bot has it on. Per-bot or fleet-service later if wanted |
| S3 | `OstinatoRandom.SEED` + name-only streams | `OstinatoRandom.java:29,39,48` | Under `-Dostinato.seed`, every bot's `create("pvp.spsa")` and `create("pvp.fights")` are identical | Fleet creates its randomness from `(seed, botId, name)`. Client path unchanged |
| S4 | `PvpProcess.rng = new Random(7)` | `PvpProcess.java:76` | Per instance, so no sharing, but every bot has the same aim-wander stream | Headless seeds from `botId`; client keeps 7 (client must behave exactly as before) |
| S5 | `PvpRecorder` writes under CWD-relative `pvplogs/`, file `fight-yyyyMMdd-HHmmss-<target>.log.gz`, opened with truncate | `PvpRecorder.java:62,76-77` | Two bots fighting the same target name in the same second write one file; the second silently truncates the first. Also `System.out.println` per fight | Per-bot directory and a name with botId + fight id. Format unchanged so `pvpsummary.py` reads it. **This is a real corruption path** |
| S6 | `autotune.txt` per bot | `PvpProcess.java:651`, `remember()` `:558-578` | See section 1 | Replaced in fleet mode by the fleet service (section 6). Client path keeps its file |
| S7 | `GearReader` lazy statics (`particles`, `particlesTried`, `PATHS`, `EFFECT_BY_COLOR`) | `spectate/GearReader.java:41-44` | Non-thread-safe lazy init; only touched when `spectateKitDetect` is on | Same as S2 |
| S8 | `ParityTrace.frames` | `utils/ParityTrace.java:54` | Diagnostic counter only | Leave; trace stays off in the fleet |
| S9 | `CombatBombard`: `baritone.getPredictivePhysics().warmUp()` "once per JVM (background)" | `CombatBombard.java:53` | JVM-wide warm-up | Read `PredictivePhysics` warm-up for thread-safety when Bombard is allowed headless; Bombard is off by default |
| S10 | System-property constants: `ostinato.humanize, footing (ON by default), pushFoe, pvp.hopJumpDelay, raiseIsBlock, dodge, kinematic, policy.*, axeGap, hiddenShield, spsa.* (c0, a, margin, batch, delta, alpha, beta, maxConfirm), biteCut, vexbench, record, seed` | `CombatAim:20`, `CombatFooting:26,170`, `CombatMelee:64,117`, `CombatMovement:20`, `CombatPolicy:384`, `CombatShield:167,184`, `CombatSpsa:60`, `CombatSurvival:42`, `PvpProcess:213`, `PvpRecorder:33` | Read-only but **JVM-global**: one value for all bots, so a per-bot A/B by property is impossible | Fine for fleet constants. Anything the fleet needs to vary per bot (A/B arms) must go through the per-bot policy values, not properties |
| S11 | `Baritone.settings()` | `Baritone.java:524` | Per bot only inside a `BotContextScope` | OK (D12) |

**New state this plan adds**, and its class (each gets a `BotContextIsolationTest`-style test):

| New state | Class |
|---|---|
| `ControlMailbox`, remote-entity mirror, tab-list tracker, per-bot `PvpProcess`, recorder | **per bot** (in `BotContext` attachment) |
| `FleetSpsa`, `FleetCoordinate` (per kit/context), promoted-history writer, opponent pool, `HeadlessArena` | **fleet service**, thread-safe, one lock per context, a single writer thread for files |
| Dataset exporter, model registry | fleet service, read-only models are immutable and shared |

## 4. What `HeadlessCombat` does that `PvpProcess` does not (nothing may be lost)

| `HeadlessCombat` behaviour | Where | In `PvpProcess`? | Plan |
|---|---|---|---|
| Attack = `ServerboundAttackPacket` + `ServerboundPunchPacket` + `resetAttackStrengthTicker`, flushed at the **head of the next tick** | `flushAttack` `:160` | No (the client does it) | Becomes `ICombatInput.attack()` headless. Keep order exactly. Grim PacketOrderB history is in the comment |
| Crosshair gate: ray from eye through the already-sent view, `entityInteractionRange` long, in the box at the latest **and** previous position | `crosshairOn` `:181` | No (client pick) | `ICombatInput.crosshairEntity()` (D4) |
| Aim point = midpoint of last two eye positions (`Tracked.aimPoint`) | `HeadlessEntityTracker.java:110` | No | Becomes the aim-point source when the entity is a headless mirror; parity test must show the client's interpolated aim and this agree, or the difference is recorded |
| Real charge gate `getAttackStrengthScale(0) >= 1.0` | `tick` `:99` | Different: `PvpProcess` uses tuned charges (e.g. `melee.duelCharge` 0.90 in `docs/ACS_TUNING.md`) | Nothing to port: it is the real charge in both, only the threshold differs. The rule "real attack-strength charge" stays satisfied |
| Hunger eating when food ≤ 16 and no target in reach | `maybeEat` `:212` | **Unverified**: `survival.tend` covers apples/potions; whether it eats for hunger is not read yet | Check `CombatSurvival` before retiring; add if missing, behind the same trigger |
| Weapon pick by score table (netherite sword 200 ... wooden axe 100, trident 155, mace 154) | `selectBestWeapon` `:241` | Superset in `CombatInventory.best(SWORDS/AXES)`, spear and mace modules | Nothing to port |
| Hunt range 48, nearest by type filter, "waiting for target" status | `HUNT_RANGE` `:35` | `CHASE = 48` (`PvpProcess:65`), filter predicate | Nothing to port |
| 120 s timeout (`MAX_TICKS = 2400`) | `:34,110` | No (`CombatOutcome.Rules.LONGEST = 6000` cuts the record only) | Becomes an arena-level fight timeout |
| Approach by `GoalGetToBlock` with a 20-tick cooldown | `maybeApproach` `:194` | `approach.close` returns a `PathingCommand` | Driver (D11) |
| **Snap rotation** `player.setYRot/setXRot` | `:129-130` | No: `CombatAim.aim` → `LookBehavior.updateTarget`, GCD-stepped, 32 deg/tick | `HeadlessLookBehavior` already does the same quantisation (`VanillaRotationMath`). **`HeadlessCombat` is the non-compliant one.** Retiring it removes a rule violation, so the fallback setting (if kept) must be labelled as such and never used in anticheat runs |
| Status/hit counters for the control server | `HeadlessLiveDriver.java:1038-1049` | `PvpProcess.stats()` / `getStats()` | Map onto the same `status` JSON fields |

## 5. What the headless entity mirror lacks (and what reads it)

Headless handles only add/remove/move/teleport/position-sync/motion/entity-data/death-event/take-item
(`HeadlessEntityTracker.handle`, `:198` onward). Zero files under `headless/` mention any of the following:

| Missing packet | Fields it feeds | Read by |
|---|---|---|
| `ClientboundPlayerInfoUpdate/Remove` | real name (remote players are now named `player-<id>`, `:164`), latency, game mode | `attackPlayer(name)` (`PvpProcess:117`), `lagBand` (D7), recorder target name, team lookup |
| `ClientboundSetEquipment` | armour, main hand, offhand | `kit()`, `getMainHandItem`, `getUseItem`/`isBlocking` (synced use flag needs the held stack), `shield.*` |
| `ClientboundAnimate` | swing | `isSwinging()`, `shield.targetSwingTick`, `swingGap` |
| `ClientboundHurtAnimation` / `DamageEvent` / entity event 2 | `hurtTime`, `hurtDuration` | `CombatLag`, `CombatOutcome` (flash = hit), recorder `X` events, `click.settle` |
| `ClientboundSetPlayerTeam`, `SetScore`, `SetObjective` | scoreboard teams | team awareness (Phase 2) |
| Ticking of remote entities | `hurtTime` decay, `swingTime`, use-item ticks, interpolation | all of the above |

Health is carried by `SetEntityData` and is handled. Whether Paper syncs other players' health is the open point
`CombatOutcome` already guards with its `unsynced` flag.

## 6. Fleet autotune

### 6.1 What the learner is today (read from `CombatSpsa`, `CombatTuner`, `CombatFightTuner`)

- Context = kit, foe kind, lag band. Per context, SPSA keeps `phi` (point in steps), `trusted`, `candidate`, and **one
  in-flight pair** (`done`, `armFirst`, `firstValue`). A pair is two sequential fights; the second `value()` call returns
  the other arm. This is single-writer by construction and cannot be shared as is.
- Constants **[measured in code]**: `BATCH = 150` pairs between confirmations, `MIN_CONFIRM = 20`, `MAX_CONFIRM = 500`,
  `DELTA = 0.08`, `ALPHA_ERR = 0.10`, `BETA_ERR = 0.20`, so the GSPRT bounds are `ln(0.8/0.1) = +2.079` (keep) and
  `ln(0.2/0.9) = -1.504` (drop). Fight value: win 1, death 0, else 0.5, plus `0.1 × score` (score clipped to ±1).
- Coordinate mode (`CombatTuner` + `CombatFightTuner`): one number on trial at a time; `CombatTuner` changes the number
  **between windows inside a fight**, `CombatFightTuner` between fights.
- Measured client throughput: 400 rounds in 3 h 34 min = about 112 rounds/h, 89% of wall time in rounds
  (`docs/ACS_TUNING.md:31`). So a round is 3600/112 = 32.1 s, of which 28.6 s fight and 3.5 s overhead **[derived]**.
- Measured client SPSA outcomes (`docs/ACS_TUNING.md`, 2026-10-18): c0=1/a=0.5, 277/300 won, one candidate dropped at
  21 pairs; c0=3/a=2, 243/284 won, one candidate dropped at 25 pairs; "on this pool the hand-tuned defaults are at the
  ceiling". Coordinate mode, 2026-10-12: 10 verdicts, **all drops, no keeps**.

### 6.2 The proposal, argued against

The proposal: one fleet `CombatSpsa` per kit; self-play pairs fight theta+ against theta- (Fishtest pattern); gradient
from completed pairs; existing SPRT promotes on fresh paired fights. **It is mostly right. Four changes:**

1. **Head-to-head only works for mirror kits.** If both sides have the same kit they share a context, so one fight puts
   `+` against `-` and yields both arms' value (value(+) + value(−) = 1 exactly: win/death/other are antisymmetric and the
   score margin cancels). For different kits the two sides tune different contexts, so one fight can only test one
   side's `+` or `-` against the other side's trusted setting. That is the existing two-fight pair. Both cases are
   needed; the arena (Phase 2) must say which one a fight is.
2. **The existing `DELTA = 0.08` is not calibrated for head-to-head.** Today `d = y(+) − y(−)` from two independent
   fights against a neutral foe. Head-to-head gives `d = 2y − 1`, which has twice the scale and about twice the
   variance (1.0 against 0.5 at p = 0.5) **[derived]**. Reusing 0.08 silently tests for a smaller effect than intended.
   Under a Bradley-Terry assumption (win probability against a neutral foe moves with H2H edge at the same slope) one
   H2H fight carries about 4× the information of one fight of an independent pair **[estimate, assumption stated; to be
   checked in simulation before it is relied on]**. First Phase 3 task: re-run the `CombatSpsaTest` race harness with an
   H2H simulator and re-size `DELTA` for it.
3. **Self-play overfits, and an H2H SPRT cannot see it.** Candidate beats trusted, loses to the baseline (an
   intransitive cycle, or a setting that only exploits a copy of itself). So the confirm step gets a **guard**: promote
   only if the H2H test crosses the upper bound **and** the candidate is not worse than the frozen baseline by more than a
   margin over its own fights against the baseline (the same idea as `CombatTuner.Rules.KEEP_GUARD`). The fleet keeps a
   fixed share of pads on: trusted vs frozen baseline, trusted vs each earlier promotion. Win rate against each is
   reported, not only against the current candidate.
4. **Coordinate mode should not run mirror-vs-mirror.** In a mirror fight A's `dealt` equals B's `taken`, so the two
   sides' windows are not independent samples, and both sides would be reading the same trial arm. Coordinate mode
   runs **against fixed opponents** (frozen baseline, earlier promotions).

**Risk to a "DONE" item.** "Fleet SPSA has promoted at least one setting with SPRT evidence, and its gain holds against
the frozen baseline" may not be achievable: the repo's own measurements say the defaults sit at the ceiling against
Carpet PvP, and the made-up-fight simulation reaches only +1 to +5 points of win chance after 1,000 to 8,000 fights even
when a hill exists (`docs/ACS_TUNING.md` table). With `ALPHA_ERR = 0.10`, about one null test in ten **promotes by
chance**, so "at least one promotion" can happen without any real gain. The meaningful gate is the separate validation
run (trusted vs frozen baseline, its own SPRT, fresh fights). I will report a null result as a null result.

### 6.3 Design (what Phase 3 builds)

- `FleetSpsa` (one per context): `lease(ctx) → Ticket{pairId, side, int[] values}` and `report(ticket, FightResult)`,
  under a per-context lock (calls are tens per second, not per tick). `value()` on the tick path reads a ticket the bot
  already holds, so there is no lock on the hot path.
- Gradient from completed pairs only; `k` counts completed pairs. In-flight pairs per context are capped so staleness is
  bounded (cap = pads assigned to that context; default ≤ `BATCH/6`). Re-sized and simulated before use.
- `unsynced`/`mixed` fights are re-queued under the same ticket, as now.
- Persistence: write the existing `autotune.txt` lines (`spsa 1`, `sctx=... sk=name:base:trusted:phi:candidate`) by
  atomic replace so a client reads it unchanged, **plus** an append-only `autotune-history.jsonl` with every promotion,
  its pairs, mean, LLR, bounds, guard result and the baseline win rate. `load` rejects a context whose baseline differs
  from the current policy (`CombatSpsa.java:408`), so a later baseline change invalidates old files silently. The
  history file records the baseline values for that reason.
- **Lag band:** fleet contexts are lag band 0 unless the measure says otherwise. Fleet-tuned numbers apply to a client
  only in the same band. Whether the fleet should also tune under injected delay is a decision for you, not one I make
  by default (it would be done at the network layer, not in the client).

### 6.4 Throughput maths

`fights/h = pads × 3600 / (T_fight + T_reset)`, pads = bots/2 for 1v1. Client: `T_fight = 28.6 s`, `T_reset = 3.5 s`
**[derived from measured]**. Headless inputs: `T_fight` 29 s (as the client) to 60 s (self-play fights may run
longer, **unknown**), `T_reset` 5 s **[estimate]**. The server runs real time at 20 TPS, so a fight cannot be sped up;
only parallelism helps.

| bots | pads | fights/h at 29 s | at 60 s | vs client 112/h |
|---:|---:|---:|---:|---|
| 10 | 5 | 529 | 277 | 2.5× to 4.7× |
| 50 | 25 | 2,647 | 1,385 | 12× to 24× |
| 100 | 50 | 5,294 | 2,769 | 25× to 47× |

These are **upper bounds**: they assume the server holds 19.5 TPS, the bot pool does not overrun, and no fight is
discarded. They do not include discards (`unsynced`/`mixed`) or fixed-opponent pads, which spend pads without producing
SPSA pairs.

Fights to the first verdict for one context **[derived; σ² values are assumed, binary outcomes at p = 0.5, and the real
σ² comes out of the first 100 pairs]**. The test's expected LLR drift is `δ²/(2σ²)` per pair, `δ = 0.08` today. The tune
phase is `BATCH = 150` pairs, then the confirm phase runs until a bound is crossed, at most 500 pairs.

| case | σ² | pairs in the 150 tune phase | confirm pairs to reach −1.504 / +2.079 | fights in total |
|---|---:|---:|---|---:|
| clear loser (verdict decided by the data, not the drift; 2026-10-18 ended at 21 and 25 pairs) | n/a | 150 | 21 to 25 | client 342 to 350; fleet H2H **171 to 175** |
| client, marginal or null candidate (2 fights a pair) | 0.5 | 150 | 235 / 325 | **770 to 950** |
| fleet H2H, `DELTA` left at 0.08 (1 fight a pair) | 1.0 | 150 | 470 / 650 (capped at 500) | **620 to 650** |
| fleet H2H, `DELTA` re-sized to 0.16 so it means the same effect (6.2.2) | 1.0 | 150 | 117 / 162 | **267 to 312** |

Time at 112/h (client) and at 50 bots, one kit **[derived]**:

| | client | fleet, 29 s fights (2,647/h) | fleet, 60 s fights (1,385/h) |
|---|---:|---:|---:|
| clear loser | 3.1 h | 3.9 min | 7.4 min |
| marginal, `DELTA` unchanged | 6.9 to 8.5 h | 14 to 14.7 min | 27 to 28 min |
| marginal, `DELTA` re-sized | n/a | 6.1 to 7.1 min | 11.6 to 13.5 min |

With the 9 kits of `docs/ACS_TUNING.md` sharing the pads equally, multiply the fleet columns by 9 (for example 14 min
becomes about 2.1 h). Re-sizing `DELTA` plus one-fight pairs is worth about 3× over the client in total fights
(770 to 950 down to 267 to 312): 2× from the shorter tune phase and 4× per fight in the confirm phase, which is the
Bradley-Terry assumption of 6.2.2 and so is only as good as that assumption.

## 7. The "AI model"

### 7.1 State

Confirmed in section 1. There is no PvP model, no ML dependency, and no `ICombatModel`.

### 7.2 Where a model can plug in: `dec=` is a label, not a choice

`PvpProcess.onTick` is a priority chain (`PvpProcess.java:322-426`): `survival.keepTotem → potions.heal → buckets.water →
survival.tend → flee → potions.boost → mending → shield.* → buckets.lava → bombard → explosives → special() →
approach.close → spears.jab → melee.prepare → melee.exchange`. Each module tests its own condition, **acts (presses
keys) and returns a `PathingCommand` in one call**, and names the token (`decide("pot")`). There are 46 distinct
tokens (`swap` 47 call sites, `pearl` 16, `mace` 9, `hit` 6, ...). So a token cannot be selected before the module acts.

Options, with what each can and cannot do:

| Seam | What the model decides | Bit-identical when off | Limit |
|---|---|---|---|
| **A. Veto gate** `ICombatModel.allow(stage, view)` called before each chain stage | suppress a module's action this tick; the chain falls through | Yes (null model = no call) | cannot add an action the heuristic would not have taken |
| **B. Setting head** `ICombatModel.setting(ctx, view)` returns values for the existing `Tuned` numbers (27 of them) | per-fight or per-window values, inside the hard bounds already enforced by `Tuned` | Yes | already-bounded and safe; same space the autotune searches |
| C. Replace sub-decisions inside `melee.exchange`/`movement` (strafe, jump, hit timing) | continuous controls | No, needs per-module hooks | largest effect on fight quality, most intrusive |

Recommendation: **A and B first**; C only if the dataset shows where the heuristic loses. The brief asked for a model
that "only picks among the existing `dec=` tokens"; A is the closest honest form of that. I would like your OK on
changing it from "pick a token" to "allow or veto a stage, plus a setting vector".

### 7.3 What to expect

Behaviour cloning from the *winning fights of the heuristic playing itself* learns the heuristic. It cannot be
expected to beat it; at best it matches it, and filtering to winners is a weak form of policy improvement. To get
improvement the data needs variation and a reward: an exploration mode that vetoes a stage with a small probability
(logged as exploratory, never used for evaluation), then advantage-weighted regression. **The first trained model should
be expected to land near parity with the heuristic.** That is still a valid, reported result.

### 7.4 Inference and training

- **Pure-Java MLP, not ONNX Runtime.** The model for A/B is tens of thousands of weights; inference is microseconds on
  the tick thread. ONNX Runtime adds tens of MB of native libraries per OS, JNI threading and a loader risk inside a
  100-bot JVM, for no benefit at this size. Trained offline in Python under `tools/train/`, exported to a small binary
  with a version and the feature-schema hash. Tell me if ONNX is a requirement.
- **Dataset** from `PvpRecorder` v2 logs (per-tick me/target position, velocity, view, hp, abs, ground, held item,
  flags, `cd`, `dec`, `state` string, events A/X/D/H). The log has **no** kit, format, parameter set, seed, fight id,
  bot id or anticheat result, so a sidecar `manifest.json` per fight is written by the arena (section S5 makes file names
  unique first). Fights with an anticheat flag in their window, `unsynced`, `mixed`, or an exploratory tick are dropped
  from the training split.
- **Holdout:** whole kits and whole opponent versions never trained on. Candidate kits from the 9 in
  `docs/ACS_TUNING.md`; crystal and anchor kits win 0.3% and 3.7% against VexBot ("a missing skill") and make poor
  holdouts.
- **Evaluation:** in the arena against the heuristic with the same SPRT, plus the holdout.

## 8. Resource budget and how it will be measured

**Measured so far** (`HEADLESS_PLAN.md:103-196` at the repo root, **pathing bots, 35 s runs, not fighting bots**):

| | 1 bot | 50 bots | marginal |
|---|---:|---:|---:|
| RSS | 343.72 MB | 635.85 MB | 5.96 MB/bot |
| G1 heap committed / used | 160 / 124.7 MB | 410 / 301.7 MB | 5.1 / 3.6 MB/bot |
| scheduler `avgTickWorkMs` (whole fleet tick, 4 worker threads, barrier) | | 2.081 ms | |
| scheduler `maxDriftMs` / overruns / errors | | 50.457 ms / 7 / 0 (694 ticks) | |
| G1 | | 36 pauses, 0 full GC, max 26.8 ms | |

`avgTickWorkMs` is the wall time of **all bots** per scheduler tick (`HeadlessTickScheduler.java:141-148`: `runSingleTick()` fans out to the workers and waits on a latch), not per bot.
The 4-thread default gives 4 × 50 ms = 200 ms of bot CPU per tick.

**Expected for fighting bots [estimate, not measured]:**

| bots | RSS (344 MB + (n−1) × 8..12 MB) | bot CPU per tick (hypothesis 0.3 to 1.5 ms/bot-tick) | share of 200 ms pool |
|---:|---|---|---|
| 10 | 0.42 to 0.45 GB | 3 to 15 ms | 2% to 8% |
| 50 | 0.74 to 0.93 GB | 15 to 75 ms | 8% to 38% |
| 100 | 1.14 to 1.53 GB | 30 to 150 ms | 15% to 75% |

The 8 to 12 MB per fighting bot is the measured 6 MB plus guesses for the `PvpProcess` graph, a `GZIPOutputStream`
deflater (native), remote-entity objects and a larger chunk set. The 0.3 to 1.5 ms is a guess based on what runs per
tick: three entity scans, `CombatFooting` (`PlayerSim` rollouts, on by default), Scherzo, recorder. **I do not know
the Windows machine's core count**, and the Paper server will compete for the same cores unless it runs elsewhere.
Default max heap is 2 GB (`HEADLESS_PLAN.md:169`).

**Server side** is unknown: Paper 26.3 with 50 to 100 players and up to three anticheats; per-player anticheat cost is
the likely limit, not bot CPU. Pads are spaced beyond player entity-tracking range and the bot chunk radius (6 chunks,
`-Dostinato.headless.chunkRadiusCap=6`) so fights do not see each other: that is about 128 blocks or more, 50 pads in
roughly a 1 km² grid.

**How each will be measured** (all logged under `headless-bot-logs/pvp/<phase>/`, command line saved next to each log):

- **Bot JVM:** `jcmd <pid> GC.heap_info`, `jcmd <pid> VM.native_memory summary` (NMT on, as `HEADLESS_PLAN.md` did),
  OS working set / private bytes from `Get-Process`, `-Xlog:gc*` for pauses, JFR (`jcmd <pid> JFR.start`) for the CPU
  profile at 10, 50, 100 bots.
- **Scheduler:** `avg/maxDriftMs`, `overrunCount`, `errorCount`, `tpsX10` (existing counters) **plus a new per-bot
  tick-time histogram** (p50/p95/p99), because the average hides a bot that overruns.
- **Server:** Paper `/tps`, `/mspt`, JFR on the server JVM, TPS sampled every second into the run log.
- **Protocol per measurement:** discard the first 3 minutes (JIT, as the 35 s numbers were warm-up-skewed), 15 minutes
  steady state, 3 repeats, report p50/p95/p99 and the worst, never only a mean.
- **Limit finding:** raise bots 10 → 25 → 50 → 75 → 100 → 150 until TPS < 19.5, drift leaves the daf0e65 range
  (max 0.75 to 4 ms at 5 bots, 50 ms at 50 idle bots), or heap grows past 80% of max. Report which limit trips first.

## 9. Plan by phase (changes from the brief in bold)

**Phase 1.** Commits, each green on `gradlew test` and each leaving the client path unchanged:
1. `ControlMailbox` (instance) behind the existing static `ControlInput` facade; tests that the client facade produces the
   same outputs as before for recorded call sequences.
2. `ICombatInput` / `ICombatWorld` + client implementations; `PvpProcess` and `CombatClick` take them; `PvpHost` seam for D10. Bit-identical decision traces on the client via `ParityTrace` before and after (`-Dostinato.seed`, lockstep).
3. Headless mirror: tab list, equipment, animate, hurt/damage, teams, remote-entity ticking and interpolation (section 5), each with a packet-level unit test.
4. Headless `ICombatInput`; `HeadlessBaritone.getPvpProcess()` returns the real process; driver for D11; `#pvp <name>` and a recording `PvpRecorder` (per-bot, unique names, same format).
5. Parity run: same kit and seed, client (lockstep, integrated server) vs headless against one opponent. Compare `dec=` tokens, click ticks and damage per window with `paritydiff.py`; every difference listed with cause. **Headless cannot use lockstep against Paper**, so the headless side runs against the integrated server for parity and against Paper afterwards.
6. `HeadlessCombat` kept as a labelled fallback behind a setting until parity holds; excluded from anticheat evidence.

**Phase 2.** As briefed. **Added:** pad spacing derived from the measured tracking range, a fight timeout (120 s, from `HeadlessCombat`), `GET /arena` + `POST /arena/start|stop` on `HeadlessControlServer` (existing routes at `HeadlessControlServer.java:125-165`). Team play: scoreboard teams from the new packets, friendly-fire exclusion and focus fire in `CombatTargeting` (`pick`/`retarget` have no team notion today), with tests.

**Phase 3.** As section 6.

**Phase 4.** As section 7, with the seam changed to A + B.

**Phase 5.** As briefed. Notes: bot-only vs vanilla needs a **real visible client on the same scenario**, which means the Windows machine and `parity/runs` kit again (`HEADLESS_BOT_NOTES.md` §25: a hidden client is not a faithful reference, it loads about 29 s late). Fleet bots must send `PlayerLoaded` early and not fight before it (§25). LightAntiCheat 1.2.9.5 with ProtocolLib threw "Internal server error" kicks on real-client runs too (§25; the v1.28.0 results used LightAntiCheat+ 2.0.2 with PacketEvents), so a LAC kick on a bot needs the same-version real-client comparison before it counts.

## 10. Decisions I need, and defaults if you say nothing

| # | Question | Default |
|---|---|---|
| 1 | Attach the MinecraftDev folder (blocker for every build, test and run) | none: Phase 1 does not start without it |
| 2 | Windows machine: CPU model/cores, RAM, and is the Paper server on the same machine? | measure and report; needed to size the 50/100-bot runs |
| 3 | Change the model seam from "pick a `dec=` token" to veto gate + setting head (7.2) | proceed with A + B |
| 4 | Pure-Java MLP instead of ONNX Runtime (7.4) | MLP |
| 5 | Coordinate mode against fixed opponents, not mirror (6.2.4) | fixed opponents |
| 6 | Accept that "promoted + gain holds vs baseline" may come out null (6.2) | report the null |
| 7 | Tune only lag band 0, or also under injected network delay (6.3) | band 0 only |
| 8 | Keep `HeadlessCombat` as a fallback setting, or delete after parity | keep, labelled non-compliant |

## 11. Not verified (so nothing here is taken as fact)

- Whether `HeadlessBaritone`'s `getDirectory()`-equivalent gives a per-bot directory (no headless `Baritone` exists).
- Packets vanilla 26.3 sends for inventory open/close, spear piercing attack, and entity interact (D5, D6).
- 26.3 `InterpolationHandler` details for remote players (D9).
- Whether `CombatSurvival` eats for hunger (section 4).
- Thread-safety of `SpectatePriors`' maps and `PredictivePhysics.warmUp()` (S2, S9); both are avoided by leaving their
  settings off, not by a proof.
- Any number marked [estimate] or [hypothesis].

## 12. Phase 1 log (started 2026-12-01 05:50 MST): what was built, what differed from the plan, what is still unverified

Evidence: `headless-bot-logs/pvp/phase0/baseline-gradlew-test.log` (2494 tests green before any change),
`headless-bot-logs/pvp/phase1/*.log` (each commit's full run).

### 12.1 Commits so far (every one a full green `gradlew test`)

| commit | what | tests |
|---|---|---|
| `458cdd7` | `ICombatInput` / `ICombatWorld` seams; PvP modules touch no client type; `CombatClientSeamTest` guards it | 2495 |
| `d51cb7e` | headless fight mirror (tab list, teams, remote entities, per-bot recorder) | 2503 |
| `c2a7a6d` | `#pvp` on a headless bot: `PvpProcess` host seam, headless input, self mirror, fall distance | see log |
| `72bc44d` | PlayerSim vs vanilla differential test; effects reach the headless sim; vanilla chunk views (water) | 2535 |
| next | predictive physics engine on headless bots; engine fixes found by its vanilla diff | see 12.6 |

### 12.2 Where the code differs from section 9

1. **No `ControlMailbox` extraction.** The plan proposed moving `ControlInput`'s logic into an instance class. The seam went in one
   level up instead: `ICombatInput` is what the modules call; the client implementation delegates to the same `ControlInput` /
   `KeyMapping` calls as before (so the client path cannot change), and the headless implementation (`HeadlessCombatInput`) is its own
   small class. The rules that matter for entity fights (pick at tick start, act before the movement packet, one-tick use delay) are
   reproduced there and tested; the block-placing gates in `ControlInput.flush` are not needed for a fight.
2. **`PvpProcess` no longer extends `BaritoneProcessHelper`.** That base takes the concrete client `Baritone` and implements `Helper`,
   which holds `static Minecraft mc = Minecraft.getInstance()`, a client singleton no headless JVM should touch. A new
   `HostedProcess` base takes `IBaritone`. The guard test bans the old base from the PvP modules.
3. **Bombard/Scherzo helpers tolerate a host without the physics engine, Grace Note or an event bus.** Without that,
   `CombatBombard.tick` threw on every PvP tick. Since 12.6 the headless host has the physics engine, so the TNT layer runs
   headless too; the null guards stay for hosts without one.
4. **The headless body had to be taught things the plan did not list:** the bot's own effects, item cooldowns, absorption, hurt flash
   and `tickCount` (it "is never ticked"), and `fallDistance`. Without the last one the crit chain never fired (the process jumped
   and never swung: `CombatMelee` crits only when `fallDistance > 0`). A trace of 40 ticks showed it. With it: 10 attacks in 80 ticks, all crits.
5. **Vanilla `Player.tick()` ticks the attack-strength charge itself and rescales the velocity.** `HeadlessSelfMirror.tick` therefore
   restores the sim-owned state (velocity, flags, pose, rotation, position) and the live driver stops calling its own
   `tickAttackStrength()` while a fight runs. Both are pinned by `HeadlessSelfMirrorTest`; calling both would have filled the
   charge twice as fast, which breaks the "real attack-strength charge" rule.
6. **Remote players interpolate only when the level answers `isClientSide() == true`**, and `HeadlessLevel` is built with `false`.
   Packet handling and entity ticks in mirror mode run inside `HeadlessLevel.asClient(...)`. Mirror mode is off by default, so
   pathing and mining bots are unchanged.

### 12.3 What a first end-to-end run shows (unit-level, `HeadlessPvpTest`; not yet a live server)

`pvp Foe` on a bot with a diamond sword against a stationary mirrored player 2.2 blocks away, 80 ticks: 10 attacks, all crits, 0 faults;
each Attack followed by a Punch and sent before that tick's movement packet; every rotation step on the 0.5-sensitivity mouse grid and
under the 32 degree cap; charge 1.00 before each swing, 0.00 after. This proves the plumbing. It does **not** prove parity with the client
bot or anticheat cleanliness; those need the live runs in sections 9 (Phase 1 step 5) and Phase 5.

### 12.4 Vanilla fidelity, checked against the decompiled 26.3 client (added after reading it)

The 26.3 client is unobfuscated, so the headless input and mirror were checked against its actual code
(`Minecraft.startAttack / startUseItem / handleKeybinds / tick / pick`, `MultiPlayerGameMode`, `LocalPlayer.raycastHitResult`,
`ClientPacketListener`'s handlers, `RemotePlayer`, `Entity.commonTick`, `ClientLevel.tickNonPassenger`). The decompiled text was
read from the build's own jar into a scratch directory and is not part of the repository. What that found, all now fixed and
pinned by tests (`HeadlessCombatInputTest`, `HeadlessMirrorTest`, `HeadlessSelfMirrorTest`):

| # | What I had | What vanilla does | Fix |
|---|---|---|---|
| 1 | spear attack refused (packet unknown) | `piercingAttack` sends `PlayerAction STAB` (no sequence), then a local swing, and **no Attack and no Punch** | implemented |
| 2 | no Interact when the use key is pressed on a player | `startUseItem` per hand: `Interact(id, hand, hitLocation - entityPos, sneaking)` first, then UseItem; the empty hand still sends Interact | implemented; the sequence for a stick in the main hand is Interact(main), UseItem(main), Interact(off) |
| 3 | no miss lockout | a miss sets `missTime = 10`; `startAttack` is refused until it runs down | implemented |
| 4 | a block under the crosshair was ignored | `startAttack` starts digging it | implemented via the controller's `clickBlock` |
| 5 | no local swing on attack/use | `player.swing(hand, animation, false)` after the attack or a predicted success | implemented |
| 6 | `RELEASE_USE_ITEM` and `DROP_ITEM` went out with a consumed sequence number (existing controller code) | both use the three-argument constructor: sequence 0, none consumed, and the carried slot is synced first | fixed in `HeadlessPlayerController` (also fixes the non-combat eating and drop flows) |
| 7 | `SetCarriedItem` sent as soon as a hotbar key was pressed | the key only sets the slot; the packet goes out with the next attack/use/interact or at the next tick's `gameMode.tick()` | implemented; a fight also starts with a client's initial carried index (0) |
| 8 | `rightClickDelay` set when a use succeeded | set to 4 at the **start** of `startUseItem`, decremented at the head of each tick | implemented; a held use key starts a use every 4th tick |
| 9 | clicks processed while an item is in use | while `isUsingItem()`: key up releases it, attack and use clicks are swallowed | implemented |
| 10 | my own ray test for the crosshair | `LocalPlayer.raycastHitResult` / `pick` (block pick first, entity pick with `EntitySelector.CAN_BE_PICKED`, item `ATTACK_RANGE`, results beyond range become a miss) | copied algorithm |
| 11 | Animate packet = swing | 26.3 `handleAnimate` only wakes a sleeper (0) or makes particles (1, 2). Swings are a separate `ClientboundSwingAnimationPacket(entity, hand, animation)` | `handleSwingAnimation` implemented; the earlier guess and its test removed |
| 12 | death event marked a player dead | `handleEntityEvent(3)` is guarded by `!(this instanceof Player)`: a player's death reaches the client as health 0 in entity data; a mob's by the event. The entity stays until removed | forwarded all events (except 21/35/63) and keep dead entities listed until the server removes them |
| 13 | remote entities stepped by my own `aiStep` hook | the level calls `commonTick()` (invulnerableTime, old position, `interpolate()` on a client level, tickCount) then `tick()`; `RemotePlayer` has no physics, head and delta-movement lerps, `pushEntities`, walk animation | `RemoteHeadlessPlayer` now mirrors `RemotePlayer`; ticking is `commonTick(); tick()` |
| 14 | position sync always interpolated; teleports used raw values | sync snaps beyond 64 blocks (4096 sq); teleports apply the packet over the entity's current values honouring the relative flags, interpolating within 64 blocks | implemented as `handleEntityPositionSync` / `setValuesFromPositionPacket` |
| 15 | a player with no tab-list entry got a placeholder name | the client **skips** such an entity | skipped and counted (`skippedPlayers`) |
| 16 | `ADD_PLAYER` replaced a repeated profile | `playerInfoMap.putIfAbsent` | fixed |
| 17 | "eating starts locally" | `startUsingItem` on a client only records the item; `isUsingItem()` reads the flag the **server's entity data** sets, so it turns true after a round trip | the self mirror applies the server's data (all but the shared flags and pose); tests drive it |
| 18 | `PvpProcess` built in every driver | (a design fault of mine, found by an existing test) | built on first use; an idle bot carries none of it |

Confirmed unchanged by the same reading: the Attack-then-Punch order, `UseItem(hand, sequence, yRot, xRot)`, inventory open sends nothing
and close sends `ContainerClose(containerMenu.containerId)`, the team and cooldown handlers, `useItemOn`'s always-sent packet.

Still not modelled (stated, not hidden): creative-mode extras, riding (`isHandsBusy` is false), spectator input, the first-person hand
animation, `ClientboundSwingAnimationPacket` for the bot's own player, and `LocalPlayer`'s own sendPosition internals (owned by
`HeadlessMovement`, checked by earlier work). The headless self body still ignores the server's shared-flag and pose data because
PlayerSim owns them.

### 12.5 Not verified

- Parity with the client bot, `CombatLag`/`CombatOutcome` calibration on a real server, anticheat behaviour under combat.
- That the entity tick cost at 50 to 100 fighting bots is acceptable (section 8 still holds only estimates).

### 12.6 PlayerSim and the predictive physics engine against vanilla's own code (in-JVM differential tests)

Method: vanilla 26.3's movement code is the reference, run in the same JVM on the same headless world. The reference body is a
common-side `Player` that answers `isLocalPlayer()` (so vanilla moves it as it moves a `LocalPlayer`), takes `xxa/zza/jumping` and the
shift key as `LocalPlayer.applyInput` sets them, uses `LocalPlayer.isHorizontalCollisionMinor`, and is ticked as
`ClientLevel.tickNonPassenger` ticks an entity (`commonTick(); tick()`, in the level's client view). Every tick's position, velocity and
`onGround` are compared, and any difference above 0 counts. Each suite has a negative control (a half-degree yaw error) that must
diverge on its first tick, so a harness that compared nothing would fail.

- `PlayerSimVanillaDiffTest`: 41 scenarios, every tick bit-exact (walking, sprinting, jumping, walls at 0/5/40 degrees, slab step-up,
  ledges, ice, blue ice, soul sand, honey, slime, ceilings, ladders, sneak with edge back-off and ladder hold, Speed, Slowness,
  Jump Boost, and still water: on the bottom, rising, swimming to a bank and out, sprint-swimming up and down, sinking).
- `PpeVanillaDiffTest`: the engine through the headless host (`HeadlessPredictivePhysics` -> `TerrainCapture` over the level's chunk
  views -> `Predictor`), asked for every horizon 1..N from a body captured at tick 0. 22 scenarios, every horizon bit-exact.

What the comparison found, each fixed:

| # | Where | Found | Fix |
|---|---|---|---|
| 1 | headless sim | effects never reached PlayerSim: under Speed, Slowness or Jump Boost it predicted plain movement | `SimAttributes` (speed without the sprint modifier, jump strength, Jump Boost, movement efficiency) before each tick |
| 2 | `HeadlessLevel` | `getChunk` returned null, so vanilla entity code on a headless level never saw water (`EntityFluidInteraction` reads section fluid counts first): no `isInWater`, no swimming, a crit check that passed in a pool | a vanilla `LevelChunk` over the store's live sections, kept until the store's per-column version changes; null/empty chunk for absent columns as `ClientChunkCache` |
| 3 | engine | the sneak slow-down applied on the first tick; vanilla's starts one tick after the key (`crouching` is set before `input.tick()`) | first-tick input from the captured shift key, the requested one after |
| 4 | engine | a sprint start/stop scaled the captured float speed by 1.3: two roundings off under Speed II (1.4e-8 per tick while marked EXACT) | `BodyState.sprintToggledSpeed`, computed by vanilla's `AttributeInstance` on a copy at capture |
| 5 | engine | the run sprint was never stopped by a head-on collision (`shouldStopRunSprinting`) | the sprint stop/restart rule with `isHorizontalCollisionMinor`'s 8 degree test |

Items 3 to 5 change the client's engine too (same code); they make its answers match vanilla where they did not. The engine's
existing tests (`baritone.physics.*`, 62 tests) pass unchanged.

The headless host: one `PhysicsEngine` per bot (own section copies, cache, scheduler, telemetry), the "game thread" is whichever
thread is ticking that bot (other threads are refused `NOT_MAIN_THREAD`, as the client refuses off-thread requests), block and column
changes come from the chunk store's listener and are applied at the next tick. Pinned by `HeadlessPredictivePhysicsTest` (including a
two-bot isolation case). An engine worker thread per bot is started on a bot's first `submit` (100 fighting bots could mean 100
idle workers, each waking every 50 ms; to measure in Phase 2). The store-change queue is bounded (4096 pending; past that the next
tick drops every copy), so a bot that stops ticking cannot grow it.

Projectiles, TNT and explosions, against vanilla's own entities and `ServerExplosion` code on the same headless level:

- `PpeProjectileVanillaDiffTest`: vanilla `Arrow`, `Snowball` and `PrimedTnt` ticked in the level's server view (the server owns these
  bodies), the engine asked for every horizon. Arrows (level, lobbed, crosswise, into a wall), a lobbed snowball, TNT sliding and TNT
  falling into a pit: every compared horizon bit-exact; the crosswise arrow ends where the engine's 40-block snapshot cap ends it
  (`PARTIAL`, as designed, not a guess). Control: a snowball 1e-6 faster sideways diverges at horizon 1.
- `PpeExplosionVanillaDiffTest`: a power-4 blast and 16 targets in the open, behind a wall, at its edges and under a roof: exposure
  (`ServerExplosion.getSeenPercent`) and knockback (`hurtEntities`' arithmetic) bit-exact for every target in reach, including partial
  cover (1/9 and 4/9 exposure).

One more engine fix came from this: a stuck arrow's end position was the contact point, but `AbstractArrow.onHitBlock` backs the
arrow off 0.05F per axis against its motion (by sign). The end position is now vanilla's rest position; `Hit` keeps the contact
point. Damage after armour and
difficulty is not compared here (it needs a `ServerLevel` to hurt an entity).

Test-suite note: two full runs of this change failed one existing test, `PiCheapPathTest.onMatchesOffOnShortAndOneMedium`
(`BREAK_PLACE/MEDIUM/0`: the pi-cheap search hit `PathBench.TIMEOUT_MS` = 10 s). The query takes 7.0 s (off) and 8.3 s (on) alone in this
4-core container; A* does not touch any code this change edits. The previous commit's suite passed (`72bc44d`, the test 19.4 s), and a third
run of this change passed (19.97 s). Logs: `ppe-headless-gradlew-test-run1-picheap-timeout.log`, `...-run2-picheap-timeout.log`,
`ppe-headless-gradlew-test.log` (green). The test was not changed; it is wall-clock bound and close to its limit on this machine.

### 12.7 First live fights on a vanilla 26.3 server (two headless bots, one JVM)

Setup (all in the session scratchpad, nothing committed but logs): the vanilla 26.3 `server.jar`, offline mode, flat world, RCON,
difficulty Easy with `spawn_mobs` and `spawn_monsters` off and time and weather frozen (`server-rules.log`; Peaceful was rejected because
its health regeneration would distort every fight). `runHeadlessMulti --bots 2`, each round driven by a script over RCON and the fleet's
control port: clear, heal, diamond sword and iron armour, place the bots 6 blocks apart facing each other, `pvp <other>` to both, wait for
a death. Evidence per run under `headless-bot-logs/pvp/phase1/live*/`: `rounds.log`, the per-bot packet logs (`packets/<bot>.log`, new:
`-Dostinato.packetLogDir`), the fight recordings (`fights/<bot>/fight-*.log.gz`) and `fleet.out`.

The packet logs are checked against the decompiled client's rules by `check_packets.py` (kept with the logs): one ClientTickEnd per tick
and last of the tick's own packets; at most one movement packet per tick; every Attack directly followed by its Punch and before the
tick's movement packet; every look change a whole number of 0.15 degree mouse steps and at most 32 degrees per tick.

What the live runs found (`live2`, `live3`), each fixed and pinned by a test:

| # | Found live | Vanilla | Fix |
|---|---|---|---|
| 1 | the JVM-wide packet log interleaves two bots' lines and shares one tick counter | (diagnostic) | `HeadlessPacketLog`: one file per bot, its own tick (`HeadlessPacketLogTest`) |
| 2 | after a respawn the first look jumped 38.85 degrees back to the pre-death aim | the mouse moves from the player's yRot, which the teleport set | the look's per-tick "updated" flag is cleared at each tick start (a fight never consumed it, so the previous look was restored over the synced one); the tick's look starts from the body's current look (`HeadlessPvpTest.theLookAfterATeleportStepsFromTheTeleportsYaw`) |
| 3 | the killing blow's knockback moved the respawned bot 0.35 blocks | motion is applied on receipt and the teleport overwrites `deltaMovement` | a teleport drops queued motion and takes the packet's own delta; relative teleports resolve against the sim's velocity and look (`HeadlessRespawnTest`) |
| 4 | the respawned body kept effects, attack charge, fall, sprint | `handleRespawn` makes a new `LocalPlayer` | `HeadlessPlayer.respawnReset` on the tick thread, look -180 until the teleport (`HeadlessRespawnTest`) |
| 5 | no ClientTickEnd while waiting for terrain or a respawn | `Minecraft.tick` sends it every tick it has a level | sent from the Login packet on |
| 6 | PlayerLoaded (and a PlayerInput EMPTY) sent from the network thread, after the tick's ClientTickEnd | PlayerLoaded from `ClientPacketListener.tick`; a new player's `lastSentInput` is EMPTY, so no PlayerInput for idle keys | PlayerLoaded on the tick; no PlayerInput at load; input and sprint memory reset on respawn. `HeadlessPacketSequenceTest` now expects vanilla's order (one tick later, no PlayerInput) |

Result after the fixes (`live4`, 20 rounds, Easy, mobs off): 20 kills between the bots (Pvp2 13, Pvp1 7), 2.5 to 19 s each; 170 attacks;
`check_packets.py`: no violations for either bot (largest look step 31.95 degrees, every step on the mouse grid, every Attack followed by
its Punch before the move packet, ClientTickEnd on every tick); no movement warning on the server during the run. One "moved too quickly"
did appear earlier, at `live3`'s login (11:47:04), before any fight: the server re-sent the spawn teleport and the bot's log shows no
movement packet before it. Repeated logins (`logins/`, 5 launches x 4 bots) reproduce it 1 time in 20 (Log3, run 2: two spawn
teleports in the same tick, no movement packet between them). Cause, from the decompiled 26.3 server: `handleAcceptTeleportPacket` treats the
accept itself as a move (`handlePlayerPositionChange`), measured from `firstGoodX/Y/Z`, which the connection's tick sets; an accept that
lands before the connection's first tick is measured from (0, 0, 0) to the spawn, "moved too quickly", and the server teleports again. The bot
answers teleports on the network thread within microseconds; vanilla answers on its main thread at the next frame, so its window is narrower
but not closed (a localhost vanilla client can land there too). A faithful fix is a design change: handle inbound play packets on the bot's own
thread at the start of its tick, as vanilla's packet processor does, pings included (moving only teleports would reorder pongs and accepts,
which Grim's transaction checks read). Not made without a decision (section 13).

Not changed, noted: the bot asks to respawn as soon as it dies (a player clicking Respawn at once); `AcceptTeleportation` is not followed by a
`PosRot` (26.3 `handleMovePlayer` sends none, contrary to older versions).

## 13. Open decisions

1. **Inbound packets on the bot's tick thread (vanilla's model).** *Decided: done (you left it to me).* Play packets are queued on receipt
   and handled at the start of the bot's next tick, in arrival order, as vanilla's packet processor does; KeepAlive and Disconnect are
   still answered on the network thread (vanilla answers them off the main thread); login and configuration are unchanged. Pings handled
   in the drain are answered at once, in order. Both runners turn it on (`-Dostinato.headless.inboundOnTick=false` turns it off); unit
   tests that drive dispatch directly keep the immediate mode. Result: the 50-bot arena (`phase2/tp50c`, 5 minutes, 1,337 matches)
   has no packet-rule violation in any of the 50 bots (10 of 50 before) and no server movement warning (1 before); 40 logins
   (`phase2/logins-ontick`): 0 corrections in the 36 on a warm server, 3 in the first 4 just after a server start, all the server's
   accept-as-move race (the accept answered on the bot's next tick, as vanilla would, still lands before that cold server's first
   connection tick). `HeadlessPacketSequenceTest.playPacketsAreHandledAtTheStartOfTheNextTick`. Original note: Today the headless bot handles play packets on the network thread and
   answers pings and teleports there. Vanilla queues them for its main thread. Evidence for the change: the 1-in-20 login correction
   above, and in the 50-bot arena (14.1) look flicks after respawn teleports, a respawn request between an Attack and its Punch, and
   positions from the previous pad after arena teleports, all orders vanilla cannot produce. Risk: it touches the ping/pong ordering that earlier Grim TransactionOrder and Post fixes were built on, so it needs its own
   anticheat run. Default if no answer: leave as is and count the login correction as a known, explained server warning.

## 14. Phase 2 log: the fleet arena

Code: `HeadlessArena` (matchmaking, pads, setup, elimination, timeout, results), `ArenaSeat` (a fleet bot as a fighter:
name, ready, death count, command line), `ArenaAdmin` / `RconAdmin` (the server operator: a Source RCON client), `ArenaRunner`
(one arena per fleet, stepped every 250 ms on its own thread) and three control-port routes on `HeadlessControlServer`:
`GET /arena`, `POST /arena/start` (JSON config: format, pads, origin, padSpacing, radius, settleMs, timeoutMs, maxMatches, results,
kit, bots, rcon), `POST /arena/stop` (`{"abort":true}` ends running fights). `HeadlessBot.deaths()` counts the server's
PlayerCombatKill for the bot itself.

A match: the admin clears, heals and kits every fighter and teleports it onto its pad, facing the centre (sides on a circle of
radius 3, a side's members abreast 1.5 apart); team formats get one scoreboard team per side with friendly fire off. After 1.5 s
(teleports answered) each fighter gets `pvp <foe>` (duel) or `pvp` (every other player in range). A fighter is out when its death
count rises (deaths before the fight starts do not count); the match ends when one side is left or at the timeout (120 s, a draw),
everyone gets `pvp stop`, the teams are removed, one JSON line is written. Pads are 128 blocks apart (under 96 is refused). Duels avoid
an immediate rematch when another ready fighter is waiting.

Team awareness: `ICombatWorld.isTeammate` (default false, so the client's targeting is unchanged); the headless world answers from the
mirrored team packets; `PvpProcess.matches` never matches a teammate. `HeadlessPvpTest.aTeammateIsNeverTargeted`: the teammate is the
nearest player and is never attacked; the enemy is.

Live (`phase2/arena2`, 4 bots, vanilla 26.3, Easy, mobs off): 1v1 on 2 pads, 10 matches in 24 s (1516 matches/h), 2v2 5 matches in
40 s, FFA-4 5 matches in 74 s; 0 timeouts; every 2v2 kill across teams (server log); `check_packets.py` no violations for any bot;
no server movement warning. Unit tests: `HeadlessArenaTest` (7).

Seen, for Phase 3: every `PvpProcess` uses `new Random(7)`, so identical setups play near-identical fights (in `arena1` both pads'
duels ended in the same millisecond). Changing it would change the client; a per-bot seed belongs in Phase 3 with the tuners' seeds.
### 14.1 Throughput (vanilla 26.3 server and the fleet on one 4-core machine, 1v1 on N/2 walled pads, 5 minutes each)

`throughput.py` starts the arena and samples the server's `tick query` and the fleet scheduler every 10 s (`phase2/tp*/throughput.json`).

| bots | pads | matches in 300 s | matches/hour | timeouts | server ms/tick mean / max | server TPS | fleet tick ms (avg) | fleet overruns | server move warnings |
|---|---|---|---|---|---|---|---|---|---|
| 10 (`tp10b`) | 5 | 349 | 4,188 | 0 | 4.7 / 5.6 | 20 | 2.1 | 5 | 0 |
| 50 (`tp50b`) | 25 | 1,390 | 16,680 | 1 | 17.9 / 22.2 | 20 | 11.3 | 59 | 1 |
| 100 (`tp100`) | 50 | 2,238 | 26,856 | 3 | 32.6 / 36.2 | 20 | 23.8 | 442 (7% of ticks) | 0 |

The brief's baseline was about 112 rounds/hour on the client; 50 headless bots give about 150x that, 100 about 240x. The server never left 20 TPS.
At 100 bots the fleet (sharing the 4 cores with the server, load 7) overran its 50 ms tick on 7% of ticks: those bots ticked late, like a
client with a hitch. A dedicated fleet machine would remove it; noted for Phase 3 (late ticks are a lag band the tuner must not learn from).

What the throughput runs found and fixed:

| # | Found | Fix |
|---|---|---|
| 1 | dropped kits piled up (646 items in 3 minutes on 5 pads) and doubled the server's tick time | the arena's world rules at start: `keep_inventory true`, items cleared (`worldRules` overrides) |
| 2 | after an arena teleport across chunks, both duellists fought the other's frozen ghost for 120 s (`tp10`, 2 timeouts): the mirror forgot a removed entity but did not mark it removed, so the fight kept the old object while the server re-added the player as a new one | `HeadlessEntityTracker.discard`: removed, replaced (same id) and cleared entities are `setRemoved` + `onClientRemoval`, as `ClientLevel.removeEntity`; `HeadlessPvpTest.aRemovedAndReAddedFoeIsFoughtAsTheNewEntity` (fails without the fix) |
| 3 | a fighter at low health fled (the process's own choice) 600 blocks across other pads with its chaser at the same speed (`tp50`, 6 timeouts in 959) | barrier walls round each pad (radius 16, 4 high; chunks force-loaded first, `HeadlessArenaTest.padsAreWalledBeforeTheFirstMatch`): 1 timeout in 1,390 |

Still seen, all from one cause (open decision 13.1, inbound packets handled on the network thread while the bot ticks): in `tp50b`,
10 of 50 bots had one or two packet-rule violations in about 6,500 ticks each: a look step over 32 degrees right after a respawn teleport
(the teleport applied mid-tick: AcceptTeleport says yaw 0, the tick's PosRot still carries the old yaw, then Rot 0), and once a respawn
request (ClientCommand, sent from the network thread) between an Attack and its Punch. Server movement warnings from the same race: 1 in
`tp50b` (a position from the old pad after an arena teleport), 2 in `tp50`. Vanilla cannot produce these orders because it handles packets
on its main thread.

Pad spacing stays the 128-block constant (no tracking-range measurement yet); with walls a fight cannot leave its pad anyway.

Two more things from these runs: the arena left its pads' chunks force-loaded (450 chunks for 50 pads), which kept an idle server busy;
it now releases them when it stops (`HeadlessArena.releaseCommands`). Fight recordings of the 50 and 100-bot runs were not kept (tens of
megabytes; the 10-bot run's are). The wall-clock bound `PiCheapPathTest` query failed the full suite twice while the game server ran
next to it (its slow query takes 6.6 s off and 9.2 s on, against 10 s, alone on this machine); with the server stopped the suite passed
(logs `phase2/throughput-gradlew-test*.log`). The test is unchanged.

## 15. Phase 3 log: fleet autotune

### 15.1 What was built

- `FleetSpsa` (main, `baritone.process`): `CombatSpsa`'s method shared by a whole fleet, thread-safe (one lock per learner; bots
  call it between fights only). Many pairs in flight (`maxOpen` per learner, the rest fight the trusted values uncounted); the
  gradient from completed pairs only; stale pairs of an earlier phase are discarded. **Head-to-head pairs**: the arena calls
  `pairUp(a, b)` for a duel and the two bots lease the plus and minus arm of one pair, so one fight completes it. Solo arms for
  everything else. The same GSPRT confirm step, with `deltaH2H` for head-to-head learners; the self-play guard (6.2.3) applies when
  solo pairs are in a test. Persistence: `autotune.txt` in `CombatSpsa`'s own `spsa 1` format by atomic replace (a client
  loads it unchanged, `FleetSpsaTest.theSavedFileLoadsIntoAClient`), and `autotune-history.jsonl`, one line per verdict
  with pairs, mean, llr, bounds, delta, guard, both sides' means and every number's baseline/before/after.
  **Validation mode**: matched bots fight the trusted setting against the frozen baselines; nothing learned moves; win rate with
  a 95% Wilson interval, mean difference and its own GSPRT.
- Seam: `SpsaLearner` (what PvpProcess asks of the learner; `CombatSpsa` implements it unchanged), `ICombatWorld.fleetTuning()`
  (default null: a client keeps its own `CombatSpsa`). PvpProcess picks the learner each call (`spsa()`); a fleet learner turns
  the spsa mode on.
- Per-bot randomness: `PvpProcess`'s `Random(7)` becomes `Random(7)` on a client and a seed from the bot id on a headless bot
  (2.x: identical setups had played identical fights).
- Arena: `"tune": {"dir", "seed", "maxOpen", "deltaH2H", "validate", "load"}` on `POST /arena/start`; duels are paired, the
  pairing ends with the match, stale pairs expire, the learner saves every minute and on stop, `GET /arena` shows its report.

### 15.2 Sizing the head-to-head test (`FleetSpsaSimTest`, made-up fights, 40 seeds, Bradley-Terry head-to-head)

| world | learner | true win chance of trusted after 500 / 1000 / 2000 / 4000 fights | below baseline | keeps per test |
|---|---|---|---|---|
| hill (+10 points, 2 steps off on 3 numbers) | solo pairs | 0.500 / 0.506 / 0.513 / 0.526 | 2/40 | 0.15 |
| | head-to-head, delta 0.08 | 0.504 / 0.519 / 0.551 / 0.567 | 0/40 | 0.16 |
| | head-to-head, delta 0.16 | 0.512 / 0.539 / 0.567 / **0.583** | 1/40 | 0.19 |
| none (baselines are the top) | solo pairs | 0.500 throughout | 0/40 | **0.08** |
| | head-to-head, delta 0.08 | 0.500 throughout | 0/40 | **0.05** |
| | head-to-head, delta 0.16 | 0.500 throughout | 0/40 | **0.10** |

Head-to-head pairs learn faster per fight, and delta 0.16 (6.2.2's "the same effect" on the head-to-head scale) keeps the chance-keep
rate at the test's nominal 0.10 per test. `deltaH2H = 0.16` is the default.

### 15.3 A fault the first live run found

Every lost fight of an arena bot closed as a **draw** (CombatOutcome `end=draw` where the recorder said `death`): a client learns of
its death from the new player object a respawn makes, the headless bot keeps its object (`respawnReset`), and its own death handler
cancels the fight before the fight's next tick. The loser's 0 read as 0.5, half the signal. Fixed by `ICombatWorld.deaths()` (the
server's PlayerCombatKill count; -1 on a client, so its check is unchanged), read on each tick and in `onLostControl`.
`HeadlessPvpTest.aDeathAnnouncedByTheServerClosesTheFightAsADeath` and `...aFightStoppedRightAfterTheDeathEndsInTheDeath` (both fail
without it). Draws fell from about half of all fights (`tune1`, `tune2`) to 1.5% (`tune3`).

### 15.4 Live result (vanilla 26.3, Easy, mobs off, 50 bots, sword and iron armour mirror kit, lag band 0)

**Tuning** (`phase3/tune3`, 20 minutes): 2,400 tuning pairs, 16 tests: 3 kept, 12 dropped, 1 under way at the stop (history:
`tune3/tune/autotune-history.jsonl`). Trusted at the end, against the baselines: `melee.duelCharge 0.90>1.00, melee.duelSpace 2.9>3.1,
melee.spaceCharge 0.75>0.65, melee.jumpCharge 0.55>0.75, melee.spaceAny 0>1, melee.shieldWait 0>10`. At about one chance keep in ten
tests, 3 keeps in 15 decided tests would not by themselves show a gain; that is what the validation is for.

**Validation** (`phase3/validate1`, 20 minutes, fresh fights, the trusted setting loaded from `tune3`'s `autotune.txt`, every duel
trusted against the frozen baselines, sides at random): **5,418 fights, trusted 3,239-2,164 (59.9%, 95% 58.6% to 61.2%), mean
head-to-head difference +0.231, llr 113.7 against the keep bound 2.08**. 5 timeouts; 184 of 10,836 fight records ended "lost"
(interrupted). The gain holds against the frozen baseline.

What this does and does not show: the setting beats the baselines **in this setup**: headless bots of this code, mirror sword kit,
on a flat walled pad, at no added latency. It is not shown against other opponents (players, Carpet bots, other kits), at other lag
bands, or for the client bot on a real server. `docs/ACS_TUNING.md` found the defaults at the ceiling against its client pool; a
self-play gain can be a gain against itself only. The next check is the client bot with this `autotune.txt` against the 2026-10-18
pool (it loads the file unchanged).

Throughput: about 16,000 fights an hour at 50 bots (5,402 matches in 20 minutes in validation); the client measured 112 an hour.


## 16. Phase 4 log: the model pipeline

### 16.1 What was built (seam A of section 7.2: a veto gate; seam B, the setting head, is not built)

- `ICombatModel` (api): `allow(stage, features)`, `name()`. `PvpProcess` asks it before each optional stage of the chain
  (`heal water eat flee boost mend leave clutch flare dive guard lava bombard crystal clear special close jab`); a veto skips
  the stage and the chain falls through. Never gated: the totem hold, **`prepare`** (16.3), the spear pass and the melee exchange.
  The stage that acted last tick is never vetoed (a shield held, a bite being chewed are one decision, not one per tick).
  **No model, no call**: `stage()` returns at its first line, and `HeadlessPvpTest.aModelThatAllowsEverythingChangesNothing`
  checks an allow-all model gives the same packets, one by one, as no model (the same fight run twice is the control).
- `CombatFeatures` v1: 38 values per tick scaled to about -1..1 (health, absorption, distance, velocities in the frame of
  the line to the foe, ground/sprint/swing/use/block flags, charge, hurt times, inventory counts, held weapon, eat and
  phase state). Names, order and version hash to `88cedda7`; a model file names its hash and is refused under another.
- `CombatDataset`: with `pvpDataset` on, one `fight-<stamp>-<bot>-<n>-<foe>.jsonl.gz` per fight (a manifest line, one row
  per tick: stage, decision token, features, vetoes; a result line) and a `.manifest.json` beside it (kit, context,
  setting, model, exploring flag, result, stage counts). Written once (`CREATE_NEW`); per bot, in the bot's `PvpProcess`.
- `CombatGateModel`: a pure-Java MLP (ReLU, softmax) in a small big-endian file (`OSTGATE1`); immutable, one instance
  for the fleet, a per-thread cache of the last vector (`CombatGateModelTest.oneModelServesManyThreads`). Allows a stage
  whose probability is at least the file's threshold, and any stage it was not trained on.
- Settings `pvpModel` (off) and `pvpModelFile` (""); the arena takes `"model"`, `"modelThreshold"` and `"dataset"`, gives
  the model to a random side of each duel and reports `modelEval` (wins, losses, rate, 95% interval, llr at delta 0.16).
- `ostinato/tools/train/train_gate.py` (numpy only): split by whole fight, `--holdout-kit`, `--winners-only`, `--balanced`,
  onset rows by default (16.3); writes the model and a report with self-check vectors that
  `CombatGateModelTest.theTrainedModelMatchesTheTrainer` reproduces in Java. `test_train_gate.py` is its self-test.

### 16.2 Data (`phase4/collect1`; the 125 MB of fights are not committed, `collect1/sample` holds 20)

Heuristic against itself, 50 bots, vanilla 26.3 (Easy, mobs off): **6,026 fights, 948,489 ticks** (`dataset-summary.json`):
sword, shield, iron, 6 apples, 2 healing potions: 4,880 fights; axe, iron, 6 apples (held out): 1,146. The healing
potions never show as a stage: the potion stage did not act in these fights (not looked into).

### 16.3 Evaluation: what went wrong, and why

Every evaluation: 50 bots, 1v1 on walled pads, 5 minutes, the model on a random side of each duel against the heuristic.
Per-run stage mixes: `phase4/eval-summary.json` (`summarize_evals.py`); the live rows were scored offline with `score_live.py`.

| Run | Model | Code | Kit | Model side | Rate (95%) |
|---|---|---|---|---|---|
| eval1 | every-tick, thr 0.02 | gate on every stage | sword | 153-441 | 25.8% |
| eval2 | same | same, vetoes logged | sword | 128-470 | 21.4% |
| eval3 | same | + last-tick stage never vetoed | sword | 170-430 | 28.3% (24.9-32.1) |
| eval4 | same, thr 0.0004 | same | sword | 183-441 | 29.3% (25.9-33.0) |
| eval5 | same, thr 0 (allows all) | same | sword | 408-410 | **49.9%** (46.5-53.3): the harness is fair |
| eval6 | onset-trained, thr 0.02 | same | sword | 162-370 | 30.5% |
| eval7 | onset-trained, thr 0.02 | **`prepare` ungated, vetoed guard still lowers** | sword | 423-397 | **51.6%** (48.2-55.0) |
| eval8 | every-tick, thr 0.02 | same as eval7 | sword | 403-423 | **48.8%** (45.4-52.2) |
| eval9 | onset-trained, thr 0.02 | same as eval7 | **axe (held out)** | 437-39 | **91.8%** (89.0-93.9) |

Offline the first model looked fine (val accuracy 98.1%, veto rate 0.13% on ticks the heuristic acted). Live it lost
three fights in four, and a 50 times stricter threshold changed nothing (eval4). That pointed away from the model and at the
gate. The cause: **`melee.prepare` is not an optional action**. On its usual path it selects the weapon, aims at the swing
point and sets every field the melee exchange reads, and then returns null. Trained on 12 rows of it, the model vetoed it on
every melee tick (31% of all ticks), and the gated bot swung unaimed on stale state. `guard` has a smaller version of the
same fault: its nothing-to-block path lowers a raised shield. Fix: `prepare` is no longer gated, and a vetoed `guard` runs
`CombatShield.lower()` (the same code its null path ran before, moved into a method). `HeadlessPvpTest.theMeleeSetupIsNeverGated`
holds it. The rule, written on `stage()`: only a stage whose nothing-to-do path does nothing may be gated.

A second fault, found on the way: the gate only decides where a stage *starts* (the last-tick rule passes the rest), but the
model was trained on every tick a stage acted, mostly ticks of an action already under way. Scored on the heuristic's live
onsets, it vetoed **100% of eat starts** and 5-7% of guard starts. `train_gate.py` now trains on onsets by default
(`--all-ticks` for the old rows): 65,149 training rows, val accuracy 99.8%, val veto rate 0.05%; on the heuristic's eval6
onsets it vetoes no eat or guard start at 0.02. With the `prepare` fix both models reach parity (eval7, eval8), as section
7.3 expected of behaviour cloning.

### 16.4 The held-out kit

Offline the onset model transfers badly to the axe kit (accuracy 36.2%, would veto 61.9% of the heuristic's axe onsets).
Live it **wins 437-39** (eval9). The stage mixes say why: in the axe mirror the heuristic spends 44.7% of its ticks eating
and 2.6% fleeing. The gate, never trained on an axe fight, vetoes most of that (eating 14.7%, fleeing 0%), and its bot
keeps swinging (melee 81.8% against 40.9%). This is not the model being clever. It exposes a weakness in the heuristic's
eat rule without a shield: biting under an axe that keeps landing loses. And it is shown against the heuristic only, in a
mirror, on a flat pad. It is a lead for the eat rule (or for the fleet autotune on the eat thresholds against axe kits),
not a result to ship. The model stays off by default.

### 16.5 Not done, or not verified

- Seam B (the setting head), exploration vetoes and advantage-weighted training (section 7.3): not built. The dataset
  format carries the `exploring` flag; the trainer drops those fights.
- Parquet: the dataset is gzipped JSONL plus a manifest per fight; the trainer reads it directly. Not converted.
- The client: the gate reads `pvpModel`/`pvpModelFile` through the same `PvpProcess` code; not run on the Windows client.
- Inference cost at 50 bots was not measured on its own: the fleet's `avgTickWorkMs` read 5.7 ms during eval5 (half the
  bots gated), not compared with a run without a model. A forward pass is 38x64 + 64x64 + 64x5 multiply-adds.

## 17. Phase 5 log: anticheat matrix (done)

Details, commands and evidence: `headless-bot-logs/pvp/phase5/README.md`. Paper 26.3 build 273 + GrimAC 2.3.75,
10 bots, 1v1 sword/shield kit, 3-minute smoke runs:

| Run | Fights | Grim flags |
|---|---|---|
| smoke-grim (Phase 4 code) | 61 | NoSlow 7538, BadPacketsJ 2622, Simulation 514, Reach 107, AimModulo 27, Timer 13, AntiKB 9, TimerLimit 4, Hitboxes 3 |
| smoke-grim2 | 90 | Simulation 829, NoSlow 173, Reach 116, Hitboxes 14, AntiKB 14 |
| smoke-grim3 | 84 | Reach 146, Simulation 10, NoSlow 3, Hitboxes 3, AntiKB 1 |
| smoke-grim4 | 91 | Reach 83, Hitboxes 7 |
| smoke-grim5 | 81 | none |

Every fix brought the bot closer to what vanilla 26.3 does. None is aimed at a check, and each has a test that fails
on the old code:
1. The keys go out against the rotation of the tick's move packet.
2. Item use follows LocalPlayer's semantics and the use slow-down.
3. The knockback-hit slow-down applies in the attack's own tick.
4. Remote entities tick after the keys.
5. Mirror entities are built in the client view, so 26.3's stepped interpolation applies to them. Before this, a foe
   added before the fight started snapped to every server move.

Scale runs, 50 bots for 10 minutes on Grim:

| Run | Fights | Grim flags |
|---|---|---|
| scale-grim1 | 1386 | 23 flags on 9 bots: AimModulo360 after teleports, AntiKB, NoSlow/Simulation, a one-second Timer burst |
| scale-grim2 | 1334 | 727, all in the first 30 s |
| scale-grim3 | 1413 | 459, after a 60 s warm-up: so the cause is not warm-up |
| scale-grim4 | 1403 | 14 GroundSpoof, all on the teleport of a bot that had just respawned |
| scale-grim5 | 1417 | 260: a start burst after 176-184 ms first-fight ticks, then 9 GroundSpoof |
| scale-grim6 | 1415 | 4: 2 GroundSpoof, AntiKB + Simulation on one killing blow |
| scale-grim7 | 1278 | 6 GroundSpoof, 0 slow ticks; 11 Timer at join (before the arena); 8 timeouts |
| scale-grim8 | 1325 | from fleet start: 0 at join, 0 timeouts; a 342-flag burst at arena start with packet logs on, then 3 |
| scale-grim9 | 1344 | clean cold start, from fleet start: 7 GroundSpoof after arena teleports, nothing else |

6. A teleport keeps the yaw continuous (Entity.setYRot) and seeds the movement's first look; this fixes AimModulo360.
7. The server's sprint bit for this player sets the body's sprint state (handleSetEntityData); this targets AntiKB.
8. The tick after a teleport runs the movement and sends its position, as Minecraft.runTick does; the bot sent a
   bare ClientTickEnd. This is parity, and it ended the endless Timer/Simulation setback streaks (each setback lost
   a tick of physics).
9. A respawn in the same dimension keeps the level's chunks (handleRespawn makes a new level only on a dimension
   change). Parity only: the server forgets the old view's chunks on respawn anyway.
10. Over a chunk the client lacks, the vertical speed is -0.1 (0 at the world's bottom) instead of gravity
    (LivingEntity.travelInAir); PlayerSim.World gained chunkLoaded/minY, defaults unchanged for the client.
11. Every Baritone class is loaded and linked once at fleet start (HeadlessClassWarmup), as the client builds its
    whole stack at game start. The first fight loaded them inside one bot tick, and the tick barrier spread the
    103-184 ms stall to all 50 bots: the start burst.
12. Death screen: PERFORM_RESPAWN waits the 20 ticks DeathScreen takes to enable its button (unless IMMEDIATE_RESPAWN),
    and a dead body has no impulse or jump (LivingEntity.aiStep isImmobile).
13. The fleet's tick loop starts before the first login, so no bot's packets queue up for 10 s (the join burst).
14. Arena harness: a killed bot is not ready until the server respawns it (it was being teleported while dead).

Corrections: 1f4785a blamed scale-grim2's burst on JIT warm-up; scale-grim3 disproved it. An uncommitted draft then
blamed 50 ms of Timer accounting per teleport; Grim 2.3.75 on 26.3 counts both packet shapes the same. The burst was
fix 11's class loading (details in the phase 5 README).

Open on Grim (accepted as good enough for now): a death-tick AntiKB/Simulation 0.2526 (1 in about 1300 fights) and
GroundSpoof on the arena's teleport of a just-respawned bot (up to 7 per run).

The other anticheats, 50 bots for 10 minutes, one at a time:

| Anticheat | Run | Fights | Result |
|---|---|---|---|
| Spartan 4.0.9.0 (declares 26.3) | scale-spartan1 | 1349, 0 timeouts | 0 detections, 0 kicks |
| NoCheatPlus (Updated-NCP b1ad4ce, built here), no ProtocolLib | scale-ncp1 | 190, 44 timeouts | SurvivalFly 2759 and 47 kicks, FightDirection 16 (VL 0.1 each) |
| LightAntiCheat 1.2.6 + PacketEvents | lac-load | - | does not enable on Paper 26.3 (looks up the Spigot-mapped ServerConnection) |

NCP's SurvivalFly flags are an NCP false positive in this setup, not a bot difference. NCP's own debug (debug-ncp1)
shows the first move after each melee hit flagged against a queued velocity equal to the player's motion before the
hit. Paper 26.3's Player.attack fires PlayerVelocityEvent with oldMovement and sends SetEntityMotion with the
knockback; without ProtocolLib, NCP takes its velocity from the event. The bot moved as the server's SetEntityMotion
said (h 0.40, dy 0.3608), as any client would, and the setbacks and kicks follow from there. NCP wants ProtocolLib
5.5+ on 26.x. Maven Central has only 5.4.0, which does not load, and building ProtocolLib master here was not
permitted.

Phase 5 closed (the bot's behaviour is judged close enough to vanilla). Deferred, not started: NCP with ProtocolLib
5.5, the first-fight slow ticks (116-183 ms), LAC on a Spigot server, and the client-vs-headless parity run.

Known client-side difference, not changed (the client #pvp path must stay as it is): the client bot's ControlInput
may have the same UseItem/look ordering that fix 1 corrected on headless. It needs a client run to confirm.

## 18. Combat academy (training simulator)

The academy does for PvP training what the Living City does for building. A plan of cells runs on the fleet's
headless bots, one arena at a time. Each cell is a combination of:

- a fight format: any team count and size, including uneven sides;
- a kit from `KitCatalogue`: 18 families × 7 weapon tiers × 8 armour tiers, 624 kits in all;
- a mode: kit check, fight, dataset, train, eval or tune.

The results go to `matrix.jsonl` and `report.md`, and the Command Center shows them with `--layout academy`. Usage is in
`ostinato/docs/combat-academy.md`; the evidence, with exact commands and numbers, is in
`headless-bot-logs/pvp/academy/README.md`.

Live results on Paper 26.3 with 16 bots:

- **Kit check.** 624 of 624 kits passed (1246 item checks, 0 failures, 0 admin errors). Negative controls (a bad item, a
  bad slot, an absent player, an over-stacked pearl) are each caught.
- **curriculum-1 (55 cells, 0 failed).** Every format, from 1v1 to ffa8 and uneven:1v2, decided every match.
  - The model trained on that run's own tagged dataset (96 fights) showed no lift: rate 0.2-0.4 against a fair share
    of 0.33-0.5, with every 95% interval containing the fair share.
- **Bugs found and fixed.** Both are in the shared combat code, so they also change the client #pvp path, but only in
  the states that were broken:
  1. The copper sword and axe were missing from `CombatInventory.SWORDS`/`AXES`, so copper kits fought barehanded
     (0/4 decided). After the fix: 8/8 in 1v1 and 2v2. `CombatWeaponTiersTest` now checks the lists against the item
     registry.
  2. With no sword, axe, spear or mace (fists, a bow, a crossbow, a thrown trident), `CombatMelee.prepare` selected
     slot -1 and decided "swap" every tick. Before the fix, bare, bow, crossbow and trident each decided 0/4; after it,
     8/8 each, and trident beat axe 6/8. `HeadlessPvpTest.aFighterWithNoMeleeWeaponStillFights` failed before the fix
     and passes after it.
- **Still open.**
  - Crystal mirrors run past 90 s; their fighters are active (3 totems each).
  - Spear mirrors are slow.
  - Bow and crossbow lose to melee (bow vs sword 1/8).
  - A thrown trident is never picked up again.
  - 2v2 bare fights time out half the time.

Added afterwards:

- **Ranked kits.** `ranked:pot`, `ranked:nethpot`, `ranked:smp`, `ranked:mace`, `ranked:crystal.lt` and
  `ranked:crystal.ht` copy PvPTiers' published testing kits (fetched 2026-12-06).
  - The kit check passed 6 of 6.
  - With a 300 s timeout, 1v1 decided pot 4/4 (194.7 s), nethpot 4/4 (242.2 s), smp 4/4 (42.9 s), mace 1/4, and
    crystal 0/4 (both fighters drop to 1-2 health, but 8-14 totems outlast 300 s).
  - The tier list's Axe, Sword and UHC kits could not be fetched; our own versions stay.
- **Several cells at once (`"concurrent"`, default 8 from `/academy/start`).** Each running cell has its own row of
  pads and its own bots. The largest formats are seated first; a cell that does not fit holds its place; a train cell
  waits for every earlier cell, and an `@trained` eval waits for training.
  - The same 30-match mixed plan (1v1 to 4v4v5) took 270.0 s one at a time, 199.5 s side by side in plan order, and
    142.5 s side by side with the largest formats first.

- **Crystal and mace fixes (crystal-mace-fix-1 and -2, 1v1, 6 matches per kit, 300 s timeout, Easy).**
  - Headless mirror, which brings the bots closer to the 26.3 client:
    - A held attack key keeps digging the block under the crosshair (`continueAttack`, with the 5-tick delay after a
      break).
    - The server's difficulty packet reaches the bot's level.
    - `LocalPlayer.moveTowardsClosestSpace` now runs before travel. In fix-1 one fighter (G8-2-G9) pearled into the
      pad's barrier wall and walked out the far side; its foe held the attack key on the barrier until the timeout.
      Barrier suffocates in 26.3 (`#causes_suffocation` is `#blocks_motion`).
  - Shared combat code, which also changes the client #pvp path:
    - The crystal and anchor forecast follows vanilla's order: difficulty, then armour, then Resistance, then
      Protection and Blast Protection. It had read Normal and stopped after armour: 36.4 forecast where 2.5 lands.
    - Crystal, anchor and obsidian placements need a clickable face (`clickPoint`).
    - Crystal play backs off a foe closer than 1.8.
    - Off the dive, the mace play leaves the sword-or-axe choice to melee (it had re-picked the sword over melee's
      axe every tick), and a shield block keeps a mace, sword or axe in hand instead of swapping to the mace.
    - A dive onto a raised shield holds the axe until it swings (`breachSlam`). The dive re-picked the mace every
      tick, undoing the axe pick a tick before it took effect, so neither swung: train-1v1-1 G9-12-G8 ticks
      151-156 and 629-632. The mace/axe swaps in crystal-mace-fix-1 G4-1-G5 (logged as the foe's item) are this
      diver, not the blocking side, as first written.
    - A walled-off fighter digs only blocks it can break: barrier and bedrock report a hardness of -1, which passed
      the old `< 10` test.
  - Arena: walls are 64 high and two thick, because a sprint away beats the push-out through a single block.
  - Results:

    | Run | Mace decided | Mace dealt per fighter | Mace `dig` ticks | Crystal dealt per fighter |
    |---|---|---|---|---|
    | crystal-mace-fix-1 | 0/6 | 103.9 | 18.6% | 190.2 |
    | crystal-mace-fix-2 | 2/6 (242.3 s) | 124.6 | 0% | 195.3 |

  - Crystal is still 0/12. On Easy a blast loses half its damage before armour (about 2.5 per blast through
    Protection IV netherite), while a sword hit is not scaled by difficulty, and 8-14 totems with 64 golden apples
    outlast 300 s. Crystal cells are judged on damage and on the tuner's margin, not on wins.
- **Training flags.**
  - A `tune` cell with `"dataset": true` records the fights it tunes on.
  - `"shared": true` tunes the run's own learner, saved in `<run>/tune/autotune.txt` and resumed from there.
  - `"validate": true` plays a copy of that learner's trusted values against the baselines. It waits for every
    shared tune cell before it.

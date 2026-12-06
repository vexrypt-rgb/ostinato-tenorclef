# Phase 5: anticheat matrix (in progress)

Server: Paper 26.3 build 273 (sha256 2279e4e0...), offline, flat, Easy, mobs/time/weather off, bots not op.
Plugins (Modrinth, sha512-verified): GrimAC 2.3.75-f319e16, PacketEvents 2.14.0 (spigot), Spartan (Legacy) 4.0.9.0,
LightAntiCheat 1.2.6 (last release 2024-07, tagged up to 1.21; not yet tried on 26.3). NoCheatPlus is not on Modrinth.

Arena: `ac_run.py RUNDIR N SECONDS sword` (1v1, walled pads, sword/shield/iron/6 apples/2 healing potions kit),
fleet `--bots 10 --port 25566`, Grim `verbose.print-to-console: true` so every violation is in the server log.

| Run | Code | Fights | Grim flags by check |
|---|---|---|---|
| smoke-grim | 9ce922f | 61 | NoSlow 7538, BadPacketsJ 2622, Simulation 514, Reach 107, AimModulo 27, Timer 13, AntiKB 9, TimerLimit 4, Hitboxes 3 |
| smoke-grim2 | + BadPacketsJ and NoSlow fixes | 90 | Simulation 829, NoSlow 173, Reach 116, Hitboxes 14, AntiKB 14 |
| smoke-grim3 | + knockback-hit slow-down in its own tick | 84 | Reach 146, Simulation 10, NoSlow 3, Hitboxes 3, AntiKB 1 |
| smoke-grim4 | + remote entities ticked after the keys | 91 | Reach 83, Hitboxes 7 |
| smoke-grim5 | + mirror entities built as a client's | 81 | **none** |

Fixes (causes, not checks):
- BadPacketsJ (UseItem rotation != the tick's movement rotation): the fight's keys went out against the previous
  tick's look and the move packet carried the new one. Vanilla turns the mouse between ticks (Minecraft.runTick: tick
  loop, then MouseHandler.handleAccumulatedMovement), so pick, UseItem and sendPosition share one rotation. Test:
  HeadlessPvpTest.aUseItemCarriesTheRotationOfItsTicksMovementPacket (fails on 9ce922f: UseItem yaw 0.0, move -31.95).
- NoSlow: the body's isUsingItem was LivingEntity's server flag (a round trip late), and the live movement never
  applied the use slow-down. Now LocalPlayer's startedUsingItem semantics (HeadlessPlayer), modifyInput's
  UseEffects.speedMultiplier, and canStartSprinting's item check (PlayerSim.sprintStartBlocked, off by default).
  Tests: PlayerSimUseInputTest (against LocalPlayer.modifyInputSpeedForSquareMovement by reflection),
  HeadlessCombatInputTest.aUseIsInUseTheTickItStartsAndTheServerEndsIt.

- Simulation, P = 0.6 x A (debug1): Player.attack's knockback-hit slow-down (causeExtraKnockback, x0.6 and sprint off)
  was handed to the movement as a pending velocity and landed a tick late. Now the sim travels from the slowed velocity
  in the attack's own tick, as aiStep does after handleKeybinds (HeadlessMovement.setVelocityThisTick). Test:
  HeadlessPvpTest.aSprintHitSlowsTheAttackerInTheSameTick (fails on the old code: the slow-down is left for the next tick).
- Reach, part 1: Minecraft.tick runs pick and handleKeybinds, then level.tickEntities. The bot stepped remote
  entities first, so a tick's crosshair saw the foe one interpolation step nearer. HeadlessBot.tickOnce now ticks them
  after the bot's own tick. Test: HeadlessPacketSequenceTest.theAgentSeesRemoteEntitiesWhereTheLastTickLeftThem (on
  the old order the agent sees z=3.5 where the last tick left the foe at 4.5).
- Reach, part 2 (smoke-grim4): `reach-match.txt` matches each flag to the bot's attacks within 1.5 s; 76 of 83 sit on
  a hit the bot itself measured at 2.6-2.95, most of them sprint-ins. `mirror-lag.txt` compares G4's view of G8 with
  G8's own logged position: on moving ticks the view equalled the foe's own position at the same tick (median 0.000),
  i.e. no interpolation at all. Cause: 26.3 picks an entity's interpolation in its constructor
  (SteppedInterpolationHandler.create: a handler on a client level, a server-side tracker otherwise), and the arena
  adds the foe during the settle, before `pvp <foe>` turns the mirror on, so the foe was built outside the client view
  and snapped to every move. HeadlessEntityTracker.createEntity now always builds in the client view. Test:
  HeadlessMirrorTest.aFoeAddedBeforeTheMirrorWasOnIsInterpolatedOnceItIs (fails on the old code: arrives at 0.75 at
  once). smoke-grim5 `mirror-lag.txt`: the view now lags the foe by 2 ticks (median 0.000 at lag 2, 0.563 at lag 0).

Evidence kept per run: ac.out, arena-sword.jsonl, gzipped fleet.out and the run's slice of the Paper log
(server.log.gz), and the fight logs the analysis used (smoke-grim3 G8, smoke-grim4 G4+G8, smoke-grim5 G4+G1).
`match_reach.py RUN` and `lag.py VIEW_LOG OWN_LOG` reproduce the two tables. Full suite after these fixes:
`gradlew-test.log` (2585 tests, 406 classes, BUILD SUCCESSFUL).

## Scale runs (50 bots, 10 minutes, Grim only)

Fleet: `./gradlew runHeadlessMulti -PmultiXmx=6g -PmultiArgs="--bots 50 --prefix G --host 127.0.0.1 --port 25566
--control-port 18085 --no-stdin --seconds 7200 --config-root R/config" -Dostinato.pvp.logdir=R/fights`, then
`python3 ac_run.py R 50 600 sword`. Paper -Xmx4g, max-players 80, same 4-core host as the fleet.

| Run | Code | Fights | Grim flags |
|---|---|---|---|
| scale-grim1 | b672528 | 1386 | 23 flags on 9 of 50 bots: AimModulo360 G7/G17/G50 right after the arena teleports; AntiKB 0.16 + Simulation G41; NoSlow 3 + Simulation 5 G49; Timer/TimerLimit/Simulation/NoSlow burst on G14/G43/G46 in one second (07:10:37) |
| scale-grim2 | + teleport yaw, self sprint bit | 1334 | 727 flags on all 50 bots, **all between 07:23:55 and 07:24:25** (first 30 s); none in the remaining 9.5 minutes |
| scale-grim3 | same code, arena started after 60 s of warm-up | 1413 | 459 flags: 339 in the first minute on all bots, then two bots (G30, G43) in endless Timer/Simulation streaks |
| scale-grim4 | + the tick after a teleport moves as vanilla's does | 1403 | **14 GroundSpoof, nothing else**, each on the arena's teleport of a bot that had just respawned |
| scale-grim5 | + same-dimension respawn keeps the chunks | 1417 | 260: a start burst on every bot at 08:20:32 (Timer 151, Simulation 56, TimerLimit 20, BadPacketsJ 10, NoSlow 5, AimDuplicateLook 3), then 9 GroundSpoof after respawns. Slow-tick log: 176-184 ms first-fight ticks |
| scale-grim6 | + -0.1 over a chunk the client lacks | 1415 | **4**: GroundSpoof 2 (G1 after a respawn, G7 on its death), AntiKB 0.2526 + Simulation on G7's killing blow. First-fight ticks 103-106 ms, no burst |
| scale-grim7 | + class preload, death screen, dead body coasts | 1278 | **6 GroundSpoof** in the arena, **0 slow ticks**. At join (before the arena) 11 Timer/TimerLimit after 200-250 ms ticks. 8 timeouts: the arena seated bots that were still dead (fix 14) |
| scale-grim8 | + tick loop before the logins, arena seats only living bots; **counted from fleet start**, packet logs on | 1325 | **0 at join**, 0 timeouts. 342 in one burst at the arena start (09:28:33-35) after 172-174 ms ticks on G44/G45, the first fights with every packet formatted for the packet log; then 3 in 9 minutes (the G40 death-tick case below). Not a clean run: see scale-grim9 |
| scale-grim9 | same code as grim8, **cold start, counted from fleet start**, no packet logs | 1344 | **7, all GroundSpoof "claimed false"**, each right after the arena's teleport of that bot (the open case below). 0 at join, no start burst, 0 timeouts. Slow ticks: G1 101 ms at join and 100 ms at arena start |

Fixes after scale-grim1:
- AimModulo360: a teleport's yaw was wrapped (Mth.wrapDegrees) where Entity.setYRot keeps it (400 stays 400), and a
  relative teleport resolved against the wrapped look. The accept and the next look then differed by 360. Now the
  teleport keeps the yaw continuous, the pitch is clamped as setXRot does, and every path that starts the movement sim
  seeds the first look from it (HeadlessMovement.startAt). Test:
  HeadlessPacketSequenceTest.aTeleportKeepsTheYawContinuousAsEntitySetYRotDoes.
- AntiKB 0.16 = 0.4 x 0.40 on G41: ClientPacketListener.handleSetEntityData assigns the server's shared flags to the
  LocalPlayer too, so the server's sprint bit for this player is the body's. The bot ignored it. Now
  HeadlessBot.dispatch hands it to HeadlessMovement.serverSprinting. Test:
  HeadlessPacketSequenceTest.theServersSprintBitForThisPlayerIsTheBodys.
- Diagnostics: HeadlessCombatInput.attack prints the first three side-effect exceptions per bot and any sprint hit
  that leaves the velocity unchanged. scale-grim2's fleet.out has none of either.

**Correction.** Commit 1f4785a put scale-grim2's burst down to JIT warm-up. scale-grim3 disproves that. It started
the arena after 60 s of warm-up (fleet tick 1224, 3.0 ms per tick) and still had the burst on every bot. An earlier
draft of this section (never committed) then blamed 50 ms of Timer accounting per teleport. That is also wrong for
26.3: Grim 2.3.75 sees TELEPORT_CONFIRM on 26.3, so it matches the teleport to that packet and counts both the old
bare ClientTickEnd and vanilla's teleport tick as one tick each. The causes, as measured:

- Fix 8, the tick after a teleport (vanilla parity; it ended the endless Timer/Simulation setback streaks of
  scale-grim3's G30 and G43). Vanilla (Minecraft.runTick) handles the queued packets, then ticks. handleMovePlayer
  only moves the player and sends the accept, so the same tick's LocalPlayer.tick moves and sends its position from
  the teleported pose. The bot skipped that tick's movement and sent only ClientTickEnd, a leftover from when packets
  were handled mid-tick (273bf39). Every Grim setback lost a tick of physics, so the next move disagreed again. Test:
  HeadlessPacketSequenceTest.theTickAfterATeleportMovesAsVanillaDoes (on the old code the tick sends only the accept
  and ClientTickEnd).
- The start burst: the first fight's class loading, made fleet-wide by the tick barrier. HeadlessTickScheduler now
  logs any bot tick over 100 ms. The first `pvp` tick of the first bot on each tick worker took 103-184 ms. The
  class-load log (-Xlog:class+load) shows the fight stack (PvpProcess, Combat*, scherzo, bombard, the movement and
  physics code they call, and their lambdas) loading inside that tick. The scheduler waits for every bot each tick, so
  all 50 bots stalled with it, then caught up in a burst. Grim's Timer allows 120 ms of drift (TimerA.drift):
  scale-grim5's 176-184 ms stalls flagged on every bot, scale-grim4's 137-146 ms and scale-grim6's 103-106 ms did not.
  The client builds Baritone, every process and the whole combat stack in its constructor, at game start; the headless
  bot builds the stack on its first fight (an idle bot carries none of it). Fix 11: HeadlessClassWarmup loads and
  links every Baritone class (main, api and headless source sets, not the mixin glue) once when the fleet starts,
  without running any static initialiser or creating bot state (2512 classes in 682 ms). Test:
  HeadlessClassWarmupTest.
- GroundSpoof "claimed false" after a respawn (scale-grim4 14, scale-grim5 9). Two differences from vanilla, both
  fixed:
  - Fix 9: ClientPacketListener.handleRespawn makes a new ClientLevel only when the dimension changes. A same-dimension
    respawn keeps the level and every chunk in it. The bot cleared its chunks on every respawn, and set no new
    dimension height. Test: HeadlessPacketSequenceTest.aRespawnKeepsTheChunksUnlessTheDimensionChanges. This is
    parity only: the server forgets every chunk of the old view when it respawns a player (ChunkMap.removeEntity
    sends ForgetLevelChunk for each; scale-grim7 fleet.out shows chunks=0 between "respawn requested" and the
    Respawn packet), so it was not what kept the pad from the bot.
  - Fix 10: over a chunk the client does not have, LivingEntity.travelInAir sets the vertical speed to -0.1 (0 at or
    below the world's minimum Y) instead of applying gravity (isClientSide && !hasChunkAt(posBelow)), then the 0.98
    drag. The arena teleports a freshly respawned bot to a pad whose chunk the server has not sent yet. PlayerSim
    applied gravity and the bot fell faster than any client. PlayerSim.World now has chunkLoaded/minY (defaults keep
    the client and every other caller unchanged) and the headless world answers from its chunk store
    (HeadlessSimWorld). Test: PlayerSimUnloadedChunkTest.
  scale-grim6 (fixes 9 and 10): 2 GroundSpoof in 1415 fights, against 14 and 9 before; scale-grim7 then had 6 in
  1278, so a cause remains (see Open).
- Fix 12, the death screen (scale-grim6's last flags: AntiKB 0.2526 + Simulation + GroundSpoof on G7 at "G7 was slain
  by G9", GroundSpoof on G1 at its arena teleport right after "G1 was slain by G14"). The bot sent PERFORM_RESPAWN in
  the tick the death packet arrived. With the immediate_respawn game rule off (as here), handlePlayerCombatKill opens
  the DeathScreen, whose button DeathScreen.tick enables when delayTicker reaches 20. No client respawns sooner, and
  meanwhile the dead LocalPlayer keeps ticking (the killing blow's knockback plays out) with no impulse or jump
  (LivingEntity.aiStep: isImmobile() is isDeadOrDying()). The bot now waits the 20 ticks unless the server sent
  IMMEDIATE_RESPAWN (or the Login packet's showDeathScreen is false), and a dead body only coasts. Tests:
  HeadlessPacketSequenceTest.aDeathWaitsForTheDeathScreensButton,
  HeadlessMovementTest.aDeadBodyOnlyCoastsWhateverTheKeys. This is parity, not the fix for G7's flags: the same
  death-tick case came back in scale-grim8 (see Open).
- Fix 13, the join burst (scale-grim7: 11 Timer/TimerLimit at join, before any arena). HeadlessMultiLauncher started
  the tick loop after the staggered logins (50 x 200 ms). Every bot's login, chunk and keep-alive packets queued for up
  to 10 s and were drained in its first ticks (213 chunks for the first bots): 200-250 ms ticks that the barrier passed
  on to every bot. A client's game loop runs from its first frame and handles each packet in the frame it arrives. The
  tick loop now starts before the first login.
- Fix 14, the arena seated a dead bot (scale-grim7: 8 timeouts of 120 s where scale-grim6 had none). The arena ends
  a match on the loser's death count, which comes from the kill packet, and seats the loser again. ArenaSeat.ready()
  read the bot's health, and the death's SetHealth(0) can come a server tick after the kill. Once the bot waited for
  the death screen, the arena could teleport it to its next pad while it was dead. Grim then set back every cancelled
  dead-player move, and the respawn put the bot at world spawn while its opponent waited on the pad until the
  timeout. HeadlessBot.isDead() now also covers the span from this player's PlayerCombatKill to the server's Respawn.
  This is an arena (test harness) fix: nothing the bot sends changes. Test:
  HeadlessPacketSequenceTest.aDeathWaitsForTheDeathScreensButton.

Open:
- AntiKB 0.2526 + Simulation 0.2526 + GroundSpoof "claimed true" on the killing blow: G7 in scale-grim6, G40 in
  scale-grim8 (one in about 1300 fights). `scale-grim8/G40-death-packets.txt`: the kill, then the knockback
  (vy 0.3608), arrive in tick 12807; the bot applies the velocity in that tick (dy +0.3608, as handleSetEntityMotion
  then aiStep would) and coasts with no input. Not yet explained. The packet log does not record SetHealth or
  Respawn, so it cannot show where Grim's isDead turned on.
- GroundSpoof "claimed false" on the arena's teleport of a just-respawned bot (scale-grim9 7, scale-grim7 6, scale-grim6 1: now the only Grim flag left; in scale-grim9 all 7 bots had died 1-2 s before, on the losing side of their last fight). The
  respawn makes the server forget every chunk of the old view (ChunkMap.removeEntity), so the far pad's chunk is
  never on the bot when the arena teleports it. The bot then falls at -0.1 a tick as a client does, while Grim
  predicts it standing on the pad. Next: a packet trace with SetHealth, Respawn and the chunk packets, to see whether
  the pad's chunk reached Grim's model before the bot.

Full suite with fixes 8-14: `gradlew-test-scale.log` (2596 tests, 408 classes, 26 skipped, BUILD SUCCESSFUL).

Next: Spartan, LightAntiCheat (+PacketEvents), NoCheatPlus (built from source).

debug1: two minutes with `grim consoledebug G1/G2` (predicted P vs actual A per tick). Open lead: Simulation flags
where P = 0.6 x A exactly, i.e. Grim applied the attacker's knockback-hit slow-down (Player.causeExtraKnockback) and
the bot did not. Grim forces it when it believes the attacker sprinted with charge > 0.9.

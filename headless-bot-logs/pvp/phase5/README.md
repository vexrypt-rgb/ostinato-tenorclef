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

scale-grim2's burst is load at start, not the fight code. The arena started at fleet tick 85 (4 s after the 50 bots
connected; average tick work 27.7 ms, first tick 458 ms). In scale-grim1 it started at tick 290 (9.1 ms). Every
bot flagged inside that window and none after it. Timer/TimerLimit (325) say the bots' packets came in bursts. GC
was not the cause: the largest pause in the window was 46 ms (`gc/`, `flags-summary.txt`). That leaves JIT warm-up
of 50 bots next to Paper on 4 cores. Catch-up after a stall is not wider than vanilla's.
- Vanilla's Minecraft.runTick runs the queued tasks once per frame, then up to 10 ticks (500 ms).
- HeadlessTickScheduler drains inbound packets before every tick and caps catch-up at 250 ms (MAX_CATCHUP_NANOS).

So a stalled bot sends smaller bursts than a stalled vanilla client would. Next run: start the arena after the fleet
is warm, and confirm zero flags past warm-up.

Next: Spartan, LightAntiCheat (+PacketEvents), NoCheatPlus (built from source).

debug1: two minutes with `grim consoledebug G1/G2` (predicted P vs actual A per tick). Open lead: Simulation flags
where P = 0.6 x A exactly, i.e. Grim applied the attacker's knockback-hit slow-down (Player.causeExtraKnockback) and
the bot did not. Grim forces it when it believes the attacker sprinted with charge > 0.9.

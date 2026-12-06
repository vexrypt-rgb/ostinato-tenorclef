# Phase 5: anticheat matrix (in progress)

Server: Paper 26.3 build 273 (sha256 2279e4e0...), offline, flat, Easy, mobs/time/weather off, bots not op.
Plugins (Modrinth, sha512-verified): GrimAC 2.3.75-f319e16, PacketEvents 2.14.0 (spigot), Spartan (Legacy) 4.0.9.0,
LightAntiCheat 1.2.6 (last release 2024-07, tagged up to 1.21; not yet tried on 26.3). NoCheatPlus is not on Modrinth.

Arena: `ac_run.py RUNDIR N SECONDS sword` (1v1, walled pads, sword/shield/iron/6 apples/2 healing potions kit),
fleet `--bots 10 --port 25566`, Grim `verbose.print-to-console: true` so every violation is in the server log.

| Run | Code | Fights | Grim flags by check |
|---|---|---|---|
| smoke-grim | 9ce922f | 61 | NoSlow 7538, BadPacketsJ 2622, Simulation 514, Reach 107, AimModulo 27, Timer 13, AntiKB 9, TimerLimit 4, Hitboxes 3 |
| smoke-grim2 | + the two fixes below | 90 | Simulation 829, NoSlow 173, Reach 116, Hitboxes 14, AntiKB 14 |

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

debug1: two minutes with `grim consoledebug G1/G2` (predicted P vs actual A per tick). Open lead: Simulation flags
where P = 0.6 x A exactly, i.e. Grim applied the attacker's knockback-hit slow-down (Player.causeExtraKnockback) and
the bot did not. Grim forces it when it believes the attacker sprinted with charge > 0.9.

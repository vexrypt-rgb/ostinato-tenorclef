# Combat theory for Ostinato and TenorClef (Minecraft 26.3, Java)

A model of how 26.3 PvP is won, per kit, written so that the heuristic bot (`PvpProcess`), the fleet autotuner
(`FleetSpsa`) and the gate model (`CombatGateModel`, `tools/train/train_gate.py`) can be built and trained on it.

Status: **first draft** (2026-12-07). Evidence lives under `headless-bot-logs/pvp/combat-theory/`.

## How to read this

Every claim carries one of these marks:

| Mark | Means |
|---|---|
| **[jar]** | Checked in the 26.3 game jar (Mojang-mapped, `javap` on the class named). The bytecode is not committed. |
| **[calc]** | Computed by `ostinato/tools/academy/combatcalc.py` from [jar] and [wiki] rules. |
| **[wiki]** | Minecraft Wiki, fetched 2026-12-07, not re-derived from the jar. |
| **[guide]** | A PvP guide or tutorial (sources at the end). A claim about technique, not about game rules. |
| **[run N]** | Measured in academy run N on this repository's headless fleet (Paper 26.3, Easy, no anticheat). |
| **[unverified]** | Not checked. Do not build on it without a test. |

The bot sends only what the vanilla client would send for the same keys and mouse. Every decision below is something
a player can do with keys and a mouse; nothing here needs a packet the client would not send.

## Part A. Shared fundamentals

### A1. The attack charge

- A weapon's charge refills over `T = 20 / attackSpeed` ticks: sword 12.5, diamond and netherite axe 20, mace 33.3,
  fist 5. **[wiki]**, mace speed (4 − 3.4 = 0.6) **[jar]** `MaceItem.DEFAULT_ATTACK_SPEED`.
- The game reads the charge as `s = getAttackStrengthScale(0.5)`, which is half a tick ahead of the value at the tick's
  start. Base damage is scaled by `0.2 + 0.8 s²`, enchantment damage (Sharpness) by `s`. **[jar]** `Player.attack`.
- **Crit and sprint knockback both need `s > 0.9`.** **[jar]** (`float 0.9f` compared once, the result used for both).
  The wiki's "84.8%" is an older figure. The bot already reads `scale(0.5)` (`CombatMelee.prepare`). The fight log
  records `scale(0)`, so in a log the threshold is `0.9 − 0.5/T`: 0.86 for a sword, 0.875 for an axe.
- A crit multiplies the base damage by 1.5 (before Sharpness is added). It needs: falling (`fallDistance > 0`), not on
  the ground, not on a ladder or vine, not in water, not riding, and **not sprinting**. **[jar]** `canCriticalAttack`.
  The wiki adds "not blind". **[wiki]**
- A swing that knocks back with the sprint bonus ends the attacker's sprint and multiplies its own velocity by
  (0.6, 1, 0.6). **[jar]** `Player.causeExtraKnockback`. So a second sprint-knockback hit needs a new sprint: that is
  the w-tap. It is also why hitting first in a trade helps: the one who hits second meets a foe that has already slowed
  itself. **[guide]** calls this hit selecting.
- After a hit, the target is immune for 10 ticks; a bigger hit inside the window deals only the difference. **[wiki]**
  A sword (12.5 ticks) never swings into it at full charge; a fast weapon or a second attacker can.

**Principle F1 (charge).** Below `s = 0.9` a swing loses the crit, the sprint knockback and, by `0.2 + 0.8 s²`, a large
part of its base damage: at `s = 0.8` a swing deals 71% of the base, against 100% at 1.0. A swing at `s` between 0.9
and 1.0 keeps the crit and costs at most 15% of the base. **Testable:** the share of swings with logged charge ≥ 0.86
(sword) should be near 1 for a strong player; `fightlog.py` reports it as `full`.

### A2. Damage through armour

`combatcalc.py` holds the arithmetic. Armour: `reduction = min(20, max(A/5, A − 4D/(min(T,20)+8))) / 25`, then
Protection's EPF (capped at 20, 4% a point) on what is left. **[wiki]** Explosions: `7P(i² + i) + 1` with
`i = (1 − d/2P) × exposure`, then `min(D/2 + 1, D)` on Easy. **[wiki]**

| Matchup | ground hit | crit | crit ÷ ground | hits to 20 HP (ground / crit) |
|---|---:|---:|---:|---|
| diamond sword vs iron | 3.78 | 6.41 | 1.69 | 6 / 4 |
| diamond axe vs iron | 5.22 | 9.04 | 1.73 | 4 / 3 |
| diamond sword S5 vs diamond P4 (pot) | 1.08 | 1.63 | 1.51 | 19 / 13 |
| same, with Strength II | 2.07 | 3.44 | 1.66 | 10 / 6 |
| netherite sword S5 vs netherite P4 (nethpot) | 1.14 | 1.73 | 1.52 | 18 / 12 |
| same, with Strength II | 2.06 | 3.39 | 1.65 | 10 / 6 |
| netherite axe S5 vs netherite P4 (smp) | 1.42 | 2.23 | 1.57 | 15 / 9 |

**[calc]**, at full charge, before absorption, healing and Fire Aspect.

**Principle F2 (crits).** In every melee kit a crit is worth 1.5 to 1.7 ground hits. A sword's charge (12.5 ticks) is
about one jump's airtime (**[guide]**: "the charge time is about the same as the time it takes to jump and land"), so a
crit chain costs no swings: in the sword mirror it kills in 4 hits where ground hits need 6. **Testable:** the crit
share of swings should predict the winner of a mirror; the fight logs give both.

**Principle F3 (Strength).** In Protection IV kits, Strength II roughly doubles a hit (pot: 1.08 to 2.07). One side with
Strength against one without is a two-to-one damage race. **Testable:** in pot and nethpot, the side with more Strength
uptime should win most fights. The fight log does not record effects yet (gap G-LOG-1).

### A3. Healing and the damage race

| Source | What it gives | Time | Notes |
|---|---|---|---|
| Golden apple | Absorption I (4) for 2 min, Regeneration II for 5 s | 32 ticks of eating | **[wiki]**; eating slows walking, a hit landed meanwhile still lands |
| Splash Instant Health II | 8 HP at the centre, falling linearly to 0 at 4 blocks from the hitbox | instant on landing | **[wiki]** |
| Totem of Undying | 1 HP, effects cleared, Regeneration II 45 s, Absorption II 5 s, Fire Resistance 40 s | instant | **[wiki]**; it only saves from a death while held in a hand |
| Regeneration II | 1 HP per 25 ticks | | **[wiki]** |

**Principle F4 (healing windows).** A heal is worth its time only if less damage lands during it than it gives back.
An apple costs 32 ticks: against a sword at full charge (one swing per 12.5 ticks) that is up to 3 swings; against an
axe up to 2. A splash costs about 1 tick of throwing plus the walk-back. So: splash inside reach, eat outside it.
**Testable:** damage taken during each eat (logged per tick) against the absorption and health it gave.

### A4. Shields and axes

- A raised shield blocks melee, projectiles and explosions from the front half (Java). It takes 5 ticks after raising
  before it blocks. **[wiki]**
- An axe hit on a raised shield disables every shield the holder has for **5.0 seconds (100 ticks)**. **[jar]**
  `Weapon.AXE_DISABLES_BLOCKING_FOR_SECONDS = 5.0`. The disable does not need full charge. **[guide]**
- Shield up means no swing: the holder trades its own damage for safety. Against a sword's 12.5-tick rhythm, a raise
  timed for the foe's swing (the bot's `shield.dueEarly/dueLate`) blocks one hit per cycle and costs a few ticks of charge.

**Principle F5 (axe vs shield).** Against an axe, a raised shield is a liability: the axe disables it in one hit and the
holder has spent its time with the shield up. **Testable:** in the smp and uhc kits, the ticks spent blocking against
the number of axe hits that met the shield, and damage taken in the 100 ticks after a disable.

### A5. Movement and spacing

- Sword and axe reach is 3 blocks (eye to hitbox); the spear's band is 2 to 4.5. **[wiki]**
- A knockback hit pushes the target away; the attacker slows itself (A1). The player who gets the first sprint-knockback
  hit in sets the spacing: the foe has to walk back in, and walking in is when it is hit again (the "combo"). **[guide]**
- Jumping as a hit lands reduces the horizontal knockback taken (the jump reset). **[guide]** The bot does it
  (`CombatMelee.exchange`, `hurtTime == hurtDuration - 1`).

**Principle F6 (first hit).** At equal health and kit, the fighter who deals the first damage should win more often
than half. **Testable:** `fightlog.py` reports "first-dmg-wins" per kit with a 95% interval.

### A6. Fight value and what a fight can teach

A decided mirror fight is one bit. A fight can say more than that: damage dealt and taken, swings at full charge, crits,
first hit, heals spent, totems popped, time low. Those are the signals the autotuner and the model can score a fight
on (Part D).

*(Parts B to E — per-kit theory, decisions mapped to stages, signals, priors and gaps — follow as the run-8 evidence comes in.)*

## Sources

- Minecraft Wiki, fetched 2026-12-07: Damage, Melee attack, Knockback, Shield, Armor, Explosion, Splash Potion, Potion,
  Mace, Wind Charge, Totem of Undying, Golden Apple, End Crystal, Respawn Anchor, Spear, Ender Pearl;
  Tutorial:PvP (Java Edition) and Tutorial:Combat (technique).
- Donut SMP wiki, "Crystal PVP"; mc-mod.net, "Crystal PvP mechanics explained"; Lunar Client, "Mastering modern combat".
- PvPTiers testing kits: as recorded in `docs/combat-academy.md` (fetched 2026-12-06). The site's pages could not be
  read again on 2026-12-07 (rendered by JavaScript only).
- Could not be read: 2b2t wiki "Crystal pvp" (403), a nethpot guide on Reddit (403).

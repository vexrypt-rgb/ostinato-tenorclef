# Combat theory for Ostinato and TenorClef (Minecraft 26.3, Java)

A model of how 26.3 PvP is won, per kit, written so that the heuristic bot (`PvpProcess`), the fleet autotuner
(`FleetSpsa`) and the gate model (`CombatGateModel`, `tools/train/train_gate.py`) can be built and trained on it.

Status: **first draft**, Parts A to E (2026-12-07). Run-8 numbers are from its first part (15:13 to 15:37 UTC). Evidence lives under `headless-bot-logs/pvp/combat-theory/`.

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

### A7. Difficulty and explosions

The academy ran on Easy up to run 8; from run 9 the explosive kits also train on Normal and Hard, each under its own learner context (`docs/combat-academy.md`, Difficulty). In 26.3 the server scales damage by difficulty only for damage types whose
`scaling` says so. Explosions (`explosion`, `player_explosion`, `bad_respawn_point`) scale **always**; melee
(`player_attack`) and the mace smash only when a non-player mob causes them. **[jar]** `Player.hurtServer` and the
datapack's `damage_type/*.json`. On Easy an explosion deals `min(D/2 + 1, D)` before armour, on Hard `1.5 D`.

| End crystal on netherite P4 (+ Blast Protection IV) | Easy | Normal | Hard |
|---|---:|---:|---:|
| 2 blocks | 3.15 | 9.40 | 16.42 |
| 4 blocks | 1.98 | 5.54 | 11.04 |

**[calc]**. So on Easy a crystal does a third of what it does on Normal, while a sword does the same. **Crystal and
anchor play learned on Easy does not carry over to Normal or Hard servers**: a crystal bot trained here learns to
value melee and healing more than it should elsewhere. Every crystal number in this document is for Easy.

### A8. Natural regeneration (a kit without heals)

With a full food bar and saturation left, the server heals `min(saturation, 6) / 6` every 10 ticks and spends that
much saturation ×4 in exhaustion; with food ≥ 18 and no saturation, 1 HP every 80 ticks. **[jar]**
`FoodData.tick`. A player who spawns with 5 saturation gets back about 3 HP in the first 2 s of rest, then 1 HP per
4 s. So in the sword and axe kits (no food, no apples), running away buys about 3 HP, and only if the foe does not
follow.

## Part B. The kits

Each kit below gives: what wins (principles, testable), the decisions and where the bot makes them (Part C has the
full map), and what run 8 shows. "Pairs" are fights where both bots' logs were found and one side won: the winner's
value is compared with the loser's, and the interval is the 95% Wilson interval of "the winner's value was higher".

### B1. Sword (`sword.diamond@iron` mirror)

Ground hit 3.78, crit 6.41: six ground hits or four crits kill. **[calc]** A fight lasts 78 ticks (median, run 8).

- **S1. Full charge.** Swing at `s > 0.9` only (F1). The bot does: 98% of swings are at full charge (run 8, 1,485
  logs).
- **S2. Crits.** Four crits kill where six ground hits do (F2). But in run 8 the winner's crit share was higher in only
  232 of 491 pairs (0.47, interval 0.43 to 0.52): **not significant**. Between these two bots, crits do not decide the
  sword mirror; both crit about 30% of swings, and a crit jump costs reach and timing. Untested: whether a higher crit
  share (a better jump timing) would.
- **S3. First hit.** F6 does not hold here: the side that dealt the first damage won 685 of 1,336 (0.51, interval 0.49
  to 0.54), not significant. In a six-hit fight the first hit is one of many.
- **S4. Running away.** The bot runs (`flee`) at ≤ 6 HP when it cannot heal and the foe has more than 6. Run 8: 15.5%
  of all sword ticks are `flee`; the loser had more flee ticks than the winner in 385 of 412 pairs. That is expected
  (the losing side is the one low on health), so it says nothing about whether fleeing helps. A8 says fleeing gains at
  most about 3 HP, and only against a foe that does not follow. **Testable** by an A/B with flee off in kits without
  heals (gap G3). **Tested [run ab-noflee-1, -2]:** flee off won the axe mirror 419 of 700 (0.60, 95% 0.56 to 0.63) and
  made no difference in the sword mirror (152 of 300, not significant). Fleeing is now off by default.

### B2. Axe (`axe.diamond@iron` mirror)

Ground 5.22, crit 9.04: four ground hits or three crits. The charge takes 20 ticks.

- **X1. Crits decide the axe mirror.** Run 8: the winner's crit share was higher in 310 of 424 pairs (0.73, interval
  0.69 to 0.77). But the bot crits on only 9% of axe swings (sword: 30%).
- **X2. Where the axe crits go.** A jump on flat ground peaks on tick 5 or 6, falls on ticks 7 to 11 and lands on
  tick 12 **[calc]** (jump speed 0.42, gravity 0.08, drag 0.98 a tick **[wiki]**). An axe gains 0.05 of charge a tick,
  so a jump started at charge 0.55 or more has `s > 0.9` all through the fall. The bot jumps an axe at
  `max(jumpCharge, 1 − 6/20) = 0.70` (`CombatMelee`): on time, 3 ticks later than it needs. The jump is not the
  problem. In 400 run-8 axe fights, 1,380 of 1,522 swings were made off the ground, almost all on a knockback rather than
  after the bot's own jump (only 324 within 12 ticks of a `jump`), and 437 of them while sprinting, which can never crit.
  `fightlog.py`'s crit share (charge, falling, not sprinting) is an approximation from the log.
  **Hypothesis (G2):** the swings taken airborne after a knockback (`CombatMelee`: "knocked airborne without a crit set
  up") go on the way up, or still sprinting; waiting for the fall with the sprint dropped would make crits of some.
  **Testable:** crit share and win rate with that swing held to the fall, A/B in the axe mirror.

### B3. Shield and axe (`uhc@iron`, `ranked:smp`)

- **H1.** An axe hit disables the shield for 100 ticks (F5, **[jar]**). Against an axe, raising the shield gives the
  axe a free disable and then a free 100 ticks.
- **H2.** Against a sword, a raise timed for the foe's swing blocks one hit per 12.5 ticks and costs charge time
  (`shield.*`). In `smp`, blocking ticks (`blockHold`, `blockDue`, `blockRaise`) are 9.6% of the bot's ticks; in `uhc`,
  15.5%.
- **H3.** `smp` winners landed more of their swings: 79 of 116 pairs (0.68, interval 0.59 to 0.76), and swung at full
  charge more: 73 of 113 (0.65, interval 0.55 to 0.73). Swing timing matters more than crits here (crits 67 of 115,
  0.58, interval 0.49 to 0.67).
- **UHC was broken until fix 1** (`headless-bot-logs/pvp/combat-theory/fixes/`): a bot that touched lava stopped
  fighting. No UHC result from run 7 or the first part of run 8 says anything about UHC play.

### B4. Pot (`ranked:pot`)

Diamond sword S5 against diamond P4: 1.08 a ground hit, 2.07 with Strength II. **[calc]** 24 splash Instant Health
II, 3 each of Strength II, Speed II and Regeneration I.

- **P1. Strength decides.** With Strength II one side's hits are worth twice the other's (F3). **Testable** once the
  log records effects (G-LOG-1).
- **P2. Splash in reach, at your own feet.** A splash heals 8 at the centre, falling to 0 at 4 blocks **[wiki]**; the
  bot's `pots.healAt` (9, range 5 to 15) sets when.
- **P3. Fights are long.** Median 2,459 ticks (123 s) in run 8; in run 7, 15-9-0 model vs bot. The long fight is what
  makes whole-fight numbers slow to tune (Part E).

### B5. Nethpot (`ranked:nethpot`)

Netherite sword S5 FA2 against netherite P4: 1.14 a ground hit, 1.73 a crit; 2.06 and 3.39 with Strength II. 64
golden apples, 3 totems, 15 healing and 6 Strength splashes, XP bottles.

- **N1. Without Strength the fight cannot end.** A golden apple gives Absorption I (4) for 2 min and Regeneration II
  (1 HP per 25 ticks for 5 s) **[wiki]**; absorption does not stack, so a fighter who eats each time its absorption is
  broken holds about 4 HP per 32-tick bite plus 0.8 HP/s. Against unbuffed hits (about 2.3 HP/s at one swing per 12.5
  ticks, crits and ground hits mixed, plus Fire Aspect's 1 HP/s) that is roughly even. **[calc]**, with the
  assumptions stated. Run 8 agrees: nethpot fights last a median of 2,924 ticks (146 s), and the bot eats on 19.9% of
  its ticks, 20 apples a fight. Run 7 timed out 38% of nethpot tune fights.
- **N2. So the decision that ends a nethpot fight is Strength uptime and crit chains under it.** With Strength II and
  crits, 3.39 a hit beats the heal rate. **Testable:** Strength uptime and damage dealt per 100 ticks of uptime
  (needs G-LOG-1).
- **N3. Totems are lives.** The fight is won by spending the foe's totems; `totems.wantAt` and `handAt` set when the
  bot holds one.

### B6. Mace (`ranked:mace`)

Mace base 5, attack speed 0.6 (33 ticks to charge). Smash bonus by fall height: +4 a block up to 3, +2 a block to 8,
+1 a block beyond **[jar]** `MaceItem`; Density adds per block, Breach lowers armour. On netherite P4, Breach III beats
Density IV below about 7 blocks of fall, Density above. **[calc]**

- **M1. Height is damage.** A smash at 5 blocks deals 6 to 7, at 12 blocks 14 with Density **[calc]**. The wind-charge
  hop sets the height; the kit's two maces are for two heights: pick Breach for short hops, Density for long falls.
  **Testable:** fall height at each smash and which mace swung (the log has the item and vy; G-LOG-2 adds height).
- **M2. A missed smash costs the charge** (33 ticks); `mace.missCool`, `hitCool` set the wait.
- **M3.** Run 7: model 8-16 against the bot, and the mace learner ran 256 pairs with 4 tests and no verdict: each
  mace fight is long (median 1,321 ticks in run 8), so a pair costs two long fights.
- **M4. A breach slam must be followed by the mace.** Against a raised shield the dive swings the axe first (an axe
  hit on a blocking shield disables it for 5 s **[jar]** `Player.blockUsingItem`, `Weapon.disableBlockingForSeconds`).
  The smash's fall bonus is added after the charge scales the hit **[jar]** `Player.attack`, so the mace is worth
  swinging at any charge once the shield is down. **[run 8]** In 324 mace logs: 625 breach hits, 590 of them from in
  front of the shield; the shield read down within 3 ticks after 593. The mace swung after 2. The swaps zero the charge
  and the landing gate (`mace.landingCharge` ≥ 0.2) does not open before the ground
  (`headless-bot-logs/pvp/combat-theory/mace`). **Testable:** A/B trait `breachfollow` (gap G7).

### B7. Crystal (`ranked:crystal.lt`, `.ht`)

On Easy (A7) a crystal at 2 blocks deals 3.15 to a netherite P4 player, a third of Normal. The crystal kits beat every
other kit in run 7 (kit vs kit) and lost to the bot when the model drove them (4-11-1 and 3-13-0).

- **C1. Eating stops crystal play.** While a golden apple is eaten (32 ticks) the use key is busy and no crystal is
  placed. The bot eats whenever its absorption is gone and health ≤ 16 (≤ 12 with anchors, `CombatSurvival.tend`):
  in run 8 crystal bots spent 21.9% of their ticks eating (benchmark: 29%), 6.7 apples a fight. **Testable:** crystal
  damage dealt per 100 ticks against the share of ticks eating, by fight (gap G5).
- **C2.** On Easy a crystal fight between two eaters has the nethpot problem (N1): a crystal at 2 blocks (3.15) a
  second or so against a heal of about 4 per bite.

### B8. Matchups (kit against kit)

Run 7 kit-against-kit fights (4 each): every ranked kit beat the plain `sword`, `axe` and `uhc` kits; crystal beat
everything; mace beat smp and pot; nethpot beat pot and smp. These are gear, not play: the kits are unequal by
design. They are useful as checks (a ranked kit that loses to `sword.diamond@iron` is broken), not as training signal.

## Part C. Decisions and where the bot makes them

| Decision | Where | Setting (autotuned: **T**) | Theory |
|---|---|---|---|
| Swing from the ground at what charge | `CombatMelee` | `melee.duelCharge` **T** (0.9 to 1.0) | F1: never under 0.9 |
| Jump for a crit at what charge | `CombatMelee` | `melee.jumpCharge` **T**, `critCharge` **T** | X2 |
| Swing when knocked airborne | `CombatMelee` | fixed (charge ≥ 0.95, rising or falling) | X2, G2 |
| W-tap after a sprint hit | `CombatMelee`, `CombatMovement.wtap` | fixed (1 to 2 ticks) | A1 |
| Hold a swing for the foe to swing first | `CombatMelee` | `melee.hitSelect` **T** (off at base) | A1, S3 |
| Step out of reach while charging | `CombatMelee` | `melee.duelSpace`, `spaceCharge`, `spaceAny` **T** | A5 |
| Wait for a shield to drop | `CombatMelee` | `melee.shieldWait` **T** | H1, H2 |
| Raise and hold the shield | `CombatShield` (`guard`, `dive`) | `shield.*` **T** | H2 |
| Jump reset on a hit taken | `CombatMovement` | fixed | A5 |
| Strafe direction and length | `CombatMovement` | fixed (random 10 to 30 ticks) | missing: no theory, no setting |
| Run away when low | `PvpProcess` (`flee`) | off by default since the G3 A/B; academy trait `flee` | S4, A8 |
| Eat a golden apple | `CombatSurvival.tend` (`eat`) | `heal.eatNear`, `eatFar`, `eatSafe`, `keep` **T** (whole fight) | N1, C1 |
| Splash healing | `CombatPotions.heal` (`heal`) | `pots.healAt` **T** (whole fight), `pots.gap` | P2 |
| Drink or splash Strength, Speed | `CombatPotions.boost` (`boost`) | `pots.boostDist`, `renewTicks` | P1, N2 |
| Mend armour with XP | `CombatMending` (`mend`, `leave`) | `mend.*` | missing theory |
| Hold a totem | `CombatSurvival` | `totems.wantAt`, `handAt` **T** (whole fight) | N3 |
| Mace dive, smash, wind hop | `CombatMace`, `CombatWind` (`dive`, `clutch`) | `mace.*` **T** | M1, M2 |
| Which mace (Breach or Density) | — | **missing** | M1 |
| Place and break crystals, anchors | `CombatExplosives` (`crystal`, `clear`) | fixed | C1, C2 |
| Lava, water, cobwebs | `CombatBuckets` (`lava`, `water`) | `buckets.*` | H-UHC |
| Pearl | `CombatPearl` | `pearls.*`, `pearls.keep` **T** | — |

**Missing from the bot:** a choice between the two maces by fall height (M1); a strafe that answers the foe (it is
random); eating that accounts for what eating costs in damage not dealt (C1).

## Part D. Signals for the autotuner and the model

What a fight can measure, all from the fight log (`tools/academy/fightlog.py`) unless marked:

| Signal | Kits | Why (principle) |
|---|---|---|
| Result, by the server's count (fix 2) | all | the label |
| Damage dealt minus taken, per 100 ticks | all | a graded result: a fight that ends at the time limit still has one |
| Crit share of swings | axe, smp, mace | X1, H3 |
| Full-charge share, landed share | smp, sword | F1, H3 |
| Strength uptime; damage under Strength | pot, nethpot | P1, N2 (needs G-LOG-1) |
| Ticks eating and the damage dealt meanwhile | nethpot, crystal, mace | N1, C1 |
| Totems popped (own, foe's) | nethpot, smp, crystal | N3 |
| Fall height at a smash, mace used | mace | M1 (needs G-LOG-2) |
| Shield disables taken, damage in the 100 ticks after | uhc, smp | H1 |

For the gate model (`CombatFeatures`, 38 features): today it learns to copy which stage the heuristic picks
(behaviour cloning), so at best it matches the heuristic. A label from what happened next (the damage difference over
the next 40 ticks, Part E) lets it learn when a stage pays.

## Part E. Priors, gaps and what to try first

### Priors for the autotuned numbers

| Number | Base, range today | Prior from the theory | Source |
|---|---|---|---|
| `melee.duelCharge` | 0.90, 0.90 to 1.00 | keep the floor at 0.90; 0.90 to 0.95 costs at most 9% of base damage | F1 **[jar]** |
| `melee.critCharge` | 0.90, 0.90 to 1.00 | same as duelCharge | F1 |
| `melee.jumpCharge` | 0.55, 0.45 to 0.75 | the sword (0.08 a tick) reaches 0.9 in the fall from any start ≥ 0.02; a range under 0.55 is not dead for it, but the code's floor for slow weapons makes it dead for axe and mace | X2 **[calc]** |
| `heal.eatNear` | 9, 5 to 15 | nethpot: N1 says eating is free healing only when the foe is not Strength-buffed | N1 |
| `pots.healAt` | 9, 5 to 15 | a splash heals up to 8: under 12 a splash is never wasted | P2 **[wiki]** |
| `mace.smashCharge` | 0.60, 0.30 to 0.99 | the smash bonus is not scaled by charge **[unverified]**; the base 5 is | M2 |
| `shield.*` | — | against an axe, no raise (H1) | **[jar]** |

### Gaps, ranked by expected gain

Ranked by how many fights each one wastes or corrupts in run 8, then by how cheap the test is.

| # | Gap | Evidence | Expected gain | Test |
|---|---|---|---|---|
| G1 | UHC bots stopped fighting in lava | 234 crashes in 192 UHC matches, run 8 (fix 1) | every UHC fight | fixed; measure after |
| G0 | Fight logs and dataset said "lost" for deaths | 683 of 885 decided fights (fix 2) | every dataset and log analysis | fixed |
| G2 | Axe crits too rare: airborne swings go up or sprinting | crit share 9%; 1,380 of 1,522 swings airborne; crits decide the axe mirror (0.73) | axe mirror, the axe half of uhc and smp | A/B `aircrit`: crit share 5% to 16%, but sprint hits fell; won 269 of 509 (0.53, 95% 0.49 to 0.57): **not significant**, kept off |
| G4 | Whole-fight numbers tuned in short fights | sword, pot, nethpot share one learner; smp and uhc share one | the slowest tests in the run | kit contexts (Part 3, candidate 1) |
| G6 | Long kits: few verdicts | mace 256 pairs, 4 tests, no verdict (run 7) | mace, nethpot | graded fight score; shorter limits |
| G3 | Flee in kits without heals | 15.5% of sword ticks; A8 says ≤ 3 HP | sword, axe | A/B `noflee`: axe 184 of 300 and 235 of 400 (0.60 together, 95% 0.56 to 0.63), sword 152 of 300 (n.s.): **flee is now off by default** |
| G5 | Crystal eats instead of placing | 22 to 29% of ticks eating | crystal | A/B `cryeat` (apple line 16 to 10): 112 of 200 (0.56, 95% 0.49 to 0.63): **not significant**, kept off; eating hardly moved (36.6% to 34.0% of ticks): the general health lines drive it |
| G8 | Strength lapses in nethpot: renewed only from 5.5 blocks | mean distance 3.3; 2.3 a landed hit (run 8) | nethpot, pot | A/B `boostnear`: 93 of 140 (0.66, 95% 0.58 to 0.74, p = 0.0001), Strength 60% to 76% of ticks; replicated 85 of 142 (0.60, p = 0.023): **now the default** |
| G-LOG-1 | No effects in the log | — | pot, nethpot | done: `@tick eff` note lines |
| G7 | Breach slam not followed by the mace | 625 breach hits, 2 mace swings after (M4) | mace mirror, every shield the mace meets | A/B `breachfollow`: 63 of 98 (0.64, 95% 0.54 to 0.73, p = 0.006); replication 69 of 116 (p = 0.051), third run 64 of 121 (p = 0.59); 196 of 335 (0.585) together: **kept off** (one run in three significant); `breacharm` no effect |
| G-LOG-2 | No fall height at a smash | — | mace | not needed: the height is read from the tick lines (`mace/breach.py`) |


## Sources

- Minecraft Wiki, fetched 2026-12-07: Damage, Melee attack, Knockback, Shield, Armor, Explosion, Splash Potion, Potion,
  Mace, Wind Charge, Totem of Undying, Golden Apple, End Crystal, Respawn Anchor, Spear, Ender Pearl;
  Tutorial:PvP (Java Edition) and Tutorial:Combat (technique).
- Donut SMP wiki, "Crystal PVP"; mc-mod.net, "Crystal PvP mechanics explained"; Lunar Client, "Mastering modern combat".
- PvPTiers testing kits: as recorded in `docs/combat-academy.md` (fetched 2026-12-06). The site's pages could not be
  read again on 2026-12-07 (rendered by JavaScript only).
- Could not be read: 2b2t wiki "Crystal pvp" (403), a nethpot guide on Reddit (403).

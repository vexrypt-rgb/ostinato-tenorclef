# Mace dive hits swallowed by an inventory swap

## What was wrong

In train-1v1-2, only about 31% of mace dive attacks registered. Attacks made on the ground registered about 93% of the time.

Each tick line's `A` event marks a tick on which the fight pressed attack (`PvpProcess.Hands.attacked`). It does not mean an attack packet went out.

On the tick a dive's hit was clicked, `CombatMace` also asked for the shield back in the offhand (`inv.toOffhand(me, SHIELD)` after `hands.hit`). `CombatInventory.invClicks` opened the inventory screen on that same tick.

A screen releases every key, and vanilla runs `handleKeybinds` only when no screen is open. This applies to `HeadlessCombatInput.flush` and to the client's `ControlInput.flush` alike. So the press never became a click, and no `ServerboundAttack` was sent.

In the logs, these ticks are the rows that carry both `A` and `scr=InventoryScreen`.

## The fix (shared code)

- `ICombatInput.clickPending()` reports an attack or use press that has not been handled yet:
  - headless: `attackPulse || usePulse` before `flush`;
  - client: `ControlInput.clickPending()`.
- `CombatInventory.invClicks` opens the screen only when no screen is open and no click is pending. Otherwise the swap waits for a later tick on which the fight asks again.

Tests:
- `CombatInventorySwapTest`: both tests fail without the fix.
- `HeadlessCombatInputTest.aScreenOpenedOnTheTickOfAClickSwallowsIt`.

## Numbers

`divestats.py` buckets every `A` tick by (kind, main hand, screen open on that tick, registered).

- kind:
  - dive = airborne with vy < -0.3;
  - air = other airborne ticks;
  - ground.
- registered = an `X` (hurt flash) or `H` (health drop) within the next 3 ticks.

Before, on 85 mace fight logs from train-1v1-2. The command was run from the scratchpad `acad/` directory:

```
find fights -name 'fight-*.log.gz' -newermt @1796583092 | sort > run2-all.txt
xargs zgrep -l "^#me .*h0=1xmace\|^#me .*mainhand=mace" < run2-all.txt > run2-mace.txt
python3 divestats.py $(cat run2-mace.txt)
```

Output: `before-train-1v1-2.txt`.

| bucket | registered | lost |
|---|---|---|
| dive, mace, screen opened on the tick | 4 | 1712 |
| dive, mace, no screen | 95 | 65 |
| ground, sword, no screen | 478 | 1 |

`logs/fight-20261206-194509-G15-47-G5.log.gz` shows the pattern. At ticks 911 and 1020, the bot is falling at vy -1.0, 1.3 to 2.7 blocks from a grounded, unblocking target. Each tick shows `dec=mace kE|A` and `scr=InventoryScreen`, and there's no hurt flash afterwards.

After: see `after-*.txt`, from the first run on the fixed build.

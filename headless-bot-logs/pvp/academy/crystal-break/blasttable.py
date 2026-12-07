#!/usr/bin/env python3
"""A crystal (power 6) on flat ground, full exposure, against the ranked crystal kits' armour: netherite (armour 20,
toughness 12), Protection IV on three pieces and Blast Protection IV on the legs (20 points against an explosion, the
cap). Vanilla's order: ServerExplosion damage, Player.hurtServer difficulty scaling (explosions scale "always", a
player's melee does not), CombatRules armour, then the protection points. Also a sharpness V netherite sword hit."""
def raw(dist, power=6):
    d = dist / (power * 2); e = 1 - d
    return (e * e + e) / 2 * 7 * power * 2 + 1 if d <= 1 else 0
def diff(x, k): return {'easy': min(x / 2 + 1, x), 'normal': x, 'hard': x * 1.5}[k]
def armour(x, a=20, t=12):
    g = min(max(a - x / (2 + t / 4), a * 0.2), 20); return x * (1 - g / 25)
def magic(x, points): return x * (1 - min(points, 20) / 25)
print("crystal blast taken, by distance from the crystal to the feet")
print("dist   easy  normal    hard")
for dist in [0, 0.5, 1, 1.5, 2, 2.5, 3, 4, 5]:
    print(f"{dist:4}", *[f"{magic(armour(diff(raw(dist), k)), 20):7.2f}" for k in ['easy', 'normal', 'hard']])
for name, dmg in [("sword, full charge", 8 + 3), ("sword, crit", 8 * 1.5 + 3)]:
    print(f"{name}: {magic(armour(dmg), 12):.2f} (any difficulty)")

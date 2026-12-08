#!/usr/bin/env python3
"""Damage arithmetic for the combat theory, from vanilla 26.3 rules.

Checked against the 26.3 jar (javap, not committed): Player.attack scales base damage by 0.2 + 0.8*s^2 with
s = getAttackStrengthScale(0.5), enchantment damage by s, gates crit and sprint knockback on s > 0.9, and multiplies
a crit by 1.5 (before enchantment damage is added). MaceItem: smash bonus over 1.5 blocks of fall is 4f up to 3, 12 + 2(f-3)
up to 8, 22 + (f-8) beyond (Density adds per block; Breach lowers armour). Weapon.AXE_DISABLES_BLOCKING_FOR_SECONDS = 5.0.
From the Minecraft Wiki (Armor, Explosion, Potion pages, fetched 2026-12-07), not re-derived from bytecode:
armour reduction min(20, max(A/5, A - 4D/(min(T,20)+8)))/25; protection EPF capped at 20, 4% per point;
explosion damage 7P(i^2+i)+1 with i = (1 - d/2P)*exposure, Easy = min(D/2+1, D); Strength adds 3 per level.

Usage: combatcalc.py          prints the hits-to-kill table the theory quotes
"""
import math

ARMOUR = {  # full set: (armour points, toughness, knockback resistance)
    "none": (0, 0, 0.0), "leather": (7, 0, 0.0), "iron": (15, 0, 0.0), "diamond": (20, 8, 0.0), "netherite": (20, 12, 0.4),
}
WEAPON = {  # base damage including the player's 1, attack speed
    "diamond_sword": (7, 1.6), "netherite_sword": (8, 1.6), "diamond_axe": (9, 1.0), "netherite_axe": (10, 1.0),
    "mace": (6, 0.6), "fist": (1, 4.0),
}


def sharpness(level):
    return 0 if level <= 0 else 0.5 * level + 0.5


def armour_reduce(dmg, armour, tough, breach=0):
    a = armour * max(0.0, 1 - 0.15 * breach)
    r = min(20.0, max(a / 5, a - 4 * dmg / (min(tough, 20) + 8))) / 25
    return dmg * (1 - r)


def epf_reduce(dmg, epf):
    return dmg * (1 - min(20, epf) / 25)


def melee(weapon, armour="iron", prot=0, sharp=0, strength=0, crit=False, charge=1.0, smash_fall=0.0, density=0, breach=0):
    base, _ = WEAPON[weapon]
    base += 3 * strength
    s = charge
    d = base * (0.2 + 0.8 * s * s)
    if crit and s > 0.9:
        d *= 1.5
    if weapon == "mace" and smash_fall > 1.5:
        f = smash_fall
        bonus = 4 * f if f <= 3 else 12 + 2 * (f - 3) if f <= 8 else 22 + (f - 8)
        d += bonus + 0.5 * density * f
    d += sharpness(sharp) * s
    a, t, _ = ARMOUR[armour]
    return epf_reduce(armour_reduce(d, a, t, breach), prot)


def blast(power, dist, armour="netherite", epf=20, difficulty="easy", exposure=1.0):
    i = (1 - dist / (2 * power)) * exposure
    if i <= 0:
        return 0.0
    d = 7 * power * (i * i + i) + 1
    if difficulty == "easy":
        d = min(d / 2 + 1, d)
    elif difficulty == "hard":
        d *= 1.5
    a, t, _ = ARMOUR[armour]
    return epf_reduce(armour_reduce(d, a, t), epf)


def hits_to(hp, per):
    return math.ceil(hp / per) if per > 0 else float("inf")


def table():
    rows = [
        ("sword mirror: diamond sword vs iron", dict(weapon="diamond_sword", armour="iron")),
        ("axe mirror: diamond axe vs iron", dict(weapon="diamond_axe", armour="iron")),
        ("pot: diamond sword S5 vs diamond P4", dict(weapon="diamond_sword", armour="diamond", prot=16, sharp=5)),
        ("pot + Strength II", dict(weapon="diamond_sword", armour="diamond", prot=16, sharp=5, strength=2)),
        ("nethpot: netherite sword S5 vs netherite P4", dict(weapon="netherite_sword", armour="netherite", prot=16, sharp=5)),
        ("nethpot + Strength II", dict(weapon="netherite_sword", armour="netherite", prot=16, sharp=5, strength=2)),
        ("smp: netherite axe S5 vs netherite P4", dict(weapon="netherite_axe", armour="netherite", prot=16, sharp=5)),
        ("smp: netherite sword S5 vs netherite P4", dict(weapon="netherite_sword", armour="netherite", prot=16, sharp=5)),
    ]
    print("%-44s %6s %6s %6s  %s" % ("matchup", "ground", "crit", "ratio", "hits to 20 (ground/crit), seconds at full charge"))
    for name, kw in rows:
        g, c = melee(**kw), melee(crit=True, **kw)
        period = 20 / WEAPON[kw["weapon"]][1] / 20
        hg, hc = hits_to(20, g), hits_to(20, c)
        print("%-44s %6.2f %6.2f %6.2f  %d/%d, %.1f/%.1f s" % (name, g, c, c / g, hg, hc, hg * period, hc * period))
    print()
    print("mace (density 4 / breach 3) on netherite P4, by fall height:")
    for f in (2, 3, 5, 8, 12, 20):
        dn = melee("mace", "netherite", prot=16, smash_fall=f, density=4, crit=True)
        br = melee("mace", "netherite", prot=16, smash_fall=f, breach=3, crit=True)
        print("  fall %4.1f: density %5.2f  breach %5.2f" % (f, dn, br))
    print()
    print("end crystal (power 6) on netherite, EPF 20 (P4 x3 + one Blast Protection IV), by distance:")
    for d in (1, 2, 3, 4, 6, 8):
        print("  %d blocks: easy %5.2f  normal %5.2f  hard %5.2f" % (
            d, blast(6, d), blast(6, d, difficulty="normal"), blast(6, d, difficulty="hard")))
    print("respawn anchor (power 5) at 2 blocks: easy %.2f normal %.2f" % (blast(5, 2), blast(5, 2, difficulty="normal")))


if __name__ == "__main__":
    table()

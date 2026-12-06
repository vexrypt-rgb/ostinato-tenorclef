/*
 * Ostinato: every PvP kit the academy can hand out. New file.
 */
package baritone.headless;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Ostinato: the kits the arena and the academy hand out, by name: {@code family[.tier][@armor]}. {@code sword.netherite@diamond}
 * is a netherite sword in diamond armour; {@code mace@iron} a mace and wind charges in iron; {@code uhc} the UHC kit in
 * the default armour. Patterns pick many: {@code sword.*} every sword tier, {@code *@netherite} every family in netherite,
 * {@code sword.diamond@*} every armour tier, {@code all} every family at every tier it has (default armour), and
 * {@code everything} every family, tier and armour.
 * <p>
 * A kit is a list of admin commands for one fighter ({@code {p}}: its name): clear, heal, feed, then one
 * {@code item replace entity {p} <slot> with <item> [count]} per item, so a kit given again replaces the last one whatever
 * was used up or dropped. Nothing here is per bot or mutable: the catalogue is a pure function of the name.
 * <p>
 * Elytra kits are left out: the arena's barrier walls are 4 high, and a glide would leave the pad.
 * <p>
 * Ranked kits ({@code ranked:<name>}, see {@link #RANKED}) are fixed, enchanted kits copied from a competitive tier list
 * (PvPTiers' published testing kits, fetched 2026-12-06): {@code ranked:pot}, {@code ranked:nethpot}, {@code ranked:smp},
 * {@code ranked:mace}, {@code ranked:crystal.lt} and {@code ranked:crystal.ht}. Their armour is part of the kit, so they
 * take no {@code @armour}; {@code ranked} (or {@code ranked:*}) picks them all.
 */
public final class KitCatalogue {

    /** Material tiers, weakest first, as item id prefixes. */
    public static final List<String> TIERS = List.of("wooden", "stone", "copper", "iron", "golden", "diamond", "netherite");
    /** Armour tiers, lightest first; {@code none} is no armour. */
    public static final List<String> ARMOURS = List.of("none", "leather", "chainmail", "copper", "iron", "golden", "diamond", "netherite");
    public static final String DEFAULT_TIER = "diamond";
    public static final String DEFAULT_ARMOUR = "iron";

    /** A weapon family: whether it comes in tiers, and its items (a slot and an item, "{t}" the tier). */
    public record Family(String name, boolean tiered, String description, List<Item> items) {
    }

    /** One item of a kit: an {@code item replace} slot, an item (with components, if any) and a count. */
    public record Item(String slot, String item, int count) {
        public String command() {
            return "item replace entity {p} " + slot + " with " + item + (count > 1 ? " " + count : "");
        }

        /** The item id without its components. */
        public String id() {
            int b = item.indexOf('[');
            return b < 0 ? item : item.substring(0, b);
        }
    }

    /** A kit: its canonical name, family, tier (null when the family has none), armour, and its commands. */
    public record Kit(String name, String family, String tier, String armour, List<Item> items) {
        public Kit {
            items = List.copyOf(items);
        }

        public List<String> commands() {
            List<String> out = new ArrayList<>(List.of("clear {p}", "effect clear {p}", "effect give {p} instant_health 1 10",
                    "effect give {p} saturation 1 10"));
            for (Item i : items) out.add(i.command());
            return out;
        }

        /** The item ids a fighter holds once kitted (what a kit check looks for in the bot's inventory). */
        public Set<String> itemIds() {
            Set<String> out = new LinkedHashSet<>();
            for (Item i : items) out.add(i.id());
            return out;
        }

        public HeadlessArena.SideKit sideKit() {
            return new HeadlessArena.SideKit(name, commands(), itemIds());
        }
    }

    private static final String HEAL_II = "splash_potion[potion_contents={potion:\"minecraft:strong_healing\"}]";

    /** The prefix of the ranked kits' names. */
    public static final String RANKED_PREFIX = "ranked:";
    /** Ranked kits by name (without the prefix), in catalogue order. */
    private static final Map<String, Kit> RANKED = new LinkedHashMap<>();

    /** An item with enchantments, as the item argument writes them ({@code sharpness:5,unbreaking:3}). */
    static String ench(String item, String enchantments) {
        return item + "[enchantments={" + enchantments + "}]";
    }

    /** A potion ({@code potion}, {@code splash_potion}) of a vanilla potion type ({@code strong_strength}). */
    static String potion(String kind, String type) {
        return kind + "[potion_contents={potion:\"minecraft:" + type + "\"}]";
    }

    /** A ranked kit's contents in fill order: the hotbar first, then the main inventory; the offhand and armour apart. */
    private static final class Ranked {
        final List<String[]> fill = new ArrayList<>(); // {item, count}
        final List<Item> fixed = new ArrayList<>();

        Ranked add(String item, int count, int stacks) {
            for (int i = 0; i < stacks; i++) fill.add(new String[]{item, Integer.toString(count)});
            return this;
        }

        Ranked add(String item, int count) {
            return add(item, count, 1);
        }

        Ranked offhand(String item, int count) {
            fixed.add(new Item("weapon.offhand", item, count));
            return this;
        }

        Ranked armour(String material, String enchantments, String feetExtra, String legsInstead) {
            fixed.add(new Item("armor.head", ench(material + "_helmet", enchantments), 1));
            fixed.add(new Item("armor.chest", ench(material + "_chestplate", enchantments), 1));
            fixed.add(new Item("armor.legs", ench(material + "_leggings", legsInstead != null ? legsInstead : enchantments), 1));
            fixed.add(new Item("armor.feet", ench(material + "_boots", feetExtra != null ? enchantments + "," + feetExtra : enchantments), 1));
            return this;
        }

        Kit kit(String name, String armour) {
            if (fill.size() > 36) throw new IllegalStateException(name + ": " + fill.size() + " stacks do not fit 36 slots");
            List<Item> items = new ArrayList<>();
            for (int i = 0; i < fill.size(); i++) {
                String slot = i < 9 ? "hotbar." + i : "inventory." + (i - 9);
                items.add(new Item(slot, fill.get(i)[0], Integer.parseInt(fill.get(i)[1])));
            }
            items.addAll(fixed);
            return new Kit(RANKED_PREFIX + name, RANKED_PREFIX + name, null, armour, items);
        }
    }

    private static void ranked(Kit k) {
        RANKED.put(k.name().substring(RANKED_PREFIX.length()), k);
    }

    static {
        String strength2 = "strong_strength", speed2 = "strong_swiftness"; // II, 1:30
        // Pot: "Diamond Sword - Sharpness 5; Bow - Power 5, Punch 2; Diamond armour Protection 4, Unbreaking 3;
        // 24 Instant Health II; 3 each Strength II, Speed II (90 s), Regeneration I (90 s); 20 steak". The bow has no
        // arrows in the published list: 64 go in the offhand (the hotbar and inventory are full).
        Ranked pot = new Ranked()
                .add(ench("diamond_sword", "sharpness:5"), 1).add(ench("bow", "power:5,punch:2"), 1)
                .add(HEAL_II, 1, 24)
                .add(potion("potion", strength2), 1, 3).add(potion("potion", speed2), 1, 3)
                .add(potion("potion", "long_regeneration"), 1, 3).add("cooked_beef", 20)
                .offhand("arrow", 64).armour("diamond", "protection:4,unbreaking:3", null, null);
        ranked(pot.kit("pot", "diamond"));
        // Netherite Pot: "3 totems; 2 stacks XP bottles; 1 stack golden apples; 15 splash Instant Health II; 6 splash
        // Strength II; 6 splash Speed II; 3 splash Fire Resistance; Netherite Sword Sharpness V, Fire Aspect II;
        // full Netherite Protection IV, Unbreaking III, Mending". One totem in the offhand.
        Ranked neth = new Ranked()
                .add(ench("netherite_sword", "sharpness:5,fire_aspect:2"), 1).add("golden_apple", 64).add("experience_bottle", 64, 2)
                .add(HEAL_II, 1, 15).add(potion("splash_potion", strength2), 1, 6).add(potion("splash_potion", speed2), 1, 6)
                .add(potion("splash_potion", "fire_resistance"), 1, 3).add("totem_of_undying", 1, 2)
                .offhand("totem_of_undying", 1).armour("netherite", "protection:4,unbreaking:3,mending:1", null, null);
        ranked(neth.kit("nethpot", "netherite"));
        // SMP: "Netherite Axe Sharpness 5, Unbreaking 3; Netherite Sword Sharpness 5, Fire Aspect 2, Unbreaking 3; a
        // second with Knockback 1; Shield Unbreaking 3, Mending; full Netherite Unbreaking 3, Mending, Protection 4, boots
        // Feather Falling 4; 2 stacks golden apples; 2 stacks XP bottles; 3 stacks ender pearls; 1 totem; 11 sets of
        // Strength II and Speed II; 3 Fire Resistance". With the shield in the offhand it is exactly 36 stacks.
        String smpArmour = "protection:4,unbreaking:3,mending:1";
        Ranked smp = new Ranked()
                .add(ench("netherite_sword", "sharpness:5,fire_aspect:2,unbreaking:3"), 1)
                .add(ench("netherite_axe", "sharpness:5,unbreaking:3"), 1)
                .add(ench("netherite_sword", "sharpness:5,fire_aspect:2,knockback:1,unbreaking:3"), 1)
                .add("golden_apple", 64, 2).add("ender_pearl", 16, 3).add("experience_bottle", 64, 2).add("totem_of_undying", 1)
                .add(potion("potion", strength2), 1, 11).add(potion("potion", speed2), 1, 11)
                .add(potion("potion", "fire_resistance"), 1, 3)
                .offhand(ench("shield", "unbreaking:3,mending:1"), 1).armour("netherite", smpArmour, "feather_falling:4", null);
        ranked(smp.kit("smp", "netherite"));
        // Mace: "Armor protection 4, unbreaking 3, mending 1; Sword sharpness 5, unbreaking 3; Axe sharpness 5, unbreaking
        // 3; Mace 1 density 4, unbreaking 3, wind burst 2; Mace 2 breach 3, unbreaking 3; Shield unbreaking 3, mending 1;
        // 2 stacks golden apples; 3 stacks ender pearls; 2 stacks wind charges; 32 XP bottles; 10 Strength 2 & Speed 2
        // splash potions; 2 totems; 1 leaping potion". The elytra is left out (4-high walls); the material is not
        // stated: netherite. "10 Strength 2 & Speed 2" is read as 10 of each (35 stacks with the shield in the offhand).
        Ranked mace = new Ranked()
                .add(ench("mace", "density:4,unbreaking:3,wind_burst:2"), 1).add(ench("mace", "breach:3,unbreaking:3"), 1)
                .add(ench("netherite_sword", "sharpness:5,unbreaking:3"), 1).add(ench("netherite_axe", "sharpness:5,unbreaking:3"), 1)
                .add("wind_charge", 64, 2).add("golden_apple", 64, 2).add("ender_pearl", 16, 3).add("experience_bottle", 32)
                .add("totem_of_undying", 1, 2).add(potion("splash_potion", strength2), 1, 10).add(potion("splash_potion", speed2), 1, 10)
                .add(potion("potion", "leaping"), 1)
                .offhand(ench("shield", "unbreaking:3,mending:1"), 1).armour("netherite", smpArmour, null, null);
        ranked(mace.kit("mace", "netherite"));
        // Crystal: the tier list gives rules, not a kit: respawn anchors (at most 64), glowstone, crystals, obsidian,
        // ender chests, XP bottles, pearls and totems (14 below HT3, 8 from HT3); 4 armour pieces, one of them Blast
        // Protection; no elytra here (and none is required). The sword and pickaxe are this catalogue's choice.
        for (String[] t : new String[][]{{"crystal.lt", "14"}, {"crystal.ht", "8"}}) {
            Ranked c = new Ranked()
                    .add(ench("netherite_sword", "sharpness:5,unbreaking:3"), 1).add("end_crystal", 64).add("obsidian", 64)
                    .add("respawn_anchor", 64).add("glowstone", 64).add("golden_apple", 64).add("ender_pearl", 16)
                    .add("experience_bottle", 64).add(ench("netherite_pickaxe", "efficiency:5,unbreaking:3"), 1)
                    .add("end_crystal", 64).add("obsidian", 64).add("glowstone", 64).add("ender_chest", 16)
                    .add("experience_bottle", 64).add("ender_pearl", 16).add("totem_of_undying", 1, Integer.parseInt(t[1]) - 1)
                    .offhand("totem_of_undying", 1)
                    .armour("netherite", smpArmour, "feather_falling:4", "blast_protection:4,unbreaking:3,mending:1");
            ranked(c.kit(t[0], "netherite"));
        }
    }

    /** The ranked kits, in catalogue order. */
    public static List<Kit> ranked() {
        return List.copyOf(RANKED.values());
    }

    private static final Map<String, Family> FAMILIES = new LinkedHashMap<>();

    static {
        fam("sword", true, "a sword", i("hotbar.0", "{t}_sword", 1));
        fam("axe", true, "an axe", i("hotbar.0", "{t}_axe", 1));
        fam("spear", true, "a spear (lunge and charge)", i("hotbar.0", "{t}_spear", 1));
        fam("shield", true, "a sword and a shield", i("hotbar.0", "{t}_sword", 1), i("weapon.offhand", "shield", 1));
        fam("axeshield", true, "an axe and a shield", i("hotbar.0", "{t}_axe", 1), i("weapon.offhand", "shield", 1));
        fam("mace", false, "a mace and wind charges", i("hotbar.0", "mace", 1), i("hotbar.1", "wind_charge", 32));
        fam("trident", false, "a trident (melee and thrown)", i("hotbar.0", "trident", 1));
        fam("bow", false, "a bow and arrows", i("hotbar.0", "bow", 1), i("inventory.0", "arrow", 64), i("inventory.1", "arrow", 64));
        fam("crossbow", false, "a crossbow and arrows", i("hotbar.0", "crossbow", 1), i("inventory.0", "arrow", 64), i("inventory.1", "arrow", 64));
        fam("rod", true, "a sword and a fishing rod", i("hotbar.0", "{t}_sword", 1), i("hotbar.1", "fishing_rod", 1));
        fam("pearl", true, "a sword and ender pearls", i("hotbar.0", "{t}_sword", 1), i("hotbar.1", "ender_pearl", 16));
        fam("potion", true, "a sword and splash potions of healing II", i("hotbar.0", "{t}_sword", 1),
                i("hotbar.1", HEAL_II, 1), i("hotbar.2", HEAL_II, 1), i("hotbar.3", HEAL_II, 1), i("hotbar.4", HEAL_II, 1));
        fam("gapple", true, "a sword and golden apples", i("hotbar.0", "{t}_sword", 1), i("hotbar.1", "golden_apple", 8));
        fam("totem", true, "a sword and totems of undying", i("hotbar.0", "{t}_sword", 1), i("weapon.offhand", "totem_of_undying", 1),
                i("inventory.0", "totem_of_undying", 1));
        fam("uhc", false, "UHC: sword, axe, bow, buckets, cobwebs, apples, blocks, shield",
                i("hotbar.0", "diamond_sword", 1), i("hotbar.1", "diamond_axe", 1), i("hotbar.2", "bow", 1),
                i("hotbar.3", "water_bucket", 1), i("hotbar.4", "lava_bucket", 1), i("hotbar.5", "cobweb", 8),
                i("hotbar.6", "golden_apple", 6), i("hotbar.7", "cobblestone", 64), i("weapon.offhand", "shield", 1),
                i("inventory.0", "arrow", 32));
        fam("crystal", false, "crystal PvP: end crystals, obsidian, totems, apples",
                i("hotbar.0", "diamond_sword", 1), i("hotbar.1", "end_crystal", 64), i("hotbar.2", "obsidian", 64),
                i("hotbar.3", "golden_apple", 16), i("hotbar.4", "ender_pearl", 16), i("weapon.offhand", "totem_of_undying", 1),
                i("inventory.0", "totem_of_undying", 1), i("inventory.1", "totem_of_undying", 1));
        fam("anchor", false, "respawn anchors and glowstone",
                i("hotbar.0", "diamond_sword", 1), i("hotbar.1", "respawn_anchor", 16), i("hotbar.2", "glowstone", 64),
                i("hotbar.3", "golden_apple", 16), i("weapon.offhand", "totem_of_undying", 1), i("inventory.0", "totem_of_undying", 1));
        fam("bare", false, "fists");
    }

    private KitCatalogue() {
    }

    private static Item i(String slot, String item, int count) {
        return new Item(slot, item, count);
    }

    private static void fam(String name, boolean tiered, String description, Item... items) {
        FAMILIES.put(name, new Family(name, tiered, description, List.of(items)));
    }

    public static List<Family> families() {
        return List.copyOf(FAMILIES.values());
    }

    /** One kit by name: {@code family[.tier][@armour]}, tier and armour defaulting to diamond and iron. */
    public static Kit kit(String spec) {
        String s = spec.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith(RANKED_PREFIX)) {
            String name = s.substring(RANKED_PREFIX.length());
            if (name.contains("@")) throw new IllegalArgumentException(spec + ": a ranked kit's armour is part of it");
            Kit k = RANKED.get(name);
            if (k == null) throw new IllegalArgumentException("no ranked kit " + name + " (" + String.join(", ", RANKED.keySet()) + ")");
            return k;
        }
        String armour = DEFAULT_ARMOUR;
        int at = s.indexOf('@');
        if (at >= 0) {
            armour = armour(s.substring(at + 1));
            s = s.substring(0, at);
        }
        String tier = null;
        int dot = s.indexOf('.');
        if (dot >= 0) {
            tier = tier(s.substring(dot + 1));
            s = s.substring(0, dot);
        }
        Family f = FAMILIES.get(s);
        if (f == null) throw new IllegalArgumentException("no kit family " + s + " (" + String.join(", ", FAMILIES.keySet()) + ")");
        if (!f.tiered() && tier != null) throw new IllegalArgumentException(f.name() + " has no tiers");
        if (f.tiered() && tier == null) tier = DEFAULT_TIER;
        List<Item> items = new ArrayList<>();
        for (Item i : f.items()) items.add(new Item(i.slot(), tier == null ? i.item() : i.item().replace("{t}", tier), i.count()));
        if (!armour.equals("none")) {
            items.add(i("armor.head", armour + "_helmet", 1));
            items.add(i("armor.chest", armour + "_chestplate", 1));
            items.add(i("armor.legs", armour + "_leggings", 1));
            items.add(i("armor.feet", armour + "_boots", 1));
        }
        String name = f.name() + (tier == null ? "" : "." + tier) + "@" + armour;
        return new Kit(name, f.name(), tier, armour, items);
    }

    /**
     * Every kit a pattern names, in catalogue order, without repeats. A comma-separated list is the union of its parts;
     * {@code *} as the family, tier or armour takes every one; {@code all} is {@code *.*} in the default armour and
     * {@code everything} is {@code *.*@*}; {@code ranked} is every ranked kit.
     */
    public static List<Kit> expand(String pattern) {
        Map<String, Kit> out = new LinkedHashMap<>();
        for (String part : pattern.split(",")) {
            String p = part.trim().toLowerCase(Locale.ROOT);
            if (p.isEmpty()) continue;
            if (p.equals("ranked") || p.equals(RANKED_PREFIX + "*")) {
                for (Kit k : RANKED.values()) out.putIfAbsent(k.name(), k);
                continue;
            }
            if (p.startsWith(RANKED_PREFIX)) {
                Kit k = kit(p);
                out.putIfAbsent(k.name(), k);
                continue;
            }
            if (p.equals("all")) p = "*.*";
            if (p.equals("everything")) p = "*.*@*";
            String armourPat = DEFAULT_ARMOUR;
            int at = p.indexOf('@');
            if (at >= 0) {
                armourPat = p.substring(at + 1);
                p = p.substring(0, at);
            }
            String tierPat = null;
            int dot = p.indexOf('.');
            if (dot >= 0) {
                tierPat = p.substring(dot + 1);
                p = p.substring(0, dot);
            }
            List<Family> fams = new ArrayList<>();
            if (p.equals("*")) fams.addAll(FAMILIES.values());
            else {
                Family f = FAMILIES.get(p);
                if (f == null) throw new IllegalArgumentException("no kit family " + p);
                fams.add(f);
            }
            List<String> armours = armourPat.equals("*") ? ARMOURS : List.of(armour(armourPat));
            for (Family f : fams) {
                List<String> tiers;
                if (!f.tiered()) {
                    if (tierPat != null && !tierPat.equals("*") && fams.size() == 1) throw new IllegalArgumentException(f.name() + " has no tiers");
                    tiers = java.util.Collections.singletonList(null);
                } else if (tierPat == null) {
                    tiers = List.of(DEFAULT_TIER);
                } else if (tierPat.equals("*")) {
                    tiers = TIERS;
                } else {
                    tiers = List.of(tier(tierPat));
                }
                for (String t : tiers) {
                    for (String a : armours) {
                        Kit k = kit(f.name() + (t == null ? "" : "." + t) + "@" + a);
                        out.putIfAbsent(k.name(), k);
                    }
                }
            }
        }
        return List.copyOf(out.values());
    }

    static String tier(String t) {
        String x = switch (t) {
            case "wood" -> "wooden";
            case "gold" -> "golden";
            default -> t;
        };
        if (!TIERS.contains(x)) throw new IllegalArgumentException("tier " + t + " is not one of " + TIERS);
        return x;
    }

    static String armour(String a) {
        String x = switch (a) {
            case "chain" -> "chainmail";
            case "gold" -> "golden";
            case "", "bare" -> "none";
            default -> a;
        };
        if (!ARMOURS.contains(x)) throw new IllegalArgumentException("armour " + a + " is not one of " + ARMOURS);
        return x;
    }
}

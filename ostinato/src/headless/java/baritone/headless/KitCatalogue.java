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
     * {@code everything} is {@code *.*@*}.
     */
    public static List<Kit> expand(String pattern) {
        Map<String, Kit> out = new LinkedHashMap<>();
        for (String part : pattern.split(",")) {
            String p = part.trim().toLowerCase(Locale.ROOT);
            if (p.isEmpty()) continue;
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

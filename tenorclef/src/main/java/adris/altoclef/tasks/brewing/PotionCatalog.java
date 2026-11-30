package adris.altoclef.tasks.brewing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Static facts about the potion types registered by Minecraft 26.3 ({@code net.minecraft.world.item.alchemy.Potions}):
 * which tier each type is, how long it lasts and what its effect level is. Durations were read from the game's
 * {@code Potions} class; the {@link BrewingGraph} recipe table says how to reach them.
 */
public final class PotionCatalog {

    public enum Tier {
        BASE, EXTENDED, STRONG;

        public String word() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * @param id            registry id, e.g. {@code minecraft:long_fire_resistance}
     * @param family        shared name of the type across tiers, e.g. {@code fire_resistance}
     * @param tier          base, extended (redstone) or strong (glowstone)
     * @param durationTicks 0 for instant effects and for potions without an effect
     * @param levelLabel    roman numeral of the primary effect as the game shows it ("I", "II", "IV"...)
     */
    public record Info(String id, String family, Tier tier, int durationTicks, String levelLabel) {
        public boolean isInstant() {
            return durationTicks == 0 && isEffectPotion();
        }

        public boolean isEffectPotion() {
            return !PLAIN_FAMILIES.contains(family);
        }

        /** {@code m:ss} as the game's tooltip prints it, {@code "instant"} for instant effects, {@code ""} for plain bottles. */
        public String durationText() {
            if (!isEffectPotion()) return "";
            if (durationTicks == 0) return "instant";
            int seconds = durationTicks / 20;
            return (seconds / 60) + ":" + String.format(Locale.ROOT, "%02d", seconds % 60);
        }
    }

    private static final List<String> PLAIN_FAMILIES = List.of("water", "mundane", "thick", "awkward");

    private static final Map<String, Info> BY_ID = new LinkedHashMap<>();
    private static final Map<String, String> FAMILY_ALIASES = new LinkedHashMap<>();

    static {
        for (String plain : PLAIN_FAMILIES) {
            add(plain, Tier.BASE, 0, "I");
        }
        // family, base ticks, extended ticks (0 = none), strong ticks (0 = none), strong label
        family("night_vision", 3600, 9600, 0, null);
        family("invisibility", 3600, 9600, 0, null);
        family("leaping", 3600, 9600, 1800, "II");
        family("fire_resistance", 3600, 9600, 0, null);
        family("swiftness", 3600, 9600, 1800, "II");
        family("slowness", 1800, 4800, 400, "IV");
        family("turtle_master", 400, 800, 400, "VI");
        family("water_breathing", 3600, 9600, 0, null);
        family("healing", 0, 0, 0, "II");
        family("harming", 0, 0, 0, "II");
        family("poison", 900, 1800, 432, "II");
        family("regeneration", 900, 1800, 450, "II");
        family("strength", 3600, 9600, 1800, "II");
        family("weakness", 1800, 4800, 0, null);
        family("luck", 6000, 0, 0, null);
        family("slow_falling", 1800, 4800, 0, null);
        family("wind_charged", 3600, 0, 0, null);
        family("weaving", 3600, 0, 0, null);
        family("oozing", 3600, 0, 0, null);
        family("infested", 3600, 0, 0, null);

        aliases("night_vision", "nightvision", "night");
        aliases("invisibility", "invis", "invisible");
        aliases("leaping", "jump", "jump_boost", "jumpboost", "leap");
        aliases("fire_resistance", "fireresistance", "fire_res", "fire");
        aliases("swiftness", "speed", "swift");
        aliases("slowness", "slow");
        aliases("turtle_master", "turtlemaster", "turtle");
        aliases("water_breathing", "waterbreathing", "water_breath", "breathing");
        aliases("healing", "heal", "health", "instant_health", "instanthealth");
        aliases("harming", "harm", "damage", "instant_damage", "instantdamage");
        aliases("poison");
        aliases("regeneration", "regen");
        aliases("strength");
        aliases("weakness");
        aliases("luck");
        aliases("slow_falling", "slowfalling", "feather_fall");
        aliases("wind_charged", "windcharged", "wind");
        aliases("weaving");
        aliases("oozing");
        aliases("infested");
        for (String plain : PLAIN_FAMILIES) {
            aliases(plain);
        }
        aliases("water", "water_bottle");
    }

    private PotionCatalog() {
    }

    private static void add(String shortId, Tier tier, int ticks, String level) {
        String family = shortId.startsWith("long_") ? shortId.substring(5)
                : shortId.startsWith("strong_") ? shortId.substring(7) : shortId;
        BY_ID.put("minecraft:" + shortId, new Info("minecraft:" + shortId, family, tier, ticks, level));
    }

    /** Instant types pass 0 for both base and extended ticks; they still get a strong tier when {@code strongLabel} is set. */
    private static void family(String family, int base, int extended, int strong, String strongLabel) {
        String baseLabel = family.equals("turtle_master") ? "IV" : "I";
        add(family, Tier.BASE, base, baseLabel);
        if (extended > 0) {
            add("long_" + family, Tier.EXTENDED, extended, baseLabel);
        }
        if (strongLabel != null) {
            add("strong_" + family, Tier.STRONG, strong, strongLabel);
        }
    }

    private static void aliases(String family, String... extra) {
        FAMILY_ALIASES.put(family, family);
        for (String a : extra) {
            FAMILY_ALIASES.put(a, family);
        }
    }

    public static Optional<Info> info(String potionId) {
        return Optional.ofNullable(BY_ID.get(BrewItemSnapshot.normalizeIdOrEmpty(potionId)));
    }

    public static boolean isKnown(String potionId) {
        return BY_ID.containsKey(BrewItemSnapshot.normalizeIdOrEmpty(potionId));
    }

    public static List<Info> all() {
        return Collections.unmodifiableList(new ArrayList<>(BY_ID.values()));
    }

    /** The registry id of {@code family} at {@code tier}, empty when that tier does not exist for the family. */
    public static Optional<String> idFor(String family, Tier tier) {
        String prefix = tier == Tier.EXTENDED ? "long_" : tier == Tier.STRONG ? "strong_" : "";
        String id = "minecraft:" + prefix + family;
        return BY_ID.containsKey(id) ? Optional.of(id) : Optional.empty();
    }

    /** Tiers that exist for {@code family}, in base/extended/strong order. */
    public static List<Tier> tiersOf(String family) {
        List<Tier> out = new ArrayList<>();
        for (Tier t : Tier.values()) {
            if (idFor(family, t).isPresent()) out.add(t);
        }
        return out;
    }

    public static Optional<String> familyForAlias(String alias) {
        if (alias == null) return Optional.empty();
        return Optional.ofNullable(FAMILY_ALIASES.get(alias.trim().toLowerCase(Locale.ROOT)));
    }

    /** All families, in registry order. */
    public static List<String> families() {
        List<String> out = new ArrayList<>();
        for (Info i : BY_ID.values()) {
            if (!out.contains(i.family())) out.add(i.family());
        }
        return out;
    }

    /** Human name as the game prints it, e.g. {@code Splash Potion of Healing II} or {@code Potion of Fire Resistance (8:00)}. */
    public static String displayName(PotionState state) {
        Info info = BY_ID.get(state.potionId());
        String form = switch (state.formItemId()) {
            case PotionState.SPLASH -> "Splash Potion";
            case PotionState.LINGERING -> "Lingering Potion";
            default -> "Potion";
        };
        if (info == null) {
            return form + " [" + state.potionId() + "]";
        }
        if (!info.isEffectPotion()) {
            return switch (info.family()) {
                case "water" -> state.formItemId().equals(PotionState.POTION) ? "Water Bottle" : form + " (water)";
                case "awkward" -> "Awkward " + form;
                case "mundane" -> "Mundane " + form;
                default -> "Thick " + form;
            };
        }
        StringBuilder sb = new StringBuilder(form).append(" of ").append(titleCase(info.family()));
        if (info.tier() == Tier.STRONG) {
            sb.append(' ').append(info.levelLabel());
        } else if (info.tier() == Tier.EXTENDED) {
            sb.append(" (").append(info.durationText()).append(')');
        } else if (!info.isInstant()) {
            sb.append(" (").append(info.durationText()).append(')');
        }
        return sb.toString();
    }

    private static String titleCase(String snake) {
        StringBuilder sb = new StringBuilder();
        for (String part : snake.split("_")) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }
}

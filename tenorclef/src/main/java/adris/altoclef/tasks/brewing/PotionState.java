package adris.altoclef.tasks.brewing;

import java.util.Locale;

/**
 * Exact identity of a bottle for brewing purposes: its item form (drinkable, splash, lingering) plus its
 * registered potion type. Custom-effect potions never map to a state, so they can never be mistaken for a vanilla one.
 */
public record PotionState(String formItemId, String potionId) {

    public static final String POTION = "minecraft:potion";
    public static final String SPLASH = "minecraft:splash_potion";
    public static final String LINGERING = "minecraft:lingering_potion";

    public static final PotionState WATER = new PotionState(POTION, "minecraft:water");

    public PotionState {
        formItemId = BrewItemSnapshot.normalizeIdOrEmpty(formItemId);
        potionId = BrewItemSnapshot.normalizeIdOrEmpty(potionId);
    }

    public static boolean isPotionForm(String itemId) {
        String n = BrewItemSnapshot.normalizeIdOrEmpty(itemId);
        return n.equals(POTION) || n.equals(SPLASH) || n.equals(LINGERING);
    }

    /** The state of a stack, or {@code null} when it is not a plain vanilla potion bottle. */
    public static PotionState of(BrewItemSnapshot stack) {
        if (stack == null || stack.isEmpty() || stack.hasCustomEffects()
                || !isPotionForm(stack.itemId()) || stack.potionId().isEmpty()) {
            return null;
        }
        return new PotionState(stack.itemId(), stack.potionId());
    }

    public boolean matches(BrewItemSnapshot stack) {
        PotionState other = of(stack);
        return other != null && other.equals(this);
    }

    public BrewItemSnapshot toSnapshot() {
        return BrewItemSnapshot.ofPotion(formItemId, potionId);
    }

    public boolean isDrinkable() {
        return formItemId.equals(POTION);
    }

    public boolean isThrown() {
        return formItemId.equals(SPLASH) || formItemId.equals(LINGERING);
    }

    /** Short form of the bottle: {@code potion}, {@code splash} or {@code lingering}. */
    public String formWord() {
        return switch (formItemId) {
            case SPLASH -> "splash";
            case LINGERING -> "lingering";
            default -> "potion";
        };
    }

    /** Compact stable text such as {@code splash:strong_healing}; round-trips through {@link #parseKey}. */
    public String key() {
        return formWord() + ":" + (potionId.startsWith("minecraft:") ? potionId.substring("minecraft:".length()) : potionId);
    }

    public static PotionState parseKey(String key) {
        if (key == null) {
            throw new IllegalArgumentException("potion key must not be null");
        }
        String k = key.trim().toLowerCase(Locale.ROOT);
        int colon = k.indexOf(':');
        if (colon <= 0 || colon == k.length() - 1) {
            throw new IllegalArgumentException("Bad potion key '" + key + "' (expected <form>:<potion>)");
        }
        String form = switch (k.substring(0, colon)) {
            case "potion" -> POTION;
            case "splash" -> SPLASH;
            case "lingering" -> LINGERING;
            default -> throw new IllegalArgumentException("Bad potion form in key '" + key + "'");
        };
        return new PotionState(form, k.substring(colon + 1));
    }

    @Override
    public String toString() {
        return formItemId + "[" + potionId + "]";
    }
}

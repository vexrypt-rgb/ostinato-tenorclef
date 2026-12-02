package adris.altoclef.tasks.husbandry;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java definition of standard Minecraft 26.3 farm animal species supported by TenorClef husbandry,
 * including their canonical MC 26.3 breed/tempt item ids and expected cull/farm drop item ids.
 */
public enum AnimalSpecies {

    COW("cow", "cows", "calf",
            List.of("wheat"),
            List.of("beef", "leather")),

    SHEEP("sheep", "sheep", "lamb",
            List.of("wheat"),
            List.of("mutton", "white_wool")),

    PIG("pig", "pigs", "piglet",
            List.of("carrot", "potato", "beetroot"),
            List.of("porkchop")),

    CHICKEN("chicken", "chickens", "chick",
            List.of("wheat_seeds", "melon_seeds", "pumpkin_seeds", "beetroot_seeds",
                    "torchflower_seeds", "pitcher_pod"),
            List.of("chicken", "feather"));

    private final String id;
    private final String plural;
    private final String babyLabel;
    private final List<String> breedItemIds;
    private final List<String> dropItemIds;

    AnimalSpecies(String id,
                  String plural,
                  String babyLabel,
                  List<String> breedItemIds,
                  List<String> dropItemIds) {
        this.id = id;
        this.plural = plural;
        this.babyLabel = babyLabel;
        this.breedItemIds = List.copyOf(breedItemIds);
        this.dropItemIds = List.copyOf(dropItemIds);
    }

    public String id() {
        return id;
    }

    public String plural() {
        return plural;
    }

    public String babyLabel() {
        return babyLabel;
    }

    /** MC 26.3 breed and tempt item ids (without {@code minecraft:} prefix). */
    public List<String> breedItemIds() {
        return breedItemIds;
    }

    /** Expected primary cull drop item ids (sheep may drop any {@code *_wool} color). */
    public List<String> dropItemIds() {
        return dropItemIds;
    }

    public boolean isDropItemId(String rawId) {
        if (rawId == null || rawId.isEmpty()) {
            return false;
        }
        String clean = rawId.toLowerCase(Locale.ROOT);
        if (clean.startsWith("minecraft:")) {
            clean = clean.substring("minecraft:".length());
        }
        if (this == SHEEP && clean.endsWith("_wool")) {
            return true;
        }
        return dropItemIds.contains(clean);
    }

    /** Parses singular or plural farm species names, or returns {@code null} if unsupported. */
    public static AnimalSpecies parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "cow", "cows" -> COW;
            case "sheep" -> SHEEP;
            case "pig", "pigs" -> PIG;
            case "chicken", "chickens" -> CHICKEN;
            default -> null;
        };
    }

    public static String supportedNames() {
        return "cows, sheep, pigs, chickens";
    }
}

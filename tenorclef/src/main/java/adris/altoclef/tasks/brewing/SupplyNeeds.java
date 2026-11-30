package adris.altoclef.tasks.brewing;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * What is still missing, beyond the stand and the player's inventory, to finish a job: plain water bottles,
 * reagent items by id, and blaze powder. Counts are exact, so the report names the precise blocker.
 */
public record SupplyNeeds(int waterBottles,
                          Map<String, Integer> reagents,
                          int blazePowder,
                          int fuelChargesNeeded) {

    public static final SupplyNeeds NONE = new SupplyNeeds(0, Map.of(), 0, 0);

    public SupplyNeeds {
        TreeMap<String, Integer> positive = new TreeMap<>();
        reagents.forEach((k, v) -> {
            if (v > 0) positive.put(k, v);
        });
        reagents = Collections.unmodifiableMap(positive);
        waterBottles = Math.max(0, waterBottles);
        blazePowder = Math.max(0, blazePowder);
    }

    public boolean isSatisfied() {
        return waterBottles <= 0 && reagents.isEmpty() && blazePowder <= 0;
    }

    public boolean needsFuel() {
        return blazePowder > 0;
    }

    public int reagent(String itemId) {
        return reagents.getOrDefault(BrewItemSnapshot.normalizeIdOrEmpty(itemId), 0);
    }

    public String describeMissing() {
        StringBuilder sb = new StringBuilder();
        if (blazePowder > 0) append(sb, "blaze_powder x" + blazePowder);
        if (waterBottles > 0) append(sb, "water_bottle x" + waterBottles);
        for (Map.Entry<String, Integer> e : reagents.entrySet()) {
            append(sb, BrewingRules.shortName(e.getKey()) + " x" + e.getValue());
        }
        return sb.isEmpty() ? "none" : sb.toString();
    }

    /** What is still short after counting {@code available} (what nearby containers hold). */
    public SupplyNeeds minus(SupplyCounts available) {
        if (isSatisfied()) return NONE;
        Map<String, Integer> rem = new TreeMap<>();
        reagents.forEach((k, v) -> rem.put(k, v - available.item(k)));
        return new SupplyNeeds(
                waterBottles - available.bottles(PotionState.WATER),
                rem,
                blazePowder - available.blazePowder(),
                fuelChargesNeeded);
    }

    private static void append(StringBuilder sb, String part) {
        if (!sb.isEmpty()) sb.append(", ");
        sb.append(part);
    }
}

package adris.altoclef.tasks.brewing;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a set of stacks holds that a brew job can use: reagent and fuel items by id, and exact bottles by
 * {@link PotionState}. Unrelated items and bottles no order can use are ignored.
 */
public record SupplyCounts(Map<String, Integer> items, Map<PotionState, Integer> bottles) {

    public static final SupplyCounts ZERO = new SupplyCounts(Map.of(), Map.of());

    public SupplyCounts {
        items = Collections.unmodifiableMap(new HashMap<>(items));
        bottles = Collections.unmodifiableMap(new HashMap<>(bottles));
    }

    public static SupplyCounts count(BrewJob job, Iterable<BrewItemSnapshot> stacks) {
        Map<String, Integer> items = new HashMap<>();
        Map<PotionState, Integer> bottles = new HashMap<>();
        for (BrewItemSnapshot s : stacks) {
            add(job, s, items, bottles);
        }
        return new SupplyCounts(items, bottles);
    }

    public static SupplyCounts count(BrewJob job, List<BrewItemSnapshot> stacks) {
        return count(job, (Iterable<BrewItemSnapshot>) stacks);
    }

    static void add(BrewJob job, BrewItemSnapshot s, Map<String, Integer> items, Map<PotionState, Integer> bottles) {
        if (s == null || s.isEmpty()) return;
        PotionState state = PotionState.of(s);
        if (state != null) {
            if (job.usableByAny(state)) {
                bottles.merge(state, s.count(), Integer::sum);
            }
            return;
        }
        if (BrewingRules.isFuel(s) || job.reagentItems().contains(s.itemId())) {
            items.merge(s.itemId(), s.count(), Integer::sum);
        }
    }

    public int item(String itemId) {
        return items.getOrDefault(BrewItemSnapshot.normalizeIdOrEmpty(itemId), 0);
    }

    public int bottles(PotionState state) {
        return bottles.getOrDefault(state, 0);
    }

    public int blazePowder() {
        return item(BrewingRules.FUEL_ITEM_ID);
    }

    public SupplyCounts plus(SupplyCounts other) {
        if (other == null) return this;
        Map<String, Integer> i = new HashMap<>(items);
        other.items.forEach((k, v) -> i.merge(k, v, Integer::sum));
        Map<PotionState, Integer> b = new HashMap<>(bottles);
        other.bottles.forEach((k, v) -> b.merge(k, v, Integer::sum));
        return new SupplyCounts(i, b);
    }

    @Override
    public String toString() {
        return "SupplyCounts{items=" + items + ", bottles=" + bottles + "}";
    }
}

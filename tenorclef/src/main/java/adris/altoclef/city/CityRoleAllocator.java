package adris.altoclef.city;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Proportional multi-role allocator that scales cleanly for any bot count {@code N} (e.g. 4..50+),
 * preserves existing assignments when possible to minimize churn, and rebalances dynamically on
 * real-time scale-up, scale-down, disconnect/death failover, or warehouse resource bottlenecks.
 */
public final class CityRoleAllocator {

    /** Base proportional weights summing to 100 for larger fleets (N >= 10). */
    private static final Map<CityRole, Integer> WEIGHTS = new EnumMap<>(CityRole.class);
    static {
        WEIGHTS.put(CityRole.SURFACE_BUILDER, 22);
        WEIGHTS.put(CityRole.BACKROOMS_CREW, 20);
        WEIGHTS.put(CityRole.COURIER, 12);
        WEIGHTS.put(CityRole.MINER, 12);
        WEIGHTS.put(CityRole.FARMER_RANCHER, 8);
        WEIGHTS.put(CityRole.SPAWNPROOF_UPKEEP, 6);
        WEIGHTS.put(CityRole.GUARD, 6);
        WEIGHTS.put(CityRole.ALCHEMIST, 5);
        WEIGHTS.put(CityRole.ARTISAN, 5);
        WEIGHTS.put(CityRole.SCOUT, 4);
    }

    private CityRoleAllocator() {}

    /**
     * Computes target headcount per {@link CityRole} for {@code botCount} active bots.
     * When {@code resourceBottleneck} is true, shifts extra capacity toward {@code MINER} &amp; {@code COURIER}.
     */
    public static EnumMap<CityRole, Integer> targetCounts(int botCount, boolean resourceBottleneck) {
        EnumMap<CityRole, Integer> counts = new EnumMap<>(CityRole.class);
        for (CityRole r : CityRole.values()) {
            counts.put(r, 0);
        }
        if (botCount <= 0) {
            return counts;
        }
        List<CityRole> byPriority = new ArrayList<>(List.of(CityRole.values()));
        byPriority.sort(Comparator.comparingInt(r -> r.minPriority));

        // 1. Guarantee minimum coverage in strict priority order up to botCount
        int remaining = botCount;
        for (CityRole r : byPriority) {
            if (remaining <= 0) break;
            counts.put(r, 1);
            remaining--;
        }
        if (remaining <= 0) {
            return counts;
        }

        // 2. Distribute surplus proportionally using largest-remainder method
        Map<CityRole, Integer> effectiveWeights = new EnumMap<>(WEIGHTS);
        if (resourceBottleneck) {
            effectiveWeights.put(CityRole.MINER, effectiveWeights.get(CityRole.MINER) + 10);
            effectiveWeights.put(CityRole.COURIER, effectiveWeights.get(CityRole.COURIER) + 6);
            effectiveWeights.put(CityRole.SURFACE_BUILDER, Math.max(8, effectiveWeights.get(CityRole.SURFACE_BUILDER) - 8));
            effectiveWeights.put(CityRole.BACKROOMS_CREW, Math.max(8, effectiveWeights.get(CityRole.BACKROOMS_CREW) - 8));
        }
        int totalWeight = 0;
        for (int w : effectiveWeights.values()) {
            totalWeight += w;
        }

        Map<CityRole, Double> remainders = new EnumMap<>(CityRole.class);
        int extraToDistribute = remaining;
        for (CityRole r : CityRole.values()) {
            double exact = (extraToDistribute * (double) effectiveWeights.get(r)) / totalWeight;
            int floor = (int) Math.floor(exact);
            counts.put(r, counts.get(r) + floor);
            remaining -= floor;
            remainders.put(r, exact - floor);
        }
        List<CityRole> remOrder = new ArrayList<>(List.of(CityRole.values()));
        remOrder.sort((a, b) -> {
            int c = Double.compare(remainders.get(b), remainders.get(a));
            return c != 0 ? c : Integer.compare(a.minPriority, b.minPriority);
        });
        for (int i = 0; i < remaining; i++) {
            CityRole r = remOrder.get(i % remOrder.size());
            counts.put(r, counts.get(r) + 1);
        }
        return counts;
    }

    /**
     * Assigns each active bot ID to a {@link CityRole}, preserving existing roles where quotas allow
     * and reassigning displaced or newly joined bots deterministically.
     */
    public static Map<String, CityRole> assign(List<String> activeBots,
                                               Map<String, CityRole> previousAssignments,
                                               boolean resourceBottleneck) {
        if (activeBots == null || activeBots.isEmpty()) {
            return Map.of();
        }
        List<String> sortedBots = new ArrayList<>(activeBots);
        Collections.sort(sortedBots);
        EnumMap<CityRole, Integer> target = targetCounts(sortedBots.size(), resourceBottleneck);
        EnumMap<CityRole, Integer> filled = new EnumMap<>(CityRole.class);
        for (CityRole r : CityRole.values()) {
            filled.put(r, 0);
        }

        Map<String, CityRole> result = new LinkedHashMap<>();
        List<String> unassigned = new ArrayList<>();

        // Pass 1: Keep existing role assignments if that role still has quota available
        for (String bot : sortedBots) {
            CityRole prev = previousAssignments == null ? null : previousAssignments.get(bot);
            if (prev != null && filled.get(prev) < target.get(prev)) {
                result.put(bot, prev);
                filled.put(prev, filled.get(prev) + 1);
            } else {
                unassigned.add(bot);
            }
        }

        // Pass 2: Fill remaining deficits in priority order
        List<CityRole> byPriority = new ArrayList<>(List.of(CityRole.values()));
        byPriority.sort(Comparator.comparingInt(r -> r.minPriority));
        int botIdx = 0;
        for (CityRole r : byPriority) {
            while (filled.get(r) < target.get(r) && botIdx < unassigned.size()) {
                result.put(unassigned.get(botIdx++), r);
                filled.put(r, filled.get(r) + 1);
            }
        }
        while (botIdx < unassigned.size()) {
            result.put(unassigned.get(botIdx++), CityRole.SURFACE_BUILDER);
        }
        return result;
    }
}

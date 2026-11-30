package adris.altoclef.tasks.brewing;

import java.util.HashMap;
import java.util.Map;

/**
 * Chooses which bottles share the next brewing cycle. The live {@link BrewingPolicy} and the up-front
 * {@link BrewingPolicy#computeSupplyNeeds supply calculation} both use this one rule, so what is fetched
 * before the first click is exactly what is consumed afterwards.
 * <p>
 * Rule: bottles already in the stand go first (they were loaded earlier, so they continue); the lead state is the one
 * furthest from the goal; free slots are topped up from the inventory with bottles in that same state.
 * With an empty stand, the inventory bottles furthest from the goal start a new batch of up to three.
 */
final class BatchPlanner {

    /**
     * @param lead          bottle state this cycle works on
     * @param standCount    bottles of that state already in the stand
     * @param fromInventory bottles of that state still to load from the inventory
     * @param fresh         plain water bottles that no stocked bottle covers (a supply shortfall)
     * @param edge          the recipe the cycle runs, or {@code null} when the goal is unreachable
     */
    record Batch(PotionState lead, int standCount, int fromInventory, int fresh, BrewingGraph.Edge edge) {
        int size() {
            return standCount + fromInventory + fresh;
        }
    }

    /** Totals of one simulated job, used for the exact supply count. */
    record Simulation(Map<String, Integer> reagentCycles, int cycles, int freshWater) {
    }

    private BatchPlanner() {
    }

    /**
     * @param stand      in-progress bottles of this order's chain that sit in the stand
     * @param inv        in-progress bottles of this order's chain in the inventory
     * @param freeSlots  empty bottle slots in the stand
     * @param remaining  potions this order still has to deliver
     */
    static Batch plan(BrewJob job, int order, Map<PotionState, Integer> stand, Map<PotionState, Integer> inv,
                      int freeSlots, int remaining) {
        int desired = Math.min(BrewingRules.MAX_BOTTLES_PER_BATCH, Math.max(1, remaining));
        PotionState lead;
        int standCount = 0;
        int fromInv = 0;
        int fresh = 0;
        if (!stand.isEmpty()) {
            lead = earliest(job, order, stand);
            standCount = stand.get(lead);
            int want = Math.max(0, desired - standCount);
            fromInv = Math.min(Math.min(want, Math.max(0, freeSlots)), inv.getOrDefault(lead, 0));
        } else if (!inv.isEmpty()) {
            lead = earliest(job, order, inv);
            fromInv = Math.min(Math.min(desired, Math.max(0, freeSlots)), inv.get(lead));
        } else {
            lead = PotionState.WATER;
            fresh = desired;
        }
        return new Batch(lead, standCount, fromInv, fresh, job.nextEdge(order, lead));
    }

    /** The state furthest from the goal; ties break on the key so the choice is deterministic. */
    static PotionState earliest(BrewJob job, int order, Map<PotionState, Integer> bottles) {
        PotionState best = null;
        for (PotionState s : bottles.keySet()) {
            if (best == null) {
                best = s;
                continue;
            }
            int ds = job.distance(order, s);
            int db = job.distance(order, best);
            if (ds > db || (ds == db && s.key().compareTo(best.key()) < 0)) {
                best = s;
            }
        }
        return best;
    }

    /** The bottles of {@code pool} that order {@code order} still has to brew (not yet its potion, but able to become it). */
    static Map<PotionState, Integer> inProgress(BrewJob job, int order, Map<PotionState, Integer> pool) {
        Map<PotionState, Integer> out = new HashMap<>();
        for (Map.Entry<PotionState, Integer> e : pool.entrySet()) {
            if (e.getValue() > 0 && job.distance(order, e.getKey()) >= 1) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /**
     * Plays out the batch rule on counts alone until {@code need} potions of order {@code order} exist, consuming
     * bottles from {@code standPool}/{@code invPool} as it goes.
     */
    static Simulation simulate(BrewJob job, int order, Map<PotionState, Integer> standPool,
                               Map<PotionState, Integer> invPool, int need) {
        Map<String, Integer> reagents = new HashMap<>();
        int cycles = 0;
        int freshWater = 0;
        int remaining = need;
        PotionState target = job.target(order);
        for (int guard = 0; remaining > 0 && guard < 500; guard++) {
            int standTotal = 0;
            for (int n : standPool.values()) standTotal += n;
            int free = Math.max(0, BrewingRules.MAX_BOTTLES_PER_BATCH - standTotal);
            Batch b = plan(job, order, inProgress(job, order, standPool), inProgress(job, order, invPool), free, remaining);
            if (b.edge() == null) {
                break;
            }
            take(standPool, b.lead(), b.standCount());
            take(invPool, b.lead(), b.fromInventory());
            freshWater += b.fresh();
            reagents.merge(b.edge().reagent(), 1, Integer::sum);
            cycles++;
            if (b.edge().to().equals(target)) {
                remaining -= b.size();
            } else {
                standPool.merge(b.edge().to(), b.size(), Integer::sum);
            }
        }
        return new Simulation(reagents, cycles, freshWater);
    }

    private static void take(Map<PotionState, Integer> pool, PotionState s, int n) {
        if (n <= 0) return;
        pool.merge(s, -n, Integer::sum);
        if (pool.get(s) <= 0) pool.remove(s);
    }
}

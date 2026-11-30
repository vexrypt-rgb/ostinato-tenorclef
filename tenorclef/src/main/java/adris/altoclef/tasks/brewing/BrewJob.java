package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A validated, ordered list of potions to brew against one recipe graph. Construction is the legality gate: a job
 * that exists can be brewed from plain water bottles, so nothing impossible ever reaches a brewing stand.
 */
public final class BrewJob {

    private final BrewingGraph graph;
    private final List<BrewOrder> orders;
    private final List<Map<PotionState, Integer>> distances = new ArrayList<>();
    private final Set<String> reagentItems;

    private BrewJob(BrewingGraph graph, List<BrewOrder> orders) {
        this.graph = graph;
        this.orders = List.copyOf(orders);
        Set<String> reagents = new LinkedHashSet<>();
        for (BrewOrder o : this.orders) {
            Map<PotionState, Integer> dist = graph.distancesTo(o.target());
            distances.add(dist);
            for (PotionState s : dist.keySet()) {
                if (s.equals(o.target())) continue;
                graph.plan(s, o.target()).ifPresent(p -> reagents.add(p.get(0).reagent()));
            }
        }
        this.reagentItems = Collections.unmodifiableSet(reagents);
    }

    public static BrewJob of(List<BrewOrder> orders) {
        return of(BrewingGraph.vanilla(), orders);
    }

    /** @throws BrewValidationException when any order is not a potion a player can brew from water */
    public static BrewJob of(BrewingGraph graph, List<BrewOrder> orders) {
        if (orders == null || orders.isEmpty()) {
            throw new BrewValidationException(Code.EMPTY_REQUEST, "Nothing to brew");
        }
        Set<PotionState> seen = new HashSet<>();
        for (BrewOrder o : orders) {
            PotionState t = o.target();
            if (t.equals(PotionState.WATER)) {
                throw new BrewValidationException(Code.NOT_A_PRODUCT,
                        "A water bottle is the brewing base, not something to brew");
            }
            if (!graph.brewableFromWater(t)) {
                throw new BrewValidationException(Code.NOT_BREWABLE, o.spec().displayName()
                        + " cannot be brewed in 26.3: no chain of brewing recipes leads from a water bottle to " + t);
            }
            if (!seen.add(t)) {
                throw new BrewValidationException(Code.CONTRADICTORY_TIER,
                        o.spec().displayName() + " is requested twice; give one order with the total count");
            }
        }
        return new BrewJob(graph, orders);
    }

    public BrewingGraph graph() {
        return graph;
    }

    public List<BrewOrder> orders() {
        return orders;
    }

    public int size() {
        return orders.size();
    }

    public PotionState target(int order) {
        return orders.get(order).target();
    }

    /** Cycles still needed to turn a bottle in {@code state} into order {@code order}'s potion; {@code -1} when it cannot. */
    public int distance(int order, PotionState state) {
        if (state == null) return -1;
        return distances.get(order).getOrDefault(state, -1);
    }

    /** True when some order in the job can still use a bottle in {@code state}. */
    public boolean usableByAny(PotionState state) {
        for (int i = 0; i < orders.size(); i++) {
            if (distance(i, state) >= 0) return true;
        }
        return false;
    }

    /** Next cycle for a bottle in {@code state} on its way to order {@code order}'s potion. */
    public BrewingGraph.Edge nextEdge(int order, PotionState state) {
        return graph.plan(state, target(order)).filter(p -> !p.isEmpty()).map(p -> p.get(0)).orElse(null);
    }

    public List<BrewingGraph.Edge> fullPlan(int order) {
        return graph.plan(PotionState.WATER, target(order)).orElseThrow();
    }

    /** Every reagent item any decision of this job can load. */
    public Set<String> reagentItems() {
        return reagentItems;
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        for (BrewOrder o : orders) {
            if (sb.length() > 0) sb.append(" + ");
            sb.append(o.describe());
        }
        return sb.toString();
    }
}

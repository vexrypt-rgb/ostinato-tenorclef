package adris.altoclef.tasks.brewing;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The Minecraft 26.3 brewing recipe graph. Nodes are {@link PotionState}s (form + potion type), edges are
 * {@code minecraft:brewing} recipes: one reagent item turns one bottle state into another.
 * <p>
 * The edge list is data, not code: {@code brewing_recipes_26.3.tsv} is generated from the game's own
 * {@code data/minecraft/recipe/brewing/*.json}, so redstone (extended), glowstone (strong), fermented spider eye
 * (corrupted), gunpowder (splash) and dragon's breath (lingering) are all just edges.
 */
public final class BrewingGraph {

    public static final String RESOURCE = "/adris/altoclef/brewing/brewing_recipes_26.3.tsv";

    /** A single brewing cycle for one bottle. */
    public record Edge(PotionState from, String reagent, PotionState to) {
        public boolean changesForm() {
            return !from.formItemId().equals(to.formItemId());
        }

        @Override
        public String toString() {
            return from + " + " + reagent + " -> " + to;
        }
    }

    private static volatile BrewingGraph vanilla;

    private final Map<PotionState, Map<String, Edge>> forward = new LinkedHashMap<>();
    private final Map<PotionState, List<Edge>> backward = new HashMap<>();
    private final Set<String> reagents = new LinkedHashSet<>();
    private final int edgeCount;

    private BrewingGraph(List<Edge> edges) {
        for (Edge e : edges) {
            Edge previous = forward.computeIfAbsent(e.from(), k -> new LinkedHashMap<>()).put(e.reagent(), e);
            if (previous != null && !previous.equals(e)) {
                throw new IllegalArgumentException("Conflicting brewing recipes for " + e.from() + " + " + e.reagent()
                        + ": " + previous.to() + " vs " + e.to());
            }
            backward.computeIfAbsent(e.to(), k -> new ArrayList<>()).add(e);
            reagents.add(e.reagent());
        }
        this.edgeCount = edges.size();
    }

    /** The vanilla 26.3 graph, loaded once from the bundled recipe table. */
    public static BrewingGraph vanilla() {
        BrewingGraph g = vanilla;
        if (g == null) {
            synchronized (BrewingGraph.class) {
                g = vanilla;
                if (g == null) {
                    try (InputStream in = BrewingGraph.class.getResourceAsStream(RESOURCE)) {
                        if (in == null) {
                            throw new IllegalStateException("Missing brewing recipe table " + RESOURCE);
                        }
                        g = parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    } catch (IOException e) {
                        throw new IllegalStateException("Could not read brewing recipe table " + RESOURCE, e);
                    }
                    vanilla = g;
                }
            }
        }
        return g;
    }

    /** Parses tab-separated {@code input_item, input_potion, reagent, output_item, output_potion} rows; {@code #} starts a comment. */
    public static BrewingGraph parse(String tsv) {
        List<Edge> edges = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new java.io.ByteArrayInputStream(tsv.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8))) {
            String line;
            int n = 0;
            while ((line = r.readLine()) != null) {
                n++;
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("#")) continue;
                String[] c = t.split("\t");
                if (c.length != 5) {
                    throw new IllegalArgumentException("Brewing table line " + n + " needs 5 columns, got " + c.length);
                }
                PotionState from = new PotionState(c[0], c[1]);
                PotionState to = new PotionState(c[3], c[4]);
                edges.add(new Edge(from, BrewItemSnapshot.normalizeIdOrEmpty(c[2]), to));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return new BrewingGraph(edges);
    }

    public int edgeCount() {
        return edgeCount;
    }

    public List<Edge> edges() {
        List<Edge> all = new ArrayList<>(edgeCount);
        for (Map<String, Edge> m : forward.values()) all.addAll(m.values());
        return Collections.unmodifiableList(all);
    }

    public Set<String> reagents() {
        return Collections.unmodifiableSet(reagents);
    }

    public boolean isReagent(String itemId) {
        return reagents.contains(BrewItemSnapshot.normalizeIdOrEmpty(itemId));
    }

    public List<Edge> edgesFrom(PotionState state) {
        Map<String, Edge> m = forward.get(state);
        return m == null ? List.of() : List.copyOf(m.values());
    }

    /** What the brewing stand does to a bottle in {@code state} when {@code reagent} is in the ingredient slot. */
    public Optional<PotionState> apply(PotionState state, String reagent) {
        if (state == null) return Optional.empty();
        Map<String, Edge> m = forward.get(state);
        Edge e = m == null ? null : m.get(BrewItemSnapshot.normalizeIdOrEmpty(reagent));
        return e == null ? Optional.empty() : Optional.of(e.to());
    }

    public boolean knows(PotionState state) {
        return forward.containsKey(state) || backward.containsKey(state);
    }

    /** Number of brewing cycles from {@code from} to {@code to}; {@code 0} when equal, {@code -1} when unreachable. */
    public int distance(PotionState from, PotionState to) {
        if (from == null || to == null) return -1;
        if (from.equals(to)) return 0;
        return distancesTo(to).getOrDefault(from, -1);
    }

    /** Reverse breadth-first distances to {@code target} for every state that can reach it. */
    public Map<PotionState, Integer> distancesTo(PotionState target) {
        Map<PotionState, Integer> dist = new HashMap<>();
        Deque<PotionState> queue = new ArrayDeque<>();
        dist.put(target, 0);
        queue.add(target);
        while (!queue.isEmpty()) {
            PotionState s = queue.poll();
            int d = dist.get(s);
            for (Edge e : backward.getOrDefault(s, List.of())) {
                if (!dist.containsKey(e.from())) {
                    dist.put(e.from(), d + 1);
                    queue.add(e.from());
                }
            }
        }
        return dist;
    }

    /**
     * The cheapest route from {@code from} to {@code to}. Among equally short routes the form change (gunpowder, dragon's
     * breath) is made as late as possible and ties break by reagent id, so every request has one canonical recipe:
     * base potion, effect, modifier, then splash/lingering.
     */
    public Optional<List<Edge>> plan(PotionState from, PotionState to) {
        if (from == null || to == null) return Optional.empty();
        Map<PotionState, Integer> dist = distancesTo(to);
        Integer d0 = dist.get(from);
        if (d0 == null) return Optional.empty();
        List<Edge> path = new ArrayList<>(d0);
        PotionState cur = from;
        while (!cur.equals(to)) {
            int d = dist.get(cur);
            Edge best = null;
            for (Edge e : forward.getOrDefault(cur, Map.of()).values()) {
                Integer nd = dist.get(e.to());
                if (nd == null || nd != d - 1) continue;
                if (best == null || betterStep(e, best)) best = e;
            }
            path.add(best);
            cur = best.to();
        }
        return Optional.of(Collections.unmodifiableList(path));
    }

    private static boolean betterStep(Edge a, Edge b) {
        if (a.changesForm() != b.changesForm()) return !a.changesForm();
        return Comparator.comparing(Edge::reagent).compare(a, b) < 0;
    }

    /** True when a plain water bottle can be brewed into {@code state}. */
    public boolean brewableFromWater(PotionState state) {
        return distance(PotionState.WATER, state) >= 0;
    }
}

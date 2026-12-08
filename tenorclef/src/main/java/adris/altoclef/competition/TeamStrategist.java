package adris.altoclef.competition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Independent autonomous per-team Strategist for Crimson or Cobalt.
 *
 * <p>Each team instantiates its own {@code TeamStrategist} with a distinct randomized strategic
 * temperament. Every 30–60s (and immediately on major fog-of-war/public events), it evaluates
 * utility across all 5 postures and dynamically reallocates its 8 bots across roles.
 */
public final class TeamStrategist {

    public enum Posture {
        DRAGON_BLITZ("Dragon Blitz"),
        CRAFT_CHAIN_SWEEP("Craft-Chain Sweep"),
        TECH_AND_KIT_FIRST("Tech & Kit First"),
        COUNTER_MANHUNT("Counter-Manhunt"),
        END_CITY_EXPRESS("End-City Express");

        private final String label;
        Posture(String label) { this.label = label; }
        public String label() { return label; }
    }

    public enum Role {
        VANGUARD_SPEEDRUNNER("V", "Vanguard"),
        COLLECTOR("C", "Collector"),
        CRAFTER_ENCHANTER("E", "Crafter"),
        HUNTER_INTERCEPTOR("H", "Hunter"),
        EGG_ESCORT_DEFENDER("D", "Escort");

        private final String badge;
        private final String label;
        Role(String badge, String label) { this.badge = badge; this.label = label; }
        public String badge() { return badge; }
        public String label() { return label; }
    }

    public enum StrategicEvent {
        MATCH_START,
        PERIODIC_REEVAL,
        RIVAL_ENTERED_NETHER,
        STRONGHOLD_CONTESTED,
        DRAGON_SLAIN,
        EGG_PICKED_UP_BY_US,
        EGG_PICKED_UP_BY_RIVAL,
        EGG_DROPPED,
        EGG_SECURED_BY_US,
        EGG_SECURED_BY_RIVAL,
        SCORE_DEFICIT,
        ELYTRA_LOOTED
    }

    /** Emergent per-team personality weights (generated uniquely per team each match). */
    public record Temperament(
            String archetype,
            double rushBias,
            double harvestBias,
            double techBias,
            double aggressionBias,
            double endMobilityBias,
            long evalIntervalMs) {

        public static Temperament randomDistinct(long seed, boolean preferContrast, Temperament other) {
            Random rng = new Random(seed);
            for (int attempt = 0; attempt < 8; attempt++) {
                double rush = 0.70 + rng.nextDouble() * 0.65;
                double harvest = 0.70 + rng.nextDouble() * 0.65;
                double tech = 0.70 + rng.nextDouble() * 0.65;
                double aggro = 0.70 + rng.nextDouble() * 0.65;
                double mobility = 0.70 + rng.nextDouble() * 0.65;
                long interval = 30_000L + (long) (rng.nextDouble() * 30_000L);
                String arch = classifyArchetype(rush, harvest, tech, aggro);
                if (!preferContrast || other == null || !arch.equals(other.archetype())) {
                    return new Temperament(arch, rush, harvest, tech, aggro, mobility, interval);
                }
            }
            return new Temperament("Adaptive Opportunist", 1.0, 1.0, 1.0, 1.0, 1.0, 42_000L);
        }

        private static String classifyArchetype(double rush, double harvest, double tech, double aggro) {
            if (rush >= harvest && rush >= tech && rush >= aggro) return "Dragon Rusher";
            if (aggro >= rush && aggro >= harvest && aggro >= tech) return "Manhunt Raider";
            if (tech >= rush && tech >= harvest && tech >= aggro) return "Tech Enchanter";
            return "Craft-Chain Sweeper";
        }
    }

    /** Fog-of-war-aware snapshot of what this team knows right now. */
    public record TeamIntel(
            long elapsedMs,
            int ownScore,
            int rivalScore,
            int ownUniqueItems,
            int totalManifestItems,
            int ownIronOrBetterCount,
            int ownDiamondGearCount,
            boolean ownEnteredNether,
            boolean ownFoundStronghold,
            boolean rivalEnteredNether,
            boolean rivalInEnd,
            boolean dragonSlain,
            boolean ownCarryingEgg,
            boolean rivalCarryingEgg,
            boolean eggDropped,
            boolean ownEggSecured,
            boolean rivalEggSecured,
            boolean ownHasElytra,
            int nearbyRivalsSpotted) {
    }

    public record Decision(
            Posture posture,
            String pivotReason,
            Map<Role, Integer> targetRoleCounts,
            Map<String, Role> botRoles,
            long decidedAtMs) {
    }

    private final String factionName;
    private final Temperament temperament;
    private Posture currentPosture;
    private String lastPivotReason = "Opening posture from temperament";
    private int pivotCount;
    private long lastEvalMs;
    private final Map<String, Role> assignedRoles = new LinkedHashMap<>();
    private final List<String> pivotHistory = new ArrayList<>();

    public TeamStrategist(String factionName, Temperament temperament) {
        this.factionName = factionName;
        this.temperament = temperament;
        this.currentPosture = openingPosture(temperament);
        this.lastPivotReason = "Opening: " + temperament.archetype();
        this.pivotHistory.add(currentPosture.label() + " (" + lastPivotReason + ")");
    }

    private static Posture openingPosture(Temperament t) {
        if (t.rushBias() >= t.harvestBias() && t.rushBias() >= t.techBias()) {
            return Posture.DRAGON_BLITZ;
        }
        if (t.techBias() >= t.harvestBias() && t.techBias() >= t.rushBias()) {
            return Posture.TECH_AND_KIT_FIRST;
        }
        return Posture.CRAFT_CHAIN_SWEEP;
    }

    public String factionName() { return factionName; }
    public Temperament temperament() { return temperament; }
    public Posture currentPosture() { return currentPosture; }
    public String lastPivotReason() { return lastPivotReason; }
    public int pivotCount() { return pivotCount; }
    public List<String> pivotHistory() { return List.copyOf(pivotHistory); }

    public synchronized boolean shouldReevaluate(long nowMs) {
        return lastEvalMs == 0L || (nowMs - lastEvalMs) >= temperament.evalIntervalMs();
    }

    /** Evaluates strategic posture &amp; allocates the team's live bots across roles. */
    public synchronized Decision evaluate(StrategicEvent event, TeamIntel intel, List<String> teamBotIds, long nowMs) {
        lastEvalMs = nowMs;

        // Compute utility score for each of the 5 postures
        EnumMap<Posture, Double> utility = new EnumMap<>(Posture.class);

        double scoreDelta = intel.ownScore() - intel.rivalScore();
        boolean earlyGame = intel.elapsedMs() < 180_000L;
        boolean midGame = intel.elapsedMs() >= 180_000L && intel.elapsedMs() < 600_000L;

        // 1. DRAGON_BLITZ
        double blitz = 58.0 * temperament.rushBias();
        if (intel.dragonSlain() && (intel.ownEggSecured() || intel.rivalEggSecured())) {
            blitz -= 80.0; // Dragon Egg race already decided
        } else if (!intel.dragonSlain()) {
            if (!earlyGame) blitz += 18.0;
            if (intel.elapsedMs() >= 300_000L) blitz += 20.0; // Mid/late match: press the End Expedition!
            if (intel.ownEnteredNether()) blitz += 18.0;
            if (intel.ownFoundStronghold()) blitz += 25.0;
            if (intel.rivalEnteredNether() && !intel.ownEnteredNether()) blitz += 18.0;
            if (intel.ownIronOrBetterCount() >= 3) blitz += 12.0;
        }
        if (event == StrategicEvent.RIVAL_ENTERED_NETHER) blitz += 14.0;
        utility.put(Posture.DRAGON_BLITZ, blitz);

        // 2. CRAFT_CHAIN_SWEEP
        double sweep = 58.0 * temperament.harvestBias();
        if (earlyGame && intel.ownUniqueItems() < 40) sweep += 15.0;
        if (scoreDelta < -15) sweep += 22.0;
        if (intel.ownEggSecured()) sweep += 28.0; // Lock in win with steady point accumulation
        if (event == StrategicEvent.SCORE_DEFICIT) sweep += 20.0;
        utility.put(Posture.CRAFT_CHAIN_SWEEP, sweep);

        // 3. TECH_AND_KIT_FIRST
        double tech = 50.0 * temperament.techBias();
        if (intel.ownIronOrBetterCount() < 4 && earlyGame) tech += 18.0;
        if (intel.ownDiamondGearCount() < 2 && midGame) tech += 14.0;
        if (intel.nearbyRivalsSpotted() > 0 && intel.ownDiamondGearCount() == 0) tech += 10.0;
        utility.put(Posture.TECH_AND_KIT_FIRST, tech);

        // 4. COUNTER_MANHUNT
        double manhunt = 38.0 * temperament.aggressionBias();
        if (intel.rivalCarryingEgg()) manhunt += 95.0; // All-hands intercept!
        if (intel.eggDropped()) manhunt += 70.0;       // Scramble to steal the dropped Egg!
        if (intel.rivalInEnd() && !intel.dragonSlain()) manhunt += 40.0;
        if (intel.nearbyRivalsSpotted() > 0) manhunt += 8.0 * Math.min(2, intel.nearbyRivalsSpotted());
        if (intel.ownDiamondGearCount() >= 2 && scoreDelta < 0) manhunt += 15.0;
        if (event == StrategicEvent.EGG_PICKED_UP_BY_RIVAL || event == StrategicEvent.EGG_DROPPED
                || event == StrategicEvent.STRONGHOLD_CONTESTED) {
            manhunt += 35.0;
        }
        utility.put(Posture.COUNTER_MANHUNT, manhunt);

        // 5. END_CITY_EXPRESS
        double endExpress = 20.0 * temperament.endMobilityBias();
        if (intel.dragonSlain() && !intel.ownHasElytra()) endExpress += 75.0;
        if (intel.ownEggSecured() && !intel.ownHasElytra()) endExpress += 25.0;
        if (event == StrategicEvent.DRAGON_SLAIN && !intel.rivalCarryingEgg()) endExpress += 30.0;
        if (!intel.dragonSlain()) endExpress -= 40.0;
        utility.put(Posture.END_CITY_EXPRESS, endExpress);

        // Hysteresis so teams don't thrash every tick on tiny noise unless a major event fired
        boolean urgentEvent = event != StrategicEvent.PERIODIC_REEVAL && event != StrategicEvent.MATCH_START;
        if (!urgentEvent && currentPosture != null) {
            utility.merge(currentPosture, 7.5, Double::sum);
        }

        Posture best = currentPosture;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (Map.Entry<Posture, Double> e : utility.entrySet()) {
            if (e.getValue() > bestScore) {
                bestScore = e.getValue();
                best = e.getKey();
            }
        }

        if (best != currentPosture) {
            String reason = explainPivot(event, best, intel);
            currentPosture = best;
            lastPivotReason = reason;
            pivotCount++;
            pivotHistory.add(0, best.label() + ": " + reason);
            while (pivotHistory.size() > 12) {
                pivotHistory.remove(pivotHistory.size() - 1);
            }
        } else if (urgentEvent) {
            lastPivotReason = "Held " + currentPosture.label() + " on " + event.name().toLowerCase(Locale.ROOT);
        }

        Map<Role, Integer> targetCounts = computeRoleSplit(currentPosture, intel, teamBotIds.size());
        Map<String, Role> allocation = assignBotsToRoles(teamBotIds, targetCounts);
        assignedRoles.clear();
        assignedRoles.putAll(allocation);

        return new Decision(currentPosture, lastPivotReason, targetCounts,
                Collections.unmodifiableMap(new LinkedHashMap<>(allocation)), nowMs);
    }

    private static String explainPivot(StrategicEvent event, Posture next, TeamIntel intel) {
        if (intel.rivalCarryingEgg()) return "Rival carrying Dragon Egg -> intercept!";
        if (intel.eggDropped()) return "Dragon Egg dropped -> scramble capture!";
        if (intel.ownCarryingEgg()) return "Escorting Dragon Egg home to Vault";
        return switch (event) {
            case RIVAL_ENTERED_NETHER -> "Rival entered Nether -> " + next.label();
            case STRONGHOLD_CONTESTED -> "Stronghold contested -> " + next.label();
            case DRAGON_SLAIN -> "Ender Dragon slain -> " + next.label();
            case SCORE_DEFICIT -> "Behind by " + (intel.rivalScore() - intel.ownScore()) + " pts -> " + next.label();
            case ELYTRA_LOOTED -> "Elytra looted -> " + next.label();
            default -> "Utility pivot -> " + next.label() + " (score " + intel.ownScore() + " vs " + intel.rivalScore() + ")";
        };
    }

    private static Map<Role, Integer> computeRoleSplit(Posture posture, TeamIntel intel, int n) {
        EnumMap<Role, Integer> split = new EnumMap<>(Role.class);
        for (Role r : Role.values()) split.put(r, 0);
        if (n <= 0) return split;

        // If our team is actively carrying the Dragon Egg, dedicate an escort squad immediately!
        if (intel.ownCarryingEgg()) {
            int escorts = Math.min(3, Math.max(1, n / 3));
            int vanguards = 1;
            int hunters = Math.min(2, Math.max(0, n - escorts - vanguards - 1));
            int collectors = Math.max(0, n - escorts - vanguards - hunters);
            split.put(Role.VANGUARD_SPEEDRUNNER, vanguards);
            split.put(Role.EGG_ESCORT_DEFENDER, escorts);
            split.put(Role.HUNTER_INTERCEPTOR, hunters);
            split.put(Role.COLLECTOR, collectors);
            return split;
        }

        // Canonical 8-bot role splits scaled cleanly for any N
        int[] weights = switch (posture) {
            case DRAGON_BLITZ ->      new int[]{4, 1, 1, 1, 1}; // 4V 1C 1E 1H 1D
            case CRAFT_CHAIN_SWEEP -> new int[]{3, 2, 2, 1, 0}; // 3V 2C 2E 1H 0D
            case TECH_AND_KIT_FIRST ->new int[]{3, 2, 1, 2, 0}; // 3V 2C 1E 2H 0D
            case COUNTER_MANHUNT ->   new int[]{2, 1, 1, 3, 1}; // 2V 1C 1E 3H 1D
            case END_CITY_EXPRESS ->  new int[]{3, 2, 1, 1, 1}; // 3V 2C 1E 1H 1D
        };
        Role[] order = Role.values();
        int totalW = 0;
        for (int w : weights) totalW += w;
        int assigned = 0;
        for (int i = 0; i < order.length; i++) {
            int count = (weights[i] * n) / totalW;
            split.put(order[i], count);
            assigned += count;
        }
        int idx = 0;
        while (assigned < n) {
            Role r = order[idx % order.length];
            if (weights[idx % order.length] > 0) {
                split.merge(r, 1, Integer::sum);
                assigned++;
            }
            idx++;
        }
        return split;
    }

    private Map<String, Role> assignBotsToRoles(List<String> bots, Map<Role, Integer> targetCounts) {
        Map<String, Role> out = new LinkedHashMap<>();
        EnumMap<Role, Integer> remaining = new EnumMap<>(targetCounts);
        List<String> unassigned = new ArrayList<>();
        // First preserve sticky roles so bots don't drop active tasks unnecessarily
        for (String bot : bots) {
            Role prev = assignedRoles.get(bot);
            if (prev != null && remaining.getOrDefault(prev, 0) > 0) {
                out.put(bot, prev);
                remaining.put(prev, remaining.get(prev) - 1);
            } else {
                unassigned.add(bot);
            }
        }
        for (String bot : unassigned) {
            Role chosen = Role.COLLECTOR;
            for (Role r : Role.values()) {
                if (remaining.getOrDefault(r, 0) > 0) {
                    chosen = r;
                    remaining.put(r, remaining.get(r) - 1);
                    break;
                }
            }
            out.put(bot, chosen);
        }
        return out;
    }

    public synchronized Map<String, Role> assignedRoles() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(assignedRoles));
    }

    public synchronized String roleSplitSummary() {
        EnumMap<Role, Integer> counts = new EnumMap<>(Role.class);
        for (Role r : Role.values()) counts.put(r, 0);
        for (Role r : assignedRoles.values()) counts.merge(r, 1, Integer::sum);
        StringBuilder sb = new StringBuilder();
        for (Role r : Role.values()) {
            int c = counts.get(r);
            if (c > 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(c).append(r.badge());
            }
        }
        return sb.length() == 0 ? "0" : sb.toString();
    }
}

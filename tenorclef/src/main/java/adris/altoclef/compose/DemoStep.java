package adris.altoclef.compose;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * One semantic demonstration step inferred from a player demonstration ({@link Action#WITHDRAW},
 * {@link Action#DEPOSIT}, or {@link Action#CRAFT}), or an explicitly {@link Action#UNRESOLVED}
 * observation that must be edited/confirmed (or disambiguated via a second example) before saving
 * or replaying.
 * <p>
 * Intentionally stores only semantic intent (action, item ID, quantity, optional semantic craft
 * inputs, named station role) — never raw slot indices or hardcoded world coordinates.
 */
public final class DemoStep {

    public enum Action {
        WITHDRAW,
        DEPOSIT,
        CRAFT,
        UNRESOLVED
    }

    /**
     * Candidate semantic action observed inside an ambiguous demonstration step (e.g., multiple items
     * moved in one visit, or parameter variation across two examples). Used purely for inspection and
     * multi-example disambiguation; never persisted to saved routines.
     */
    public record ObservedCandidate(Action action, String itemId, int count, Map<String, Integer> inputs) {
        public ObservedCandidate {
            action = Objects.requireNonNull(action, "action");
            itemId = normalizeItemId(itemId);
            count = Math.max(0, count);
            inputs = normalizeInputs(inputs);
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(action.name()).append(' ').append(count).append("x ").append(itemId);
            if (action == Action.CRAFT && !inputs.isEmpty()) {
                sb.append(" (using ").append(formatInputs(inputs)).append(')');
            }
            return sb.toString();
        }
    }

    private final Action action;
    private final String itemId;
    private final int count;
    private final String stationName;
    private final String stationKey;
    private final boolean resolved;
    private final String ambiguityReason;
    private final String observedBlockType;
    private final Map<String, Integer> inputs;
    private final List<ObservedCandidate> candidates;

    private DemoStep(Action action,
                     String itemId,
                     int count,
                     String stationName,
                     boolean resolved,
                     String ambiguityReason,
                     String observedBlockType,
                     Map<String, Integer> inputs,
                     List<ObservedCandidate> candidates) {
        this.action = Objects.requireNonNull(action, "action");
        this.itemId = normalizeItemId(itemId);
        this.count = Math.max(0, count);
        this.stationName = normalizeStationDisplay(stationName);
        this.stationKey = this.stationName.isEmpty() ? "" : normalizeStationKey(this.stationName);
        this.resolved = resolved;
        this.ambiguityReason = ambiguityReason == null ? "" : ambiguityReason.trim();
        this.observedBlockType = observedBlockType == null ? "" : observedBlockType.trim().toLowerCase(Locale.ROOT);
        this.inputs = this.action == Action.CRAFT ? normalizeInputs(inputs) : Map.of();
        this.candidates = (resolved || candidates == null || candidates.isEmpty())
                ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(candidates));
        if (this.resolved) {
            if (this.action == Action.UNRESOLVED) {
                throw new IllegalArgumentException("Resolved step cannot have UNRESOLVED action");
            }
            if (this.itemId.isEmpty()) {
                throw new IllegalArgumentException("Resolved step requires a non-empty item id");
            }
            if (this.count <= 0) {
                throw new IllegalArgumentException("Resolved step requires count > 0, got " + count);
            }
            if (this.stationKey.isEmpty()) {
                throw new IllegalArgumentException("Resolved step requires a non-empty station name");
            }
        }
    }

    public static DemoStep withdraw(String itemId, int count, String stationName, String observedBlockType) {
        return new DemoStep(Action.WITHDRAW, itemId, count, stationName, true, "", observedBlockType, Map.of(), List.of());
    }

    public static DemoStep deposit(String itemId, int count, String stationName, String observedBlockType) {
        return new DemoStep(Action.DEPOSIT, itemId, count, stationName, true, "", observedBlockType, Map.of(), List.of());
    }

    public static DemoStep craft(String outputItemId,
                                 int outputCount,
                                 String stationName,
                                 String observedBlockType,
                                 Map<String, Integer> inputs) {
        return new DemoStep(Action.CRAFT, outputItemId, outputCount, stationName, true, "", observedBlockType, inputs, List.of());
    }

    public static DemoStep craft(String outputItemId, int outputCount, String stationName, String observedBlockType) {
        return craft(outputItemId, outputCount, stationName, observedBlockType, Map.of());
    }

    public static DemoStep resolved(Action action, String itemId, int count, String stationName, String observedBlockType) {
        return resolved(action, itemId, count, stationName, observedBlockType, Map.of());
    }

    public static DemoStep resolved(Action action,
                                    String itemId,
                                    int count,
                                    String stationName,
                                    String observedBlockType,
                                    Map<String, Integer> inputs) {
        if (action == null || action == Action.UNRESOLVED) {
            throw new IllegalArgumentException("Expected WITHDRAW, DEPOSIT, or CRAFT, got " + action);
        }
        return new DemoStep(action, itemId, count, stationName, true, "", observedBlockType, inputs, List.of());
    }

    public static DemoStep unresolved(String stationName, String observedBlockType, String reason) {
        return unresolvedWithCandidates(stationName, observedBlockType, reason, List.of());
    }

    public static DemoStep unresolvedWithCandidates(String stationName,
                                                    String observedBlockType,
                                                    String reason,
                                                    List<ObservedCandidate> candidates) {
        String why = (reason == null || reason.isBlank()) ? "Ambiguous demonstration step" : reason.trim();
        return new DemoStep(Action.UNRESOLVED, "", 0, stationName, false, why, observedBlockType, Map.of(), candidates);
    }

    /**
     * Creates an explicitly unresolved step that keeps best-effort candidate fields visible for editing,
     * while remaining unresolved until the player explicitly edits/confirms it (or disambiguates via a second example).
     */
    public static DemoStep unresolvedCandidate(Action suggestedAction,
                                               String suggestedItemId,
                                               int suggestedCount,
                                               String stationName,
                                               String observedBlockType,
                                               String reason) {
        return unresolvedCandidate(suggestedAction, suggestedItemId, suggestedCount, stationName,
                observedBlockType, Map.of(), reason, List.of());
    }

    public static DemoStep unresolvedCandidate(Action suggestedAction,
                                               String suggestedItemId,
                                               int suggestedCount,
                                               String stationName,
                                               String observedBlockType,
                                               Map<String, Integer> suggestedInputs,
                                               String reason,
                                               List<ObservedCandidate> candidates) {
        Action act = suggestedAction == null ? Action.UNRESOLVED : suggestedAction;
        String why = (reason == null || reason.isBlank()) ? "Ambiguous demonstration step" : reason.trim();
        List<ObservedCandidate> effectiveCandidates = candidates;
        if ((effectiveCandidates == null || effectiveCandidates.isEmpty())
                && act != Action.UNRESOLVED
                && !normalizeItemId(suggestedItemId).isEmpty()
                && suggestedCount > 0) {
            effectiveCandidates = List.of(new ObservedCandidate(act, suggestedItemId, suggestedCount, suggestedInputs));
        }
        return new DemoStep(act, suggestedItemId, suggestedCount, stationName, false, why,
                observedBlockType, suggestedInputs, effectiveCandidates);
    }

    public static String normalizeItemId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("minecraft:")) {
            s = s.substring("minecraft:".length());
        }
        return "air".equals(s) ? "" : s;
    }

    public static String normalizeStationDisplay(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.trim().replaceAll("\\s+", " ");
    }

    /**
     * Canonical lookup key for a station role name so {@code "serving barrel"}, {@code "Serving Barrel"},
     * {@code "serving_barrel"}, and {@code "serving-barrel"} all bind cleanly to the same role.
     */
    public static String normalizeStationKey(String raw) {
        String display = normalizeStationDisplay(raw);
        if (display.isEmpty()) {
            return "";
        }
        String key = display.toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
        for (int i = 0; i < key.length(); i++) {
            char c = key.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) {
                throw new IllegalArgumentException("Invalid station name '" + raw + "' (use letters, digits, spaces, _, -)");
            }
        }
        return key;
    }

    public static Map<String, Integer> normalizeInputs(Map<String, Integer> raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> clean = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : raw.entrySet()) {
            String id = normalizeItemId(e.getKey());
            Integer v = e.getValue();
            if (!id.isEmpty() && v != null && v > 0) {
                clean.merge(id, v, Integer::sum);
            }
        }
        return clean.isEmpty() ? Map.of() : Collections.unmodifiableMap(clean);
    }

    public static String formatInputs(Map<String, Integer> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Map.Entry<String, Integer> e : inputs.entrySet()) {
            if (!first) sb.append(", ");
            first = false;
            sb.append(e.getValue()).append("x ").append(e.getKey());
        }
        return sb.toString();
    }

    public Action action() {
        return action;
    }

    public String itemId() {
        return itemId;
    }

    public int count() {
        return count;
    }

    public String stationName() {
        return stationName;
    }

    public String stationKey() {
        return stationKey;
    }

    public boolean resolved() {
        return resolved;
    }

    public String ambiguityReason() {
        return ambiguityReason;
    }

    public String observedBlockType() {
        return observedBlockType;
    }

    /** Semantic consumed input counts for a {@link Action#CRAFT} step (empty if resolved from catalogue at replay time). */
    public Map<String, Integer> inputs() {
        return inputs;
    }

    /** Observed candidate interpretations for an unresolved step (empty for resolved steps). */
    public List<ObservedCandidate> candidates() {
        return candidates;
    }

    /** Renames the station role while preserving resolved/unresolved status. */
    public DemoStep withStation(String newStationName) {
        String display = normalizeStationDisplay(newStationName);
        if (display.isEmpty()) {
            throw new IllegalArgumentException("Station name must not be blank");
        }
        normalizeStationKey(display);
        return new DemoStep(action, itemId, count, display, resolved, ambiguityReason, observedBlockType, inputs, candidates);
    }

    /**
     * Edits any non-null/positive fields. Passing {@code confirm == true} resolves an unresolved step
     * only if action, itemId, count, and stationName are all valid.
     */
    public DemoStep withEdit(Action newAction,
                             String newItemId,
                             Integer newCount,
                             String newStationName,
                             boolean confirm) {
        Action nextAction = newAction != null ? newAction : this.action;
        String nextItem = newItemId != null ? normalizeItemId(newItemId) : this.itemId;
        int nextCount = newCount != null ? newCount : this.count;
        String nextStation = newStationName != null ? normalizeStationDisplay(newStationName) : this.stationName;
        if (!nextStation.isEmpty()) {
            normalizeStationKey(nextStation);
        }
        boolean nextResolved = this.resolved || confirm;
        String nextReason = nextResolved ? "" : this.ambiguityReason;

        Map<String, Integer> nextInputs = Map.of();
        if (nextAction == Action.CRAFT) {
            boolean itemUnchanged = nextItem.equals(this.itemId);
            if (itemUnchanged && !this.inputs.isEmpty()) {
                nextInputs = scaleInputsIfExact(this.inputs, this.count, nextCount);
            }
        }

        if (nextResolved) {
            if (nextAction == Action.UNRESOLVED) {
                throw new IllegalArgumentException("Cannot confirm step without action (withdraw, deposit, or craft)");
            }
            if (nextItem.isEmpty()) {
                throw new IllegalArgumentException("Cannot confirm step without a valid item id");
            }
            if (nextCount <= 0) {
                throw new IllegalArgumentException("Cannot confirm step without count > 0");
            }
            if (nextStation.isEmpty()) {
                throw new IllegalArgumentException("Cannot confirm step without a station name");
            }
        }
        return new DemoStep(nextAction, nextItem, nextCount, nextStation, nextResolved, nextReason,
                observedBlockType, nextInputs, nextResolved ? List.of() : candidates);
    }

    private static Map<String, Integer> scaleInputsIfExact(Map<String, Integer> oldInputs, int oldCount, int newCount) {
        if (oldInputs.isEmpty() || oldCount <= 0 || newCount <= 0) {
            return Map.of();
        }
        if (oldCount == newCount) {
            return oldInputs;
        }
        Map<String, Integer> scaled = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : oldInputs.entrySet()) {
            int val = e.getValue();
            if ((val * newCount) % oldCount != 0) {
                return Map.of(); // non-integral scaling -> fall back to catalogue recipe at replay time
            }
            scaled.put(e.getKey(), (val * newCount) / oldCount);
        }
        return Collections.unmodifiableMap(scaled);
    }

    public String describeShort() {
        if (!resolved) {
            String where = stationName.isEmpty() ? "unknown station" : "\"" + stationName + "\"";
            return "[UNRESOLVED] at " + where;
        }
        if (action == Action.CRAFT) {
            StringBuilder sb = new StringBuilder();
            sb.append("CRAFT ").append(count).append("x ").append(itemId);
            if (!inputs.isEmpty()) {
                sb.append(" (using ").append(formatInputs(inputs)).append(')');
            }
            sb.append(" at \"").append(stationName).append('"');
            return sb.toString();
        }
        String prep = action == Action.WITHDRAW ? "from" : "to";
        return action.name() + " " + count + "x " + itemId + " " + prep + " \"" + stationName + "\"";
    }

    public String formatSummaryLine(int oneBasedIndex) {
        if (resolved) {
            return oneBasedIndex + ". " + describeShort();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(oneBasedIndex).append(". [UNRESOLVED]");
        if (!stationName.isEmpty()) {
            sb.append(" at \"").append(stationName).append("\"");
        }
        if (action != Action.UNRESOLVED && !itemId.isEmpty() && count > 0) {
            sb.append(" (candidate: ").append(action.name()).append(" ").append(count).append("x ").append(itemId).append(")");
        } else if (!candidates.isEmpty()) {
            sb.append(" (candidates: ");
            for (int i = 0; i < candidates.size(); i++) {
                if (i > 0) sb.append(" | ");
                sb.append(candidates.get(i).describe());
            }
            sb.append(')');
        }
        if (!ambiguityReason.isEmpty()) {
            sb.append(" — ").append(ambiguityReason);
        }
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DemoStep that)) return false;
        return count == that.count
                && resolved == that.resolved
                && action == that.action
                && itemId.equals(that.itemId)
                && stationName.equals(that.stationName)
                && stationKey.equals(that.stationKey)
                && ambiguityReason.equals(that.ambiguityReason)
                && observedBlockType.equals(that.observedBlockType)
                && inputs.equals(that.inputs)
                && candidates.equals(that.candidates);
    }

    @Override
    public int hashCode() {
        return Objects.hash(action, itemId, count, stationName, stationKey, resolved,
                ambiguityReason, observedBlockType, inputs, candidates);
    }

    @Override
    public String toString() {
        return describeShort();
    }
}

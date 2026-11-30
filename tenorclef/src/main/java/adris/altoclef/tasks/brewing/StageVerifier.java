package adris.altoclef.tasks.brewing;

import java.util.Optional;

/**
 * Reads a finished brewing cycle back from the stand and compares every bottle with what the recipe promised.
 * <p>
 * The timer ending is not success: the stand must show the reagent consumed and each bottle holding the exact form
 * and potion type the graph predicts, otherwise the job stops with the observed components named.
 * Only armed once the loaded reagent has actually been seen in the ingredient slot, so a click that has not synced yet
 * can never be mistaken for a finished brew.
 */
public final class StageVerifier {

    public enum Phase {
        IDLE,
        LOADING,
        BREWING
    }

    public sealed interface Result permits Pending, Verified, Mismatch {
    }

    public record Pending() implements Result {
    }

    public record Verified(String detail, int bottles) implements Result {
    }

    public record Mismatch(String detail) implements Result {
    }

    private final BrewingGraph graph;
    private Phase phase = Phase.IDLE;
    private String reagent;
    private final PotionState[] expected = new PotionState[BrewingStandSnapshot.BOTTLE_COUNT];
    private final PotionState[] before = new PotionState[BrewingStandSnapshot.BOTTLE_COUNT];

    public StageVerifier(BrewingGraph graph) {
        this.graph = graph;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    public void reset() {
        phase = Phase.IDLE;
        reagent = null;
    }

    /** Called when the click that places {@code reagentItemId} into the ingredient slot is issued. */
    public void begin(BrewingStandSnapshot standBeforeLoad, String reagentItemId) {
        this.reagent = BrewItemSnapshot.normalizeIdOrEmpty(reagentItemId);
        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            PotionState s = standBeforeLoad.bottleState(i);
            before[i] = s;
            expected[i] = s == null ? null : graph.apply(s, reagent).orElse(s);
        }
        phase = Phase.LOADING;
    }

    public Result check(BrewingStandSnapshot now) {
        if (phase == Phase.IDLE) {
            return new Pending();
        }
        BrewItemSnapshot ing = now.ingredientSlot();
        if (phase == Phase.LOADING) {
            if (ing.isItem(reagent)) {
                phase = Phase.BREWING;
            }
            return new Pending();
        }
        // BREWING: finished once the reagent is gone (leaving only its empty container, if it has one) and the stand is idle.
        String remainder = BrewingRules.remainderOf(reagent);
        boolean slotSettled = ing.isEmpty() || (remainder != null && ing.isItem(remainder));
        if (now.isBrewing() || !slotSettled) {
            return new Pending();
        }
        StringBuilder diff = new StringBuilder();
        int checked = 0;
        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            if (expected[i] == null) {
                continue;
            }
            checked++;
            BrewItemSnapshot actual = now.bottle(i);
            if (!expected[i].matches(actual)) {
                if (diff.length() > 0) diff.append("; ");
                diff.append("slot ").append(i).append(" expected ").append(expected[i]).append(" (")
                        .append(PotionCatalog.displayName(expected[i])).append(") after ")
                        .append(BrewingRules.shortName(reagent)).append(" but found ").append(actual.describe());
            }
        }
        phase = Phase.IDLE;
        if (diff.length() > 0) {
            return new Mismatch("brew stage verification failed: " + diff);
        }
        return new Verified(describeStage(), checked);
    }

    private String describeStage() {
        StringBuilder sb = new StringBuilder(BrewingRules.shortName(reagent)).append(':');
        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            if (before[i] == null) continue;
            sb.append(' ').append(i).append('=').append(before[i].key()).append("->").append(expected[i].key());
        }
        return sb.toString();
    }

    /** What the cycle was loaded to do, for logs; empty when idle. */
    public Optional<String> currentStage() {
        return phase == Phase.IDLE ? Optional.empty() : Optional.of(describeStage());
    }
}

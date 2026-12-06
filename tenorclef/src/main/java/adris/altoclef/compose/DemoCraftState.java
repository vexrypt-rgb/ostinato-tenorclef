package adris.altoclef.compose;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java verification state machine for replaying a single resolved {@link DemoStep.Action#CRAFT}
 * step against fresh {@link DemoCraftingSnapshot} observations.
 * <p>
 * Verifies:
 * <ul>
 *     <li>Required recipe inputs exist before crafting starts.</li>
 *     <li>Exact crafted output delta is confirmed in player inventory (not just cursor or preview slot).</li>
 *     <li>Cursor and 3x3 crafting grid are empty before declaring success.</li>
 *     <li>Zero unrelated player items were mutated during crafting.</li>
 *     <li>Stalled ticks and total ticks are bounded so crafting can never spin forever.</li>
 * </ul>
 */
public final class DemoCraftState {

    public enum Status {
        PENDING,
        IN_PROGRESS,
        CLEANUP_CURSOR,
        CLEANUP_GRID,
        SUCCEEDED,
        FAILED
    }

    public enum FailureKind {
        NONE,
        INSUFFICIENT_INPUTS,
        UNRELATED_ITEM_CHANGED,
        STALLED,
        TICK_LIMIT_EXCEEDED
    }

    public record Decision(Status status,
                           FailureKind failureKind,
                           String message,
                           int craftedSoFar,
                           int targetCount) {
    }

    public static final int DEFAULT_MAX_STALLED_TICKS = 100;
    public static final int DEFAULT_MAX_TICKS = 400;

    private final int oneBasedStepIndex;
    private final DemoStep step;
    private final Map<String, Integer> requiredInputs;
    private final Set<String> allowedItems;
    private final int maxStalledTicks;
    private final int maxTicks;

    private Status status = Status.PENDING;
    private FailureKind failureKind = FailureKind.NONE;
    private String message = "";

    private boolean initialized = false;
    private int initialOutputInPlayer = 0;
    private Map<String, Integer> initialInputsOwned = Map.of();
    private Map<String, Integer> baselineUnrelated = Map.of();

    private int ticksEvaluated = 0;
    private int stalledTicks = 0;
    private Map<String, Integer> lastPlayerCounts;
    private Map<String, Integer> lastGridCounts;
    private String lastCursorItem = "";
    private int lastCursorCount = 0;

    public DemoCraftState(int oneBasedStepIndex,
                          DemoStep step,
                          Map<String, Integer> requiredInputs) {
        this(oneBasedStepIndex, step, requiredInputs, DEFAULT_MAX_STALLED_TICKS, DEFAULT_MAX_TICKS);
    }

    public DemoCraftState(int oneBasedStepIndex,
                          DemoStep step,
                          Map<String, Integer> requiredInputs,
                          int maxStalledTicks,
                          int maxTicks) {
        this.oneBasedStepIndex = oneBasedStepIndex;
        this.step = Objects.requireNonNull(step, "step");
        if (!step.resolved() || step.action() != DemoStep.Action.CRAFT) {
            throw new IllegalArgumentException("Expected resolved CRAFT step for step #" + oneBasedStepIndex);
        }
        this.requiredInputs = DemoStep.normalizeInputs(requiredInputs);
        Set<String> allowed = new LinkedHashSet<>();
        allowed.add(step.itemId());
        allowed.addAll(this.requiredInputs.keySet());
        // Allow standard vanilla vessel return byproducts when filled vessels are recipe inputs.
        if (this.requiredInputs.keySet().stream().anyMatch(k -> k.endsWith("_bucket"))) {
            allowed.add("bucket");
        }
        if (this.requiredInputs.containsKey("honey_bottle")) {
            allowed.add("glass_bottle");
        }
        this.allowedItems = Set.copyOf(allowed);
        this.maxStalledTicks = Math.max(1, maxStalledTicks);
        this.maxTicks = Math.max(1, maxTicks);
    }

    public Status status() {
        return status;
    }

    public FailureKind failureKind() {
        return failureKind;
    }

    public String message() {
        return message;
    }

    public int initialOutputInPlayer() {
        return initialOutputInPlayer;
    }

    /**
     * Checks fresh inventory counts (before opening the crafting table) for missing inputs.
     * Returns null if all required inputs are available, otherwise a clear diagnostic message.
     */
    public String checkPreconditionInputs(Map<String, Integer> playerCounts) {
        for (Map.Entry<String, Integer> req : requiredInputs.entrySet()) {
            int have = playerCounts == null ? 0 : playerCounts.getOrDefault(req.getKey(), 0);
            if (have < req.getValue()) {
                return stepPrefix() + ": insufficient inputs for " + step.count() + "x " + step.itemId()
                        + " (need " + req.getValue() + "x " + req.getKey() + ", have " + have + ")";
            }
        }
        return null;
    }

    public Decision evaluate(DemoCraftingSnapshot snap) {
        Objects.requireNonNull(snap, "snap");
        if (status == Status.SUCCEEDED || status == Status.FAILED) {
            return new Decision(status, failureKind, message,
                    status == Status.SUCCEEDED ? step.count() : 0, step.count());
        }

        String outId = step.itemId();
        Map<String, Integer> owned = snap.totalOwnedCounts();

        if (!initialized) {
            initialized = true;
            status = Status.IN_PROGRESS;
            initialOutputInPlayer = snap.countInPlayer(outId);
            Map<String, Integer> initIn = new LinkedHashMap<>();
            for (String inKey : requiredInputs.keySet()) {
                initIn.put(inKey, owned.getOrDefault(inKey, 0));
            }
            initialInputsOwned = Map.copyOf(initIn);
            baselineUnrelated = unrelatedOwned(owned);

            String missing = checkPreconditionInputs(owned);
            if (missing != null) {
                return fail(FailureKind.INSUFFICIENT_INPUTS, missing, 0);
            }
        }

        // Safety invariant: zero unrelated item mutations.
        Map<String, Integer> nowUnrelated = unrelatedOwned(owned);
        if (!nowUnrelated.equals(baselineUnrelated)) {
            return fail(FailureKind.UNRELATED_ITEM_CHANGED,
                    stepPrefix() + ": unrelated items changed during craft (before=" + baselineUnrelated
                            + ", now=" + nowUnrelated + ")",
                    Math.max(0, snap.countInPlayer(outId) - initialOutputInPlayer));
        }

        int craftedInPlayer = Math.max(0, snap.countInPlayer(outId) - initialOutputInPlayer);
        int outputOnCursor = snap.cursorMatches(outId) ? snap.cursorCount() : 0;
        int craftedOwned = Math.max(0, snap.countTotalOwned(outId) - initialOutputInPlayer);

        // Completion check: target output confirmed in player inventory + cursor empty + crafting grid empty.
        if (craftedInPlayer >= step.count() && snap.cursorEmpty() && snap.gridEmpty()) {
            status = Status.SUCCEEDED;
            failureKind = FailureKind.NONE;
            message = stepPrefix() + ": verified crafted " + craftedInPlayer + "x " + outId;
            return new Decision(status, failureKind, message, craftedInPlayer, step.count());
        }

        // If target output is already produced (possibly still on cursor or with leftover items in grid),
        // clean up cursor and grid cleanly instead of crafting extra batches.
        if (craftedInPlayer + outputOnCursor >= step.count()) {
            if (!snap.cursorEmpty()) {
                return checkBoundsAndReturn(snap, Status.CLEANUP_CURSOR,
                        stepPrefix() + ": moving crafted output from cursor to inventory", craftedOwned);
            }
            if (!snap.gridEmpty()) {
                return checkBoundsAndReturn(snap, Status.CLEANUP_GRID,
                        stepPrefix() + ": returning leftover crafting grid items to inventory", craftedInPlayer);
            }
        }

        // Mid-craft input sufficiency check: if we haven't finished crafting yet, ensure remaining owned inputs
        // are still non-zero when grid is empty and nothing has been crafted for remaining target.
        if (craftedOwned < step.count() && snap.gridEmpty() && snap.cursorEmpty()) {
            // Check how much of each input is still needed for the remaining crafts (proportionally).
            int remainingOut = step.count() - craftedOwned;
            for (Map.Entry<String, Integer> req : requiredInputs.entrySet()) {
                int totalReq = req.getValue();
                int minNeededForRemaining = (int) Math.ceil((double) totalReq * remainingOut / step.count());
                int haveNow = owned.getOrDefault(req.getKey(), 0);
                if (haveNow < minNeededForRemaining) {
                    return fail(FailureKind.INSUFFICIENT_INPUTS,
                            stepPrefix() + ": insufficient inputs mid-craft for remaining " + remainingOut + "x " + outId
                                    + " (need " + minNeededForRemaining + "x " + req.getKey() + ", have " + haveNow + ")",
                            craftedOwned);
                }
            }
        }

        return checkBoundsAndReturn(snap, Status.IN_PROGRESS,
                stepPrefix() + ": crafted " + craftedInPlayer + "/" + step.count() + "x " + outId,
                craftedOwned);
    }

    private Decision checkBoundsAndReturn(DemoCraftingSnapshot snap,
                                          Status nextStatus,
                                          String progressMsg,
                                          int craftedSoFar) {
        ticksEvaluated++;
        if (lastPlayerCounts != null) {
            boolean unchanged = snap.playerCounts().equals(lastPlayerCounts)
                    && snap.gridCounts().equals(lastGridCounts)
                    && snap.cursorItemId().equals(lastCursorItem)
                    && snap.cursorCount() == lastCursorCount;
            if (unchanged) {
                if (++stalledTicks >= maxStalledTicks) {
                    return fail(FailureKind.STALLED,
                            stepPrefix() + ": crafting stalled after " + stalledTicks + " ticks ("
                                    + craftedSoFar + "/" + step.count() + " crafted)",
                            craftedSoFar);
                }
            } else {
                stalledTicks = 0;
            }
        }
        lastPlayerCounts = snap.playerCounts();
        lastGridCounts = snap.gridCounts();
        lastCursorItem = snap.cursorItemId();
        lastCursorCount = snap.cursorCount();

        if (ticksEvaluated > maxTicks) {
            return fail(FailureKind.TICK_LIMIT_EXCEEDED,
                    stepPrefix() + ": exceeded bounded crafting tick limit (" + maxTicks + ")",
                    craftedSoFar);
        }

        status = nextStatus;
        message = progressMsg;
        return new Decision(status, FailureKind.NONE, message, craftedSoFar, step.count());
    }

    private Decision fail(FailureKind kind, String msg, int craftedSoFar) {
        status = Status.FAILED;
        failureKind = kind;
        message = msg;
        return new Decision(status, failureKind, message, craftedSoFar, step.count());
    }

    private Map<String, Integer> unrelatedOwned(Map<String, Integer> owned) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : owned.entrySet()) {
            if (!allowedItems.contains(e.getKey())) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    private String stepPrefix() {
        return "Step " + oneBasedStepIndex + " (" + step.describeShort() + ")";
    }
}

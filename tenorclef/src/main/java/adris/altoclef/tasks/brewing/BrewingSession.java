package adris.altoclef.tasks.brewing;

import adris.altoclef.tasksystem.FailureReason;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Persistent pure-Java session ledger for a brewing job.
 * <p>
 * Survives {@code SingleTaskChain} {@code interrupt -> reset -> resume} cycles so metrics,
 * retry bounds, and terminal outcomes stay coherent, while stage progression is ALWAYS derived
 * from actual live observed stand/inventory contents.
 */
public final class BrewingSession {

    public static final int MAX_OPEN_RETRIES = 6;
    public static final int MAX_STALLED_CLICKS = 8;
    public static final int MAX_SUPPLY_CYCLES = 6;
    public static final int MAX_ACQUIRE_ROUNDS = 3;
    public static final int MAX_BREW_START_WAIT_TICKS = 100;  // 5s for brewing to begin once ingredient+fuel present
    public static final int MAX_BREW_STALL_TICKS = 600;       // 30s without brewTicks changing (vanilla brew is 20s)

    private final BrewRequest request;
    private BrewingOutcome outcome;

    private final Map<String, Integer> reagentLoads = new TreeMap<>();
    private int fuelLoads = 0;
    private int stagesVerified = 0;
    private int interruptCount = 0;

    private int openRetries = 0;
    private int supplyCycles = 0;
    private int acquireRounds = 0;

    /** Known supply counts observed in nearby supply containers keyed by canonical block key. */
    private final Map<String, SupplyCounts> inspectedContainers = new LinkedHashMap<>();

    // —— Order baseline: "make N" counts potions produced beyond what the player already held at start. ——
    private int[] baselines = null;
    /** What the player held of each order's potion when the job first started, for either kind of order. */
    private int[] startCounts = null;
    private boolean standClaimed = false;

    public BrewingSession(BrewRequest request) {
        this.request = Objects.requireNonNull(request, "request");
        this.outcome = BrewingOutcome.running(request.totalCount());
    }

    public BrewRequest request() {
        return request;
    }

    public BrewJob job() {
        return request.job();
    }

    public BrewingOutcome outcome() {
        return outcome;
    }

    public boolean isTerminal() {
        return outcome.isTerminal();
    }

    public Map<String, Integer> reagentLoads() {
        return Collections.unmodifiableMap(reagentLoads);
    }

    public int reagentLoads(String itemId) {
        return reagentLoads.getOrDefault(BrewItemSnapshot.normalizeIdOrEmpty(itemId), 0);
    }

    public int fuelLoads() {
        return fuelLoads;
    }

    public int stagesVerified() {
        return stagesVerified;
    }

    public int interruptCount() {
        return interruptCount;
    }

    public int openRetries() {
        return openRetries;
    }

    public int supplyCycles() {
        return supplyCycles;
    }

    public void recordInterrupt() {
        interruptCount++;
    }

    /**
     * Records how many exact finished potions of each order the player held when the job first started
     * (once per session). Absolute orders ("end up holding N") start from zero.
     */
    public void initBaselineIfNeeded(int[] finalsInInventoryNow) {
        if (baselines == null) {
            int[] b = new int[job().size()];
            int[] start = new int[b.length];
            for (int i = 0; i < b.length; i++) {
                start[i] = Math.max(0, finalsInInventoryNow[i]);
                b[i] = request.orders().get(i).absolute() ? 0 : start[i];
            }
            baselines = b;
            startCounts = start;
        }
    }

    private int start(int order) {
        return startCounts == null ? 0 : startCounts[order];
    }

    /**
     * Potions this job has to make: for a relative order its count; for an absolute order ("end up holding N") only
     * what was missing when the job started.
     */
    public int requestedTotal() {
        int total = 0;
        for (int i = 0; i < job().size(); i++) {
            BrewOrder o = request.orders().get(i);
            total += o.absolute() ? Math.max(0, o.count() - start(i)) : o.count();
        }
        return total;
    }

    public boolean hasBaseline() {
        return baselines != null;
    }

    public int baseline(int order) {
        return baselines == null ? 0 : baselines[order];
    }

    /** For every order, the exact finished-potion count the player's inventory must reach. */
    public int[] targetTotals() {
        int[] t = new int[job().size()];
        for (int i = 0; i < t.length; i++) {
            t[i] = baseline(i) + request.orders().get(i).count();
        }
        return t;
    }

    /** Potions made since the job started, capped at what each order has to make. */
    public int producedSoFar(int[] finalsInInventoryNow) {
        int produced = 0;
        for (int i = 0; i < job().size(); i++) {
            BrewOrder o = request.orders().get(i);
            int now = finalsInInventoryNow == null || i >= finalsInInventoryNow.length ? 0 : finalsInInventoryNow[i];
            int wanted = o.absolute() ? Math.max(0, o.count() - start(i)) : o.count();
            produced += Math.min(wanted, Math.max(0, now - start(i)));
        }
        return produced;
    }

    /**
     * The stand is "claimed" once this session has inspected it idle and found only a consistent state of the
     * requested recipe chain. Survives interrupt/reset so an in-progress brew we started is never mistaken for
     * a foreign batch, while a fresh session refuses to touch a stand that is already brewing.
     */
    public boolean isStandClaimed() {
        return standClaimed;
    }

    public void claimStand() {
        standClaimed = true;
    }

    public void recordReagentLoad(String itemId) {
        reagentLoads.merge(BrewItemSnapshot.normalizeIdOrEmpty(itemId), 1, Integer::sum);
    }

    public void recordFuelLoad() {
        fuelLoads++;
    }

    public void recordStageVerified() {
        stagesVerified++;
    }

    public boolean incrementOpenRetriesExceeded() {
        openRetries++;
        return openRetries > MAX_OPEN_RETRIES;
    }

    public void resetOpenRetries() {
        openRetries = 0;
    }

    public boolean incrementSupplyCyclesExceeded() {
        supplyCycles++;
        return supplyCycles > MAX_SUPPLY_CYCLES;
    }

    public boolean incrementAcquireRoundsExceeded() {
        acquireRounds++;
        return acquireRounds > MAX_ACQUIRE_ROUNDS;
    }

    public int acquireRounds() {
        return acquireRounds;
    }

    public void recordInspectedContainer(String containerKey, SupplyCounts counts) {
        inspectedContainers.put(containerKey, counts == null ? SupplyCounts.ZERO : counts);
    }

    public boolean hasInspectedContainer(String containerKey) {
        return inspectedContainers.containsKey(containerKey);
    }

    public void clearInspectedContainers() {
        inspectedContainers.clear();
    }

    public Map<String, SupplyCounts> inspectedContainers() {
        return Collections.unmodifiableMap(inspectedContainers);
    }

    public SupplyCounts totalInspectedContainerSupplies() {
        SupplyCounts total = SupplyCounts.ZERO;
        for (SupplyCounts c : inspectedContainers.values()) {
            total = total.plus(c);
        }
        return total;
    }

    public void markSuccess(int producedCount, String detail) {
        if (isTerminal()) return;
        this.outcome = build(BrewingOutcome.Status.SUCCESS, null, producedCount, detail);
    }

    public void markConflict(int producedCount, String detail) {
        fail(BrewingOutcome.Status.STAND_OCCUPIED, FailureReason.PRECONDITION_FAILED, producedCount, detail);
    }

    public void markMissingFuel(int producedCount, String detail) {
        fail(BrewingOutcome.Status.MISSING_FUEL, FailureReason.RESOURCE_MISSING, producedCount, detail);
    }

    public void markMissingSupplies(int producedCount, String detail) {
        fail(BrewingOutcome.Status.MISSING_SUPPLIES, FailureReason.RESOURCE_MISSING, producedCount, detail);
    }

    public void markStandUnavailable(int producedCount, String detail) {
        fail(BrewingOutcome.Status.STAND_UNAVAILABLE, FailureReason.TARGET_UNAVAILABLE, producedCount, detail);
    }

    public void markInventoryFull(int producedCount, String detail) {
        fail(BrewingOutcome.Status.INVENTORY_FULL, FailureReason.INVENTORY_FULL, producedCount, detail);
    }

    public void markVerificationFailed(int producedCount, String detail) {
        fail(BrewingOutcome.Status.VERIFICATION_FAILED, FailureReason.PRECONDITION_FAILED, producedCount, detail);
    }

    public void markInteractionFailed(int producedCount, FailureReason reason, String detail) {
        fail(BrewingOutcome.Status.INTERACTION_FAILED, reason == null ? FailureReason.BACKEND_FAILURE : reason,
                producedCount, detail);
    }

    public void markCancelled(int producedCount, String detail) {
        if (isTerminal()) return;
        this.outcome = build(BrewingOutcome.Status.CANCELLED, null, producedCount, detail);
    }

    private void fail(BrewingOutcome.Status status, FailureReason reason, int producedCount, String detail) {
        if (isTerminal()) return;
        this.outcome = build(status, reason, producedCount, detail);
    }

    private BrewingOutcome build(BrewingOutcome.Status status, FailureReason reason, int producedCount, String detail) {
        return new BrewingOutcome(status, reason, detail, producedCount, requestedTotal(),
                reagentLoads, fuelLoads, stagesVerified);
    }

    @Override
    public String toString() {
        return "BrewingSession{" + request + ", baselines=" + Arrays.toString(baselines) + ", " + outcome + "}";
    }
}

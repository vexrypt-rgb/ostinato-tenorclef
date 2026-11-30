package adris.altoclef.tasks.brewing;

import adris.altoclef.tasksystem.FailureReason;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Structured, actionable outcome reported by {@link BrewPotionTask} to callers and tests.
 */
public final class BrewingOutcome {

    public enum Status {
        RUNNING,
        SUCCESS,
        STAND_OCCUPIED,
        MISSING_FUEL,
        MISSING_SUPPLIES,
        STAND_UNAVAILABLE,
        INVENTORY_FULL,
        INTERACTION_FAILED,
        /** A cycle finished but a bottle did not become the potion the recipe promised. */
        VERIFICATION_FAILED,
        CANCELLED
    }

    private final Status status;
    private final FailureReason failureReason;
    private final String detail;
    private final int producedCount;
    private final int requestedCount;
    private final Map<String, Integer> reagentLoads;
    private final int fuelLoads;
    private final int stagesVerified;

    public BrewingOutcome(Status status,
                          FailureReason failureReason,
                          String detail,
                          int producedCount,
                          int requestedCount,
                          Map<String, Integer> reagentLoads,
                          int fuelLoads,
                          int stagesVerified) {
        this.status = Objects.requireNonNull(status, "status");
        this.failureReason = failureReason;
        this.detail = detail == null ? "" : detail;
        this.producedCount = Math.max(0, producedCount);
        this.requestedCount = Math.max(0, requestedCount);
        this.reagentLoads = Collections.unmodifiableMap(new TreeMap<>(reagentLoads));
        this.fuelLoads = Math.max(0, fuelLoads);
        this.stagesVerified = Math.max(0, stagesVerified);
    }

    public static BrewingOutcome running(int requestedCount) {
        return new BrewingOutcome(Status.RUNNING, null, "running", 0, requestedCount, Map.of(), 0, 0);
    }

    public Status status() {
        return status;
    }

    public FailureReason failureReason() {
        return failureReason;
    }

    public String detail() {
        return detail;
    }

    public int producedCount() {
        return producedCount;
    }

    public int requestedCount() {
        return requestedCount;
    }

    /** How many times each reagent item was loaded into the ingredient slot (item id to count). */
    public Map<String, Integer> reagentLoads() {
        return reagentLoads;
    }

    public int reagentLoads(String itemId) {
        return reagentLoads.getOrDefault(BrewItemSnapshot.normalizeIdOrEmpty(itemId), 0);
    }

    public int fuelLoads() {
        return fuelLoads;
    }

    /** Cycles whose result was read back from the stand and matched the recipe. */
    public int stagesVerified() {
        return stagesVerified;
    }

    public boolean isTerminal() {
        return status != Status.RUNNING;
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }

    public boolean isFailure() {
        return status != Status.RUNNING && status != Status.SUCCESS && status != Status.CANCELLED;
    }

    @Override
    public String toString() {
        return status + (detail.isEmpty() ? "" : ": " + detail)
                + " [produced=" + producedCount + "/" + requestedCount
                + ", reagentLoads=" + reagentLoads
                + ", fuelLoads=" + fuelLoads
                + ", stagesVerified=" + stagesVerified + "]";
    }
}

package adris.altoclef.tasks.husbandry;

import adris.altoclef.tasksystem.FailureReason;

import java.util.Objects;

/**
 * Structured, actionable outcome reported by husbandry tasks ({@link BreedCowsTask}, {@link PenHusbandryTask})
 * and aggregated by {@link RanchScheduler}.
 */
public final class HusbandryOutcome {

    public enum Status {
        RUNNING,
        SUCCESS,
        FEED_SHORTAGE,
        LEAD_SHORTAGE,
        PEN_UNAVAILABLE,
        NO_BREEDING_PAIR,
        NO_TARGET_ANIMALS,
        INTERACTION_FAILED,
        FROZEN_UNCERTAIN,
        CANCELLED
    }

    private final Status status;
    private final FailureReason failureReason;
    private final String detail;
    private final int observedCount;
    private final int targetCount;
    private final int birthsObserved;
    private final int wheatConsumed;
    private final int cullsCompleted;
    private final int dropsVerified;
    private final int animalsTransported;
    private final int leadsUsed;

    public HusbandryOutcome(Status status,
                            FailureReason failureReason,
                            String detail,
                            int observedCount,
                            int targetCount,
                            int birthsObserved,
                            int wheatConsumed) {
        this(status, failureReason, detail, observedCount, targetCount, birthsObserved, wheatConsumed,
                0, 0, 0, 0);
    }

    public HusbandryOutcome(Status status,
                            FailureReason failureReason,
                            String detail,
                            int observedCount,
                            int targetCount,
                            int birthsObserved,
                            int feedConsumed,
                            int cullsCompleted,
                            int dropsVerified,
                            int animalsTransported,
                            int leadsUsed) {
        this.status = Objects.requireNonNull(status, "status");
        this.failureReason = failureReason;
        this.detail = detail == null ? "" : detail;
        this.observedCount = Math.max(0, observedCount);
        this.targetCount = Math.max(0, targetCount);
        this.birthsObserved = Math.max(0, birthsObserved);
        this.wheatConsumed = Math.max(0, feedConsumed);
        this.cullsCompleted = Math.max(0, cullsCompleted);
        this.dropsVerified = Math.max(0, dropsVerified);
        this.animalsTransported = Math.max(0, animalsTransported);
        this.leadsUsed = Math.max(0, leadsUsed);
    }

    public static HusbandryOutcome running(int observedCount, int targetCount, int birthsObserved, int wheatConsumed) {
        return new HusbandryOutcome(Status.RUNNING, null, "running",
                observedCount, targetCount, birthsObserved, wheatConsumed);
    }

    public static HusbandryOutcome running(int observedCount, int targetCount, int birthsObserved, int feedConsumed,
                                           int cullsCompleted, int dropsVerified, int animalsTransported, int leadsUsed) {
        return new HusbandryOutcome(Status.RUNNING, null, "running",
                observedCount, targetCount, birthsObserved, feedConsumed,
                cullsCompleted, dropsVerified, animalsTransported, leadsUsed);
    }

    public static HusbandryOutcome success(int observedCount, int targetCount, int birthsObserved, int wheatConsumed, String detail) {
        return new HusbandryOutcome(Status.SUCCESS, null, detail,
                observedCount, targetCount, birthsObserved, wheatConsumed);
    }

    public static HusbandryOutcome success(int observedCount, int targetCount, int birthsObserved, int feedConsumed,
                                           int cullsCompleted, int dropsVerified, int animalsTransported, int leadsUsed,
                                           String detail) {
        return new HusbandryOutcome(Status.SUCCESS, null, detail,
                observedCount, targetCount, birthsObserved, feedConsumed,
                cullsCompleted, dropsVerified, animalsTransported, leadsUsed);
    }

    public static HusbandryOutcome failure(Status status, FailureReason reason,
                                           int observedCount, int targetCount, int birthsObserved, int wheatConsumed,
                                           String detail) {
        return new HusbandryOutcome(status, reason, detail,
                observedCount, targetCount, birthsObserved, wheatConsumed);
    }

    public static HusbandryOutcome failure(Status status, FailureReason reason,
                                           int observedCount, int targetCount, int birthsObserved, int feedConsumed,
                                           int cullsCompleted, int dropsVerified, int animalsTransported, int leadsUsed,
                                           String detail) {
        return new HusbandryOutcome(status, reason, detail,
                observedCount, targetCount, birthsObserved, feedConsumed,
                cullsCompleted, dropsVerified, animalsTransported, leadsUsed);
    }

    public static HusbandryOutcome cancelled(int observedCount, int targetCount, int birthsObserved, int wheatConsumed, String detail) {
        return new HusbandryOutcome(Status.CANCELLED, null, detail,
                observedCount, targetCount, birthsObserved, wheatConsumed);
    }

    public static HusbandryOutcome cancelled(int observedCount, int targetCount, int birthsObserved, int feedConsumed,
                                             int cullsCompleted, int dropsVerified, int animalsTransported, int leadsUsed,
                                             String detail) {
        return new HusbandryOutcome(Status.CANCELLED, null, detail,
                observedCount, targetCount, birthsObserved, feedConsumed,
                cullsCompleted, dropsVerified, animalsTransported, leadsUsed);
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

    public int observedCount() {
        return observedCount;
    }

    public int targetCount() {
        return targetCount;
    }

    public int birthsObserved() {
        return birthsObserved;
    }

    public int wheatConsumed() {
        return wheatConsumed;
    }

    public int feedConsumed() {
        return wheatConsumed;
    }

    public int cullsCompleted() {
        return cullsCompleted;
    }

    public int dropsVerified() {
        return dropsVerified;
    }

    public int animalsTransported() {
        return animalsTransported;
    }

    public int leadsUsed() {
        return leadsUsed;
    }

    public boolean isTerminal() {
        return status != Status.RUNNING;
    }

    public boolean isSuccess() {
        return status == Status.SUCCESS;
    }

    public boolean isFailure() {
        return isTerminal() && status != Status.SUCCESS && status != Status.CANCELLED;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(status).append("(count=").append(observedCount).append('/').append(targetCount)
                .append(", births=").append(birthsObserved)
                .append(", feed=").append(wheatConsumed);
        if (cullsCompleted > 0 || dropsVerified > 0) {
            sb.append(", culls=").append(cullsCompleted).append(", drops=").append(dropsVerified);
        }
        if (animalsTransported > 0 || leadsUsed > 0) {
            sb.append(", transported=").append(animalsTransported).append(", leads=").append(leadsUsed);
        }
        if (!detail.isEmpty()) {
            sb.append(", ").append(detail);
        }
        sb.append(')');
        return sb.toString();
    }
}

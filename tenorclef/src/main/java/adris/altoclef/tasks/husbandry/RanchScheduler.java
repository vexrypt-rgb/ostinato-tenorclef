package adris.altoclef.tasks.husbandry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java bounded recurring ranch scheduler and cost/activity metrics recorder.
 * <p>
 * Guarantees:
 * <ul>
 *     <li>Background work is strictly proportional to active pens (0 pens -> 0 work).</li>
 *     <li>Bounded visit schedule (O(1) sleep between cycles, no continuous entity/world scanning).</li>
 *     <li>Shares per-pen breeding cooldown maps across visits so adults are not re-probed unnecessarily.</li>
 *     <li>Records visits, full cycles, animals transported, births, culls, drops verified, feed used,
 *         leads used, frozen/uncertain skips, and resource shortage reports.</li>
 * </ul>
 */
public final class RanchScheduler {

    public static final long DEFAULT_VISIT_INTERVAL_TICKS = 1_200L; // 60s
    public static final long MIN_VISIT_INTERVAL_TICKS = 100L;       // 5s

    public enum PollKind {
        INACTIVE,
        SLEEP_UNTIL_DUE,
        VISIT_PEN
    }

    public record PollDecision(PollKind kind,
                               RanchPenAssignment assignment,
                               long waitRemainingTicks) {
        public static PollDecision inactive() {
            return new PollDecision(PollKind.INACTIVE, null, 0L);
        }

        public static PollDecision sleep(long remaining) {
            return new PollDecision(PollKind.SLEEP_UNTIL_DUE, null, Math.max(1L, remaining));
        }

        public static PollDecision visit(RanchPenAssignment assignment) {
            return new PollDecision(PollKind.VISIT_PEN, assignment, 0L);
        }
    }

    public static final class PenStats {
        private int visits;
        private int transported;
        private int births;
        private int culls;
        private int dropsVerified;
        private int feedUsed;
        private int leadsUsed;
        private int frozenSkips;
        private int shortages;
        private int lastObservedAdults;
        private int lastObservedBabies;
        private HusbandryOutcome.Status lastStatus = HusbandryOutcome.Status.RUNNING;
        private String lastDetail = "";

        public int visits() { return visits; }
        public int transported() { return transported; }
        public int births() { return births; }
        public int culls() { return culls; }
        public int dropsVerified() { return dropsVerified; }
        public int feedUsed() { return feedUsed; }
        public int leadsUsed() { return leadsUsed; }
        public int frozenSkips() { return frozenSkips; }
        public int shortages() { return shortages; }
        public int lastObservedAdults() { return lastObservedAdults; }
        public int lastObservedBabies() { return lastObservedBabies; }
        public HusbandryOutcome.Status lastStatus() { return lastStatus; }
        public String lastDetail() { return lastDetail; }

        public String summary() {
            return "visits=" + visits + " adults=" + lastObservedAdults + " babies=" + lastObservedBabies
                    + " transported=" + transported + " births=" + births + " culls=" + culls
                    + " drops=" + dropsVerified + " feed=" + feedUsed + " leads=" + leadsUsed
                    + " status=" + lastStatus;
        }
    }

    public record MetricsSnapshot(int activePens,
                                  int visitsCompleted,
                                  int cyclesCompleted,
                                  int animalsTransported,
                                  int birthsObserved,
                                  int cullsCompleted,
                                  int dropsVerified,
                                  int feedUsed,
                                  int leadsUsed,
                                  int frozenSkippedVisits,
                                  int shortageReports,
                                  long pollCalls,
                                  long workDispatches) {

        public String summary() {
            return "pens=" + activePens
                    + " cycles=" + cyclesCompleted
                    + " visits=" + visitsCompleted
                    + " transported=" + animalsTransported
                    + " births=" + birthsObserved
                    + " culls=" + cullsCompleted
                    + " drops=" + dropsVerified
                    + " feed=" + feedUsed
                    + " leads=" + leadsUsed
                    + " frozen=" + frozenSkippedVisits
                    + " shortages=" + shortageReports;
        }
    }

    private final List<RanchPenAssignment> pens = new ArrayList<>();
    private final Map<String, PenStats> penStats = new LinkedHashMap<>();
    private final Map<String, Map<Integer, Long>> penCooldowns = new HashMap<>();

    private boolean running = false;
    private long visitIntervalTicks = DEFAULT_VISIT_INTERVAL_TICKS;
    private long nextCycleDueTick = 0L;
    private int currentCycleIndex = 0;
    private boolean cycleInProgress = false;

    // Aggregate metrics
    private int visitsCompleted = 0;
    private int cyclesCompleted = 0;
    private int animalsTransported = 0;
    private int birthsObserved = 0;
    private int cullsCompleted = 0;
    private int dropsVerified = 0;
    private int feedUsed = 0;
    private int leadsUsed = 0;
    private int frozenSkippedVisits = 0;
    private int shortageReports = 0;
    private long pollCalls = 0L;
    private long workDispatches = 0L;

    public synchronized void addOrReplacePen(RanchPenAssignment assignment) {
        Objects.requireNonNull(assignment, "assignment");
        for (int i = 0; i < pens.size(); i++) {
            if (pens.get(i).id().equalsIgnoreCase(assignment.id())) {
                pens.set(i, assignment);
                penStats.computeIfAbsent(assignment.id(), k -> new PenStats());
                penCooldowns.computeIfAbsent(assignment.id(), k -> new HashMap<>());
                return;
            }
        }
        pens.add(assignment);
        penStats.put(assignment.id(), new PenStats());
        penCooldowns.put(assignment.id(), new HashMap<>());
    }

    public synchronized boolean removePen(String id) {
        if (id == null) return false;
        boolean removed = pens.removeIf(p -> p.id().equalsIgnoreCase(id));
        if (removed) {
            if (currentCycleIndex >= pens.size()) {
                currentCycleIndex = 0;
                cycleInProgress = false;
            }
        }
        return removed;
    }

    public synchronized void clearPens() {
        pens.clear();
        penStats.clear();
        penCooldowns.clear();
        running = false;
        cycleInProgress = false;
        currentCycleIndex = 0;
        nextCycleDueTick = 0L;
    }

    public synchronized List<RanchPenAssignment> pens() {
        return Collections.unmodifiableList(new ArrayList<>(pens));
    }

    public synchronized int activePenCount() {
        return pens.size();
    }

    public synchronized boolean isRunning() {
        return running;
    }

    public synchronized long visitIntervalTicks() {
        return visitIntervalTicks;
    }

    public synchronized void start(long intervalTicks, long currentTick) {
        this.visitIntervalTicks = Math.max(MIN_VISIT_INTERVAL_TICKS, intervalTicks);
        this.running = true;
        this.cycleInProgress = false;
        this.currentCycleIndex = 0;
        this.nextCycleDueTick = currentTick;
    }

    public synchronized void stop() {
        this.running = false;
        this.cycleInProgress = false;
    }

    public synchronized void triggerImmediateCycle(long currentTick) {
        this.nextCycleDueTick = currentTick;
        this.cycleInProgress = false;
        this.currentCycleIndex = 0;
    }

    public synchronized Map<Integer, Long> cooldownMapForPen(String penId) {
        return penCooldowns.computeIfAbsent(penId, k -> new HashMap<>());
    }

    public synchronized PenStats statsForPen(String penId) {
        return penStats.get(penId);
    }

    /**
     * Bounded O(1) scheduler poll. Returns {@link PollKind#INACTIVE} when stopped or no pens exist,
     * {@link PollKind#SLEEP_UNTIL_DUE} between cycles (zero busy-looping!), and {@link PollKind#VISIT_PEN}
     * for each pen once per cycle.
     */
    public synchronized PollDecision pollNextVisit(long currentTick) {
        pollCalls++;
        if (!running || pens.isEmpty()) {
            return PollDecision.inactive();
        }
        if (!cycleInProgress) {
            if (currentTick < nextCycleDueTick) {
                return PollDecision.sleep(nextCycleDueTick - currentTick);
            }
            cycleInProgress = true;
            currentCycleIndex = 0;
        }
        if (currentCycleIndex >= pens.size()) {
            cycleInProgress = false;
            currentCycleIndex = 0;
            cyclesCompleted++;
            nextCycleDueTick = currentTick + visitIntervalTicks;
            return PollDecision.sleep(visitIntervalTicks);
        }
        RanchPenAssignment next = pens.get(currentCycleIndex);
        workDispatches++;
        return PollDecision.visit(next);
    }

    /**
     * Records the completion of a single pen visit and advances the round-robin cursor.
     */
    public synchronized void recordVisitResult(String penId,
                                               HusbandryOutcome outcome,
                                               int observedAdults,
                                               int observedBabies,
                                               long currentTick) {
        Objects.requireNonNull(penId, "penId");
        Objects.requireNonNull(outcome, "outcome");

        visitsCompleted++;
        animalsTransported += outcome.animalsTransported();
        birthsObserved += outcome.birthsObserved();
        cullsCompleted += outcome.cullsCompleted();
        dropsVerified += outcome.dropsVerified();
        feedUsed += outcome.feedConsumed();
        leadsUsed += outcome.leadsUsed();

        boolean frozen = outcome.status() == HusbandryOutcome.Status.FROZEN_UNCERTAIN
                || outcome.status() == HusbandryOutcome.Status.PEN_UNAVAILABLE;
        boolean shortage = outcome.status() == HusbandryOutcome.Status.FEED_SHORTAGE
                || outcome.status() == HusbandryOutcome.Status.LEAD_SHORTAGE;
        if (frozen) {
            frozenSkippedVisits++;
        }
        if (shortage) {
            shortageReports++;
        }

        PenStats ps = penStats.computeIfAbsent(penId, k -> new PenStats());
        ps.visits++;
        ps.transported += outcome.animalsTransported();
        ps.births += outcome.birthsObserved();
        ps.culls += outcome.cullsCompleted();
        ps.dropsVerified += outcome.dropsVerified();
        ps.feedUsed += outcome.feedConsumed();
        ps.leadsUsed += outcome.leadsUsed();
        if (frozen) ps.frozenSkips++;
        if (shortage) ps.shortages++;
        ps.lastObservedAdults = Math.max(0, observedAdults);
        ps.lastObservedBabies = Math.max(0, observedBabies);
        ps.lastStatus = outcome.status();
        ps.lastDetail = outcome.detail();

        // Update remainingLeadCount so already-transported animals are not requested again on subsequent cycles.
        for (int i = 0; i < pens.size(); i++) {
            RanchPenAssignment cur = pens.get(i);
            if (cur.id().equalsIgnoreCase(penId) && cur.remainingLeadCount() > 0) {
                int newRem = Math.max(0, cur.remainingLeadCount() - outcome.animalsTransported());
                // Also if pen already holds at least remainingLeadCount adults, no further leading needed.
                if (observedAdults >= cur.remainingLeadCount() && outcome.isSuccess()) {
                    newRem = 0;
                }
                pens.set(i, cur.withRemainingLeadCount(newRem));
                break;
            }
        }

        if (cycleInProgress) {
            currentCycleIndex++;
            if (currentCycleIndex >= pens.size()) {
                cycleInProgress = false;
                currentCycleIndex = 0;
                cyclesCompleted++;
                nextCycleDueTick = currentTick + visitIntervalTicks;
            }
        }
    }

    public synchronized MetricsSnapshot metrics() {
        return new MetricsSnapshot(
                pens.size(),
                visitsCompleted,
                cyclesCompleted,
                animalsTransported,
                birthsObserved,
                cullsCompleted,
                dropsVerified,
                feedUsed,
                leadsUsed,
                frozenSkippedVisits,
                shortageReports,
                pollCalls,
                workDispatches
        );
    }

    public synchronized void resetMetrics() {
        visitsCompleted = 0;
        cyclesCompleted = 0;
        animalsTransported = 0;
        birthsObserved = 0;
        cullsCompleted = 0;
        dropsVerified = 0;
        feedUsed = 0;
        leadsUsed = 0;
        frozenSkippedVisits = 0;
        shortageReports = 0;
        pollCalls = 0L;
        workDispatches = 0L;
        for (PenStats ps : penStats.values()) {
            ps.visits = 0;
            ps.transported = 0;
            ps.births = 0;
            ps.culls = 0;
            ps.dropsVerified = 0;
            ps.feedUsed = 0;
            ps.leadsUsed = 0;
            ps.frozenSkips = 0;
            ps.shortages = 0;
        }
    }
}

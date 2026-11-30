package adris.altoclef.tasks.replenish;

import java.util.Optional;

/**
 * Pure-Java state machine for a single-courier worksite replenishment job.
 * <p>
 * Enforces every replenishment invariant independent of Minecraft classes:
 * <ul>
 *     <li>Triggers strictly when destination count {@code < triggerBelow} (at-threshold never triggers).</li>
 *     <li>Never withdraws below {@code sourceReserve}; bounds every withdrawal by
 *         {@code min(remainingDeficit, freeInventoryCapacity, sourceSurplus)}.</li>
 *     <li>Rechecks destination count on arrival; if a human player topped it up in transit, deposits
 *         only the remaining deficit and routes carried surplus back to source ({@link Phase#RETURN_SURPLUS}).</li>
 *     <li>Tracks and persists carried order inventory across interruptions and full restarts via
 *         {@link ReplenishmentJournal}, reconciling against live inventory so orders are neither
 *         double-withdrawn nor double-delivered.</li>
 *     <li>Backs off exponentially on source shortage or bounded transient failures rather than busy-looping.</li>
 *     <li>Reacts to external destination observation events (e.g. {@code ContainerSubTracker} updates)
 *         without continuous world scans, and tracks operational cost in {@link ReplenishmentMetrics}.</li>
 * </ul>
 */
public final class ReplenishmentSession {

    public enum Phase {
        IDLE_MONITORING,
        CHECK_DEST,
        WITHDRAW_SOURCE,
        /** Source is at its reserve: craft/acquire the shortfall from reachable supplies (bounded by the rule's cap). */
        ACQUIRE_SHORTFALL,
        DELIVER_DEST,
        RETURN_SURPLUS,
        BACKOFF,
        FAILED,
        CANCELLED
    }

    public enum ScreenActionKind {
        NONE,
        WITHDRAW,
        DEPOSIT
    }

    public record ScreenPlan(ScreenActionKind kind, int exactAmount, String note) {
        public static ScreenPlan none(String note) {
            return new ScreenPlan(ScreenActionKind.NONE, 0, note);
        }

        public static ScreenPlan withdraw(int amount, String note) {
            return new ScreenPlan(ScreenActionKind.WITHDRAW, Math.max(0, amount), note);
        }

        public static ScreenPlan deposit(int amount, String note) {
            return new ScreenPlan(ScreenActionKind.DEPOSIT, Math.max(0, amount), note);
        }
    }

    public static final int DEFAULT_MAX_CONSECUTIVE_FAILURES = 5;
    public static final int DEFAULT_MAX_TRIPS_PER_ORDER = 8;
    public static final long[] DEFAULT_SHORTAGE_BACKOFF_MS = {5_000L, 15_000L, 45_000L, 120_000L};
    public static final long[] DEFAULT_FAILURE_BACKOFF_MS = {2_000L, 5_000L, 15_000L, 45_000L};

    private final ReplenishmentRule rule;
    private final ReplenishmentJournal.Store journalStore;
    private final ReplenishmentMetrics metrics = new ReplenishmentMetrics();
    private final int maxConsecutiveFailures;
    private final int maxTripsPerOrder;
    private final long[] shortageBackoffMs;
    private final long[] failureBackoffMs;
    private final CourierCoordination coord;

    private String claimId = null;
    private int acquiredTotal = 0;
    private int acquireRequest = 0;
    private int acquirePlanned = 0;
    private String acquireMissingNote = "";
    private long clockMs = 0L;
    private boolean peersCoverDest = false;
    private boolean peersCoverDestSeen = false;
    private boolean sourceBlockedByPeer = false;

    private Phase phase = Phase.CHECK_DEST;
    private long orderId = 0L;
    private boolean activeOrder = false;
    private int baselinePersonalCount = 0;
    private int carriedForOrder = 0;
    private int visitCheckpointedWithdraw = 0;
    private int visitCheckpointedDeposit = 0;
    private int plannedDeficit = 0;
    private int tripsInCurrentOrder = 0;
    private boolean partialShortage = false;

    private int lastKnownDestCount = -1;
    private long lastDestCheckMs = 0L;
    private int lastKnownSourceCount = -1;
    private long lastSourceCheckMs = 0L;
    private long lastProcessedExternalDestMs = 0L;

    private long nextCheckMs = 0L;
    private long backoffUntilMs = 0L;
    private int consecutiveShortages = 0;
    private int consecutiveFailures = 0;
    private String lastReport = "initialized";
    private boolean initialized = false;

    public ReplenishmentSession(ReplenishmentRule rule, ReplenishmentJournal.Store journalStore) {
        this(rule, journalStore, DEFAULT_MAX_CONSECUTIVE_FAILURES, DEFAULT_MAX_TRIPS_PER_ORDER,
                DEFAULT_SHORTAGE_BACKOFF_MS, DEFAULT_FAILURE_BACKOFF_MS);
    }

    public ReplenishmentSession(ReplenishmentRule rule,
                                ReplenishmentJournal.Store journalStore,
                                CourierCoordination coord) {
        this(rule, journalStore, coord, DEFAULT_MAX_CONSECUTIVE_FAILURES, DEFAULT_MAX_TRIPS_PER_ORDER,
                DEFAULT_SHORTAGE_BACKOFF_MS, DEFAULT_FAILURE_BACKOFF_MS);
    }

    public ReplenishmentSession(ReplenishmentRule rule,
                                ReplenishmentJournal.Store journalStore,
                                int maxConsecutiveFailures,
                                int maxTripsPerOrder,
                                long[] shortageBackoffMs,
                                long[] failureBackoffMs) {
        this(rule, journalStore, null, maxConsecutiveFailures, maxTripsPerOrder, shortageBackoffMs, failureBackoffMs);
    }

    public ReplenishmentSession(ReplenishmentRule rule,
                                ReplenishmentJournal.Store journalStore,
                                CourierCoordination coord,
                                int maxConsecutiveFailures,
                                int maxTripsPerOrder,
                                long[] shortageBackoffMs,
                                long[] failureBackoffMs) {
        this.coord = coord;
        this.rule = rule;
        this.journalStore = journalStore;
        this.maxConsecutiveFailures = Math.max(1, maxConsecutiveFailures);
        this.maxTripsPerOrder = Math.max(1, maxTripsPerOrder);
        this.shortageBackoffMs = shortageBackoffMs == null || shortageBackoffMs.length == 0
                ? DEFAULT_SHORTAGE_BACKOFF_MS : shortageBackoffMs.clone();
        this.failureBackoffMs = failureBackoffMs == null || failureBackoffMs.length == 0
                ? DEFAULT_FAILURE_BACKOFF_MS : failureBackoffMs.clone();
    }

    public ReplenishmentRule rule() {
        return rule;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isTerminal() {
        return phase == Phase.FAILED || phase == Phase.CANCELLED;
    }

    public boolean isActiveOrder() {
        return activeOrder;
    }

    public long orderId() {
        return orderId;
    }

    public int baselinePersonalCount() {
        return baselinePersonalCount;
    }

    public int carriedForOrder() {
        return carriedForOrder;
    }

    public int plannedDeficit() {
        return plannedDeficit;
    }

    public int lastKnownDestCount() {
        return lastKnownDestCount;
    }

    public int lastKnownSourceCount() {
        return lastKnownSourceCount;
    }

    public long nextCheckMs() {
        return nextCheckMs;
    }

    public long backoffUntilMs() {
        return backoffUntilMs;
    }

    public int consecutiveShortages() {
        return consecutiveShortages;
    }

    public int consecutiveFailures() {
        return consecutiveFailures;
    }

    public String lastReport() {
        return lastReport;
    }

    public ReplenishmentMetrics metrics() {
        return metrics;
    }

    public CourierCoordination coordination() {
        return coord;
    }

    public String claimId() {
        return claimId;
    }

    /** Items still allowed to be crafted/acquired under the rule's cap. */
    public int acquireAllowance() {
        return Math.max(0, rule.acquireCap() - acquiredTotal);
    }

    public int acquiredTotal() {
        return acquiredTotal;
    }

    /** Units the courier should craft/acquire right now (valid in {@link Phase#ACQUIRE_SHORTFALL}). */
    public int acquireRequest() {
        return acquireRequest;
    }

    /**
     * Loads persisted journal (if any) on startup or reconciles existing in-memory state after an
     * interruption, reconstructing {@link #carriedForOrder()} from live player inventory so in-transit
     * items are delivered cleanly without duplicate withdrawals or duplicate deliveries.
     */
    public void reconcileOnStartOrResume(int liveInvCount, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        int inv = Math.max(0, liveInvCount);
        if (!initialized) {
            initialized = true;
            Optional<ReplenishmentJournal.Entry> loaded = journalStore == null
                    ? Optional.empty() : journalStore.load(rule.ruleKey());
            if (loaded.isPresent()) {
                restoreFromJournal(loaded.get(), inv, nowMs);
                return;
            }
            baselinePersonalCount = inv;
            carriedForOrder = 0;
            activeOrder = false;
            phase = Phase.CHECK_DEST;
            nextCheckMs = nowMs;
            lastProcessedExternalDestMs = Math.max(lastProcessedExternalDestMs, nowMs);
            lastReport = "starting initial check of '" + rule.destinationName() + "'";
            persist();
            return;
        }
        // Already initialized in memory (task interrupted and resumed): reconcile against live inventory.
        reconcileLiveInventory(inv, nowMs, true);
    }

    private void restoreFromJournal(ReplenishmentJournal.Entry e, int liveInvCount, long nowMs) {
        this.orderId = e.orderId();
        this.activeOrder = e.activeOrder();
        this.baselinePersonalCount = Math.max(0, e.baselinePersonalCount());
        this.carriedForOrder = Math.max(0, e.carriedForOrder());
        this.plannedDeficit = Math.max(0, e.plannedDeficit());
        this.partialShortage = e.partialShortage();
        this.lastKnownDestCount = e.lastKnownDestCount();
        this.lastDestCheckMs = e.lastDestCheckMs();
        this.lastKnownSourceCount = e.lastKnownSourceCount();
        this.lastSourceCheckMs = e.lastSourceCheckMs();
        this.nextCheckMs = e.nextCheckMs();
        this.backoffUntilMs = e.backoffUntilMs();
        this.consecutiveShortages = Math.max(0, e.consecutiveShortages());
        this.consecutiveFailures = 0; // Fresh restart resets transient walk/open retries
        this.lastReport = e.lastReport();
        this.acquiredTotal = Math.max(0, e.acquiredTotal());
        this.acquireRequest = Math.max(0, e.acquireRequest());
        this.claimId = null; // reservations never survive a restart; a fresh claim is made against verified counts
        this.metrics.restoreFrom(e.metrics());
        Phase parsedPhase;
        try {
            parsedPhase = Phase.valueOf(e.phase());
        } catch (IllegalArgumentException ex) {
            parsedPhase = Phase.CHECK_DEST;
        }
        if (parsedPhase == Phase.CANCELLED || parsedPhase == Phase.FAILED) {
            // Re-issuing the command after prior cancel/fail starts active monitoring again,
            // while still reconciling any leftover carried order items.
            parsedPhase = this.activeOrder && this.carriedForOrder > 0 ? Phase.DELIVER_DEST : Phase.CHECK_DEST;
        }
        this.phase = parsedPhase;
        reconcileLiveInventory(liveInvCount, nowMs, true);
    }

    private void reconcileLiveInventory(int liveInvCount, long nowMs, boolean countAsRecovery) {
        visitCheckpointedWithdraw = 0;
        visitCheckpointedDeposit = 0;
        int aboveBaseline = Math.max(0, liveInvCount - baselinePersonalCount);
        if (activeOrder) {
            int reconstructed;
            if (phase == Phase.WITHDRAW_SOURCE || phase == Phase.ACQUIRE_SHORTFALL) {
                // If interrupted mid-withdrawal before final journal flush, live delta above baseline is truth.
                reconstructed = aboveBaseline;
            } else {
                // During DELIVER_DEST or RETURN_SURPLUS, inventory may have dropped if deposit happened before crash.
                reconstructed = Math.min(Math.max(carriedForOrder, aboveBaseline), aboveBaseline);
                if (carriedForOrder > 0) {
                    reconstructed = Math.min(carriedForOrder, aboveBaseline);
                }
            }
            carriedForOrder = Math.max(0, reconstructed);
            if (carriedForOrder > 0) {
                if (countAsRecovery) {
                    metrics.recordInterruptRecovery();
                }
                if (phase == Phase.RETURN_SURPLUS) {
                    lastReport = "recovered " + carriedForOrder + " surplus " + rule.itemId()
                            + " in transit; returning to '" + rule.sourceName() + "'";
                } else {
                    phase = Phase.DELIVER_DEST;
                    lastReport = "recovered " + carriedForOrder + " " + rule.itemId()
                            + " in transit for order #" + orderId + "; delivering to '" + rule.destinationName() + "'";
                }
                persist();
                return;
            }
            // No carried items left in inventory for the active order (e.g. deposit already completed before restart).
            if (phase == Phase.DELIVER_DEST || phase == Phase.RETURN_SURPLUS) {
                if (countAsRecovery) {
                    metrics.recordInterruptRecovery();
                }
                clearOrder(liveInvCount);
                phase = Phase.CHECK_DEST;
                nextCheckMs = nowMs;
                lastReport = "reconciled completed in-flight transfer (0 carried); verifying '" + rule.destinationName() + "'";
                persist();
                return;
            }
        } else {
            baselinePersonalCount = liveInvCount;
            carriedForOrder = 0;
        }
        if (phase == Phase.IDLE_MONITORING && nowMs >= nextCheckMs) {
            phase = Phase.CHECK_DEST;
        } else if (phase == Phase.BACKOFF && nowMs >= backoffUntilMs) {
            phase = Phase.CHECK_DEST;
        }
        persist();
    }

    /**
     * External change-event hook (e.g. {@code ContainerSubTracker} updated cache for destination chest).
     * Avoids an extra destination open when the destination count was just observed.
     */
    public void onDestinationObservedExternally(int destCount, long observedMs, int liveInvCount, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        if (isTerminal() || observedMs <= lastProcessedExternalDestMs || observedMs <= lastDestCheckMs) {
            return;
        }
        lastProcessedExternalDestMs = observedMs;
        lastKnownDestCount = Math.max(0, destCount);
        lastDestCheckMs = observedMs;

        if (phase != Phase.IDLE_MONITORING) {
            return;
        }
        if (rule.shouldTrigger(lastKnownDestCount)) {
            if (!startOrderIfNeeded(lastKnownDestCount, liveInvCount, nowMs)) {
                return;
            }
            if (carriedForOrder > 0) {
                phase = Phase.DELIVER_DEST;
                lastReport = "change event: '" + rule.destinationName() + "' has " + lastKnownDestCount
                        + " (<" + rule.triggerBelow() + "); delivering carried " + carriedForOrder;
            } else if (beginWithdrawOrSkip(nowMs, liveInvCount)) {
                lastReport = "change event: '" + rule.destinationName() + "' has " + lastKnownDestCount
                        + " (<" + rule.triggerBelow() + "); withdrawing " + plannedDeficit + " from '" + rule.sourceName() + "'";
            }
            persist();
        } else {
            nextCheckMs = nowMs + rule.pollIntervalMs();
            lastReport = "change event: '" + rule.destinationName() + "' has " + lastKnownDestCount
                    + " (>=" + rule.triggerBelow() + "); no refill needed";
            persist();
        }
    }

    /**
     * Lightweight O(1) background scheduler tick (no world scans).
     */
    public void tickScheduler(long nowMs, int liveInvCount) {
        clockMs = Math.max(clockMs, nowMs);
        if (isTerminal()) {
            return;
        }
        if (coord != null) {
            coordinationTick(nowMs, liveInvCount);
        }
        if (phase == Phase.IDLE_MONITORING) {
            if (nowMs >= nextCheckMs) {
                if (peersAlreadyCoverKnownDeficit(nowMs)) {
                    // A live peer has the whole known deficit in flight: do not walk to the chest just to find that out.
                    metrics.recordPeerCovered();
                    nextCheckMs = nextPeerRecheck(nowMs);
                    lastReport = "peer courier(s) cover the deficit of '" + rule.destinationName() + "'; skipping the check";
                    return;
                }
                phase = Phase.CHECK_DEST;
                lastReport = "scheduled check of '" + rule.destinationName() + "'";
                persist();
            }
        } else if (phase == Phase.BACKOFF) {
            if (nowMs >= backoffUntilMs) {
                partialShortage = false;
                if (carriedForOrder > 0) {
                    phase = Phase.DELIVER_DEST;
                    lastReport = "backoff elapsed; delivering carried " + carriedForOrder + " to '" + rule.destinationName() + "'";
                } else {
                    phase = Phase.CHECK_DEST;
                    lastReport = "backoff elapsed; rechecking '" + rule.destinationName() + "'";
                }
                persist();
            }
        }
    }

    /**
     * Called when the destination chest screen opens with fresh live counts.
     * Decides whether to deposit right now (in the same open screen) or close immediately.
     */
    public ScreenPlan onDestinationOpened(int freshDestCount, int destFreeCapacity, int liveInvCount, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        int dest = Math.max(0, freshDestCount);
        lastKnownDestCount = dest;
        lastDestCheckMs = nowMs;

        if (phase == Phase.DELIVER_DEST) {
            // Re-verify live inventory in case carried changed.
            int rawDeficit = rule.deficit(dest);
            int freshDeficit = deliverableDeficit(rawDeficit, nowMs);
            int availableCarried = Math.min(carriedForOrder, Math.max(0, liveInvCount));
            int wantDeposit = Math.min(availableCarried, Math.min(freshDeficit, Math.max(0, destFreeCapacity)));
            if (wantDeposit > 0) {
                return ScreenPlan.deposit(wantDeposit,
                        "depositing " + wantDeposit + " into '" + rule.destinationName() + "' (had " + dest + ", target " + rule.targetCount() + ")");
            }
            if (peersCoverDest) {
                return ScreenPlan.none("peer couriers' older reservations cover the remaining " + rawDeficit
                        + " of '" + rule.destinationName() + "' (" + dest + "/" + rule.targetCount() + ")");
            }
            if (freshDeficit == 0) {
                return ScreenPlan.none("'" + rule.destinationName() + "' already at/above target (" + dest + "/" + rule.targetCount() + ")");
            }
            if (destFreeCapacity <= 0) {
                return ScreenPlan.none("'" + rule.destinationName() + "' is full (" + dest + ")");
            }
            return ScreenPlan.none("no carried " + rule.itemId() + " to deposit");
        }

        if (phase == Phase.CHECK_DEST) {
            // If we somehow already carry order items while opening dest, deposit them in this same open screen.
            if (carriedForOrder > 0 && rule.deficit(dest) > 0) {
                int wantDeposit = Math.min(Math.min(carriedForOrder, Math.max(0, liveInvCount)),
                        Math.min(deliverableDeficit(rule.deficit(dest), nowMs), Math.max(0, destFreeCapacity)));
                if (wantDeposit > 0) {
                    return ScreenPlan.deposit(wantDeposit, "opportunistic deposit of carried " + wantDeposit);
                }
            }
            if (rule.shouldTrigger(dest)) {
                return ScreenPlan.none("'" + rule.destinationName() + "' below threshold (" + dest + " < " + rule.triggerBelow() + ")");
            }
            return ScreenPlan.none("'" + rule.destinationName() + "' healthy (" + dest + " >= " + rule.triggerBelow() + ")");
        }

        metrics.recordUnnecessaryChestOpen();
        return ScreenPlan.none("unexpected destination open in phase " + phase);
    }

    /**
     * Bounds a freshly observed deficit by the older peers' undelivered reservations, so the sum of what several
     * couriers deposit can never exceed the deficit. Re-claims when our reservation expired meanwhile. Sets
     * {@link #peersCoverDest} when carried items cannot be placed because peers cover the whole remaining deficit.
     */
    private int deliverableDeficit(int rawDeficit, long nowMs) {
        peersCoverDest = false;
        if (coord == null || rawDeficit <= 0) {
            return rawDeficit;
        }
        int allowance = claimId == null ? -1 : coord.destAllowance(claimId, rawDeficit, nowMs);
        if (allowance < 0) {
            CourierClaimLedger.Grant g = coord.claim(rawDeficit, nowMs);
            claimId = g.claimId();
            allowance = g.granted();
            if (claimId != null && carriedForOrder > 0) {
                coord.ledger().recordCrafted(claimId, carriedForOrder, nowMs); // adopt items already in hand
            }
        }
        int bounded = Math.min(rawDeficit, allowance);
        // Anything we carry beyond what we may place is covered by older peers: it goes home instead of another trip.
        peersCoverDest = bounded < rawDeficit && carriedForOrder > bounded;
        return bounded;
    }

    /**
     * Called once the destination chest visit finishes (screen closed after any planned deposit).
     */
    public void onDestinationVisitFinished(int initialDestCount,
                                           int finalDestCount,
                                           int actualDeposited,
                                           int destFreeCapacityAfter,
                                           int liveInvCount,
                                           long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        int dest = Math.max(0, finalDestCount);
        int dep = Math.max(0, actualDeposited);
        lastKnownDestCount = dest;
        lastDestCheckMs = nowMs;
        lastProcessedExternalDestMs = Math.max(lastProcessedExternalDestMs, nowMs);
        consecutiveFailures = 0;

        boolean wasDelivery = (phase == Phase.DELIVER_DEST);
        if (wasDelivery || dep > 0) {
            metrics.recordDestDeliveryVisit(dep);
            int remainingDelta = Math.max(0, dep - visitCheckpointedDeposit);
            carriedForOrder = Math.max(0, carriedForOrder - remainingDelta);
            if (coord != null && claimId != null && remainingDelta > 0) {
                coord.ledger().recordDelivered(claimId, remainingDelta, nowMs);
            }
        } else {
            metrics.recordDestCheck();
        }
        visitCheckpointedWithdraw = 0;
        visitCheckpointedDeposit = 0;
        peersCoverDestSeen = peersCoverDest;
        peersCoverDest = false;

        // Case 1: Still carrying order items after checking/delivering at destination.
        if (carriedForOrder > 0) {
            if (rule.deficit(dest) == 0 || peersCoverDestSeen) {
                // Human topped up destination in transit (or a peer's older reservation covers the rest): return surplus to home!
                releaseClaim();
                phase = Phase.RETURN_SURPLUS;
                lastReport = "'" + rule.destinationName() + "' at " + dest + "/" + rule.targetCount()
                        + "; returning " + carriedForOrder + " surplus " + rule.itemId() + " to '" + rule.sourceName() + "'";
                persist();
                return;
            }
            if (destFreeCapacityAfter <= 0) {
                // Destination chest is full: return undeliverable surplus and back off.
                releaseClaim();
                phase = Phase.RETURN_SURPLUS;
                lastReport = "'" + rule.destinationName() + "' full at " + dest
                        + "; returning " + carriedForOrder + " to '" + rule.sourceName() + "'";
                persist();
                return;
            }
        }

        // Case 2: No carried items left.
        if (wasDelivery) {
            int remDeficit = rule.deficit(dest);
            if (remDeficit == 0) {
                metrics.recordCompletedRefill();
                consecutiveShortages = 0;
                partialShortage = false;
                clearOrder(liveInvCount);
                phase = Phase.IDLE_MONITORING;
                nextCheckMs = nowMs + rule.pollIntervalMs();
                lastReport = "refilled '" + rule.destinationName() + "' to " + dest + "/" + rule.targetCount();
                persist();
                return;
            }
            if (partialShortage) {
                // Source was already drained down to reserve on the withdrawal leg: report remaining deficit & back off
                // instead of walking back to source for an empty trip!
                metrics.recordShortageReport();
                consecutiveShortages++;
                long wait = shortageBackoff(consecutiveShortages);
                partialShortage = false;
                clearOrder(liveInvCount);
                phase = Phase.BACKOFF;
                backoffUntilMs = nowMs + wait;
                lastReport = "partial refill complete ('" + rule.destinationName() + "' at " + dest
                        + "/" + rule.targetCount() + ", remaining deficit=" + remDeficit
                        + "); '" + rule.sourceName() + "' at reserve " + rule.sourceReserve()
                        + "; backing off " + (wait / 1000L) + "s";
                persist();
                return;
            }
            if (destFreeCapacityAfter <= 0) {
                consecutiveShortages++;
                long wait = shortageBackoff(consecutiveShortages);
                clearOrder(liveInvCount);
                phase = Phase.BACKOFF;
                backoffUntilMs = nowMs + wait;
                lastReport = "'" + rule.destinationName() + "' full at " + dest + "; backing off " + (wait / 1000L) + "s";
                persist();
                return;
            }
            if (tripsInCurrentOrder >= maxTripsPerOrder) {
                long wait = shortageBackoff(1);
                clearOrder(liveInvCount);
                phase = Phase.BACKOFF;
                backoffUntilMs = nowMs + wait;
                lastReport = "trip cap (" + maxTripsPerOrder + ") reached for order; remaining deficit=" + remDeficit;
                persist();
                return;
            }
            // Need another withdrawal trip (e.g. inventory capacity was smaller than deficit, or more consumed in transit).
            if (coord != null) {
                CourierClaimLedger.Grant g = coord.claim(remDeficit, nowMs);
                if (g.isEmpty()) {
                    metrics.recordPeerCovered();
                    clearOrder(liveInvCount);
                    phase = Phase.IDLE_MONITORING;
                    nextCheckMs = nextPeerRecheck(nowMs);
                    lastReport = "'" + rule.destinationName() + "' at " + dest + "/" + rule.targetCount()
                            + "; peer couriers already carry the remaining " + remDeficit;
                    persist();
                    return;
                }
                claimId = g.claimId();
                remDeficit = g.granted();
            }
            plannedDeficit = remDeficit;
            tripsInCurrentOrder++;
            if (beginWithdrawOrSkip(nowMs, liveInvCount)) {
                lastReport = "'" + rule.destinationName() + "' at " + dest + "/" + rule.targetCount()
                        + "; fetching remaining " + remDeficit + " from '" + rule.sourceName() + "'";
            }
            persist();
            return;
        }

        // Case 3: Finished a CHECK_DEST visit.
        if (rule.shouldTrigger(dest)) {
            if (!startOrderIfNeeded(dest, liveInvCount, nowMs)) {
                metrics.recordDuplicateTravel(); // walked here for an order a peer's reservation made unnecessary
                return;
            }
            if (beginWithdrawOrSkip(nowMs, liveInvCount)) {
                lastReport = "'" + rule.destinationName() + "' has " + dest + " (<" + rule.triggerBelow()
                        + "); withdrawing " + plannedDeficit + " from '" + rule.sourceName() + "'";
            }
        } else {
            // Strictly at or above threshold (e.g. 32 >= 32): MUST NOT trigger replenishment!
            consecutiveShortages = 0;
            clearOrder(liveInvCount);
            phase = Phase.IDLE_MONITORING;
            nextCheckMs = nowMs + rule.pollIntervalMs();
            lastReport = "'" + rule.destinationName() + "' has " + dest + " (>=" + rule.triggerBelow() + "); no refill needed";
        }
        persist();
    }

    /**
     * Called when the source chest screen opens with fresh live counts.
     * Bounds withdrawals strictly by {@code min(remainingDeficit, freeInvCapacity, sourceSurplusAboveReserve)}.
     */
    public ScreenPlan onSourceOpened(int freshSourceCount,
                                     int sourceFreeCapacity,
                                     int freeInvCapacity,
                                     int liveInvCount,
                                     long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        int src = Math.max(0, freshSourceCount);
        lastKnownSourceCount = src;
        lastSourceCheckMs = nowMs;
        noteSourceObservation(src, nowMs);

        if (phase == Phase.RETURN_SURPLUS) {
            int available = Math.min(carriedForOrder, Math.max(0, liveInvCount));
            int toReturn = Math.min(available, Math.max(0, sourceFreeCapacity));
            if (toReturn > 0) {
                return ScreenPlan.deposit(toReturn,
                        "returning " + toReturn + " surplus " + rule.itemId() + " to '" + rule.sourceName() + "'");
            }
            return ScreenPlan.none("cannot return surplus to '" + rule.sourceName() + "' (freeCap=" + sourceFreeCapacity + ")");
        }

        if (phase == Phase.WITHDRAW_SOURCE) {
            int remainingNeed = Math.max(0, plannedDeficit - carriedForOrder);
            int effectiveSrc = src;
            sourceBlockedByPeer = false;
            if (coord != null) {
                int surplusNow = rule.sourceSurplus(src);
                int allowed = claimId == null ? -1 : coord.reserveSource(claimId, surplusNow, nowMs);
                if (allowed < 0) {
                    claimId = null;
                    return ScreenPlan.none("reservation lost before withdrawing from '" + rule.sourceName() + "'");
                }
                if (allowed < surplusNow) {
                    sourceBlockedByPeer = allowed == 0;
                }
                effectiveSrc = rule.sourceReserve() + Math.min(surplusNow, allowed);
            }
            int bound = rule.withdrawBound(remainingNeed, freeInvCapacity, effectiveSrc);
            if (bound > 0) {
                return ScreenPlan.withdraw(bound,
                        "withdrawing " + bound + " from '" + rule.sourceName() + "' (has " + src
                                + ", reserve " + rule.sourceReserve() + ", need " + remainingNeed + ")");
            }
            int surplus = rule.sourceSurplus(src);
            if (surplus <= 0) {
                return ScreenPlan.none("'" + rule.sourceName() + "' insufficient: has " + src
                        + " <= reserve " + rule.sourceReserve() + " (deficit " + remainingNeed + ")");
            }
            return ScreenPlan.none("no free player inventory capacity for " + rule.itemId());
        }

        metrics.recordUnnecessaryChestOpen();
        return ScreenPlan.none("unexpected source open in phase " + phase);
    }

    /**
     * Called when the source chest visit finishes (screen closed).
     */
    public void onSourceVisitFinished(int initialSourceCount,
                                      int finalSourceCount,
                                      int actualMoved,
                                      boolean wasReturn,
                                      int freeInvCapacityAfter,
                                      int liveInvCount,
                                      long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        int src = Math.max(0, finalSourceCount);
        int moved = Math.max(0, actualMoved);
        lastKnownSourceCount = src;
        lastSourceCheckMs = nowMs;
        noteSourceObservation(src, nowMs);
        consecutiveFailures = 0;

        if (wasReturn) {
            metrics.recordSourceReturnVisit(moved);
            int remainingDelta = Math.max(0, moved - visitCheckpointedDeposit);
            carriedForOrder = Math.max(0, carriedForOrder - remainingDelta);
            visitCheckpointedWithdraw = 0;
            visitCheckpointedDeposit = 0;
            if (carriedForOrder == 0) {
                clearOrder(liveInvCount);
                phase = Phase.IDLE_MONITORING;
                nextCheckMs = nowMs + rule.pollIntervalMs();
                lastReport = "returned " + moved + " surplus " + rule.itemId() + " to '" + rule.sourceName() + "'";
            } else {
                // Source chest was full and could not absorb all surplus: back off.
                consecutiveFailures++;
                if (consecutiveFailures >= maxConsecutiveFailures) {
                    phase = Phase.FAILED;
                    lastReport = "failed returning " + carriedForOrder + " surplus: '" + rule.sourceName() + "' full";
                } else {
                    long wait = failureBackoff(consecutiveFailures);
                    phase = Phase.BACKOFF;
                    backoffUntilMs = nowMs + wait;
                    lastReport = "'" + rule.sourceName() + "' full with " + carriedForOrder
                            + " surplus remaining; backing off " + (wait / 1000L) + "s";
                }
            }
            persist();
            return;
        }

        // Withdrawal visit finished.
        metrics.recordSourceWithdrawVisit(moved);
        int remainingDelta = Math.max(0, moved - visitCheckpointedWithdraw);
        carriedForOrder += remainingDelta;
        if (coord != null && claimId != null && remainingDelta > 0) {
            coord.ledger().recordWithdrawn(claimId, remainingDelta, nowMs);
        }
        visitCheckpointedWithdraw = 0;
        visitCheckpointedDeposit = 0;

        int remainingNeed = Math.max(0, plannedDeficit - carriedForOrder);
        int remainingSurplus = rule.sourceSurplus(src);

        if (moved == 0 && carriedForOrder == 0 && sourceBlockedByPeer && remainingSurplus > 0) {
            // The source has stock above reserve but an older peer's pending withdrawal already claims it.
            sourceBlockedByPeer = false;
            metrics.recordDuplicateTravel();
            clearOrder(liveInvCount);
            phase = Phase.IDLE_MONITORING;
            nextCheckMs = nextPeerRecheck(nowMs);
            lastReport = "'" + rule.sourceName() + "' surplus is promised to a peer courier; standing down";
            persist();
            return;
        }

        if (remainingNeed > 0 && remainingSurplus <= 0 && acquireAllowance() > 0) {
            // Source is at its reserve and the rule lets us craft/acquire: bridge the gap before delivering.
            acquireRequest = Math.min(remainingNeed, acquireAllowance());
            acquirePlanned = 0;
            acquireMissingNote = "";
            if (coord != null && claimId != null) {
                coord.ledger().clearSourcePromise(claimId, nowMs);
            }
            phase = Phase.ACQUIRE_SHORTFALL;
            lastReport = "'" + rule.sourceName() + "' at reserve " + rule.sourceReserve() + " (has " + src
                    + "); acquiring " + acquireRequest + " " + rule.itemId() + " (carrying " + carriedForOrder + ")";
            persist();
            return;
        }

        if (moved == 0 && carriedForOrder == 0) {
            metrics.recordShortageReport();
            consecutiveShortages++;
            long wait = shortageBackoff(consecutiveShortages);
            clearOrder(liveInvCount);
            phase = Phase.BACKOFF;
            backoffUntilMs = nowMs + wait;
            if (remainingSurplus <= 0) {
                lastReport = "source '" + rule.sourceName() + "' insufficient (has " + src
                        + ", reserve " + rule.sourceReserve() + ", remaining deficit=" + remainingNeed
                        + (rule.acquireCap() > 0 ? ", craft budget " + acquiredTotal + "/" + rule.acquireCap() + " used" : "")
                        + "); backing off " + (wait / 1000L) + "s";
            } else {
                lastReport = "courier inventory full (freeCap=" + freeInvCapacityAfter
                        + ", remaining deficit=" + remainingNeed + "); backing off " + (wait / 1000L) + "s";
            }
            persist();
            return;
        }

        // We withdrew > 0 (or already had carried items): deliver to destination!
        partialShortage = (remainingNeed > 0 && remainingSurplus <= 0);
        phase = Phase.DELIVER_DEST;
        lastReport = "withdrew " + moved + " (carrying " + carriedForOrder + ") from '" + rule.sourceName()
                + "' (left " + src + "); delivering to '" + rule.destinationName() + "'";
        persist();
    }

    /**
     * Records a live withdrawal increment while the screen is still open so that even a sudden crash
     * before screen close keeps the journal's carried accounting monotonic.
     */
    public void checkpointCarriedDelta(int withdrawnDelta, int depositedDelta) {
        boolean changed = false;
        if (withdrawnDelta > 0) {
            carriedForOrder += withdrawnDelta;
            visitCheckpointedWithdraw += withdrawnDelta;
            if (coord != null && claimId != null) {
                coord.ledger().recordWithdrawn(claimId, withdrawnDelta, clockMs);
            }
            changed = true;
        }
        if (depositedDelta > 0) {
            int actual = Math.min(carriedForOrder, depositedDelta);
            carriedForOrder -= actual;
            visitCheckpointedDeposit += actual;
            if (coord != null && claimId != null && phase != Phase.RETURN_SURPLUS) {
                coord.ledger().recordDelivered(claimId, actual, clockMs);
            }
            changed = true;
        }
        if (changed) {
            persist();
        }
    }

    /**
     * Bounds retries on walk/open/lease/transfer failures.
     */
    public void onVisitFailed(String reason, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        visitCheckpointedWithdraw = 0;
        visitCheckpointedDeposit = 0;
        metrics.recordFailedAttempt();
        consecutiveFailures++;
        releaseClaim(); // never hold a peer's share hostage while backing off; a fresh claim follows the backoff
        if (consecutiveFailures >= maxConsecutiveFailures) {
            if (coord != null) {
                coord.releaseAll();
            }
            phase = Phase.FAILED;
            lastReport = "failed after " + consecutiveFailures + " attempts: " + reason;
        } else {
            long wait = failureBackoff(consecutiveFailures);
            phase = Phase.BACKOFF;
            backoffUntilMs = nowMs + wait;
            lastReport = "attempt " + consecutiveFailures + "/" + maxConsecutiveFailures
                    + " failed (" + reason + "); backing off " + (wait / 1000L) + "s";
        }
        persist();
    }

    /**
     * The task found how many crafts the reachable inputs allow. {@code willProduce == 0} means nothing can be made:
     * the exact missing inputs are reported and the session backs off (delivering what it already carries first).
     */
    public void onAcquisitionPlanned(int willProduce, String missingInputs, int liveInvCount, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        if (phase != Phase.ACQUIRE_SHORTFALL) {
            return;
        }
        acquirePlanned = Math.max(0, willProduce);
        acquireMissingNote = missingInputs == null ? "" : missingInputs;
        if (!acquireMissingNote.isEmpty() && acquireMissingNote.equals("nothing")) {
            acquireMissingNote = "";
        }
        if (acquirePlanned > 0) {
            lastReport = "crafting " + acquirePlanned + " " + rule.itemId() + " for the shortfall"
                    + (acquireMissingNote.isEmpty() ? "" : " (still missing " + acquireMissingNote + ")");
            persist();
            return;
        }
        metrics.recordAcquisitionShortage();
        metrics.recordShortageReport();
        endAcquisition("cannot craft " + acquireRequest + " " + rule.itemId() + ": missing " + acquireMissingNote, liveInvCount, nowMs);
    }

    /** The crafting/acquisition run ended with {@code produced} new items now in the inventory. */
    public void onAcquisitionFinished(int produced, int liveInvCount, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        if (phase != Phase.ACQUIRE_SHORTFALL) {
            return;
        }
        int made = Math.max(0, produced);
        if (made == 0) {
            onAcquisitionFailed("crafting produced nothing", liveInvCount, nowMs);
            return;
        }
        acquiredTotal += made;
        carriedForOrder += made;
        metrics.recordCraft(made);
        if (coord != null && claimId != null) {
            coord.ledger().recordCrafted(claimId, made, nowMs);
        }
        consecutiveFailures = 0;
        // Anything still lacking after this run (missing inputs, cap) is a partial refill: deliver, then back off.
        partialShortage = plannedDeficit - carriedForOrder > 0;
        phase = Phase.DELIVER_DEST;
        lastReport = "crafted " + made + " " + rule.itemId() + " (budget " + acquiredTotal + "/" + rule.acquireCap()
                + "); delivering " + carriedForOrder + " to '" + rule.destinationName() + "'"
                + (acquireMissingNote.isEmpty() ? "" : "; still missing " + acquireMissingNote);
        acquireRequest = 0;
        persist();
    }

    /** Bounded failure of the acquisition run (timeout, interruption, nothing produced). */
    public void onAcquisitionFailed(String reason, int liveInvCount, long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        if (phase != Phase.ACQUIRE_SHORTFALL) {
            return;
        }
        metrics.recordFailedAttempt();
        endAcquisition("acquisition of " + acquireRequest + " " + rule.itemId() + " failed: " + reason, liveInvCount, nowMs);
    }

    private void endAcquisition(String why, int liveInvCount, long nowMs) {
        acquireRequest = 0;
        acquirePlanned = 0;
        if (carriedForOrder > 0) {
            partialShortage = true; // deliver what the withdrawal gave us; the delivery leg then records the backoff
            phase = Phase.DELIVER_DEST;
            lastReport = why + "; delivering the " + carriedForOrder + " already carried";
            persist();
            return;
        }
        consecutiveShortages++;
        long wait = shortageBackoff(consecutiveShortages);
        clearOrder(liveInvCount);
        phase = Phase.BACKOFF;
        backoffUntilMs = nowMs + wait;
        lastReport = why + "; '" + rule.sourceName() + "' is at its reserve " + rule.sourceReserve()
                + "; backing off " + (wait / 1000L) + "s";
        persist();
    }

    /** Honors explicit cancellation. */
    public void cancel(long nowMs) {
        clockMs = Math.max(clockMs, nowMs);
        releaseClaim();
        if (coord != null) {
            coord.releaseAll();
        }
        phase = Phase.CANCELLED;
        lastReport = "cancelled";
        persist();
    }

    /** Clears persisted journal entry (used by fixture/test reset). */
    public void clearJournal() {
        if (journalStore != null) {
            journalStore.clear(rule.ruleKey());
        }
    }

    public String statusLine() {
        return "replenish[" + rule.describe() + "] phase=" + phase
                + " carried=" + carriedForOrder
                + " lastDest=" + (lastKnownDestCount < 0 ? "?" : lastKnownDestCount)
                + " lastSrc=" + (lastKnownSourceCount < 0 ? "?" : lastKnownSourceCount)
                + " | " + lastReport
                + " | " + metrics.summary();
    }

    private long lastCoordCheckMs = Long.MIN_VALUE / 2;

    /** Heartbeat and stale-claim detection, at most once a second (the ledger may be a shared file). */
    private void coordinationTick(long nowMs, int liveInvCount) {
        if (nowMs - lastCoordCheckMs < 1_000L) {
            return;
        }
        lastCoordCheckMs = nowMs;
        int expired = coord.heartbeat(nowMs);
        if (expired > 0) {
            metrics.recordStaleClaimsExpired(expired);
        }
        if (!activeOrder || claimId == null) {
            return;
        }
        if (coord.ledger().isLive(claimId, nowMs)) {
            return;
        }
        // Our own reservation expired (we stalled or were interrupted too long): a peer may now cover the deficit.
        claimId = null;
        if (phase == Phase.WITHDRAW_SOURCE || phase == Phase.ACQUIRE_SHORTFALL) {
            if (carriedForOrder > 0) {
                phase = Phase.DELIVER_DEST;
                lastReport = "reservation expired; delivering carried " + carriedForOrder + " against a fresh count";
            } else {
                clearOrder(liveInvCount);
                phase = Phase.CHECK_DEST;
                lastReport = "reservation expired before withdrawing; re-verifying '" + rule.destinationName() + "'";
            }
            persist();
        }
    }

    /**
     * Next step once an order exists and nothing is carried: walk to the source, unless a peer observed it at its
     * reserve within the last {@link CourierClaimLedger#SOURCE_DRY_TTL_MS}. Then a courier that may craft goes straight
     * to crafting, and one that may not stands down, so neither makes a trip that can only come back empty.
     * Returns true when the session now heads for the source (the caller sets the report).
     */
    private boolean beginWithdrawOrSkip(long nowMs, int liveInvCount) {
        if (coord == null || carriedForOrder > 0 || !coord.sourceKnownDry(nowMs)) {
            phase = Phase.WITHDRAW_SOURCE;
            return true;
        }
        metrics.recordSourceTripSkipped();
        if (acquireAllowance() > 0) {
            acquireRequest = Math.min(Math.max(0, plannedDeficit - carriedForOrder), acquireAllowance());
            acquirePlanned = 0;
            acquireMissingNote = "";
            phase = Phase.ACQUIRE_SHORTFALL;
            lastReport = "'" + rule.sourceName() + "' was just seen at its reserve " + rule.sourceReserve()
                    + "; skipping the trip and acquiring " + acquireRequest + " " + rule.itemId();
            persist();
            return false;
        }
        metrics.recordShortageReport();
        consecutiveShortages++;
        long wait = shortageBackoff(consecutiveShortages);
        clearOrder(liveInvCount);
        phase = Phase.BACKOFF;
        backoffUntilMs = nowMs + wait;
        lastReport = "'" + rule.sourceName() + "' was just seen at its reserve " + rule.sourceReserve()
                + " and crafting is not available; not walking there; backing off " + (wait / 1000L) + "s";
        persist();
        return false;
    }

    private boolean peersAlreadyCoverKnownDeficit(long nowMs) {
        if (coord == null || lastKnownDestCount < 0 || !rule.shouldTrigger(lastKnownDestCount)) {
            return false;
        }
        return coord.inFlightToDestination(nowMs) >= rule.deficit(lastKnownDestCount);
    }

    private long nextPeerRecheck(long nowMs) {
        long next = nowMs + rule.pollIntervalMs();
        long peerExpiry = coord == null ? Long.MAX_VALUE : coord.earliestPeerExpiry(nowMs);
        if (peerExpiry != Long.MAX_VALUE) {
            next = Math.min(next, peerExpiry + 250L);
        }
        return Math.max(next, nowMs + 250L);
    }

    /** Publishes what this visit saw at the source so peers can skip a futile walk (or stop skipping). */
    private void noteSourceObservation(int srcCount, long nowMs) {
        if (coord == null) {
            return;
        }
        if (rule.sourceSurplus(srcCount) <= 0) {
            coord.markSourceDry(nowMs);
        } else {
            coord.clearSourceDry();
        }
    }

    private void releaseClaim() {
        if (coord != null && claimId != null) {
            coord.ledger().release(claimId);
        }
        claimId = null;
    }

    /**
     * Reserves the deficit with the shared ledger. Returns false (after parking the session) when live peers already
     * have all of it in flight, so no order is started.
     */
    private boolean startOrderIfNeeded(int destCount, int liveInvCount, long nowMs) {
        int def = rule.deficit(destCount);
        if (coord != null && claimId == null) {
            CourierClaimLedger.Grant g = coord.claim(def, nowMs);
            if (g.isEmpty()) {
                metrics.recordPeerCovered();
                nextCheckMs = nextPeerRecheck(nowMs);
                if (activeOrder && carriedForOrder > 0) {
                    phase = Phase.RETURN_SURPLUS;
                    lastReport = "peers cover '" + rule.destinationName() + "' (" + g.othersInFlight()
                            + " in flight); returning " + carriedForOrder + " carried to '" + rule.sourceName() + "'";
                } else {
                    clearOrder(liveInvCount);
                    phase = Phase.IDLE_MONITORING;
                    lastReport = "'" + rule.destinationName() + "' has " + destCount + " (<" + rule.triggerBelow()
                            + ") but " + g.othersInFlight() + " are already in flight from peer couriers";
                }
                persist();
                return false;
            }
            claimId = g.claimId();
            def = g.granted();
            if (activeOrder && carriedForOrder > 0) {
                coord.ledger().recordCrafted(claimId, carriedForOrder, nowMs); // adopt items already in hand
            }
        }
        startOrderBookkeeping(def, liveInvCount);
        return true;
    }

    private void startOrderBookkeeping(int def, int liveInvCount) {
        if (!activeOrder) {
            orderId++;
            activeOrder = true;
            baselinePersonalCount = Math.max(0, liveInvCount);
            carriedForOrder = 0;
            tripsInCurrentOrder = 1;
            partialShortage = false;
        }
        plannedDeficit = def;
    }

    private void clearOrder(int liveInvCount) {
        releaseClaim();
        acquireRequest = 0;
        acquirePlanned = 0;
        acquireMissingNote = "";
        activeOrder = false;
        baselinePersonalCount = Math.max(0, liveInvCount);
        carriedForOrder = 0;
        plannedDeficit = 0;
        tripsInCurrentOrder = 0;
        partialShortage = false;
    }

    private long shortageBackoff(int count) {
        int idx = Math.min(Math.max(0, count - 1), shortageBackoffMs.length - 1);
        return shortageBackoffMs[idx];
    }

    private long failureBackoff(int count) {
        int idx = Math.min(Math.max(0, count - 1), failureBackoffMs.length - 1);
        return failureBackoffMs[idx];
    }

    private void persist() {
        if (coord != null && claimId != null) {
            coord.ledger().touchProgress(claimId, clockMs);
        }
        if (journalStore == null) {
            return;
        }
        journalStore.save(new ReplenishmentJournal.Entry(
                rule.ruleKey(),
                orderId,
                activeOrder,
                phase.name(),
                baselinePersonalCount,
                carriedForOrder,
                plannedDeficit,
                partialShortage,
                lastKnownDestCount,
                lastDestCheckMs,
                lastKnownSourceCount,
                lastSourceCheckMs,
                nextCheckMs,
                backoffUntilMs,
                consecutiveShortages,
                consecutiveFailures,
                lastReport,
                metrics.snapshot(),
                acquiredTotal,
                acquireRequest));
    }
}

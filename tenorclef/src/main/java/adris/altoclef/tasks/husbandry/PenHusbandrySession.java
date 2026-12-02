package adris.altoclef.tasks.husbandry;

import adris.altoclef.tasksystem.FailureReason;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Unified pure-Java policy engine for multi-species pen husbandry (Wave 2).
 * <p>
 * Supports:
 * <ul>
 *     <li>All standard MC 26.3 farm species ({@link AnimalSpecies}: cows, sheep, pigs, chickens).</li>
 *     <li>Animal transport via leads or tempt items with safe fence-gate sequencing and enclosure verification.</li>
 *     <li>Controlled culling of excess unmarked/un-named adults down to the configured floor
 *         (never below {@link HusbandryRequest#MIN_BREEDING_STOCK}, never harming babies or named/leashed animals),
 *         with 1-by-1 death, recount, and drop verification.</li>
 *     <li>Cooldown-paced pair breeding with birth confirmation and overshoot prevention.</li>
 *     <li>Immediate safety freeze whenever pen chunks are unloaded or animal counts flicker uncertainly.</li>
 *     <li>Both one-shot and recurring ranch-role visit modes.</li>
 * </ul>
 */
public final class PenHusbandrySession {

    public static final long BREEDING_COOLDOWN_TICKS = 6_000L;
    public static final long IN_LOVE_WINDOW_TICKS = 600L;
    public static final long BIRTH_WAIT_TIMEOUT_TICKS = 320L;
    public static final long FEED_CONFIRM_WAIT_TICKS = 10L;
    public static final long PROBE_BACKOFF_TICKS = 200L;
    public static final long OBSERVATION_STABILITY_TICKS = 15L;
    public static final int CULL_STABILITY_TICKS = 2;
    public static final long DROP_VERIFY_TICKS = 20L;
    public static final long CULL_TARGET_TIMEOUT_TICKS = 240L;
    public static final int ENCLOSURE_CONFIRM_TICKS = 3;
    public static final long DETACH_SETTLE_TICKS = 6L;
    public static final long VERIFY_ENCLOSED_TICKS = 8L;
    public static final long TRANSPORT_ATTEMPT_TIMEOUT_TICKS = 600L;
    public static final long MAX_UNLOADED_TICKS = 400L;
    public static final long RECURRING_MAX_UNLOADED_TICKS = 40L;
    public static final int MAX_CONSECUTIVE_FAILED_FEEDS = 12;
    public static final int MAX_BIRTH_WAIT_TIMEOUTS = 4;
    public static final int MAX_TRANSPORT_RETRIES = 4;
    public static final int MAX_CULL_RETRIES = 4;
    /** Grace ticks for client entity tracking to populate outside animals before failing NO_TARGET_ANIMALS. */
    public static final int NO_TARGET_GRACE_TICKS = 20;
    /** Vanilla Leashable elastic rest distance is ~4-5 blocks behind the player at gateExterior. */
    public static final double GATE_APPROACH_RADIUS = 5.5;

    public enum Phase {
        RECOUNT_AND_DECIDE,
        // Transport
        TRANSPORT_ATTACH,
        TRANSPORT_LEAD_TO_GATE,
        TRANSPORT_OPEN_GATE,
        TRANSPORT_PULL_IN,
        TRANSPORT_DETACH,
        TRANSPORT_EXIT_PEN,
        TRANSPORT_CLOSE_GATE,
        TRANSPORT_VERIFY_ENCLOSED,
        // Culling
        CULL_TARGET,
        VERIFY_CULL_DROPS,
        // Breeding
        FEED_FIRST,
        FEED_SECOND,
        WAIT_FOR_BIRTH,
        WAIT_COOLDOWN,
        // Safety
        FROZEN_UNCERTAIN
    }

    public enum ActionKind {
        COMPLETE,
        FAIL,
        APPROACH_PEN,
        FREEZE_WAIT,
        // Gate & transport actions
        OPEN_GATE,
        CLOSE_GATE,
        ATTACH_LEAD,
        LEAD_TO_GATE,
        PULL_INTO_PEN,
        DETACH_LEAD,
        SETTLE_AFTER_DETACH,
        EXIT_PEN,
        VERIFY_ENCLOSED,
        // Cull actions
        CULL_ANIMAL,
        VERIFY_CULL_DROPS,
        // Breed actions
        FEED_ANIMAL,
        WAIT_FEED_CONFIRM,
        WAIT_FOR_BIRTH,
        WAIT_COOLDOWN
    }

    public record Decision(ActionKind kind,
                           int targetEntityId,
                           boolean useTempt,
                           long waitRemainingTicks,
                           String detail) {

        public static Decision complete(String detail) {
            return new Decision(ActionKind.COMPLETE, -1, false, 0L, detail);
        }

        public static Decision fail(String detail) {
            return new Decision(ActionKind.FAIL, -1, false, 0L, detail);
        }

        public static Decision approachPen(String detail) {
            return new Decision(ActionKind.APPROACH_PEN, -1, false, 0L, detail);
        }

        public static Decision freezeWait(String detail) {
            return new Decision(ActionKind.FREEZE_WAIT, -1, false, 0L, detail);
        }

        public static Decision openGate(String detail) {
            return new Decision(ActionKind.OPEN_GATE, -1, false, 0L, detail);
        }

        public static Decision closeGate(String detail) {
            return new Decision(ActionKind.CLOSE_GATE, -1, false, 0L, detail);
        }

        public static Decision attachLead(int entityId, String detail) {
            return new Decision(ActionKind.ATTACH_LEAD, entityId, false, 0L, detail);
        }

        public static Decision leadToGate(int entityId, boolean useTempt, String detail) {
            return new Decision(ActionKind.LEAD_TO_GATE, entityId, useTempt, 0L, detail);
        }

        public static Decision pullIntoPen(int entityId, boolean useTempt, String detail) {
            return new Decision(ActionKind.PULL_INTO_PEN, entityId, useTempt, 0L, detail);
        }

        public static Decision detachLead(int entityId, String detail) {
            return new Decision(ActionKind.DETACH_LEAD, entityId, false, 0L, detail);
        }

        public static Decision settleAfterDetach(long remaining, String detail) {
            return new Decision(ActionKind.SETTLE_AFTER_DETACH, -1, false, Math.max(0L, remaining), detail);
        }

        public static Decision exitPen(String detail) {
            return new Decision(ActionKind.EXIT_PEN, -1, false, 0L, detail);
        }

        public static Decision verifyEnclosed(int entityId, long remaining, String detail) {
            return new Decision(ActionKind.VERIFY_ENCLOSED, entityId, false, Math.max(0L, remaining), detail);
        }

        public static Decision cullAnimal(int entityId, String detail) {
            return new Decision(ActionKind.CULL_ANIMAL, entityId, false, 0L, detail);
        }

        public static Decision verifyCullDrops(long remaining, String detail) {
            return new Decision(ActionKind.VERIFY_CULL_DROPS, -1, false, Math.max(0L, remaining), detail);
        }

        public static Decision feedAnimal(int entityId, String detail) {
            return new Decision(ActionKind.FEED_ANIMAL, entityId, false, 0L, detail);
        }

        public static Decision waitFeedConfirm(int entityId, String detail) {
            return new Decision(ActionKind.WAIT_FEED_CONFIRM, entityId, false, 0L, detail);
        }

        public static Decision waitForBirth(long remaining, String detail) {
            return new Decision(ActionKind.WAIT_FOR_BIRTH, -1, false, Math.max(0L, remaining), detail);
        }

        public static Decision waitCooldown(long remaining, String detail) {
            return new Decision(ActionKind.WAIT_COOLDOWN, -1, false, Math.max(0L, remaining), detail);
        }
    }

    private final HusbandryRequest request;
    private final PenBounds pen;
    private final Map<Integer, Long> breedingCooldownUntil;
    private final Map<Integer, Long> probeBackoffUntil = new HashMap<>();

    private HusbandryOutcome outcome;
    private Phase phase = Phase.RECOUNT_AND_DECIDE;

    // Metrics
    private int lastObservedCount = 0;
    private int lastObservedAdults = 0;
    private int lastObservedBabies = 0;
    private int birthsObserved = 0;
    private int feedConsumed = 0;
    private int cullsCompleted = 0;
    private int dropsVerified = 0;
    private int animalsTransported = 0;
    private int leadsUsed = 0;
    private int interruptCount = 0;

    // Transport state
    private int activeTransportId = -1;
    private boolean transportUsingTempt = false;
    private int countBeforeTransport = -1;
    private int adultsBeforeTransport = -1;
    private int leadsBeforeAttach = -1;
    private long transportStartedTick = -1L;
    private int enclosureConfirmTicks = 0;
    private long detachSettleStartTick = -1L;
    private long verifyEnclosedStartTick = -1L;
    private int transportRetries = 0;
    private int noOutsideTargetTicks = 0;

    // Cull state
    private int activeCullTargetId = -1;
    private int adultsBeforeCull = -1;
    private int dropsBeforeCull = -1;
    private long cullStartedTick = -1L;
    private long dropVerifyStartTick = -1L;
    private boolean cullDropObserved = false;
    private int cullRetries = 0;

    // Breeding pair state
    private int firstAnimalId = -1;
    private int secondAnimalId = -1;
    private long firstFedTick = -1L;
    private long secondFedTick = -1L;
    private int countBeforePair = -1;
    private final Set<Integer> knownIdsBeforePair = new HashSet<>();

    // Pending feed confirmation state
    private int pendingFeedAnimalId = -1;
    private int pendingFeedBefore = -1;
    private long pendingFeedSentTick = -1L;

    // Observation stability & bounded retry state
    private int lastStableCount = 0;
    private int stableLoadedTicks = 0;
    private long countDropStartedTick = -1L;
    private long unloadedTicks = 0L;
    private int consecutiveFailedFeeds = 0;
    private int birthWaitTimeouts = 0;

    public PenHusbandrySession(HusbandryRequest request, PenBounds pen) {
        this(request, pen, new HashMap<>());
    }

    /**
     * Allows a recurring ranch scheduler to share per-animal breeding cooldown memory across visits.
     */
    public PenHusbandrySession(HusbandryRequest request, PenBounds pen, Map<Integer, Long> sharedCooldowns) {
        this.request = Objects.requireNonNull(request, "request");
        this.pen = Objects.requireNonNull(pen, "pen");
        this.breedingCooldownUntil = sharedCooldowns != null ? sharedCooldowns : new HashMap<>();
        this.outcome = HusbandryOutcome.running(0, request.targetCount(), 0, 0, 0, 0, 0, 0);
    }

    public HusbandryRequest request() {
        return request;
    }

    public PenBounds pen() {
        return pen;
    }

    public HusbandryOutcome outcome() {
        return outcome;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isTerminal() {
        return outcome.isTerminal();
    }

    public int lastObservedCount() {
        return lastObservedCount;
    }

    public int lastObservedAdults() {
        return lastObservedAdults;
    }

    public int lastObservedBabies() {
        return lastObservedBabies;
    }

    public int birthsObserved() {
        return birthsObserved;
    }

    public int feedConsumed() {
        return feedConsumed;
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

    public int interruptCount() {
        return interruptCount;
    }

    /** True only during the explicit gate-crossing transport phases where the player needs to step through the gate. */
    public boolean isGateCrossingAllowed() {
        return phase == Phase.TRANSPORT_OPEN_GATE
                || phase == Phase.TRANSPORT_PULL_IN
                || phase == Phase.TRANSPORT_DETACH
                || phase == Phase.TRANSPORT_EXIT_PEN;
    }

    public void recordInterrupt() {
        interruptCount++;
        clearPendingFeed();
    }

    public void cancel(String detail) {
        if (!isTerminal()) {
            outcome = HusbandryOutcome.cancelled(lastObservedCount, request.targetCount(),
                    birthsObserved, feedConsumed, cullsCompleted, dropsVerified, animalsTransported, leadsUsed, detail);
        }
    }

    public void recordFeedAttempt(int entityId, int feedBefore, long gameTick) {
        this.pendingFeedAnimalId = entityId;
        this.pendingFeedBefore = feedBefore;
        this.pendingFeedSentTick = gameTick;
    }

    public void recordLeadAttachAttempt(int leadsBefore) {
        this.leadsBeforeAttach = leadsBefore;
    }

    public boolean hasPendingFeedConfirm() {
        return pendingFeedAnimalId >= 0;
    }

    public Decision evaluate(AnimalObservation.PenObservation snap) {
        Objects.requireNonNull(snap, "snap");
        if (isTerminal()) {
            return outcome.isSuccess()
                    ? Decision.complete(outcome.detail())
                    : Decision.fail(outcome.detail());
        }

        long tick = snap.gameTick();

        // 1. Freeze immediately if pen chunks are unloaded or player is too far to observe reliably.
        if (!snap.playerWithinObservationRange()) {
            phase = Phase.FROZEN_UNCERTAIN;
            stableLoadedTicks = 0;
            clearPendingFeed();
            return Decision.approachPen("approaching " + request.animalSpecies().id() + " pen for reliable observation");
        }
        if (!snap.allChunksLoaded()) {
            phase = Phase.FROZEN_UNCERTAIN;
            stableLoadedTicks = 0;
            clearPendingFeed();
            unloadedTicks++;
            long limit = request.recurringVisit() ? RECURRING_MAX_UNLOADED_TICKS : MAX_UNLOADED_TICKS;
            if (unloadedTicks > limit) {
                return failSession(HusbandryOutcome.Status.FROZEN_UNCERTAIN, FailureReason.TARGET_UNAVAILABLE,
                        "pen chunks unloaded for " + unloadedTicks + " ticks; froze culling/breeding cleanly");
            }
            return Decision.freezeWait("pen chunks not fully loaded; freezing culling/breeding decisions");
        }
        unloadedTicks = 0L;

        int totalNow = snap.totalCount();
        int adultsNow = snap.adultCount();
        int babiesNow = snap.babyCount();
        lastObservedCount = totalNow;
        lastObservedAdults = adultsNow;
        lastObservedBabies = babiesNow;

        // 2. If we are actively culling an animal, handle death confirmation & drop verification BEFORE flicker freeze!
        if (phase == Phase.CULL_TARGET || phase == Phase.VERIFY_CULL_DROPS) {
            Decision cullDecision = evaluateActiveCull(snap, tick);
            if (cullDecision != null) {
                return cullDecision;
            }
            // Active cull finished & recounted -> fall through to recount/decide.
        }

        // 3. Reconcile any newly born baby (handles normal birth and post-interrupt resume).
        if (hasActivePairTracking()) {
            boolean newAnimalSeen = hasNewContainedSincePairStart(snap);
            boolean countIncreased = countBeforePair >= 0 && totalNow > countBeforePair;
            if (newAnimalSeen || countIncreased) {
                int added = countBeforePair >= 0 ? Math.max(1, totalNow - countBeforePair) : 1;
                birthsObserved += added;
                if (firstAnimalId >= 0) {
                    breedingCooldownUntil.put(firstAnimalId, tick + BREEDING_COOLDOWN_TICKS);
                }
                if (secondAnimalId >= 0) {
                    breedingCooldownUntil.put(secondAnimalId, tick + BREEDING_COOLDOWN_TICKS);
                }
                clearActivePair();
                clearPendingFeed();
                birthWaitTimeouts = 0;
                consecutiveFailedFeeds = 0;
                lastStableCount = totalNow;
                countDropStartedTick = -1L;
                phase = Phase.RECOUNT_AND_DECIDE;
            }
        }

        // 4. Observation stability check: freeze culling/breeding if an animal unexpectedly flickers out.
        if (totalNow >= lastStableCount) {
            lastStableCount = totalNow;
            countDropStartedTick = -1L;
            stableLoadedTicks++;
        } else {
            stableLoadedTicks = 0;
            if (countDropStartedTick < 0L) {
                countDropStartedTick = tick;
            }
            if ((tick - countDropStartedTick) < OBSERVATION_STABILITY_TICKS) {
                phase = Phase.FROZEN_UNCERTAIN;
                clearPendingFeed();
                return Decision.freezeWait("uncertain pen count (" + totalNow + " < " + lastStableCount
                        + "); freezing culling/breeding until stable recount");
            }
            lastStableCount = totalNow;
            countDropStartedTick = -1L;
            stableLoadedTicks = 1;
        }

        updateRunningOutcome();

        // 5. Continue an in-progress transport state machine (including exiting pen & closing gate!).
        if (isTransportPhase(phase)) {
            Decision transportDecision = evaluateTransport(snap, tick);
            if (transportDecision != null) {
                return transportDecision;
            }
            // Transport completed one animal -> fall through to recount & decide next action.
        }

        // 6. Safety: if player is still inside pen or gate is left open outside transport, exit & close gate first!
        if (snap.playerInsidePen()) {
            if (snap.hasGate() && !snap.gateOpen()) {
                return Decision.openGate("opening pen gate briefly to exit pen");
            }
            return Decision.exitPen("exiting pen before continuing husbandry");
        }
        if (snap.hasGate() && snap.gateOpen()) {
            return Decision.closeGate("closing open pen gate for zero-escape safety");
        }

        // 7. Priority A: Transport animals into the pen if needed.
        if (needsTransport(snap)) {
            Decision startTransport = evaluateTransport(snap, tick);
            if (startTransport != null) {
                return startTransport;
            }
        }

        // In pure TRANSPORT mode, once target transport count is enclosed and gate is closed -> COMPLETE!
        if (request.mode() == HusbandryRequest.Mode.TRANSPORT) {
            return completeSession("enclosed " + animalsTransported + " " + request.animalSpecies().plural()
                    + " (contained=" + totalNow + ", gate closed)");
        }

        // 8. Priority B: Controlled culling when confirmed adult count exceeds configured cap.
        if (request.cullEnabled()) {
            int effectiveFloor = Math.max(HusbandryRequest.MIN_BREEDING_STOCK, request.minFloor());
            int effectiveCap = Math.max(effectiveFloor, request.cullCap());
            if (adultsNow > effectiveCap) {
                if (stableLoadedTicks < CULL_STABILITY_TICKS) {
                    return Decision.freezeWait("confirming stable adult count (" + adultsNow + ") before culling");
                }
                List<AnimalObservation> cullable = snap.cullableAdults();
                if (!cullable.isEmpty() && (adultsNow - 1) >= effectiveFloor) {
                    // Prefer the unmarked adult closest to the pen perimeter (furthest from center) so exterior culling reaches cleanly.
                    cullable.sort((a, b) -> {
                        double da = a.squaredDistanceTo(pen.centerX(), pen.centerY(), pen.centerZ());
                        double db = b.squaredDistanceTo(pen.centerX(), pen.centerY(), pen.centerZ());
                        int cmp = Double.compare(db, da);
                        return cmp != 0 ? cmp : Integer.compare(a.entityId(), b.entityId());
                    });
                    AnimalObservation target = cullable.get(0);
                    activeCullTargetId = target.entityId();
                    adultsBeforeCull = adultsNow;
                    dropsBeforeCull = snap.observedDropCount();
                    cullStartedTick = tick;
                    cullDropObserved = false;
                    phase = Phase.CULL_TARGET;
                    return Decision.cullAnimal(target.entityId(),
                            "culling excess unmarked adult " + request.animalSpecies().id()
                                    + " #" + target.entityId() + " (" + adultsNow + " -> " + effectiveFloor + ")");
                }
                // Excess adults are all protected (named/leashed) or at minimum breeding stock!
                if (request.mode() == HusbandryRequest.Mode.CULL) {
                    return completeSession("all remaining excess " + request.animalSpecies().plural()
                            + " are protected (adults=" + adultsNow + ", named=" + snap.namedAdultCount()
                            + ", babies=" + babiesNow + ")");
                }
            }
        }

        // In pure CULL mode, once adults <= cap -> COMPLETE!
        if (request.mode() == HusbandryRequest.Mode.CULL) {
            return completeSession("culled " + cullsCompleted + " excess " + request.animalSpecies().plural()
                    + " (adults=" + adultsNow + "/" + request.cullCap()
                    + ", babies=" + babiesNow + ", named=" + snap.namedAdultCount() + ")");
        }

        // 9. Priority C: Breeding (GROW or MAINTAIN modes).
        return evaluateBreeding(snap, tick, totalNow, adultsNow, babiesNow);
    }

    // ---- Transport State Machine ----

    private boolean needsTransport(AnimalObservation.PenObservation snap) {
        if (request.transportCount() <= 0 || request.transportMode() == HusbandryRequest.TransportMode.NONE) {
            return false;
        }
        if (snap.findLeashedToPlayer() != null) {
            return true;
        }
        if (request.mode() == HusbandryRequest.Mode.TRANSPORT) {
            return animalsTransported < request.transportCount();
        }
        // MAINTAIN mode with initial lead target: stop once enough animals are enclosed OR transported.
        return animalsTransported < request.transportCount() && snap.totalCount() < request.transportCount();
    }

    private Decision evaluateTransport(AnimalObservation.PenObservation snap, long tick) {
        if (!snap.hasGate()) {
            clearActiveTransport();
            return failSession(HusbandryOutcome.Status.PEN_UNAVAILABLE, FailureReason.TARGET_UNAVAILABLE,
                    "pen has no fence gate for safe animal transport");
        }

        // Check for a leashed target already attached to the player.
        AnimalObservation alreadyLeashed = snap.findLeashedToPlayer();
        if (activeTransportId < 0 && alreadyLeashed != null) {
            activeTransportId = alreadyLeashed.entityId();
            transportUsingTempt = false;
            countBeforeTransport = snap.totalCount();
            adultsBeforeTransport = snap.adultCount();
            transportStartedTick = tick;
            phase = alreadyLeashed.insidePen() ? Phase.TRANSPORT_DETACH : Phase.TRANSPORT_LEAD_TO_GATE;
        }

        // Select a new outside target if not yet tracking one.
        if (activeTransportId < 0) {
            if (snap.gateOpen()) {
                return Decision.closeGate("closing pen gate before fetching outside " + request.animalSpecies().id());
            }
            // Verify transport supplies FIRST so missing leads/feed always reports shortage cleanly!
            HusbandryRequest.TransportMode tm = request.transportMode();
            if (tm == HusbandryRequest.TransportMode.LEAD_ONLY) {
                if (snap.leadCount() < 1) {
                    return failSession(HusbandryOutcome.Status.LEAD_SHORTAGE, FailureReason.RESOURCE_MISSING,
                            "lead shortage: need at least 1 lead to transport " + request.animalSpecies().plural() + ", have 0");
                }
                transportUsingTempt = false;
            } else if (tm == HusbandryRequest.TransportMode.TEMPT_ONLY) {
                if (snap.feedCount() < 1) {
                    return failSession(HusbandryOutcome.Status.FEED_SHORTAGE, FailureReason.RESOURCE_MISSING,
                            "feed shortage: need tempt food (" + String.join("/", request.animalSpecies().breedItemIds())
                                    + ") to tempt " + request.animalSpecies().plural() + ", have 0");
                }
                transportUsingTempt = true;
            } else {
                // LEAD_OR_TEMPT: prefer lead, fall back to tempt.
                if (snap.leadCount() >= 1) {
                    transportUsingTempt = false;
                } else if (snap.feedCount() >= 1) {
                    transportUsingTempt = true;
                } else {
                    return failSession(HusbandryOutcome.Status.LEAD_SHORTAGE, FailureReason.RESOURCE_MISSING,
                            "missing leads and tempt food (" + String.join("/", request.animalSpecies().breedItemIds())
                                    + ") to transport " + request.animalSpecies().plural());
                }
            }

            AnimalObservation candidate = pickOutsideCandidate(snap);
            if (candidate == null) {
                noOutsideTargetTicks++;
                if (noOutsideTargetTicks < NO_TARGET_GRACE_TICKS) {
                    return Decision.freezeWait("scanning for outside " + request.animalSpecies().plural() + " near pen");
                }
                return failSession(HusbandryOutcome.Status.NO_TARGET_ANIMALS, FailureReason.TARGET_UNAVAILABLE,
                        "no outside " + request.animalSpecies().plural() + " found near pen to transport");
            }
            noOutsideTargetTicks = 0;

            activeTransportId = candidate.entityId();
            countBeforeTransport = snap.totalCount();
            adultsBeforeTransport = snap.adultCount();
            transportStartedTick = tick;
            enclosureConfirmTicks = 0;
            phase = transportUsingTempt ? Phase.TRANSPORT_LEAD_TO_GATE : Phase.TRANSPORT_ATTACH;
        }

        // Recover transport phase cleanly if a temporary FROZEN_UNCERTAIN flicker overwrote phase while mid-transport.
        if (!isTransportPhase(phase)) {
            AnimalObservation target = snap.findAnyById(activeTransportId);
            if (target == null) {
                return retryOrFailTransport(snap, "transport target #" + activeTransportId + " missing after freeze recovery");
            }
            if (target.insidePen()) {
                phase = target.leashedToPlayer() ? Phase.TRANSPORT_DETACH
                        : (snap.playerInsidePen() ? Phase.TRANSPORT_EXIT_PEN : Phase.TRANSPORT_CLOSE_GATE);
            } else if (target.leashedToPlayer() || transportUsingTempt) {
                phase = Phase.TRANSPORT_LEAD_TO_GATE;
            } else {
                phase = Phase.TRANSPORT_ATTACH;
            }
        }

        // Timeout guard for stuck transport attempt.
        if (transportStartedTick >= 0 && (tick - transportStartedTick) > TRANSPORT_ATTEMPT_TIMEOUT_TICKS
                && phase != Phase.TRANSPORT_EXIT_PEN
                && phase != Phase.TRANSPORT_CLOSE_GATE
                && phase != Phase.TRANSPORT_VERIFY_ENCLOSED) {
            return retryOrFailTransport(snap, "transport attempt timed out for " + request.animalSpecies().id() + " #" + activeTransportId);
        }

        switch (phase) {
            case TRANSPORT_ATTACH -> {
                if (snap.gateOpen()) {
                    return Decision.closeGate("keeping pen gate closed while attaching lead");
                }
                AnimalObservation target = snap.findAnyById(activeTransportId);
                if (target == null) {
                    return retryOrFailTransport(snap, "target " + request.animalSpecies().id() + " #" + activeTransportId + " disappeared");
                }
                if (target.insidePen()) {
                    phase = Phase.TRANSPORT_DETACH;
                    return Decision.detachLead(target.entityId(), "animal already inside pen; detaching");
                }
                if (target.leashedToPlayer()) {
                    if (leadsBeforeAttach > snap.leadCount()) {
                        leadsUsed += (leadsBeforeAttach - snap.leadCount());
                    } else {
                        leadsUsed++;
                    }
                    leadsBeforeAttach = -1;
                    phase = Phase.TRANSPORT_LEAD_TO_GATE;
                    return Decision.leadToGate(target.entityId(), false,
                            "leading " + request.animalSpecies().id() + " #" + target.entityId() + " to pen gate");
                }
                if (snap.leadCount() < 1) {
                    clearActiveTransport();
                    return failSession(HusbandryOutcome.Status.LEAD_SHORTAGE, FailureReason.RESOURCE_MISSING,
                            "lead shortage: out of leads while attaching to " + request.animalSpecies().id());
                }
                return Decision.attachLead(target.entityId(),
                        "attaching lead to outside " + request.animalSpecies().id() + " #" + target.entityId());
            }

            case TRANSPORT_LEAD_TO_GATE -> {
                AnimalObservation target = snap.findAnyById(activeTransportId);
                if (target == null) {
                    return retryOrFailTransport(snap, "transport target #" + activeTransportId + " lost");
                }
                if (!transportUsingTempt && !target.leashedToPlayer()) {
                    phase = Phase.TRANSPORT_ATTACH;
                    return Decision.attachLead(target.entityId(), "lead detached before gate; re-attaching");
                }
                if (transportUsingTempt && snap.feedCount() < 1) {
                    clearActiveTransport();
                    return failSession(HusbandryOutcome.Status.FEED_SHORTAGE, FailureReason.RESOURCE_MISSING,
                            "tempt feed missing during animal transport");
                }
                if (target.insidePen()) {
                    enclosureConfirmTicks = ENCLOSURE_CONFIRM_TICKS;
                    phase = Phase.TRANSPORT_DETACH;
                    return evaluateTransport(snap, tick);
                }
                if (isNearAnyGate(target, GATE_APPROACH_RADIUS)) {
                    phase = Phase.TRANSPORT_OPEN_GATE;
                    return Decision.openGate("animal reached gate; opening gate safely");
                }
                if (snap.gateOpen()) {
                    return Decision.closeGate("closing gate until transported animal arrives");
                }
                return Decision.leadToGate(target.entityId(), transportUsingTempt,
                        (transportUsingTempt ? "tempting " : "leading ")
                                + request.animalSpecies().id() + " #" + target.entityId() + " toward pen gate");
            }

            case TRANSPORT_OPEN_GATE -> {
                AnimalObservation target = snap.findAnyById(activeTransportId);
                if (target == null) {
                    return retryOrFailTransport(snap, "transport target #" + activeTransportId + " lost at gate");
                }
                if (!transportUsingTempt && !target.leashedToPlayer() && !target.insidePen()) {
                    phase = Phase.TRANSPORT_ATTACH;
                    return Decision.closeGate("lead dropped at gate; closing gate before re-attaching");
                }
                if (!snap.gateOpen()) {
                    return Decision.openGate("opening pen gate for " + request.animalSpecies().id() + " #" + target.entityId());
                }
                phase = Phase.TRANSPORT_PULL_IN;
                enclosureConfirmTicks = 0;
                return Decision.pullIntoPen(target.entityId(), transportUsingTempt,
                        "bringing " + request.animalSpecies().id() + " #" + target.entityId() + " inside pen");
            }

            case TRANSPORT_PULL_IN -> {
                AnimalObservation target = snap.findAnyById(activeTransportId);
                if (target == null) {
                    return retryOrFailTransport(snap, "transport target #" + activeTransportId + " lost entering pen");
                }
                if (!transportUsingTempt && !target.leashedToPlayer() && !target.insidePen()) {
                    // Lead snapped outside the pen: close gate immediately, then retry.
                    phase = Phase.TRANSPORT_ATTACH;
                    return Decision.closeGate("lead snapped before entry; closing gate safely");
                }
                if (target.insidePen()) {
                    enclosureConfirmTicks++;
                    if (enclosureConfirmTicks >= ENCLOSURE_CONFIRM_TICKS) {
                        phase = Phase.TRANSPORT_DETACH;
                        detachSettleStartTick = -1L;
                        return evaluateTransport(snap, tick);
                    }
                    return Decision.pullIntoPen(target.entityId(), transportUsingTempt,
                            "confirming " + request.animalSpecies().id() + " #" + target.entityId() + " inside pen ("
                                    + enclosureConfirmTicks + "/" + ENCLOSURE_CONFIRM_TICKS + ")");
                }
                enclosureConfirmTicks = 0;
                if (!snap.gateOpen()) {
                    return Decision.openGate("re-opening gate to pull animal inside");
                }
                return Decision.pullIntoPen(target.entityId(), transportUsingTempt,
                        "pulling " + request.animalSpecies().id() + " #" + target.entityId() + " deeper into pen");
            }

            case TRANSPORT_DETACH -> {
                // Seal the pen gate IMMEDIATELY once the target is inside so no existing animal can escape during detach/lead pickup!
                if (snap.gateOpen()) {
                    return Decision.closeGate("sealing pen gate while detaching lead inside pen");
                }
                AnimalObservation target = snap.findAnyById(activeTransportId);
                if (target != null && target.leashedToPlayer()) {
                    return Decision.detachLead(target.entityId(),
                            "detaching lead from enclosed " + request.animalSpecies().id() + " #" + target.entityId());
                }
                if (detachSettleStartTick < 0L) {
                    detachSettleStartTick = tick;
                }
                long settled = tick - detachSettleStartTick;
                if (settled < DETACH_SETTLE_TICKS && !transportUsingTempt) {
                    return Decision.settleAfterDetach(DETACH_SETTLE_TICKS - settled,
                            "collecting dropped lead inside pen");
                }
                phase = snap.playerInsidePen() ? Phase.TRANSPORT_EXIT_PEN : Phase.TRANSPORT_CLOSE_GATE;
                return evaluateTransport(snap, tick);
            }

            case TRANSPORT_EXIT_PEN -> {
                if (!snap.playerInsidePen()) {
                    phase = Phase.TRANSPORT_CLOSE_GATE;
                    return evaluateTransport(snap, tick);
                }
                if (!snap.gateOpen()) {
                    return Decision.openGate("opening gate to step out of pen");
                }
                return Decision.exitPen("exiting pen to close gate");
            }

            case TRANSPORT_CLOSE_GATE -> {
                if (snap.playerInsidePen()) {
                    phase = Phase.TRANSPORT_EXIT_PEN;
                    return evaluateTransport(snap, tick);
                }
                if (snap.gateOpen()) {
                    return Decision.closeGate("closing pen gate to seal enclosed " + request.animalSpecies().plural());
                }
                phase = Phase.TRANSPORT_VERIFY_ENCLOSED;
                verifyEnclosedStartTick = tick;
                return Decision.verifyEnclosed(activeTransportId, VERIFY_ENCLOSED_TICKS,
                        "verifying enclosure with gate closed");
            }

            case TRANSPORT_VERIFY_ENCLOSED -> {
                if (snap.gateOpen()) {
                    phase = Phase.TRANSPORT_CLOSE_GATE;
                    return Decision.closeGate("gate reopened during verification; closing again");
                }
                long elapsed = tick - verifyEnclosedStartTick;
                if (elapsed < VERIFY_ENCLOSED_TICKS) {
                    return Decision.verifyEnclosed(activeTransportId, VERIFY_ENCLOSED_TICKS - elapsed,
                            "verifying " + request.animalSpecies().id() + " #" + activeTransportId + " stays enclosed");
                }
                AnimalObservation enclosed = snap.findContainedById(activeTransportId);
                boolean countOk = countBeforeTransport < 0 || snap.totalCount() >= countBeforeTransport + 1;
                boolean adultOk = adultsBeforeTransport < 0 || enclosed == null || enclosed.baby()
                        || snap.adultCount() >= adultsBeforeTransport + 1;
                if (enclosed != null && countOk && adultOk) {
                    animalsTransported++;
                    transportRetries = 0;
                    lastStableCount = snap.totalCount();
                    clearActiveTransport();
                    phase = Phase.RECOUNT_AND_DECIDE;
                    updateRunningOutcome();
                    return null; // Recount & decide next animal or next phase!
                }
                return retryOrFailTransport(snap,
                        "animal #" + activeTransportId + " was not verified inside pen after closing gate");
            }

            default -> {
                return null;
            }
        }
    }

    private Decision retryOrFailTransport(AnimalObservation.PenObservation snap, String reason) {
        transportRetries++;
        clearActiveTransport();
        phase = Phase.RECOUNT_AND_DECIDE;
        if (snap.playerInsidePen()) {
            phase = Phase.TRANSPORT_EXIT_PEN;
            return Decision.exitPen("exiting pen after transport retry: " + reason);
        }
        if (snap.gateOpen()) {
            return Decision.closeGate("closing gate after transport retry: " + reason);
        }
        if (transportRetries >= MAX_TRANSPORT_RETRIES) {
            return failSession(HusbandryOutcome.Status.INTERACTION_FAILED, FailureReason.TIMEOUT,
                    "transport failed after " + transportRetries + " retries: " + reason);
        }
        return Decision.freezeWait("retrying transport (" + transportRetries + "/" + MAX_TRANSPORT_RETRIES + "): " + reason);
    }

    // ---- Controlled Culling State Machine ----

    private Decision evaluateActiveCull(AnimalObservation.PenObservation snap, long tick) {
        if (phase == Phase.CULL_TARGET) {
            AnimalObservation target = snap.findContainedById(activeCullTargetId);
            if (target == null) {
                // Target animal disappeared from live contained list! Confirm adult count dropped.
                if (snap.adultCount() <= Math.max(0, adultsBeforeCull - 1)) {
                    cullDropObserved = snap.observedDropCount() > dropsBeforeCull;
                    dropVerifyStartTick = tick;
                    phase = Phase.VERIFY_CULL_DROPS;
                    if (cullDropObserved) {
                        return finishVerifiedCull(snap);
                    }
                    return Decision.verifyCullDrops(DROP_VERIFY_TICKS,
                            "cull death confirmed; verifying drops/recount");
                }
                // Count did not drop (unexpected flicker?) -> abort cull safely and freeze/recount.
                clearActiveCull();
                phase = Phase.RECOUNT_AND_DECIDE;
                return Decision.freezeWait("cull target disappeared without adult count drop; recounting safely");
            }

            // Re-verify safety invariants on EVERY tick before swinging!
            if (!target.isCullable()) {
                clearActiveCull();
                phase = Phase.RECOUNT_AND_DECIDE;
                return Decision.freezeWait("aborted cull: target #" + target.entityId() + " is protected");
            }
            int effectiveFloor = Math.max(HusbandryRequest.MIN_BREEDING_STOCK, request.minFloor());
            if (snap.adultCount() <= effectiveFloor) {
                clearActiveCull();
                phase = Phase.RECOUNT_AND_DECIDE;
                return null;
            }
            if ((tick - cullStartedTick) > CULL_TARGET_TIMEOUT_TICKS) {
                cullRetries++;
                clearActiveCull();
                phase = Phase.RECOUNT_AND_DECIDE;
                if (cullRetries >= MAX_CULL_RETRIES) {
                    return failSession(HusbandryOutcome.Status.INTERACTION_FAILED, FailureReason.TIMEOUT,
                            "cull target timed out after " + cullRetries + " attempts");
                }
                return Decision.freezeWait("cull target timed out; recounting before retry");
            }
            return Decision.cullAnimal(target.entityId(),
                    "culling unmarked adult " + request.animalSpecies().id() + " #" + target.entityId());
        }

        // Phase.VERIFY_CULL_DROPS
        if (snap.observedDropCount() > dropsBeforeCull) {
            cullDropObserved = true;
            return finishVerifiedCull(snap);
        }
        long elapsed = tick - dropVerifyStartTick;
        if (elapsed >= DROP_VERIFY_TICKS) {
            return finishVerifiedCull(snap);
        }
        return Decision.verifyCullDrops(DROP_VERIFY_TICKS - elapsed,
                "verifying cull drops and final recount");
    }

    private Decision finishVerifiedCull(AnimalObservation.PenObservation snap) {
        cullsCompleted++;
        if (cullDropObserved) {
            dropsVerified++;
        }
        cullRetries = 0;
        lastStableCount = snap.totalCount();
        countDropStartedTick = -1L;
        stableLoadedTicks = CULL_STABILITY_TICKS;
        clearActiveCull();
        phase = Phase.RECOUNT_AND_DECIDE;
        updateRunningOutcome();
        return null; // Fall through to recount and check if another excess adult needs culling.
    }

    // ---- Breeding State Machine (generalized from Phase 6.1) ----

    private Decision evaluateBreeding(AnimalObservation.PenObservation snap,
                                      long tick,
                                      int totalNow,
                                      int adultsNow,
                                      int babiesNow) {
        // Target reached! Stop immediately without ever feeding another animal.
        if (totalNow >= request.targetCount()) {
            clearActivePair();
            clearPendingFeed();
            return completeSession("reached " + totalNow + "/" + request.targetCount()
                    + " contained " + request.animalSpecies().plural()
                    + " (adults=" + adultsNow + ", babies=" + babiesNow + ")");
        }

        // Confirm any in-flight feed interaction by observing actual feed consumption.
        if (pendingFeedAnimalId >= 0) {
            int consumed = pendingFeedBefore - snap.feedCount();
            if (consumed > 0) {
                feedConsumed += consumed;
                consecutiveFailedFeeds = 0;
                int fedId = pendingFeedAnimalId;
                clearPendingFeed();
                if (phase == Phase.FEED_FIRST || firstAnimalId < 0 || fedId == firstAnimalId) {
                    firstAnimalId = fedId;
                    firstFedTick = tick;
                    snapshotPrePairHerdIfNeeded(snap);
                    phase = Phase.FEED_SECOND;
                } else {
                    secondAnimalId = fedId;
                    secondFedTick = tick;
                    phase = Phase.WAIT_FOR_BIRTH;
                    return Decision.waitForBirth(BIRTH_WAIT_TIMEOUT_TICKS,
                            "pair fed (" + firstAnimalId + "," + secondAnimalId + "); waiting for "
                                    + request.animalSpecies().babyLabel());
                }
            } else if ((tick - pendingFeedSentTick) < FEED_CONFIRM_WAIT_TICKS) {
                return Decision.waitFeedConfirm(pendingFeedAnimalId,
                        "confirming feed consumption for " + request.animalSpecies().id() + " #" + pendingFeedAnimalId);
            } else {
                int failedId = pendingFeedAnimalId;
                clearPendingFeed();
                probeBackoffUntil.put(failedId, tick + PROBE_BACKOFF_TICKS);
                consecutiveFailedFeeds++;
                if (consecutiveFailedFeeds >= MAX_CONSECUTIVE_FAILED_FEEDS) {
                    return failSession(HusbandryOutcome.Status.INTERACTION_FAILED, FailureReason.TIMEOUT,
                            "failed to confirm feed consumption after " + consecutiveFailedFeeds + " consecutive attempts");
                }
                if (phase == Phase.FEED_FIRST) {
                    firstAnimalId = -1;
                    phase = Phase.RECOUNT_AND_DECIDE;
                } else if (phase == Phase.FEED_SECOND) {
                    secondAnimalId = -1;
                }
            }
        }

        // If waiting for birth from a fed pair, DO NOT feed any other animals!
        if (phase == Phase.WAIT_FOR_BIRTH) {
            long elapsed = tick - secondFedTick;
            if (elapsed < BIRTH_WAIT_TIMEOUT_TICKS) {
                return Decision.waitForBirth(BIRTH_WAIT_TIMEOUT_TICKS - elapsed,
                        "waiting for " + request.animalSpecies().babyLabel()
                                + " from pair (" + firstAnimalId + "," + secondAnimalId + ")");
            }
            birthWaitTimeouts++;
            clearActivePair();
            phase = Phase.RECOUNT_AND_DECIDE;
            if (birthWaitTimeouts >= MAX_BIRTH_WAIT_TIMEOUTS) {
                return failSession(HusbandryOutcome.Status.INTERACTION_FAILED, FailureReason.TIMEOUT,
                        "no " + request.animalSpecies().babyLabel() + " observed after "
                                + birthWaitTimeouts + " breeding pair attempts");
            }
        }

        // Expire stale half-fed pair if love mode elapsed.
        if (phase == Phase.FEED_SECOND) {
            if (firstAnimalId < 0 || (tick - firstFedTick) > IN_LOVE_WINDOW_TICKS
                    || snap.findContainedById(firstAnimalId) == null) {
                clearActivePair();
                phase = Phase.RECOUNT_AND_DECIDE;
            }
        }

        // Check breeding population viability.
        if (adultsNow < 2) {
            if (babiesNow == 0) {
                return failSession(HusbandryOutcome.Status.NO_BREEDING_PAIR, FailureReason.TARGET_UNAVAILABLE,
                        "need at least 2 adult " + request.animalSpecies().plural()
                                + " in pen (found " + adultsNow + " adult(s), 0 babies)");
            }
            if (request.recurringVisit()) {
                return completeSession("visit done: waiting for " + babiesNow + " "
                        + request.animalSpecies().babyLabel() + "(s) to mature");
            }
            phase = Phase.WAIT_COOLDOWN;
            return Decision.waitCooldown(BREEDING_COOLDOWN_TICKS,
                    "waiting for " + request.animalSpecies().babyLabel() + " to mature ("
                            + adultsNow + " adult, " + babiesNow + " young)");
        }

        // Continue feeding second animal of active pair.
        if (phase == Phase.FEED_SECOND) {
            if (snap.feedCount() < 1) {
                return failSession(HusbandryOutcome.Status.FEED_SHORTAGE, FailureReason.RESOURCE_MISSING,
                        "out of feed (" + String.join("/", request.animalSpecies().breedItemIds())
                                + ") before feeding second " + request.animalSpecies().id());
            }
            List<AnimalObservation> readySecond = eligibleAdults(snap, tick, firstAnimalId);
            if (readySecond.isEmpty()) {
                if (request.recurringVisit()) {
                    clearActivePair();
                    return completeSession("visit done: no second eligible adult ready");
                }
                long remaining = nextReadyWaitTicks(snap, tick, firstAnimalId);
                phase = Phase.WAIT_COOLDOWN;
                return Decision.waitCooldown(remaining,
                        "waiting for second eligible adult " + request.animalSpecies().id());
            }
            AnimalObservation target = readySecond.get(0);
            secondAnimalId = target.entityId();
            return Decision.feedAnimal(target.entityId(),
                    "feeding second " + request.animalSpecies().id() + " #" + target.entityId());
        }

        // Start a new pair: check eligible adults first, then verify feed >= 2 BEFORE feeding #1!
        List<AnimalObservation> readyAdults = eligibleAdults(snap, tick, -1);
        if (readyAdults.size() < 2) {
            if (request.recurringVisit()) {
                return completeSession("visit done: " + readyAdults.size() + "/2 eligible adults (others on cooldown; count="
                        + totalNow + "/" + request.targetCount() + ")");
            }
            long remaining = nextPairReadyWaitTicks(snap, tick);
            phase = Phase.WAIT_COOLDOWN;
            return Decision.waitCooldown(remaining,
                    "waiting for breeding cooldown (" + readyAdults.size() + "/2 eligible adult "
                            + request.animalSpecies().plural() + ")");
        }

        if (snap.feedCount() < 2) {
            return failSession(HusbandryOutcome.Status.FEED_SHORTAGE, FailureReason.RESOURCE_MISSING,
                    "feed shortage: need at least 2 " + String.join("/", request.animalSpecies().breedItemIds())
                            + " to breed a pair of " + request.animalSpecies().plural()
                            + ", have " + snap.feedCount());
        }

        snapshotPrePairHerd(snap);
        AnimalObservation first = readyAdults.get(0);
        firstAnimalId = first.entityId();
        phase = Phase.FEED_FIRST;
        return Decision.feedAnimal(first.entityId(),
                "feeding first " + request.animalSpecies().id() + " #" + first.entityId());
    }

    // ---- Helpers ----

    private boolean isTransportPhase(Phase p) {
        return p == Phase.TRANSPORT_ATTACH
                || p == Phase.TRANSPORT_LEAD_TO_GATE
                || p == Phase.TRANSPORT_OPEN_GATE
                || p == Phase.TRANSPORT_PULL_IN
                || p == Phase.TRANSPORT_DETACH
                || p == Phase.TRANSPORT_EXIT_PEN
                || p == Phase.TRANSPORT_CLOSE_GATE
                || p == Phase.TRANSPORT_VERIFY_ENCLOSED;
    }

    private AnimalObservation pickOutsideCandidate(AnimalObservation.PenObservation snap) {
        AnimalObservation best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        double cx = pen.centerX();
        double cy = pen.centerY();
        double cz = pen.centerZ();
        for (AnimalObservation a : snap.nearbyOutsideAnimals()) {
            if (!a.alive() || a.insidePen() || a.leashedToOther()) {
                continue;
            }
            if (a.species() != request.animalSpecies()) {
                continue;
            }
            // Prefer adults over babies for establishing breeding stock.
            double penalty = a.baby() ? 100.0 : 0.0;
            double d2 = a.squaredDistanceTo(cx, cy, cz) + penalty;
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = a;
            }
        }
        return best;
    }

    private boolean isNearAnyGate(AnimalObservation animal, double radius) {
        if (animal.insidePen()) {
            return true;
        }
        double r2 = radius * radius;
        if (pen.gateBlocks().isEmpty()) {
            return animal.squaredDistanceTo(pen.centerX(), pen.centerY(), pen.centerZ()) <= r2;
        }
        for (PenBounds.BlockKey gk : pen.gateBlocks()) {
            double gx = gk.x() + 0.5;
            double gy = gk.y();
            double gz = gk.z() + 0.5;
            if (animal.squaredDistanceTo(gx, gy, gz) <= r2) {
                return true;
            }
        }
        return false;
    }

    private List<AnimalObservation> eligibleAdults(AnimalObservation.PenObservation snap, long tick, int excludeId) {
        List<AnimalObservation> eligible = new ArrayList<>();
        for (AnimalObservation a : snap.containedAnimals()) {
            if (!a.isAdult()) continue;
            if (a.entityId() == excludeId) continue;
            if (breedingCooldownUntil.getOrDefault(a.entityId(), 0L) > tick) continue;
            if (probeBackoffUntil.getOrDefault(a.entityId(), 0L) > tick) continue;
            eligible.add(a);
        }
        eligible.sort(Comparator.comparingInt(AnimalObservation::entityId));
        return eligible;
    }

    private long nextReadyWaitTicks(AnimalObservation.PenObservation snap, long tick, int excludeId) {
        long minWait = Long.MAX_VALUE;
        for (AnimalObservation a : snap.containedAnimals()) {
            if (!a.isAdult() || a.entityId() == excludeId) continue;
            long readyAt = Math.max(
                    breedingCooldownUntil.getOrDefault(a.entityId(), 0L),
                    probeBackoffUntil.getOrDefault(a.entityId(), 0L));
            long wait = Math.max(1L, readyAt - tick);
            if (wait < minWait) minWait = wait;
        }
        return minWait == Long.MAX_VALUE ? PROBE_BACKOFF_TICKS : minWait;
    }

    private long nextPairReadyWaitTicks(AnimalObservation.PenObservation snap, long tick) {
        List<Long> waits = new ArrayList<>();
        for (AnimalObservation a : snap.containedAnimals()) {
            if (!a.isAdult()) continue;
            long readyAt = Math.max(
                    breedingCooldownUntil.getOrDefault(a.entityId(), 0L),
                    probeBackoffUntil.getOrDefault(a.entityId(), 0L));
            waits.add(Math.max(0L, readyAt - tick));
        }
        waits.sort(Long::compareTo);
        if (waits.size() < 2) {
            return BREEDING_COOLDOWN_TICKS;
        }
        return Math.max(1L, waits.get(1));
    }

    private boolean hasActivePairTracking() {
        return phase == Phase.WAIT_FOR_BIRTH || phase == Phase.FEED_SECOND || countBeforePair >= 0;
    }

    private boolean hasNewContainedSincePairStart(AnimalObservation.PenObservation snap) {
        if (knownIdsBeforePair.isEmpty()) {
            return false;
        }
        for (AnimalObservation a : snap.containedAnimals()) {
            if (a.alive() && !knownIdsBeforePair.contains(a.entityId())) {
                return true;
            }
        }
        return false;
    }

    private void snapshotPrePairHerd(AnimalObservation.PenObservation snap) {
        knownIdsBeforePair.clear();
        for (AnimalObservation a : snap.containedAnimals()) {
            if (a.alive()) {
                knownIdsBeforePair.add(a.entityId());
            }
        }
        countBeforePair = knownIdsBeforePair.size();
    }

    private void snapshotPrePairHerdIfNeeded(AnimalObservation.PenObservation snap) {
        if (countBeforePair < 0) {
            snapshotPrePairHerd(snap);
        }
    }

    private void clearActiveTransport() {
        activeTransportId = -1;
        transportUsingTempt = false;
        countBeforeTransport = -1;
        adultsBeforeTransport = -1;
        leadsBeforeAttach = -1;
        transportStartedTick = -1L;
        enclosureConfirmTicks = 0;
        detachSettleStartTick = -1L;
        verifyEnclosedStartTick = -1L;
    }

    private void clearActiveCull() {
        activeCullTargetId = -1;
        adultsBeforeCull = -1;
        dropsBeforeCull = -1;
        cullStartedTick = -1L;
        dropVerifyStartTick = -1L;
        cullDropObserved = false;
    }

    private void clearActivePair() {
        firstAnimalId = -1;
        secondAnimalId = -1;
        firstFedTick = -1L;
        secondFedTick = -1L;
        countBeforePair = -1;
        knownIdsBeforePair.clear();
    }

    private void clearPendingFeed() {
        pendingFeedAnimalId = -1;
        pendingFeedBefore = -1;
        pendingFeedSentTick = -1L;
    }

    private void updateRunningOutcome() {
        outcome = HusbandryOutcome.running(lastObservedCount, request.targetCount(),
                birthsObserved, feedConsumed, cullsCompleted, dropsVerified, animalsTransported, leadsUsed);
    }

    private Decision completeSession(String detail) {
        clearActivePair();
        clearPendingFeed();
        clearActiveCull();
        clearActiveTransport();
        outcome = HusbandryOutcome.success(lastObservedCount, request.targetCount(),
                birthsObserved, feedConsumed, cullsCompleted, dropsVerified, animalsTransported, leadsUsed, detail);
        return Decision.complete(detail);
    }

    private Decision failSession(HusbandryOutcome.Status status, FailureReason reason, String detail) {
        clearActivePair();
        clearPendingFeed();
        clearActiveCull();
        clearActiveTransport();
        outcome = HusbandryOutcome.failure(status, reason, lastObservedCount, request.targetCount(),
                birthsObserved, feedConsumed, cullsCompleted, dropsVerified, animalsTransported, leadsUsed, detail);
        return Decision.fail(detail);
    }
}

package adris.altoclef.tasks.trading;

import adris.altoclef.tasksystem.FailureReason;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Multi-merchant acquisition policy: survey, choose the cheapest eligible merchant, wait for a restock,
 * fall back, and (only when opted in) reroll an unlocked novice librarian.
 * <p>
 * The planner never touches the world. The task feeds it observations (entity scan, merchant-screen
 * inspections, trade results) and executes the {@link Step} it returns, which keeps every decision
 * unit-testable. Emerald spending is NOT tracked here: callers pass the session ledger's figure into
 * {@link #next}, so the strict cap of {@link VillagerTradeSession} stays the single source of truth.
 * Pure Java (no Minecraft runtime dependency).
 */
public final class VillagerTradePlanner {

    public static final int MAX_SURVEY_MERCHANTS = 16;
    public static final int MAX_TRADE_ATTEMPTS_PER_MERCHANT = 3;
    public static final long MIN_RECHECK_TICKS = 40L;
    public static final long MAX_RECHECK_TICKS = 400L;

    public enum StepType {
        /** Walk to the merchant, open the screen and record its offers. */
        INSPECT,
        /** Buy the planned offer from the merchant (a live recheck still guards the click). */
        TRADE,
        /** Sleep (screen closed, no polling) until {@link Step#wakeTick()}, then the planner asks for an INSPECT. */
        WAIT_RESTOCK,
        /** Break and replace the merchant's lectern to regenerate its offers. */
        REROLL,
        /** Nothing left to try: fail the order with {@link Step#failStatus()}. */
        FAIL
    }

    public static final class Step {
        private final StepType type;
        private final String merchantId;
        private final TradeOfferSnapshot offer;
        private final long wakeTick;
        private final VillagerTradeOutcome.Status failStatus;
        private final FailureReason failReason;
        private final int cheapestSeen;
        private final String detail;

        private Step(StepType type, String merchantId, TradeOfferSnapshot offer, long wakeTick,
                     VillagerTradeOutcome.Status failStatus, FailureReason failReason, int cheapestSeen, String detail) {
            this.type = type;
            this.merchantId = merchantId;
            this.offer = offer;
            this.wakeTick = wakeTick;
            this.failStatus = failStatus;
            this.failReason = failReason;
            this.cheapestSeen = cheapestSeen;
            this.detail = detail == null ? "" : detail;
        }

        public StepType type() {
            return type;
        }

        public String merchantId() {
            return merchantId;
        }

        public TradeOfferSnapshot offer() {
            return offer;
        }

        public long wakeTick() {
            return wakeTick;
        }

        public VillagerTradeOutcome.Status failStatus() {
            return failStatus;
        }

        public FailureReason failReason() {
            return failReason;
        }

        public int cheapestSeen() {
            return cheapestSeen;
        }

        public String detail() {
            return detail;
        }

        @Override
        public String toString() {
            return type + (merchantId != null ? "(" + merchantId + ")" : "")
                    + (type == StepType.WAIT_RESTOCK ? "@" + wakeTick : "")
                    + (type == StepType.FAIL ? " " + failStatus : "")
                    + (detail.isEmpty() ? "" : " - " + detail);
        }
    }

    private final VillagerTradeRequest request;
    private final VillagerTradeOptions options;
    private final long recheckIntervalTicks;
    private final Function<MerchantRecord, LecternSafetyPolicy.Verdict> rerollResolver;

    private final Map<String, MerchantRecord> merchants = new LinkedHashMap<>();

    private String waitMerchantId;
    private long waitStartTick = -1L;
    private long nextRecheckTick = -1L;
    private int restockRechecks;
    private long restockTicksWaited;

    private int rerollsStarted;
    private long lastTick;

    /**
     * @param rerollResolver world-backed safety check, invoked at most once per inspected merchant per state;
     *                       may be null when rerolling is not available (every merchant is then refused)
     */
    public VillagerTradePlanner(VillagerTradeRequest request,
                                Function<MerchantRecord, LecternSafetyPolicy.Verdict> rerollResolver) {
        this.request = request;
        this.options = request.options();
        this.rerollResolver = rerollResolver;
        long interval = options.restockWaitTicks() / 10L;
        this.recheckIntervalTicks = Math.max(MIN_RECHECK_TICKS, Math.min(MAX_RECHECK_TICKS, interval));
    }

    public VillagerTradeRequest request() {
        return request;
    }

    public long recheckIntervalTicks() {
        return recheckIntervalTicks;
    }

    public List<MerchantRecord> merchants() {
        return new ArrayList<>(merchants.values());
    }

    public MerchantRecord merchant(String id) {
        return merchants.get(id);
    }

    public int rerollsStarted() {
        return rerollsStarted;
    }

    public int restockRechecks() {
        return restockRechecks;
    }

    public long restockTicksWaited() {
        return restockTicksWaited;
    }

    public boolean isWaitingOn(String id) {
        return id != null && id.equals(waitMerchantId);
    }

    // ---------------------------------------------------------------- observations

    /**
     * Registers or refreshes a merchant seen in the entity scan. Merchants beyond the survey cap are
     * ignored, so callers should offer them nearest-first.
     *
     * @return the record, or null when the survey cap rejected a new merchant
     */
    public MerchantRecord observe(String id, String label, double distance, String profession, int level) {
        MerchantRecord existing = merchants.get(id);
        if (existing != null) {
            existing.updateEntity(distance, profession, level);
            return existing;
        }
        if (merchants.size() >= MAX_SURVEY_MERCHANTS) {
            return null;
        }
        MerchantRecord created = new MerchantRecord(id, label, distance, profession, level);
        merchants.put(id, created);
        return created;
    }

    public void recordInspection(String id, List<TradeOfferSnapshot> offers, int xp, int level,
                                 boolean workstationAccess, long tick) {
        MerchantRecord m = require(id);
        lastTick = Math.max(lastTick, tick);
        m.applyInspection(offers, xp, level, workstationAccess, tick);
        m.setRerollVerdict(null);
        m.clearUnreachable();
        if (id.equals(waitMerchantId)) {
            nextRecheckTick = tick + recheckIntervalTicks;
        }
    }

    public void markUnreachable(String id, String reason) {
        require(id).markUnreachable(reason);
    }

    public void recordTradeAttempt(String id) {
        require(id).incrementTradeAttempts();
    }

    /** A trade at this merchant completed: its cached offers are out of date, and its failure streak is over. */
    public void recordTradeSucceeded(String id) {
        MerchantRecord m = require(id);
        m.markStale();
        m.resetTradeAttempts();
        endWait(id);
    }

    /** A merchant was visited but the live screen contradicted the cache; inspect again before deciding. */
    public void recordTradeAborted(String id) {
        require(id).markStale();
    }

    /** A reroll cycle for this merchant finished (lectern replaced, profession rebound): forget its old offers. */
    public void recordRerollFinished(String id) {
        MerchantRecord m = require(id);
        m.applyRerollDone();
        m.setRerollVerdict(null);
        endWait(id);
    }

    // ---------------------------------------------------------------- decisions

    public Step next(TradeInventorySnapshot inventory, int emeraldsSpent, long tick) {
        lastTick = Math.max(lastTick, tick);
        // A due restock recheck invalidates the waited-on merchant's cache so it is looked at again.
        if (waitMerchantId != null && tick >= nextRecheckTick) {
            MerchantRecord waited = merchants.get(waitMerchantId);
            if (waited != null && !waited.isStale()) {
                waited.markStale();
                restockRechecks++;
            }
        }

        for (int guard = 0; guard < MAX_SURVEY_MERCHANTS + 4; guard++) {
            MerchantRecord toInspect = nextToInspect();
            if (toInspect != null) {
                return step(StepType.INSPECT, toInspect.id(), null, 0L,
                        "inspect " + toInspect.label() + " (distance " + fmt(toInspect.distance()) + ")");
            }

            List<MerchantRecord> tradable = new ArrayList<>();
            for (MerchantRecord m : merchants.values()) {
                if (m.tradeAttempts() < MAX_TRADE_ATTEMPTS_PER_MERCHANT) {
                    tradable.add(m);
                }
            }
            List<MerchantSelectionPolicy.Assessment> ranked = MerchantSelectionPolicy.rankEligible(
                    request, tradable, inventory, emeraldsSpent, options.allowsRestockWait());

            if (!ranked.isEmpty()) {
                MerchantSelectionPolicy.Assessment top = ranked.get(0);
                if (top.isBuyable()) {
                    endWait(null);
                    return step(StepType.TRADE, top.merchant().id(), top.offer(), 0L,
                            "buy from " + top.merchant().label() + " at " + top.emeraldCost() + " emeralds ("
                                    + describeRanking(ranked) + ")");
                }
                // Best eligible merchant is sold out but restockable: wait, bounded.
                MerchantRecord target = top.merchant();
                if (!target.id().equals(waitMerchantId)) {
                    endWait(null);
                    waitMerchantId = target.id();
                    waitStartTick = tick;
                    nextRecheckTick = tick + recheckIntervalTicks;
                }
                long elapsed = tick - waitStartTick;
                if (elapsed >= options.restockWaitTicks()) {
                    restockTicksWaited += Math.max(0L, elapsed);
                    target.markRestockExpired();
                    waitMerchantId = null;
                    waitStartTick = -1L;
                    continue; // fall back to the next eligible merchant
                }
                long wake = Math.min(nextRecheckTick, waitStartTick + options.restockWaitTicks());
                return step(StepType.WAIT_RESTOCK, target.id(), top.offer(), Math.max(wake, tick + 1),
                        "waiting for " + target.label() + " to restock (" + top.emeraldCost() + " emeralds, "
                                + (options.restockWaitTicks() - elapsed) + " ticks of patience left)");
            }

            return noEligibleMerchant(inventory, emeraldsSpent);
        }
        return fail(VillagerTradeOutcome.Status.NO_ELIGIBLE_MERCHANT, FailureReason.TARGET_UNAVAILABLE, -1,
                "planner could not settle on a merchant");
    }

    private Step noEligibleMerchant(TradeInventorySnapshot inventory, int emeraldsSpent) {
        List<MerchantSelectionPolicy.Assessment> all = new ArrayList<>();
        for (MerchantRecord m : merchants.values()) {
            all.add(MerchantSelectionPolicy.assess(request, m, inventory, emeraldsSpent));
        }
        endWait(null);

        // Inventory problems cannot be cured by any other merchant or by rerolling.
        for (MerchantSelectionPolicy.Assessment a : all) {
            if (a.eligibility() == MerchantSelectionPolicy.Eligibility.MISSING_INPUTS) {
                return fail(VillagerTradeOutcome.Status.MISSING_INPUTS, FailureReason.RESOURCE_MISSING,
                        a.emeraldCost(), a.describe());
            }
        }
        for (MerchantSelectionPolicy.Assessment a : all) {
            if (a.eligibility() == MerchantSelectionPolicy.Eligibility.INVENTORY_FULL) {
                return fail(VillagerTradeOutcome.Status.INVENTORY_FULL, FailureReason.INVENTORY_FULL,
                        a.emeraldCost(), a.describe());
            }
        }

        if (options.allowsReroll()) {
            if (rerollsStarted >= options.maxRerolls()) {
                return fail(VillagerTradeOutcome.Status.REROLL_EXHAUSTED, FailureReason.TARGET_UNAVAILABLE,
                        cheapestSeen(all), "reroll limit " + options.maxRerolls() + " reached ("
                                + rerollsStarted + " rerolls) without " + request.describeTarget()
                                + " within budget; " + summarize(all));
            }
            MerchantRecord target = chooseRerollTarget(all);
            if (target != null) {
                return step(StepType.REROLL, target.id(), null, 0L,
                        "reroll " + target.label() + " (#" + (rerollsStarted + 1) + "/" + options.maxRerolls() + "): "
                                + target.rerollVerdict().reason());
            }
            return fail(VillagerTradeOutcome.Status.REROLL_REFUSED, FailureReason.PRECONDITION_FAILED,
                    cheapestSeen(all), "no merchant sells " + request.describeTarget() + " within budget and no villager"
                            + " can be rerolled safely; " + summarize(all) + refusalSummary());
        }
        return aggregateFailure(all);
    }

    private MerchantRecord chooseRerollTarget(List<MerchantSelectionPolicy.Assessment> all) {
        List<MerchantRecord> candidates = new ArrayList<>();
        for (MerchantSelectionPolicy.Assessment a : all) {
            MerchantRecord m = a.merchant();
            if (m.isUnreachable() || m.hasNoTradeProfession() || !m.isInspected()) {
                continue;
            }
            if (!m.isUnlockedNoviceLibrarian()) {
                continue;
            }
            if (m.rerollVerdict() == null) {
                m.setRerollVerdict(rerollResolver == null
                        ? LecternSafetyPolicy.Verdict.unsafe("rerolling is not available in this world adapter")
                        : rerollResolver.apply(m));
            }
            if (m.rerollVerdict().safe()) {
                candidates.add(m);
            }
        }
        candidates.sort(Comparator.comparingDouble(MerchantRecord::distance).thenComparing(MerchantRecord::id));
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private String refusalSummary() {
        StringBuilder sb = new StringBuilder();
        for (MerchantRecord m : merchants.values()) {
            if (m.rerollVerdict() != null && !m.rerollVerdict().safe()) {
                sb.append("; reroll ").append(m.label()).append(" refused: ").append(m.rerollVerdict().reason());
            } else if (m.isInspected() && !m.isUnlockedNoviceLibrarian() && !m.hasNoTradeProfession()) {
                sb.append("; reroll ").append(m.label()).append(" refused: ")
                        .append(m.isLibrarian() ? m.lockSummary() : "not a librarian (" + m.profession() + ")");
            }
        }
        return sb.toString();
    }

    private Step aggregateFailure(List<MerchantSelectionPolicy.Assessment> all) {
        Set<MerchantSelectionPolicy.Eligibility> kinds = EnumSet.noneOf(MerchantSelectionPolicy.Eligibility.class);
        boolean anyExpired = false;
        for (MerchantSelectionPolicy.Assessment a : all) {
            MerchantSelectionPolicy.Eligibility e = a.eligibility();
            if (e == MerchantSelectionPolicy.Eligibility.SOLD_OUT_RESTOCKABLE) {
                e = MerchantSelectionPolicy.Eligibility.SOLD_OUT_NO_RESTOCK;
            }
            if (e == MerchantSelectionPolicy.Eligibility.UNREACHABLE || e == MerchantSelectionPolicy.Eligibility.NO_TRADES
                    || e == MerchantSelectionPolicy.Eligibility.NOT_INSPECTED) {
                continue;
            }
            kinds.add(e);
            anyExpired |= a.merchant().isRestockExpired();
        }
        int cheapest = cheapestSeen(all);
        String summary = summarize(all);
        if (kinds.isEmpty()) {
            return fail(VillagerTradeOutcome.Status.VILLAGER_UNAVAILABLE, FailureReason.TARGET_UNAVAILABLE, -1,
                    all.isEmpty()
                            ? "villager-unavailable: " + (request.hasPreferredMerchant()
                            ? "merchant '" + request.preferredMerchantId() + "' not found or unreachable"
                            : "no accessible villager/merchant found within " + options.searchRadius() + " blocks")
                            : "villager-unavailable: no merchant could be inspected; " + summary);
        }
        if (anyExpired) {
            return fail(VillagerTradeOutcome.Status.RESTOCK_TIMEOUT, FailureReason.TIMEOUT, cheapest,
                    "restock-timeout: best merchant stayed sold out for "
                            + (options.restockWaitTicks() / 20) + "s; " + summary);
        }
        if (kinds.size() == 1) {
            MerchantSelectionPolicy.Eligibility only = kinds.iterator().next();
            return switch (only) {
                case OVER_BUDGET -> fail(VillagerTradeOutcome.Status.OVER_BUDGET, FailureReason.PRECONDITION_FAILED,
                        cheapest, "over-budget: " + summary);
                case SOLD_OUT_NO_RESTOCK -> fail(VillagerTradeOutcome.Status.SOLD_OUT, FailureReason.TARGET_UNAVAILABLE,
                        cheapest, "sold-out: " + summary);
                case NO_MATCHING_OFFER -> fail(VillagerTradeOutcome.Status.OFFER_UNAVAILABLE,
                        FailureReason.TARGET_UNAVAILABLE, cheapest, "offer-unavailable: " + summary);
                default -> fail(VillagerTradeOutcome.Status.NO_ELIGIBLE_MERCHANT, FailureReason.TARGET_UNAVAILABLE,
                        cheapest, "no eligible merchant: " + summary);
            };
        }
        return fail(VillagerTradeOutcome.Status.NO_ELIGIBLE_MERCHANT, FailureReason.TARGET_UNAVAILABLE, cheapest,
                "no eligible merchant for " + request.describeTarget() + ": " + summary);
    }

    // ---------------------------------------------------------------- helpers

    private MerchantRecord nextToInspect() {
        MerchantRecord best = null;
        for (MerchantRecord m : merchants.values()) {
            if (m.isUnreachable() || m.hasNoTradeProfession() || !m.isStale()) {
                continue;
            }
            // The merchant being waited on is rechecked first; otherwise nearest first.
            if (best == null || (m.id().equals(waitMerchantId) && !best.id().equals(waitMerchantId))
                    || (m.distance() < best.distance() && !best.id().equals(waitMerchantId))) {
                best = m;
            }
        }
        return best;
    }

    private void endWait(String keepIfId) {
        if (waitMerchantId != null && !waitMerchantId.equals(keepIfId)) {
            if (waitStartTick >= 0) {
                restockTicksWaited += Math.max(0L, lastTick - waitStartTick);
            }
            waitMerchantId = null;
            waitStartTick = -1L;
            nextRecheckTick = -1L;
        }
    }

    private static int cheapestSeen(List<MerchantSelectionPolicy.Assessment> all) {
        int best = -1;
        for (MerchantSelectionPolicy.Assessment a : all) {
            if (a.emeraldCost() >= 0 && (best < 0 || a.emeraldCost() < best)) {
                best = a.emeraldCost();
            }
        }
        return best;
    }

    private static String summarize(List<MerchantSelectionPolicy.Assessment> all) {
        if (all.isEmpty()) {
            return "no merchants surveyed";
        }
        StringBuilder sb = new StringBuilder();
        for (MerchantSelectionPolicy.Assessment a : all) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(a.describe());
        }
        return sb.toString();
    }

    private static String describeRanking(List<MerchantSelectionPolicy.Assessment> ranked) {
        StringBuilder sb = new StringBuilder();
        for (MerchantSelectionPolicy.Assessment a : ranked) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(a.merchant().label()).append('=').append(a.emeraldCost())
                    .append(a.isBuyable() ? "" : "(sold out)");
        }
        return "eligible: " + sb;
    }

    private MerchantRecord require(String id) {
        MerchantRecord m = merchants.get(id);
        if (m == null) {
            throw new IllegalArgumentException("unknown merchant " + id);
        }
        return m;
    }

    private static Step step(StepType type, String id, TradeOfferSnapshot offer, long wake, String detail) {
        return new Step(type, id, offer, wake, null, null, -1, detail);
    }

    private static Step fail(VillagerTradeOutcome.Status status, FailureReason reason, int cheapest, String detail) {
        return new Step(StepType.FAIL, null, null, 0L, status, reason, cheapest, detail);
    }

    public void setRerollVerdict(String id, LecternSafetyPolicy.Verdict verdict) {
        require(id).setRerollVerdict(verdict);
    }

    /** Called by the task when it begins a reroll cycle (counts against the limit exactly once per cycle). */
    public void recordRerollStarted(String id) {
        require(id);
        rerollsStarted++;
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}

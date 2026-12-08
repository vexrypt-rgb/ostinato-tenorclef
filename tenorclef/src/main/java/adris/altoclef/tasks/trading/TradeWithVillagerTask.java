package adris.altoclef.tasks.trading;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.ResourceTask;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasks.movement.GetToEntityTask;
import adris.altoclef.tasks.movement.PickupDroppedItemTask;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.ItemComponentReader;
import adris.altoclef.util.ItemComponentSpec;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.helpers.StorageHelper;
import adris.altoclef.util.slots.CursorSlot;
import adris.altoclef.util.slots.MerchantSlot;
import adris.altoclef.util.slots.Slot;
import adris.altoclef.util.time.TimerGame;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.passive.MerchantEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.MerchantScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Acquires an exact item (including enchantment/component requirements and an optional total
 * emerald budget cap) from villagers using ordinary player actions only.
 * <p>
 * Wave 2: the task surveys reachable merchants within {@link VillagerTradeOptions#searchRadius()}, lets
 * {@link VillagerTradePlanner} pick the cheapest eligible one, optionally waits (bounded, no polling) for a
 * sold-out best merchant to restock, and - only when the order opts in with {@code reroll=<n>} - breaks and
 * replaces the lectern of an unlocked novice librarian to regenerate its offers. Every purchase still goes
 * through the Phase 1.1 reconcile / live recheck / single-click commit path below.
 * <p>
 * Key safety invariants:
 * <ul>
 *     <li>Reconciles observable inventory FIRST on every tick and after any interruption so a
 *         completed trade is never duplicated.</li>
 *     <li>Inspects actual merchant offers, validating exact output components, remaining uses,
 *         all required inputs (costA and optional costB), and remaining emerald budget.</li>
 *     <li>Rechecks the live offer, displayed output slot, payment slots, and remaining emerald
 *         budget immediately before committing a single trade via normal left-click ({@code PICKUP})
 *         on {@link MerchantSlot#OUTPUT_SLOT}.</li>
 *     <li>Confirms actual output arrival and emerald debit before finishing, and reports specific,
 *         actionable {@link VillagerTradeOutcome} + {@link FailureReason} results to parent goals.</li>
 * </ul>
 */
public class TradeWithVillagerTask extends ResourceTask {

    // The follow goal settles about 0.7 block beyond this distance, and the server only accepts a click within 3 blocks.
    private static final double INTERACT_APPROACH_DISTANCE = 1.5;
    private static final double DROPPED_OUTPUT_RECOVERY_RANGE = 6.0;
    private static final long OFFERS_POPULATE_WAIT_TICKS = 30L;
    private static final long OPEN_WAIT_TICKS = 20L;
    private static final long SELECT_SYNC_WAIT_TICKS = 20L;
    private static final int MAX_RE_EVALUATES = 4;

    private final ItemTarget target;
    private final VillagerTradeRequest request;
    private final VillagerTradeSession session;

    private final TimerGame interactCooldown = new TimerGame(0.4);
    private final TimerGame slotActionTimer = new TimerGame(0.15);

    private enum Phase { DECIDE, INSPECT, TRADE, WAIT, REROLL, RESTORE }

    private static final long RESTORE_TIMEOUT_TICKS = 2400L;
    private static final int MAX_OPEN_FAILURES_PER_MERCHANT = 3;
    private static final long OPEN_RETRY_BACKOFF_TICKS = 40L;
    private final Map<String, Integer> openFailures = new LinkedHashMap<>();

    private final VillagerTradePlanner planner;
    private Phase phase = Phase.DECIDE;
    private String activeMerchantId = null;
    private String screenMerchantId = null;
    private long wakeTick = -1L;

    private LecternRerollCycle cycle = null;
    private BlockPos rerollLecternPos = null;
    private String rerollLecternFacing = "";
    private boolean cycleResumePending = false;
    private boolean rerollGuardsActive = false;
    private Task rerollSubTask = null;
    private LecternRerollCycle.Command rerollSubTaskCommand = null;

    private WorkstationRestoreLedger.Entry restoreEntry = null;
    private long restoreStartTick = -1L;

    private TradeOfferSnapshot plannedOffer = null;
    private long openSentTick = -1L;
    private long screenOpenedTick = -1L;
    private long selectSentTick = -1L;
    private int reEvaluateCount = 0;

    private boolean behaviourPushed = false;
    private boolean suspending = false;

    public TradeWithVillagerTask(ItemTarget target) {
        super(target);
        if (target == null || target.isEmpty()) {
            throw new IllegalArgumentException("TradeWithVillagerTask requires a non-empty ItemTarget");
        }
        this.target = target;
        Item primaryItem = target.getMatches()[0];
        String outputId = ItemComponentReader.itemId(primaryItem);
        if (outputId.isEmpty() && target.isCatalogueItem()) {
            outputId = VillagerTradeRequest.normalizeItemId(target.getCatalogueName());
        }
        ItemComponentSpec spec = target.getComponentSpec() != null ? target.getComponentSpec() : ItemComponentSpec.EMPTY;
        this.request = new VillagerTradeRequest(
                outputId,
                spec,
                target.getTargetCount(),
                target.getMaxEmeraldCost(),
                target.getPreferredMerchantId(),
                target.getTradeOptions());
        this.session = new VillagerTradeSession(request);
        this.planner = new VillagerTradePlanner(request, this::resolveRerollVerdict);
    }

    public VillagerTradeRequest getRequest() {
        return request;
    }

    public VillagerTradeOutcome getOutcome() {
        return session.outcome();
    }

    /** Exposed for tests and diagnostics: the multi-merchant survey/selection state. */
    public VillagerTradePlanner getPlanner() {
        return planner;
    }

    /** Exposed for tests and diagnostics: returns the persistent order/reconciliation ledger. */
    public VillagerTradeSession getSession() {
        return session;
    }

    @Override
    public boolean isFinished() {
        if (session.isTerminal()) {
            return true;
        }
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getPlayer() == null) {
            return false;
        }
        // Only declare finished if we have no commit in flight, cursor has no matching target,
        // and observable inventory meets the exact target count.
        if (session.isCommitInFlight()) {
            return false;
        }
        ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
        if (target.matches(cursor)) {
            return false;
        }
        int invCount = StorageHelper.countMatchingInventory(mod, target, false);
        if (invCount >= session.targetTotalCount()) {
            TradeInventorySnapshot snap = snapshotInventory(mod, null);
            session.reconcile(snap, BotClientBridge.tickCount());
            if (session.outcome().isSuccess()) {
                succeed();
                return true;
            }
        }
        return false;
    }

    /**
     * Preserves order baseline, emerald spend ledger, and in-flight commit evidence across
     * {@code SingleTaskChain} interrupt -> reset -> resume cycles so completed trades are never duplicated.
     */
    @Override
    public void reset() {
        super.reset();
        resetTransientInteractionState();
    }

    private void resetTransientInteractionState() {
        plannedOffer = null;
        openSentTick = -1L;
        screenOpenedTick = -1L;
        selectSentTick = -1L;
        reEvaluateCount = 0;
        screenMerchantId = null;
        rerollSubTask = null;
        rerollSubTaskCommand = null;
        if (cycle != null && !cycle.isTerminal()) {
            cycleResumePending = true;
        }
        interactCooldown.forceElapse();
        slotActionTimer.forceElapse();
    }

    @Override
    public void interrupt(Task interruptTask) {
        suspending = true;
        try {
            super.interrupt(interruptTask);
        } finally {
            suspending = false;
        }
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null && !behaviourPushed) {
            mod.getBehaviour().push();
            behaviourPushed = true;
            mod.getBehaviour().addProtectedItems(Items.EMERALD, Items.BOOK, Items.ENCHANTED_BOOK, Items.LECTERN);
            mod.getBehaviour().addProtectedItems(target.getMatches());
        }
        resetTransientInteractionState();
        if (mod != null && mod.getPlayer() != null) {
            session.initBaselineIfNeeded(snapshotInventory(mod, null));
            if (restoreEntry == null && cycle == null) {
                // A previous order was cancelled mid-reroll: put the lectern back before doing anything else.
                for (WorkstationRestoreLedger.Entry entry : WorkstationRestoreLedger.pendingFor(VillagerWorld.worldKey(mod))) {
                    restoreEntry = entry;
                    restoreStartTick = -1L;
                    phase = Phase.RESTORE;
                    Debug.logMessage("VillagerTrade: restoring lectern removed by an earlier cancelled reroll at "
                            + entry.x() + "," + entry.y() + "," + entry.z());
                    break;
                }
            }
        }
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef mod = AltoClef.getInstance();
        if (rerollGuardsActive && mod != null) {
            mod.getBehaviour().pop();
            rerollGuardsActive = false;
        }
        if (behaviourPushed && mod != null) {
            mod.getBehaviour().pop();
            behaviourPushed = false;
        }
        if (StorageHelper.isMerchantOpen()) {
            StorageHelper.closeScreen();
        }
        if (!suspending && !session.isTerminal()) {
            TradeInventorySnapshot snap = (mod != null && mod.getPlayer() != null)
                    ? snapshotInventory(mod, null) : null;
            session.markCancelled(snap, "cancelled by stop/interrupt");
            if (cycle != null && !cycle.isTerminal() && rerollLecternPos != null) {
                Debug.logWarning("VillagerTrade cancelled mid-reroll (phase " + cycle.phase() + "): lectern at "
                        + rerollLecternPos.toShortString() + (cycle.lecternWasBroken()
                        ? " is removed and held in the inventory; the next villager order restores it first"
                        : " was never broken"));
            }
        }
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getPlayer() == null) {
            return null;
        }
        if (session.isTerminal()) {
            syncTerminalTaskResult();
            return null;
        }

        long tick = BotClientBridge.tickCount();
        MerchantScreenHandler merchantHandler = getOpenMerchantHandler(mod);
        if (merchantHandler == null) {
            screenOpenedTick = -1L;
            plannedOffer = null;
            selectSentTick = -1L;
            screenMerchantId = null;
        } else if (screenOpenedTick < 0) {
            screenOpenedTick = tick;
        }

        TradeInventorySnapshot invSnap = snapshotInventory(mod, plannedOffer);

        // Step 1: ALWAYS reconcile observable inventory FIRST before approaching, opening, or buying.
        VillagerTradeSession.ReconcileResult rec = session.reconcile(invSnap, tick);
        switch (rec.action()) {
            case ALREADY_COMPLETE -> {
                if (StorageHelper.isMerchantOpen()) {
                    StorageHelper.closeScreen();
                }
                Debug.logMessage("VillagerTrade COMPLETE: " + session.outcome());
                setDebugState("Trade complete: " + session.outcome().detail());
                succeed();
                return null;
            }
            case DEPOSIT_CURSOR -> {
                setDebugState("Depositing trade output from cursor");
                depositCursorIntoInventory(mod);
                return null;
            }
            case PICKUP_DROPPED_OUTPUT -> {
                if (StorageHelper.isMerchantOpen()) {
                    StorageHelper.closeScreen();
                }
                Optional<ItemEntity> dropped = findNearbyMatchingDrop(mod);
                if (dropped.isPresent()) {
                    setDebugState("Picking up dropped trade output");
                    return new GetToEntityTask(dropped.get(), 0.5);
                }
                setDebugState("Waiting for dropped output");
                return null;
            }
            case WAIT_CONFIRM -> {
                setDebugState("Confirming trade outcome: " + rec.detail());
                return null;
            }
            case COMMIT_CONFIRMED_CONTINUE -> {
                Debug.logMessage("VillagerTrade progress: " + rec.detail());
                plannedOffer = null;
                selectSentTick = -1L;
                session.resetSelectAttempts();
                if (activeMerchantId != null) {
                    // The purchase changed this merchant's stock and XP: look at it again before buying more.
                    planner.recordTradeSucceeded(activeMerchantId);
                    phase = Phase.INSPECT;
                }
            }
            case RETRY_NO_EFFECT -> {
                Debug.logWarning("VillagerTrade retry: " + rec.detail());
                plannedOffer = null;
                selectSentTick = -1L;
                session.resetSelectAttempts();
            }
            case FAILED -> {
                return terminateWithSessionFailure();
            }
            case PROCEED -> {
                // Proceed to trade flow.
            }
        }

        return switch (phase) {
            case RESTORE -> tickRestore(mod, tick);
            case DECIDE -> tickDecide(mod, invSnap, tick);
            case WAIT -> tickWait(mod, tick);
            case REROLL -> tickReroll(mod, invSnap, tick);
            case INSPECT, TRADE -> tickVisit(mod, merchantHandler, invSnap, tick);
        };
    }

    // ---------------------------------------------------------------- survey & decision

    private Task tickDecide(AltoClef mod, TradeInventorySnapshot invSnap, long tick) {
        closeMerchantScreenIfOpen();
        refreshSurvey(mod);
        VillagerTradePlanner.Step step = planner.next(invSnap, session.emeraldsSpent(), tick);
        switch (step.type()) {
            case INSPECT -> {
                beginVisit(step.merchantId(), Phase.INSPECT);
                setDebugState(step.detail());
            }
            case TRADE -> {
                Debug.logMessage("VillagerTrade: " + step.detail());
                planner.recordTradeAttempt(step.merchantId());
                beginVisit(step.merchantId(), Phase.TRADE);
                setDebugState(step.detail());
            }
            case WAIT_RESTOCK -> {
                if (phase != Phase.WAIT) {
                    Debug.logMessage("VillagerTrade: " + step.detail());
                }
                activeMerchantId = step.merchantId();
                wakeTick = step.wakeTick();
                phase = Phase.WAIT;
            }
            case REROLL -> {
                Debug.logMessage("VillagerTrade: " + step.detail());
                startReroll(mod, step.merchantId(), tick);
            }
            case FAIL -> {
                session.fail(step.failStatus(), step.failReason(), step.detail(), invSnap, step.cheapestSeen());
                return terminateWithSessionFailure();
            }
        }
        return null;
    }

    private void beginVisit(String merchantId, Phase next) {
        activeMerchantId = merchantId;
        phase = next;
        openSentTick = -1L;
        plannedOffer = null;
        selectSentTick = -1L;
        reEvaluateCount = 0;
        session.resetOpenAttempts();
        session.resetSelectAttempts();
    }

    /** Offers every merchant in range (nearest first) to the planner; the planner caps and filters. */
    private void refreshSurvey(AltoClef mod) {
        double radius = request.options().searchRadius();
        double radiusSq = radius * radius;
        List<MerchantEntity> found = new ArrayList<>();
        for (Entity entity : BotClientBridge.entities()) {
            if (entity instanceof MerchantEntity m && m.isAlive() && !m.isBaby()) {
                if (request.hasPreferredMerchant() && !VillagerWorld.matchesPreferredId(m, request.preferredMerchantId())) {
                    continue;
                }
                if (m.squaredDistanceTo(mod.getPlayer()) <= radiusSq) {
                    found.add(m);
                }
            }
        }
        found.sort(Comparator.comparingDouble(m -> m.squaredDistanceTo(mod.getPlayer())));
        if (found.isEmpty() && planner.merchants().isEmpty()) {
            StringBuilder around = new StringBuilder();
            for (MerchantEntity v : VillagerWorld.allVillagers()) {
                around.append(VillagerWorld.id(v), 0, 8).append('/').append(VillagerWorld.profession(v)).append('@')
                        .append(Math.round(Math.sqrt(v.squaredDistanceTo(mod.getPlayer())))).append(' ');
            }
            Debug.logHarness("VillagerTrade survey found no merchant (wanted "
                    + (request.hasPreferredMerchant() ? request.preferredMerchantId() : "any") + ", radius " + radius
                    + "); villagers known to the client: " + (around.length() == 0 ? "none" : around));
        }
        for (MerchantEntity m : found) {
            MerchantRecord rec = planner.observe(VillagerWorld.id(m), VillagerWorld.label(m),
                    Math.sqrt(m.squaredDistanceTo(mod.getPlayer())), VillagerWorld.profession(m), VillagerWorld.level(m));
            if (rec != null && !rec.isInspected() && !mod.getEntityTracker().isEntityReachable(m)) {
                planner.markUnreachable(rec.id(), "no reachable path");
            }
        }
    }

    // ---------------------------------------------------------------- restock wait

    private Task tickWait(AltoClef mod, long tick) {
        closeMerchantScreenIfOpen();
        if (tick >= wakeTick) {
            phase = Phase.DECIDE;
            return null;
        }
        MerchantRecord rec = activeMerchantId != null ? planner.merchant(activeMerchantId) : null;
        setDebugState("Waiting for " + (rec != null ? rec.label() : "merchant") + " to restock ("
                + (wakeTick - tick) + " ticks until recheck)");
        return null;
    }

    // ---------------------------------------------------------------- visit: approach, open, inspect or trade

    private Task tickVisit(AltoClef mod, MerchantScreenHandler handler, TradeInventorySnapshot invSnap, long tick) {
        MerchantEntity merchant = VillagerWorld.find(activeMerchantId);
        if (merchant == null || merchant.isBaby()) {
            closeMerchantScreenIfOpen();
            planner.markUnreachable(activeMerchantId, "villager no longer visible");
            phase = Phase.DECIDE;
            return null;
        }
        if (handler == null) {
            return tickApproachAndOpen(mod, merchant, invSnap, tick);
        }
        if (!activeMerchantId.equals(screenMerchantId)) {
            // A screen we did not open for this visit (stale or foreign): close and start the visit properly.
            closeMerchantScreenIfOpen();
            return null;
        }
        return tickMerchantScreen(mod, handler, invSnap, tick);
    }

    private Task tickApproachAndOpen(AltoClef mod, MerchantEntity merchant, TradeInventorySnapshot invSnap, long tick) {
        if (openSentTick >= 0 && (tick - openSentTick) < OPEN_WAIT_TICKS) {
            setDebugState("Waiting for merchant screen");
            return null;
        }

        // The server accepts entity interaction within 3 blocks (plus a little hitbox slack): click only inside that.
        double reach = Math.min(mod.getModSettings().getEntityReachRange(), 3.0);
        double distSq = merchant.squaredDistanceTo(mod.getPlayer());
        boolean inRange = mod.getControllerExtras().inRange(merchant) && distSq <= reach * reach;
        if (!inRange) {
            openSentTick = -1L;
            if (tick % 20 == 0) {
                Debug.logHarness("VillagerTrade approach " + VillagerWorld.label(merchant) + " dist=" + String.format("%.2f", Math.sqrt(distSq))
                        + " reach=" + reach + " villager=" + merchant.getBlockPos().toShortString()
                        + " player=" + mod.getPlayer().getBlockPos().toShortString() + " extrasInRange=" + mod.getControllerExtras().inRange(merchant)
                        + " pathing=" + mod.getClientBaritone().getPathingBehavior().isPathing());
            }
            setDebugState("Approaching villager");
            return new GetToEntityTask(merchant, INTERACT_APPROACH_DISTANCE);
        }

        // Close any unrelated open screen before interacting with the villager.
        if (!StorageHelper.isPlayerInventoryOpen() && !StorageHelper.isMerchantOpen()) {
            StorageHelper.closeScreen();
        }

        // Ordinary player action: stop movement if safe, de-equip right-click items, look at villager, right-click.
        if (mod.getClientBaritone().getPathingBehavior().isPathing()
                && mod.getClientBaritone().getPathingBehavior().isSafeToCancel()) {
            mod.getClientBaritone().getPathingBehavior().cancelEverything();
        }
        mod.getSlotHandler().forceDeequipRightClickableItem();
        LookHelper.lookAt(mod, merchant.getEyePos());

        if (!interactCooldown.elapsed()) {
            setDebugState("Preparing to open villager trade screen");
            return null;
        }

        if (!session.recordOpenAttempt()) {
            String why = "failed to open merchant screen after " + (session.openAttempts() - 1) + " attempt(s)";
            Debug.logWarning("VillagerTrade: " + VillagerWorld.label(merchant) + ": " + why);
            int failures = openFailures.merge(activeMerchantId, 1, Integer::sum);
            if (failures >= MAX_OPEN_FAILURES_PER_MERCHANT) {
                planner.markUnreachable(activeMerchantId, why);
                phase = Phase.DECIDE;
            } else {
                // A villager that was walking or turning can swallow the clicks: back off briefly, then look again.
                wakeTick = tick + OPEN_RETRY_BACKOFF_TICKS;
                phase = Phase.WAIT;
            }
            return null;
        }

        interactCooldown.reset();
        openSentTick = tick;
        screenMerchantId = activeMerchantId;
        Debug.logHarness("VillagerTrade open attempt " + session.openAttempts() + " " + VillagerWorld.label(merchant)
                + " dist=" + String.format("%.2f", Math.sqrt(distSq)) + " reach=" + reach + " villager=" + merchant.getBlockPos().toShortString()
                + " player=" + mod.getPlayer().getBlockPos().toShortString() + " sleeping=" + merchant.isSleeping()
                + " heldItem=" + mod.getPlayer().getMainHandStack().getItem());
        setDebugState("Opening villager merchant screen");
        mod.getController().interactEntity(mod.getPlayer(), merchant, Hand.MAIN_HAND);
        return null;
    }

    private Task tickMerchantScreen(AltoClef mod,
                                    MerchantScreenHandler handler,
                                    TradeInventorySnapshot invSnap,
                                    long tick) {
        List<TradeOfferSnapshot> offers = snapshotOffers(mod, handler);

        // Wait briefly for SetTradeOffersS2CPacket / ClientboundMerchantOffersPacket right after opening.
        if (offers.isEmpty()) {
            if (screenOpenedTick >= 0 && (tick - screenOpenedTick) < OFFERS_POPULATE_WAIT_TICKS) {
                setDebugState("Waiting for villager offers");
                return null;
            }
            // A merchant with no offers is a result, not an error: the planner reports it per merchant.
            return finishVisit(mod, handler, offers, tick, "merchant screen opened with no trade offers");
        }

        if (phase == Phase.INSPECT) {
            return finishVisit(mod, handler, offers, tick, "inspected");
        }

        // If we haven't selected an offer yet, inspect all offers and choose the best valid one.
        if (plannedOffer == null) {
            VillagerTradePolicy.OfferEvaluation eval = VillagerTradePolicy.evaluateOffers(
                    request, offers, invSnap, session.emeraldsSpent());
            if (eval.decision() != VillagerTradePolicy.OfferEvaluation.Decision.SELECT_OFFER) {
                return finishVisit(mod, handler, offers, tick, "live offers no longer buyable: " + eval.detail());
            }

            if (!session.recordSelectAttempt()) {
                session.fail(
                        VillagerTradeOutcome.Status.INTERACTION_FAILED,
                        FailureReason.TIMEOUT,
                        "failed to select and populate trade offer after bounded retries",
                        invSnap,
                        eval.cheapestSeenEmeraldCost());
                return terminateWithSessionFailure();
            }

            plannedOffer = eval.selectedOffer();
            selectSentTick = tick;
            selectOfferOnMerchant(handler, plannedOffer.offerIndex());
            setDebugState("Selecting offer #" + plannedOffer.offerIndex() + " (" + plannedOffer.emeraldCost() + " emeralds)");
            return null;
        }

        // Wait at least 1 tick after sending SelectTrade so server sync updates slots 0, 1, 2.
        if (tick <= selectSentTick) {
            setDebugState("Waiting for trade slot sync");
            return null;
        }

        // Recheck live offer at index, displayed output slot, payment slots, and remaining budget BEFORE committing.
        TradeOfferSnapshot liveAtIndex = (plannedOffer.offerIndex() >= 0 && plannedOffer.offerIndex() < offers.size())
                ? offers.get(plannedOffer.offerIndex()) : null;

        ItemStack slot0 = StorageHelper.getItemStackInSlot(MerchantSlot.INPUT_SLOT_1);
        ItemStack slot1 = StorageHelper.getItemStackInSlot(MerchantSlot.INPUT_SLOT_2);
        ItemStack displayedResult = StorageHelper.getItemStackInSlot(MerchantSlot.OUTPUT_SLOT);

        boolean paymentsSatisfy = liveAtIndex != null
                && offerSatisfiedByPaymentSlots(handler, liveAtIndex.offerIndex(), slot0, slot1);

        VillagerTradePolicy.PreCommitCheck preCheck = VillagerTradePolicy.recheckBeforeCommit(
                request,
                plannedOffer,
                liveAtIndex,
                ItemComponentReader.itemId(displayedResult),
                displayedResult.getCount(),
                ItemComponentReader.readEnchantments(displayedResult),
                paymentsSatisfy,
                invSnap,
                session.targetTotalCount(),
                session.emeraldsSpent());

        switch (preCheck.decision()) {
            case ALREADY_COMPLETE -> {
                session.reconcile(invSnap, tick);
                if (StorageHelper.isMerchantOpen()) {
                    StorageHelper.closeScreen();
                }
                succeed();
                return null;
            }
            case OVER_BUDGET, SOLD_OUT, INVENTORY_FULL -> {
                // Nothing was bought. Hand the fresh live offers to the planner: it falls back to another
                // merchant, waits, or reports the specific exhaustion (over-budget / sold-out / inventory-full).
                return finishVisit(mod, handler, offers, tick, "pre-commit recheck: " + preCheck.detail());
            }
            case RE_EVALUATE -> {
                reEvaluateCount++;
                Debug.logWarning("VillagerTrade pre-commit recheck triggered re-evaluation: " + preCheck.detail());
                plannedOffer = null;
                selectSentTick = -1L;
                if (reEvaluateCount > MAX_RE_EVALUATES) {
                    session.fail(VillagerTradeOutcome.Status.INTERACTION_FAILED,
                            FailureReason.WORLD_CHANGED,
                            "offer changed repeatedly before commit: " + preCheck.detail(),
                            invSnap,
                            -1);
                    return terminateWithSessionFailure();
                }
                return null;
            }
            case WAIT_SYNC -> {
                if ((tick - selectSentTick) >= SELECT_SYNC_WAIT_TICKS) {
                    // Retry selection once if autofill/sync didn't populate slots.
                    Debug.logWarning("VillagerTrade sync timeout for offer #" + plannedOffer.offerIndex() + "; re-evaluating");
                    plannedOffer = null;
                    selectSentTick = -1L;
                } else {
                    setDebugState("Waiting for merchant payment/output sync");
                }
                return null;
            }
            case COMMIT -> {
                // Ensure cursor is empty before left-clicking OUTPUT_SLOT so PICKUP executes strictly ONE trade.
                ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
                if (!cursor.isEmpty()) {
                    setDebugState("Clearing cursor before committing trade");
                    depositCursorIntoInventory(mod);
                    return null;
                }
                if (!slotActionTimer.elapsed() || !mod.getSlotHandler().canDoSlotAction()) {
                    setDebugState("Waiting slot cooldown before commit");
                    return null;
                }
                // Snapshot pre-commit inventory state IMMEDIATELY before clicking OUTPUT_SLOT.
                TradeInventorySnapshot preCommitSnap = snapshotInventory(mod, liveAtIndex);
                session.recordCommitStarted(preCommitSnap, liveAtIndex, tick);
                slotActionTimer.reset();
                setDebugState("Committing trade for " + request.describeTarget());
                mod.getSlotHandler().clickSlot(MerchantSlot.OUTPUT_SLOT, 0, SlotActionType.PICKUP);
                return null;
            }
        }
        return null;
    }

    /**
     * Records what the open merchant screen shows (offers, trader XP/level, workstation access) with the planner,
     * closes the screen (returning any auto-filled payment slots to the inventory) and goes back to deciding.
     */
    private Task finishVisit(AltoClef mod,
                             MerchantScreenHandler handler,
                             List<TradeOfferSnapshot> offers,
                             long tick,
                             String why) {
        MerchantEntity merchant = VillagerWorld.find(activeMerchantId);
        boolean workstation = merchant != null && VillagerWorld.hasWorkstationAccess(mod, merchant);
        int xp = VillagerWorld.traderXp(handler);
        int level = VillagerWorld.traderLevel(handler);
        planner.recordInspection(activeMerchantId, offers, xp, level, workstation, tick);
        if (phase == Phase.TRADE) {
            planner.recordTradeAborted(activeMerchantId);
        }
        MerchantRecord rec = planner.merchant(activeMerchantId);
        Debug.logInternal("VillagerTrade survey " + (rec != null ? rec.label() : activeMerchantId) + " xp=" + xp
                + " level=" + level + " workstation=" + workstation + " (" + why + "): " + offers);
        plannedOffer = null;
        selectSentTick = -1L;
        closeMerchantScreenIfOpen();
        phase = Phase.DECIDE;
        return null;
    }

    private void closeMerchantScreenIfOpen() {
        if (StorageHelper.isMerchantOpen()) {
            StorageHelper.closeScreen();
        }
        screenMerchantId = null;
    }

    // ---------------------------------------------------------------- reroll

    private LecternSafetyPolicy.Verdict resolveRerollVerdict(MerchantRecord rec) {
        AltoClef mod = AltoClef.getInstance();
        MerchantEntity m = VillagerWorld.find(rec.id());
        if (mod == null || m == null) {
            return LecternSafetyPolicy.Verdict.unsafe(rec.label() + " is not visible");
        }
        List<LecternSafetyPolicy.Neighbor> others = new ArrayList<>();
        for (MerchantEntity other : VillagerWorld.allVillagers()) {
            String otherId = VillagerWorld.id(other);
            if (otherId.equals(rec.id())) {
                continue;
            }
            MerchantRecord known = planner.merchant(otherId);
            others.add(new LecternSafetyPolicy.Neighbor(otherId, VillagerWorld.label(other),
                    VillagerWorld.positionOf(other), known != null && known.isLocked()));
        }
        return LecternSafetyPolicy.evaluate(rec, VillagerWorld.positionOf(m),
                VillagerWorld.lecternsNear(mod, m, 6), others);
    }

    private void startReroll(AltoClef mod, String merchantId, long tick) {
        MerchantRecord rec = planner.merchant(merchantId);
        LecternSafetyPolicy.Verdict verdict = rec != null ? rec.rerollVerdict() : null;
        if (verdict == null || !verdict.safe()) {
            phase = Phase.DECIDE;
            return;
        }
        activeMerchantId = merchantId;
        rerollLecternPos = new BlockPos(verdict.x(), verdict.y(), verdict.z());
        rerollLecternFacing = VillagerWorld.lecternFacing(mod, rerollLecternPos);
        cycle = new LecternRerollCycle();
        cycleResumePending = false;
        planner.recordRerollStarted(merchantId);
        WorkstationRestoreLedger.markBroken(new WorkstationRestoreLedger.Entry(
                VillagerWorld.worldKey(mod), verdict.x(), verdict.y(), verdict.z(), VillagerWorld.LECTERN_BLOCK_ID, merchantId,
                rerollLecternFacing));
        phase = Phase.REROLL;
    }

    private void ensureRerollGuards(AltoClef mod) {
        if (rerollGuardsActive || rerollLecternPos == null) {
            return;
        }
        final BlockPos only = rerollLecternPos;
        mod.getBehaviour().push();
        // The reroll may break and place exactly one block: the lectern it was cleared to replace.
        mod.getBehaviour().avoidBlockBreaking(p -> !p.equals(only));
        mod.getBehaviour().avoidBlockPlacing(p -> !p.equals(only));
        mod.getBehaviour().addProtectedItems(Items.LECTERN);
        rerollGuardsActive = true;
    }

    private void releaseRerollGuards(AltoClef mod) {
        if (rerollGuardsActive) {
            mod.getBehaviour().pop();
            rerollGuardsActive = false;
        }
        rerollSubTask = null;
        rerollSubTaskCommand = null;
    }

    private int lecternItemCount(AltoClef mod) {
        return mod.getItemStorage().getItemCount(Items.LECTERN);
    }

    private Task tickReroll(AltoClef mod, TradeInventorySnapshot invSnap, long tick) {
        closeMerchantScreenIfOpen();
        if (cycle == null || rerollLecternPos == null) {
            phase = Phase.DECIDE;
            return null;
        }
        ensureRerollGuards(mod);
        if (cycleResumePending) {
            cycle.onResume(tick);
            cycleResumePending = false;
        }
        MerchantEntity villager = VillagerWorld.find(activeMerchantId);
        LecternRerollCycle.Observation obs = new LecternRerollCycle.Observation(
                VillagerWorld.isLecternAt(mod, rerollLecternPos),
                lecternItemCount(mod),
                villager == null ? null : VillagerWorld.profession(villager),
                VillagerWorld.villagerOccupies(rerollLecternPos),
                VillagerWorld.playerOccupies(mod, rerollLecternPos));
        LecternRerollCycle.Decision d = cycle.step(obs, tick);
        if (tick % 40 == 0) {
            Debug.logHarness("VillagerTrade reroll " + cycle.phase() + ": " + d.command() + " lecternBlock=" + obs.lecternPresent()
                    + " lecternItems=" + obs.lecternItems() + " spotOccupied=" + obs.spotOccupied()
                    + " villager=" + (villager == null ? "none" : villager.getBlockPos().toShortString())
                    + " player=" + mod.getPlayer().getBlockPos().toShortString()
                    + " lectern=" + rerollLecternPos.toShortString()
                    + " builderActive=" + mod.getClientBaritone().getBuilderProcess().isActive()
                    + " droppedLecterns=" + mod.getEntityTracker().getDroppedItems().stream()
                    .filter(e -> e.getStack().getItem() == Items.LECTERN)
                    .map(e -> e.getBlockPos().toShortString() + (e.isAlive() ? "" : "(dead)")).toList()
                    + " subTask=" + (rerollSubTask == null ? "none" : rerollSubTask.getClass().getSimpleName()));
        }
        if (obs.lecternPresent()) {
            WorkstationRestoreLedger.markRestored(VillagerWorld.worldKey(mod),
                    rerollLecternPos.getX(), rerollLecternPos.getY(), rerollLecternPos.getZ());
        } else {
            WorkstationRestoreLedger.markBroken(new WorkstationRestoreLedger.Entry(VillagerWorld.worldKey(mod),
                    rerollLecternPos.getX(), rerollLecternPos.getY(), rerollLecternPos.getZ(),
                    VillagerWorld.LECTERN_BLOCK_ID, activeMerchantId, rerollLecternFacing));
        }
        setDebugState("Reroll " + planner.rerollsStarted() + "/" + request.options().maxRerolls() + ": " + d.detail());

        switch (d.command()) {
            case DONE -> {
                Debug.logMessage("VillagerTrade reroll #" + planner.rerollsStarted() + " complete: " + d.detail());
                planner.recordRerollFinished(activeMerchantId);
                releaseRerollGuards(mod);
                cycle = null;
                rerollLecternPos = null;
                phase = Phase.DECIDE;
                return null;
            }
            case FAIL -> {
                Debug.logWarning("VillagerTrade reroll failed: " + d.detail());
                releaseRerollGuards(mod);
                session.fail(VillagerTradeOutcome.Status.REROLL_FAILED, FailureReason.PRECONDITION_FAILED,
                        "reroll-failed: " + d.detail() + (d.workstationPresent() ? "" : " [workstation NOT restored]"),
                        invSnap, -1);
                return terminateWithSessionFailure();
            }
            case WAIT -> {
                rerollSubTask = null;
                rerollSubTaskCommand = null;
                return null;
            }
            default -> {
                if (rerollSubTask == null || rerollSubTaskCommand != d.command()) {
                    rerollSubTaskCommand = d.command();
                    BlockPos away = d.command() == LecternRerollCycle.Command.STEP_AWAY
                            ? VillagerWorld.standableNeighbor(mod, rerollLecternPos, VillagerWorld.directionByName(rerollLecternFacing)) : null;
                    rerollSubTask = switch (d.command()) {
                        case STEP_AWAY -> away != null ? new GetToBlockTask(away, false) : null;
                        case BREAK -> new DestroyBlockTask(rerollLecternPos);
                        case PICKUP -> new PickupDroppedItemTask(new ItemTarget(Items.LECTERN, 1), false);
                        default -> new PlaceHeldBlockTask(rerollLecternPos, net.minecraft.block.Blocks.LECTERN, Items.LECTERN,
                                VillagerWorld.directionByName(rerollLecternFacing));
                    };
                }
                if (rerollSubTask == null) {
                    // STEP_AWAY with no free neighbour: let the cycle's own place timeout end it cleanly.
                    rerollSubTaskCommand = null;
                }
                return rerollSubTask;
            }
        }
    }

    private Task tickRestore(AltoClef mod, long tick) {
        closeMerchantScreenIfOpen();
        if (restoreEntry == null) {
            phase = Phase.DECIDE;
            return null;
        }
        BlockPos pos = new BlockPos(restoreEntry.x(), restoreEntry.y(), restoreEntry.z());
        if (restoreStartTick < 0) {
            restoreStartTick = tick;
        }
        if (VillagerWorld.isLecternAt(mod, pos)) {
            // The workstation is back. Give its villager time to rebind before the order looks at it again.
            MerchantEntity owner = VillagerWorld.find(restoreEntry.merchantId());
            boolean waitingForRebind = owner != null && !VillagerWorld.profession(owner).equals(MerchantRecord.PROFESSION_LIBRARIAN)
                    && tick - restoreStartTick <= RESTORE_TIMEOUT_TICKS;
            if (waitingForRebind) {
                releaseRerollGuards(mod);
                setDebugState("Lectern restored; waiting for " + VillagerWorld.label(owner) + " to rebind");
                return null;
            }
            WorkstationRestoreLedger.markRestored(restoreEntry.worldKey(), restoreEntry.x(), restoreEntry.y(), restoreEntry.z());
            Debug.logMessage("VillagerTrade: lectern at " + pos.toShortString() + " is back in place");
            restoreEntry = null;
            releaseRerollGuards(mod);
            phase = Phase.DECIDE;
            return null;
        }
        if (lecternItemCount(mod) <= 0 || tick - restoreStartTick > RESTORE_TIMEOUT_TICKS) {
            Debug.logWarning("VillagerTrade: could not restore lectern at " + pos.toShortString()
                    + (lecternItemCount(mod) <= 0 ? " (no lectern item in inventory)" : " (timed out)")
                    + "; continuing the order");
            WorkstationRestoreLedger.markRestored(restoreEntry.worldKey(), restoreEntry.x(), restoreEntry.y(), restoreEntry.z());
            restoreEntry = null;
            releaseRerollGuards(mod);
            phase = Phase.DECIDE;
            return null;
        }
        rerollLecternPos = pos;
        rerollLecternFacing = restoreEntry.facing();
        ensureRerollGuards(mod);
        if (VillagerWorld.playerOccupies(mod, pos)) {
            BlockPos away = VillagerWorld.standableNeighbor(mod, pos, VillagerWorld.directionByName(rerollLecternFacing));
            if (away != null) {
                setDebugState("Stepping out of the lectern spot at " + pos.toShortString());
                return new GetToBlockTask(away, false);
            }
        }
        if (VillagerWorld.villagerOccupies(pos)) {
            setDebugState("Waiting for a villager to leave the lectern spot at " + pos.toShortString());
            return null;
        }
        setDebugState("Restoring lectern at " + pos.toShortString());
        return new PlaceHeldBlockTask(pos, net.minecraft.block.Blocks.LECTERN, Items.LECTERN,
                VillagerWorld.directionByName(rerollLecternFacing));
    }

    private Task terminateWithSessionFailure() {
        if (StorageHelper.isMerchantOpen()) {
            StorageHelper.closeScreen();
        }
        syncTerminalTaskResult();
        return null;
    }

    private void syncTerminalTaskResult() {
        VillagerTradeOutcome out = session.outcome();
        if (out.isSuccess()) {
            if (getExplicitResult() != adris.altoclef.tasksystem.TaskResult.SUCCESS) {
                succeed();
            }
        } else if (out.isFailure()) {
            if (getExplicitResult() != adris.altoclef.tasksystem.TaskResult.FAILURE) {
                FailureReason reason = out.failureReason() != null ? out.failureReason() : FailureReason.UNKNOWN;
                Debug.logWarning("VillagerTrade FAILED: " + out);
                setDebugState("Trade failed: " + out.detail());
                fail(reason, out.detail(), false);
            }
        }
    }

    private void depositCursorIntoInventory(AltoClef mod) {
        ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
        if (cursor.isEmpty()) {
            return;
        }
        if (!slotActionTimer.elapsed() || !mod.getSlotHandler().canDoSlotAction()) {
            return;
        }
        Optional<Slot> dest = mod.getItemStorage().getSlotThatCanFitInPlayerInventory(cursor, false);
        if (dest.isPresent()) {
            slotActionTimer.reset();
            mod.getSlotHandler().clickSlot(dest.get(), 0, SlotActionType.PICKUP);
            return;
        }
        // Fallback: find any empty player inventory slot in the current screen handler directly.
        for (Slot slot : Slot.getCurrentScreenSlots()) {
            if (!Slot.isCursor(slot) && slot.isSlotInPlayerInventory()) {
                ItemStack existing = StorageHelper.getItemStackInSlot(slot);
                if (existing.isEmpty()) {
                    slotActionTimer.reset();
                    mod.getSlotHandler().clickSlot(slot, 0, SlotActionType.PICKUP);
                    return;
                }
            }
        }
    }

    private Optional<ItemEntity> findNearbyMatchingDrop(AltoClef mod) {
        if (mod.getPlayer() == null) {
            return Optional.empty();
        }
        ItemEntity best = null;
        double bestDistSq = DROPPED_OUTPUT_RECOVERY_RANGE * DROPPED_OUTPUT_RECOVERY_RANGE;
        for (Entity entity : BotClientBridge.entities()) {
            if (entity instanceof ItemEntity itemEntity && itemEntity.isAlive()) {
                if (target.matches(itemEntity.getStack())) {
                    double dSq = itemEntity.squaredDistanceTo(mod.getPlayer());
                    if (dSq <= bestDistSq) {
                        bestDistSq = dSq;
                        best = itemEntity;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static MerchantScreenHandler getOpenMerchantHandler(AltoClef mod) {
        if (mod.getPlayer() != null && mod.getPlayer().currentScreenHandler instanceof MerchantScreenHandler handler) {
            return handler;
        }
        return null;
    }

    /**
     * Collects all player-owned stacks across player inventory, cursor, and (when merchant is open)
     * merchant payment slots 0 and 1. Excludes {@link MerchantSlot#OUTPUT_SLOT} so preview items
     * are never mistaken for owned items.
     */
    private List<ItemStack> collectOwnedStacksIncludingPaymentSlots(AltoClef mod) {
        List<ItemStack> stacks = new ArrayList<>(mod.getItemStorage().getItemStacksPlayerInventory(true));
        if (StorageHelper.isMerchantOpen()) {
            ItemStack p1 = StorageHelper.getItemStackInSlot(MerchantSlot.INPUT_SLOT_1);
            if (!p1.isEmpty()) stacks.add(p1);
            ItemStack p2 = StorageHelper.getItemStackInSlot(MerchantSlot.INPUT_SLOT_2);
            if (!p2.isEmpty()) stacks.add(p2);
        }
        return stacks;
    }

    private TradeInventorySnapshot snapshotInventory(AltoClef mod, TradeOfferSnapshot contextOffer) {
        int matchingInv = StorageHelper.countMatchingInventory(mod, target, false);
        ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
        int matchingCursor = target.matches(cursor) ? cursor.getCount() : 0;

        List<ItemStack> owned = collectOwnedStacksIncludingPaymentSlots(mod);
        Map<String, Integer> counts = new LinkedHashMap<>();
        int totalEmeralds = 0;
        for (ItemStack s : owned) {
            if (s == null || s.isEmpty()) continue;
            String id = ItemComponentReader.itemId(s);
            if (!id.isEmpty()) {
                counts.merge(id, s.getCount(), Integer::sum);
                if (TradeOfferSnapshot.EMERALD_ID.equals(id)) {
                    totalEmeralds += s.getCount();
                }
            }
        }

        boolean hasSpace = hasInventorySpaceForTarget(mod, contextOffer);
        boolean droppedNearby = findNearbyMatchingDrop(mod).isPresent();
        return new TradeInventorySnapshot(matchingInv, matchingCursor, totalEmeralds, counts, hasSpace, droppedNearby);
    }

    private boolean hasInventorySpaceForTarget(AltoClef mod, TradeOfferSnapshot contextOffer) {
        if (mod.getItemStorage().hasEmptyInventorySlot()) {
            return true;
        }
        // Check if target item can stack into an existing slot (for stackable trade outputs).
        Item sampleItem = target.getMatches().length > 0 ? target.getMatches()[0] : Items.AIR;
        if (sampleItem != Items.AIR && sampleItem.getMaxCount() > 1) {
            if (mod.getItemStorage().getSlotThatCanFitInPlayerInventory(new ItemStack(sampleItem, 1), false).isPresent()) {
                return true;
            }
        }
        // If a single stack in inventory will be completely emptied when placed in payment slots, it frees a slot.
        if (contextOffer != null && mod.getPlayer() != null) {
            for (ItemStack s : mod.getItemStorage().getItemStacksPlayerInventory(false)) {
                if (s.isEmpty()) continue;
                String id = ItemComponentReader.itemId(s);
                if (id.equals(contextOffer.costAItemId()) && s.getCount() == contextOffer.costACount()) {
                    return true;
                }
                if (contextOffer.hasCostB() && id.equals(contextOffer.costBItemId()) && s.getCount() == contextOffer.costBCount()) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<TradeOfferSnapshot> snapshotOffers(AltoClef mod, MerchantScreenHandler handler) {
        List<ItemStack> owned = collectOwnedStacksIncludingPaymentSlots(mod);
        List<TradeOfferSnapshot> result = new ArrayList<>();
        //#if MC >= 260000
        //$$ net.minecraft.world.item.trading.MerchantOffers offers = handler.getOffers();
        //$$ if (offers == null) return result;
        //$$ for (int i = 0; i < offers.size(); i++) {
        //$$     net.minecraft.world.item.trading.MerchantOffer offer = offers.get(i);
        //$$     if (offer == null) continue;
        //$$     ItemStack costA = offer.getCostA();
        //$$     ItemStack costB = offer.getCostB();
        //$$     ItemStack out = offer.getResult();
        //$$     net.minecraft.world.item.trading.ItemCost itemCostA = offer.getItemCostA();
        //$$     java.util.Optional<net.minecraft.world.item.trading.ItemCost> itemCostB = offer.getItemCostB();
        //$$     boolean costAOk = countMatchingItemCost263(owned, itemCostA) >= costA.getCount();
        //$$     boolean costBOk = costB.isEmpty() || itemCostB.isEmpty()
        //$$             || countMatchingItemCost263(owned, itemCostB.get()) >= costB.getCount();
        //$$     result.add(new TradeOfferSnapshot(
        //$$             i,
        //$$             ItemComponentReader.itemId(costA),
        //$$             costA.getCount(),
        //$$             costAOk,
        //$$             ItemComponentReader.itemId(costB),
        //$$             costB.getCount(),
        //$$             costBOk,
        //$$             ItemComponentReader.itemId(out),
        //$$             out.getCount(),
        //$$             ItemComponentReader.readEnchantments(out),
        //$$             offer.getUses(),
        //$$             offer.getMaxUses(),
        //$$             offer.isOutOfStock()));
        //$$ }
        //#else
        net.minecraft.village.TradeOfferList offers = handler.getRecipes();
        if (offers == null) return result;
        for (int i = 0; i < offers.size(); i++) {
            net.minecraft.village.TradeOffer offer = offers.get(i);
            if (offer == null) continue;
            ItemStack costA = offer.getDisplayedFirstBuyItem();
            ItemStack costB = offer.getDisplayedSecondBuyItem();
            ItemStack out = offer.getSellItem();
            //#if MC >= 12005
            net.minecraft.village.TradedItem itemCostA = offer.getFirstBuyItem();
            java.util.Optional<net.minecraft.village.TradedItem> itemCostB = offer.getSecondBuyItem();
            boolean costAOk = countMatchingTradedItem(owned, itemCostA) >= costA.getCount();
            boolean costBOk = costB.isEmpty() || itemCostB.isEmpty()
                    || countMatchingTradedItem(owned, itemCostB.get()) >= costB.getCount();
            //#else
            //$$ boolean costAOk = true;
            //$$ boolean costBOk = true;
            //#endif
            result.add(new TradeOfferSnapshot(
                    i,
                    ItemComponentReader.itemId(costA),
                    costA.getCount(),
                    costAOk,
                    ItemComponentReader.itemId(costB),
                    costB.getCount(),
                    costBOk,
                    ItemComponentReader.itemId(out),
                    out.getCount(),
                    ItemComponentReader.readEnchantments(out),
                    offer.getUses(),
                    offer.getMaxUses(),
                    offer.isDisabled()));
        }
        //#endif
        return result;
    }

    //#if MC >= 260000
    //$$ private static int countMatchingItemCost263(List<ItemStack> owned, net.minecraft.world.item.trading.ItemCost cost) {
    //$$     if (cost == null) return 0;
    //$$     int total = 0;
    //$$     for (ItemStack s : owned) {
    //$$         if (s != null && !s.isEmpty() && cost.test(s)) {
    //$$             total += s.getCount();
    //$$         }
    //$$     }
    //$$     return total;
    //$$ }
    //#elseif MC >= 12005
    private static int countMatchingTradedItem(List<ItemStack> owned, net.minecraft.village.TradedItem cost) {
        if (cost == null) return 0;
        int total = 0;
        for (ItemStack s : owned) {
            if (s != null && !s.isEmpty() && cost.matches(s)) {
                total += s.getCount();
            }
        }
        return total;
    }
    //#endif

    private static boolean offerSatisfiedByPaymentSlots(MerchantScreenHandler handler,
                                                        int offerIndex,
                                                        ItemStack slot0,
                                                        ItemStack slot1) {
        //#if MC >= 260000
        //$$ net.minecraft.world.item.trading.MerchantOffers offers = handler.getOffers();
        //$$ if (offers == null || offerIndex < 0 || offerIndex >= offers.size()) return false;
        //$$ return offers.get(offerIndex).satisfiedBy(slot0, slot1);
        //#else
        net.minecraft.village.TradeOfferList offers = handler.getRecipes();
        if (offers == null || offerIndex < 0 || offerIndex >= offers.size()) return false;
        return offers.get(offerIndex).matchesBuyItems(slot0, slot1);
        //#endif
    }

    /**
     * Performs the exact ordinary-player offer selection sequence executed by {@code MerchantScreen.postButtonClick()}.
     */
    private static void selectOfferOnMerchant(MerchantScreenHandler handler, int offerIndex) {
        //#if MC >= 260000
        //$$ handler.setSelectionHint(offerIndex);
        //$$ handler.tryMoveItems(offerIndex);
        //$$ if (adris.altoclef.headless.BotClientBridge.isHeadless()) {
        //$$     adris.altoclef.headless.BotClientBridge.selectMerchantTrade(offerIndex);
        //$$ } else {
        //$$     net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        //$$     if (mc != null && mc.getConnection() != null) {
        //$$         mc.getConnection().send(new net.minecraft.network.protocol.game.ServerboundSelectTradePacket(offerIndex));
        //$$     }
        //$$ }
        //#else
        handler.setRecipeIndex(offerIndex);
        handler.switchTo(offerIndex);
        net.minecraft.client.MinecraftClient mc = net.minecraft.client.MinecraftClient.getInstance();
        if (mc != null && mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(new net.minecraft.network.packet.c2s.play.SelectMerchantTradeC2SPacket(offerIndex));
        }
        //#endif
    }

    @Override
    protected boolean shouldAvoidPickingUp(AltoClef mod) {
        return true;
    }

    @Override
    protected void onResourceStart(AltoClef mod) {
    }

    @Override
    protected Task onResourceTick(AltoClef mod) {
        return null;
    }

    @Override
    protected void onResourceStop(AltoClef mod, Task interruptTask) {
    }

    @Override
    protected boolean isEqualResource(ResourceTask other) {
        if (other instanceof TradeWithVillagerTask that) {
            return this.request.equals(that.request);
        }
        return false;
    }

    @Override
    protected String toDebugStringName() {
        return "Trade with villager for " + request.describeTarget();
    }
}

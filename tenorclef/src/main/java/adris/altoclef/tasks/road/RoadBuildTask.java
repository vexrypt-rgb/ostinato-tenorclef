package adris.altoclef.tasks.road;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;
import adris.altoclef.tasks.replenish.ContainerTransferPlanner;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.trackers.storage.ContainerType;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.ItemComponentReader;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.StorageHelper;
import adris.altoclef.util.helpers.WorldHelper;
import adris.altoclef.util.slots.ChestSlot;
import adris.altoclef.util.slots.Slot;
import baritone.api.IBaritone;
import baritone.api.swarm.ISwarm;
import baritone.api.utils.input.Input;
import net.minecraft.block.AbstractSignBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * High-level TenorClef task that drives Ostinato's {@code IRoadProcess} strictly through {@code baritone.api.*}
 * and handles automatic material supply replenishment from a designated supply chest (reusing Phase 3's
 * {@link ContainerSlotSnapshot}, {@link ContainerTransferPlanner}, and cooperative {@link ISwarm} chest leases).
 */
public final class RoadBuildTask extends Task {

    private static final int SCREEN_SYNC_TICKS = 3;
    private static final int CLICK_COOLDOWN_TICKS = 2;
    private static final int MAX_STALLED_CLICKS = 8;
    private static final int MAX_RESTOCK_TRIPS = 8;
    private static final long VISIT_TIMEOUT_MS = 45_000L;
    private static final long LEASE_TTL_MS = 30_000L;
    private static final long LEASE_WAIT_MS = 15_000L;

    private final String roadSpecArgs;
    private final boolean acceptExistingPlan;
    private final String supplyChestName;
    private final BlockPos supplyChestPos;
    private final Dimension dimension;
    private final String leaseOwner;

    private boolean initialized;
    private boolean finished;
    private boolean succeeded;
    private boolean cancelling;
    private String terminalSummary = "";
    private int restockTrips;
    private final Map<String, Integer> withdrawnTotal = new LinkedHashMap<>();

    // Transient state for active supply-chest visit
    private boolean visitActive;
    private long visitStartedMs;
    private long leaseWaitSinceMs;
    private String heldLeaseKey;
    private boolean screenObservedOpen;
    private int screenOpenTicks;
    private int clickCooldown;
    private Map<String, Integer> visitTargetByItem;
    private Map<String, Integer> visitInitialPlayerByItem;
    private int stalledClicks;
    private int lastTotalPlayerCount = -1;
    private int lastCursorCount = -1;

    public RoadBuildTask(String roadSpecArgs,
                         boolean acceptExistingPlan,
                         String supplyChestName,
                         BlockPos supplyChestPos,
                         Dimension dimension) {
        this.roadSpecArgs = roadSpecArgs == null ? "" : roadSpecArgs.trim();
        this.acceptExistingPlan = acceptExistingPlan;
        this.supplyChestName = (supplyChestName == null || supplyChestName.isBlank()) ? "supply" : supplyChestName.trim();
        this.supplyChestPos = supplyChestPos == null ? null : supplyChestPos.toImmutable();
        this.dimension = dimension == null ? Dimension.OVERWORLD : dimension;
        this.leaseOwner = "road-supply:" + this.supplyChestName;
    }

    public boolean succeeded() {
        return succeeded;
    }

    public String terminalSummary() {
        return terminalSummary;
    }

    public int restockTrips() {
        return restockTrips;
    }

    public Map<String, Integer> withdrawnTotal() {
        return Collections.unmodifiableMap(withdrawnTotal);
    }

    public void requestCancel() {
        cancelling = true;
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        mod.getBehaviour().push();
        if (supplyChestPos != null) {
            mod.getBehaviour().avoidBlockBreaking(pos -> pos.equals(supplyChestPos));
        }
        cancelling = false;
        initialized = false;
        finished = false;
        succeeded = false;
        terminalSummary = "";
        restockTrips = 0;
        withdrawnTotal.clear();
        resetVisitState();

        if (!roadSupported(mod)) {
            terminalSummary = "@road is only supported on Minecraft 26.3 with Ostinato IRoadProcess.";
            Debug.logWarning(terminalSummary);
            finished = true;
            return;
        }

        if (!acceptExistingPlan) {
            String previewOut = roadPlan(mod, roadSpecArgs);
            logMultiline(previewOut);
            if (!roadHasFeasiblePlan(mod)) {
                terminalSummary = previewOut;
                finished = true;
                return;
            }
        } else if (!roadHasFeasiblePlan(mod)) {
            terminalSummary = "No feasible road plan staged. Run '@road plan ...' first.";
            Debug.logWarning(terminalSummary);
            finished = true;
            return;
        }

        // Keep protected zones untouched during supply-chest navigation.
        // Note: do NOT mark road deck blocks in addProtectedItems, because Baritone's PathExecutor/BuilderProcess
        // treats AltoClef protected items as unavailable for throwaway/bridge placement.
        List<int[]> protBoxes = roadProtectedBoxes(mod);
        if (!protBoxes.isEmpty()) {
            mod.getBehaviour().avoidBlockBreaking(pos -> inAnyBox(pos, protBoxes));
            mod.getBehaviour().avoidBlockPlacing(pos -> inAnyBox(pos, protBoxes));
        }

        String acceptOut = supplyChestPos != null ? roadAcceptManaged(mod) : roadAccept(mod);
        logMultiline(acceptOut);
        initialized = true;
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (finished || mod == null || mod.getPlayer() == null) {
            return null;
        }
        if (!initialized || !roadSupported(mod)) {
            finished = true;
            return null;
        }
        if (cancelling) {
            cleanupVisit(mod);
            terminalSummary = roadCancel(mod);
            Debug.logMessage("ROAD: " + terminalSummary);
            finished = true;
            return null;
        }

        // 1. Handle paused-for-materials state by visiting the designated supply chest.
        if (roadIsWaitingForMaterials(mod)) {
            return tickSupplyRestock(mod);
        }

        // Release any lingering chest screen/lease once Ostinato has resumed building.
        if (visitActive) {
            cleanupVisit(mod);
        }

        // 2. While Ostinato RoadBuildProcess is actively executing stages, defer control cleanly.
        if (roadIsBuildingOrWaiting(mod)) {
            setDebugState(roadStatus(mod));
            return null;
        }

        // 3. Terminal outcome reached.
        succeeded = roadOutcomeSucceeded(mod);
        terminalSummary = String.format(Locale.ROOT, "%s | supplyTrips=%d withdrawn=%s",
                roadStatus(mod), restockTrips, withdrawnTotal);
        Debug.logMessage("ROAD: " + terminalSummary);
        finished = true;
        return null;
    }

    private Task tickSupplyRestock(AltoClef mod) {
        long now = System.currentTimeMillis();
        if (supplyChestPos == null) {
            terminalSummary = roadFailExternalSupply(mod, "No supply chest configured; missing " + roadMissingMaterials(mod));
            finished = true;
            return null;
        }
        if (restockTrips >= MAX_RESTOCK_TRIPS) {
            cleanupVisit(mod);
            terminalSummary = roadFailExternalSupply(mod, "Exceeded max supply restock trips (" + MAX_RESTOCK_TRIPS + ")");
            finished = true;
            return null;
        }
        if (WorldHelper.getCurrentDimension() != dimension) {
            setDebugState("Waiting for dimension " + dimension + " to visit supply chest '" + supplyChestName + "'");
            return null;
        }
        if (!visitActive) {
            visitActive = true;
            visitStartedMs = now;
            leaseWaitSinceMs = 0L;
            screenObservedOpen = false;
            screenOpenTicks = 0;
            clickCooldown = 0;
            visitTargetByItem = null;
            visitInitialPlayerByItem = null;
            stalledClicks = 0;
            lastTotalPlayerCount = -1;
            lastCursorCount = -1;
        }

        String wantKey = chestLeaseKey(supplyChestPos);
        if (!tryAcquireLease(mod, wantKey)) {
            if (leaseWaitSinceMs == 0L) leaseWaitSinceMs = now;
            if (now - leaseWaitSinceMs > LEASE_WAIT_MS) {
                cleanupVisit(mod);
                terminalSummary = roadFailExternalSupply(mod, "Supply chest lease busy for '" + supplyChestName + "'");
                finished = true;
                return null;
            }
            setDebugState("Waiting for cooperative lease on supply chest '" + supplyChestName + "'");
            return null;
        }
        heldLeaseKey = wantKey;
        leaseWaitSinceMs = 0L;

        if (now - visitStartedMs > VISIT_TIMEOUT_MS) {
            cleanupVisit(mod);
            terminalSummary = roadFailExternalSupply(mod, "Supply chest '" + supplyChestName + "' visit timed out");
            finished = true;
            return null;
        }

        PlayerEntity player = mod.getPlayer();
        ScreenHandler handler = player.currentScreenHandler;
        boolean chestMenuOpen = handler instanceof GenericContainerScreenHandler;
        Optional<BlockPos> lastInteracted = mod.getItemStorage().getLastBlockPosInteraction();
        boolean matchingChestOpen = chestMenuOpen
                && (lastInteracted.isEmpty() || isSameOrAdjacentChest(lastInteracted.get(), supplyChestPos));

        if (matchingChestOpen) {
            screenObservedOpen = true;
            return tickOpenSupplyChest(mod, (GenericContainerScreenHandler) handler);
        }

        if (screenObservedOpen && !chestMenuOpen) {
            resetVisitState();
            return null;
        }

        if (!StorageHelper.isPlayerInventoryOpen()) {
            StorageHelper.closeScreen();
            setDebugState("Closing unrelated screen before visiting supply chest '" + supplyChestName + "'");
            return null;
        }

        if (mod.getChunkTracker().isChunkLoaded(supplyChestPos)) {
            Block block = mod.getWorld().getBlockState(supplyChestPos).getBlock();
            if (ContainerType.getFromBlock(block) == ContainerType.EMPTY) {
                cleanupVisit(mod);
                terminalSummary = roadFailExternalSupply(mod, "No container block at supply chest '" + supplyChestName
                        + "' (" + supplyChestPos.toShortString() + ")");
                finished = true;
                return null;
            }
            if (WorldHelper.isChest(supplyChestPos) && WorldHelper.isSolidBlock(supplyChestPos.up()) && WorldHelper.canBreak(supplyChestPos.up())) {
                setDebugState("Clearing block above supply chest '" + supplyChestName + "'");
                return new DestroyBlockTask(supplyChestPos.up());
            }
        }

        setDebugState("Restocking road materials from '" + supplyChestName + "'");
        Direction face = openFace(mod, supplyChestPos);
        if (face != null) {
            return new InteractWithBlockTask(ItemTarget.EMPTY, face, supplyChestPos, Input.CLICK_RIGHT, false, false);
        }
        return new InteractWithBlockTask(supplyChestPos);
    }

    private Task tickOpenSupplyChest(AltoClef mod, GenericContainerScreenHandler handler) {
        if (++screenOpenTicks < SCREEN_SYNC_TICKS) {
            setDebugState("Syncing supply chest '" + supplyChestName + "' screen");
            return null;
        }
        ContainerSlotSnapshot snap = captureSnapshot(handler);

        if (visitTargetByItem == null) {
            Map<String, Integer> missing = roadMissingMaterials(mod);
            Map<String, Integer> remBom = roadRemainingBom(mod);
            Map<String, Integer> nextMissing = roadNextStageMissing(mod);

            // Audit exact shortfall upfront so we never strand a build when the supply chest lacks required materials.
            RoadSupplyPlanner.ShortfallReport shortfall = RoadSupplyPlanner.auditShortfall(
                    supplyChestName, snap, remBom, nextMissing);
            if (shortfall.hasShortfall()) {
                cleanupVisit(mod);
                terminalSummary = roadFailExternalSupply(mod, shortfall.summary());
                Debug.logWarning("ROAD: " + terminalSummary);
                finished = true;
                return null;
            }

            visitTargetByItem = new LinkedHashMap<>(missing);
            visitInitialPlayerByItem = new LinkedHashMap<>();
            for (String id : visitTargetByItem.keySet()) {
                visitInitialPlayerByItem.put(id, snap.countInPlayer(id));
            }
            stalledClicks = 0;
            lastTotalPlayerCount = -1;
            lastCursorCount = -1;
            Debug.logMessage("ROAD: opened supply chest '" + supplyChestName + "' to withdraw " + visitTargetByItem);
        }

        Map<String, Integer> remToWithdraw = RoadSupplyPlanner.computeRemainingToWithdraw(
                snap, visitTargetByItem, visitInitialPlayerByItem);

        int totalPlayerNow = 0;
        for (String id : visitTargetByItem.keySet()) {
            totalPlayerNow += snap.countInPlayer(id);
        }
        if (lastTotalPlayerCount >= 0) {
            if (totalPlayerNow == lastTotalPlayerCount && snap.cursorCount() == lastCursorCount) {
                if (++stalledClicks >= MAX_STALLED_CLICKS) {
                    if (!snap.cursorEmpty()) {
                        return tryCursorCleanup(mod, handler, snap);
                    }
                    cleanupVisit(mod);
                    terminalSummary = roadFailExternalSupply(mod, "Supply chest click stalled at '" + supplyChestName + "'");
                    finished = true;
                    return null;
                }
            } else {
                stalledClicks = 0;
            }
        }

        ContainerTransferPlanner.ClickAction click = RoadSupplyPlanner.planNextRestockClick(snap, remToWithdraw);
        if (click == null) {
            if (!snap.cursorEmpty()) {
                return tryCursorCleanup(mod, handler, snap);
            }
            for (Map.Entry<String, Integer> e : visitInitialPlayerByItem.entrySet()) {
                int gained = Math.max(0, snap.countInPlayer(e.getKey()) - e.getValue());
                if (gained > 0) {
                    withdrawnTotal.merge(e.getKey(), gained, Integer::sum);
                }
            }
            restockTrips++;
            cleanupVisit(mod);
            mod.getClientBaritone().getPathingBehavior().cancelEverything();
            Map<String, Integer> stillMissing = roadNextStageMissing(mod);
            if (!stillMissing.isEmpty()) {
                terminalSummary = roadFailExternalSupply(mod, "After restock from '" + supplyChestName
                        + "', still missing for next stage: " + stillMissing);
                Debug.logWarning("ROAD: " + terminalSummary);
                finished = true;
                return null;
            }
            String resumeMsg = roadResumeAfterSupply(mod);
            Debug.logMessage("ROAD: restock trip #" + restockTrips + " complete (" + withdrawnTotal + ") -> " + resumeMsg);
            return null;
        }

        setDebugState("Withdrawing road materials from '" + supplyChestName + "' (" + remToWithdraw + ")");
        if (clickCooldown > 0) {
            clickCooldown--;
            return null;
        }
        if (!mod.getSlotHandler().canDoSlotAction()) {
            return null;
        }
        lastTotalPlayerCount = totalPlayerNow;
        lastCursorCount = snap.cursorCount();
        executeClick(mod, handler, click);
        clickCooldown = CLICK_COOLDOWN_TICKS;
        return null;
    }

    private Task tryCursorCleanup(AltoClef mod, GenericContainerScreenHandler handler, ContainerSlotSnapshot snap) {
        ContainerTransferPlanner.ClickAction cleanup = ContainerTransferPlanner.planCursorCleanupClick(snap, true);
        if (cleanup == null) {
            return null;
        }
        if (clickCooldown > 0) {
            clickCooldown--;
            return null;
        }
        if (!mod.getSlotHandler().canDoSlotAction()) {
            return null;
        }
        executeClick(mod, handler, cleanup);
        clickCooldown = CLICK_COOLDOWN_TICKS;
        setDebugState("Returning cursor stack before closing supply chest");
        return null;
    }

    private void executeClick(AltoClef mod, GenericContainerScreenHandler handler, ContainerTransferPlanner.ClickAction click) {
        int containerSlots = Math.max(0, handler.slots.size() - 36);
        Slot slot = Slot.getFromCurrentScreen(click.windowSlot());
        if (slot == null) {
            slot = new ChestSlot(click.windowSlot(), containerSlots > 27, false);
        }
        SlotActionType actionType = click.kind() == ContainerTransferPlanner.ClickKind.QUICK_MOVE
                ? SlotActionType.QUICK_MOVE : SlotActionType.PICKUP;
        mod.getSlotHandler().clickSlot(slot, click.button(), actionType);
    }

    private ContainerSlotSnapshot captureSnapshot(GenericContainerScreenHandler handler) {
        int totalSlots = handler.slots.size();
        int containerSlots = Math.max(0, totalSlots - 36);
        List<ContainerSlotSnapshot.SlotEntry> entries = new ArrayList<>(totalSlots);
        for (int i = 0; i < totalSlots; i++) {
            ItemStack st = handler.slots.get(i).getStack();
            if (st == null || st.isEmpty()) {
                entries.add(new ContainerSlotSnapshot.SlotEntry(i, i < containerSlots, "", 0, 64));
            } else {
                String id = ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(st));
                entries.add(new ContainerSlotSnapshot.SlotEntry(i, i < containerSlots, id, st.getCount(), st.getMaxCount()));
            }
        }
        ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
        String cursorId = (cursor == null || cursor.isEmpty())
                ? "" : ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(cursor));
        int cursorCount = (cursor == null || cursor.isEmpty()) ? 0 : cursor.getCount();
        int cursorMax = (cursor == null || cursor.isEmpty()) ? 64 : cursor.getMaxCount();
        return new ContainerSlotSnapshot(containerSlots, entries, cursorId, cursorCount, cursorMax);
    }

    private void cleanupVisit(AltoClef mod) {
        if (mod != null && mod.getPlayer() != null && !StorageHelper.isPlayerInventoryOpen()) {
            ScreenHandler h = mod.getPlayer().currentScreenHandler;
            if (h instanceof GenericContainerScreenHandler gch && !StorageHelper.getItemStackInCursorSlot().isEmpty()) {
                ContainerSlotSnapshot snap = captureSnapshot(gch);
                ContainerTransferPlanner.ClickAction cleanup = ContainerTransferPlanner.planCursorCleanupClick(snap, true);
                if (cleanup != null) {
                    SlotActionType type = cleanup.kind() == ContainerTransferPlanner.ClickKind.QUICK_MOVE
                            ? SlotActionType.QUICK_MOVE : SlotActionType.PICKUP;
                    BotClientBridge.clickSlot(gch.syncId, cleanup.windowSlot(), cleanup.button(), type, mod.getPlayer());
                }
            }
            StorageHelper.closeScreen();
        }
        releaseHeldLease(mod);
        if (mod != null && mod.getClientBaritone() != null) {
            try {
                mod.getClientBaritone().getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
            } catch (RuntimeException ignored) {
            }
        }
        resetVisitState();
    }

    private void resetVisitState() {
        visitActive = false;
        visitStartedMs = 0L;
        leaseWaitSinceMs = 0L;
        screenObservedOpen = false;
        screenOpenTicks = 0;
        clickCooldown = 0;
        visitTargetByItem = null;
        visitInitialPlayerByItem = null;
        stalledClicks = 0;
        lastTotalPlayerCount = -1;
        lastCursorCount = -1;
    }

    // ---- baritone.api.process.IRoadProcess 26.3 bridges (strictly baritone.api.*) ----

    private static boolean roadSupported(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod != null && mod.getClientBaritone() != null && mod.getClientBaritone().getRoadProcess() != null;
        //#else
        return false;
        //#endif
    }

    private static String roadPlan(AltoClef mod, String args) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().plan(args);
        //#else
        return "";
        //#endif
    }

    private static boolean roadHasFeasiblePlan(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().hasFeasiblePlan();
        //#else
        return false;
        //#endif
    }

    private static String roadAccept(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().accept();
        //#else
        return "";
        //#endif
    }

    private static String roadAcceptManaged(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().acceptManagedSupply();
        //#else
        return "";
        //#endif
    }

    private static String roadResumeAfterSupply(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().resumeAfterSupply();
        //#else
        return "";
        //#endif
    }

    private static String roadFailExternalSupply(AltoClef mod, String reason) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().failExternalSupply(reason);
        //#else
        return reason;
        //#endif
    }

    private static String roadCancel(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().cancel();
        //#else
        return "";
        //#endif
    }

    private static String roadStatus(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().status();
        //#else
        return "";
        //#endif
    }

    private static boolean roadIsWaitingForMaterials(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().isWaitingForMaterials();
        //#else
        return false;
        //#endif
    }

    private static boolean roadIsBuildingOrWaiting(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().isBuildingOrWaiting();
        //#else
        return false;
        //#endif
    }

    private static boolean roadOutcomeSucceeded(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().outcome().succeeded();
        //#else
        return false;
        //#endif
    }

    private static Map<String, Integer> roadPlannedBom(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().plannedBillOfMaterials();
        //#else
        return Map.of();
        //#endif
    }

    private static Map<String, Integer> roadRemainingBom(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().remainingBillOfMaterials();
        //#else
        return Map.of();
        //#endif
    }

    private static Map<String, Integer> roadMissingMaterials(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().missingMaterials();
        //#else
        return Map.of();
        //#endif
    }

    private static Map<String, Integer> roadNextStageMissing(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().nextStageMissingMaterials();
        //#else
        return Map.of();
        //#endif
    }

    private static List<int[]> roadProtectedBoxes(AltoClef mod) {
        //#if MC >= 260000
        //$$ return mod.getClientBaritone().getRoadProcess().protectedZoneBoxes();
        //#else
        return List.of();
        //#endif
    }

    private boolean tryAcquireLease(AltoClef mod, String chestKey) {
        //#if MC >= 260000
        //$$ ISwarm swarm = swarmOrNull(mod);
        //$$ if (swarm != null) {
        //$$     try {
        //$$         return swarm.tryAcquireChestLease(chestKey, leaseOwner, LEASE_TTL_MS);
        //$$     } catch (LinkageError older) {
        //$$         return true;
        //$$     }
        //$$ }
        //#endif
        return true;
    }

    private void releaseHeldLease(AltoClef mod) {
        //#if MC >= 260000
        //$$ ISwarm swarm = swarmOrNull(mod);
        //$$ if (swarm != null) {
        //$$     try {
        //$$         if (heldLeaseKey != null) {
        //$$             swarm.releaseChestLease(heldLeaseKey, leaseOwner);
        //$$         }
        //$$         swarm.releaseAllChestLeases(leaseOwner);
        //$$     } catch (LinkageError ignored) {
        //$$     }
        //$$ }
        //#endif
        heldLeaseKey = null;
    }

    private ISwarm swarmOrNull(AltoClef mod) {
        if (mod == null) return null;
        try {
            IBaritone baritone = mod.getClientBaritone();
            return baritone == null ? null : baritone.getSwarm();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private String chestLeaseKey(BlockPos pos) {
        char dimChar = switch (dimension) {
            case NETHER -> 'n';
            case END -> 'e';
            default -> 'o';
        };
        return "c:" + dimChar + ":" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null) {
            if (mod.getBehaviour() != null) {
                mod.getBehaviour().pop();
            }
            cleanupVisit(mod);
            if (roadSupported(mod) && roadIsBuildingOrWaiting(mod)) {
                roadCancel(mod);
            }
        }
    }

    @Override
    public boolean isFinished() {
        return finished;
    }

    @Override
    protected boolean isEqual(Task other) {
        if (other instanceof RoadBuildTask t) {
            return acceptExistingPlan == t.acceptExistingPlan
                    && Objects.equals(roadSpecArgs, t.roadSpecArgs)
                    && Objects.equals(supplyChestPos, t.supplyChestPos)
                    && dimension == t.dimension;
        }
        return false;
    }

    @Override
    protected String toDebugString() {
        return "RoadBuild(" + roadSpecArgs + (supplyChestPos != null ? " supply=" + supplyChestName : "") + ")";
    }

    private static void logMultiline(String out) {
        if (out == null || out.isEmpty()) return;
        for (String line : out.split("\n")) {
            Debug.logMessage(line);
        }
    }

    private static boolean inAnyBox(BlockPos pos, List<int[]> boxes) {
        int x = pos.getX(), y = pos.getY(), z = pos.getZ();
        for (int[] b : boxes) {
            if (x >= b[0] && x <= b[3] && y >= b[1] && y <= b[4] && z >= b[2] && z <= b[5]) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSameOrAdjacentChest(BlockPos a, BlockPos b) {
        if (a == null || b == null) return false;
        return Math.abs(a.getX() - b.getX()) + Math.abs(a.getY() - b.getY()) + Math.abs(a.getZ() - b.getZ()) <= 1;
    }

    private static Direction openFace(AltoClef mod, BlockPos pos) {
        for (Direction d : new Direction[]{Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST}) {
            BlockPos n = pos.offset(d);
            if (isStandOpen(mod, n) && isStandOpen(mod, n.up()) && !isStandOpen(mod, n.down())) return d;
            if (isStandOpen(mod, n) && isStandOpen(mod, n.down()) && !isStandOpen(mod, n.down(2))) return d;
        }
        if (isStandOpen(mod, pos.down()) && isStandOpen(mod, pos.down(2))) return Direction.DOWN;
        return null;
    }

    private static boolean isStandOpen(AltoClef mod, BlockPos p) {
        BlockState s = mod.getWorld().getBlockState(p);
        return s.isAir() || (s.getCollisionShape(mod.getWorld(), p).isEmpty() && s.getFluidState().isEmpty()
                && !(s.getBlock() instanceof AbstractSignBlock));
    }
}

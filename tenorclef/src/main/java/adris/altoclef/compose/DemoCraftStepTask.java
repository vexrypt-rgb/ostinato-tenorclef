package adris.altoclef.compose;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.CraftGenericManuallyTask;
import adris.altoclef.tasks.CraftInInventoryTask;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.ResourceTask;
import adris.altoclef.tasks.container.CraftInTableTask;
import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;
import adris.altoclef.tasks.speedrun.testrun2.McCompat;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.ITaskUsesCraftingGrid;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.CraftingRecipe;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.ItemComponentReader;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.RecipeTarget;
import adris.altoclef.util.helpers.ItemHelper;
import adris.altoclef.util.helpers.StorageHelper;
import adris.altoclef.util.helpers.WorldHelper;
import adris.altoclef.util.slots.CraftingTableSlot;
import adris.altoclef.util.slots.Slot;
import baritone.api.utils.input.Input;
import net.minecraft.block.AbstractSignBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.CraftingTableBlock;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Verified single-step replay task for one resolved {@link DemoStep.Action#CRAFT} step
 * at a bound crafting table position.
 * <p>
 * Uses ordinary player movement ({@link InteractWithBlockTask}) to open the exact bound crafting
 * table, executes crafting via TenorClef's normal {@link CraftGenericManuallyTask}, and verifies
 * inputs, outputs, cursor/grid cleanup, and zero unrelated item mutations from fresh
 * {@link DemoCraftingSnapshot} observations via {@link DemoCraftState}.
 * Never wanders off to place a new crafting table or gather missing materials — if the bound table
 * is missing or inputs are insufficient, stops cleanly and identifies the exact unsatisfied step.
 */
public final class DemoCraftStepTask extends DemoStepTask implements ITaskUsesCraftingGrid {

    private static final int SCREEN_SYNC_TICKS = 2;
    private static final int MAX_OPEN_ATTEMPTS = 3;
    private static final long VISIT_TIMEOUT_MS = 30_000L;

    private final int oneBasedStepIndex;
    private final int iteration;
    private final DemoStep step;
    private final BlockPos targetPos;
    private final Dimension dimension;
    private final Item outputItem;
    private final CraftingRecipe tableRecipe;
    private final Map<String, Integer> requiredInputs;

    private DemoCraftState craftState;
    private CraftGenericManuallyTask manualCraftTask;
    private boolean succeeded = false;
    private boolean failed = false;
    private String failureMessage = "";
    private int observedPostPlayerCount = -1;

    private int openAttempts = 0;
    private long visitStartedMs = 0L;
    private boolean screenObservedOpen = false;
    private int screenOpenTicks = 0;
    private boolean behaviourPushed = false;

    public DemoCraftStepTask(int oneBasedStepIndex,
                             int iteration,
                             DemoStep step,
                             BlockPos targetPos,
                             Dimension dimension) {
        this.oneBasedStepIndex = oneBasedStepIndex;
        this.iteration = Math.max(1, iteration);
        this.step = Objects.requireNonNull(step, "step");
        if (!step.resolved() || step.action() != DemoStep.Action.CRAFT) {
            throw new IllegalArgumentException("Expected resolved CRAFT step for step #" + oneBasedStepIndex);
        }
        this.targetPos = Objects.requireNonNull(targetPos, "targetPos").toImmutable();
        this.dimension = dimension == null ? Dimension.OVERWORLD : dimension;
        this.outputItem = McCompat.item(step.itemId());
        if (this.outputItem == null) {
            throw new IllegalArgumentException("Unknown Minecraft item for craft step #" + oneBasedStepIndex + ": " + step.itemId());
        }
        CraftingRecipe resolved = resolveTableRecipe(this.outputItem);
        this.tableRecipe = resolved;
        this.requiredInputs = computeRequiredInputs(step, resolved);
    }

    public DemoCraftStepTask(int oneBasedStepIndex,
                             DemoStep step,
                             BlockPos targetPos,
                             Dimension dimension) {
        this(oneBasedStepIndex, 1, step, targetPos, dimension);
    }

    @Override
    public int oneBasedStepIndex() {
        return oneBasedStepIndex;
    }

    @Override
    public DemoStep step() {
        return step;
    }

    @Override
    public BlockPos targetPos() {
        return targetPos;
    }

    @Override
    public boolean isSucceeded() {
        return succeeded;
    }

    @Override
    public boolean isFailed() {
        return failed;
    }

    @Override
    public String getFailureMessage() {
        return failureMessage;
    }

    @Override
    public int observedPostPlayerCount() {
        return observedPostPlayerCount;
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null && mod.getBehaviour() != null) {
            mod.getBehaviour().push();
            behaviourPushed = true;
            List<Item> protect = new ArrayList<>();
            protect.add(outputItem);
            for (String inId : requiredInputs.keySet()) {
                Item inItem = McCompat.item(inId);
                if (inItem != null) {
                    protect.add(inItem);
                }
            }
            mod.getBehaviour().addProtectedItems(protect.toArray(new Item[0]));
            mod.getBehaviour().avoidBlockBreaking(pos -> pos.equals(targetPos));
        }
        craftState = new DemoCraftState(oneBasedStepIndex, step, requiredInputs);
        manualCraftTask = null;
        succeeded = false;
        failed = false;
        failureMessage = "";
        observedPostPlayerCount = -1;
        openAttempts = 0;
        visitStartedMs = System.currentTimeMillis();
        screenObservedOpen = false;
        screenOpenTicks = 0;
    }

    @Override
    protected Task onTick() {
        if (succeeded || failed) {
            return null;
        }
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getPlayer() == null || mod.getWorld() == null) {
            return null;
        }
        if (tableRecipe == null) {
            failStep(mod, FailureReason.PRECONDITION_FAILED,
                    stepPrefix() + ": no known crafting recipe for " + step.itemId());
            return null;
        }
        if (WorldHelper.getCurrentDimension() != dimension) {
            failStep(mod, FailureReason.PRECONDITION_FAILED,
                    stepPrefix() + ": wrong dimension (need " + dimension + ", currently " + WorldHelper.getCurrentDimension() + ")");
            return null;
        }

        long now = System.currentTimeMillis();
        if (visitStartedMs == 0L) {
            visitStartedMs = now;
        }

        // Verify bound crafting table block exists whenever chunk is loaded (catches missing/broken table immediately).
        if (mod.getChunkTracker().isChunkLoaded(targetPos)) {
            Block block = mod.getWorld().getBlockState(targetPos).getBlock();
            if (!(block instanceof CraftingTableBlock)) {
                if (!StorageHelper.isPlayerInventoryOpen()) {
                    StorageHelper.closeScreen();
                }
                failStep(mod, FailureReason.TARGET_UNAVAILABLE,
                        stepPrefix() + ": missing crafting table at \"" + step.stationName() + "\" (" + targetPos.toShortString() + ")");
                return null;
            }
        }

        PlayerEntity player = mod.getPlayer();
        ScreenHandler handler = player.currentScreenHandler;
        BlockPos pPos = player.getBlockPos();
        boolean nearTable = Math.abs(pPos.getX() - targetPos.getX()) <= 6
                && Math.abs(pPos.getY() - targetPos.getY()) <= 6
                && Math.abs(pPos.getZ() - targetPos.getZ()) <= 6;
        boolean craftingOpen = DemoCraftingSnapshots.isCraftingTableHandler(handler) && nearTable;

        if (craftingOpen) {
            screenObservedOpen = true;
            return tickOpenCraftingTable(mod, handler);
        }

        // Crafting screen closed unexpectedly mid-step.
        if (screenObservedOpen && !craftingOpen) {
            if (manualCraftTask != null) {
                failStep(mod, FailureReason.WORLD_CHANGED,
                        stepPrefix() + ": crafting table \"" + step.stationName() + "\" closed mid-craft");
                return null;
            }
            if (++openAttempts >= MAX_OPEN_ATTEMPTS) {
                failStep(mod, FailureReason.TARGET_UNAVAILABLE,
                        stepPrefix() + ": crafting table \"" + step.stationName() + "\" closed before syncing (" + openAttempts + " attempts)");
                return null;
            }
            screenObservedOpen = false;
            screenOpenTicks = 0;
            visitStartedMs = now;
        }

        // Fresh precondition check: ensure player inventory holds required inputs BEFORE walking to the table.
        String missingMsg = craftState.checkPreconditionInputs(capturePlayerInventoryCounts(player));
        if (missingMsg != null) {
            failStep(mod, FailureReason.RESOURCE_MISSING, missingMsg);
            return null;
        }

        if (now - visitStartedMs > VISIT_TIMEOUT_MS) {
            if (manualCraftTask == null && ++openAttempts < MAX_OPEN_ATTEMPTS) {
                StorageHelper.closeScreen();
                visitStartedMs = now;
                screenObservedOpen = false;
                screenOpenTicks = 0;
            } else {
                failStep(mod, FailureReason.TIMEOUT,
                        stepPrefix() + ": timed out reaching/opening crafting table \"" + step.stationName() + "\" at " + targetPos.toShortString());
                return null;
            }
        }

        // Close any unrelated open screen before walking to the bound crafting table.
        if (!StorageHelper.isPlayerInventoryOpen()) {
            StorageHelper.closeScreen();
            setDebugState("Closing unrelated screen before " + step.stationName());
            return null;
        }

        setDebugState("Opening crafting table \"" + step.stationName() + "\" for " + step.describeShort());
        Direction face = openFace(mod, targetPos);
        if (face != null) {
            return new InteractWithBlockTask(ItemTarget.EMPTY, face, targetPos, Input.CLICK_RIGHT, false, false);
        }
        return new InteractWithBlockTask(targetPos);
    }

    private Task tickOpenCraftingTable(AltoClef mod, ScreenHandler handler) {
        if (++screenOpenTicks < SCREEN_SYNC_TICKS) {
            setDebugState("Syncing crafting table \"" + step.stationName() + "\"");
            return null;
        }
        DemoCraftingSnapshot snap = DemoCraftingSnapshots.capture(handler);
        DemoCraftState.Decision decision = craftState.evaluate(snap);

        switch (decision.status()) {
            case SUCCEEDED -> {
                observedPostPlayerCount = snap.countInPlayer(step.itemId());
                StorageHelper.closeScreen();
                succeeded = true;
                setDebugState("Verified " + step.describeShort());
                Debug.logInternal("TEACH REPLAY CRAFT: " + decision.message());
                succeed();
                return null;
            }
            case FAILED -> {
                cleanupCursorIntoPlayer(mod, handler);
                StorageHelper.closeScreen();
                failStep(mod, mapFailureReason(decision.failureKind()), decision.message());
                return null;
            }
            case CLEANUP_CURSOR -> {
                setDebugState(decision.message());
                if (mod.getSlotHandler().canDoSlotAction()) {
                    cleanupCursorIntoPlayer(mod, handler);
                }
                return null;
            }
            case CLEANUP_GRID -> {
                setDebugState(decision.message());
                if (mod.getSlotHandler().canDoSlotAction()) {
                    cleanupOneGridSlot(mod, handler);
                }
                return null;
            }
            case IN_PROGRESS -> {
                setDebugState(decision.message());
                if (manualCraftTask == null) {
                    int targetTotal = craftState.initialOutputInPlayer() + step.count();
                    manualCraftTask = new CraftGenericManuallyTask(new RecipeTarget(outputItem, targetTotal, tableRecipe));
                }
                return manualCraftTask;
            }
            default -> {
                return null;
            }
        }
    }

    private void cleanupCursorIntoPlayer(AltoClef mod, ScreenHandler handler) {
        if (mod == null || mod.getPlayer() == null || !DemoCraftingSnapshots.isCraftingTableHandler(handler)) {
            return;
        }
        ItemStack cursor = StorageHelper.getItemStackInCursorSlot();
        if (cursor == null || cursor.isEmpty()) {
            return;
        }
        int targetWinSlot = findPlayerSlotThatFits(handler, cursor);
        if (targetWinSlot >= DemoCraftingSnapshots.PLAYER_START) {
            Slot slot = new CraftingTableSlot(targetWinSlot);
            mod.getSlotHandler().clickSlot(slot, 0, SlotActionType.PICKUP);
        }
    }

    private void cleanupOneGridSlot(AltoClef mod, ScreenHandler handler) {
        for (int i = DemoCraftingSnapshots.GRID_START; i < DemoCraftingSnapshots.GRID_END_EXCLUSIVE && i < handler.slots.size(); i++) {
            ItemStack st = handler.slots.get(i).getStack();
            if (st != null && !st.isEmpty()) {
                mod.getSlotHandler().clickSlot(new CraftingTableSlot(i), 0, SlotActionType.QUICK_MOVE);
                return;
            }
        }
    }

    private static int findPlayerSlotThatFits(ScreenHandler handler, ItemStack stack) {
        int emptySlot = -1;
        for (int i = DemoCraftingSnapshots.PLAYER_START; i < handler.slots.size(); i++) {
            ItemStack s = handler.slots.get(i).getStack();
            if (s == null || s.isEmpty()) {
                if (emptySlot < 0) emptySlot = i;
            } else if (ItemHelper.canStackTogether(stack, s) && s.getCount() < s.getMaxCount()) {
                return i;
            }
        }
        return emptySlot;
    }

    private static Map<String, Integer> capturePlayerInventoryCounts(PlayerEntity player) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (player == null) {
            return counts;
        }
        for (int i = 0; i < 36; i++) {
            ItemStack st = player.getInventory().getStack(i);
            if (st != null && !st.isEmpty()) {
                String id = ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(st));
                if (!id.isEmpty()) {
                    counts.merge(id, st.getCount(), Integer::sum);
                }
            }
        }
        return counts;
    }

    private static CraftingRecipe resolveTableRecipe(Item outputItem) {
        if (outputItem == null || !TaskCatalogue.taskExists(outputItem)) {
            return null;
        }
        ResourceTask probe = TaskCatalogue.getItemTask(outputItem, 1);
        CraftingRecipe raw = null;
        if (probe instanceof CraftInInventoryTask t) {
            raw = t.getRecipeTarget().getRecipe();
        } else if (probe instanceof CraftInTableTask t && t.getRecipeTargets().length == 1) {
            raw = t.getRecipeTargets()[0].getRecipe();
        }
        if (raw == null) {
            return null;
        }
        if (raw.isBig()) {
            return raw;
        }
        // Promote 2x2 recipes to a 3x3 top-left pattern so CraftingTableSlot.getInputSlot(i, true)
        // addresses slots 1, 2, 4, 5 cleanly inside a 3x3 crafting table.
        ItemTarget[] grid3x3 = new ItemTarget[9];
        grid3x3[0] = raw.getSlot(0);
        grid3x3[1] = raw.getSlot(1);
        grid3x3[2] = ItemTarget.EMPTY;
        grid3x3[3] = raw.getSlot(2);
        grid3x3[4] = raw.getSlot(3);
        grid3x3[5] = ItemTarget.EMPTY;
        grid3x3[6] = ItemTarget.EMPTY;
        grid3x3[7] = ItemTarget.EMPTY;
        grid3x3[8] = ItemTarget.EMPTY;
        return CraftingRecipe.newShapedRecipe(grid3x3, raw.outputCount());
    }

    private static Map<String, Integer> computeRequiredInputs(DemoStep step, CraftingRecipe recipe) {
        if (!step.inputs().isEmpty()) {
            return step.inputs();
        }
        if (recipe == null) {
            return Map.of();
        }
        int outPerCraft = Math.max(1, recipe.outputCount());
        int craftsNeeded = (step.count() + outPerCraft - 1) / outPerCraft;
        Map<String, Integer> inputs = new LinkedHashMap<>();
        for (int i = 0; i < recipe.getSlotCount(); i++) {
            ItemTarget t = recipe.getSlot(i);
            if (t == null || t.isEmpty() || t.getMatches() == null || t.getMatches().length == 0) {
                continue;
            }
            String id = ContainerSlotSnapshot.normalizeOrEmpty(ItemComponentReader.itemId(new ItemStack(t.getMatches()[0])));
            if (!id.isEmpty()) {
                inputs.merge(id, craftsNeeded, Integer::sum);
            }
        }
        return DemoStep.normalizeInputs(inputs);
    }

    private void failStep(AltoClef mod, FailureReason reason, String msg) {
        failed = true;
        failureMessage = msg;
        setDebugState("FAILED: " + msg);
        Debug.logWarning("TEACH REPLAY CRAFT FAILED: " + msg);
        if (mod != null && mod.getClientBaritone() != null) {
            try {
                mod.getClientBaritone().getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
            } catch (RuntimeException ignored) {
            }
        }
        fail(reason, msg, false);
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null) {
            if (behaviourPushed && mod.getBehaviour() != null) {
                mod.getBehaviour().pop();
                behaviourPushed = false;
            }
            if (mod.getPlayer() != null && !StorageHelper.isPlayerInventoryOpen()) {
                ScreenHandler handler = mod.getPlayer().currentScreenHandler;
                if (DemoCraftingSnapshots.isCraftingTableHandler(handler)
                        && !StorageHelper.getItemStackInCursorSlot().isEmpty()) {
                    int slot = findPlayerSlotThatFits(handler, StorageHelper.getItemStackInCursorSlot());
                    if (slot >= DemoCraftingSnapshots.PLAYER_START) {
                        BotClientBridge.clickSlot(handler.syncId, slot, 0, SlotActionType.PICKUP, mod.getPlayer());
                    }
                }
                StorageHelper.closeScreen();
            }
            if (mod.getClientBaritone() != null) {
                try {
                    mod.getClientBaritone().getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    @Override
    public boolean isFinished() {
        return succeeded;
    }

    @Override
    protected boolean isEqual(Task other) {
        if (other instanceof DemoCraftStepTask that) {
            return oneBasedStepIndex == that.oneBasedStepIndex
                    && iteration == that.iteration
                    && step.equals(that.step)
                    && targetPos.equals(that.targetPos)
                    && dimension == that.dimension;
        }
        return false;
    }

    @Override
    protected String toDebugString() {
        return "DemoCraft#" + oneBasedStepIndex + " (iter " + iteration + ") " + step.describeShort() + " @" + targetPos.toShortString();
    }

    private String stepPrefix() {
        return "Step " + oneBasedStepIndex + " (" + step.describeShort() + ")";
    }

    private static FailureReason mapFailureReason(DemoCraftState.FailureKind kind) {
        return switch (kind) {
            case INSUFFICIENT_INPUTS -> FailureReason.RESOURCE_MISSING;
            case UNRELATED_ITEM_CHANGED -> FailureReason.WORLD_CHANGED;
            case STALLED, TICK_LIMIT_EXCEEDED -> FailureReason.TIMEOUT;
            default -> FailureReason.TARGET_UNAVAILABLE;
        };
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

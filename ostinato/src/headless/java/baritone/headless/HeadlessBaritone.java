/*
 * Ostinato: fully headless 26.3 protocol bot (Phase 3). New file, replaces no Baritone code.
 *
 * The IPathingHost for a bot: the headless behaviours and world view, with every client process
 * (follow, mine, builder, explore, farm, custom goal, get-to-block, elytra, world provider, event bus,
 * selection, command manager, swarm, movement engine, predictive physics, Grace Note, threat, PvP,
 * secondo) absent. Nothing on the executor's path calls those; the ones that read them are configured
 * off, and the host reports them as null rather than inventing a client.
 */
package baritone.headless;

import baritone.Baritone;
import baritone.altoclef.AltoClefSettings;
import baritone.api.behavior.ILookBehavior;
import baritone.api.behavior.IPathingBehavior;
import baritone.api.cache.IWorldData;
import baritone.api.cache.IWorldProvider;
import baritone.api.command.manager.ICommandManager;
import baritone.api.event.listener.IEventBus;
import baritone.api.gracenote.IGraceNote;
import baritone.api.movement.IMovementEngine;
import baritone.api.movement.MovementBackendKind;
import baritone.pathing.calc.AbstractNodeCostSearch;
import baritone.api.pathing.calc.IPathingControlManager;
import baritone.api.physics.IPredictivePhysics;
import baritone.api.policy.IAgentPolicy;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalXZ;
import baritone.api.pathing.movement.IMovement;
import baritone.api.process.*;
import baritone.api.selection.ISelectionManager;
import baritone.api.swarm.ISwarm;
import baritone.api.threat.IThreatAssessment;
import baritone.api.utils.BlockOptionalMeta;
import baritone.api.utils.BlockOptionalMetaLookup;
import baritone.api.utils.IInputOverrideHandler;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.IWorldQueries;
import baritone.pathing.IPathingHost;
import baritone.pathing.movement.CalculationContext;
import baritone.pathing.movement.Movement;
import baritone.pathing.movement.MovementHelper;
import baritone.pathing.unified.UnifiedExecutor;
import baritone.process.MineProcess;
import baritone.utils.BlockBreakHelper;
import baritone.utils.BlockStateInterface;
import baritone.utils.InputArbiter;
import baritone.utils.ToolSet;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class HeadlessBaritone implements IPathingHost {

    private final HeadlessPlayerContext ctx;
    private final HeadlessBlockStateInterface bsi;
    private final HeadlessInputOverrideHandler input;
    private final HeadlessLookBehavior look;
    private final HeadlessPathingBehavior pathing;
    private final BlockBreakHelper breakHelper;
    private final ICustomGoalProcess customGoalProcess;
    private final IExploreProcess exploreProcess;
    private final IBuilderProcess builderProcess;
    private final IGetToBlockProcess getToBlockProcess;
    private final IMineProcess mineProcess;
    private final IFollowProcess followProcess;
    private final ISpawnProofProcess spawnProofProcess;
    private final IWorldQueries worldQueries;
    private volatile ISwarm swarm;
    private volatile java.util.function.Supplier<IPvpProcess> pvpProcess;
    private volatile IPredictivePhysics physics;
    private volatile BuilderDriver builderDriver;
    private volatile Supplier<HeadlessInventory> inventorySupplier;

    interface BuilderDriver {
        void startExactPlace(BlockPos pos, String blockId);
        void startMineAt(BlockPos pos);
        void cancelBuilderOps();
        boolean isBuilderBusy();
    }

    void setBuilderDriver(BuilderDriver driver) {
        this.builderDriver = driver;
    }

    void setInventorySupplier(Supplier<HeadlessInventory> supplier) {
        this.inventorySupplier = supplier;
    }

    private CalculationContext context;

    public HeadlessBaritone(HeadlessPlayerContext ctx, HeadlessBlockStateInterface bsi,
                            HeadlessInputOverrideHandler input, HeadlessLookBehavior look) {
        this.ctx = ctx;
        this.bsi = bsi;
        this.input = input;
        this.look = look;
        this.breakHelper = new BlockBreakHelper(ctx);
        this.pathing = new HeadlessPathingBehavior(this);
        this.customGoalProcess = new HeadlessCustomGoalProcess();
        this.exploreProcess = new HeadlessExploreProcess();
        this.builderProcess = new HeadlessBuilderProcess();
        this.getToBlockProcess = new HeadlessGetToBlockProcess();
        this.mineProcess = new HeadlessMineProcess();
        this.followProcess = new HeadlessFollowProcess();
        this.spawnProofProcess = new HeadlessSpawnProofProcess();
        this.worldQueries = new HeadlessWorldQueries();
    }

    /** The context the last search was planned with; re-costing reads it instead of a client world. */
    public void setCalculationContext(CalculationContext context) {
        this.context = context;
    }

    // ------------------------------------------------------------------ IPathingHost

    @Override
    public BlockStateInterface bsi() {
        return bsi;
    }

    @Override
    public CalculationContext secretInternalGetCalculationContext() {
        return context;
    }

    @Override
    public Optional<AbstractNodeCostSearch> getInProgress() {
        return Optional.empty();
    }

    @Override
    public BlockBreakHelper blockBreakHelper() {
        return breakHelper;
    }

    @Override
    public boolean hasGenericThrowaway() {
        // Ostinato: hotbar, offhand and the main inventory all count. There is no LocalPlayer to ask.
        if (AltoClefSettings.getInstance().isInteractionPaused()) {
            return false;
        }
        for (Item item : Baritone.settings().acceptableThrowawayItems.value) {
            if (AltoClefSettings.getInstance().isItemProtected(item)) {
                continue;
            }
            if (findThrowaway(item, false)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean selectThrowawayForLocation(boolean select, int x, int y, int z) {
        // Ostinato: no builder process on this host. Acceptable throwaways, then a hotbar select.
        // select(true) cannot SWAP a backpack stack: that click needs a hashed slot map we do not send.
        if (AltoClefSettings.getInstance().isInteractionPaused()) {
            return false;
        }
        if (AltoClefSettings.getInstance().shouldAvoidPlacingAt(x, y, z)) {
            return false;
        }
        for (Item item : Baritone.settings().acceptableThrowawayItems.value) {
            if (AltoClefSettings.getInstance().isItemProtected(item)) {
                continue;
            }
            if (findThrowaway(item, select)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Hotbar first, then offhand, then main inventory slots 9-35.
     * Selecting the offhand holds an empty or non-block hotbar slot so the place path can try OFF_HAND.
     */
    private boolean findThrowaway(Item item, boolean select) {
        Inventory inv = ctx.entity().getInventory();
        synchronized (inv) {
            var items = inv.getNonEquipmentItems();
            int hotbar = Math.min(Inventory.SELECTION_SIZE, items.size());
            for (int i = 0; i < hotbar; i++) {
                ItemStack stack = items.get(i);
                if (!stack.isEmpty() && stack.getItem() == item) {
                    if (select) {
                        inv.setSelectedSlot(i);
                        ctx.playerController().syncHeldItem();
                    }
                    return true;
                }
            }
            ItemStack off = inv.getItem(Inventory.SLOT_OFFHAND);
            if (!off.isEmpty() && off.getItem() == item) {
                if (!select) {
                    return true;
                }
                for (int i = 0; i < hotbar; i++) {
                    ItemStack hot = items.get(i);
                    if (hot.isEmpty() || !(hot.getItem() instanceof BlockItem)) {
                        inv.setSelectedSlot(i);
                        ctx.playerController().syncHeldItem();
                        return true;
                    }
                }
            }
            for (int i = Inventory.SELECTION_SIZE; i < items.size() && i < Inventory.INVENTORY_SIZE; i++) {
                ItemStack stack = items.get(i);
                if (!stack.isEmpty() && stack.getItem() == item) {
                    if (!select) {
                        return true;
                    }
                    // Same as the client's InventoryBehavior.throwaway: only swap from the main inventory
                    // when allowInventory is on, and always into hotbar slot 7.
                    if (!Baritone.settings().allowInventory.value) {
                        return false;
                    }
                    HeadlessInventory hi = inventorySupplier != null ? inventorySupplier.get() : null;
                    if (hi != null && !hi.isMenuOpen()) {
                        int srcSlot = hi.findSlot(s -> !s.isEmpty() && s.getItem() == item, true);
                        if (srcSlot >= 0) {
                            int dest = 7;
                            hi.click(srcSlot, dest, net.minecraft.world.inventory.ContainerInput.SWAP);
                            inv.setSelectedSlot(dest);
                            ctx.playerController().syncHeldItem();
                            return true;
                        }
                    }
                    return false;
                }
            }
            return false;
        }
    }

    /** Ostinato: count of acceptable throwaway blocks in the inventory mirror (hotbar, offhand, main 9-35). */
    int countGenericThrowaway() {
        if (AltoClefSettings.getInstance().isInteractionPaused()) {
            return 0;
        }
        int n = 0;
        Inventory inv = ctx.entity().getInventory();
        synchronized (inv) {
            var items = inv.getNonEquipmentItems();
            for (int i = 0; i < items.size() && i < Inventory.INVENTORY_SIZE; i++) {
                ItemStack stack = items.get(i);
                if (isCountedThrowaway(stack)) {
                    n += stack.getCount();
                }
            }
            ItemStack off = inv.getItem(Inventory.SLOT_OFFHAND);
            if (isCountedThrowaway(off)) {
                n += off.getCount();
            }
        }
        return n;
    }

    /** Ostinato: selected slot, hotbar, and offhand for A* diagnostics. */
    String describeHotbar() {
        Inventory inv = ctx.entity().getInventory();
        synchronized (inv) {
            var items = inv.getNonEquipmentItems();
            StringBuilder sb = new StringBuilder("sel=").append(inv.getSelectedSlot());
            int hotbar = Math.min(Inventory.SELECTION_SIZE, items.size());
            for (int i = 0; i < hotbar; i++) {
                ItemStack stack = items.get(i);
                if (!stack.isEmpty()) {
                    sb.append(" [").append(i).append(']').append(stack.getCount()).append('x').append(stack.getItem());
                }
            }
            ItemStack off = inv.getItem(Inventory.SLOT_OFFHAND);
            if (!off.isEmpty()) {
                sb.append(" off=").append(off.getCount()).append('x').append(off.getItem());
            }
            return sb.toString();
        }
    }

    private static boolean isCountedThrowaway(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        if (AltoClefSettings.getInstance().isItemProtected(item)) {
            return false;
        }
        return Baritone.settings().acceptableThrowawayItems.value.contains(item);
    }

    @Override
    public UnifiedExecutor getUnifiedExecutor() {
        return null;
    }

    @Override
    public InputArbiter getInputArbiter() {
        return null;
    }

    // ------------------------------------------------------------------ IBaritone

    @Override
    public HeadlessPathingBehavior getPathingBehavior() {
        return pathing;
    }

    @Override
    public ILookBehavior getLookBehavior() {
        return look;
    }

    @Override
    public IInputOverrideHandler getInputOverrideHandler() {
        return input;
    }

    @Override
    public IPlayerContext getPlayerContext() {
        return ctx;
    }

    @Override
    public IFollowProcess getFollowProcess() {
        return followProcess;
    }

    @Override
    public IMineProcess getMineProcess() {
        return mineProcess;
    }

    @Override
    public IBuilderProcess getBuilderProcess() {
        return builderProcess;
    }

    @Override
    public IExploreProcess getExploreProcess() {
        return exploreProcess;
    }

    @Override
    public IFarmProcess getFarmProcess() {
        return null;
    }

    @Override
    public ICustomGoalProcess getCustomGoalProcess() {
        return customGoalProcess;
    }

    @Override
    public IGetToBlockProcess getGetToBlockProcess() {
        return getToBlockProcess;
    }

    @Override
    public IElytraProcess getElytraProcess() {
        return null;
    }

    @Override
    public IWorldProvider getWorldProvider() {
        return null;
    }

    @Override
    public IPathingControlManager getPathingControlManager() {
        return null;
    }

    @Override
    public IEventBus getGameEventHandler() {
        return null;
    }

    @Override
    public ISelectionManager getSelectionManager() {
        return null;
    }

    @Override
    public ICommandManager getCommandManager() {
        return null;
    }

    @Override
    public void openClick() {
    }

    @Override
    public IAgentPolicy getAgentPolicy() {
        return AltoClefSettings.getInstance();
    }

    @Override
    public IPvpProcess getPvpProcess() {
        java.util.function.Supplier<IPvpProcess> s = pvpProcess;
        return s == null ? null : s.get();
    }

    /** Ostinato: where the bot's PvpProcess (the client's own) comes from; it is built the first time it is asked for. */
    void setPvpProcess(java.util.function.Supplier<IPvpProcess> process) {
        this.pvpProcess = process;
    }

    public void setSwarm(ISwarm swarm) {
        this.swarm = swarm;
    }

    @Override
    public ISwarm getSwarm() {
        return swarm;
    }

    @Override
    public IMovementEngine getMovementEngine() {
        return null;
    }

    @Override
    public MovementBackendKind getMovementBackendPreference() {
        return null;
    }

    @Override
    public void setFreecamStatus(Supplier<String> status) {
    }

    @Override
    public IWorldQueries getWorldQueries() {
        return worldQueries;
    }

    @Override
    public IPredictivePhysics getPredictivePhysics() {
        return physics;
    }

    /** Ostinato: the bot's engine host, set once the live driver is built. */
    void setPredictivePhysics(IPredictivePhysics physics) {
        this.physics = physics;
    }

    @Override
    public IThreatAssessment getThreatAssessment() {
        return null;
    }

    @Override
    public IGraceNote getGraceNote() {
        return null;
    }

    @Override
    public ISecondoProcess getSecondoProcess() {
        return null;
    }

    @Override
    public ISpawnProofProcess getSpawnProofProcess() {
        return spawnProofProcess;
    }

    private final class HeadlessCustomGoalProcess implements ICustomGoalProcess {
        private Goal goal;
        private Goal mostRecentGoal;
        private boolean active;

        @Override
        public void setGoal(Goal goal) {
            this.goal = goal;
            if (goal != null) {
                this.mostRecentGoal = goal;
            }
        }

        @Override
        public void path() {
            if (goal != null) {
                active = true;
                pathing.gotoGoal(goal);
            }
        }

        @Override
        public Goal getGoal() {
            return goal;
        }

        @Override
        public Goal mostRecentGoal() {
            return mostRecentGoal;
        }

        @Override
        public boolean isActive() {
            if (active && !pathing.isPathing() && !pathing.planning()) {
                active = false;
            }
            return active;
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(goal, PathingCommandType.SET_GOAL_AND_PATH);
        }

        @Override
        public boolean isTemporary() {
            return false;
        }

        @Override
        public void onLostControl() {
            if (active) {
                active = false;
                goal = null;
                pathing.cancelEverything();
            } else {
                goal = null;
            }
        }

        @Override
        public String displayName0() {
            return "HeadlessCustomGoal";
        }
    }

    private final class HeadlessExploreProcess implements IExploreProcess {
        private static final double GOLDEN_ANGLE = 2.399963229728653;
        private boolean active;
        private int step = -1;
        private long lastExploreMs;

        @Override
        public void explore(int centerX, int centerZ) {
            long now = System.currentTimeMillis();
            if (active && (pathing.isPathing() || pathing.planning())) {
                return;
            }
            if (now - lastExploreMs < 1500L) {
                return;
            }
            lastExploreMs = now;
            if (step < 0) {
                // Seed each bot on a distinct outward spoke so multi-bot fleets spread naturally.
                step = Math.abs(ctx.entity().getUUID().hashCode()) & 31;
            }
            int px = ctx.entity().getBlockX();
            int pz = ctx.entity().getBlockZ();
            int targetX = px;
            int targetZ = pz;
            boolean foundUnloaded = false;
            // Prefer walking toward the nearest unloaded chunk frontier at radius 5..8 chunks.
            for (int k = 0; k < 8; k++) {
                double angle = (step + k) * GOLDEN_ANGLE;
                int dist = 64 + ((step + k) % 3) * 24;
                int cx = px + (int) Math.round(Math.cos(angle) * dist);
                int cz = pz + (int) Math.round(Math.sin(angle) * dist);
                if (!ctx.world().hasChunk(cx >> 4, cz >> 4)) {
                    targetX = cx;
                    targetZ = cz;
                    step += k + 1;
                    foundUnloaded = true;
                    break;
                }
            }
            if (!foundUnloaded) {
                double angle = step * GOLDEN_ANGLE;
                int dist = 56 + (step % 4) * 28;
                targetX = centerX + (int) Math.round(Math.cos(angle) * dist);
                targetZ = centerZ + (int) Math.round(Math.sin(angle) * dist);
                if (Math.hypot(targetX - px, targetZ - pz) < 24.0) {
                    targetX = px + (int) Math.round(Math.cos(angle) * dist);
                    targetZ = pz + (int) Math.round(Math.sin(angle) * dist);
                }
                step++;
            }
            active = true;
            pathing.gotoGoal(new GoalXZ(targetX, targetZ));
        }

        @Override
        public void applyJsonFilter(Path path, boolean invert) {
        }

        @Override
        public boolean isActive() {
            if (active && !pathing.isPathing() && !pathing.planning()) {
                active = false;
            }
            return active;
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.DEFER);
        }

        @Override
        public boolean isTemporary() {
            return false;
        }

        @Override
        public void onLostControl() {
            if (active) {
                active = false;
                pathing.cancelEverything();
            }
        }

        @Override
        public String displayName0() {
            return "HeadlessExplore";
        }
    }

    private final class HeadlessBuilderProcess implements IBuilderProcess {
        private record Op(BlockPos pos, String blockId, boolean clear) {}

        private final java.util.ArrayDeque<Op> queue = new java.util.ArrayDeque<>();
        private Op currentOp;
        private int currentAttempts;
        private boolean active;

        private List<BlockState> collectAvailableStates() {
            List<BlockState> avail = new ArrayList<>();
            Inventory inv = ctx.entity().getInventory();
            synchronized (inv) {
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    ItemStack st = inv.getItem(i);
                    if (!st.isEmpty() && st.getItem() instanceof BlockItem bi) {
                        BlockState bs = bi.getBlock().defaultBlockState();
                        if (!avail.contains(bs)) {
                            avail.add(bs);
                        }
                    }
                }
            }
            return avail;
        }

        private void pumpQueue() {
            BuilderDriver drv = builderDriver;
            if (drv == null) {
                queue.clear();
                currentOp = null;
                active = false;
                return;
            }
            if (drv.isBuilderBusy()) {
                return;
            }
            // Check whether currentOp succeeded in world; retry once if not
            if (currentOp != null) {
                BlockState now = ctx.world().getBlockState(currentOp.pos());
                boolean done = currentOp.clear()
                        ? (now.isAir() || now.canBeReplaced())
                        : (!now.isAir() && !now.canBeReplaced());
                if (!done && currentAttempts < 2) {
                    currentAttempts++;
                    dispatchOp(drv, currentOp);
                    return;
                }
                currentOp = null;
                currentAttempts = 0;
            }
            while (!queue.isEmpty()) {
                Op next = queue.poll();
                if (!ctx.world().isLoaded(next.pos())) {
                    continue;
                }
                BlockState cur = ctx.world().getBlockState(next.pos());
                if (next.clear()) {
                    if (cur.isAir() || cur.getDestroySpeed(ctx.world(), next.pos()) < 0) continue;
                } else {
                    if (!cur.isAir() && !cur.canBeReplaced()) continue;
                }
                currentOp = next;
                currentAttempts = 1;
                dispatchOp(drv, next);
                return;
            }
            active = false;
        }

        private void dispatchOp(BuilderDriver drv, Op op) {
            if (op.clear()) {
                drv.startMineAt(op.pos());
            } else {
                drv.startExactPlace(op.pos(), op.blockId());
            }
        }

        @Override
        public void build(String name, baritone.api.schematic.ISchematic schematic, Vec3i origin) {
            queue.clear();
            currentOp = null;
            currentAttempts = 0;
            if (schematic == null || origin == null || builderDriver == null) {
                active = false;
                return;
            }
            List<BlockState> available = collectAvailableStates();
            int wx = Math.min(schematic.widthX(), 16);
            int hy = Math.min(schematic.heightY(), 16);
            int lz = Math.min(schematic.lengthZ(), 16);
            for (int dy = 0; dy < hy; dy++) {
                for (int dx = 0; dx < wx; dx++) {
                    for (int dz = 0; dz < lz; dz++) {
                        if (!schematic.inSchematic(dx, dy, dz, null)) continue;
                        BlockPos wp = new BlockPos(origin.getX() + dx, origin.getY() + dy, origin.getZ() + dz);
                        if (!ctx.world().isLoaded(wp)) continue;
                        BlockState cur = ctx.world().getBlockState(wp);
                        BlockState desired = schematic.desiredState(dx, dy, dz, cur, available);
                        if (desired == null || desired.getBlock() == cur.getBlock()) continue;
                        if (desired.isAir()) {
                            if (!cur.isAir() && cur.getDestroySpeed(ctx.world(), wp) >= 0) {
                                queue.add(new Op(wp, "", true));
                            }
                        } else {
                            if (!cur.isAir() && !cur.canBeReplaced() && cur.getDestroySpeed(ctx.world(), wp) >= 0) {
                                queue.add(new Op(wp, "", true));
                            }
                            String blockId = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                                    .getKey(desired.getBlock()).getPath();
                            queue.add(new Op(wp, blockId, false));
                        }
                    }
                }
            }
            if (!queue.isEmpty()) {
                active = true;
                pumpQueue();
            } else {
                active = false;
            }
        }

        @Override
        public boolean build(String name, File schematic, Vec3i origin) { return false; }

        @Override
        public boolean buildRegion(String name, File schematic, Vec3i origin, int regionIndex,
                                   baritone.api.schematic.partition.PartitionPlan plan) { return false; }

        @Override
        public void buildOpenSchematic() {}

        @Override
        public void buildOpenLitematic(int i) {}

        @Override
        public void pause() {}

        @Override
        public boolean isPaused() { return false; }

        @Override
        public void popStack() {}

        @Override
        public boolean isFromAltoclefFinished() { return !isActive(); }

        @Override
        public void resume() {}

        @Override
        public void clearArea(BlockPos corner1, BlockPos corner2) {
            queue.clear();
            currentOp = null;
            currentAttempts = 0;
            if (corner1 == null || corner2 == null || builderDriver == null) {
                active = false;
                return;
            }
            int minX = Math.min(corner1.getX(), corner2.getX());
            int minY = Math.min(corner1.getY(), corner2.getY());
            int minZ = Math.min(corner1.getZ(), corner2.getZ());
            int maxX = Math.min(minX + 12, Math.max(corner1.getX(), corner2.getX()));
            int maxY = Math.min(minY + 8, Math.max(corner1.getY(), corner2.getY()));
            int maxZ = Math.min(minZ + 12, Math.max(corner1.getZ(), corner2.getZ()));
            for (int y = maxY; y >= minY; y--) {
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        BlockPos bp = new BlockPos(x, y, z);
                        if (!ctx.world().isLoaded(bp)) continue;
                        BlockState st = ctx.world().getBlockState(bp);
                        if (!st.isAir() && !st.canBeReplaced() && st.getDestroySpeed(ctx.world(), bp) >= 0) {
                            queue.add(new Op(bp, "", true));
                        }
                    }
                }
            }
            if (!queue.isEmpty()) {
                active = true;
                pumpQueue();
            } else {
                active = false;
            }
        }

        @Override
        public List<BlockState> getApproxPlaceable() { return collectAvailableStates(); }

        @Override
        public Optional<Integer> getMinLayer() { return Optional.empty(); }

        @Override
        public Optional<Integer> getMaxLayer() { return Optional.empty(); }

        @Override
        public boolean isActive() {
            if (active) {
                pumpQueue();
            }
            return active;
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.DEFER);
        }

        @Override
        public boolean isTemporary() { return false; }

        @Override
        public void onLostControl() {
            if (active || currentOp != null || !queue.isEmpty()) {
                queue.clear();
                currentOp = null;
                currentAttempts = 0;
                active = false;
                BuilderDriver drv = builderDriver;
                if (drv != null) {
                    drv.cancelBuilderOps();
                }
            }
        }

        @Override
        public String displayName0() { return "HeadlessBuilder"; }
    }

    private static final class HeadlessGetToBlockProcess implements IGetToBlockProcess {
        @Override
        public void getToBlock(BlockOptionalMeta block) {}

        @Override
        public boolean blacklistClosest() { return false; }

        @Override
        public boolean isActive() { return false; }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.DEFER);
        }

        @Override
        public boolean isTemporary() { return false; }

        @Override
        public void onLostControl() {}

        @Override
        public String displayName0() { return "HeadlessGetToBlock"; }
    }

    private static final class HeadlessMineProcess implements IMineProcess {
        @Override
        public void mineByName(int quantity, String... blocks) {}

        @Override
        public void mine(int quantity, BlockOptionalMetaLookup filter) {}

        @Override
        public boolean isActive() { return false; }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.DEFER);
        }

        @Override
        public boolean isTemporary() { return false; }

        @Override
        public void onLostControl() {}

        @Override
        public String displayName0() { return "HeadlessMine"; }
    }

    private static final class HeadlessFollowProcess implements IFollowProcess {
        private Predicate<Entity> filter;

        @Override
        public void follow(Predicate<Entity> filter) {
            this.filter = filter;
        }

        @Override
        public void pickup(Predicate<ItemStack> filter) {}

        @Override
        public List<Entity> following() { return List.of(); }

        @Override
        public Predicate<Entity> currentFilter() { return filter; }

        @Override
        public boolean isActive() { return false; }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.DEFER);
        }

        @Override
        public boolean isTemporary() { return false; }

        @Override
        public void onLostControl() { this.filter = null; }

        @Override
        public String displayName0() { return "HeadlessFollow"; }
    }

    private final class HeadlessWorldQueries implements IWorldQueries {
        @Override
        public boolean isWater(BlockState state) {
            return MovementHelper.isWater(state);
        }

        @Override
        public boolean isLava(BlockState state) {
            return MovementHelper.isLava(state);
        }

        @Override
        public boolean canPlaceAgainst(BlockPos pos) {
            return MovementHelper.canPlaceAgainst(bsi, pos.getX(), pos.getY(), pos.getZ(), bsi.get0(pos));
        }

        @Override
        public boolean avoidBreaking(BlockPos pos) {
            return MovementHelper.avoidBreaking(bsi, pos.getX(), pos.getY(), pos.getZ(), bsi.get0(pos));
        }

        @Override
        public boolean plausibleToBreak(BlockPos pos) {
            CalculationContext calc = new CalculationContext(
                    HeadlessBaritone.this, bsi, new ToolSet(ctx.entity()),
                    hasGenericThrowaway(), bsi.minY(), bsi.height());
            return MineProcess.plausibleToBreak(calc, pos);
        }

        @Override
        public double toolSpeedVsBlock(ItemStack tool, BlockState state) {
            return ToolSet.calculateSpeedVsBlock(tool, state);
        }

        @Override
        public List<BlockPos> blocksToBreak(IMovement movement) {
            return movement instanceof Movement m ? m.toBreak(bsi) : Collections.emptyList();
        }

        @Override
        public List<BlockPos> blocksToPlace(IMovement movement) {
            return movement instanceof Movement m ? m.toPlace(bsi) : Collections.emptyList();
        }
    }

    /**
     * Headless {@link ISpawnProofProcess} operating strictly over client-visible chunks &amp; real
     * decoded server block light ({@code keepLight}). Enables {@code keepLight} on demand and verifies
     * block-light == 0 ground cells with zero fake packets or server-side reads.
     */
    private final class HeadlessSpawnProofProcess implements ISpawnProofProcess {
        private volatile Snapshot lastSnapshot;
        private volatile boolean running;
        private volatile ProcessOutcome outcome = ProcessOutcome.NONE;

        @Override
        public String ruleScope() {
            return "MC 26.3 ordinary darkness-based ground spawns (blockLight == 0, keepLight verified)";
        }

        @Override
        public Snapshot surveyBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (!(ctx.world() instanceof HeadlessLevel hl)) {
                return Snapshot.failed(ruleScope(), "headless world unavailable");
            }
            hl.chunks().setKeepLight(true);
            int safe = 0;
            int dark = 0;
            int unknown = 0;
            int notSpawnable = 0;
            List<Integer> darkCoords = new ArrayList<>();
            List<Integer> torchCoords = new ArrayList<>();
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!hl.hasChunk(x >> 4, z >> 4)) {
                        unknown++;
                        continue;
                    }
                    for (int y = minY; y <= maxY; y++) {
                        BlockPos pos = new BlockPos(x, y, z);
                        BlockPos below = pos.below();
                        BlockPos above = pos.above();
                        BlockState st = hl.getBlockState(pos);
                        BlockState belowSt = hl.getBlockState(below);
                        BlockState aboveSt = hl.getBlockState(above);
                        if (!st.isAir() || !aboveSt.isAir() || !belowSt.isFaceSturdy(hl, below, net.minecraft.core.Direction.UP)) {
                            notSpawnable++;
                            continue;
                        }
                        int blockLight = hl.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, pos);
                        if (blockLight > 0) {
                            safe++;
                        } else {
                            dark++;
                            darkCoords.add(x);
                            darkCoords.add(y);
                            darkCoords.add(z);
                        }
                    }
                }
            }
            // Greedy minimum-torch cover over dark cells (block light 14 reaches L1 radius 13; use 10 for safe overlap)
            boolean[] covered = new boolean[dark];
            for (int i = 0; i < dark; i++) {
                if (covered[i]) continue;
                int tx = darkCoords.get(i * 3);
                int ty = darkCoords.get(i * 3 + 1);
                int tz = darkCoords.get(i * 3 + 2);
                torchCoords.add(tx);
                torchCoords.add(ty);
                torchCoords.add(tz);
                for (int j = i; j < dark; j++) {
                    int dist = Math.abs(darkCoords.get(j * 3) - tx)
                            + Math.abs(darkCoords.get(j * 3 + 1) - ty)
                            + Math.abs(darkCoords.get(j * 3 + 2) - tz);
                    if (dist <= 10) {
                        covered[j] = true;
                    }
                }
            }
            int[] plannedArr = torchCoords.stream().mapToInt(Integer::intValue).toArray();
            int[] darkArr = darkCoords.stream().mapToInt(Integer::intValue).toArray();
            Snapshot snap = new Snapshot(
                    true, "", ruleScope(),
                    minX, minY, minZ, maxX, maxY, maxZ,
                    safe, dark, 0, unknown, notSpawnable, 0,
                    plannedArr.length / 3, 0, 0, 1,
                    hl.chunks().lightUpdates() > 0 || dark == 0,
                    false, -1, 0, -1, 0, -1, 0, 0, 0,
                    plannedArr, darkArr, List.of(),
                    "headless survey: safe=" + safe + " dark=" + dark + " plannedTorches=" + (plannedArr.length / 3));
            this.lastSnapshot = snap;
            this.outcome = this.outcome.accept().running().end(ProcessOutcome.State.SUCCEEDED, ProcessOutcome.Reason.NONE);
            return snap;
        }

        @Override
        public String lightRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                  int[] plannedTorchesXYZ, boolean allowLocalFallback) {
            if (ctx.world() instanceof HeadlessLevel hl) {
                hl.chunks().setKeepLight(true);
            }
            running = true;
            Snapshot snap = surveyBox(minX, minY, minZ, maxX, maxY, maxZ);
            running = false;
            return snap.note();
        }

        @Override
        public Snapshot lastSnapshot() { return lastSnapshot; }

        @Override
        public boolean isRunning() { return running; }

        @Override
        public int torchCount() {
            Inventory inv = ctx.entity().getInventory();
            int count = 0;
            synchronized (inv) {
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    ItemStack st = inv.getItem(i);
                    if (!st.isEmpty() && st.getItem() == net.minecraft.world.item.Items.TORCH) {
                        count += st.getCount();
                    }
                }
            }
            return count;
        }

        @Override
        public ProcessOutcome outcome() { return outcome; }

        @Override
        public String survey() {
            BlockPos p = ctx.entity().blockPosition();
            return surveyBox(p.getX() - 12, p.getY() - 2, p.getZ() - 12, p.getX() + 12, p.getY() + 4, p.getZ() + 12).note();
        }

        @Override
        public String light() { return survey(); }

        @Override
        public String report() {
            Snapshot s = lastSnapshot;
            return s == null ? "no spawnproof report yet" : s.note();
        }

        @Override
        public String status() { return running ? "running" : report(); }

        @Override
        public String cancel() {
            running = false;
            outcome = outcome.accept().end(ProcessOutcome.State.CANCELLED, ProcessOutcome.Reason.CANCELLED);
            return "spawnproof canceled";
        }

        @Override
        public boolean isActive() { return running; }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            return new PathingCommand(null, PathingCommandType.DEFER);
        }

        @Override
        public boolean isTemporary() { return false; }

        @Override
        public void onLostControl() { running = false; }

        @Override
        public String displayName0() { return "HeadlessSpawnProof"; }
    }
}

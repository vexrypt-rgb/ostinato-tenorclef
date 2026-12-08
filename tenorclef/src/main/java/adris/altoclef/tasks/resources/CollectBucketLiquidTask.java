package adris.altoclef.tasks.resources;

import adris.altoclef.multiversion.blockpos.BlockPosVer;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.tasks.DoToClosestBlockTask;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.ResourceTask;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.movement.DefaultGoToDimensionTask;
import adris.altoclef.tasks.movement.GetOutOfWaterTask;
import adris.altoclef.tasks.movement.GetCloseToBlockTask;
import adris.altoclef.tasks.movement.TimeoutWanderTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.helpers.ShoreStandSelector;
import adris.altoclef.util.helpers.WorldHelper;
import adris.altoclef.util.progresscheck.MovementProgressChecker;
import adris.altoclef.util.time.TimerGame;
import baritone.api.utils.input.Input;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.RaycastContext;

import java.util.HashSet;
import java.util.function.Predicate;

public class CollectBucketLiquidTask extends ResourceTask {

    private final HashSet<BlockPos> blacklist = new HashSet<>();
    private final TimerGame tryImmediatePickupTimer = new TimerGame(3);
    private final TimerGame pickedUpTimer = new TimerGame(0.5);
    private final int count;

    private final Item target;
    private final Block toCollect;
    private final String liquidName;
    private final MovementProgressChecker progressChecker = new MovementProgressChecker();

    private boolean wasWandering = false;
    /** Sticky escape child so we do not thrash-recreate GetOutOfWater every tick. */
    private Task escapeWaterTask = null;
    private int wetBobTicks = 0;
    private static final int WET_BOB_BLACKLIST_TICKS = 3 * 20 * 8;
    private BlockPos stallTargetPos = null;
    private BlockPos stallPlayerPos = null;
    private long stallMovedAtMs = 0L;

    public CollectBucketLiquidTask(String liquidName, Item filledBucket, int targetCount, Block toCollect) {
        super(filledBucket, targetCount);
        this.liquidName = liquidName;
        target = filledBucket;
        count = targetCount;
        this.toCollect = toCollect;
    }

    @Override
    protected boolean shouldAvoidPickingUp(AltoClef mod) {
        return false;
    }

    @SuppressWarnings("ConstantConditions")
    @Override
    protected void onResourceStart(AltoClef mod) {
        // Track fluids
        mod.getBehaviour().push();
        mod.getBehaviour().setRayTracingFluidHandling(RaycastContext.FluidHandling.SOURCE_ONLY);

        // Avoid breaking / placing blocks at our liquid
        mod.getBehaviour().avoidBlockBreaking((pos) -> mod.getWorld().getBlockState(pos).getBlock() == toCollect);
        mod.getBehaviour().avoidBlockPlacing((pos) -> mod.getWorld().getBlockState(pos).getBlock() == toCollect);

        mod.getClientBaritoneSettings().avoidUpdatingFallingBlocks.value = true;
        //_blacklist.clear();

        progressChecker.reset();
    }


    @Override
    protected Task onTick() {
        Task result = super.onTick();
        // Reset our "first time" timeout/wander flag.
        if (!thisOrChildAreTimedOut()) {
            wasWandering = false;
        }
        return result;
    }

    @Override
    protected Task onResourceTick(AltoClef mod) {
        if (mod.getClientBaritone().getPathingBehavior().isPathing()) {
            progressChecker.reset();
        }
        // If we're standing inside a liquid on solid footing, scoop immediately.
        // Bobbing in the column (wet, !onGround) never keeps aim — escape to shore first.
        if (tryImmediatePickupTimer.elapsed() && !mod.getItemStorage().hasItem(Items.WATER_BUCKET)) {
            Block standingInside = mod.getWorld().getBlockState(mod.getPlayer().getBlockPos()).getBlock();
            if (standingInside == toCollect && WorldHelper.isSourceBlock(mod.getPlayer().getBlockPos(), false)) {
                boolean wetHere = false;
                boolean groundHere = false;
                try {
                    wetHere = mod.getPlayer().isTouchingWater() || mod.getPlayer().isSubmergedInWater();
                    groundHere = mod.getPlayer().isOnGround();
                } catch (Throwable ignored) {}
                if (ShoreStandSelector.shouldEscapeBeforeInteract(wetHere, groundHere)) {
                    setDebugState("In liquid column bobbing — shore first");
                    return stickyEscapeWater();
                }
                setDebugState("Trying to collect (we are in it)");
                mod.getInputControls().forceLook(0, 90);
                tryImmediatePickupTimer.reset();
                if (mod.getSlotHandler().forceEquipItem(Items.BUCKET)) {
                    mod.getInputControls().tryPress(Input.CLICK_RIGHT);
                    mod.getExtraBaritoneSettings().setInteractionPaused(true);
                    pickedUpTimer.reset();
                    progressChecker.reset();
                }
                return null;
            }
        }

        if (!pickedUpTimer.elapsed()) {
            mod.getExtraBaritoneSettings().setInteractionPaused(false);
            progressChecker.reset();
            // Wait for force pickup
            return null;
        }

        // Get buckets if we need em
        int bucketsNeeded = count - mod.getItemStorage().getItemCount(Items.BUCKET) - mod.getItemStorage().getItemCount(target);
        if (bucketsNeeded > 0) {
            setDebugState("Getting bucket...");
            return TaskCatalogue.getItemTask(Items.BUCKET, bucketsNeeded);
        }

        Predicate<BlockPos> isSafeSourceLiquid = blockPos -> {
            if (blacklist.contains(blockPos)) return false;
            if (!WorldHelper.canReach(blockPos)) return false;
            if (!WorldHelper.canReach(blockPos.up())) return false; // We may try reaching the block above.
            assert mod.getWorld() != null;

            Block above = mod.getWorld().getBlockState(blockPos.up()).getBlock();
            // We break the block above. If it's bedrock, ignore.
            if (above == Blocks.BEDROCK || above == Blocks.WATER) {
                return false;
            }

            // check if surrounding blocks are not water, so it doesn't spill everywhere
            for (Direction direction : Direction.values()) {
                if (direction.getAxis().isVertical()) continue;

                if (mod.getWorld().getBlockState(blockPos.up().offset(direction)).getBlock() == Blocks.WATER) {
                    return false;
                }
            }

            if (!WorldHelper.isSourceBlock(blockPos, false)) return false;
            // S300: lava only - skip lavafall/column sources (lava stacked above, nothing beside it,
            // or air/flow below). Those are what S211 stalled on (055030: y=55 lavafall, y=-55 shaft).
            if (toCollect == Blocks.LAVA) {
                if (above == Blocks.LAVA) return false;
                var below = mod.getWorld().getBlockState(blockPos.down());
                if (below.isAir() || (below.getBlock() == Blocks.LAVA && !below.getFluidState().isStill())) return false;
                int pool = 0;
                for (Direction d : Direction.Type.HORIZONTAL) {
                    var n = mod.getWorld().getBlockState(blockPos.offset(d));
                    if (n.getBlock() == Blocks.LAVA && n.getFluidState().isStill()) pool++;
                }
                if (pool == 0) return false;
            }
            return true;
        };

        // Find nearest water and right click it
        if (mod.getBlockScanner().anyFound(isSafeSourceLiquid, toCollect)) {
            // We want to MINIMIZE this distance to liquid.
            setDebugState("Trying to collect...");
            //Debug.logMessage("TEST: " + RayTraceUtils.fluidHandling);

            return new DoToClosestBlockTask(blockPos -> {
                // Position-stall watchdog: if we stay within <2.5 blocks for 15s targeting the same liquid source
                // (e.g. cave water directly below us that Baritone refuses to dig straight down to), blacklist it!
                long nowMs = System.currentTimeMillis();
                BlockPos pNow = mod.getPlayer().getBlockPos();
                if (stallPlayerPos == null || stallTargetPos == null || !stallTargetPos.equals(blockPos)
                        || !BlockPosVer.isWithinDistance(pNow, stallPlayerPos, 2.5)) {
                    stallTargetPos = blockPos;
                    stallPlayerPos = pNow;
                    stallMovedAtMs = nowMs;
                } else if (nowMs - stallMovedAtMs >= 15_000L) {
                    Debug.logMessage("CollectBucket: stalled 15s targeting " + blockPos.toShortString() + ", blacklisting.");
                    blacklist.add(blockPos);
                    mod.getBlockScanner().requestBlockUnreachable(blockPos);
                    mod.getClientBaritone().getPathingBehavior().forceCancel();
                    stallTargetPos = null;
                    stallMovedAtMs = nowMs;
                    return new TimeoutWanderTask(12);
                }

                boolean playerWet = false;
                boolean playerGround = false;
                try {
                    playerWet = mod.getPlayer().isTouchingWater() || mod.getPlayer().isSubmergedInWater();
                    playerGround = mod.getPlayer().isOnGround();
                } catch (Throwable ignored) {}

                // S301: 063736 swam at 112,62,93 ~50 blocks from the y=50 lake and the wet-bob
                // timeout blacklisted 4 lake sources it was nowhere near, then S211 fired. Same as
                // S299 for logs: only escape/blacklist when actually beside the source.
                boolean nearSource = BlockPosVer.isWithinDistance(mod.getPlayer().getBlockPos(), blockPos, 6);
                if (nearSource && ShoreStandSelector.shouldEscapeBeforeInteract(playerWet, playerGround)) {
                    wetBobTicks += 3; // S212: 3 up per wet tick, 1 down per dry tick
                    // Long bob with no progress: blacklist this source and wander (TIMEOUT recovery path).
                    if (wetBobTicks >= WET_BOB_BLACKLIST_TICKS) {
                        Debug.logMessage("CollectBucket: wet-bob timeout, blacklisting " + blockPos);
                        blacklist.add(blockPos);
                        mod.getBlockScanner().requestBlockUnreachable(blockPos);
                        wetBobTicks = 0;
                        escapeWaterTask = null;
                        return new TimeoutWanderTask();
                    }
                    return stickyEscapeWater();
                } else {
                    // S212: bobbing touches ground every other second; a hard reset here meant the
                    // blacklist never fired (80s stall). Decay slowly instead.
                    wetBobTicks = Math.max(0, wetBobTicks - 1);
                    escapeWaterTask = null;
                }

                // Clear above if lava because we can't enter.
                // but NOT if we're standing right above.
                if (mod.getWorld().getBlockState(blockPos.up()).isSolid()) {
                    if (!progressChecker.check(mod)) {
                        mod.getClientBaritone().getPathingBehavior().cancelEverything();
                        mod.getClientBaritone().getPathingBehavior().forceCancel();
                        mod.getClientBaritone().getExploreProcess().onLostControl();
                        mod.getClientBaritone().getCustomGoalProcess().onLostControl();
                        Debug.logMessage("Failed to break, blacklisting.");
                        mod.getBlockScanner().requestBlockUnreachable(blockPos);
                        blacklist.add(blockPos);
                    }
                    return new DestroyBlockTask(blockPos.up());
                }

                if (tries > 75) {
                    if (timeoutTimer.elapsed()) {
                        tries = 0;
                    }
                    mod.log("trying to wander "+timeoutTimer.getDuration());
                    return new TimeoutWanderTask();
                }
                timeoutTimer.reset();

                // S330: s328o flipped Interact <-> GetClose every tick (isSafeToCancel toggles mid-path),
                // restarting the search ~20x/s for 45s at 188,48,103. Keep a scoop attempt for 2s.
                if (scoopTask != null && scoopPos != null && scoopPos.equals(blockPos) && !scoopTask.isFinished()
                        && System.currentTimeMillis() - scoopSinceMs < 2000) {
                    return scoopTask;
                }
                // Prefer scooping from shore/edge: grounded + reach beats swimming into the column.
                if (LookHelper.getReach(blockPos).isPresent() &&
                        mod.getClientBaritone().getPathingBehavior().isSafeToCancel()
                        && ShoreStandSelector.canScoopFromFooting(playerWet, playerGround)) {
                    tries++;
                    scoopTask = new InteractWithBlockTask(new ItemTarget(Items.BUCKET, 1), blockPos, toCollect != Blocks.LAVA, new Vec3i(0, 1, 0));
                    scoopPos = blockPos;
                    scoopSinceMs = System.currentTimeMillis();
                    return scoopTask;
                }
                // Get close enough — stand next to the source on solid when possible (shore).
                BlockPos shore = shoreStandNear(mod, blockPos);
                if (this.thisOrChildAreTimedOut() && !wasWandering) {
                    mod.getBlockScanner().requestBlockUnreachable(blockPos.up());
                    wasWandering = true;
                }
                return new GetCloseToBlockTask(shore != null ? shore : blockPos.up());
            }, isSafeSourceLiquid, toCollect);
        }

        // Dimension
        if (toCollect == Blocks.WATER && WorldHelper.getCurrentDimension() == Dimension.NETHER) {
            return new DefaultGoToDimensionTask(Dimension.OVERWORLD);
        }

        // Oof, no liquid found.
        setDebugState("Searching for liquid by wandering around aimlessly");

        return new TimeoutWanderTask();
    }
    int tries = 0;
    private Task scoopTask;
    private BlockPos scoopPos;
    private long scoopSinceMs;
    TimerGame timeoutTimer = new TimerGame(2);

    @Override
    protected void onResourceStop(AltoClef mod, Task interruptTask) {
        mod.getBehaviour().pop();
        //mod.getClientBaritone().getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        mod.getExtraBaritoneSettings().setInteractionPaused(false);

        mod.getClientBaritoneSettings().avoidUpdatingFallingBlocks.value = false;
        escapeWaterTask = null;
        wetBobTicks = 0;
    }

    @Override
    protected boolean isEqualResource(ResourceTask other) {
        if (other instanceof CollectBucketLiquidTask task) {
            if (task.count != count) return false;
            return task.toCollect == toCollect;
        }
        return false;
    }

    @Override
    protected String toDebugStringName() {
        return "Collect " + count + " " + liquidName + " buckets";
    }


    private Task stickyEscapeWater() {
        setDebugState("Escaping water before scoop (shore footing)");
        if (escapeWaterTask == null || escapeWaterTask.isFinished()) {
            escapeWaterTask = new GetOutOfWaterTask();
        }
        return escapeWaterTask;
    }

    /**
     * Prefer a solid footing beside the liquid source so we scoop from shore instead of swimming in.
     * Returns a stand position (feet) adjacent to {@code liquid}, or null if none looks safe.
     * Delegates geometry to {@link ShoreStandSelector} (unit-tested).
     */
    private BlockPos shoreStandNear(AltoClef mod, BlockPos liquid) {
        BlockPos player = mod.getPlayer().getBlockPos();
        return ShoreStandSelector.select(
                liquid.getX(), liquid.getY(), liquid.getZ(),
                player.getX(), player.getY(), player.getZ(),
                stand -> WorldHelper.isSolidBlock(new BlockPos(stand[0], stand[1] - 1, stand[2])),
                stand -> WorldHelper.isAir(new BlockPos(stand[0], stand[1], stand[2])),
                stand -> WorldHelper.isAir(new BlockPos(stand[0], stand[1] + 1, stand[2])),
                stand -> mod.getWorld().getBlockState(new BlockPos(stand[0], stand[1], stand[2])).getBlock() == toCollect
        ).map(xyz -> new BlockPos(xyz[0], xyz[1], xyz[2])).orElse(null);
    }

    public static class CollectWaterBucketTask extends CollectBucketLiquidTask {
        public CollectWaterBucketTask(int targetCount) {
            super("water", Items.WATER_BUCKET, targetCount, Blocks.WATER);
        }
    }

    public static class CollectLavaBucketTask extends CollectBucketLiquidTask {
        public CollectLavaBucketTask(int targetCount) {
            super("lava", Items.LAVA_BUCKET, targetCount, Blocks.LAVA);
        }
    }

}

package adris.altoclef.tasks.brewing;

import adris.altoclef.AltoClef;
import adris.altoclef.tasks.DoToClosestBlockTask;
import adris.altoclef.tasks.movement.GetCloseToBlockTask;
import adris.altoclef.tasks.movement.TimeoutWanderTask;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.helpers.WorldHelper;
import adris.altoclef.util.time.TimerGame;
import baritone.api.utils.Rotation;
import baritone.api.utils.input.Input;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.RaycastContext;

import java.util.HashSet;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Fills held glass bottles from a nearby water source, the way a player does (right-click the water with a glass bottle
 * in hand), until the inventory holds {@code holdWater} exact Water Bottles.
 */
public final class FillWaterBottlesTask extends Task {

    private final int holdWater;
    private final HashSet<BlockPos> blacklist = new HashSet<>();
    private final TimerGame scoopTimer = new TimerGame(0.45);
    private boolean pushed = false;

    public FillWaterBottlesTask(int holdWater) {
        this.holdWater = Math.max(1, holdWater);
    }

    /** Exact Water Bottles (drinkable form) in the player's inventory. */
    static int countWaterBottles(AltoClef mod) {
        int count = 0;
        for (ItemStack stack : mod.getItemStorage().getItemStacksPlayerInventory(false)) {
            if (PotionState.WATER.matches(BrewPotionTask.toSnapshot(stack))) {
                count += stack.getCount();
            }
        }
        return count;
    }

    @Override
    public boolean isFinished() {
        AltoClef mod = AltoClef.getInstance();
        return mod != null && mod.getPlayer() != null && countWaterBottles(mod) >= holdWater;
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null && !pushed) {
            mod.getBehaviour().push();
            pushed = true;
            // The bottle must see the water surface, and the water must not be dug up or built over while scooping.
            mod.getBehaviour().setRayTracingFluidHandling(RaycastContext.FluidHandling.SOURCE_ONLY);
            mod.getBehaviour().avoidBlockBreaking(pos -> mod.getWorld().getBlockState(pos).getBlock() == Blocks.WATER);
            mod.getBehaviour().avoidBlockPlacing(pos -> mod.getWorld().getBlockState(pos).getBlock() == Blocks.WATER);
        }
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null) {
            mod.getExtraBaritoneSettings().setInteractionPaused(false);
        }
        if (pushed && mod != null) {
            mod.getBehaviour().pop();
            pushed = false;
        }
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getPlayer() == null || mod.getWorld() == null) {
            return null;
        }
        if (mod.getItemStorage().getItemCount(Items.GLASS_BOTTLE) <= 0) {
            fail(FailureReason.RESOURCE_MISSING, "no glass bottle to fill", false);
            return null;
        }
        // Standing in a water source: look straight down at the surface and right-click.
        BlockPos here = mod.getPlayer().getBlockPos();
        if (mod.getWorld().getBlockState(here).getBlock() == Blocks.WATER && WorldHelper.isSourceBlock(here, false)
                && mod.getPlayer().isOnGround()) {
            setDebugState("Scooping water while standing in it");
            if (!scoopTimer.elapsed()) {
                return null;
            }
            mod.getInputControls().forceLook(0, 90);
            if (mod.getSlotHandler().forceEquipItem(Items.GLASS_BOTTLE)) {
                mod.getInputControls().tryPress(Input.CLICK_RIGHT);
                mod.getExtraBaritoneSettings().setInteractionPaused(true);
            }
            scoopTimer.reset();
            return null;
        }
        mod.getExtraBaritoneSettings().setInteractionPaused(false);
        Predicate<BlockPos> usable = pos -> !blacklist.contains(pos)
                && WorldHelper.canReach(pos)
                && WorldHelper.isSourceBlock(pos, false);
        if (mod.getBlockScanner().anyFound(usable, Blocks.WATER)) {
            return new DoToClosestBlockTask(pos -> scoopFromWater(mod, pos), usable, Blocks.WATER);
        }
        setDebugState("Looking for a water source");
        return new TimeoutWanderTask();
    }

    /**
     * Aims directly at the water source (using {@link LookHelper#getReach} with {@code SOURCE_ONLY} fluid raycasting)
     * and right-clicks with a glass bottle. We cannot use {@code InteractWithBlockTask} here because its
     * {@code LookHelper.isLookingAt(mod, pos)} checks {@code mc.hitResult}, which ignores fluids and hits the solid
     * block beneath the water instead.
     */
    private Task scoopFromWater(AltoClef mod, BlockPos waterPos) {
        Optional<Rotation> reach = LookHelper.getReach(waterPos);
        if (reach.isPresent()) {
            if (mod.getClientBaritone().getPathingBehavior().isPathing()) {
                mod.getClientBaritone().getPathingBehavior().cancelEverything();
            }
            setDebugState("Filling glass bottle from water at " + waterPos.toShortString());
            LookHelper.lookAt(mod, reach.get(), false);
            if (LookHelper.isLookingAt(mod, reach.get()) && scoopTimer.elapsed()) {
                if (mod.getSlotHandler().forceEquipItem(Items.GLASS_BOTTLE)) {
                    mod.getInputControls().tryPress(Input.CLICK_RIGHT);
                    scoopTimer.reset();
                }
            }
            return null;
        }
        setDebugState("Walking to water at " + waterPos.toShortString());
        BlockPos shore = shoreStandNear(mod, waterPos);
        return new GetCloseToBlockTask(shore != null ? shore : waterPos.up());
    }

    /** Prefers solid dry footing beside the water source so we fill from shore without jumping in. */
    private static BlockPos shoreStandNear(AltoClef mod, BlockPos waterPos) {
        BlockPos best = null;
        double bestDist = Double.POSITIVE_INFINITY;
        for (Direction d : Direction.Type.HORIZONTAL) {
            BlockPos side = waterPos.offset(d);
            BlockPos stand = side.up();
            if (!mod.getChunkTracker().isChunkLoaded(stand)) continue;
            if (WorldHelper.isSolidBlock(side)
                    && !WorldHelper.isSolidBlock(stand)
                    && !WorldHelper.isSolidBlock(stand.up())
                    && mod.getWorld().getBlockState(stand).getBlock() != Blocks.WATER) {
                double dist = stand.getSquaredDistance(mod.getPlayer().getBlockPos());
                if (dist < bestDist) {
                    bestDist = dist;
                    best = stand;
                }
            }
        }
        return best;
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof FillWaterBottlesTask t && t.holdWater == holdWater;
    }

    @Override
    protected String toDebugString() {
        return "Fill water bottles to " + holdWater;
    }
}

package adris.altoclef.tasks.brewing;

import adris.altoclef.AltoClef;
import adris.altoclef.tasks.DoToClosestBlockTask;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.movement.TimeoutWanderTask;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.WorldHelper;
import adris.altoclef.util.time.TimerGame;
import baritone.api.utils.input.Input;
import net.minecraft.block.Blocks;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.RaycastContext;

import java.util.HashSet;
import java.util.function.Predicate;

/**
 * Fills held glass bottles from a nearby water source, the way a player does (right-click the water with a glass bottle
 * in hand), until the inventory holds {@code holdWater} exact Water Bottles.
 */
public final class FillWaterBottlesTask extends Task {

    private final int holdWater;
    private final HashSet<BlockPos> blacklist = new HashSet<>();
    private final TimerGame scoopTimer = new TimerGame(0.6);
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
        // Standing in a water source: the walk-in interact cannot aim at the block we are inside, so look straight
        // down at the surface and click, exactly as the bucket scoop does when it is in the liquid.
        BlockPos here = mod.getPlayer().getBlockPos();
        if (mod.getWorld().getBlockState(here).getBlock() == Blocks.WATER && WorldHelper.isSourceBlock(here, false)
                && mod.getPlayer().isOnGround()) {
            setDebugState("Scooping water while standing in it");
            if (!scoopTimer.elapsed()) {
                return null; // let the previous click land before the next one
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
            setDebugState("Filling glass bottles from water");
            return new DoToClosestBlockTask(
                    pos -> new InteractWithBlockTask(new ItemTarget(Items.GLASS_BOTTLE, 1), pos, true, new Vec3i(0, 1, 0)),
                    usable, Blocks.WATER);
        }
        setDebugState("Looking for a water source");
        return new TimeoutWanderTask();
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

package adris.altoclef.tasks.end;

import adris.altoclef.AltoClef;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.construction.PlaceBlockTask;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasks.movement.PickupDroppedItemTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;

import java.util.Optional;

/**
 * 100% vanilla-survival Dragon Egg pickup task using the classic torch-under-block gravity pop:
 * <ol>
 *   <li>If {@code Items.DRAGON_EGG} is already dropped on the ground, pick it up immediately.</li>
 *   <li>Locate {@code Blocks.DRAGON_EGG} near the End exit portal fountain.</li>
 *   <li>If the egg sits on unbreakable {@code Blocks.BEDROCK} (the exit portal spire), right-click/tap it
 *       once so it teleports onto nearby breakable End Stone.</li>
 *   <li>Ensure we hold at least one {@code Items.TORCH} (or craft one).</li>
 *   <li>Dig out {@code eggPos.down(2)} (and a side access cell if needed), place a {@code Blocks.TORCH} at
 *       {@code eggPos.down(2)}, then break the supporting block at {@code eggPos.down(1)} so the Dragon Egg
 *       falls onto the torch and pops into an obtainable item entity.</li>
 * </ol>
 */
public class CollectDragonEggTask extends Task {

    private int tapCooldownTicks;
    private BlockPos lastKnownEggPos;

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        mod.getBehaviour().push();
        mod.getBehaviour().addProtectedItems(Items.DRAGON_EGG, Items.TORCH);
        tapCooldownTicks = 0;
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();

        if (mod.getItemStorage().hasItem(Items.DRAGON_EGG)) {
            setDebugState("Dragon Egg secured in inventory!");
            return null;
        }

        // 1. If the egg is already dropped as an item entity, sprint to pick it up immediately!
        if (mod.getEntityTracker().itemDropped(Items.DRAGON_EGG)) {
            setDebugState("Picking up dropped Dragon Egg!");
            return new PickupDroppedItemTask(new ItemTarget(Items.DRAGON_EGG, 1), true);
        }

        // 2. Locate the Dragon Egg block in loaded chunks (scan around (0, y, 0) if scanner hasn't indexed it yet)
        Optional<BlockPos> eggOpt = mod.getBlockScanner().getNearestBlock(Blocks.DRAGON_EGG);
        if (eggOpt.isEmpty()) {
            eggOpt = scanNearFountain(mod);
        }
        if (eggOpt.isEmpty()) {
            // Walk back toward the central End fountain (0, 65, 0) so the chunk is loaded and scanned
            BlockPos fountain = new BlockPos(0, Math.max(60, WorldHelper.getGroundHeight(0, 0)), 0);
            setDebugState("Searching central End fountain for Dragon Egg");
            return new GetToBlockTask(fountain, false);
        }

        BlockPos eggPos = eggOpt.get();
        lastKnownEggPos = eggPos;
        BlockPos supportPos = eggPos.down();
        BlockPos torchPos = eggPos.down(2);
        Block supportBlock = mod.getWorld().getBlockState(supportPos).getBlock();

        // 3. If the egg is sitting directly on bedrock (exit portal spire), tap it once to teleport onto End Stone
        if (supportBlock == Blocks.BEDROCK || supportBlock == Blocks.END_PORTAL) {
            if (tapCooldownTicks > 0) {
                tapCooldownTicks--;
                setDebugState("Waiting for Dragon Egg teleport settle");
                return null;
            }
            tapCooldownTicks = 15;
            setDebugState("Tapping Dragon Egg off bedrock fountain at " + eggPos.toShortString());
            return new InteractWithBlockTask(eggPos);
        }

        // 4. Ensure we have a torch to pop the falling Dragon Egg
        if (!mod.getItemStorage().hasItem(Items.TORCH)) {
            setDebugState("Acquiring torch for Dragon Egg torch-pop");
            return TaskCatalogue.getItemTask(Items.TORCH, 1);
        }

        // 5. Place torch two blocks below the egg (digging out eggPos.down(2) first if solid)
        Block torchCell = mod.getWorld().getBlockState(torchPos).getBlock();
        if (torchCell != Blocks.TORCH && torchCell != Blocks.WALL_TORCH) {
            if (!mod.getWorld().getBlockState(torchPos).isAir()) {
                setDebugState("Clearing torch slot beneath Dragon Egg at " + torchPos.toShortString());
                return new DestroyBlockTask(torchPos);
            }
            // Ensure solid floor beneath torchPos so torch can be placed
            BlockPos floorPos = torchPos.down();
            if (mod.getWorld().getBlockState(floorPos).isAir()) {
                setDebugState("Placing floor under torch slot");
                return new PlaceBlockTask(floorPos, new Block[]{Blocks.END_STONE, Blocks.COBBLESTONE, Blocks.DIRT}, false, false);
            }
            setDebugState("Placing torch at " + torchPos.toShortString() + " beneath Dragon Egg");
            return new PlaceBlockTask(torchPos, new Block[]{Blocks.TORCH}, false, false);
        }

        // 6. Torch is in place at eggPos.down(2) — break the supporting block at eggPos.down(1)!
        if (!mod.getWorld().getBlockState(supportPos).isAir()) {
            setDebugState("Breaking support block " + supportPos.toShortString() + " to drop Dragon Egg onto torch");
            return new DestroyBlockTask(supportPos);
        }

        // Wait a tick for the falling block to pop into an item entity
        setDebugState("Waiting for Dragon Egg item drop");
        return new GetToBlockTask(torchPos, false);
    }

    private Optional<BlockPos> scanNearFountain(AltoClef mod) {
        if (mod.getWorld() == null) {
            return Optional.empty();
        }
        BlockPos center = lastKnownEggPos != null ? lastKnownEggPos : new BlockPos(0, 65, 0);
        for (int dx = -16; dx <= 16; dx++) {
            for (int dz = -16; dz <= 16; dz++) {
                for (int dy = -12; dy <= 16; dy++) {
                    BlockPos p = center.add(dx, dy, dz);
                    if (mod.getWorld().getBlockState(p).getBlock() == Blocks.DRAGON_EGG) {
                        return Optional.of(p);
                    }
                }
            }
        }
        return Optional.empty();
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef.getInstance().getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof CollectDragonEggTask;
    }

    @Override
    protected String toDebugString() {
        return "Collect Dragon Egg (vanilla torch-pop)";
    }

    @Override
    public boolean isFinished() {
        return AltoClef.getInstance().getItemStorage().hasItem(Items.DRAGON_EGG);
    }
}

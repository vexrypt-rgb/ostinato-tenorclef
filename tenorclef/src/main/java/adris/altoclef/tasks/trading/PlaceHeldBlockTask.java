package adris.altoclef.tasks.trading;

import adris.altoclef.AltoClef;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.LookHelper;
import net.minecraft.block.Block;
import net.minecraft.item.Item;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/**
 * Places one block exactly where it was, the way a player does: stand within reach, look at the top face of the
 * block underneath, and right-click with the item in hand. Used to put a lectern back, where Baritone's schematic
 * builder proved unreliable for a lone directional block (it often loops "Failed to place" beside a clear spot).
 * Never breaks anything and never places anywhere but {@code target}.
 */
public class PlaceHeldBlockTask extends Task {

    private static final double REACH = 4.0;
    private static final int CLICK_EVERY_TICKS = 4;

    private final BlockPos target;
    private final Block block;
    private final Item item;
    private final Direction facing;
    private int ticks;

    /**
     * @param facing the way the placed block must face (a lectern faces the player who places it, so the player stands
     *               on that side of the spot); null for any facing
     */
    public PlaceHeldBlockTask(BlockPos target, Block block, Item item, Direction facing) {
        this.target = target;
        this.block = block;
        this.item = item;
        this.facing = facing;
    }

    @Override
    protected void onStart() {
        ticks = 0;
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getPlayer() == null) {
            return null;
        }
        // The spot must be free of the player and of villagers; the caller waits/steps away before asking us.
        BlockPos support = target.down();
        double dx = mod.getPlayer().getX() - (target.getX() + 0.5);
        double dz = mod.getPlayer().getZ() - (target.getZ() + 0.5);
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        boolean onFacingSide = facing == null
                || (facing.getOffsetX() != 0 && facing.getOffsetX() * dx > 1.0 && Math.abs(dz) < 0.9)
                || (facing.getOffsetZ() != 0 && facing.getOffsetZ() * dz > 1.0 && Math.abs(dx) < 0.9);
        if (horizontal > REACH - 0.5 || mod.getPlayer().getY() - target.getY() > 2.5 || !onFacingSide) {
            setDebugState("Moving into position to place at " + target.toShortString());
            BlockPos stand = VillagerWorld.standableNeighbor(mod, target, facing);
            return stand != null ? new GetToBlockTask(stand, false) : null;
        }
        if (mod.getClientBaritone().getPathingBehavior().isPathing()
                && mod.getClientBaritone().getPathingBehavior().isSafeToCancel()) {
            mod.getClientBaritone().getPathingBehavior().cancelEverything();
        }
        if (!mod.getSlotHandler().forceEquipItem(item)) {
            setDebugState("Equipping " + item);
            return null;
        }
        // Aim at the top face of the support block; the ray passes through the (empty) target space.
        LookHelper.lookAt(mod, support, Direction.UP);
        HitResult hit = BotClientBridge.crosshairTarget();
        if (!(hit instanceof BlockHitResult bhr) || !bhr.getBlockPos().equals(support) || bhr.getSide() != Direction.UP) {
            setDebugState("Aiming at the floor under " + target.toShortString());
            return null;
        }
        if (++ticks % CLICK_EVERY_TICKS != 0) {
            setDebugState("Placing " + block + " at " + target.toShortString());
            return null;
        }
        ActionResult result = BotClientBridge.interactBlock(Hand.MAIN_HAND, bhr);
        if (result == ActionResult.SUCCESS) {
            mod.getPlayer().swingHand(Hand.MAIN_HAND);
        }
        setDebugState("Placing " + block + " at " + target.toShortString() + " -> " + result);
        return null;
    }

    @Override
    protected void onStop(Task interruptTask) {
    }

    @Override
    public boolean isFinished() {
        AltoClef mod = AltoClef.getInstance();
        return mod != null && mod.getWorld() != null && mod.getWorld().getBlockState(target).getBlock() == block;
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof PlaceHeldBlockTask that && that.target.equals(target) && that.block == block
                && java.util.Objects.equals(that.facing, facing);
    }

    @Override
    protected String toDebugString() {
        return "Place held " + block + " at " + target.toShortString();
    }
}

package adris.altoclef.tasks.end;

import adris.altoclef.AltoClef;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.entity.KillEntitiesTask;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasks.movement.PickupDroppedItemTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Blocks;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.Optional;

/**
 * 100% vanilla-survival End Gateway entry task:
 * Locates an {@code Blocks.END_GATEWAY} around the main End island rim (~96 blocks from 0,0),
 * ensures the bot holds an {@code Items.ENDER_PEARL}, navigates next to the gateway, aims directly
 * at the 1x1 gateway portal block center, and throws an Ender Pearl to teleport to the outer End islands.
 */
public class EnterEndGatewayTask extends Task {

    private static final double OUTER_ISLAND_DIST = 450.0;
    private int throwCooldownTicks;
    private int searchAngleDeg;

    public static boolean isOnOuterEndIslands(AltoClef mod) {
        if (WorldHelper.getCurrentDimension() != Dimension.END || mod.getPlayer() == null) {
            return false;
        }
        double x = mod.getPlayer().getX();
        double z = mod.getPlayer().getZ();
        return Math.hypot(x, z) >= OUTER_ISLAND_DIST;
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        mod.getBehaviour().push();
        mod.getBehaviour().addProtectedItems(Items.ENDER_PEARL, Items.END_STONE, Items.COBBLESTONE);
        throwCooldownTicks = 0;
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (isOnOuterEndIslands(mod)) {
            setDebugState("Arrived on Outer End Islands!");
            return null;
        }

        // 1. Need at least 1 Ender Pearl to throw into the 1x1 End Gateway
        if (mod.getEntityTracker().itemDropped(Items.ENDER_PEARL)) {
            setDebugState("Picking up dropped Ender Pearl");
            return new PickupDroppedItemTask(new ItemTarget(Items.ENDER_PEARL, 1), true);
        }
        if (!mod.getItemStorage().hasItem(Items.ENDER_PEARL)) {
            setDebugState("Hunting Endermen on main island for Ender Pearl");
            return new KillEntitiesTask(EndermanEntity.class);
        }

        // 2. Locate an End Gateway block
        Optional<BlockPos> gwOpt = mod.getBlockScanner().getNearestBlock(Blocks.END_GATEWAY);
        if (gwOpt.isEmpty()) {
            gwOpt = scanForGateway(mod);
        }
        if (gwOpt.isEmpty()) {
            // Walk along the 88-block rim around (0, 0) where vanilla spawns End Gateways
            double rad = Math.toRadians(searchAngleDeg);
            int tx = (int) Math.round(Math.cos(rad) * 86.0);
            int tz = (int) Math.round(Math.sin(rad) * 86.0);
            if (mod.getPlayer() != null && Math.hypot(mod.getPlayer().getX() - tx, mod.getPlayer().getZ() - tz) < 12.0) {
                searchAngleDeg = (searchAngleDeg + 30) % 360;
            }
            setDebugState("Scanning End island rim for End Gateway (angle=" + searchAngleDeg + ")");
            return new GetToBlockTask(new BlockPos(tx, 64, tz), false);
        }

        BlockPos gw = gwOpt.get();
        // Stand 3 blocks inward toward (0,0) from the gateway at safe footing
        double len = Math.max(1.0, Math.hypot(gw.getX(), gw.getZ()));
        int standX = gw.getX() - (int) Math.round((gw.getX() / len) * 3.0);
        int standZ = gw.getZ() - (int) Math.round((gw.getZ() / len) * 3.0);
        BlockPos standPos = new BlockPos(standX, gw.getY() - 1, standZ);

        double distToGw = mod.getPlayer().getPos().distanceTo(Vec3d.ofCenter(gw));
        if (distToGw > 5.0) {
            setDebugState("Approaching End Gateway at " + gw.toShortString());
            return new GetToBlockTask(standPos, false);
        }

        // 3. Aim directly at the 1x1 gateway portal block center and throw Ender Pearl
        if (throwCooldownTicks > 0) {
            throwCooldownTicks--;
            setDebugState("Waiting for Ender Pearl gateway teleport...");
            return null;
        }
        if (mod.getSlotHandler().forceEquipItem(Items.ENDER_PEARL)) {
            LookHelper.lookAt(mod, Vec3d.ofCenter(gw));
            BotClientBridge.useHeldItem();
            throwCooldownTicks = 30;
            setDebugState("Throwing Ender Pearl into End Gateway at " + gw.toShortString());
        }
        return null;
    }

    private Optional<BlockPos> scanForGateway(AltoClef mod) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            return Optional.empty();
        }
        BlockPos p = mod.getPlayer().getBlockPos();
        for (int dx = -32; dx <= 32; dx += 2) {
            for (int dz = -32; dz <= 32; dz += 2) {
                for (int y = 55; y <= 90; y++) {
                    BlockPos pos = new BlockPos(p.getX() + dx, y, p.getZ() + dz);
                    if (mod.getWorld().getBlockState(pos).getBlock() == Blocks.END_GATEWAY) {
                        return Optional.of(pos);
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
        return other instanceof EnterEndGatewayTask;
    }

    @Override
    protected String toDebugString() {
        return "Enter End Gateway (Ender Pearl)";
    }

    @Override
    public boolean isFinished() {
        return isOnOuterEndIslands(AltoClef.getInstance());
    }
}

package adris.altoclef.tasks.end;

import adris.altoclef.AltoClef;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.entity.KillEntitiesTask;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasks.movement.PickupDroppedItemTask;
import adris.altoclef.tasks.resources.CollectBlockByOneTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.LookHelper;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.mob.ShulkerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.Optional;

/**
 * 100% vanilla-survival Outer End Island &amp; End City / End Ship looter:
 * <ol>
 *   <li>Bridges/explores outer End islands safely (carrying End Stone building blocks).</li>
 *   <li>Opportunistically harvests Chorus Fruit / Chorus Flower / Purpur / End Rods / Shulker Shells.</li>
 *   <li>Detects End Cities via {@code PURPUR_BLOCK} / {@code PURPUR_PILLAR} / {@code END_STONE_BRICKS}.</li>
 *   <li>Scans tracked {@code ItemFrameEntity} entities for {@code Items.ELYTRA}, walks/pillars to the End Ship,
 *       punches the Item Frame, and picks up {@code Items.ELYTRA} (plus mines {@code DRAGON_WALL_HEAD}).</li>
 * </ol>
 */
public class LootEndCityTask extends Task {

    private final boolean alsoCollectDragonHead;
    private int spiralStep;
    private int attackCooldown;
    private BlockPos currentWaypoint;

    public LootEndCityTask() {
        this(true);
    }

    public LootEndCityTask(boolean alsoCollectDragonHead) {
        this.alsoCollectDragonHead = alsoCollectDragonHead;
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        mod.getBehaviour().push();
        mod.getBehaviour().addProtectedItems(
                Items.ELYTRA, Items.DRAGON_HEAD, Items.DRAGON_EGG,
                Items.SHULKER_SHELL, Items.END_STONE, Items.CHORUS_FRUIT, Items.CHORUS_FLOWER,
                Items.PURPUR_BLOCK, Items.END_ROD);
        spiralStep = 0;
        attackCooldown = 0;
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();

        boolean hasElytra = mod.getItemStorage().hasItem(Items.ELYTRA);
        boolean hasHead = !alsoCollectDragonHead || mod.getItemStorage().hasItem(Items.DRAGON_HEAD);
        if (hasElytra && hasHead) {
            setDebugState("End Ship loot complete (Elytra + Dragon Head)");
            return null;
        }

        // 1. Always pick up dropped high-value End loot immediately
        if (mod.getEntityTracker().itemDropped(Items.ELYTRA)) {
            setDebugState("Picking up dropped Elytra!");
            return new PickupDroppedItemTask(new ItemTarget(Items.ELYTRA, 1), true);
        }
        if (mod.getEntityTracker().itemDropped(Items.DRAGON_HEAD)) {
            setDebugState("Picking up dropped Dragon Head!");
            return new PickupDroppedItemTask(new ItemTarget(Items.DRAGON_HEAD, 1), true);
        }
        if (mod.getEntityTracker().itemDropped(Items.SHULKER_SHELL)) {
            setDebugState("Picking up dropped Shulker Shell");
            return new PickupDroppedItemTask(new ItemTarget(Items.SHULKER_SHELL, 1), true);
        }

        // 2. Keep plenty of End Stone for safe outer-island bridging & End Ship pillaring
        if (mod.getItemStorage().getItemCount(Items.END_STONE, Items.COBBLESTONE, Items.NETHERRACK) < 32) {
            setDebugState("Mining End Stone for safe void bridging");
            return new CollectBlockByOneTask.CollectEndStoneTask(64);
        }

        // 3. Check for an ItemFrame holding Elytra (End Ship treasure room!)
        if (!hasElytra) {
            ItemFrameEntity elytraFrame = findElytraFrame(mod);
            if (elytraFrame != null) {
                double dist = mod.getPlayer().getPos().distanceTo(elytraFrame.getPos());
                if (dist <= 3.8) {
                    LookHelper.lookAt(mod, elytraFrame.getPos());
                    if (attackCooldown <= 0) {
                        BotClientBridge.attackEntity(elytraFrame);
                        attackCooldown = 8;
                    } else {
                        attackCooldown--;
                    }
                    setDebugState("Popping Elytra from End Ship Item Frame!");
                    return null;
                }
                setDebugState("Navigating to End Ship Elytra Item Frame at " + elytraFrame.getBlockPos().toShortString());
                return new GetToBlockTask(elytraFrame.getBlockPos(), false);
            }
        }

        // 4. Mine Dragon Head on the End Ship prow once spotted
        if (alsoCollectDragonHead && !hasHead) {
            Optional<BlockPos> headPos = mod.getBlockScanner().getNearestBlock(Blocks.DRAGON_WALL_HEAD, Blocks.DRAGON_HEAD);
            if (headPos.isPresent()) {
                setDebugState("Mining Dragon Head on End Ship prow at " + headPos.get().toShortString());
                return new DestroyBlockTask(headPos.get());
            }
        }

        // 5. Clear hostile Shulkers in immediate danger range (< 12 blocks)
        Optional<Entity> shulker = mod.getEntityTracker().getClosestEntity(ShulkerEntity.class);
        if (shulker.isPresent() && shulker.get().isInRange(mod.getPlayer(), 12.0)) {
            setDebugState("Clearing nearby Shulker for safety & Shulker Shell");
            return new KillEntitiesTask(ShulkerEntity.class);
        }

        // 6. Opportunistically collect Chorus Fruit / Flower if we don't have any yet
        if (!mod.getItemStorage().hasItem(Items.CHORUS_FLOWER)) {
            Optional<BlockPos> flower = mod.getBlockScanner().getNearestBlock(Blocks.CHORUS_FLOWER);
            if (flower.isPresent() && flower.get().isWithinDistance(mod.getPlayer().getPos(), 24.0)) {
                setDebugState("Harvesting Chorus Flower");
                return new DestroyBlockTask(flower.get());
            }
        }

        // 7. If an End City is spotted (Purpur / End Stone Bricks), climb/search toward its highest Purpur structures
        Optional<BlockPos> purpur = mod.getBlockScanner().getNearestBlock(
                Blocks.PURPUR_BLOCK, Blocks.PURPUR_PILLAR, Blocks.END_ROD, Blocks.END_STONE_BRICKS);
        if (purpur.isPresent()) {
            BlockPos target = purpur.get();
            setDebugState("Exploring End City / searching for End Ship near " + target.toShortString());
            return new GetToBlockTask(target.up(), false);
        }

        // 8. Expanding spiral exploration across the outer End islands
        if (currentWaypoint == null || mod.getPlayer().getPos().distanceTo(Vec3d.ofCenter(currentWaypoint)) < 16.0) {
            spiralStep++;
            int leg = (spiralStep / 2) + 1;
            int stepDist = 96;
            int dx = 0, dz = 0;
            switch (spiralStep % 4) {
                case 0 -> dx = leg * stepDist;
                case 1 -> dz = leg * stepDist;
                case 2 -> dx = -leg * stepDist;
                default -> dz = -leg * stepDist;
            }
            BlockPos base = mod.getPlayer().getBlockPos();
            currentWaypoint = new BlockPos(base.getX() + dx, 62, base.getZ() + dz);
        }
        setDebugState("Exploring Outer End Islands for End City -> " + currentWaypoint.toShortString());
        return new GetToBlockTask(currentWaypoint, false);
    }

    private ItemFrameEntity findElytraFrame(AltoClef mod) {
        for (Entity e : BotClientBridge.entities()) {
            if (e instanceof ItemFrameEntity frame && !frame.isRemoved()) {
                if (frame.getHeldItemStack() != null && frame.getHeldItemStack().getItem() == Items.ELYTRA) {
                    return frame;
                }
            }
        }
        return null;
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef.getInstance().getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof LootEndCityTask o && o.alsoCollectDragonHead == this.alsoCollectDragonHead;
    }

    @Override
    protected String toDebugString() {
        return "Loot End City & End Ship (Elytra)";
    }

    @Override
    public boolean isFinished() {
        AltoClef mod = AltoClef.getInstance();
        return mod.getItemStorage().hasItem(Items.ELYTRA)
                && (!alsoCollectDragonHead || mod.getItemStorage().hasItem(Items.DRAGON_HEAD));
    }
}

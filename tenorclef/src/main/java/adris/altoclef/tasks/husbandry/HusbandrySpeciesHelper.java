package adris.altoclef.tasks.husbandry;

import adris.altoclef.AltoClef;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.util.helpers.ItemHelper;
//#if MC < 260000
import net.minecraft.block.BlockState;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.passive.ChickenEntity;
import net.minecraft.entity.passive.CowEntity;
import net.minecraft.entity.passive.PassiveEntity;
import net.minecraft.entity.passive.PigEntity;
import net.minecraft.entity.passive.SheepEntity;
import net.minecraft.entity.player.PlayerEntity;
//#else
//$$ import net.minecraft.world.level.block.state.BlockState;
//$$ import net.minecraft.world.level.block.FenceGateBlock;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.Leashable;
//$$ import net.minecraft.world.entity.animal.Animal;
//$$ import net.minecraft.world.entity.animal.chicken.Chicken;
//$$ import net.minecraft.world.entity.animal.cow.Cow;
//$$ import net.minecraft.world.entity.animal.pig.Pig;
//$$ import net.minecraft.world.entity.animal.sheep.Sheep;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.entity.player.Player;
//#endif
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;

/**
 * MC-version-bridged helpers for inspecting farm animals, breed/tempt items, cull drops,
 * fence-gate state, and sweep-safe culling weapons using strictly client-visible state.
 */
public final class HusbandrySpeciesHelper {

    private static final Item[] COW_SHEEP_FEED = {Items.WHEAT};
    private static final Item[] PIG_FEED = {Items.CARROT, Items.POTATO, Items.BEETROOT};
    private static final Item[] CHICKEN_FEED = {
            Items.WHEAT_SEEDS,
            Items.MELON_SEEDS,
            Items.PUMPKIN_SEEDS,
            Items.BEETROOT_SEEDS
            //#if MC >= 260000
            //$$ , Items.TORCHFLOWER_SEEDS, Items.PITCHER_POD
            //#endif
    };

    private static final Item[] COW_DROPS = {Items.BEEF, Items.LEATHER};
    private static final Item[] PIG_DROPS = {Items.PORKCHOP};
    private static final Item[] CHICKEN_DROPS = {Items.CHICKEN, Items.FEATHER};
    private static final Item[] SHEEP_DROPS = buildSheepDrops();

    private static Item[] buildSheepDrops() {
        Item[] wool = ItemHelper.WOOL;
        Item[] out = new Item[wool.length + 1];
        out[0] = Items.MUTTON;
        System.arraycopy(wool, 0, out, 1, wool.length);
        return out;
    }

    /** Axes never deal sweeping AoE damage in Minecraft Java, protecting nearby calves and named animals. */
    private static final Item[] SAFE_CULL_AXES = {
            Items.NETHERITE_AXE, Items.DIAMOND_AXE, Items.IRON_AXE,
            Items.STONE_AXE, Items.GOLDEN_AXE, Items.WOODEN_AXE
    };

    private static final Item[] SWORD_ITEMS = {
            Items.NETHERITE_SWORD, Items.DIAMOND_SWORD, Items.IRON_SWORD,
            Items.STONE_SWORD, Items.GOLDEN_SWORD, Items.WOODEN_SWORD
    };

    private HusbandrySpeciesHelper() {
    }

    public static Item[] breedItems(AnimalSpecies species) {
        return switch (species) {
            case COW, SHEEP -> COW_SHEEP_FEED;
            case PIG -> PIG_FEED;
            case CHICKEN -> CHICKEN_FEED;
        };
    }

    public static Item[] dropItems(AnimalSpecies species) {
        return switch (species) {
            case COW -> COW_DROPS;
            case SHEEP -> SHEEP_DROPS;
            case PIG -> PIG_DROPS;
            case CHICKEN -> CHICKEN_DROPS;
        };
    }

    public static boolean matchesSpecies(Entity entity, AnimalSpecies species) {
        if (entity == null || species == null) {
            return false;
        }
        //#if MC >= 260000
        //$$ return switch (species) {
        //$$     case COW -> entity instanceof Cow;
        //$$     case SHEEP -> entity instanceof Sheep;
        //$$     case PIG -> entity instanceof Pig;
        //$$     case CHICKEN -> entity instanceof Chicken;
        //$$ };
        //#else
        return switch (species) {
            case COW -> entity.getClass() == CowEntity.class;
            case SHEEP -> entity.getClass() == SheepEntity.class;
            case PIG -> entity.getClass() == PigEntity.class;
            case CHICKEN -> entity.getClass() == ChickenEntity.class;
        };
        //#endif
    }

    public static boolean isBaby(Entity entity) {
        if (entity == null) return false;
        //#if MC >= 260000
        //$$ return entity instanceof Animal animal && animal.isBaby();
        //#else
        return entity instanceof PassiveEntity passive && passive.isBaby();
        //#endif
    }

    public static boolean isNamed(Entity entity) {
        return entity != null && entity.hasCustomName();
    }

    public static boolean isLeashedToPlayer(Entity entity, AltoClef mod) {
        if (entity == null || mod == null || mod.getPlayer() == null) {
            return false;
        }
        //#if MC >= 260000
        //$$ if (entity instanceof Leashable leashable) {
        //$$     Entity holder = leashable.getLeashHolder();
        //$$     return holder != null && holder.getId() == mod.getPlayer().getId();
        //$$ }
        //$$ return false;
        //#elseif MC >= 12100
        if (entity instanceof MobEntity mob) {
            Entity holder = mob.getLeashHolder();
            return holder != null && holder.getId() == mod.getPlayer().getId();
        }
        return false;
        //#else
        //$$ if (entity instanceof MobEntity mob) {
        //$$     Entity holder = mob.getHoldingEntity();
        //$$     return holder != null && holder.getId() == mod.getPlayer().getId();
        //$$ }
        //$$ return false;
        //#endif
    }

    public static boolean isLeashedToOther(Entity entity, AltoClef mod) {
        if (entity == null || mod == null || mod.getPlayer() == null) {
            return false;
        }
        //#if MC >= 260000
        //$$ if (entity instanceof Leashable leashable && leashable.isLeashed()) {
        //$$     Entity holder = leashable.getLeashHolder();
        //$$     return holder == null || holder.getId() != mod.getPlayer().getId();
        //$$ }
        //$$ return false;
        //#elseif MC >= 12100
        if (entity instanceof MobEntity mob && mob.isLeashed()) {
            Entity holder = mob.getLeashHolder();
            return holder == null || holder.getId() != mod.getPlayer().getId();
        }
        return false;
        //#else
        //$$ if (entity instanceof MobEntity mob && mob.isLeashed()) {
        //$$     Entity holder = mob.getHoldingEntity();
        //$$     return holder == null || holder.getId() != mod.getPlayer().getId();
        //$$ }
        //$$ return false;
        //#endif
    }

    public static boolean isFenceGateOpen(AltoClef mod, BlockPos pos) {
        if (mod == null || mod.getWorld() == null || pos == null || !mod.getChunkTracker().isChunkLoaded(pos)) {
            return false;
        }
        BlockState state = mod.getWorld().getBlockState(pos);
        if (!(state.getBlock() instanceof FenceGateBlock)) {
            return false;
        }
        //#if MC >= 260000
        //$$ return state.getValue(FenceGateBlock.OPEN);
        //#else
        return state.get(FenceGateBlock.OPEN);
        //#endif
    }

    public static int countFeed(AltoClef mod, AnimalSpecies species) {
        if (mod == null) return 0;
        return mod.getItemStorage().getItemCount(breedItems(species));
    }

    public static boolean equipFeed(AltoClef mod, AnimalSpecies species) {
        if (mod == null) return false;
        return mod.getSlotHandler().forceEquipItem(breedItems(species));
    }

    public static void deequipFeed(AltoClef mod, AnimalSpecies species) {
        if (mod == null || mod.getPlayer() == null) return;
        Item[] items = breedItems(species);
        ItemStack held = mod.getPlayer().getMainHandStack();
        for (Item item : items) {
            if (held.isOf(item)) {
                mod.getSlotHandler().forceDeequip(st -> {
                    for (Item f : items) {
                        if (st.isOf(f)) return true;
                    }
                    return false;
                });
                return;
            }
        }
    }

    public static boolean isSword(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        for (Item s : SWORD_ITEMS) {
            if (stack.isOf(s)) return true;
        }
        return false;
    }

    /**
     * Equips a sweep-safe melee weapon for culling (prefers an axe; NEVER equips a sword so AoE
     * sweep damage can never touch a nearby calf or named animal).
     */
    public static void equipSafeCullWeapon(AltoClef mod, AnimalSpecies species) {
        if (mod == null || mod.getPlayer() == null) return;
        for (Item axe : SAFE_CULL_AXES) {
            if (mod.getItemStorage().hasItem(axe)) {
                mod.getSlotHandler().forceEquipItem(axe);
                return;
            }
        }
        // No axe: ensure we are NOT holding a sword, breed feed, or lead.
        ItemStack held = mod.getPlayer().getMainHandStack();
        if (isSword(held) || held.isOf(Items.LEAD)) {
            mod.getSlotHandler().forceDeequip(st -> isSword(st) || st.isOf(Items.LEAD));
        }
        deequipFeed(mod, species);
    }

    /**
     * Counts species drop items in player inventory plus live ground {@link ItemEntity} stacks
     * inside/near the pen so culling verifies drops strictly from client-visible state.
     */
    public static int countObservedDrops(AltoClef mod, AnimalSpecies species, PenBounds pen) {
        if (mod == null) return 0;
        Item[] drops = dropItems(species);
        int total = mod.getItemStorage().getItemCount(drops);
        double cx = pen.centerX();
        double cy = pen.centerY();
        double cz = pen.centerZ();
        double maxDistSq = 12.0 * 12.0;
        for (Entity e : BotClientBridge.entities()) {
            if (!e.isAlive()) continue;
            if (e instanceof ItemEntity itemEntity) {
                double dx = e.getX() - cx;
                double dy = e.getY() - cy;
                double dz = e.getZ() - cz;
                if (dx * dx + dy * dy + dz * dz > maxDistSq) continue;
                //#if MC >= 260000
                //$$ ItemStack st = itemEntity.getItem();
                //#else
                ItemStack st = itemEntity.getStack();
                //#endif
                if (st.isEmpty()) continue;
                for (Item d : drops) {
                    if (st.isOf(d)) {
                        total += st.getCount();
                        break;
                    }
                }
            }
        }
        return total;
    }

    public static Entity findNearestSpeciesEntity(AltoClef mod, AnimalSpecies species, double maxRange) {
        if (mod == null || mod.getPlayer() == null) return null;
        Entity best = null;
        double bestDistSq = maxRange * maxRange;
        for (Entity e : BotClientBridge.entities()) {
            if (!matchesSpecies(e, species) || !e.isAlive()) continue;
            double d2 = e.squaredDistanceTo(mod.getPlayer());
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                best = e;
            }
        }
        return best;
    }
}

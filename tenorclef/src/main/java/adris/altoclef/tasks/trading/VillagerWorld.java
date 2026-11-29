package adris.altoclef.tasks.trading;

import adris.altoclef.AltoClef;
import adris.altoclef.headless.BotClientBridge;
import net.minecraft.entity.Entity;
import net.minecraft.entity.passive.MerchantEntity;
import net.minecraft.screen.MerchantScreenHandler;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The only place the villager acquisition layer reads client-visible villager and workstation state.
 * Everything here is what an ordinary player can see: synced entity data, the merchant screen, and loaded blocks.
 * (A villager's job-site memory is NOT synced, so workstation ownership is inferred by {@link LecternSafetyPolicy}.)
 */
public final class VillagerWorld {

    /** Blocks within this horizontal radius of a villager count as "workstation access" for restock purposes. */
    public static final int WORKSTATION_ACCESS_RADIUS = 16;
    public static final int WORKSTATION_ACCESS_HEIGHT = 6;
    public static final String LECTERN_BLOCK_ID = "minecraft:lectern";

    private static final Map<String, String> WORKSTATION_BY_PROFESSION = Map.ofEntries(
            Map.entry("minecraft:armorer", "minecraft:blast_furnace"),
            Map.entry("minecraft:butcher", "minecraft:smoker"),
            Map.entry("minecraft:cartographer", "minecraft:cartography_table"),
            Map.entry("minecraft:cleric", "minecraft:brewing_stand"),
            Map.entry("minecraft:farmer", "minecraft:composter"),
            Map.entry("minecraft:fisherman", "minecraft:barrel"),
            Map.entry("minecraft:fletcher", "minecraft:fletching_table"),
            Map.entry("minecraft:leatherworker", "minecraft:cauldron"),
            Map.entry("minecraft:librarian", LECTERN_BLOCK_ID),
            Map.entry("minecraft:mason", "minecraft:stonecutter"),
            Map.entry("minecraft:shepherd", "minecraft:loom"),
            Map.entry("minecraft:toolsmith", "minecraft:smithing_table"),
            Map.entry("minecraft:weaponsmith", "minecraft:grindstone"));

    private VillagerWorld() {
    }

    public static String id(MerchantEntity merchant) {
        UUID uuid = merchant.getUuid();
        return uuid != null ? uuid.toString() : Integer.toString(merchant.getId());
    }

    public static String label(MerchantEntity merchant) {
        String p = profession(merchant);
        return p.substring(p.indexOf(':') + 1) + "#" + merchant.getId();
    }

    /** Registry id of the villager's profession, {@code minecraft:wandering_trader} for traders. */
    public static String profession(MerchantEntity merchant) {
        //#if MC >= 260000
        //$$ if (merchant instanceof net.minecraft.world.entity.npc.villager.Villager v) {
        //$$     return v.getVillagerData().profession().unwrapKey()
        //$$             .map(k -> k.identifier().toString().toLowerCase(Locale.ROOT)).orElse("minecraft:none");
        //$$ }
        //#elseif MC >= 12105
        //$$ if (merchant instanceof net.minecraft.entity.passive.VillagerEntity v) {
        //$$     return v.getVillagerData().profession().getKey()
        //$$             .map(k -> k.getValue().toString().toLowerCase(Locale.ROOT)).orElse("minecraft:none");
        //$$ }
        //#else
        if (merchant instanceof net.minecraft.entity.passive.VillagerEntity v) {
            net.minecraft.util.Identifier id = net.minecraft.registry.Registries.VILLAGER_PROFESSION
                    .getId(v.getVillagerData().getProfession());
            return id == null ? "minecraft:none" : id.toString().toLowerCase(Locale.ROOT);
        }
        //#endif
        return "minecraft:wandering_trader";
    }

    public static int level(MerchantEntity merchant) {
        //#if MC >= 260000
        //$$ if (merchant instanceof net.minecraft.world.entity.npc.villager.Villager v) {
        //$$     return v.getVillagerData().level();
        //$$ }
        //#elseif MC >= 12105
        //$$ if (merchant instanceof net.minecraft.entity.passive.VillagerEntity v) {
        //$$     return v.getVillagerData().level();
        //$$ }
        //#else
        if (merchant instanceof net.minecraft.entity.passive.VillagerEntity v) {
            return v.getVillagerData().getLevel();
        }
        //#endif
        return 1;
    }

    public static boolean isVillager(Entity entity) {
        //#if MC >= 260000
        //$$ return entity instanceof net.minecraft.world.entity.npc.villager.Villager;
        //#else
        return entity instanceof net.minecraft.entity.passive.VillagerEntity;
        //#endif
    }

    /** Trader XP shown on the open merchant screen (0 for a villager that was never traded with). */
    public static int traderXp(MerchantScreenHandler handler) {
        //#if MC >= 260000
        //$$ return handler.getTraderXp();
        //#else
        return handler.getExperience();
        //#endif
    }

    public static int traderLevel(MerchantScreenHandler handler) {
        //#if MC >= 260000
        //$$ return handler.getTraderLevel();
        //#else
        return handler.getLevelProgress();
        //#endif
    }

    public static LecternSafetyPolicy.Point positionOf(Entity entity) {
        return new LecternSafetyPolicy.Point(entity.getX(), entity.getY(), entity.getZ());
    }

    public static MerchantEntity find(String id) {
        if (id == null) {
            return null;
        }
        for (Entity entity : BotClientBridge.entities()) {
            if (entity instanceof MerchantEntity m && m.isAlive() && id.equals(id(m))) {
                return m;
            }
        }
        return null;
    }

    /** Every adult villager the client currently knows about; each could hold a claim on a lectern. */
    public static List<MerchantEntity> allVillagers() {
        List<MerchantEntity> result = new ArrayList<>();
        for (Entity entity : BotClientBridge.entities()) {
            if (isVillager(entity) && entity instanceof MerchantEntity m && m.isAlive() && !m.isBaby()) {
                result.add(m);
            }
        }
        return result;
    }

    public static String worldKey(AltoClef mod) {
        if (mod.getWorld() == null) {
            return "none";
        }
        //#if MC >= 260000
        //$$ return mod.getWorld().dimension().identifier().toString();
        //#else
        return mod.getWorld().getRegistryKey().getValue().toString();
        //#endif
    }

    public static String blockIdAt(AltoClef mod, BlockPos pos) {
        //#if MC >= 260000
        //$$ return net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(mod.getWorld().getBlockState(pos).getBlock()).toString();
        //#else
        return net.minecraft.registry.Registries.BLOCK.getId(mod.getWorld().getBlockState(pos).getBlock()).toString();
        //#endif
    }

    public static boolean isLecternAt(AltoClef mod, BlockPos pos) {
        return LECTERN_BLOCK_ID.equals(blockIdAt(mod, pos));
    }

    /** True when the block at {@code pos} is a lectern that holds a book (never broken by a reroll). */
    public static boolean lecternHasBook(AltoClef mod, BlockPos pos) {
        var state = mod.getWorld().getBlockState(pos);
        return state.contains(net.minecraft.block.LecternBlock.HAS_BOOK) && state.get(net.minecraft.block.LecternBlock.HAS_BOOK);
    }

    /** Heuristic for "can restock": the villager's profession workstation block is loaded within reach of it. */
    public static boolean hasWorkstationAccess(AltoClef mod, MerchantEntity merchant) {
        String wanted = WORKSTATION_BY_PROFESSION.get(profession(merchant));
        if (wanted == null || mod.getWorld() == null) {
            return false;
        }
        BlockPos center = merchant.getBlockPos();
        for (int dx = -WORKSTATION_ACCESS_RADIUS; dx <= WORKSTATION_ACCESS_RADIUS; dx++) {
            for (int dz = -WORKSTATION_ACCESS_RADIUS; dz <= WORKSTATION_ACCESS_RADIUS; dz++) {
                for (int dy = -WORKSTATION_ACCESS_HEIGHT; dy <= WORKSTATION_ACCESS_HEIGHT; dy++) {
                    BlockPos cursor = new BlockPos(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (wanted.equals(blockIdAt(mod, cursor))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Lecterns in a small box around a villager, for {@link LecternSafetyPolicy}. */
    public static List<LecternSafetyPolicy.Lectern> lecternsNear(AltoClef mod, MerchantEntity merchant, int radius) {
        List<LecternSafetyPolicy.Lectern> result = new ArrayList<>();
        if (mod.getWorld() == null) {
            return result;
        }
        BlockPos center = merchant.getBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    BlockPos cursor = new BlockPos(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (isLecternAt(mod, cursor)) {
                        result.add(new LecternSafetyPolicy.Lectern(cursor.getX(), cursor.getY(), cursor.getZ(),
                                lecternHasBook(mod, cursor)));
                    }
                }
            }
        }
        return result;
    }

    /** True when any villager's bounding box overlaps the block space at {@code pos} (placing there would fail). */
    public static boolean villagerOccupies(BlockPos pos) {
        for (MerchantEntity m : allVillagers()) {
            if (m.getBoundingBox().intersects(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0)) {
                return true;
            }
        }
        return false;
    }

    /** True when the player's own bounding box overlaps the block space at {@code pos}. */
    public static boolean playerOccupies(AltoClef mod, BlockPos pos) {
        return mod.getPlayer().getBoundingBox().intersects(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0);
    }

    /** Horizontal facing of the lectern at {@code pos} as its direction name ("north", ...), or "" when unknown. */
    public static String lecternFacing(AltoClef mod, BlockPos pos) {
        var state = mod.getWorld().getBlockState(pos);
        if (state.getBlock() instanceof net.minecraft.block.LecternBlock && state.contains(net.minecraft.block.LecternBlock.FACING)) {
            return state.get(net.minecraft.block.LecternBlock.FACING).toString();
        }
        return "";
    }

    public static Direction directionByName(String name) {
        return name == null || name.isBlank() ? null : Direction.byName(name);
    }

    /**
     * A block two or three steps from {@code pos} (same level) the player can stand on without overlapping the spot:
     * air at feet and head height, solid ground below, no villager in it. A lectern faces the player who places it,
     * so {@code preferred} (the facing to reproduce) is tried first. Null when none is free.
     */
    public static BlockPos standableNeighbor(AltoClef mod, BlockPos pos, Direction preferred) {
        java.util.List<Direction> order = new java.util.ArrayList<>();
        if (preferred != null) {
            order.add(preferred);
        }
        for (Direction d : new Direction[]{Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH}) {
            if (!order.contains(d)) {
                order.add(d);
            }
        }
        for (int dist = 2; dist <= 3; dist++) {
            for (Direction d : order) {
                BlockPos c = pos.offset(d, dist);
                var feet = mod.getWorld().getBlockState(c);
                var head = mod.getWorld().getBlockState(c.up());
                var ground = mod.getWorld().getBlockState(c.down());
                if (feet.isAir() && head.isAir() && ground.isSolidBlock(mod.getWorld(), c.down()) && !villagerOccupies(c)) {
                    return c;
                }
            }
        }
        return null;
    }

    public static BlockPos standableNeighbor(AltoClef mod, BlockPos pos) {
        return standableNeighbor(mod, pos, null);
    }

    /** Normalizes ids typed by a player ({@code villager=<uuid|entityId>}) for comparison. */
    public static boolean matchesPreferredId(MerchantEntity merchant, String wanted) {
        if (wanted == null || wanted.isBlank()) {
            return true;
        }
        String w = wanted.trim().toLowerCase(Locale.ROOT);
        return id(merchant).toLowerCase(Locale.ROOT).equals(w) || Integer.toString(merchant.getId()).equals(w);
    }
}

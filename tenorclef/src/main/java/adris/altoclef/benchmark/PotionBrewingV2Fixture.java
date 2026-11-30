package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.commands.BrewCommand;
//$$ import adris.altoclef.commands.PotionKitCommand;
//$$ import adris.altoclef.tasks.brewing.BrewPotionTask;
//$$ import adris.altoclef.tasks.brewing.BrewingGraph;
//$$ import adris.altoclef.tasks.brewing.BrewingOutcome;
//$$ import adris.altoclef.tasks.brewing.PotionCatalog;
//$$ import adris.altoclef.tasks.brewing.PotionState;
//$$ import adris.altoclef.tasks.brewing.StockCombatKitTask;
//$$ import adris.altoclef.tasksystem.Task;
//$$ import adris.altoclef.tasksystem.TaskResult;
//$$ import adris.altoclef.util.ItemComponentReader;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.core.Direction;
//$$ import net.minecraft.core.Holder;
//$$ import net.minecraft.core.component.DataComponents;
//$$ import net.minecraft.core.registries.BuiltInRegistries;
//$$ import net.minecraft.resources.Identifier;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.effect.MobEffectInstance;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.item.Item;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.item.alchemy.Potion;
//$$ import net.minecraft.world.item.alchemy.PotionContents;
//$$ import net.minecraft.world.item.alchemy.Potions;
//$$ import net.minecraft.world.item.crafting.BrewingInput;
//$$ import net.minecraft.world.item.crafting.BrewingRecipe;
//$$ import net.minecraft.world.item.crafting.RecipeHolder;
//$$ import net.minecraft.world.item.crafting.RecipeType;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.ChestBlock;
//$$ import net.minecraft.world.level.block.entity.BlockEntity;
//$$ import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;
//$$ import net.minecraft.world.level.block.entity.ChestBlockEntity;
//$$ import net.minecraft.world.phys.AABB;
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayList;
//$$ import java.util.HashMap;
//$$ import java.util.LinkedHashMap;
//$$ import java.util.List;
//$$ import java.util.Map;
//$$ import java.util.Optional;
//$$ import java.util.Set;
//$$ import java.util.concurrent.atomic.AtomicReference;
//$$ import java.util.function.BooleanSupplier;
//#endif

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for the recipe-graph brewing engine and the combat
 * potion kit. Everything the bot does goes through the normal player commands ({@code @brew}, {@code @potionkit});
 * everything it is judged on is read independently from the integrated server's block entities and inventories.
 * <p>
 * Cases (pick with {@code -Dtenorclef.brewV2.only=A,B}):
 * <ol>
 *     <li>A: 3x Splash Healing II + 3x Extended Fire Resistance, exact type/form/tier/duration and consumption</li>
 *     <li>B: interrupt after stage 2 (healing brewed, before glowstone/gunpowder) and resume</li>
 *     <li>C: fresh session resumes from 3 healing potions already in the stand</li>
 *     <li>D: combat-kit replenishment brews exactly the missing batch and stops</li>
 *     <li>E: invalid modifier combinations are rejected before anything is touched</li>
 *     <li>F: missing modifier ingredient preserves everything and names the blocker</li>
 *     <li>G: occupied stand is left untouched and the blocker is named</li>
 *     <li>H: the bundled recipe graph equals the server's own brewing recipes</li>
 *     <li>J: kit watch mode restocks when a threshold is crossed and stops on command</li>
 *     <li>K: acquire crafts a missing reagent and fills glass bottles at water</li>
 *     <li>L: without acquire nothing is gathered and every missing supply is named</li>
 *     <li>I: 3x lingering extended swiftness (gunpowder then dragon's breath; the glass bottle remainder is collected)</li>
 * </ol>
 */
public final class PotionBrewingV2Fixture {

    private PotionBrewingV2Fixture() {
    }

    public static String start(AltoClef mod) {
        return start(mod, Boolean.getBoolean("tenorclef.brewFixture.exit"));
    }

    public static String start(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        Debug.logWarning("BREW_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "BREW_V2_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "BREW_V2_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "BREW_V2_FIXTURE requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runAll(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("BREW_V2_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         if (exitOnFinish || Boolean.getBoolean("tenorclef.brewFixture.exit")) {
        //$$             Debug.logHarness("BREW_V2_FIXTURE exiting client as requested");
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "PotionBrewingV2Fixture");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "BREW_V2_FIXTURE started";
        //$$
        //#endif
    }

    //#if MC >= 260000
    //$$     private static volatile Thread running;
    //$$
    //$$
    //$$
    //$$     // ───────────────────────────── arena and bookkeeping ─────────────────────────────
    //$$
    //$$     private static final int ARENA_X = 0;
    //$$     private static final int ARENA_Y = 140;
    //$$     private static final int ARENA_Z = 48;
    //$$     private static final BlockPos STAND_POS = new BlockPos(ARENA_X, ARENA_Y, ARENA_Z);
    //$$     private static final BlockPos CHEST_POS = new BlockPos(ARENA_X + 2, ARENA_Y, ARENA_Z);
    //$$     /** A 3x3 shallow pool sunk into the floor and a crafting table, only present when a case asks for them. */
    //$$     private static final BlockPos WATER_POS = new BlockPos(ARENA_X + 3, ARENA_Y - 1, ARENA_Z + 2);
    //$$     private static final BlockPos TABLE_POS = new BlockPos(ARENA_X - 2, ARENA_Y, ARENA_Z + 1);
    //$$     private static final String AT = " at " + STAND_POS.getX() + " " + STAND_POS.getY() + " " + STAND_POS.getZ();
    //$$
    //$$     /** What each place holds, keyed {@code item} or {@code potion_form[potion]}. */
    //$$     private record Census(Map<String, Integer> player, Map<String, Integer> chest, Map<String, Integer> stand,
    //$$                           Map<String, String> effects, int cursor, String signature) {
    //$$         int all(String key) {
    //$$             return player.getOrDefault(key, 0) + chest.getOrDefault(key, 0) + stand.getOrDefault(key, 0);
    //$$         }
    //$$
    //$$         int held(String key) {
    //$$             return player.getOrDefault(key, 0);
    //$$         }
    //$$     }
    //$$
    //$$     private static final class Setup {
    //$$         final List<ItemStack> chest = new ArrayList<>();
    //$$         final List<ItemStack> inventory = new ArrayList<>();
    //$$         final Map<Integer, ItemStack> stand = new HashMap<>();
    //$$         boolean water = false;
    //$$         boolean table = false;
    //$$     }
    //$$
    //$$     private static final class Checks {
    //$$         final List<String> failures = new ArrayList<>();
    //$$         final List<String> passes = new ArrayList<>();
    //$$
    //$$         void eq(String what, Object expected, Object actual) {
    //$$             if (java.util.Objects.equals(expected, actual)) {
    //$$                 passes.add(what + "=" + actual);
    //$$             } else {
    //$$                 failures.add(what + ": expected " + expected + " but was " + actual);
    //$$             }
    //$$         }
    //$$
    //$$         void yes(String what, boolean ok, String detail) {
    //$$             if (ok) {
    //$$                 passes.add(what);
    //$$             } else {
    //$$                 failures.add(what + ": " + detail);
    //$$             }
    //$$         }
    //$$
    //$$         boolean ok() {
    //$$             return failures.isEmpty();
    //$$         }
    //$$     }
    //$$
    //$$     private record Report(String name, boolean passed, String detail) {
    //$$     }
    //$$
    //$$     private record Run(Census before, Census after, TaskResult result, BrewingOutcome outcome, boolean interrupted,
    //$$                        String commandReport, Task task) {
    //$$     }
    //$$
    //$$     private interface Scenario {
    //$$         void verify(Run run, Checks c);
    //$$     }
    //$$
    //$$     private static ItemStack bottle(Item form, Holder<Potion> potion) {
    //$$         return PotionContents.createItemStack(form, potion);
    //$$     }
    //$$
    //$$     private static ItemStack water() {
    //$$         return bottle(Items.POTION, Potions.WATER);
    //$$     }
    //$$
    //$$     private static ItemStack stack(Item item, int n) {
    //$$         return new ItemStack(item, n);
    //$$     }
    //$$
    //$$     private static String key(ItemStack s) {
    //$$         String item = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
    //$$         PotionContents pc = s.get(DataComponents.POTION_CONTENTS);
    //$$         if (pc != null && (s.is(Items.POTION) || s.is(Items.SPLASH_POTION) || s.is(Items.LINGERING_POTION))) {
    //$$             String potion = pc.potion().flatMap(Holder::unwrapKey).map(k -> k.identifier().getPath()).orElse("none");
    //$$             return item + "[" + potion + "]" + (pc.customEffects().isEmpty() ? "" : "+custom");
    //$$         }
    //$$         return item;
    //$$     }
    //$$
    //$$     private static String describeEffects(ItemStack s) {
    //$$         PotionContents pc = s.get(DataComponents.POTION_CONTENTS);
    //$$         if (pc == null) return "";
    //$$         StringBuilder sb = new StringBuilder();
    //$$         for (MobEffectInstance e : pc.getAllEffects()) {
    //$$             if (sb.length() > 0) sb.append(',');
    //$$             sb.append(e.getEffect().unwrapKey().map(k -> k.identifier().getPath()).orElse("?"))
    //$$                     .append(" amp=").append(e.getAmplifier()).append(" dur=").append(e.getDuration());
    //$$         }
    //$$         return sb.toString();
    //$$     }
    //$$
    //$$     private static void add(Map<String, Integer> m, ItemStack s) {
    //$$         if (!s.isEmpty()) m.merge(key(s), s.getCount(), Integer::sum);
    //$$     }
    //$$
    //$$     private static Census census(MinecraftServer server) throws Exception {
    //$$         return server.submit(() -> {
    //$$             ServerLevel level = server.overworld();
    //$$             ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$             Map<String, Integer> player = new LinkedHashMap<>();
    //$$             Map<String, Integer> chest = new LinkedHashMap<>();
    //$$             Map<String, Integer> stand = new LinkedHashMap<>();
    //$$             Map<String, String> effects = new LinkedHashMap<>();
    //$$             for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
    //$$                 ItemStack s = sp.getInventory().getItem(i);
    //$$                 add(player, s);
    //$$                 if (!s.isEmpty() && s.get(DataComponents.POTION_CONTENTS) != null) effects.put(key(s), describeEffects(s));
    //$$             }
    //$$             int cursor = sp.containerMenu.getCarried().isEmpty() ? 0 : sp.containerMenu.getCarried().getCount();
    //$$             StringBuilder sig = new StringBuilder();
    //$$             BlockEntity chestBe = level.getBlockEntity(CHEST_POS);
    //$$             if (chestBe instanceof ChestBlockEntity c) {
    //$$                 for (int i = 0; i < c.getContainerSize(); i++) {
    //$$                     add(chest, c.getItem(i));
    //$$                     sig.append("c").append(i).append('=').append(key(c.getItem(i))).append('x').append(c.getItem(i).getCount()).append(';');
    //$$                 }
    //$$             }
    //$$             BlockEntity standBe = level.getBlockEntity(STAND_POS);
    //$$             if (standBe instanceof BrewingStandBlockEntity b) {
    //$$                 for (int i = 0; i < b.getContainerSize(); i++) {
    //$$                     add(stand, b.getItem(i));
    //$$                     sig.append("s").append(i).append('=').append(key(b.getItem(i))).append('x').append(b.getItem(i).getCount()).append(';');
    //$$                 }
    //$$             }
    //$$             for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
    //$$                 sig.append("p").append(i).append('=').append(key(sp.getInventory().getItem(i))).append('x').append(sp.getInventory().getItem(i).getCount()).append(';');
    //$$             }
    //$$             return new Census(player, chest, stand, effects, cursor, sig.toString());
    //$$         }).get();
    //$$     }
    //$$
    //$$     private static void buildArena(MinecraftServer server) throws Exception {
    //$$         server.submit(() -> {
    //$$             server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$             ServerLevel level = server.overworld();
    //$$             for (int dx = -6; dx <= 6; dx++) {
    //$$                 for (int dz = -6; dz <= 6; dz++) {
    //$$                     level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y - 1, ARENA_Z + dz), Blocks.STONE.defaultBlockState());
    //$$                     for (int dy = 0; dy <= 5; dy++) {
    //$$                         level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y + dy, ARENA_Z + dz), Blocks.AIR.defaultBlockState());
    //$$                     }
    //$$                 }
    //$$             }
    //$$             level.setBlockAndUpdate(STAND_POS, Blocks.BREWING_STAND.defaultBlockState());
    //$$             level.setBlockAndUpdate(CHEST_POS, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH));
    //$$             return null;
    //$$         }).get();
    //$$     }
    //$$
    //$$     private static Setup standardChest(boolean glowstone, boolean water, boolean multi) {
    //$$         Setup s = new Setup();
    //$$         if (water) {
    //$$             for (int i = 0; i < (multi ? 6 : 3); i++) s.chest.add(water());
    //$$         }
    //$$         s.chest.add(stack(Items.NETHER_WART, 4));
    //$$         s.chest.add(stack(Items.GLISTERING_MELON_SLICE, 4));
    //$$         if (glowstone) s.chest.add(stack(Items.GLOWSTONE_DUST, 4));
    //$$         s.chest.add(stack(Items.GUNPOWDER, 4));
    //$$         if (multi) {
    //$$             s.chest.add(stack(Items.MAGMA_CREAM, 4));
    //$$             s.chest.add(stack(Items.REDSTONE, 4));
    //$$         }
    //$$         s.chest.add(stack(Items.BLAZE_POWDER, 2));
    //$$         // Decoys that must never be touched.
    //$$         s.chest.add(bottle(Items.POTION, Potions.STRONG_HEALING));
    //$$         s.chest.add(bottle(Items.SPLASH_POTION, Potions.HEALING));
    //$$         s.chest.add(stack(Items.FERMENTED_SPIDER_EYE, 3));
    //$$         s.chest.add(stack(Items.DIAMOND, 5));
    //$$         return s;
    //$$     }
    //$$
    //$$     private static void applySetup(MinecraftServer server, Setup setup) throws Exception {
    //$$         server.submit(() -> {
    //$$             ServerLevel level = server.overworld();
    //$$             // Empty the old stand first: replacing its block would otherwise drop the contents as items the bot then picks up.
    //$$             BlockEntity oldStand = level.getBlockEntity(STAND_POS);
    //$$             if (oldStand instanceof BrewingStandBlockEntity os) {
    //$$                 os.clearContent();
    //$$             }
    //$$             AABB box = new AABB(ARENA_X - 12, ARENA_Y - 4, ARENA_Z - 12, ARENA_X + 12, ARENA_Y + 10, ARENA_Z + 12);
    //$$             for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof ItemEntity)) {
    //$$                 e.discard();
    //$$             }
    //$$             // Recreate the stand block so its internal fuel gauge and brew timer start at 0.
    //$$             level.setBlockAndUpdate(STAND_POS, Blocks.AIR.defaultBlockState());
    //$$             level.setBlockAndUpdate(STAND_POS, Blocks.BREWING_STAND.defaultBlockState());
    //$$             level.setBlockAndUpdate(CHEST_POS, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH));
    //$$             for (int dx = 0; dx < 3; dx++) {
    //$$                 for (int dz = 0; dz < 3; dz++) {
    //$$                     level.setBlockAndUpdate(WATER_POS.offset(dx, 0, dz),
    //$$                             setup.water ? Blocks.WATER.defaultBlockState() : Blocks.STONE.defaultBlockState());
    //$$                 }
    //$$             }
    //$$             level.setBlockAndUpdate(TABLE_POS, setup.table ? Blocks.CRAFTING_TABLE.defaultBlockState() : Blocks.AIR.defaultBlockState());
    //$$
    //$$             BlockEntity standBe = level.getBlockEntity(STAND_POS);
    //$$             if (standBe instanceof BrewingStandBlockEntity stand) {
    //$$                 stand.clearContent();
    //$$                 for (Map.Entry<Integer, ItemStack> e : setup.stand.entrySet()) stand.setItem(e.getKey(), e.getValue().copy());
    //$$                 stand.setChanged();
    //$$             }
    //$$             BlockEntity chestBe = level.getBlockEntity(CHEST_POS);
    //$$             if (chestBe instanceof ChestBlockEntity chest) {
    //$$                 chest.clearContent();
    //$$                 for (int i = 0; i < setup.chest.size(); i++) chest.setItem(i, setup.chest.get(i).copy());
    //$$                 chest.setChanged();
    //$$             }
    //$$             ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$             sp.closeContainer();
    //$$             sp.getInventory().clearContent();
    //$$             sp.containerMenu.setCarried(ItemStack.EMPTY);
    //$$             for (int i = 0; i < setup.inventory.size(); i++) sp.getInventory().setItem(i, setup.inventory.get(i).copy());
    //$$             sp.setHealth(sp.getMaxHealth());
    //$$             sp.getFoodData().setFoodLevel(20);
    //$$             sp.teleportTo(ARENA_X + 0.5, ARENA_Y, ARENA_Z + 2.5);
    //$$             sp.inventoryMenu.broadcastChanges();
    //$$             return null;
    //$$         }).get();
    //$$     }
    //$$
    //$$     private static void resetClient(Minecraft mc, AltoClef mod) throws Exception {
    //$$         mc.submit(() -> {
    //$$             mod.cancelUserTask();
    //$$             StorageHelper.closeScreen();
    //$$             return null;
    //$$         }).get();
    //$$     }
    //$$
    //$$     private static void command(Minecraft mc, String text) throws Exception {
    //$$         mc.submit(() -> {
    //$$             AltoClef.getCommandExecutor().execute(text);
    //$$             return null;
    //$$         }).get();
    //$$     }
    //$$
    //$$     private static boolean chainActive(Minecraft mc, AltoClef mod) throws Exception {
    //$$         return mc.submit(() -> mod.getUserTaskChain().isActive()).get();
    //$$     }
    //$$
    //$$     private static Task currentTask(Minecraft mc, AltoClef mod) throws Exception {
    //$$         return mc.submit(() -> mod.getUserTaskChain().getCurrentTask()).get();
    //$$     }
    //$$
    //$$     // ───────────────────────────── scenarios ─────────────────────────────
    //$$
    //$$     private static void runAll(Minecraft mc, AltoClef mod) throws Exception {
    //$$         MinecraftServer server = mc.getSingleplayerServer();
    //$$         if (server == null) {
    //$$             Debug.logHarness("BREW_V2_FIXTURE no integrated server");
    //$$             return;
    //$$         }
    //$$         String only = System.getProperty("tenorclef.brewV2.only", "");
    //$$         Set<String> picked = only.isBlank() ? Set.of() : Set.of(only.toUpperCase().split(","));
    //$$         Path kitFile = mc.gameDirectory.toPath().resolve("potion-brewing-v2-kit.properties");
    //$$         Files.deleteIfExists(kitFile);
    //$$         System.setProperty("tenorclef.kit.file", kitFile.toAbsolutePath().toString());
    //$$
    //$$         buildArena(server);
    //$$         Thread.sleep(600L);
    //$$
    //$$         List<Report> reports = new ArrayList<>();
    //$$
    //$$         if (picked.isEmpty() || picked.contains("H")) {
    //$$             reports.add(graphMatchesServer(server));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("E")) {
    //$$             reports.add(invalidModifiers(mc, server, mod));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("F")) {
    //$$             Setup s = standardChest(false, true, false);
    //$$             reports.add(runBrew(mc, server, mod, "F_fail_missing_modifier_ingredient", s,
    //$$                     "@brew splash healing II 3" + AT, null, 60_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.FAILURE, r.result());
    //$$                         c.yes("outcome MISSING_SUPPLIES", r.outcome() != null && r.outcome().status() == BrewingOutcome.Status.MISSING_SUPPLIES,
    //$$                                 String.valueOf(r.outcome()));
    //$$                         c.yes("blocker named exactly", r.outcome() != null && r.outcome().detail().contains("glowstone_dust x1"),
    //$$                                 r.outcome() == null ? "no outcome" : r.outcome().detail());
    //$$                         c.eq("nothing consumed or moved (full census signature)", r.before().signature(), r.after().signature());
    //$$                         c.eq("nothing in inventory", 0, r.after().player().values().stream().mapToInt(Integer::intValue).sum());
    //$$                         c.eq("stand untouched", true, r.after().stand().isEmpty());
    //$$                         c.eq("cursor empty", 0, r.after().cursor());
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("G")) {
    //$$             Setup s = standardChest(true, true, false);
    //$$             s.stand.put(0, bottle(Items.POTION, Potions.SWIFTNESS));
    //$$             s.stand.put(1, bottle(Items.SPLASH_POTION, Potions.HEALING));
    //$$             s.stand.put(3, stack(Items.REDSTONE, 1));
    //$$             reports.add(runBrew(mc, server, mod, "G_fail_occupied_stand", s,
    //$$                     "@brew splash healing II 3" + AT, null, 60_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.FAILURE, r.result());
    //$$                         c.yes("outcome STAND_OCCUPIED", r.outcome() != null && r.outcome().status() == BrewingOutcome.Status.STAND_OCCUPIED,
    //$$                                 String.valueOf(r.outcome()));
    //$$                         c.yes("blocker names slot and potion", r.outcome() != null && r.outcome().detail().contains("bottle slot 0")
    //$$                                 && r.outcome().detail().contains("Swiftness"), r.outcome() == null ? "no outcome" : r.outcome().detail());
    //$$                         c.eq("stand, chest and inventory byte-for-byte untouched", r.before().signature(), r.after().signature());
    //$$                         c.eq("cursor empty", 0, r.after().cursor());
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("C")) {
    //$$             Setup s = standardChest(true, false, false);
    //$$             for (int i = 0; i < 3; i++) s.stand.put(i, bottle(Items.POTION, Potions.HEALING));
    //$$             reports.add(runBrew(mc, server, mod, "C_pass_fresh_session_resumes_from_stand", s,
    //$$                     "@brew splash healing II 3" + AT, null, 150_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.SUCCESS, r.result());
    //$$                         c.eq("3x splash strong healing", 3, r.after().held("splash_potion[strong_healing]"));
    //$$                         c.eq("nether wart untouched (4 of 4)", 4, r.after().all("nether_wart"));
    //$$                         c.eq("melon untouched (4 of 4)", 4, r.after().all("glistering_melon_slice"));
    //$$                         c.eq("glowstone consumed once", 3, r.after().all("glowstone_dust"));
    //$$                         c.eq("gunpowder consumed once", 3, r.after().all("gunpowder"));
    //$$                         c.eq("blaze consumed once", 1, r.after().all("blaze_powder"));
    //$$                         c.eq("no leftover healing bottles", 0, r.after().all("potion[healing]"));
    //$$                         c.yes("only the remaining stages were loaded", r.outcome() != null
    //$$                                 && r.outcome().reagentLoads("minecraft:glowstone_dust") == 1
    //$$                                 && r.outcome().reagentLoads("minecraft:gunpowder") == 1
    //$$                                 && r.outcome().reagentLoads("minecraft:nether_wart") == 0
    //$$                                 && r.outcome().reagentLoads("minecraft:glistering_melon_slice") == 0, String.valueOf(r.outcome()));
    //$$                         c.eq("stages verified", 2, r.outcome() == null ? -1 : r.outcome().stagesVerified());
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("B")) {
    //$$             Setup s = standardChest(true, true, false);
    //$$             reports.add(runBrew(mc, server, mod, "B_pass_interrupt_after_stage2_resume", s,
    //$$                     "@brew splash healing II 3" + AT, () -> standHolds(server, "potion[healing]", 3), 240_000L, (r, c) -> {
    //$$                         c.yes("interrupted after stage 2", r.interrupted(), "interruption was never injected");
    //$$                         c.eq("task result", TaskResult.SUCCESS, r.result());
    //$$                         c.eq("3x splash strong healing", 3, r.after().held("splash_potion[strong_healing]"));
    //$$                         c.eq("nether wart consumed exactly once (4 -> 3)", 3, r.after().all("nether_wart"));
    //$$                         c.eq("melon consumed exactly once (4 -> 3)", 3, r.after().all("glistering_melon_slice"));
    //$$                         c.eq("glowstone consumed once", 3, r.after().all("glowstone_dust"));
    //$$                         c.eq("gunpowder consumed once", 3, r.after().all("gunpowder"));
    //$$                         c.eq("blaze consumed once", 1, r.after().all("blaze_powder"));
    //$$                         c.eq("no water or intermediate bottles left", 0, r.after().all("potion[water]") + r.after().all("potion[awkward]"));
    //$$                         c.eq("decoys untouched", 5, r.after().chest().getOrDefault("diamond", 0));
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("A")) {
    //$$             Setup s = standardChest(true, true, true);
    //$$             reports.add(runBrew(mc, server, mod, "A_pass_3_splash_healing_II_and_3_extended_fire_resistance", s,
    //$$                     "@brew splash healing II 3 + extended fire_resistance 3" + AT, null, 360_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.SUCCESS, r.result());
    //$$                         c.eq("3x splash strong healing (form + type)", 3, r.after().held("splash_potion[strong_healing]"));
    //$$                         c.eq("3x extended fire resistance (form + type)", 3, r.after().held("potion[long_fire_resistance]"));
    //$$                         c.eq("healing tier II effect", "instant_health amp=1 dur=1", r.after().effects().get("splash_potion[strong_healing]"));
    //$$                         c.eq("fire resistance duration 8:00", "fire_resistance amp=0 dur=9600", r.after().effects().get("potion[long_fire_resistance]"));
    //$$                         long otherPotions = r.after().player().entrySet().stream()
    //$$                                 .filter(e -> e.getKey().contains("potion["))
    //$$                                 .filter(e -> !e.getKey().equals("splash_potion[strong_healing]") && !e.getKey().equals("potion[long_fire_resistance]"))
    //$$                                 .mapToInt(Map.Entry::getValue).sum();
    //$$                         c.eq("no other potion in the inventory", 0L, otherPotions);
    //$$                         c.eq("water bottles all used", 0, r.after().all("potion[water]"));
    //$$                         c.eq("nether wart 4 -> 2 (one per order)", 2, r.after().all("nether_wart"));
    //$$                         c.eq("melon 4 -> 3", 3, r.after().all("glistering_melon_slice"));
    //$$                         c.eq("glowstone 4 -> 3", 3, r.after().all("glowstone_dust"));
    //$$                         c.eq("gunpowder 4 -> 3", 3, r.after().all("gunpowder"));
    //$$                         c.eq("magma cream 4 -> 3", 3, r.after().all("magma_cream"));
    //$$                         c.eq("redstone 4 -> 3", 3, r.after().all("redstone"));
    //$$                         c.eq("blaze 2 -> 1 (7 cycles of 20)", 1, r.after().all("blaze_powder"));
    //$$                         c.eq("unneeded fermented spider eye untouched", 3, r.after().chest().getOrDefault("fermented_spider_eye", 0));
    //$$                         c.eq("decoy potions untouched", 1, r.after().chest().getOrDefault("potion[strong_healing]", 0));
    //$$                         c.eq("decoy splash untouched", 1, r.after().chest().getOrDefault("splash_potion[healing]", 0));
    //$$                         c.eq("diamonds untouched", 5, r.after().chest().getOrDefault("diamond", 0));
    //$$                         c.yes("7 stages read back and verified", r.outcome() != null && r.outcome().stagesVerified() == 7, String.valueOf(r.outcome()));
    //$$                         c.eq("stand emptied of potions", 0L, r.after().stand().keySet().stream().filter(k -> k.contains("potion[")).count());
    //$$                         c.eq("cursor empty", 0, r.after().cursor());
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("I")) {
    //$$             Setup s = new Setup();
    //$$             for (int i = 0; i < 3; i++) s.chest.add(water());
    //$$             s.chest.add(stack(Items.NETHER_WART, 2));
    //$$             s.chest.add(stack(Items.SUGAR, 2));
    //$$             s.chest.add(stack(Items.REDSTONE, 2));
    //$$             s.chest.add(stack(Items.GUNPOWDER, 2));
    //$$             s.chest.add(stack(Items.DRAGON_BREATH, 2));
    //$$             s.chest.add(stack(Items.BLAZE_POWDER, 2));
    //$$             s.chest.add(stack(Items.DIAMOND, 5));
    //$$             reports.add(runBrew(mc, server, mod, "I_pass_lingering_extended_swiftness_dragon_breath_remainder", s,
    //$$                     "@brew lingering extended swiftness 3" + AT, null, 240_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.SUCCESS, r.result());
    //$$                         c.eq("3x lingering extended swiftness (form + type)", 3, r.after().held("lingering_potion[long_swiftness]"));
    //$$                         c.eq("swiftness duration 8:00", "speed amp=0 dur=9600", r.after().effects().get("lingering_potion[long_swiftness]"));
    //$$                         c.eq("water bottles all used", 0, r.after().all("potion[water]"));
    //$$                         c.eq("nether wart 2 -> 1", 1, r.after().all("nether_wart"));
    //$$                         c.eq("sugar 2 -> 1", 1, r.after().all("sugar"));
    //$$                         c.eq("redstone 2 -> 1", 1, r.after().all("redstone"));
    //$$                         c.eq("gunpowder 2 -> 1", 1, r.after().all("gunpowder"));
    //$$                         c.eq("dragon breath 2 -> 1", 1, r.after().all("dragon_breath"));
    //$$                         c.eq("its glass bottle was collected, not left in the stand", 1, r.after().held("glass_bottle"));
    //$$                         c.eq("ingredient slot empty at the end", 0, r.after().stand().getOrDefault("glass_bottle", 0));
    //$$                         c.eq("blaze 2 -> 1 (5 cycles)", 1, r.after().all("blaze_powder"));
    //$$                         c.yes("5 stages read back and verified", r.outcome() != null && r.outcome().stagesVerified() == 5, String.valueOf(r.outcome()));
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("K")) {
    //$$             Setup s = new Setup();
    //$$             s.chest.add(stack(Items.NETHER_WART, 2));
    //$$             s.chest.add(stack(Items.BLAZE_POWDER, 1));
    //$$             s.chest.add(stack(Items.DIAMOND, 5));
    //$$             s.inventory.add(stack(Items.GLASS_BOTTLE, 3));
    //$$             s.inventory.add(stack(Items.GOLD_NUGGET, 8));
    //$$             s.inventory.add(stack(Items.MELON_SLICE, 1));
    //$$             s.water = true;
    //$$             s.table = true;
    //$$             reports.add(runBrew(mc, server, mod, "K_pass_acquire_crafts_reagent_and_fills_water_bottles", s,
    //$$                     "@brew healing 3 acquire" + AT, null, 420_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.SUCCESS, r.result());
    //$$                         c.eq("3x Potion of Healing", 3, r.after().held("potion[healing]"));
    //$$                         c.eq("healing is instant", "instant_health amp=0 dur=1", r.after().effects().get("potion[healing]"));
    //$$                         c.eq("all 3 glass bottles were filled and used", 0, r.after().all("glass_bottle"));
    //$$                         c.eq("no water bottle left over", 0, r.after().all("potion[water]"));
    //$$                         c.eq("8 gold nuggets crafted into the missing melon slice", 0, r.after().all("gold_nugget"));
    //$$                         c.eq("melon slice consumed by the craft", 0, r.after().all("melon_slice"));
    //$$                         c.eq("the crafted glistering melon slice went into the brew", 0, r.after().all("glistering_melon_slice"));
    //$$                         c.eq("nether wart 2 -> 1", 1, r.after().all("nether_wart"));
    //$$                         c.eq("blaze powder used", 0, r.after().all("blaze_powder"));
    //$$                         c.eq("diamonds untouched", 5, r.after().chest().getOrDefault("diamond", 0));
    //$$                         c.yes("brew loaded only wart and melon", r.outcome() != null
    //$$                                 && r.outcome().reagentLoads("minecraft:nether_wart") == 1
    //$$                                 && r.outcome().reagentLoads("minecraft:glistering_melon_slice") == 1, String.valueOf(r.outcome()));
    //$$                         c.eq("chest and stand block still in place", true, r.after().chest().containsKey("diamond"));
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("L")) {
    //$$             Setup s = new Setup();
    //$$             s.chest.add(stack(Items.NETHER_WART, 2));
    //$$             s.chest.add(stack(Items.DIAMOND, 5));
    //$$             s.inventory.add(stack(Items.GLASS_BOTTLE, 3));
    //$$             s.water = true;
    //$$             reports.add(runBrew(mc, server, mod, "L_fail_without_acquire_nothing_is_gathered", s,
    //$$                     "@brew healing 3" + AT, null, 60_000L, (r, c) -> {
    //$$                         c.eq("task result", TaskResult.FAILURE, r.result());
    //$$                         c.yes("outcome is a missing-supplies failure naming everything missing", r.outcome() != null
    //$$                                 && (r.outcome().status() == BrewingOutcome.Status.MISSING_SUPPLIES
    //$$                                 || r.outcome().status() == BrewingOutcome.Status.MISSING_FUEL)
    //$$                                 && r.outcome().detail().contains("water_bottle x3")
    //$$                                 && r.outcome().detail().contains("blaze_powder x1")
    //$$                                 && r.outcome().detail().contains("glistering_melon_slice x1"), String.valueOf(r.outcome()));
    //$$                         c.eq("glass bottles never filled", 3, r.after().held("glass_bottle"));
    //$$                         c.eq("chest untouched", r.before().chest(), r.after().chest());
    //$$                     }));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("J")) {
    //$$             reports.add(kitWatch(mc, server, mod));
    //$$         }
    //$$
    //$$         if (picked.isEmpty() || picked.contains("D")) {
    //$$             reports.add(kitReplenish(mc, server, mod));
    //$$         }
    //$$
    //$$         int passed = 0;
    //$$         StringBuilder text = new StringBuilder();
    //$$         for (Report r : reports) {
    //$$             if (r.passed()) passed++;
    //$$             String line = "BREW_V2_FIXTURE CASE " + r.name() + " => " + (r.passed() ? "PASS" : "FAIL") + " | " + r.detail();
    //$$             Debug.logHarness(line);
    //$$             text.append(line).append('\n');
    //$$         }
    //$$         String summary = "BREW_V2_FIXTURE SUMMARY passed=" + passed + "/" + reports.size();
    //$$         Debug.logHarness(summary);
    //$$         text.append(summary).append('\n');
    //$$         Path out = mc.gameDirectory.toPath().resolve("potion-brewing-v2-fixture-report.txt");
    //$$         Files.writeString(out, text.toString());
    //$$         Debug.logHarness("BREW_V2_FIXTURE wrote report: " + out.toAbsolutePath());
    //$$         System.clearProperty("tenorclef.kit.file");
    //$$     }
    //$$
    //$$     private static boolean standHolds(MinecraftServer server, String key, int n) {
    //$$         try {
    //$$             Census c = census(server);
    //$$             return c.stand().getOrDefault(key, 0) == n && c.stand().getOrDefault("nether_wart", 0) == 0
    //$$                     && c.stand().getOrDefault("glistering_melon_slice", 0) == 0;
    //$$         } catch (Exception e) {
    //$$             return false;
    //$$         }
    //$$     }
    //$$
    //$$     private static Report runBrew(Minecraft mc, MinecraftServer server, AltoClef mod, String name, Setup setup, String text,
    //$$                                   BooleanSupplier interruptWhen, long deadlineMs, Scenario verifier) throws Exception {
    //$$         resetClient(mc, mod);
    //$$         applySetup(server, setup);
    //$$         Thread.sleep(700L);
    //$$         Census before = census(server);
    //$$
    //$$         AtomicReference<Task> taskRef = new AtomicReference<>();
    //$$         command(mc, text);
    //$$         taskRef.set(currentTask(mc, mod));
    //$$
    //$$         boolean interrupted = false;
    //$$         long deadline = System.currentTimeMillis() + deadlineMs;
    //$$         while (System.currentTimeMillis() < deadline) {
    //$$             Thread.sleep(150L);
    //$$             Task t = taskRef.get();
    //$$             if (t == null) break;
    //$$             if (interruptWhen != null && !interrupted && interruptWhen.getAsBoolean()) {
    //$$                 interrupted = true;
    //$$                 Debug.logHarness("BREW_V2_FIXTURE " + name + ": injecting interruption (stage 2 verified in the stand)");
    //$$                 mc.submit(() -> {
    //$$                     mod.getUserTaskChain().onInterrupt(null);
    //$$                     StorageHelper.closeScreen();
    //$$                     return null;
    //$$                 }).get();
    //$$             }
    //$$             boolean finished = t instanceof BrewPotionTask b && b.getSession().isTerminal();
    //$$             if (finished || !chainActive(mc, mod)) break;
    //$$         }
    //$$         Thread.sleep(500L);
    //$$
    //$$         Task t = taskRef.get();
    //$$         BrewingOutcome outcome = t instanceof BrewPotionTask b ? b.getOutcome() : null;
    //$$         TaskResult result = t == null ? null : t.getLastResult();
    //$$         Census after = census(server);
    //$$         Checks checks = new Checks();
    //$$         verifier.verify(new Run(before, after, result, outcome, interrupted, BrewCommand.lastReport(), t), checks);
    //$$         String detail = (checks.ok() ? "checks=" + checks.passes.size() : "FAILED " + checks.failures)
    //$$                 + " | result=" + result + " outcome=" + outcome + (interruptWhen != null ? " interrupted=" + interrupted : "")
    //$$                 + " | inv=" + after.player() + " chest=" + after.chest() + " stand=" + after.stand();
    //$$         return new Report(name, checks.ok(), detail);
    //$$     }
    //$$
    //$$     private static Report invalidModifiers(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$         resetClient(mc, mod);
    //$$         applySetup(server, standardChest(true, true, true));
    //$$         Thread.sleep(700L);
    //$$         Census before = census(server);
    //$$         Checks c = new Checks();
    //$$         String[][] bad = {
    //$$                 {"@brew extended strong healing 3" + AT, "extended and strong"},
    //$$                 {"@brew strong extended swiftness 3" + AT, "extended and strong"},
    //$$                 {"@brew extended healing 3" + AT, "no extended variant"},
    //$$                 {"@brew strong fire resistance 3" + AT, "no strong variant"},
    //$$                 {"@brew splash luck 3" + AT, "cannot be brewed"},
    //$$                 {"@brew splash healing II 3 + extended strong swiftness 3" + AT, "extended and strong"},
    //$$         };
    //$$         for (String[] b : bad) {
    //$$             command(mc, b[0]);
    //$$             Thread.sleep(250L);
    //$$             String reply = BrewCommand.lastReport();
    //$$             c.yes("rejected: " + b[0], reply.contains("rejected before brewing anything") && reply.contains(b[1]), reply);
    //$$             c.yes("no brewing task started for: " + b[0], !(currentTask(mc, mod) instanceof BrewPotionTask), String.valueOf(currentTask(mc, mod)));
    //$$         }
    //$$         Census after = census(server);
    //$$         c.eq("no ingredient consumed or moved (chest, stand, inventory)", before.signature(), after.signature());
    //$$         return new Report("E_fail_invalid_modifier_combination", c.ok(),
    //$$                 c.ok() ? "checks=" + c.passes.size() : "FAILED " + c.failures);
    //$$     }
    //$$
    //$$     private static Report kitReplenish(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$         resetClient(mc, mod);
    //$$         Setup s = new Setup();
    //$$         for (int i = 0; i < 3; i++) s.chest.add(water());
    //$$         s.chest.add(stack(Items.NETHER_WART, 4));
    //$$         s.chest.add(stack(Items.GLISTERING_MELON_SLICE, 4));
    //$$         s.chest.add(stack(Items.GLOWSTONE_DUST, 4));
    //$$         s.chest.add(stack(Items.GUNPOWDER, 4));
    //$$         s.chest.add(stack(Items.BLAZE_POWDER, 2));
    //$$         s.chest.add(stack(Items.DIAMOND, 5));
    //$$         s.inventory.add(bottle(Items.SPLASH_POTION, Potions.STRONG_HEALING));
    //$$         s.inventory.add(bottle(Items.POTION, Potions.LONG_FIRE_RESISTANCE));
    //$$         s.inventory.add(bottle(Items.POTION, Potions.LONG_FIRE_RESISTANCE));
    //$$         applySetup(server, s);
    //$$         Thread.sleep(700L);
    //$$         Census before = census(server);
    //$$         Checks c = new Checks();
    //$$
    //$$         command(mc, "@potionkit clear");
    //$$         command(mc, "@potionkit add splash healing II below=3 target=3");
    //$$         command(mc, "@potionkit add extended fire_resistance below=2 target=3");
    //$$         command(mc, "@potionkit list");
    //$$         String list = PotionKitCommand.lastReport();
    //$$         c.yes("kit configured", list.contains("Splash Potion of Healing II") && list.contains("Fire Resistance"), list);
    //$$         command(mc, "@potionkit check");
    //$$         String check = PotionKitCommand.lastReport();
    //$$         c.yes("check sees only healing below threshold", check.contains("Splash Potion of Healing II 1/3 (below 3: brew 2)")
    //$$                 && check.contains("Fire Resistance (8:00) 2/3 ok"), check);
    //$$         c.eq("check consumed nothing", before.signature(), census(server).signature());
    //$$
    //$$         command(mc, "@potionkit stock" + AT);
    //$$         Task task = currentTask(mc, mod);
    //$$         c.yes("kit task started", task instanceof StockCombatKitTask, String.valueOf(task));
    //$$         long deadline = System.currentTimeMillis() + 240_000L;
    //$$         while (System.currentTimeMillis() < deadline) {
    //$$             Thread.sleep(200L);
    //$$             if (!chainActive(mc, mod)) break;
    //$$         }
    //$$         Thread.sleep(500L);
    //$$         Census after = census(server);
    //$$         TaskResult result = task == null ? null : task.getLastResult();
    //$$         c.eq("kit task result", TaskResult.SUCCESS, result);
    //$$         c.eq("healing brought to exactly the target", 3, after.held("splash_potion[strong_healing]"));
    //$$         c.eq("fire resistance not at threshold: untouched", 2, after.held("potion[long_fire_resistance]"));
    //$$         c.eq("healing tier II", "instant_health amp=1 dur=1", after.effects().get("splash_potion[strong_healing]"));
    //$$         c.eq("only the 2 missing potions brewed: 1 water bottle left in the chest", 1, after.all("potion[water]"));
    //$$         c.eq("one batch: wart 4 -> 3", 3, after.all("nether_wart"));
    //$$         c.eq("melon 4 -> 3", 3, after.all("glistering_melon_slice"));
    //$$         c.eq("glowstone 4 -> 3", 3, after.all("glowstone_dust"));
    //$$         c.eq("gunpowder 4 -> 3", 3, after.all("gunpowder"));
    //$$         c.eq("blaze 2 -> 1", 1, after.all("blaze_powder"));
    //$$         c.eq("diamonds untouched", 5, after.chest().getOrDefault("diamond", 0));
    //$$         c.eq("stopped cleanly: chain idle", false, chainActive(mc, mod));
    //$$         c.eq("cursor empty", 0, after.cursor());
    //$$         c.eq("batches brewed", 1, task instanceof StockCombatKitTask k ? k.batchesBrewed() : -1);
    //$$         c.eq("potions brewed", 2, task instanceof StockCombatKitTask k ? k.potionsBrewed() : -1);
    //$$
    //$$         command(mc, "@potionkit stock" + AT);
    //$$         Thread.sleep(300L);
    //$$         c.yes("second stock is a no-op", PotionKitCommand.lastReport().contains("already stocked")
    //$$                 && !chainActive(mc, mod), PotionKitCommand.lastReport());
    //$$         c.eq("second stock changed nothing", after.signature(), census(server).signature());
    //$$
    //$$         return new Report("D_pass_combat_kit_replenishment_brews_exact_missing_batch", c.ok(),
    //$$                 (c.ok() ? "checks=" + c.passes.size() : "FAILED " + c.failures) + " | inv=" + after.player() + " chest=" + after.chest());
    //$$     }
    //$$
    //$$
    //$$     /** Watch mode: idle while the kit is stocked, brews exactly the missing batch when a threshold is crossed, stops on command. */
    //$$     private static Report kitWatch(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$         resetClient(mc, mod);
    //$$         Setup s = standardChest(true, true, true);
    //$$         for (int i = 0; i < 3; i++) s.inventory.add(bottle(Items.SPLASH_POTION, Potions.STRONG_HEALING));
    //$$         applySetup(server, s);
    //$$         Thread.sleep(700L);
    //$$         Census start = census(server);
    //$$         Checks c = new Checks();
    //$$
    //$$         command(mc, "@potionkit clear");
    //$$         command(mc, "@potionkit add splash healing II below=2 target=3");
    //$$         command(mc, "@potionkit watch interval=1" + AT);
    //$$         Task task = currentTask(mc, mod);
    //$$         c.yes("watch task started", task instanceof StockCombatKitTask, String.valueOf(task));
    //$$
    //$$         Thread.sleep(5000L);
    //$$         c.eq("kit stocked: watching changes nothing", start.signature(), census(server).signature());
    //$$         c.eq("still watching", true, chainActive(mc, mod));
    //$$
    //$$         // The player uses two of the three potions in a fight: 1 is below the threshold of 2.
    //$$         server.submit(() -> {
    //$$             ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$             int removed = 0;
    //$$             for (int i = 0; i < sp.getInventory().getContainerSize() && removed < 2; i++) {
    //$$                 if (sp.getInventory().getItem(i).is(Items.SPLASH_POTION)) {
    //$$                     sp.getInventory().setItem(i, ItemStack.EMPTY);
    //$$                     removed++;
    //$$                 }
    //$$             }
    //$$             sp.inventoryMenu.broadcastChanges();
    //$$             return null;
    //$$         }).get();
    //$$         Debug.logHarness("BREW_V2_FIXTURE J: removed 2 splash potions, kit is now 1/3 (below 2)");
    //$$
    //$$         long deadline = System.currentTimeMillis() + 300_000L;
    //$$         Census after = census(server);
    //$$         while (System.currentTimeMillis() < deadline) {
    //$$             Thread.sleep(500L);
    //$$             after = census(server);
    //$$             if (after.held("splash_potion[strong_healing]") >= 3 && after.stand().getOrDefault("nether_wart", 0) == 0) break;
    //$$         }
    //$$         Thread.sleep(2500L);
    //$$         after = census(server);
    //$$         c.eq("restocked to exactly the target", 3, after.held("splash_potion[strong_healing]"));
    //$$         c.eq("only the 2 missing potions brewed: water 6 -> 4", 4, after.all("potion[water]"));
    //$$         c.eq("wart 4 -> 3", 3, after.all("nether_wart"));
    //$$         c.eq("melon 4 -> 3", 3, after.all("glistering_melon_slice"));
    //$$         c.eq("glowstone 4 -> 3", 3, after.all("glowstone_dust"));
    //$$         c.eq("gunpowder 4 -> 3", 3, after.all("gunpowder"));
    //$$         c.eq("blaze 2 -> 1", 1, after.all("blaze_powder"));
    //$$         c.eq("watch keeps running after the restock", true, chainActive(mc, mod));
    //$$         c.eq("one batch brewed", 1, task instanceof StockCombatKitTask k ? k.batchesBrewed() : -1);
    //$$
    //$$         Thread.sleep(3000L);
    //$$         c.eq("quiet again once stocked", after.signature(), census(server).signature());
    //$$         command(mc, "@potionkit stop");
    //$$         Thread.sleep(800L);
    //$$         c.eq("stopped cleanly: chain idle", false, chainActive(mc, mod));
    //$$         c.eq("cursor empty", 0, census(server).cursor());
    //$$         return new Report("J_pass_kit_watch_restocks_when_threshold_is_crossed", c.ok(),
    //$$                 (c.ok() ? "checks=" + c.passes.size() : "FAILED " + c.failures) + " | inv=" + after.player() + " chest=" + after.chest());
    //$$     }
    //$$
    //$$     /** The bundled recipe table must equal the game's own brewing recipes, pair for pair. */
    //$$     private static Report graphMatchesServer(MinecraftServer server) throws Exception {
    //$$         return server.submit(() -> {
    //$$             Checks c = new Checks();
    //$$             BrewingGraph graph = BrewingGraph.vanilla();
    //$$             ServerLevel level = server.overworld();
    //$$             var manager = server.getRecipeManager();
    //$$
    //$$             int serverRecipes = 0;
    //$$             for (RecipeHolder<?> h : manager.getRecipes()) {
    //$$                 if (h.value() instanceof BrewingRecipe) serverRecipes++;
    //$$             }
    //$$             c.eq("server brewing recipe count equals bundled table", graph.edgeCount(), serverRecipes);
    //$$
    //$$             Item[] forms = {Items.POTION, Items.SPLASH_POTION, Items.LINGERING_POTION};
    //$$             List<String> reagentIds = new ArrayList<>(graph.reagents());
    //$$             for (String decoy : List.of("minecraft:diamond", "minecraft:stick", "minecraft:apple", "minecraft:bone_meal", "minecraft:honey_bottle")) {
    //$$                 reagentIds.add(decoy);
    //$$             }
    //$$             int pairs = 0;
    //$$             List<String> mismatches = new ArrayList<>();
    //$$             for (PotionCatalog.Info info : PotionCatalog.all()) {
    //$$                 Optional<? extends Holder<Potion>> holder = BuiltInRegistries.POTION.get(Identifier.parse(info.id()));
    //$$                 if (holder.isEmpty()) {
    //$$                     mismatches.add("potion type missing from the game registry: " + info.id());
    //$$                     continue;
    //$$                 }
    //$$                 for (Item form : forms) {
    //$$                     ItemStack input = PotionContents.createItemStack(form, holder.get());
    //$$                     PotionState state = new PotionState(ItemComponentReader.itemId(form), info.id());
    //$$                     for (String reagentId : reagentIds) {
    //$$                         Item reagent = ItemComponentReader.itemById(reagentId);
    //$$                         if (reagent == Items.AIR) {
    //$$                             mismatches.add("reagent missing from the game registry: " + reagentId);
    //$$                             continue;
    //$$                         }
    //$$                         pairs++;
    //$$                         BrewingInput in = new BrewingInput(input, new ItemStack(reagent));
    //$$                         Optional<RecipeHolder<BrewingRecipe>> recipe = manager.getRecipeFor(RecipeType.BREWING, in, level);
    //$$                         Optional<PotionState> mine = graph.apply(state, reagentId);
    //$$                         String serverResult = null;
    //$$                         if (recipe.isPresent()) {
    //$$                             ItemStack out = recipe.get().value().assemble(in);
    //$$                             serverResult = ItemComponentReader.itemId(out) + "[" + ItemComponentReader.readPotionId(out) + "]";
    //$$                         }
    //$$                         String myResult = mine.map(PotionState::toString).orElse(null);
    //$$                         if (!java.util.Objects.equals(serverResult, myResult) && mismatches.size() < 12) {
    //$$                             mismatches.add(state + " + " + reagentId + ": server=" + serverResult + " bundled=" + myResult);
    //$$                         } else if (!java.util.Objects.equals(serverResult, myResult)) {
    //$$                             mismatches.add("...");
    //$$                         }
    //$$                     }
    //$$                 }
    //$$             }
    //$$             c.eq("every (bottle, reagent) pair agrees with the server (" + pairs + " pairs)", List.of(), mismatches);
    //$$             return new Report("H_graph_matches_server_recipes", c.ok(), c.ok() ? "checks=" + c.passes.size() + " pairs=" + pairs : "FAILED " + c.failures);
    //$$         }).get();
    //$$     }
    //#endif
}

package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.tasks.road.RoadBuildTask;
//$$ import adris.altoclef.tasksystem.Task;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import baritone.api.process.IRoadProcess;
//$$ import baritone.api.utils.Rotation;
//$$ import baritone.api.utils.RotationUtils;
//$$ import baritone.api.utils.input.Input;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.core.Direction;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.level.GameType;
//$$ import net.minecraft.world.level.block.Block;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.CropBlock;
//$$ import net.minecraft.world.level.block.LeavesBlock;
//$$ import net.minecraft.world.level.block.SlabBlock;
//$$ import net.minecraft.world.level.block.StairBlock;
//$$ import net.minecraft.world.level.block.entity.BlockEntity;
//$$ import net.minecraft.world.level.block.entity.ChestBlockEntity;
//$$ import net.minecraft.world.level.block.state.BlockState;
//$$ import net.minecraft.world.level.block.state.properties.BlockStateProperties;
//$$ import net.minecraft.world.level.block.state.properties.Half;
//$$ import net.minecraft.world.level.block.state.properties.SlabType;
//$$ import net.minecraft.world.level.gamerules.GameRules;
//$$ import net.minecraft.world.phys.Vec3;
//$$
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayDeque;
//$$ import java.util.ArrayList;
//$$ import java.util.Collections;
//$$ import java.util.HashMap;
//$$ import java.util.HashSet;
//$$ import java.util.List;
//$$ import java.util.Locale;
//$$ import java.util.Map;
//$$ import java.util.Set;
//$$ import java.util.concurrent.atomic.AtomicBoolean;
//$$ import java.util.concurrent.atomic.AtomicInteger;
//$$ import java.util.concurrent.atomic.AtomicReference;
//#endif

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for Terrain Roads v2 (Wave 2):
 * "Connect the hall, the hilltop outpost, and the village with a two-wide no-jump road network using stairs/slabs
 * on slopes, respecting protected plots and pulling materials from our supply chest when needed."
 * <p>
 * Exercises the bot exclusively through the normal player entry point ({@code @road chest ...} and
 * {@code @road build ... supply=depot}) with server-side authoritative audits and an independent real-player
 * bidirectional no-jump walk across all 6 directed waypoint pairs.
 */
public final class RoadNetworkV2Fixture {

    private static volatile Thread running;

    private RoadNetworkV2Fixture() {
    }

    public static String start(AltoClef mod) {
        return start(mod, Boolean.getBoolean("tenorclef.roadV2Fixture.exit"));
    }

    public static String start(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        Debug.logWarning("ROAD_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "ROAD_V2_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "ROAD_V2_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "ROAD_V2_FIXTURE requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runAll(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("ROAD_V2_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         if (exitOnFinish || Boolean.getBoolean("tenorclef.roadV2Fixture.exit")) {
        //$$             Debug.logHarness("ROAD_V2_FIXTURE exiting client as requested");
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "RoadNetworkV2Fixture");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "ROAD_V2_FIXTURE started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private static final int OX = 200;
    //$$ private static final int DECK_Y = 128;
    //$$ private static final int FEET_Y = DECK_Y + 1;
    //$$ private static final int OZ = 200;
    //$$
    //$$ private static final BlockPos HALL = new BlockPos(OX, FEET_Y, OZ);
    //$$ private static final BlockPos HILLTOP = new BlockPos(OX + 35, FEET_Y + 8, OZ + 20);
    //$$ private static final BlockPos VILLAGE = new BlockPos(OX + 48, FEET_Y, OZ + 4);
    //$$ private static final BlockPos DEPOT_CHEST = new BlockPos(OX - 2, FEET_Y, OZ - 2);
    //$$
    //$$ private static final int PROT_MIN_X = OX + 10;
    //$$ private static final int PROT_MAX_X = OX + 20;
    //$$ private static final int PROT_MIN_Z = OZ - 4;
    //$$ private static final int PROT_MAX_Z = OZ + 4;
    //$$
    //$$ private static final int MIN_X = OX - 24;
    //$$ private static final int MAX_X = OX + 72;
    //$$ private static final int MIN_Z = OZ - 24;
    //$$ private static final int MAX_Z = OZ + 44;
    //$$
    //$$ private record NamedPoint(String name, BlockPos feet) {}
    //$$
    //$$ private record WalkOutcome(String from, String to, boolean reached, int jumps, int waterTicks, int ticks) {}
    //$$
    //$$ private static void runAll(Minecraft mc, AltoClef mod) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     if (server == null) {
    //$$         Debug.logHarness("ROAD_V2_FIXTURE no integrated server");
    //$$         return;
    //$$     }
    //$$     List<String> lines = new ArrayList<>();
    //$$     log(lines, "=== ROAD_V2_FIXTURE START (MC 26.3 interactive Fabric) ===");
    //$$
    //$$     Map<Long, BlockState> beforeCorridor = buildArenaAndSnapshot(server, mc);
    //$$     waitForClientChunks(mc, 15_000L);
    //$$     Thread.sleep(1000L);
    //$$
    //$$     Map<Long, BlockState> protBefore = snapshotProtected(server);
    //$$
    //$$     // Register named supply chest via normal player command entry point.
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         AltoClef.getCommandExecutor().execute("@road chest depot "
    //$$                 + DEPOT_CHEST.getX() + " " + DEPOT_CHEST.getY() + " " + DEPOT_CHEST.getZ());
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(400L);
    //$$
    //$$     String wpSpec = HALL.getX() + "," + HALL.getY() + "," + HALL.getZ() + " "
    //$$             + HILLTOP.getX() + "," + HILLTOP.getY() + "," + HILLTOP.getZ() + " "
    //$$             + VILLAGE.getX() + "," + VILLAGE.getY() + "," + VILLAGE.getZ();
    //$$     String protSpec = "protect=farm_plot@" + PROT_MIN_X + "," + PROT_MIN_Z + ":" + PROT_MAX_X + "," + PROT_MAX_Z;
    //$$
    //$$     // ---- CASE 1: Over-budget infeasible fixture (budget=18 < 24 required) ----
    //$$     stockPlayerPartialAndChest(server, mc, 4, 4, 0, 64, 64, 64);
    //$$     int chestBeforeInfeas = countChestTotal(server);
    //$$     String infeasCmd = "@road build " + wpSpec + " " + protSpec + " budget=18 supply=depot";
    //$$     log(lines, "[CASE1_INFEASIBLE] executing: " + infeasCmd);
    //$$     RoadBuildTask infeasTask = runCommandAndWaitTask(mc, mod, infeasCmd, 30_000L);
    //$$     int infeasProtEdits = countBlockDiffs(server, protBefore);
    //$$     int infeasPlaced = countPlacedRoadBlocks(server, beforeCorridor);
    //$$     int chestAfterInfeas = countChestTotal(server);
    //$$     String infeasSummary = infeasTask == null ? "null-task" : infeasTask.terminalSummary();
    //$$     boolean infeasPass = infeasTask != null && !infeasTask.succeeded()
    //$$             && infeasSummary.contains("BUDGET_EXCEEDED")
    //$$             && infeasProtEdits == 0 && infeasPlaced == 0
    //$$             && chestAfterInfeas == chestBeforeInfeas;
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "[CASE1_INFEASIBLE] pass=%s protEdits=%d placed=%d chestDelta=%d summary=%s",
    //$$             infeasPass, infeasProtEdits, infeasPlaced, chestBeforeInfeas - chestAfterInfeas,
    //$$             infeasSummary.replace('\n', ' ')));
    //$$
    //$$     // ---- CASE 2: Feasible 3-waypoint graded network + partial inventory + supply chest restock ----
    //$$     stockPlayerPartialAndChest(server, mc, 4, 4, 0, 64, 64, 64);
    //$$     int chestBeforeBuild = countChestTotal(server);
    //$$     String feasCmd = "@road build " + wpSpec + " " + protSpec + " budget=48 supply=depot";
    //$$     log(lines, "[CASE2_NETWORK_SUPPLY] executing: " + feasCmd);
    //$$     RoadBuildTask feasTask = runCommandAndWaitTask(mc, mod, feasCmd, 300_000L);
    //$$     Thread.sleep(600L);
    //$$
    //$$     AtomicReference<String> verifyOut = new AtomicReference<>("");
    //$$     AtomicReference<Double> plannerMs = new AtomicReference<>(-1.0);
    //$$     mc.submit(() -> {
    //$$         IRoadProcess road = mod.getClientBaritone().getRoadProcess();
    //$$         if (road != null) {
    //$$             verifyOut.set(road.verify());
    //$$             plannerMs.set(road.lastPlannerTimeMs());
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     int serverProtEdits = countBlockDiffs(server, protBefore);
    //$$     int[] placedCounts = countPlacedRoadBlocksDetailed(server, beforeCorridor); // [total, cobble, stairs, slabs, badOrient]
    //$$     int chestAfterBuild = countChestTotal(server);
    //$$     int chestDelta = chestBeforeBuild - chestAfterBuild;
    //$$     int restockTrips = feasTask == null ? 0 : feasTask.restockTrips();
    //$$     Map<String, Integer> withdrawn = feasTask == null ? Map.of() : feasTask.withdrawnTotal();
    //$$
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "[CASE2_BUILD] taskOk=%s planner=%.2fms placed=%d/48 (cobble=%d stairs=%d slabs=%d badOrient=%d) protEdits=%d restockTrips=%d chestDelta=%d withdrawn=%s",
    //$$             feasTask != null && feasTask.succeeded(), plannerMs.get(),
    //$$             placedCounts[0], placedCounts[1], placedCounts[2], placedCounts[3], placedCounts[4],
    //$$             serverProtEdits, restockTrips, chestDelta, withdrawn));
    //$$     log(lines, "[CASE2_VERIFY] " + verifyOut.get());
    //$$
    //$$     // ---- CASE 3: Independent second-traveler LIVE walks across all 6 directed waypoint pairs ----
    //$$     List<NamedPoint> wps = List.of(
    //$$             new NamedPoint("hall", HALL),
    //$$             new NamedPoint("hilltop", HILLTOP),
    //$$             new NamedPoint("village", VILLAGE)
    //$$     );
    //$$     List<WalkOutcome> walks = new ArrayList<>();
    //$$     int walksPassed = 0;
    //$$     for (int i = 0; i < wps.size(); i++) {
    //$$         for (int j = 0; j < wps.size(); j++) {
    //$$             if (i == j) continue;
    //$$             WalkOutcome wo = runIndependentLiveNoJumpWalk(mc, server, mod, wps.get(i), wps.get(j));
    //$$             walks.add(wo);
    //$$             boolean wOk = wo.reached() && wo.jumps() == 0 && wo.waterTicks() == 0;
    //$$             if (wOk) walksPassed++;
    //$$             log(lines, String.format(Locale.ROOT,
    //$$                     "[WALK %s->%s] ok=%s reached=%s jumps=%d water=%d ticks=%d",
    //$$                     wo.from(), wo.to(), wOk, wo.reached(), wo.jumps(), wo.waterTicks(), wo.ticks()));
    //$$         }
    //$$     }
    //$$
    //$$     boolean allPassed = infeasPass
    //$$             && feasTask != null && feasTask.succeeded()
    //$$             && serverProtEdits == 0
    //$$             && placedCounts[0] <= 48 && placedCounts[2] > 0 && placedCounts[4] == 0
    //$$             && restockTrips >= 1 && chestDelta > 0
    //$$             && verifyOut.get().startsWith("Verify PASS")
    //$$             && walksPassed == 6;
    //$$
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "ROAD_V2_FIXTURE SUMMARY: ALL_PASS=%s infeasible=%s build=%s supplyTrips=%d chestDelta=%d protEdits=%d placed=%d/48 walks=%d/6 planner=%.2fms",
    //$$             allPassed, infeasPass, feasTask != null && feasTask.succeeded(),
    //$$             restockTrips, chestDelta, serverProtEdits, placedCounts[0], walksPassed, plannerMs.get()));
    //$$
    //$$     Path outFile = mc.gameDirectory.toPath().resolve("road_network_v2_fixture_result.txt");
    //$$     Files.write(outFile, lines);
    //$$     Debug.logHarness("ROAD_V2_FIXTURE wrote " + outFile.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static RoadBuildTask runCommandAndWaitTask(Minecraft mc, AltoClef mod, String cmd, long timeoutMs) throws Exception {
    //$$     AtomicReference<RoadBuildTask> taskRef = new AtomicReference<>();
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         AltoClef.getCommandExecutor().execute(cmd);
    //$$         Task t = mod.getUserTaskChain().getCurrentTask();
    //$$         if (t instanceof RoadBuildTask rbt) {
    //$$             taskRef.set(rbt);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     long deadline = System.currentTimeMillis() + timeoutMs;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         RoadBuildTask rbt = taskRef.get();
    //$$         if (rbt == null) {
    //$$             mc.submit(() -> {
    //$$                 Task t = mod.getUserTaskChain().getCurrentTask();
    //$$                 if (t instanceof RoadBuildTask found) taskRef.set(found);
    //$$                 return null;
    //$$             }).get();
    //$$             rbt = taskRef.get();
    //$$         }
    //$$         if (rbt != null && rbt.isFinished()) {
    //$$             return rbt;
    //$$         }
    //$$         Thread.sleep(250L);
    //$$     }
    //$$     // Cancel on timeout cleanly
    //$$     mc.submit(() -> {
    //$$         RoadBuildTask rbt = taskRef.get();
    //$$         if (rbt != null) rbt.requestCancel();
    //$$         mod.cancelUserTask();
    //$$         return null;
    //$$     }).get();
    //$$     return taskRef.get();
    //$$ }
    //$$
    //$$ private static Map<Long, BlockState> buildArenaAndSnapshot(MinecraftServer server, Minecraft mc) throws Exception {
    //$$     Map<Long, BlockState> before = new HashMap<>();
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         ServerPlayer player = server.getPlayerList().getPlayer(mc.player.getUUID());
    //$$         server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$         level.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
    //$$         server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamerule advance_time false");
    //$$         server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "time set noon");
    //$$         if (player != null) {
    //$$             player.setGameMode(GameType.SURVIVAL);
    //$$             player.teleportTo(HALL.getX() + 0.5, HALL.getY() + 2.0, HALL.getZ() + 0.5);
    //$$         }
    //$$         // Build clean elevated terrain arena matching RoadCorridorFixtures.fixtureWave2ThreeWaypointNetwork
    //$$         for (int x = MIN_X - 2; x <= MAX_X + 2; x++) {
    //$$             for (int z = MIN_Z - 2; z <= MAX_Z + 2; z++) {
    //$$                 int rx = x - OX;
    //$$                 int rz = z - OZ;
    //$$                 boolean inStream = (rz >= 7 && rz <= 10) ? (rx >= 25 && rx <= 28) : (rx >= 21 && rx <= 31);
    //$$                 int hillAdd = 0;
    //$$                 if (rx >= 32 && rx <= 44) {
    //$$                     if (rz >= 11 && rz <= 18) hillAdd = rz - 10;
    //$$                     else if (rz >= 19 && rz <= 25) hillAdd = 8;
    //$$                 }
    //$$                 boolean inProt = x >= PROT_MIN_X && x <= PROT_MAX_X && z >= PROT_MIN_Z && z <= PROT_MAX_Z;
    //$$
    //$$                 for (int y = DECK_Y - 2; y <= DECK_Y + 13; y++) {
    //$$                     BlockState bs = Blocks.AIR.defaultBlockState();
    //$$                     if (inStream) {
    //$$                         if (y <= DECK_Y - 2) bs = Blocks.DIRT.defaultBlockState();
    //$$                         else if (y <= DECK_Y) bs = Blocks.WATER.defaultBlockState();
    //$$                     } else if (inProt) {
    //$$                         if (y < DECK_Y) bs = Blocks.DIRT.defaultBlockState();
    //$$                         else if (y == DECK_Y) bs = Blocks.FARMLAND.defaultBlockState().setValue(BlockStateProperties.MOISTURE, 7);
    //$$                         else if (y == DECK_Y + 1) bs = Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7);
    //$$                     } else {
    //$$                         int topY = DECK_Y + hillAdd;
    //$$                         if (y < topY) bs = Blocks.DIRT.defaultBlockState();
    //$$                         else if (y == topY) bs = Blocks.GRASS_BLOCK.defaultBlockState();
    //$$                     }
    //$$                     level.setBlock(new BlockPos(x, y, z), bs, 3);
    //$$                 }
    //$$             }
    //$$         }
    //$$         // Place scattered decorative trees matching fixture
    //$$         placeTree(level, OX + 39, DECK_Y, OZ + 6);
    //$$         placeTree(level, OX + 36, DECK_Y + 8, OZ + 22);
    //$$         // Place supply chest next to hall
    //$$         level.setBlock(DEPOT_CHEST, Blocks.CHEST.defaultBlockState(), 3);
    //$$         // Snapshot entire corridor for authoritative server-side placement diffing
    //$$         for (int x = MIN_X; x <= MAX_X; x++) {
    //$$             for (int z = MIN_Z; z <= MAX_Z; z++) {
    //$$                 for (int y = DECK_Y - 1; y <= DECK_Y + 11; y++) {
    //$$                     BlockPos bp = new BlockPos(x, y, z);
    //$$                     before.put(packPos(x, y, z), level.getBlockState(bp));
    //$$                 }
    //$$             }
    //$$         }
    //$$         if (player != null) {
    //$$             player.teleportTo(HALL.getX() + 0.5, HALL.getY(), HALL.getZ() + 0.5);
    //$$         }
    //$$     }).join();
    //$$     return before;
    //$$ }
    //$$
    //$$ private static void placeTree(ServerLevel level, int x, int baseY, int z) {
    //$$     level.setBlock(new BlockPos(x, baseY + 1, z), Blocks.OAK_LOG.defaultBlockState(), 3);
    //$$     BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
    //$$     level.setBlock(new BlockPos(x, baseY + 2, z), leaves, 3);
    //$$     level.setBlock(new BlockPos(x + 1, baseY + 2, z), leaves, 3);
    //$$     level.setBlock(new BlockPos(x - 1, baseY + 2, z), leaves, 3);
    //$$ }
    //$$
    //$$ private static void stockPlayerPartialAndChest(
    //$$         MinecraftServer server, Minecraft mc,
    //$$         int pCobble, int pStairs, int pSlabs,
    //$$         int cCobble, int cStairs, int cSlabs) {
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         ServerPlayer player = server.getPlayerList().getPlayer(mc.player.getUUID());
    //$$         if (player != null) {
    //$$             player.getInventory().clearContent();
    //$$             if (pCobble > 0) player.getInventory().add(new ItemStack(Items.COBBLESTONE, pCobble));
    //$$             if (pStairs > 0) player.getInventory().add(new ItemStack(Items.COBBLESTONE_STAIRS, pStairs));
    //$$             if (pSlabs > 0) player.getInventory().add(new ItemStack(Items.COBBLESTONE_SLAB, pSlabs));
    //$$             player.getInventory().add(new ItemStack(Items.IRON_PICKAXE, 1));
    //$$             player.getInventory().add(new ItemStack(Items.IRON_AXE, 1));
    //$$             player.getInventory().add(new ItemStack(Items.IRON_SHOVEL, 1));
    //$$             player.teleportTo(HALL.getX() + 0.5, HALL.getY(), HALL.getZ() + 0.5);
    //$$         }
    //$$         BlockEntity be = level.getBlockEntity(DEPOT_CHEST);
    //$$         if (be instanceof ChestBlockEntity chest) {
    //$$             chest.clearContent();
    //$$             int slot = 0;
    //$$             if (cCobble > 0) chest.setItem(slot++, new ItemStack(Items.COBBLESTONE, cCobble));
    //$$             if (cStairs > 0) chest.setItem(slot++, new ItemStack(Items.COBBLESTONE_STAIRS, cStairs));
    //$$             if (cSlabs > 0) chest.setItem(slot++, new ItemStack(Items.COBBLESTONE_SLAB, cSlabs));
    //$$             chest.setChanged();
    //$$         }
    //$$     }).join();
    //$$ }
    //$$
    //$$ private static int countChestTotal(MinecraftServer server) {
    //$$     AtomicInteger total = new AtomicInteger();
    //$$     server.submit(() -> {
    //$$         BlockEntity be = server.overworld().getBlockEntity(DEPOT_CHEST);
    //$$         if (be instanceof ChestBlockEntity chest) {
    //$$             int sum = 0;
    //$$             for (int i = 0; i < chest.getContainerSize(); i++) {
    //$$                 sum += chest.getItem(i).getCount();
    //$$             }
    //$$             total.set(sum);
    //$$         }
    //$$     }).join();
    //$$     return total.get();
    //$$ }
    //$$
    //$$ private static Map<Long, BlockState> snapshotProtected(MinecraftServer server) {
    //$$     Map<Long, BlockState> snap = new HashMap<>();
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         for (int x = PROT_MIN_X; x <= PROT_MAX_X; x++) {
    //$$             for (int z = PROT_MIN_Z; z <= PROT_MAX_Z; z++) {
    //$$                 for (int y = DECK_Y - 1; y <= DECK_Y + 4; y++) {
    //$$                     snap.put(packPos(x, y, z), level.getBlockState(new BlockPos(x, y, z)));
    //$$                 }
    //$$             }
    //$$         }
    //$$     }).join();
    //$$     return snap;
    //$$ }
    //$$
    //$$ private static int countBlockDiffs(MinecraftServer server, Map<Long, BlockState> snap) {
    //$$     AtomicInteger diffs = new AtomicInteger();
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         int d = 0;
    //$$         for (Map.Entry<Long, BlockState> e : snap.entrySet()) {
    //$$             BlockPos bp = unpackPos(e.getKey());
    //$$             if (level.getBlockState(bp).getBlock() != e.getValue().getBlock()) d++;
    //$$         }
    //$$         diffs.set(d);
    //$$     }).join();
    //$$     return diffs.get();
    //$$ }
    //$$
    //$$ private static int countPlacedRoadBlocks(MinecraftServer server, Map<Long, BlockState> before) {
    //$$     return countPlacedRoadBlocksDetailed(server, before)[0];
    //$$ }
    //$$
    //$$ /** Returns {@code {total, cobblestone, stairs, slabs, badOrientations}}. */
    //$$ private static int[] countPlacedRoadBlocksDetailed(MinecraftServer server, Map<Long, BlockState> before) {
    //$$     int[] counts = new int[5];
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         for (Map.Entry<Long, BlockState> e : before.entrySet()) {
    //$$             BlockPos bp = unpackPos(e.getKey());
    //$$             BlockState now = level.getBlockState(bp);
    //$$             if (now.equals(e.getValue())) continue;
    //$$             Block b = now.getBlock();
    //$$             if (b == Blocks.COBBLESTONE) {
    //$$                 counts[0]++; counts[1]++;
    //$$             } else if (b == Blocks.COBBLESTONE_STAIRS) {
    //$$                 counts[0]++; counts[2]++;
    //$$                 if (!now.hasProperty(StairBlock.HALF) || now.getValue(StairBlock.HALF) != Half.BOTTOM
    //$$                         || (now.hasProperty(StairBlock.WATERLOGGED) && now.getValue(StairBlock.WATERLOGGED))) {
    //$$                     counts[4]++;
    //$$                 }
    //$$             } else if (b == Blocks.COBBLESTONE_SLAB) {
    //$$                 counts[0]++; counts[3]++;
    //$$                 if (!now.hasProperty(SlabBlock.TYPE) || now.getValue(SlabBlock.TYPE) != SlabType.BOTTOM
    //$$                         || (now.hasProperty(SlabBlock.WATERLOGGED) && now.getValue(SlabBlock.WATERLOGGED))) {
    //$$                     counts[4]++;
    //$$                 }
    //$$             }
    //$$         }
    //$$     }).join();
    //$$     return counts;
    //$$ }
    //$$
    //$$ private static void waitForClientChunks(Minecraft mc, long timeoutMs) throws Exception {
    //$$     long deadline = System.currentTimeMillis() + timeoutMs;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         AtomicBoolean ready = new AtomicBoolean(false);
    //$$         mc.submit(() -> {
    //$$             if (mc.level != null) {
    //$$                 boolean ok = true;
    //$$                 for (int x = MIN_X; x <= MAX_X && ok; x += 12) {
    //$$                     for (int z = MIN_Z; z <= MAX_Z && ok; z += 12) {
    //$$                         if (!mc.level.isLoaded(new BlockPos(x, DECK_Y, z))) ok = false;
    //$$                     }
    //$$                 }
    //$$                 ready.set(ok && mc.level.isLoaded(VILLAGE) && mc.level.isLoaded(HILLTOP));
    //$$             }
    //$$             return null;
    //$$         }).get();
    //$$         if (ready.get()) return;
    //$$         Thread.sleep(200L);
    //$$     }
    //$$ }
    //$$
    //$$ /**
    //$$  * Independent second-traveler live walk: empties inventory, teleports player to {@code from}, computes an
    //$$  * independent raw-block no-jump BFS directly over client-visible Minecraft blocks, and drives the real player
    //$$  * strictly with {@code Input.MOVE_FORWARD} + yaw steering (jumping, digging, and placing disabled).
    //$$  */
    //$$ private static WalkOutcome runIndependentLiveNoJumpWalk(
    //$$         Minecraft mc, MinecraftServer server, AltoClef mod,
    //$$         NamedPoint from, NamedPoint to) throws Exception {
    //$$     server.submit(() -> {
    //$$         ServerPlayer sp = server.getPlayerList().getPlayer(mc.player.getUUID());
    //$$         if (sp != null) {
    //$$             sp.getInventory().clearContent();
    //$$             sp.teleportTo(from.feet().getX() + 0.5, from.feet().getY(), from.feet().getZ() + 0.5);
    //$$             sp.setDeltaMovement(Vec3.ZERO);
    //$$         }
    //$$     }).join();
    //$$     Thread.sleep(250L);
    //$$
    //$$     AtomicReference<List<BlockPos>> pathRef = new AtomicReference<>(List.of());
    //$$     mc.submit(() -> {
    //$$         mod.getClientBaritone().getPathingBehavior().cancelEverything();
    //$$         mod.getClientBaritone().getInputOverrideHandler().clearAllKeys();
    //$$         pathRef.set(findRawNoJumpPath(mc, from.feet(), to.feet()));
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     List<BlockPos> path = pathRef.get();
    //$$     if (path.isEmpty()) {
    //$$         return new WalkOutcome(from.name(), to.name(), false, 0, 0, 0);
    //$$     }
    //$$
    //$$     int wpIdx = 0;
    //$$     int jumps = 0;
    //$$     int waterTicks = 0;
    //$$     boolean reached = false;
    //$$     int ticks = 0;
    //$$     final int maxSteps = 450; // ~22 seconds at 50ms/step
    //$$
    //$$     for (; ticks < maxSteps; ticks++) {
    //$$         int curIdx = wpIdx;
    //$$         int[] stepRes = mc.submit(() -> {
    //$$             var io = mod.getClientBaritone().getInputOverrideHandler();
    //$$             io.clearAllKeys();
    //$$             int idx = curIdx;
    //$$             while (idx < path.size() - 1) {
    //$$                 BlockPos wp = path.get(idx);
    //$$                 double dx = mc.player.getX() - (wp.getX() + 0.5);
    //$$                 double dz = mc.player.getZ() - (wp.getZ() + 0.5);
    //$$                 if (dx * dx + dz * dz <= 0.45 * 0.45 && Math.abs(mc.player.getY() - wp.getY()) <= 1.2) {
    //$$                     idx++;
    //$$                 } else {
    //$$                     break;
    //$$                 }
    //$$             }
    //$$             BlockPos target = path.get(idx);
    //$$             Vec3 tv = new Vec3(target.getX() + 0.5, mc.player.getEyeY(), target.getZ() + 0.5);
    //$$             Rotation rot = RotationUtils.calcRotationFromVec3d(mc.player.getEyePosition(), tv,
    //$$                     new Rotation(mc.player.getYRot(), mc.player.getXRot()));
    //$$             mc.player.setYRot(rot.getYaw());
    //$$             mc.player.setXRot(0.0f);
    //$$             io.setInputForceState(Input.MOVE_FORWARD, true);
    //$$
    //$$             boolean jumped = io.isInputForcedDown(Input.JUMP);
    //$$             boolean wet = mc.player.isInWater();
    //$$             double ex = mc.player.getX() - (to.feet().getX() + 0.5);
    //$$             double ez = mc.player.getZ() - (to.feet().getZ() + 0.5);
    //$$             boolean atEnd = Math.abs(mc.player.getY() - to.feet().getY()) < 0.65 && ex * ex + ez * ez <= 2.25;
    //$$             return new int[]{idx, jumped ? 1 : 0, wet ? 1 : 0, atEnd ? 1 : 0};
    //$$         }).get();
    //$$         wpIdx = stepRes[0];
    //$$         if (stepRes[1] != 0) jumps++;
    //$$         if (stepRes[2] != 0) waterTicks++;
    //$$         if (stepRes[3] != 0) {
    //$$             reached = true;
    //$$             break;
    //$$         }
    //$$         Thread.sleep(50L);
    //$$     }
    //$$     mc.submit(() -> {
    //$$         mod.getClientBaritone().getInputOverrideHandler().clearAllKeys();
    //$$         return null;
    //$$     }).get();
    //$$     return new WalkOutcome(from.name(), to.name(), reached, jumps, waterTicks, ticks);
    //$$ }
    //$$
    //$$ /** Independent raw client-world no-jump BFS (reads only live Minecraft BlockStates, max step up <= 0.5). */
    //$$ private static List<BlockPos> findRawNoJumpPath(Minecraft mc, BlockPos startFeet, BlockPos endFeet) {
    //$$     if (mc.level == null) return List.of();
    //$$     BlockPos startFloor = startFeet.below();
    //$$     BlockPos endFloor = endFeet.below();
    //$$     long sKey = packPos(startFloor.getX(), startFloor.getY(), startFloor.getZ());
    //$$     long eKey = packPos(endFloor.getX(), endFloor.getY(), endFloor.getZ());
    //$$     Map<Long, Long> parent = new HashMap<>();
    //$$     Set<Long> visited = new HashSet<>();
    //$$     ArrayDeque<Long> q = new ArrayDeque<>();
    //$$     visited.add(sKey);
    //$$     q.add(sKey);
    //$$     int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    //$$     boolean found = false;
    //$$     while (!q.isEmpty()) {
    //$$         long cur = q.poll();
    //$$         if (cur == eKey) { found = true; break; }
    //$$         BlockPos cp = unpackPos(cur);
    //$$         BlockState cState = mc.level.getBlockState(cp);
    //$$         for (int[] d : dirs) {
    //$$             int nx = cp.getX() + d[0];
    //$$             int nz = cp.getZ() + d[1];
    //$$             if (nx < MIN_X || nx > MAX_X || nz < MIN_Z || nz > MAX_Z) continue;
    //$$             if (nx >= PROT_MIN_X && nx <= PROT_MAX_X && nz >= PROT_MIN_Z && nz <= PROT_MAX_Z) continue;
    //$$             for (int dy = -1; dy <= 1; dy++) {
    //$$                 int ny = cp.getY() + dy;
    //$$                 if (ny < DECK_Y - 2 || ny > DECK_Y + 12) continue;
    //$$                 long nk = packPos(nx, ny, nz);
    //$$                 if (visited.contains(nk)) continue;
    //$$                 BlockPos np = new BlockPos(nx, ny, nz);
    //$$                 BlockState nState = mc.level.getBlockState(np);
    //$$                 if (!canStepRawNoJump(mc, cp, cState, np, nState, d[0], d[1])) continue;
    //$$                 visited.add(nk);
    //$$                 parent.put(nk, cur);
    //$$                 q.add(nk);
    //$$             }
    //$$         }
    //$$     }
    //$$     if (!found) return List.of();
    //$$     List<BlockPos> out = new ArrayList<>();
    //$$     for (Long k = eKey; k != null; k = parent.get(k)) {
    //$$         out.add(unpackPos(k).above());
    //$$     }
    //$$     Collections.reverse(out);
    //$$     return out;
    //$$ }
    //$$
    //$$ private static boolean canStepRawNoJump(Minecraft mc, BlockPos cp, BlockState cs, BlockPos np, BlockState ns, int dx, int dz) {
    //$$     double exitY = rawSurfaceY(mc, cp, cs, dx, dz, true);
    //$$     double entryY = rawSurfaceY(mc, np, ns, dx, dz, false);
    //$$     if (Double.isNaN(exitY) || Double.isNaN(entryY)) return false;
    //$$     double delta = entryY - exitY;
    //$$     if (delta > 0.501 || delta < -1.001) return false;
    //$$     // Verify 2 blocks of clear headroom at destination and transition headroom
    //$$     if (!isPassableRaw(mc, np.above()) || !isPassableRaw(mc, np.above(2))) return false;
    //$$     if (np.getY() > cp.getY() && !isPassableRaw(mc, cp.above(3))) return false;
    //$$     if (cp.getY() > np.getY() && !isPassableRaw(mc, np.above(3))) return false;
    //$$     return true;
    //$$ }
    //$$
    //$$ private static double rawSurfaceY(Minecraft mc, BlockPos pos, BlockState s, int dx, int dz, boolean isExit) {
    //$$     if (s.isAir() || !s.getFluidState().isEmpty()) return Double.NaN;
    //$$     Block b = s.getBlock();
    //$$     if (b instanceof StairBlock && s.hasProperty(StairBlock.HALF) && s.getValue(StairBlock.HALF) == Half.BOTTOM) {
    //$$         Direction f = s.getValue(StairBlock.FACING);
    //$$         if (dx == f.getStepX() && dz == f.getStepZ()) return pos.getY() + (isExit ? 1.0 : 0.5);
    //$$         if (dx == -f.getStepX() && dz == -f.getStepZ()) return pos.getY() + (isExit ? 0.5 : 1.0);
    //$$         return Double.NaN;
    //$$     }
    //$$     if (b instanceof SlabBlock && s.hasProperty(SlabBlock.TYPE)) {
    //$$         SlabType t = s.getValue(SlabBlock.TYPE);
    //$$         if (t == SlabType.BOTTOM) return pos.getY() + 0.5;
    //$$         if (t == SlabType.DOUBLE) return pos.getY() + 1.0;
    //$$         return Double.NaN;
    //$$     }
    //$$     if (Block.isShapeFullBlock(s.getCollisionShape(mc.level, pos))) {
    //$$         return pos.getY() + 1.0;
    //$$     }
    //$$     return Double.NaN;
    //$$ }
    //$$
    //$$ private static boolean isPassableRaw(Minecraft mc, BlockPos pos) {
    //$$     BlockState s = mc.level.getBlockState(pos);
    //$$     return s.getFluidState().isEmpty() && s.getCollisionShape(mc.level, pos).isEmpty();
    //$$ }
    //$$
    //$$ private static long packPos(int x, int y, int z) {
    //$$     return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | ((long) y & 0xFFFL);
    //$$ }
    //$$
    //$$ private static BlockPos unpackPos(long k) {
    //$$     int x = (int) (k >> 38);
    //$$     int y = (int) (k << 52 >> 52);
    //$$     int z = (int) (k << 26 >> 38);
    //$$     return new BlockPos(x, y, z);
    //$$ }
    //$$
    //$$ private static void log(List<String> lines, String msg) {
    //$$     lines.add(msg);
    //$$     Debug.logHarness(msg);
    //$$ }
    //#endif
}

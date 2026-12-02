package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.compose.CompositionRun;
//$$ import adris.altoclef.compose.DemoGeneralizer;
//$$ import adris.altoclef.compose.DemoLoopSpec;
//$$ import adris.altoclef.compose.DemoRoutine;
//$$ import adris.altoclef.compose.DemoRoutineTask;
//$$ import adris.altoclef.compose.DemoService;
//$$ import adris.altoclef.compose.DemoStep;
//$$ import adris.altoclef.headless.BotClientBridge;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.core.Direction;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Container;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.InteractionHand;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.inventory.ChestMenu;
//$$ import net.minecraft.world.inventory.ContainerInput;
//$$ import net.minecraft.world.inventory.CraftingMenu;
//$$ import net.minecraft.world.item.Item;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.level.block.BarrelBlock;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.ChestBlock;
//$$ import net.minecraft.world.level.block.entity.BlockEntity;
//$$ import net.minecraft.world.phys.AABB;
//$$ import net.minecraft.world.phys.BlockHitResult;
//$$ import net.minecraft.world.phys.Vec3;
//$$
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//#endif

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for teach-by-demonstration Wave 2:
 * "Watch me take wheat from the silo, craft bread at the table, and put the loaves in the serving barrel
 * — repeat until the silo is empty (or target count is reached). Generalize from two demonstrations if
 * needed, and run it at my other bakery."
 */
public final class TeachByDemoV2Fixture {

    private static volatile Thread running;

    private TeachByDemoV2Fixture() {
    }

    public static String start(AltoClef mod) {
        return start(mod, Boolean.getBoolean("tenorclef.teachFixture.exit"));
    }

    public static String start(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        Debug.logWarning("TEACH_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "TEACH_V2_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "TEACH_V2_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "TEACH_V2_FIXTURE requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runAll(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("TEACH_V2_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         if (exitOnFinish || Boolean.getBoolean("tenorclef.teachFixture.exit")) {
        //$$             Debug.logHarness("TEACH_V2_FIXTURE exiting client as requested");
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "TeachByDemoV2Fixture");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "TEACH_V2_FIXTURE started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private record SlotSpec(int slot, Item item, int count) {}
    //$$
    //$$ private record BakeryLayout(String name,
    //$$                             String routineName,
    //$$                             int expectedIterations,
    //$$                             int expectedLoavesAdded,
    //$$                             int expectedWheatConsumed,
    //$$                             BlockPos siloPos, boolean siloIsBarrel, Direction siloFacing,
    //$$                             BlockPos tablePos,
    //$$                             BlockPos barrelPos, boolean barrelIsBarrel, Direction barrelFacing,
    //$$                             double playerX, double playerZ,
    //$$                             List<SlotSpec> siloSlots,
    //$$                             List<SlotSpec> barrelSlots,
    //$$                             List<SlotSpec> playerSlots) {}
    //$$
    //$$ private record CaseReport(String name, boolean passed, String detail) {}
    //$$
    //$$ private static final int ARENA_X = 0;
    //$$ private static final int ARENA_Y = 140;
    //$$ private static final int ARENA_Z = 104;
    //$$ private static final BlockPos BAKERY_A_SILO = new BlockPos(ARENA_X - 4, ARENA_Y, ARENA_Z - 4);
    //$$ private static final BlockPos BAKERY_A_TABLE = new BlockPos(ARENA_X, ARENA_Y, ARENA_Z - 4);
    //$$ private static final BlockPos BAKERY_A_BARREL = new BlockPos(ARENA_X + 4, ARENA_Y, ARENA_Z - 4);
    //$$
    //$$ private static void runAll(Minecraft mc, AltoClef mod) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     if (server == null) {
    //$$         Debug.logHarness("TEACH_V2_FIXTURE no integrated server");
    //$$         return;
    //$$     }
    //$$
    //$$     buildPlatform(server);
    //$$     Thread.sleep(600L);
    //$$
    //$$     List<CaseReport> reports = new ArrayList<>();
    //$$
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         DemoService.INSTANCE.bindings().clear();
    //$$         for (String name : List.of("bakery_empty", "bakery_target6", "multi_ex_should_fail", "multi_ex_resolved")) {
    //$$             try {
    //$$                 DemoService.INSTANCE.store().delete(name);
    //$$             } catch (Exception ignored) {}
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     // =========================================================================
    //$$     // PART 1: Teach withdraw -> craft -> deposit routine at Bakery A + save bounded loop routines
    //$$     // =========================================================================
    //$$     CaseReport teachReport = runBakeryADemonstration(mc, server, mod);
    //$$     reports.add(teachReport);
    //$$     Debug.logHarness("TEACH_V2_FIXTURE CASE " + teachReport.name() + " => " + (teachReport.passed() ? "PASS" : "FAIL") + " | " + teachReport.detail());
    //$$
    //$$     // =========================================================================
    //$$     // PART 2: Replay at 5 rearranged Bakery B layouts using ONLY station rebinding
    //$$     // =========================================================================
    //$$     List<BakeryLayout> layouts = buildFiveBakeryBLayouts();
    //$$     int layoutsPassed = 0;
    //$$     int unrelatedTransfers = 0;
    //$$     int falseSuccesses = 0;
    //$$     for (BakeryLayout layout : layouts) {
    //$$         CaseReport r = runBakeryBLayout(mc, server, mod, layout);
    //$$         reports.add(r);
    //$$         if (r.passed()) layoutsPassed++;
    //$$         if (r.detail().contains("UNRELATED_DRIFT")) unrelatedTransfers++;
    //$$         if (r.detail().contains("FALSE_SUCCESS")) falseSuccesses++;
    //$$         Debug.logHarness("TEACH_V2_FIXTURE CASE " + r.name() + " => " + (r.passed() ? "PASS" : "FAIL") + " | " + r.detail());
    //$$     }
    //$$
    //$$     // =========================================================================
    //$$     // PART 3: Edge Case 1 — Multi-example demonstration resolves ambiguous parameter before save
    //$$     // =========================================================================
    //$$     CaseReport multiExReport = runMultiExampleGeneralizationTrial(mc, server, mod);
    //$$     reports.add(multiExReport);
    //$$     Debug.logHarness("TEACH_V2_FIXTURE CASE " + multiExReport.name() + " => " + (multiExReport.passed() ? "PASS" : "FAIL") + " | " + multiExReport.detail());
    //$$
    //$$     // =========================================================================
    //$$     // PART 4a: Edge Case 2a — Missing crafting table mid-loop -> stops cleanly, identifies Step 2
    //$$     // =========================================================================
    //$$     CaseReport missingTableReport = runMissingTableMidLoopTrial(mc, server, mod);
    //$$     reports.add(missingTableReport);
    //$$     if (missingTableReport.detail().contains("FALSE_SUCCESS")) falseSuccesses++;
    //$$     Debug.logHarness("TEACH_V2_FIXTURE CASE " + missingTableReport.name() + " => " + (missingTableReport.passed() ? "PASS" : "FAIL") + " | " + missingTableReport.detail());
    //$$
    //$$     // =========================================================================
    //$$     // PART 4b: Edge Case 2b — Insufficient inputs mid-loop -> stops cleanly, identifies Step 1
    //$$     // =========================================================================
    //$$     CaseReport insufficientInputsReport = runInsufficientInputsMidLoopTrial(mc, server, mod);
    //$$     reports.add(insufficientInputsReport);
    //$$     if (insufficientInputsReport.detail().contains("FALSE_SUCCESS")) falseSuccesses++;
    //$$     Debug.logHarness("TEACH_V2_FIXTURE CASE " + insufficientInputsReport.name() + " => " + (insufficientInputsReport.passed() ? "PASS" : "FAIL") + " | " + insufficientInputsReport.detail());
    //$$
    //$$     int totalPassed = 0;
    //$$     StringBuilder reportText = new StringBuilder();
    //$$     for (CaseReport r : reports) {
    //$$         if (r.passed()) totalPassed++;
    //$$         reportText.append("TEACH_V2_FIXTURE CASE ").append(r.name())
    //$$                 .append(" => ").append(r.passed() ? "PASS" : "FAIL")
    //$$                 .append(" | ").append(r.detail()).append('\n');
    //$$     }
    //$$     String summary = "TEACH_V2_FIXTURE SUMMARY passed=" + totalPassed + "/" + reports.size()
    //$$             + " bakeryBLayouts=" + layoutsPassed + "/5"
    //$$             + " unrelatedTransfers=" + unrelatedTransfers
    //$$             + " falseSuccesses=" + falseSuccesses;
    //$$     Debug.logHarness(summary);
    //$$     reportText.append(summary).append('\n');
    //$$
    //$$     Path outPath = mc.gameDirectory.toPath().resolve("teach-by-demo-v2-fixture-report.txt");
    //$$     Files.writeString(outPath, reportText.toString());
    //$$     Debug.logHarness("TEACH_V2_FIXTURE wrote report: " + outPath.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static CaseReport runBakeryADemonstration(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     clearArena(server);
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         placeContainer(level, BAKERY_A_SILO, false, Direction.SOUTH);
    //$$         level.setBlockAndUpdate(BAKERY_A_TABLE, Blocks.CRAFTING_TABLE.defaultBlockState());
    //$$         placeContainer(level, BAKERY_A_BARREL, true, Direction.SOUTH);
    //$$         fillContainer(level, BAKERY_A_SILO, List.of(
    //$$                 new SlotSpec(4, Items.WHEAT, 12),
    //$$                 new SlotSpec(12, Items.APPLE, 5)));
    //$$         fillContainer(level, BAKERY_A_BARREL, List.of(
    //$$                 new SlotSpec(8, Items.OAK_PLANKS, 4)));
    //$$         resetPlayer(server, BAKERY_A_SILO.getX() + 0.5, BAKERY_A_SILO.getZ() + 2.0,
    //$$                 List.of(new SlotSpec(0, Items.IRON_INGOT, 3)));
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach start");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(150L);
    //$$
    //$$     // Step 1: Open Bakery A silo chest and take 3 wheat by splitting stack of 12.
    //$$     String err1 = demoWithdrawThreeWheat(mc, BAKERY_A_SILO, Direction.SOUTH, 4);
    //$$     if (err1 != null) return new CaseReport("bakery_a_teach_loop_and_save", false, err1);
    //$$
    //$$     // Step 2: Move beside Bakery A crafting table, open via ordinary right-click, craft 1 bread, close.
    //$$     teleportPlayer(server, BAKERY_A_TABLE.getX() + 0.5, BAKERY_A_TABLE.getZ() + 2.0);
    //$$     String err2 = demoCraftOneBread(mc, BAKERY_A_TABLE, Direction.SOUTH);
    //$$     if (err2 != null) return new CaseReport("bakery_a_teach_loop_and_save", false, err2);
    //$$
    //$$     // Step 3: Move beside Bakery A serving barrel, open via ordinary right-click, deposit 1 bread, close.
    //$$     teleportPlayer(server, BAKERY_A_BARREL.getX() + 0.5, BAKERY_A_BARREL.getZ() + 2.0);
    //$$     String err3 = demoDepositBread(mc, BAKERY_A_BARREL, Direction.SOUTH);
    //$$     if (err3 != null) return new CaseReport("bakery_a_teach_loop_and_save", false, err3);
    //$$
    //$$     // Stop recording, name station roles, configure bounded loop conditions, save both loop variants.
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach stop");
    //$$         AltoClef.getCommandExecutor().execute("@teach edit 1 station silo");
    //$$         AltoClef.getCommandExecutor().execute("@teach edit 2 station table");
    //$$         AltoClef.getCommandExecutor().execute("@teach edit 3 station \"serving barrel\"");
    //$$         AltoClef.getCommandExecutor().execute("@teach loop until silo empty max 12");
    //$$         AltoClef.getCommandExecutor().execute("@teach save bakery_empty");
    //$$         AltoClef.getCommandExecutor().execute("@teach loop until target 6 bread at \"serving barrel\" max 12");
    //$$         AltoClef.getCommandExecutor().execute("@teach save bakery_target6");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(200L);
    //$$
    //$$     boolean savedEmpty = DemoService.INSTANCE.store().exists("bakery_empty");
    //$$     boolean savedTarget = DemoService.INSTANCE.store().exists("bakery_target6");
    //$$     DemoRoutine rEmpty = savedEmpty ? DemoService.INSTANCE.store().load("bakery_empty") : null;
    //$$     DemoRoutine rTarget = savedTarget ? DemoService.INSTANCE.store().load("bakery_target6") : null;
    //$$
    //$$     boolean ok = savedEmpty && savedTarget
    //$$             && rEmpty.steps().size() == 3 && !rEmpty.hasUnresolvedSteps()
    //$$             && rEmpty.steps().get(0).action() == DemoStep.Action.WITHDRAW
    //$$             && rEmpty.steps().get(0).itemId().equals("wheat") && rEmpty.steps().get(0).count() == 3
    //$$             && rEmpty.steps().get(1).action() == DemoStep.Action.CRAFT
    //$$             && rEmpty.steps().get(1).itemId().equals("bread") && rEmpty.steps().get(1).count() == 1
    //$$             && rEmpty.steps().get(1).inputs().equals(java.util.Map.of("wheat", 3))
    //$$             && rEmpty.steps().get(2).action() == DemoStep.Action.DEPOSIT
    //$$             && rEmpty.steps().get(2).itemId().equals("bread") && rEmpty.steps().get(2).count() == 1
    //$$             && rEmpty.loopSpec().mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY
    //$$             && rEmpty.loopSpec().maxIterations() == 12
    //$$             && rTarget.loopSpec().mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT
    //$$             && rTarget.loopSpec().targetCount() == 6;
    //$$     return new CaseReport("bakery_a_teach_loop_and_save", ok,
    //$$             "savedEmpty=" + savedEmpty + " savedTarget=" + savedTarget
    //$$                     + " summary=" + (rEmpty == null ? "null" : rEmpty.formatSummary().replace('\n', ' ')));
    //$$ }
    //$$
    //$$ private static CaseReport runBakeryBLayout(Minecraft mc, MinecraftServer server, AltoClef mod, BakeryLayout layout) throws Exception {
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$     clearArena(server);
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         placeContainer(level, layout.siloPos(), layout.siloIsBarrel(), layout.siloFacing());
    //$$         level.setBlockAndUpdate(layout.tablePos(), Blocks.CRAFTING_TABLE.defaultBlockState());
    //$$         placeContainer(level, layout.barrelPos(), layout.barrelIsBarrel(), layout.barrelFacing());
    //$$         fillContainer(level, layout.siloPos(), layout.siloSlots());
    //$$         fillContainer(level, layout.barrelPos(), layout.barrelSlots());
    //$$         resetPlayer(server, layout.playerX(), layout.playerZ(), layout.playerSlots());
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     int siloWheatBefore = countInContainer(server, layout.siloPos(), Items.WHEAT);
    //$$     int barrelBreadBefore = countInContainer(server, layout.barrelPos(), Items.BREAD);
    //$$     int playerBreadBefore = countInPlayer(server, Items.BREAD);
    //$$     int siloApplesBefore = countInContainer(server, layout.siloPos(), Items.APPLE);
    //$$     int siloCobbleBefore = countInContainer(server, layout.siloPos(), Items.COBBLESTONE);
    //$$     int barrelPlanksBefore = countInContainer(server, layout.barrelPos(), Items.OAK_PLANKS);
    //$$     int barrelCarrotsBefore = countInContainer(server, layout.barrelPos(), Items.CARROT);
    //$$     int playerIronBefore = countInPlayer(server, Items.IRON_INGOT);
    //$$
    //$$     // Rebind ONLY station names (silo, table, serving barrel) and replay via normal player entry point!
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach bind silo "
    //$$                 + layout.siloPos().getX() + " " + layout.siloPos().getY() + " " + layout.siloPos().getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind table "
    //$$                 + layout.tablePos().getX() + " " + layout.tablePos().getY() + " " + layout.tablePos().getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind \"serving barrel\" "
    //$$                 + layout.barrelPos().getX() + " " + layout.barrelPos().getY() + " " + layout.barrelPos().getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach run " + layout.routineName());
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     CompositionRun run = waitForRunTerminal(150_000L);
    //$$     Thread.sleep(300L);
    //$$     DemoRoutineTask routineTask = DemoService.INSTANCE.lastRoutineTask();
    //$$
    //$$     int siloWheatAfter = countInContainer(server, layout.siloPos(), Items.WHEAT);
    //$$     int barrelBreadAfter = countInContainer(server, layout.barrelPos(), Items.BREAD);
    //$$     int playerBreadAfter = countInPlayer(server, Items.BREAD);
    //$$     int playerWheatAfter = countInPlayer(server, Items.WHEAT);
    //$$     int cursorAfter = countPlayerCursor(server);
    //$$     int completedIters = routineTask == null ? -1 : routineTask.completedIterations();
    //$$
    //$$     boolean unrelatedOk = countInContainer(server, layout.siloPos(), Items.APPLE) == siloApplesBefore
    //$$             && countInContainer(server, layout.siloPos(), Items.COBBLESTONE) == siloCobbleBefore
    //$$             && countInContainer(server, layout.barrelPos(), Items.OAK_PLANKS) == barrelPlanksBefore
    //$$             && countInContainer(server, layout.barrelPos(), Items.CARROT) == barrelCarrotsBefore
    //$$             && countInPlayer(server, Items.IRON_INGOT) == playerIronBefore;
    //$$
    //$$     boolean countsExact = (siloWheatAfter == siloWheatBefore - layout.expectedWheatConsumed())
    //$$             && (barrelBreadAfter == barrelBreadBefore + layout.expectedLoavesAdded())
    //$$             && (playerBreadAfter == playerBreadBefore)
    //$$             && (playerWheatAfter == 0)
    //$$             && (cursorAfter == 0)
    //$$             && (completedIters == layout.expectedIterations());
    //$$     boolean runSucceeded = run != null && run.state() == CompositionRun.State.SUCCEEDED;
    //$$     boolean falseSuccess = runSucceeded && (!countsExact || !unrelatedOk);
    //$$     boolean ok = runSucceeded && countsExact && unrelatedOk;
    //$$
    //$$     String detail = "state=" + (run == null ? "NULL" : run.state())
    //$$             + " iters=" + completedIters + "/" + layout.expectedIterations()
    //$$             + " siloWheat=" + siloWheatBefore + "->" + siloWheatAfter
    //$$             + " barrelBread=" + barrelBreadBefore + "->" + barrelBreadAfter
    //$$             + " playerBread=" + playerBreadBefore + "->" + playerBreadAfter
    //$$             + " playerWheat=" + playerWheatAfter
    //$$             + " cursor=" + cursorAfter
    //$$             + " unrelatedOk=" + unrelatedOk
    //$$             + (unrelatedOk ? "" : " UNRELATED_DRIFT")
    //$$             + (falseSuccess ? " FALSE_SUCCESS" : "")
    //$$             + (run != null && !run.failureText().isEmpty() ? " fail=" + run.failureText() : "");
    //$$     return new CaseReport(layout.name(), ok, detail);
    //$$ }
    //$$
    //$$ private static CaseReport runMultiExampleGeneralizationTrial(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$     clearArena(server);
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         placeContainer(level, BAKERY_A_SILO, false, Direction.SOUTH);
    //$$         level.setBlockAndUpdate(BAKERY_A_TABLE, Blocks.CRAFTING_TABLE.defaultBlockState());
    //$$         placeContainer(level, BAKERY_A_BARREL, true, Direction.SOUTH);
    //$$         fillContainer(level, BAKERY_A_SILO, List.of(
    //$$                 new SlotSpec(0, Items.WHEAT, 3),
    //$$                 new SlotSpec(1, Items.APPLE, 1),
    //$$                 new SlotSpec(2, Items.WHEAT, 3)));
    //$$         fillContainer(level, BAKERY_A_BARREL, List.of());
    //$$         resetPlayer(server, BAKERY_A_SILO.getX() + 0.5, BAKERY_A_SILO.getZ() + 2.0, List.of());
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach bind silo " + BAKERY_A_SILO.getX() + " " + BAKERY_A_SILO.getY() + " " + BAKERY_A_SILO.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind table " + BAKERY_A_TABLE.getX() + " " + BAKERY_A_TABLE.getY() + " " + BAKERY_A_TABLE.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind \"serving barrel\" " + BAKERY_A_BARREL.getX() + " " + BAKERY_A_BARREL.getY() + " " + BAKERY_A_BARREL.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach start");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(150L);
    //$$
    //$$     // Example 1: Ambiguous Step 1 (takes BOTH 3 wheat AND 1 apple from silo), clean Step 2 craft, clean Step 3 deposit.
    //$$     openBlockAsPlayer(mc, BAKERY_A_SILO, Direction.SOUTH);
    //$$     ChestMenu siloMenu1 = waitForChestMenu(mc, 4000L);
    //$$     if (siloMenu1 == null) return new CaseReport("edge1_multi_example_resolves_ambiguity", false, "ex1 silo failed to open");
    //$$     Thread.sleep(450L);
    //$$     clickMenu(mc, siloMenu1.containerId, 0, 0, ContainerInput.QUICK_MOVE); // 3 wheat
    //$$     Thread.sleep(180L);
    //$$     clickMenu(mc, siloMenu1.containerId, 1, 0, ContainerInput.QUICK_MOVE); // 1 apple (accidental extra item!)
    //$$     Thread.sleep(250L);
    //$$     closeScreen(mc);
    //$$
    //$$     teleportPlayer(server, BAKERY_A_TABLE.getX() + 0.5, BAKERY_A_TABLE.getZ() + 2.0);
    //$$     String ex1CraftErr = demoCraftOneBread(mc, BAKERY_A_TABLE, Direction.SOUTH);
    //$$     if (ex1CraftErr != null) return new CaseReport("edge1_multi_example_resolves_ambiguity", false, "ex1 craft: " + ex1CraftErr);
    //$$
    //$$     teleportPlayer(server, BAKERY_A_BARREL.getX() + 0.5, BAKERY_A_BARREL.getZ() + 2.0);
    //$$     String ex1DepErr = demoDepositBread(mc, BAKERY_A_BARREL, Direction.SOUTH);
    //$$     if (ex1DepErr != null) return new CaseReport("edge1_multi_example_resolves_ambiguity", false, "ex1 deposit: " + ex1DepErr);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach stop");
    //$$         AltoClef.getCommandExecutor().execute("@teach save multi_ex_should_fail");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(150L);
    //$$
    //$$     DemoRoutine draftAfterEx1 = DemoService.INSTANCE.recorder().currentDraft();
    //$$     boolean ex1Unresolved = draftAfterEx1.steps().size() == 3
    //$$             && draftAfterEx1.unresolvedIndices().equals(List.of(1))
    //$$             && !DemoService.INSTANCE.store().exists("multi_ex_should_fail");
    //$$
    //$$     // Example 2 via normal player entry point: @teach example -> cleanly withdraw 3 wheat, craft 1 bread, deposit 1 bread -> @teach stop!
    //$$     teleportPlayer(server, BAKERY_A_SILO.getX() + 0.5, BAKERY_A_SILO.getZ() + 2.0);
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach example");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(150L);
    //$$
    //$$     openBlockAsPlayer(mc, BAKERY_A_SILO, Direction.SOUTH);
    //$$     ChestMenu siloMenu2 = waitForChestMenu(mc, 4000L);
    //$$     if (siloMenu2 == null) return new CaseReport("edge1_multi_example_resolves_ambiguity", false, "ex2 silo failed to open");
    //$$     Thread.sleep(450L);
    //$$     clickMenu(mc, siloMenu2.containerId, 2, 0, ContainerInput.QUICK_MOVE); // clean 3 wheat only!
    //$$     Thread.sleep(250L);
    //$$     closeScreen(mc);
    //$$
    //$$     teleportPlayer(server, BAKERY_A_TABLE.getX() + 0.5, BAKERY_A_TABLE.getZ() + 2.0);
    //$$     String ex2CraftErr = demoCraftOneBread(mc, BAKERY_A_TABLE, Direction.SOUTH);
    //$$     if (ex2CraftErr != null) return new CaseReport("edge1_multi_example_resolves_ambiguity", false, "ex2 craft: " + ex2CraftErr);
    //$$
    //$$     teleportPlayer(server, BAKERY_A_BARREL.getX() + 0.5, BAKERY_A_BARREL.getZ() + 2.0);
    //$$     String ex2DepErr = demoDepositBread(mc, BAKERY_A_BARREL, Direction.SOUTH);
    //$$     if (ex2DepErr != null) return new CaseReport("edge1_multi_example_resolves_ambiguity", false, "ex2 deposit: " + ex2DepErr);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach stop");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(150L);
    //$$
    //$$     DemoRoutine mergedBeforeSave = DemoService.INSTANCE.recorder().currentDraft();
    //$$     DemoGeneralizer.MergeResult mergeRes = DemoService.INSTANCE.recorder().lastMergeResult().orElse(null);
    //$$     boolean resolvedBeforeSave = mergeRes != null
    //$$             && mergeRes.resolvedAmbiguities() == 1
    //$$             && mergeRes.remainingAmbiguities() == 0
    //$$             && !mergedBeforeSave.hasUnresolvedSteps()
    //$$             && mergedBeforeSave.steps().get(0).action() == DemoStep.Action.WITHDRAW
    //$$             && mergedBeforeSave.steps().get(0).itemId().equals("wheat")
    //$$             && mergedBeforeSave.steps().get(0).count() == 3;
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach save multi_ex_resolved");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(100L);
    //$$     boolean savedAfterResolve = DemoService.INSTANCE.store().exists("multi_ex_resolved");
    //$$
    //$$     boolean ok = ex1Unresolved && resolvedBeforeSave && savedAfterResolve;
    //$$     return new CaseReport("edge1_multi_example_resolves_ambiguity", ok,
    //$$             "ex1Unresolved=" + ex1Unresolved
    //$$                     + " resolvedBeforeSave=" + resolvedBeforeSave
    //$$                     + " savedAfterResolve=" + savedAfterResolve
    //$$                     + " merged=" + mergedBeforeSave.formatSummary().replace('\n', ' '));
    //$$ }
    //$$
    //$$ private static CaseReport runMissingTableMidLoopTrial(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     BlockPos siloPos = new BlockPos(ARENA_X - 5, ARENA_Y, ARENA_Z + 3);
    //$$     BlockPos tablePos = new BlockPos(ARENA_X, ARENA_Y, ARENA_Z + 3);
    //$$     BlockPos barrelPos = new BlockPos(ARENA_X + 5, ARENA_Y, ARENA_Z + 3);
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$     clearArena(server);
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         placeContainer(level, siloPos, false, Direction.NORTH);
    //$$         level.setBlockAndUpdate(tablePos, Blocks.CRAFTING_TABLE.defaultBlockState());
    //$$         placeContainer(level, barrelPos, true, Direction.NORTH);
    //$$         fillContainer(level, siloPos, List.of(
    //$$                 new SlotSpec(0, Items.WHEAT, 9),
    //$$                 new SlotSpec(1, Items.APPLE, 4)));
    //$$         fillContainer(level, barrelPos, List.of(new SlotSpec(0, Items.OAK_PLANKS, 6)));
    //$$         resetPlayer(server, ARENA_X + 0.5, ARENA_Z - 1.5, List.of(new SlotSpec(0, Items.IRON_INGOT, 2)));
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach bind silo " + siloPos.getX() + " " + siloPos.getY() + " " + siloPos.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind table " + tablePos.getX() + " " + tablePos.getY() + " " + tablePos.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind \"serving barrel\" " + barrelPos.getX() + " " + barrelPos.getY() + " " + barrelPos.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach run bakery_empty");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     // Wait for Iteration 1 to finish (1 bread deposited), then break the crafting table mid-loop!
    //$$     boolean tableRemoved = false;
    //$$     long deadline = System.currentTimeMillis() + 60_000L;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         CompositionRun run = DemoService.INSTANCE.lastRun();
    //$$         if (run != null && run.terminal()) break;
    //$$         DemoRoutineTask rt = DemoService.INSTANCE.lastRoutineTask();
    //$$         if (!tableRemoved && rt != null && rt.completedIterations() >= 1) {
    //$$             server.submit(() -> {
    //$$                 server.overworld().setBlockAndUpdate(tablePos, Blocks.AIR.defaultBlockState());
    //$$                 return null;
    //$$             }).get();
    //$$             tableRemoved = true;
    //$$         }
    //$$         Thread.sleep(80L);
    //$$     }
    //$$     CompositionRun run = waitForRunTerminal(30_000L);
    //$$     Thread.sleep(250L);
    //$$     DemoRoutineTask rt = DemoService.INSTANCE.lastRoutineTask();
    //$$
    //$$     String failText = run == null ? "" : run.failureText();
    //$$     int applesAfter = countInContainer(server, siloPos, Items.APPLE);
    //$$     int planksAfter = countInContainer(server, barrelPos, Items.OAK_PLANKS);
    //$$     int cursorAfter = countPlayerCursor(server);
    //$$     boolean failedCleanly = tableRemoved
    //$$             && run != null
    //$$             && run.state() == CompositionRun.State.FAILED
    //$$             && rt != null && rt.failedStepIndex() == 2
    //$$             && failText.contains("Iteration 2")
    //$$             && failText.contains("Step 2")
    //$$             && failText.contains("missing crafting table");
    //$$     boolean falseSuccess = run != null && run.state() == CompositionRun.State.SUCCEEDED;
    //$$     boolean ok = failedCleanly && applesAfter == 4 && planksAfter == 6 && cursorAfter == 0;
    //$$     return new CaseReport("edge2a_missing_crafting_table_mid_loop", ok,
    //$$             "tableRemoved=" + tableRemoved
    //$$                     + " state=" + (run == null ? "NULL" : run.state())
    //$$                     + " failedStep=" + (rt == null ? -1 : rt.failedStepIndex())
    //$$                     + " failText=" + failText
    //$$                     + " apples=" + applesAfter + " planks=" + planksAfter + " cursor=" + cursorAfter
    //$$                     + (falseSuccess ? " FALSE_SUCCESS" : ""));
    //$$ }
    //$$
    //$$ private static CaseReport runInsufficientInputsMidLoopTrial(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     BlockPos siloPos = new BlockPos(ARENA_X - 5, ARENA_Y, ARENA_Z - 3);
    //$$     BlockPos tablePos = new BlockPos(ARENA_X, ARENA_Y, ARENA_Z - 3);
    //$$     BlockPos barrelPos = new BlockPos(ARENA_X + 5, ARENA_Y, ARENA_Z - 3);
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$     clearArena(server);
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         placeContainer(level, siloPos, false, Direction.SOUTH);
    //$$         level.setBlockAndUpdate(tablePos, Blocks.CRAFTING_TABLE.defaultBlockState());
    //$$         placeContainer(level, barrelPos, true, Direction.SOUTH);
    //$$         // bakery_target6 requires 6 loaves (18 wheat), but silo only has 6 wheat (2 loaves)!
    //$$         fillContainer(level, siloPos, List.of(
    //$$                 new SlotSpec(5, Items.WHEAT, 6),
    //$$                 new SlotSpec(6, Items.APPLE, 7)));
    //$$         fillContainer(level, barrelPos, List.of(new SlotSpec(2, Items.OAK_PLANKS, 9)));
    //$$         resetPlayer(server, ARENA_X + 0.5, ARENA_Z + 1.5, List.of(new SlotSpec(0, Items.IRON_INGOT, 3)));
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@teach bind silo " + siloPos.getX() + " " + siloPos.getY() + " " + siloPos.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind table " + tablePos.getX() + " " + tablePos.getY() + " " + tablePos.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach bind \"serving barrel\" " + barrelPos.getX() + " " + barrelPos.getY() + " " + barrelPos.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@teach run bakery_target6");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     CompositionRun run = waitForRunTerminal(90_000L);
    //$$     Thread.sleep(250L);
    //$$     DemoRoutineTask rt = DemoService.INSTANCE.lastRoutineTask();
    //$$
    //$$     String failText = run == null ? "" : run.failureText();
    //$$     int barrelBread = countInContainer(server, barrelPos, Items.BREAD);
    //$$     int applesAfter = countInContainer(server, siloPos, Items.APPLE);
    //$$     int planksAfter = countInContainer(server, barrelPos, Items.OAK_PLANKS);
    //$$     int cursorAfter = countPlayerCursor(server);
    //$$     boolean failedCleanly = run != null
    //$$             && run.state() == CompositionRun.State.FAILED
    //$$             && rt != null && rt.completedIterations() == 2 && rt.failedStepIndex() == 1
    //$$             && failText.contains("Iteration 3")
    //$$             && failText.contains("Step 1")
    //$$             && failText.contains("wheat");
    //$$     boolean falseSuccess = run != null && run.state() == CompositionRun.State.SUCCEEDED;
    //$$     boolean ok = failedCleanly && barrelBread == 2 && applesAfter == 7 && planksAfter == 9 && cursorAfter == 0;
    //$$     return new CaseReport("edge2b_insufficient_inputs_mid_loop", ok,
    //$$             "state=" + (run == null ? "NULL" : run.state())
    //$$                     + " completedIters=" + (rt == null ? -1 : rt.completedIterations())
    //$$                     + " failedStep=" + (rt == null ? -1 : rt.failedStepIndex())
    //$$                     + " barrelBread=" + barrelBread
    //$$                     + " failText=" + failText
    //$$                     + " apples=" + applesAfter + " planks=" + planksAfter + " cursor=" + cursorAfter
    //$$                     + (falseSuccess ? " FALSE_SUCCESS" : ""));
    //$$ }
    //$$
    //$$ private static List<BakeryLayout> buildFiveBakeryBLayouts() {
    //$$     return List.of(
    //$$             new BakeryLayout("bakery_b_01_until_empty_9wheat",
    //$$                     "bakery_empty", 3, 3, 9,
    //$$                     new BlockPos(ARENA_X - 6, ARENA_Y, ARENA_Z - 5), false, Direction.SOUTH,
    //$$                     new BlockPos(ARENA_X, ARENA_Y, ARENA_Z + 5),
    //$$                     new BlockPos(ARENA_X + 6, ARENA_Y, ARENA_Z - 5), true, Direction.SOUTH,
    //$$                     ARENA_X + 0.5, ARENA_Z + 0.5,
    //$$                     List.of(new SlotSpec(20, Items.WHEAT, 9), new SlotSpec(2, Items.APPLE, 6)),
    //$$                     List.of(new SlotSpec(10, Items.OAK_PLANKS, 12)),
    //$$                     List.of(new SlotSpec(0, Items.IRON_INGOT, 5))),
    //$$             new BakeryLayout("bakery_b_02_until_empty_11wheat_leftover2",
    //$$                     "bakery_empty", 3, 3, 9,
    //$$                     new BlockPos(ARENA_X + 6, ARENA_Y, ARENA_Z + 4), true, Direction.NORTH,
    //$$                     new BlockPos(ARENA_X - 5, ARENA_Y, ARENA_Z + 4),
    //$$                     new BlockPos(ARENA_X - 5, ARENA_Y, ARENA_Z - 5), false, Direction.SOUTH,
    //$$                     ARENA_X + 1.5, ARENA_Z - 2.5,
    //$$                     List.of(new SlotSpec(3, Items.WHEAT, 4), new SlotSpec(24, Items.WHEAT, 7), new SlotSpec(12, Items.COBBLESTONE, 18)),
    //$$                     List.of(new SlotSpec(0, Items.CARROT, 9)),
    //$$                     List.of(new SlotSpec(2, Items.IRON_INGOT, 4))),
    //$$             new BakeryLayout("bakery_b_03_target6_from_empty_barrel",
    //$$                     "bakery_target6", 6, 6, 18,
    //$$                     new BlockPos(ARENA_X - 6, ARENA_Y, ARENA_Z + 5), false, Direction.NORTH,
    //$$                     new BlockPos(ARENA_X + 5, ARENA_Y, ARENA_Z),
    //$$                     new BlockPos(ARENA_X - 6, ARENA_Y, ARENA_Z - 5), true, Direction.SOUTH,
    //$$                     ARENA_X + 0.5, ARENA_Z + 0.5,
    //$$                     List.of(new SlotSpec(14, Items.WHEAT, 24), new SlotSpec(0, Items.APPLE, 8)),
    //$$                     List.of(new SlotSpec(22, Items.OAK_PLANKS, 10)),
    //$$                     List.of(new SlotSpec(4, Items.IRON_INGOT, 6))),
    //$$             new BakeryLayout("bakery_b_04_target6_preexisting_barrel2_player1",
    //$$                     "bakery_target6", 4, 4, 12,
    //$$                     new BlockPos(ARENA_X + 5, ARENA_Y, ARENA_Z - 6), true, Direction.SOUTH,
    //$$                     new BlockPos(ARENA_X - 4, ARENA_Y, ARENA_Z),
    //$$                     new BlockPos(ARENA_X + 5, ARENA_Y, ARENA_Z + 6), false, Direction.NORTH,
    //$$                     ARENA_X - 1.5, ARENA_Z - 3.5,
    //$$                     List.of(new SlotSpec(26, Items.WHEAT, 18), new SlotSpec(11, Items.COBBLESTONE, 21)),
    //$$                     List.of(new SlotSpec(5, Items.BREAD, 2), new SlotSpec(18, Items.CARROT, 7)),
    //$$                     List.of(new SlotSpec(1, Items.BREAD, 1), new SlotSpec(5, Items.IRON_INGOT, 3))),
    //$$             new BakeryLayout("bakery_b_05_until_empty_adjacent_stations_12wheat",
    //$$                     "bakery_empty", 4, 4, 12,
    //$$                     new BlockPos(ARENA_X - 1, ARENA_Y, ARENA_Z - 5), false, Direction.SOUTH,
    //$$                     new BlockPos(ARENA_X, ARENA_Y, ARENA_Z - 5),
    //$$                     new BlockPos(ARENA_X + 1, ARENA_Y, ARENA_Z - 5), true, Direction.SOUTH,
    //$$                     ARENA_X + 0.5, ARENA_Z + 4.5,
    //$$                     List.of(new SlotSpec(7, Items.WHEAT, 12), new SlotSpec(19, Items.APPLE, 3)),
    //$$                     List.of(new SlotSpec(15, Items.OAK_PLANKS, 14), new SlotSpec(16, Items.CARROT, 5)),
    //$$                     List.of(new SlotSpec(7, Items.IRON_INGOT, 8)))
    //$$     );
    //$$ }
    //$$
    //$$ private static String demoWithdrawThreeWheat(Minecraft mc, BlockPos pos, Direction face, int wheatSlot) throws Exception {
    //$$     openBlockAsPlayer(mc, pos, face);
    //$$     ChestMenu menu = waitForChestMenu(mc, 4000L);
    //$$     if (menu == null) return "silo screen failed to open";
    //$$     Thread.sleep(450L);
    //$$     // Split 12 wheat -> 6 on cursor, place 3 into player slot 28 (one by one via right-click), return 3 to chest.
    //$$     clickMenu(mc, menu.containerId, wheatSlot, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, 28, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, 28, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, 28, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, wheatSlot, 0, ContainerInput.PICKUP);
    //$$     Thread.sleep(250L);
    //$$     closeScreen(mc);
    //$$     return null;
    //$$ }
    //$$
    //$$ private static String demoCraftOneBread(Minecraft mc, BlockPos tablePos, Direction face) throws Exception {
    //$$     openBlockAsPlayer(mc, tablePos, face);
    //$$     CraftingMenu menu = waitForCraftingMenu(mc, 4000L);
    //$$     if (menu == null) return "crafting table screen failed to open";
    //$$     Thread.sleep(350L);
    //$$     int wheatSlot = findCraftingPlayerSlot(mc, Items.WHEAT);
    //$$     if (wheatSlot < 0) {
    //$$         closeScreen(mc);
    //$$         return "no wheat found in player slots for demo craft";
    //$$     }
    //$$     // Pick up 3 wheat, right-click 1 each into crafting grid slots 1, 2, 3 (top row = bread!), quick-move output slot 0.
    //$$     clickMenu(mc, menu.containerId, wheatSlot, 0, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, 1, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, 2, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(160L);
    //$$     clickMenu(mc, menu.containerId, 3, 1, ContainerInput.PICKUP);
    //$$     Thread.sleep(250L);
    //$$     clickMenu(mc, menu.containerId, 0, 0, ContainerInput.QUICK_MOVE);
    //$$     Thread.sleep(300L);
    //$$     closeScreen(mc);
    //$$     return null;
    //$$ }
    //$$
    //$$ private static String demoDepositBread(Minecraft mc, BlockPos barrelPos, Direction face) throws Exception {
    //$$     openBlockAsPlayer(mc, barrelPos, face);
    //$$     ChestMenu menu = waitForChestMenu(mc, 4000L);
    //$$     if (menu == null) return "serving barrel screen failed to open";
    //$$     Thread.sleep(450L);
    //$$     int breadSlot = findChestWindowSlot(mc, Items.BREAD, false);
    //$$     if (breadSlot < 0) {
    //$$         closeScreen(mc);
    //$$         return "no bread found in player slots for demo deposit";
    //$$     }
    //$$     clickMenu(mc, menu.containerId, breadSlot, 0, ContainerInput.QUICK_MOVE);
    //$$     Thread.sleep(250L);
    //$$     closeScreen(mc);
    //$$     return null;
    //$$ }
    //$$
    //$$ private static void buildPlatform(MinecraftServer server) throws Exception {
    //$$     server.submit(() -> {
    //$$         server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$         ServerLevel level = server.overworld();
    //$$         for (int dx = -10; dx <= 10; dx++) {
    //$$             for (int dz = -10; dz <= 10; dz++) {
    //$$                 level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y - 1, ARENA_Z + dz), Blocks.STONE.defaultBlockState());
    //$$                 for (int dy = 0; dy <= 5; dy++) {
    //$$                     level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y + dy, ARENA_Z + dz), Blocks.AIR.defaultBlockState());
    //$$                 }
    //$$             }
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static void clearArena(MinecraftServer server) throws Exception {
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         AABB box = new AABB(ARENA_X - 14, ARENA_Y - 3, ARENA_Z - 14, ARENA_X + 14, ARENA_Y + 8, ARENA_Z + 14);
    //$$         for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof ItemEntity)) {
    //$$             e.discard();
    //$$         }
    //$$         for (int dx = -9; dx <= 9; dx++) {
    //$$             for (int dz = -9; dz <= 9; dz++) {
    //$$                 BlockPos p = new BlockPos(ARENA_X + dx, ARENA_Y, ARENA_Z + dz);
    //$$                 if (!level.getBlockState(p).isAir()) {
    //$$                     BlockEntity be = level.getBlockEntity(p);
    //$$                     if (be instanceof Container c) c.clearContent();
    //$$                     level.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
    //$$                 }
    //$$             }
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static void placeContainer(ServerLevel level, BlockPos pos, boolean barrel, Direction facing) {
    //$$     if (barrel) {
    //$$         level.setBlockAndUpdate(pos, Blocks.BARREL.defaultBlockState().setValue(BarrelBlock.FACING, facing));
    //$$     } else {
    //$$         level.setBlockAndUpdate(pos, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, facing));
    //$$     }
    //$$ }
    //$$
    //$$ private static void fillContainer(ServerLevel level, BlockPos pos, List<SlotSpec> specs) {
    //$$     BlockEntity be = level.getBlockEntity(pos);
    //$$     if (!(be instanceof Container c)) {
    //$$         throw new IllegalStateException("Expected Container at " + pos);
    //$$     }
    //$$     c.clearContent();
    //$$     for (SlotSpec s : specs) {
    //$$         if (s.slot() >= 0 && s.slot() < c.getContainerSize() && s.count() > 0) {
    //$$             c.setItem(s.slot(), new ItemStack(s.item(), s.count()));
    //$$         }
    //$$     }
    //$$     c.setChanged();
    //$$ }
    //$$
    //$$ private static void resetPlayer(MinecraftServer server, double x, double z, List<SlotSpec> invSpecs) {
    //$$     ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$     sp.closeContainer();
    //$$     sp.getInventory().clearContent();
    //$$     sp.containerMenu.setCarried(ItemStack.EMPTY);
    //$$     for (SlotSpec s : invSpecs) {
    //$$         if (s.slot() >= 0 && s.slot() < 36 && s.count() > 0) {
    //$$             sp.getInventory().setItem(s.slot(), new ItemStack(s.item(), s.count()));
    //$$         }
    //$$     }
    //$$     sp.setHealth(sp.getMaxHealth());
    //$$     sp.getFoodData().setFoodLevel(20);
    //$$     sp.teleportTo(x, ARENA_Y, z);
    //$$     sp.inventoryMenu.broadcastChanges();
    //$$ }
    //$$
    //$$ private static void teleportPlayer(MinecraftServer server, double x, double z) throws Exception {
    //$$     server.submit(() -> {
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         sp.teleportTo(x, ARENA_Y, z);
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(300L);
    //$$ }
    //$$
    //$$ private static void openBlockAsPlayer(Minecraft mc, BlockPos pos, Direction face) throws Exception {
    //$$     mc.submit(() -> {
    //$$         BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos), face, pos, false);
    //$$         BotClientBridge.interactBlock(InteractionHand.MAIN_HAND, hit);
    //$$         return null;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static void closeScreen(Minecraft mc) throws Exception {
    //$$     mc.submit(() -> {
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(350L);
    //$$ }
    //$$
    //$$ private static ChestMenu waitForChestMenu(Minecraft mc, long timeoutMs) throws Exception {
    //$$     long deadline = System.currentTimeMillis() + timeoutMs;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         ChestMenu menu = mc.submit(() ->
    //$$                 mc.player != null && mc.player.containerMenu instanceof ChestMenu cm ? cm : null).get();
    //$$         if (menu != null) return menu;
    //$$         Thread.sleep(50L);
    //$$     }
    //$$     return null;
    //$$ }
    //$$
    //$$ private static CraftingMenu waitForCraftingMenu(Minecraft mc, long timeoutMs) throws Exception {
    //$$     long deadline = System.currentTimeMillis() + timeoutMs;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         CraftingMenu menu = mc.submit(() ->
    //$$                 mc.player != null && mc.player.containerMenu instanceof CraftingMenu cm ? cm : null).get();
    //$$         if (menu != null) return menu;
    //$$         Thread.sleep(50L);
    //$$     }
    //$$     return null;
    //$$ }
    //$$
    //$$ private static void clickMenu(Minecraft mc, int syncId, int slot, int button, ContainerInput input) throws Exception {
    //$$     mc.submit(() -> {
    //$$         if (mc.player != null) {
    //$$             BotClientBridge.clickSlot(syncId, slot, button, input, mc.player);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static int findChestWindowSlot(Minecraft mc, Item item, boolean inContainer) throws Exception {
    //$$     return mc.submit(() -> {
    //$$         if (mc.player == null || !(mc.player.containerMenu instanceof ChestMenu cm)) return -1;
    //$$         int containerSlots = Math.max(0, cm.slots.size() - 36);
    //$$         int start = inContainer ? 0 : containerSlots;
    //$$         int end = inContainer ? containerSlots : cm.slots.size();
    //$$         for (int i = start; i < end; i++) {
    //$$             ItemStack st = cm.slots.get(i).getItem();
    //$$             if (!st.isEmpty() && st.is(item)) return i;
    //$$         }
    //$$         return -1;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static int findCraftingPlayerSlot(Minecraft mc, Item item) throws Exception {
    //$$     return mc.submit(() -> {
    //$$         if (mc.player == null || !(mc.player.containerMenu instanceof CraftingMenu cm)) return -1;
    //$$         for (int i = 10; i < cm.slots.size(); i++) {
    //$$             ItemStack st = cm.slots.get(i).getItem();
    //$$             if (!st.isEmpty() && st.is(item)) return i;
    //$$         }
    //$$         return -1;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static CompositionRun waitForRunTerminal(long timeoutMs) throws Exception {
    //$$     long deadline = System.currentTimeMillis() + timeoutMs;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         CompositionRun run = DemoService.INSTANCE.lastRun();
    //$$         if (run != null && run.terminal()) {
    //$$             return run;
    //$$         }
    //$$         Thread.sleep(60L);
    //$$     }
    //$$     return DemoService.INSTANCE.lastRun();
    //$$ }
    //$$
    //$$ private static int countInContainer(MinecraftServer server, BlockPos pos, Item item) throws Exception {
    //$$     return server.submit(() -> {
    //$$         BlockEntity be = server.overworld().getBlockEntity(pos);
    //$$         if (!(be instanceof Container c)) return -1;
    //$$         int total = 0;
    //$$         for (int i = 0; i < c.getContainerSize(); i++) {
    //$$             ItemStack st = c.getItem(i);
    //$$             if (!st.isEmpty() && st.is(item)) total += st.getCount();
    //$$         }
    //$$         return total;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static int countInPlayer(MinecraftServer server, Item item) throws Exception {
    //$$     return server.submit(() -> {
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         int total = 0;
    //$$         for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
    //$$             ItemStack st = sp.getInventory().getItem(i);
    //$$             if (!st.isEmpty() && st.is(item)) total += st.getCount();
    //$$         }
    //$$         return total;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static int countPlayerCursor(MinecraftServer server) throws Exception {
    //$$     return server.submit(() -> {
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         ItemStack c = sp.containerMenu.getCarried();
    //$$         return c.isEmpty() ? 0 : c.getCount();
    //$$     }).get();
    //$$ }
    //#endif
}

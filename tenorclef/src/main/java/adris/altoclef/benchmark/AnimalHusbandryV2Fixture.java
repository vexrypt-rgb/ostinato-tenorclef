package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.tasks.husbandry.HusbandryOutcome;
//$$ import adris.altoclef.tasks.husbandry.PenHusbandrySession;
//$$ import adris.altoclef.tasks.husbandry.PenHusbandryTask;
//$$ import adris.altoclef.tasks.husbandry.RanchRoleService;
//$$ import adris.altoclef.tasks.husbandry.RanchScheduler;
//$$ import adris.altoclef.tasksystem.Task;
//$$ import adris.altoclef.tasksystem.TaskResult;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.network.chat.Component;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.EntitySpawnReason;
//$$ import net.minecraft.world.entity.EntityTypes;
//$$ import net.minecraft.world.entity.animal.cow.Cow;
//$$ import net.minecraft.world.entity.animal.sheep.Sheep;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.FenceGateBlock;
//$$ import net.minecraft.world.phys.AABB;
//$$
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//$$ import java.util.concurrent.atomic.AtomicReference;
//#endif

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for Animal Husbandry v2 (Wave 2):
 * "Lead two sheep into this empty pen, maintain our cow and sheep pens at 6 adults each,
 * cull excess adults down to the cap, and run it as a recurring ranch role."
 * <p>
 * Exercises the bot exclusively through normal player entry points ({@code @ranch}, {@code @breed},
 * and Ostinato's {@code #role rancher}) with independent server-side verification across:
 * <ol>
 *     <li>Failure case A: missing leads -> reports {@code LEAD_SHORTAGE} without false completion.</li>
 *     <li>Failure case B: missing feed -> reports {@code FEED_SHORTAGE} without false completion.</li>
 *     <li>Failure case C: unloaded distant pen -> freezes culling cleanly without false completion or harm.</li>
 *     <li>Pass cases 1+2+3 (combined two-pen Wave 2 fixture):
 *         empty sheep pen + 2 outside sheep, overpopulated cow pen (8 adults: 7 unmarked + 1 named "Bessie" + 1 calf) ->
 *         leads 2 sheep into sheep pen with zero escapes and closed gate,
 *         culls exactly 2 unmarked adult cows down to cap 6 without touching calf or named cow,
 *         and cycles cleanly as a recurring Ostinato/TenorClef ranch role without overshoot or busy-looping.</li>
 * </ol>
 */
public final class AnimalHusbandryV2Fixture {

    private static volatile Thread running;

    private AnimalHusbandryV2Fixture() {
    }

    public static String start(AltoClef mod) {
        return start(mod, Boolean.getBoolean("tenorclef.husbandryV2Fixture.exit"));
    }

    public static String start(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        Debug.logWarning("HUSBANDRY_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "HUSBANDRY_V2_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "HUSBANDRY_V2_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "HUSBANDRY_V2_FIXTURE requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runAll(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("HUSBANDRY_V2_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         if (exitOnFinish || Boolean.getBoolean("tenorclef.husbandryV2Fixture.exit")) {
        //$$             Debug.logHarness("HUSBANDRY_V2_FIXTURE exiting client as requested");
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "AnimalHusbandryV2Fixture");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "HUSBANDRY_V2_FIXTURE started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private record ScenarioReport(String name, boolean passed, String detail) {
    //$$ }
    //$$
    //$$ private record RanchAudit(int sheepContainedAdults,
    //$$                           int sheepContainedLambs,
    //$$                           int sheepOutside,
    //$$                           boolean sheepGateClosed,
    //$$                           int cowContainedAdults,
    //$$                           int cowContainedCalves,
    //$$                           boolean namedCowAlive,
    //$$                           float namedCowHealth,
    //$$                           int cowOutside,
    //$$                           boolean cowGateClosed,
    //$$                           int cowDropCount,
    //$$                           int playerWheatRemaining,
    //$$                           int playerLeadsRemaining) {
    //$$ }
    //$$
    //$$ private static final int ARENA_X = 64;
    //$$ private static final int ARENA_Y = 140;
    //$$ private static final int ARENA_Z = 64;
    //$$
    //$$ // Sheep pen: 5x5 interior [ARENA_X-8 .. ARENA_X-4] x [ARENA_Z-2 .. ARENA_Z+2]
    //$$ private static final int SHEEP_CENTER_X = ARENA_X - 6;
    //$$ private static final int SHEEP_MIN_X = SHEEP_CENTER_X - 2;
    //$$ private static final int SHEEP_MAX_X = SHEEP_CENTER_X + 2;
    //$$ private static final int PEN_MIN_Z = ARENA_Z - 2;
    //$$ private static final int PEN_MAX_Z = ARENA_Z + 2;
    //$$ private static final BlockPos SHEEP_GATE = new BlockPos(SHEEP_CENTER_X, ARENA_Y, PEN_MAX_Z + 1);
    //$$
    //$$ // Cow pen: 5x5 interior [ARENA_X+4 .. ARENA_X+8] x [ARENA_Z-2 .. ARENA_Z+2]
    //$$ private static final int COW_CENTER_X = ARENA_X + 6;
    //$$ private static final int COW_MIN_X = COW_CENTER_X - 2;
    //$$ private static final int COW_MAX_X = COW_CENTER_X + 2;
    //$$ private static final BlockPos COW_GATE = new BlockPos(COW_CENTER_X, ARENA_Y, PEN_MAX_Z + 1);
    //$$
    //$$ private static final String NAMED_COW = "Bessie";
    //$$
    //$$ private static void runAll(Minecraft mc, AltoClef mod) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     if (server == null) {
    //$$         Debug.logHarness("HUSBANDRY_V2_FIXTURE no integrated server");
    //$$         return;
    //$$     }
    //$$
    //$$     buildTwoPenArena(server);
    //$$     Thread.sleep(600L);
    //$$
    //$$     List<ScenarioReport> reports = new ArrayList<>();
    //$$     reports.add(runMissingLeadsFailure(mc, server, mod));
    //$$     reports.add(runMissingFeedFailure(mc, server, mod));
    //$$     reports.add(runUnloadedPenFreezeFailure(mc, server, mod));
    //$$     reports.add(runWave2RanchRolePassFixture(mc, server, mod));
    //$$
    //$$     int passed = 0;
    //$$     StringBuilder reportText = new StringBuilder();
    //$$     for (ScenarioReport r : reports) {
    //$$         if (r.passed()) passed++;
    //$$         String line = "HUSBANDRY_V2_FIXTURE CASE " + r.name() + " => " + (r.passed() ? "PASS" : "FAIL") + " | " + r.detail();
    //$$         Debug.logHarness(line);
    //$$         reportText.append(line).append('\n');
    //$$     }
    //$$     String summary = "HUSBANDRY_V2_FIXTURE SUMMARY passed=" + passed + "/" + reports.size();
    //$$     Debug.logHarness(summary);
    //$$     reportText.append(summary).append('\n');
    //$$
    //$$     Path outPath = mc.gameDirectory.toPath().resolve("animal-husbandry-v2-fixture-report.txt");
    //$$     Files.writeString(outPath, reportText.toString());
    //$$     Debug.logHarness("HUSBANDRY_V2_FIXTURE wrote report: " + outPath.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static void buildTwoPenArena(MinecraftServer server) throws Exception {
    //$$     server.submit(() -> {
    //$$         server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$         ServerLevel level = server.overworld();
    //$$         for (int dx = -16; dx <= 16; dx++) {
    //$$             for (int dz = -10; dz <= 14; dz++) {
    //$$                 level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y - 1, ARENA_Z + dz), Blocks.GRASS_BLOCK.defaultBlockState());
    //$$                 for (int dy = 0; dy <= 5; dy++) {
    //$$                     level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y + dy, ARENA_Z + dz), Blocks.AIR.defaultBlockState());
    //$$                 }
    //$$             }
    //$$         }
    //$$         buildFencedPen(level, SHEEP_MIN_X, SHEEP_MAX_X, PEN_MIN_Z, PEN_MAX_Z, SHEEP_GATE);
    //$$         buildFencedPen(level, COW_MIN_X, COW_MAX_X, PEN_MIN_Z, PEN_MAX_Z, COW_GATE);
    //$$         return null;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static void buildFencedPen(ServerLevel level, int minX, int maxX, int minZ, int maxZ, BlockPos gatePos) {
    //$$     for (int x = minX - 1; x <= maxX + 1; x++) {
    //$$         level.setBlockAndUpdate(new BlockPos(x, ARENA_Y, minZ - 1), Blocks.OAK_FENCE.defaultBlockState());
    //$$         level.setBlockAndUpdate(new BlockPos(x, ARENA_Y, maxZ + 1), Blocks.OAK_FENCE.defaultBlockState());
    //$$     }
    //$$     for (int z = minZ - 1; z <= maxZ + 1; z++) {
    //$$         level.setBlockAndUpdate(new BlockPos(minX - 1, ARENA_Y, z), Blocks.OAK_FENCE.defaultBlockState());
    //$$         level.setBlockAndUpdate(new BlockPos(maxX + 1, ARENA_Y, z), Blocks.OAK_FENCE.defaultBlockState());
    //$$     }
    //$$     level.setBlockAndUpdate(gatePos, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false));
    //$$ }
    //$$
    //$$ private static void resetArena(Minecraft mc,
    //$$                                MinecraftServer server,
    //$$                                AltoClef mod,
    //$$                                int leads,
    //$$                                int wheat,
    //$$                                boolean giveAxe,
    //$$                                int sheepInside,
    //$$                                int sheepOutside,
    //$$                                boolean spawnOverpopulatedCows) throws Exception {
    //$$     mc.submit(() -> {
    //$$         RanchRoleService.get().clearAll(mod);
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         AABB clearBox = new AABB(ARENA_X - 32, ARENA_Y - 6, ARENA_Z - 32, ARENA_X + 32, ARENA_Y + 12, ARENA_Z + 32);
    //$$         for (Entity e : level.getEntities((Entity) null, clearBox, ent -> ent instanceof Cow || ent instanceof Sheep || ent instanceof ItemEntity)) {
    //$$             e.discard();
    //$$         }
    //$$         level.setBlockAndUpdate(SHEEP_GATE, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false));
    //$$         level.setBlockAndUpdate(COW_GATE, Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false));
    //$$
    //$$         for (int i = 0; i < sheepInside; i++) {
    //$$             spawnSheep(level, SHEEP_CENTER_X - 1.0 + i * 1.5, ARENA_Y, ARENA_Z);
    //$$         }
    //$$         for (int i = 0; i < sheepOutside; i++) {
    //$$             spawnSheep(level, SHEEP_CENTER_X - 1.0 + i * 2.0, ARENA_Y, PEN_MAX_Z + 4.5);
    //$$         }
    //$$         if (spawnOverpopulatedCows) {
    //$$             // Overpopulated cow pen: 8 adults total (7 unmarked + 1 named "Bessie") + 1 calf.
    //$$             double[][] offsets = {
    //$$                     {-1.5, -1.5}, {0.0, -1.5}, {1.5, -1.5},
    //$$                     {-1.5, 0.0}, {1.5, 0.0},
    //$$                     {-1.5, 1.5}, {1.5, 1.5}
    //$$             };
    //$$             for (double[] off : offsets) {
    //$$                 spawnCow(level, COW_CENTER_X + off[0], ARENA_Y, ARENA_Z + off[1], false, null);
    //$$             }
    //$$             spawnCow(level, COW_CENTER_X, ARENA_Y, ARENA_Z, false, NAMED_COW);
    //$$             spawnCow(level, COW_CENTER_X, ARENA_Y, ARENA_Z + 1.2, true, null);
    //$$         }
    //$$
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         sp.closeContainer();
    //$$         sp.getInventory().clearContent();
    //$$         sp.containerMenu.setCarried(ItemStack.EMPTY);
    //$$         int slot = 0;
    //$$         if (leads > 0) sp.getInventory().setItem(slot++, new ItemStack(Items.LEAD, leads));
    //$$         if (wheat > 0) sp.getInventory().setItem(slot++, new ItemStack(Items.WHEAT, wheat));
    //$$         if (giveAxe) sp.getInventory().setItem(slot++, new ItemStack(Items.IRON_AXE, 1));
    //$$         sp.setHealth(sp.getMaxHealth());
    //$$         sp.getFoodData().setFoodLevel(20);
    //$$         sp.teleportTo(ARENA_X + 0.5, ARENA_Y, PEN_MAX_Z + 3.5);
    //$$         sp.inventoryMenu.broadcastChanges();
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     Thread.sleep(700L);
    //$$ }
    //$$
    //$$ private static void spawnSheep(ServerLevel level, double x, double y, double z) {
    //$$     Sheep s = EntityTypes.SHEEP.create(level, EntitySpawnReason.COMMAND);
    //$$     if (s != null) {
    //$$         s.setPos(x, y, z);
    //$$         level.addFreshEntity(s);
    //$$     }
    //$$ }
    //$$
    //$$ private static void spawnCow(ServerLevel level, double x, double y, double z, boolean baby, String customName) {
    //$$     Cow c = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
    //$$     if (c != null) {
    //$$         c.setPos(x, y, z);
    //$$         if (baby) c.setBaby(true);
    //$$         if (customName != null) {
    //$$             c.setCustomName(Component.literal(customName));
    //$$             c.setCustomNameVisible(true);
    //$$         }
    //$$         level.addFreshEntity(c);
    //$$     }
    //$$ }
    //$$
    //$$ private static ScenarioReport runMissingLeadsFailure(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     resetArena(mc, server, mod, 0, 16, false, 0, 2, false);
    //$$     PenHusbandryTask task = execBreedTask(mc, mod,
    //$$             "@breed lead sheep 2 at " + SHEEP_CENTER_X + " " + ARENA_Y + " " + ARENA_Z);
    //$$     long deadline = System.currentTimeMillis() + 25_000L;
    //$$     while (System.currentTimeMillis() < deadline && task != null && !task.isFinished()) {
    //$$         Thread.sleep(200L);
    //$$     }
    //$$     RanchAudit audit = auditServer(server);
    //$$     HusbandryOutcome out = task != null ? task.getOutcome() : null;
    //$$     TaskResult res = task != null ? task.getExplicitResult() : null;
    //$$     boolean ok = res == TaskResult.FAILURE
    //$$             && out != null && out.status() == HusbandryOutcome.Status.LEAD_SHORTAGE
    //$$             && audit.sheepContainedAdults() == 0
    //$$             && audit.sheepGateClosed();
    //$$     return new ScenarioReport("fail_missing_leads", ok,
    //$$             "result=" + res + " outcome=" + out + " audit=" + audit);
    //$$ }
    //$$
    //$$ private static ScenarioReport runMissingFeedFailure(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     resetArena(mc, server, mod, 2, 0, false, 2, 0, false);
    //$$     PenHusbandryTask task = execBreedTask(mc, mod,
    //$$             "@breed sheep 6 at " + SHEEP_CENTER_X + " " + ARENA_Y + " " + ARENA_Z);
    //$$     long deadline = System.currentTimeMillis() + 25_000L;
    //$$     while (System.currentTimeMillis() < deadline && task != null && !task.isFinished()) {
    //$$         Thread.sleep(200L);
    //$$     }
    //$$     RanchAudit audit = auditServer(server);
    //$$     HusbandryOutcome out = task != null ? task.getOutcome() : null;
    //$$     TaskResult res = task != null ? task.getExplicitResult() : null;
    //$$     boolean ok = res == TaskResult.FAILURE
    //$$             && out != null && out.status() == HusbandryOutcome.Status.FEED_SHORTAGE
    //$$             && audit.sheepContainedAdults() == 2
    //$$             && audit.sheepOutside() == 0
    //$$             && audit.sheepGateClosed();
    //$$     return new ScenarioReport("fail_missing_feed", ok,
    //$$             "result=" + res + " outcome=" + out + " audit=" + audit);
    //$$ }
    //$$
    //$$ private static ScenarioReport runUnloadedPenFreezeFailure(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     resetArena(mc, server, mod, 0, 16, true, 0, 0, true);
    //$$     // Point at a distant box (1000 blocks away) whose chunks are guaranteed unloaded.
    //$$     int ux = ARENA_X + 1000;
    //$$     int uz = ARENA_Z + 1000;
    //$$     PenHusbandryTask task = execBreedTask(mc, mod,
    //$$             "@breed cull cows 6 box " + ux + " " + ARENA_Y + " " + uz + " " + (ux + 4) + " " + ARENA_Y + " " + (uz + 4));
    //$$     Thread.sleep(3_000L);
    //$$     PenHusbandrySession.Phase observedPhase = task != null ? task.getSession().phase() : null;
    //$$     HusbandryOutcome outBeforeStop = task != null ? task.getOutcome() : null;
    //$$     mc.submit(() -> {
    //$$         if (task != null) task.requestCancel();
    //$$         mod.cancelUserTask();
    //$$         return null;
    //$$     }).get();
    //$$     RanchAudit audit = auditServer(server);
    //$$     boolean ok = observedPhase == PenHusbandrySession.Phase.FROZEN_UNCERTAIN
    //$$             && outBeforeStop != null && !outBeforeStop.isSuccess()
    //$$             && outBeforeStop.cullsCompleted() == 0
    //$$             && audit.cowContainedAdults() == 8
    //$$             && audit.namedCowAlive();
    //$$     return new ScenarioReport("fail_unloaded_pen_freeze", ok,
    //$$             "phase=" + observedPhase + " outcome=" + outBeforeStop + " audit=" + audit);
    //$$ }
    //$$
    //$$ private static ScenarioReport runWave2RanchRolePassFixture(Minecraft mc, MinecraftServer server, AltoClef mod) throws Exception {
    //$$     resetArena(mc, server, mod, 2, 24, true, 0, 2, true);
    //$$
    //$$     // Exercise through the normal player @ranch entry points (backed by Ostinato #role rancher!).
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@ranch clear");
    //$$         AltoClef.getCommandExecutor().execute("@ranch add sheep 6 lead 2 at "
    //$$                 + SHEEP_CENTER_X + " " + ARENA_Y + " " + ARENA_Z);
    //$$         AltoClef.getCommandExecutor().execute("@ranch add cows 6 at "
    //$$                 + COW_CENTER_X + " " + ARENA_Y + " " + ARENA_Z);
    //$$         AltoClef.getCommandExecutor().execute("@ranch start interval 10");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     RanchRoleService service = RanchRoleService.get();
    //$$     long deadline = System.currentTimeMillis() + 4L * 60L * 1000L;
    //$$     long nextLog = System.currentTimeMillis() + 10_000L;
    //$$     boolean sawWaitBetweenCycles = false;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         RanchScheduler.MetricsSnapshot m = service.scheduler().metrics();
    //$$         if (m.cyclesCompleted() >= 1 && !service.isVisitActive()) {
    //$$             sawWaitBetweenCycles = true;
    //$$         }
    //$$         if (m.cyclesCompleted() >= 2 && !service.isVisitActive()) {
    //$$             break;
    //$$         }
    //$$         if (System.currentTimeMillis() >= nextLog) {
    //$$             Debug.logHarness("HUSBANDRY_V2_FIXTURE progress: " + service.describe());
    //$$             nextLog = System.currentTimeMillis() + 10_000L;
    //$$         }
    //$$         Thread.sleep(500L);
    //$$     }
    //$$
    //$$     // Capture role status and metrics before stopping.
    //$$     RanchScheduler.MetricsSnapshot finalMetrics = service.scheduler().metrics();
    //$$     String finalDescribe = service.describe();
    //$$     RanchAudit audit = auditServer(server);
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@ranch stop");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     boolean passLeadSheep = audit.sheepContainedAdults() >= 2
    //$$             && audit.sheepOutside() == 0
    //$$             && audit.sheepGateClosed()
    //$$             && finalMetrics.animalsTransported() >= 2;
    //$$     boolean passCullCows = audit.cowContainedAdults() == 6
    //$$             && audit.cowContainedCalves() == 1
    //$$             && audit.namedCowAlive()
    //$$             && audit.namedCowHealth() >= 9.9f
    //$$             && audit.cowOutside() == 0
    //$$             && audit.cowGateClosed()
    //$$             && finalMetrics.cullsCompleted() == 2
    //$$             && (finalMetrics.dropsVerified() >= 1 || audit.cowDropCount() >= 1);
    //$$     boolean passRecurringRole = finalMetrics.cyclesCompleted() >= 2
    //$$             && finalMetrics.visitsCompleted() >= 4
    //$$             && sawWaitBetweenCycles;
    //$$
    //$$     boolean ok = passLeadSheep && passCullCows && passRecurringRole;
    //$$     return new ScenarioReport("pass_wave2_lead_cull_and_ranch_role", ok,
    //$$             "leadOk=" + passLeadSheep
    //$$                     + " cullOk=" + passCullCows
    //$$                     + " roleOk=" + passRecurringRole
    //$$                     + " sawWait=" + sawWaitBetweenCycles
    //$$                     + " metrics=[" + finalMetrics.summary() + "]"
    //$$                     + " describe=[" + finalDescribe + "]"
    //$$                     + " audit=" + audit);
    //$$ }
    //$$
    //$$ private static PenHusbandryTask execBreedTask(Minecraft mc, AltoClef mod, String cmd) throws Exception {
    //$$     AtomicReference<PenHusbandryTask> ref = new AtomicReference<>();
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute(cmd);
    //$$         Task current = mod.getUserTaskChain().getCurrentTask();
    //$$         if (current instanceof PenHusbandryTask pht) {
    //$$             ref.set(pht);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     return ref.get();
    //$$ }
    //$$
    //$$ private static RanchAudit auditServer(MinecraftServer server) throws Exception {
    //$$     return server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         AABB scanBox = new AABB(ARENA_X - 32, ARENA_Y - 6, ARENA_Z - 32, ARENA_X + 32, ARENA_Y + 12, ARENA_Z + 32);
    //$$
    //$$         int sheepInAdults = 0, sheepInLambs = 0, sheepOut = 0;
    //$$         for (Entity e : level.getEntities((Entity) null, scanBox, ent -> ent instanceof Sheep && ent.isAlive())) {
    //$$             Sheep s = (Sheep) e;
    //$$             boolean inside = s.getX() >= SHEEP_MIN_X - 0.35 && s.getX() < SHEEP_MAX_X + 1.35
    //$$                     && s.getZ() >= PEN_MIN_Z - 0.35 && s.getZ() < PEN_MAX_Z + 1.35
    //$$                     && s.getY() >= ARENA_Y - 0.5 && s.getY() <= ARENA_Y + 2.5;
    //$$             if (inside) {
    //$$                 if (s.isBaby()) sheepInLambs++;
    //$$                 else sheepInAdults++;
    //$$             } else {
    //$$                 sheepOut++;
    //$$             }
    //$$         }
    //$$
    //$$         int cowInAdults = 0, cowInCalves = 0, cowOut = 0;
    //$$         boolean namedAlive = false;
    //$$         float namedHp = 0f;
    //$$         for (Entity e : level.getEntities((Entity) null, scanBox, ent -> ent instanceof Cow && ent.isAlive())) {
    //$$             Cow c = (Cow) e;
    //$$             boolean inside = c.getX() >= COW_MIN_X - 0.35 && c.getX() < COW_MAX_X + 1.35
    //$$                     && c.getZ() >= PEN_MIN_Z - 0.35 && c.getZ() < PEN_MAX_Z + 1.35
    //$$                     && c.getY() >= ARENA_Y - 0.5 && c.getY() <= ARENA_Y + 2.5;
    //$$             if (inside) {
    //$$                 if (c.isBaby()) cowInCalves++;
    //$$                 else cowInAdults++;
    //$$                 if (c.hasCustomName() && NAMED_COW.equals(c.getCustomName().getString())) {
    //$$                     namedAlive = true;
    //$$                     namedHp = c.getHealth();
    //$$                 }
    //$$             } else {
    //$$                 cowOut++;
    //$$             }
    //$$         }
    //$$
    //$$         int cowDrops = 0;
    //$$         for (Entity e : level.getEntities((Entity) null, scanBox, ent -> ent instanceof ItemEntity && ent.isAlive())) {
    //$$             ItemStack st = ((ItemEntity) e).getItem();
    //$$             if (st.is(Items.BEEF) || st.is(Items.LEATHER)) {
    //$$                 cowDrops += st.getCount();
    //$$             }
    //$$         }
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         int wheat = 0, leads = 0;
    //$$         for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
    //$$             ItemStack st = sp.getInventory().getItem(i);
    //$$             if (st.is(Items.WHEAT)) wheat += st.getCount();
    //$$             if (st.is(Items.LEAD)) leads += st.getCount();
    //$$             if (st.is(Items.BEEF) || st.is(Items.LEATHER)) cowDrops += st.getCount();
    //$$         }
    //$$
    //$$         boolean sheepGateClosed = !level.getBlockState(SHEEP_GATE).getValue(FenceGateBlock.OPEN);
    //$$         boolean cowGateClosed = !level.getBlockState(COW_GATE).getValue(FenceGateBlock.OPEN);
    //$$         return new RanchAudit(sheepInAdults, sheepInLambs, sheepOut, sheepGateClosed,
    //$$                 cowInAdults, cowInCalves, namedAlive, namedHp, cowOut, cowGateClosed,
    //$$                 cowDrops, wheat, leads);
    //$$     }).get();
    //$$ }
    //#endif
}

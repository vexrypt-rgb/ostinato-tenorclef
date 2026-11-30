package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.tasks.replenish.CourierClaimLedger;
//$$ import adris.altoclef.tasks.replenish.CourierCoordination;
//$$ import adris.altoclef.tasks.replenish.ReplenishWorksiteTask;
//$$ import adris.altoclef.tasks.replenish.ReplenishmentMetrics;
//$$ import adris.altoclef.tasks.replenish.ReplenishmentSession;
//$$ import adris.altoclef.tasksystem.Task;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.phys.AABB;
//$$
//$$ import java.io.StringReader;
//$$ import java.io.StringWriter;
//$$ import java.nio.charset.StandardCharsets;
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.nio.file.StandardCopyOption;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//$$ import java.util.Properties;
//$$ import java.util.concurrent.atomic.AtomicReference;
//$$ import java.util.function.Predicate;
//#endif

/**
 * Two REAL interactive 26.3 Fabric clients as couriers. The leader client owns the integrated world, opens it to LAN
 * and drives the scenarios; the worker client joins it with {@code --quickPlayMultiplayer}. Each client runs its own
 * {@code @replenish} task through the normal player command, with its own pathing, container screens and crafting, and
 * the two processes coordinate only through the shared claim-ledger file ({@code -Dtenorclef.courier.ledger}).
 * <p>
 * The worker takes its commands from {@code duo/control.properties} (written by the leader) and reports its session
 * state to {@code duo/worker-status.properties}. Both live under the shared game directory.
 */
public final class WorksiteReplenishmentDuoFixture {

    private static volatile Thread running;

    private WorksiteReplenishmentDuoFixture() {
    }

    public static String startLeader(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        return "REPLENISH_DUO_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "REPLENISH_DUO_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "REPLENISH_DUO_FIXTURE leader requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runLeader(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("REPLENISH_DUO_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         stopWorkerProcess();
        //$$         if (exitOnFinish) {
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "WorksiteReplenishmentDuoLeader");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "REPLENISH_DUO_FIXTURE leader started";
        //#endif
    }

    public static String startWorker(AltoClef mod) {
        //#if MC < 260000
        return "REPLENISH_DUO_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "REPLENISH_DUO_FIXTURE worker already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null) {
        //$$     return "REPLENISH_DUO_FIXTURE worker requires a joined world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runWorker(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("REPLENISH_DUO_FIXTURE worker FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$     }
        //$$ }, "WorksiteReplenishmentDuoWorker");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "REPLENISH_DUO_FIXTURE worker started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private static final String CMD_BASE = "@replenish torch from home to %s below 32 target 64 reserve 16 interval=1";
    //$$ private static final int LAN_PORT = 25599;
    //$$
    //$$ private record Audit(int home, int quarry, int quarryB, int leaderTorches, int workerTorches, int cursor,
    //$$                      int coalLeft, int sticksLeft) {
    //$$ }
    //$$
    //$$ private record Result(String name, boolean passed, String detail, int minHome,
    //$$                       ReplenishmentMetrics.Snapshot leader, Properties worker) {
    //$$ }
    //$$
    //$$ @FunctionalInterface
    //$$ private interface Verifier {
    //$$     boolean check(Audit a, int minHome, ReplenishmentSession leader, Properties worker, long elapsedMs);
    //$$ }
    //$$
    //$$ private record Scenario(String name, int[] home, int[] quarry, int[] quarryB, int coal, int sticks,
    //$$                         String leaderDest, String workerDest, boolean craft, long deadlineMs,
    //$$                         Predicate<Audit> done, Verifier verifier) {
    //$$ }
    //$$
    //$$ // ------------------------------------------------------------------------------------------ worker side
    //$$
    //$$ private static Path duoDir(Minecraft mc) throws Exception {
    //$$     Path dir = mc.gameDirectory.toPath().resolve("duo");
    //$$     Files.createDirectories(dir);
    //$$     return dir;
    //$$ }
    //$$
    //$$ private static void writeProps(Path file, Properties p) throws Exception {
    //$$     StringWriter sw = new StringWriter();
    //$$     p.store(sw, null);
    //$$     Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
    //$$     Files.writeString(tmp, sw.toString(), StandardCharsets.UTF_8);
    //$$     Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    //$$ }
    //$$
    //$$ private static Properties readProps(Path file) {
    //$$     Properties p = new Properties();
    //$$     try {
    //$$         if (Files.isRegularFile(file)) {
    //$$             p.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
    //$$         }
    //$$     } catch (Exception ignored) {
    //$$         // a read racing the atomic replace: the caller polls again
    //$$     }
    //$$     return p;
    //$$ }
    //$$
    //$$ private static void runWorker(Minecraft mc, AltoClef mod) throws Exception {
    //$$     Path dir = duoDir(mc);
    //$$     Path control = dir.resolve("control.properties");
    //$$     Path status = dir.resolve("worker-status.properties");
    //$$     String me = mc.player.getName().getString();
    //$$     long lastSeq = -1;
    //$$     Debug.logHarness("REPLENISH_DUO_FIXTURE worker " + me + " ready, pid=" + ProcessHandle.current().pid());
    //$$     while (true) {
    //$$         Properties c = readProps(control);
    //$$         long seq = Long.parseLong(c.getProperty("seq", "-1"));
    //$$         if (seq > lastSeq) {
    //$$             lastSeq = seq;
    //$$             String cmd = c.getProperty("cmd", "");
    //$$             mc.submit(() -> {
    //$$                 mod.cancelUserTask();
    //$$                 StorageHelper.closeScreen();
    //$$                 try {
    //$$                     Files.deleteIfExists(mc.gameDirectory.toPath().resolve("altoclef")
    //$$                             .resolve(ReplenishWorksiteTask.journalFileName(me)));
    //$$                 } catch (Exception ignored) {
    //$$                 }
    //$$                 if (!cmd.isBlank() && !cmd.equals("STOP")) {
    //$$                     AltoClef.getCommandExecutor().execute(cmd);
    //$$                 }
    //$$                 return null;
    //$$             });
    //$$         }
    //$$         Properties s = new Properties();
    //$$         s.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
    //$$         s.setProperty("name", me);
    //$$         s.setProperty("ackSeq", Long.toString(lastSeq));
    //$$         s.setProperty("time", Long.toString(System.currentTimeMillis()));
    //$$         int torches = 0;
    //$$         try {
    //$$             for (int i = 0; i < mc.player.getInventory().getContainerSize(); i++) {
    //$$                 ItemStack st = mc.player.getInventory().getItem(i);
    //$$                 if (!st.isEmpty() && st.is(Items.TORCH)) {
    //$$                     torches += st.getCount();
    //$$                 }
    //$$             }
    //$$         } catch (RuntimeException ignored) {
    //$$         }
    //$$         s.setProperty("torches", Integer.toString(torches));
    //$$         Task cur = mod.getUserTaskChain().getCurrentTask();
    //$$         if (cur instanceof ReplenishWorksiteTask rwt) {
    //$$             ReplenishmentSession ses = rwt.getSession();
    //$$             ReplenishmentMetrics.Snapshot m = ses.metrics().snapshot();
    //$$             s.setProperty("phase", ses.phase().name());
    //$$             s.setProperty("report", ses.lastReport() == null ? "" : ses.lastReport());
    //$$             s.setProperty("emptyTrips", Integer.toString(m.emptyTrips()));
    //$$             s.setProperty("unnecessaryOpens", Integer.toString(m.unnecessaryChestOpens()));
    //$$             s.setProperty("duplicateTravel", Integer.toString(m.duplicateTravel()));
    //$$             s.setProperty("destChecks", Integer.toString(m.destChecks()));
    //$$             s.setProperty("sourceVisits", Integer.toString(m.sourceVisits()));
    //$$             s.setProperty("craftOps", Integer.toString(m.craftOperations()));
    //$$             s.setProperty("itemsCrafted", Integer.toString(m.itemsCrafted()));
    //$$             s.setProperty("peerCovered", Integer.toString(m.peerCovered()));
    //$$             s.setProperty("stale", Integer.toString(m.staleClaimsExpired()));
    //$$             s.setProperty("withdrawn", Integer.toString(m.itemsWithdrawn()));
    //$$             s.setProperty("deposited", Integer.toString(m.itemsDeposited()));
    //$$             s.setProperty("inputShortages", Integer.toString(m.acquisitionShortages()));
    //$$             s.setProperty("skippedTrips", Integer.toString(m.sourceTripsSkipped()));
    //$$             s.setProperty("summary", m.summary());
    //$$         } else {
    //$$             s.setProperty("phase", "NONE");
    //$$         }
    //$$         writeProps(status, s);
    //$$         Thread.sleep(200L);
    //$$     }
    //$$ }
    //$$
    //$$ private static void stopWorkerProcess() {
    //$$     try {
    //$$         // Leader finished: ask the worker to stop so it does not idle forever, then let the launcher exit it.
    //$$         Minecraft mc = Minecraft.getInstance();
    //$$         Properties p = readProps(duoDir(mc).resolve("worker-status.properties"));
    //$$         String pid = p.getProperty("pid");
    //$$         if (pid != null) {
    //$$             ProcessHandle.of(Long.parseLong(pid)).ifPresent(ProcessHandle::destroyForcibly);
    //$$         }
    //$$     } catch (Exception ignored) {
    //$$     }
    //$$ }
    //$$
    //$$ // ------------------------------------------------------------------------------------------ leader side
    //$$
    //$$ private static long controlSeq = 0;
    //$$
    //$$ private static void sendToWorker(Minecraft mc, String cmd) throws Exception {
    //$$     Properties c = new Properties();
    //$$     c.setProperty("seq", Long.toString(++controlSeq));
    //$$     c.setProperty("cmd", cmd);
    //$$     writeProps(duoDir(mc).resolve("control.properties"), c);
    //$$     long until = System.currentTimeMillis() + 5_000L;
    //$$     while (System.currentTimeMillis() < until) {
    //$$         Properties s = readProps(duoDir(mc).resolve("worker-status.properties"));
    //$$         if (Long.parseLong(s.getProperty("ackSeq", "-1")) >= controlSeq) {
    //$$             return;
    //$$         }
    //$$         Thread.sleep(50L);
    //$$     }
    //$$     throw new IllegalStateException("worker did not acknowledge control seq " + controlSeq);
    //$$ }
    //$$
    //$$ private static boolean isQuiet(String phase) {
    //$$     return phase.equals("IDLE_MONITORING") || phase.equals("BACKOFF") || phase.equals("FAILED")
    //$$             || phase.equals("CANCELLED") || phase.equals("NONE");
    //$$ }
    //$$
    //$$ private static void runLeader(Minecraft mc, AltoClef mod) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     String ledgerPath = System.getProperty("tenorclef.courier.ledger");
    //$$     if (ledgerPath == null || ledgerPath.isBlank()) {
    //$$         throw new IllegalStateException("start both clients with -Dtenorclef.courier.ledger=<shared file>");
    //$$     }
    //$$     Files.deleteIfExists(Path.of(ledgerPath));
    //$$     Path dir = duoDir(mc);
    //$$     Files.deleteIfExists(dir.resolve("control.properties"));
    //$$     Files.deleteIfExists(dir.resolve("worker-status.properties"));
    //$$     String leaderName = mc.player.getName().getString();
    //$$
    //$$     WorksiteReplenishmentV2Fixture.buildArena(server);
    //$$     Thread.sleep(600L);
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         var h = WorksiteReplenishmentV2Fixture.HOME_POS;
    //$$         var q = WorksiteReplenishmentV2Fixture.QUARRY_POS;
    //$$         var b = WorksiteReplenishmentV2Fixture.QUARRY_B_POS;
    //$$         AltoClef.getCommandExecutor().execute("@replenish chest home " + h.getX() + " " + h.getY() + " " + h.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@replenish chest quarry " + q.getX() + " " + q.getY() + " " + q.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@replenish chest quarry_b " + b.getX() + " " + b.getY() + " " + b.getZ());
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     // Dev sessions cannot authenticate against Mojang: let the second dev client join by name (test scaffolding only).
    //$$     mc.submit(() -> {
    //$$         server.setUsesAuthentication(false);
    //$$         return null;
    //$$     }).get();
    //$$     boolean published = mc.submit(() -> server.isPublished() || ((net.minecraft.client.server.IntegratedServer) server)
    //$$             .publishServer(MinecraftServer.MultiplayerScope.LAN, false, LAN_PORT)).get();
    //$$     Debug.logHarness("REPLENISH_DUO_FIXTURE LAN ready port=" + LAN_PORT + " published=" + published);
    //$$
    //$$     long joinDeadline = System.currentTimeMillis() + 8 * 60_000L;
    //$$     while (server.getPlayerList().getPlayers().size() < 2 && System.currentTimeMillis() < joinDeadline) {
    //$$         Thread.sleep(500L);
    //$$     }
    //$$     if (server.getPlayerList().getPlayers().size() < 2) {
    //$$         throw new IllegalStateException("worker client never joined");
    //$$     }
    //$$     String workerName = null;
    //$$     for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
    //$$         if (!sp.getName().getString().equals(leaderName)) {
    //$$             workerName = sp.getName().getString();
    //$$         }
    //$$     }
    //$$     long statusDeadline = System.currentTimeMillis() + 120_000L;
    //$$     while (readProps(dir.resolve("worker-status.properties")).getProperty("pid") == null
    //$$             && System.currentTimeMillis() < statusDeadline) {
    //$$         Thread.sleep(250L);
    //$$     }
    //$$     Debug.logHarness("REPLENISH_DUO_FIXTURE worker joined: " + workerName + " leader=" + leaderName);
    //$$     final String wName = workerName;
    //$$
    //$$     List<Scenario> scenarios = new ArrayList<>();
    //$$     scenarios.add(new Scenario("duo1_two_clients_two_worksites",
    //$$             new int[]{64, 64, 64}, new int[]{10}, new int[]{20}, 0, 0, "quarry", "quarry_b", false, 90_000L,
    //$$             a -> a.quarry() == 64 && a.quarryB() == 64 && a.leaderTorches() == 0 && a.workerTorches() == 0,
    //$$             (a, minHome, l, w, ms) -> a.quarry() == 64 && a.quarryB() == 64 && a.home() == 192 - 54 - 44
    //$$                     && a.leaderTorches() == 0 && a.workerTorches() == 0 && a.cursor() == 0 && minHome >= 16));
    //$$     scenarios.add(new Scenario("duo2_two_clients_one_quarry_no_duplicate",
    //$$             new int[]{64, 64, 64}, new int[]{0}, new int[]{}, 0, 0, "quarry", "quarry", false, 90_000L,
    //$$             a -> a.quarry() == 64 && a.leaderTorches() == 0 && a.workerTorches() == 0,
    //$$             (a, minHome, l, w, ms) -> a.quarry() == 64 && a.home() == 192 - 64 && a.leaderTorches() == 0
    //$$                     && a.workerTorches() == 0 && a.cursor() == 0 && minHome >= 16));
    //$$     scenarios.add(new Scenario("duo3_shortage_two_clients_craft_shortfall_once",
    //$$             new int[]{30}, new int[]{10}, new int[]{}, 20, 20, "quarry", "quarry", true, 150_000L,
    //$$             a -> a.quarry() == 64 && a.leaderTorches() == 0 && a.workerTorches() == 0,
    //$$             (a, minHome, l, w, ms) -> a.quarry() == 64 && a.home() == 16 && a.leaderTorches() == 0
    //$$                     && a.workerTorches() == 0 && a.cursor() == 0 && minHome >= 16
    //$$                     && l.metrics().snapshot().itemsCrafted() + Integer.parseInt(w.getProperty("itemsCrafted", "0")) == 40
    //$$                     && a.coalLeft() == 10 && a.sticksLeft() == 10));
    //$$     scenarios.add(new Scenario("duo4_depleted_both_report_and_back_off",
    //$$             new int[]{16}, new int[]{10}, new int[]{}, 0, 0, "quarry", "quarry", true, 60_000L,
    //$$             a -> true,
    //$$             (a, minHome, l, w, ms) -> a.home() == 16 && a.quarry() == 10 && a.leaderTorches() == 0
    //$$                     && a.workerTorches() == 0 && minHome >= 16
    //$$                     && (l.lastReport().contains("missing 14 coal, 14 stick")
    //$$                         || w.getProperty("report", "").contains("missing 14 coal, 14 stick"))
    //$$                     && l.metrics().snapshot().acquisitionShortages()
    //$$                         + Integer.parseInt(w.getProperty("inputShortages", "0")) >= 1));
    //$$
    //$$     List<Result> results = new ArrayList<>();
    //$$     for (Scenario s : scenarios) {
    //$$         results.add(runScenario(mc, server, mod, s, leaderName, wName, dir));
    //$$     }
    //$$     results.add(runDrySkipScenario(mc, server, mod, leaderName, wName, dir));
    //$$     results.add(runDisconnectScenario(mc, server, mod, leaderName, wName, dir));
    //$$
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     StringBuilder report = new StringBuilder();
    //$$     int passed = 0, breaches = 0, empty = 0, unnecessary = 0, dup = 0, destChecks = 0, srcVisits = 0, crafts = 0,
    //$$             peerCovered = 0, stale = 0;
    //$$     for (Result r : results) {
    //$$         if (r.passed()) passed++;
    //$$         if (r.minHome() < 16 && !r.name().contains("depleted")) breaches++;
    //$$         ReplenishmentMetrics.Snapshot m = r.leader();
    //$$         Properties w = r.worker();
    //$$         empty += m.emptyTrips() + i(w, "emptyTrips");
    //$$         unnecessary += m.unnecessaryChestOpens() + i(w, "unnecessaryOpens");
    //$$         dup += m.duplicateTravel() + i(w, "duplicateTravel");
    //$$         destChecks += m.destChecks() + i(w, "destChecks");
    //$$         srcVisits += m.sourceVisits() + i(w, "sourceVisits");
    //$$         crafts += m.craftOperations() + i(w, "craftOps");
    //$$         peerCovered += m.peerCovered() + i(w, "peerCovered");
    //$$         stale += m.staleClaimsExpired() + i(w, "stale");
    //$$         String line = "REPLENISH_DUO_FIXTURE CASE " + r.name() + " => " + (r.passed() ? "PASS" : "FAIL") + " | " + r.detail();
    //$$         Debug.logHarness(line);
    //$$         report.append(line).append('\n');
    //$$     }
    //$$     String cost = "REPLENISH_DUO_FIXTURE COST reserveBreaches=" + breaches + " emptyTrips=" + empty
    //$$             + " unnecessaryChestOpens=" + unnecessary + " duplicateTravel=" + dup + " destChecks=" + destChecks
    //$$             + " sourceVisits=" + srcVisits + " craftOperations=" + crafts + " peerCoveredPolls=" + peerCovered
    //$$             + " staleClaimsExpired=" + stale;
    //$$     String summary = "REPLENISH_DUO_FIXTURE SUMMARY passed=" + passed + "/" + results.size() + " reserveBreaches=" + breaches;
    //$$     Debug.logHarness(cost);
    //$$     Debug.logHarness(summary);
    //$$     report.append(cost).append('\n').append(summary).append('\n');
    //$$     Path out = mc.gameDirectory.toPath().resolve("worksite-replenishment-duo-fixture-report.txt");
    //$$     Files.writeString(out, report.toString());
    //$$     Debug.logHarness("REPLENISH_DUO_FIXTURE wrote report: " + out.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static int i(Properties p, String key) {
    //$$     try {
    //$$         return Integer.parseInt(p.getProperty(key, "0"));
    //$$     } catch (NumberFormatException e) {
    //$$         return 0;
    //$$     }
    //$$ }
    //$$
    //$$ private static void resetBoth(Minecraft mc, MinecraftServer server, AltoClef mod, String leaderName, String workerName,
    //$$                               int[] home, int[] quarry, int[] quarryB, int coal, int sticks) throws Exception {
    //$$     CourierClaimLedger ledger = CourierCoordination.sharedLedger();
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         try {
    //$$             // A restored journal would carry the previous case's craft budget and metrics into this one.
    //$$             Files.deleteIfExists(mc.gameDirectory.toPath().resolve("altoclef")
    //$$                     .resolve(ReplenishWorksiteTask.journalFileName(leaderName)));
    //$$         } catch (Exception ignored) {
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     sendToWorker(mc, "STOP");
    //$$     Thread.sleep(800L);
    //$$     ledger.releaseAll(leaderName);
    //$$     ledger.releaseAll(workerName);
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         AABB box = new AABB(-16, 120, 8, 16, 160, 40);
    //$$         for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof ItemEntity)) {
    //$$             e.discard();
    //$$         }
    //$$         WorksiteReplenishmentV2Fixture.fillChest(level, WorksiteReplenishmentV2Fixture.HOME_POS, home);
    //$$         WorksiteReplenishmentV2Fixture.fillChest(level, WorksiteReplenishmentV2Fixture.QUARRY_POS, quarry);
    //$$         WorksiteReplenishmentV2Fixture.fillChest(level, WorksiteReplenishmentV2Fixture.QUARRY_B_POS, quarryB);
    //$$         int n = 0;
    //$$         for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
    //$$             sp.closeContainer();
    //$$             sp.getInventory().clearContent();
    //$$             sp.containerMenu.setCarried(ItemStack.EMPTY);
    //$$             sp.setHealth(sp.getMaxHealth());
    //$$             sp.getFoodData().setFoodLevel(20);
    //$$             double x = WorksiteReplenishmentV2Fixture.ARENA_X + (sp.getName().getString().equals(leaderName) ? 0.5 : -1.5);
    //$$             sp.teleportTo(x, WorksiteReplenishmentV2Fixture.ARENA_Y, WorksiteReplenishmentV2Fixture.ARENA_Z + 2.5);
    //$$             sp.inventoryMenu.broadcastChanges();
    //$$             n++;
    //$$         }
    //$$         if (coal > 0) {
    //$$             level.addFreshEntity(new ItemEntity(level, WorksiteReplenishmentV2Fixture.ARENA_X + 1.5,
    //$$                     WorksiteReplenishmentV2Fixture.ARENA_Y + 0.5, WorksiteReplenishmentV2Fixture.ARENA_Z + 3.5,
    //$$                     new ItemStack(Items.COAL, coal)));
    //$$         }
    //$$         if (sticks > 0) {
    //$$             level.addFreshEntity(new ItemEntity(level, WorksiteReplenishmentV2Fixture.ARENA_X + 2.5,
    //$$                     WorksiteReplenishmentV2Fixture.ARENA_Y + 0.5, WorksiteReplenishmentV2Fixture.ARENA_Z + 3.5,
    //$$                     new ItemStack(Items.STICK, sticks)));
    //$$         }
    //$$         return n;
    //$$     }).get();
    //$$     Thread.sleep(700L);
    //$$ }
    //$$
    //$$ private static Result runScenario(Minecraft mc, MinecraftServer server, AltoClef mod, Scenario s, String leaderName,
    //$$                                   String workerName, Path dir) throws Exception {
    //$$     resetBoth(mc, server, mod, leaderName, workerName, s.home(), s.quarry(), s.quarryB(), s.coal(), s.sticks());
    //$$     String suffix = s.craft() ? " craft=64" : "";
    //$$     AtomicReference<ReplenishWorksiteTask> ref = new AtomicReference<>();
    //$$     long startedAt = System.currentTimeMillis();
    //$$     sendToWorker(mc, String.format(CMD_BASE, s.workerDest()) + suffix);
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute(String.format(CMD_BASE, s.leaderDest()) + suffix);
    //$$         if (mod.getUserTaskChain().getCurrentTask() instanceof ReplenishWorksiteTask rwt) {
    //$$             ref.set(rwt);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     int minHome = auditServer(server, leaderName).home();
    //$$     boolean settled = false;
    //$$     long deadline = startedAt + s.deadlineMs();
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         Thread.sleep(80L);
    //$$         ReplenishWorksiteTask task = ref.get();
    //$$         if (task == null) {
    //$$             break;
    //$$         }
    //$$         Audit live = auditServer(server, leaderName);
    //$$         if (live.cursor() == 0 && live.home() < minHome) {
    //$$             minHome = live.home();
    //$$         }
    //$$         Properties w = readProps(dir.resolve("worker-status.properties"));
    //$$         boolean leaderQuiet = isQuiet(task.getSession().phase().name());
    //$$         boolean workerQuiet = isQuiet(w.getProperty("phase", "NONE"));
    //$$         if (leaderQuiet && workerQuiet && s.done().test(live)) {
    //$$             // Confirm nothing else triggers: a courier that stood down may still take its own trip afterwards.
    //$$             Thread.sleep(s.name().contains("depleted") ? 9_000L : 1_500L);
    //$$             Properties again = readProps(dir.resolve("worker-status.properties"));
    //$$             if (isQuiet(task.getSession().phase().name()) && isQuiet(again.getProperty("phase", "NONE"))) {
    //$$                 settled = true;
    //$$                 break;
    //$$             }
    //$$         }
    //$$     }
    //$$     long elapsed = System.currentTimeMillis() - startedAt;
    //$$     ReplenishWorksiteTask task = ref.get();
    //$$     Audit audit = auditServer(server, leaderName);
    //$$     if (audit.cursor() == 0 && audit.home() < minHome) {
    //$$         minHome = audit.home();
    //$$     }
    //$$     Properties w = readProps(dir.resolve("worker-status.properties"));
    //$$     ReplenishmentSession ls = task == null ? null : task.getSession();
    //$$     ReplenishmentMetrics.Snapshot lm = ls == null ? new ReplenishmentMetrics().snapshot() : ls.metrics().snapshot();
    //$$     boolean ok = settled && ls != null && s.verifier().check(audit, minHome, ls, w, elapsed);
    //$$     String detail = "settled=" + settled + " elapsedMs=" + elapsed + " audit=" + audit + " minHome=" + minHome
    //$$             + " leader[" + lm.summary() + " phase=" + (ls == null ? "-" : ls.phase()) + "]"
    //$$             + " worker[" + w.getProperty("summary", "-") + " phase=" + w.getProperty("phase", "-") + "]"
    //$$             + " leaderReport='" + (ls == null ? "-" : ls.lastReport()) + "' workerReport='" + w.getProperty("report", "-") + "'";
    //$$     return new Result(s.name(), ok, detail, minHome, lm, w);
    //$$ }
    //$$
    //$$ /**
    //$$  * The leader finds the home chest at its reserve first. The worker client then starts the same rule: it must not walk
    //$$  * to the home chest just to find that out again (shared "source dry" observation in the ledger).
    //$$  */
    //$$ private static Result runDrySkipScenario(Minecraft mc, MinecraftServer server, AltoClef mod, String leaderName,
    //$$                                          String workerName, Path dir) throws Exception {
    //$$     resetBoth(mc, server, mod, leaderName, workerName, new int[]{16}, new int[]{10}, new int[]{}, 0, 0);
    //$$     long startedAt = System.currentTimeMillis();
    //$$     AtomicReference<ReplenishWorksiteTask> ref = new AtomicReference<>();
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute(String.format(CMD_BASE, "quarry") + " craft=64");
    //$$         if (mod.getUserTaskChain().getCurrentTask() instanceof ReplenishWorksiteTask rwt) {
    //$$             ref.set(rwt);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     long until = System.currentTimeMillis() + 60_000L;
    //$$     while (System.currentTimeMillis() < until && (ref.get() == null
    //$$             || ref.get().getSession().phase() != ReplenishmentSession.Phase.BACKOFF)) {
    //$$         Thread.sleep(50L);
    //$$     }
    //$$     boolean leaderLooked = ref.get() != null && ref.get().getSession().metrics().snapshot().sourceVisits() >= 1;
    //$$     sendToWorker(mc, String.format(CMD_BASE, "quarry") + " craft=64");
    //$$     Properties w = new Properties();
    //$$     long workerUntil = System.currentTimeMillis() + 30_000L;
    //$$     while (System.currentTimeMillis() < workerUntil) {
    //$$         Thread.sleep(150L);
    //$$         w = readProps(dir.resolve("worker-status.properties"));
    //$$         if (w.getProperty("phase", "NONE").equals("BACKOFF") && w.getProperty("report", "").contains("missing")) {
    //$$             break;
    //$$         }
    //$$     }
    //$$     Audit audit = auditServer(server, leaderName);
    //$$     ReplenishmentSession ls = ref.get() == null ? null : ref.get().getSession();
    //$$     ReplenishmentMetrics.Snapshot lm = ls == null ? new ReplenishmentMetrics().snapshot() : ls.metrics().snapshot();
    //$$     boolean ok = leaderLooked && audit.home() == 16 && audit.quarry() == 10 && audit.leaderTorches() == 0
    //$$             && audit.workerTorches() == 0
    //$$             && i(w, "sourceVisits") == 0 && i(w, "skippedTrips") == 1 && i(w, "emptyTrips") == 0
    //$$             && w.getProperty("report", "").contains("missing 14 coal, 14 stick");
    //$$     String detail = "leaderLooked=" + leaderLooked + " audit=" + audit + " leader[" + lm.summary() + "] worker["
    //$$             + w.getProperty("summary", "-") + " phase=" + w.getProperty("phase", "-") + "] workerReport='"
    //$$             + w.getProperty("report", "-") + "' totalMs=" + (System.currentTimeMillis() - startedAt);
    //$$     return new Result("duo6_peer_skips_trip_to_dry_home_chest", ok, detail, audit.home(), lm, w);
    //$$ }
    //$$
    //$$ /** The worker client is killed (process destroyed) after it withdrew the deficit and before it delivered. */
    //$$ private static Result runDisconnectScenario(Minecraft mc, MinecraftServer server, AltoClef mod, String leaderName,
    //$$                                              String workerName, Path dir) throws Exception {
    //$$     resetBoth(mc, server, mod, leaderName, workerName, new int[]{64, 64, 64}, new int[]{10}, new int[]{}, 0, 0);
    //$$     long startedAt = System.currentTimeMillis();
    //$$     sendToWorker(mc, String.format(CMD_BASE, "quarry"));
    //$$     int minHome = auditServer(server, leaderName).home();
    //$$     int stranded = 0;
    //$$     long carryDeadline = System.currentTimeMillis() + 60_000L;
    //$$     while (System.currentTimeMillis() < carryDeadline) {
    //$$         Thread.sleep(40L);
    //$$         Audit a = auditServer(server, leaderName);
    //$$         if (a.cursor() == 0 && a.home() < minHome) {
    //$$             minHome = a.home();
    //$$         }
    //$$         if (a.workerTorches() >= 54 && a.quarry() == 10) {
    //$$             stranded = a.workerTorches();
    //$$             break;
    //$$         }
    //$$     }
    //$$     Properties beforeKill = readProps(dir.resolve("worker-status.properties"));
    //$$     long pid = Long.parseLong(beforeKill.getProperty("pid", "-1"));
    //$$     Debug.logHarness("REPLENISH_DUO_FIXTURE killing worker pid=" + pid + " while it carries " + stranded
    //$$             + " (phase " + beforeKill.getProperty("phase") + ")");
    //$$     ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
    //$$     long goneDeadline = System.currentTimeMillis() + 30_000L;
    //$$     while (server.getPlayerList().getPlayers().size() > 1 && System.currentTimeMillis() < goneDeadline) {
    //$$         Thread.sleep(100L);
    //$$     }
    //$$     boolean disconnected = server.getPlayerList().getPlayers().size() == 1;
    //$$
    //$$     long leaderStart = System.currentTimeMillis();
    //$$     AtomicReference<ReplenishWorksiteTask> ref = new AtomicReference<>();
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute(String.format(CMD_BASE, "quarry"));
    //$$         if (mod.getUserTaskChain().getCurrentTask() instanceof ReplenishWorksiteTask rwt) {
    //$$             ref.set(rwt);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     boolean settled = false;
    //$$     long deadline = leaderStart + 120_000L;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         Thread.sleep(80L);
    //$$         ReplenishWorksiteTask task = ref.get();
    //$$         if (task == null) {
    //$$             break;
    //$$         }
    //$$         Audit live = auditServer(server, leaderName);
    //$$         if (live.cursor() == 0 && live.home() < minHome) {
    //$$             minHome = live.home();
    //$$         }
    //$$         if (isQuiet(task.getSession().phase().name()) && live.quarry() == 64 && live.leaderTorches() == 0) {
    //$$             Thread.sleep(1_500L);
    //$$             settled = true;
    //$$             break;
    //$$         }
    //$$     }
    //$$     long elapsedSinceKill = System.currentTimeMillis() - leaderStart;
    //$$     Audit audit = auditServer(server, leaderName);
    //$$     ReplenishmentSession ls = ref.get() == null ? null : ref.get().getSession();
    //$$     ReplenishmentMetrics.Snapshot lm = ls == null ? new ReplenishmentMetrics().snapshot() : ls.metrics().snapshot();
    //$$     boolean ok = disconnected && settled && ls != null && stranded >= 54 && audit.quarry() == 64
    //$$             && audit.home() == 192 - 54 - 54 && audit.leaderTorches() == 0 && minHome >= 16
    //$$             && lm.peerCovered() >= 1 && lm.staleClaimsExpired() >= 1 && elapsedSinceKill >= 8_000L;
    //$$     String detail = "disconnected=" + disconnected + " settled=" + settled + " strandedWithWorker=" + stranded
    //$$             + " elapsedSinceKillMs=" + elapsedSinceKill + " totalMs=" + (System.currentTimeMillis() - startedAt)
    //$$             + " audit=" + audit + " minHome=" + minHome + " leader[" + lm.summary() + "]"
    //$$             + " leaderReport='" + (ls == null ? "-" : ls.lastReport()) + "'";
    //$$     return new Result("duo5_worker_client_killed_mid_transit_leader_finishes", ok, detail, minHome, lm, new Properties());
    //$$ }
    //$$
    //$$ private static Audit auditServer(MinecraftServer server, String leaderName) throws Exception {
    //$$     return server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         int home = WorksiteReplenishmentV2Fixture.countChestTorches(level, WorksiteReplenishmentV2Fixture.HOME_POS);
    //$$         int quarry = WorksiteReplenishmentV2Fixture.countChestTorches(level, WorksiteReplenishmentV2Fixture.QUARRY_POS);
    //$$         int quarryB = WorksiteReplenishmentV2Fixture.countChestTorches(level, WorksiteReplenishmentV2Fixture.QUARRY_B_POS);
    //$$         int leader = 0, worker = 0, coal = 0, sticks = 0, cursor = 0;
    //$$         for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
    //$$             boolean isLeader = sp.getName().getString().equals(leaderName);
    //$$             for (int k = 0; k < sp.getInventory().getContainerSize(); k++) {
    //$$                 ItemStack st = sp.getInventory().getItem(k);
    //$$                 if (st.isEmpty()) continue;
    //$$                 if (st.is(Items.TORCH)) {
    //$$                     if (isLeader) leader += st.getCount(); else worker += st.getCount();
    //$$                 }
    //$$                 if (st.is(Items.COAL)) coal += st.getCount();
    //$$                 if (st.is(Items.STICK)) sticks += st.getCount();
    //$$             }
    //$$             ItemStack carried = sp.containerMenu.getCarried();
    //$$             if (!carried.isEmpty()) cursor += carried.getCount();
    //$$         }
    //$$         AABB box = new AABB(-16, 120, 8, 16, 160, 40);
    //$$         for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof ItemEntity)) {
    //$$             ItemStack st = ((ItemEntity) e).getItem();
    //$$             if (st.is(Items.COAL)) coal += st.getCount();
    //$$             if (st.is(Items.STICK)) sticks += st.getCount();
    //$$         }
    //$$         return new Audit(home, quarry, quarryB, leader, worker, cursor, coal, sticks);
    //$$     }).get();
    //$$ }
    //#endif
}

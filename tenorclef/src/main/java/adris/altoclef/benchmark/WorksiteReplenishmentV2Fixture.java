package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.tasks.replenish.CourierClaimLedger;
//$$ import adris.altoclef.tasks.replenish.CourierCoordination;
//$$ import adris.altoclef.tasks.replenish.ReplenishWorksiteTask;
//$$ import adris.altoclef.tasks.replenish.ReplenishmentMetrics;
//$$ import adris.altoclef.tasks.replenish.ReplenishmentRule;
//$$ import adris.altoclef.tasks.replenish.ReplenishmentSession;
//$$ import adris.altoclef.tasksystem.Task;
//$$ import adris.altoclef.util.Dimension;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.core.Direction;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.ChestBlock;
//$$ import net.minecraft.world.level.block.entity.BlockEntity;
//$$ import net.minecraft.world.level.block.entity.ChestBlockEntity;
//$$ import net.minecraft.world.phys.AABB;
//$$
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//$$ import java.util.concurrent.atomic.AtomicReference;
//$$ import java.util.function.Predicate;
//#endif

/**
 * Live Minecraft Java 26.3 Fabric acceptance fixture for multi-courier worksite replenishment:
 * "Keep the quarry stocked with 64 torches using two couriers. Leave at least 16 at home, and if home runs short,
 * craft the shortfall."
 * <p>
 * Courier 1 is the real client player, started through the normal player command
 * ({@code @replenish torch from home to quarry ... craft=64}), using real chest screens, real pathing and the real
 * crafting/acquisition path. Courier 2 is a scripted <b>peer</b> in this JVM: it runs the same
 * {@code ReplenishmentSession} and {@code CourierCoordination} policy against the same shared claim ledger, but its
 * "walking" is a sleep and its chest transfers are server-side. It is not a second Fabric client.
 */
public final class WorksiteReplenishmentV2Fixture {

    private static volatile Thread running;

    private WorksiteReplenishmentV2Fixture() {
    }

    public static String start(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        Debug.logWarning("REPLENISH_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "REPLENISH_V2_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "REPLENISH_V2_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "REPLENISH_V2_FIXTURE requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runAll(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("REPLENISH_V2_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         if (exitOnFinish || Boolean.getBoolean("tenorclef.replenishFixture.exit")) {
        //$$             Debug.logHarness("REPLENISH_V2_FIXTURE exiting client as requested");
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "WorksiteReplenishmentV2Fixture");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "REPLENISH_V2_FIXTURE started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private enum PeerMode {
    //$$     NONE,
    //$$     /** Peer works the same quarry as the real courier. */
    //$$     SAME_DEST,
    //$$     /** Peer works a second quarry (shared home chest). */
    //$$     OTHER_DEST,
    //$$     /** Peer claims and withdraws for the same quarry, then goes silent (disconnect). */
    //$$     DISCONNECTS_AFTER_WITHDRAW
    //$$ }
    //$$
    //$$ private record Audit(int home, int quarry, int quarryB, int bot, int peerCarried, int cursor, int coalLeft, int sticksLeft) {
    //$$     int allTorches() {
    //$$         return home + quarry + quarryB + bot + peerCarried + cursor;
    //$$     }
    //$$ }
    //$$
    //$$ private record Result(String name, boolean passed, String detail, int minHome,
    //$$                       ReplenishmentMetrics.Snapshot bot, ReplenishmentMetrics.Snapshot peer) {
    //$$ }
    //$$
    //$$ private record Scenario(String name, int[] homeStacks, int[] quarryStacks, int[] quarryBStacks,
    //$$                         int coal, int sticks, PeerMode peer, int craftCap, long deadlineMs,
    //$$                         Predicate<Audit> done, Verifier verifier) {
    //$$ }
    //$$
    //$$ @FunctionalInterface
    //$$ private interface Verifier {
    //$$     boolean check(Audit audit, int minHome, ReplenishmentSession bot, ReplenishmentSession peer, long elapsedMs);
    //$$ }
    //$$
    //$$ private static final int ARENA_X = 0;
    //$$ private static final int ARENA_Y = 140;
    //$$ private static final int ARENA_Z = 24;
    //$$ private static final BlockPos HOME_POS = new BlockPos(ARENA_X - 5, ARENA_Y, ARENA_Z);
    //$$ private static final BlockPos QUARRY_POS = new BlockPos(ARENA_X + 6, ARENA_Y, ARENA_Z);
    //$$ private static final BlockPos QUARRY_B_POS = new BlockPos(ARENA_X + 6, ARENA_Y, ARENA_Z + 4);
    //$$ private static final String RULE_CMD_NO_CRAFT = "@replenish torch from home to quarry below 32 target 64 reserve 16 interval=1";
    //$$ private static final String RULE_CMD_CRAFT = RULE_CMD_NO_CRAFT + " craft=64";
    //$$ private static final String PEER_ID = "scripted-peer";
    //$$
    //$$ private static void runAll(Minecraft mc, AltoClef mod) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     Path ledgerFile = mc.gameDirectory.toPath().resolve("fixture-courier-claims.txt");
    //$$     System.setProperty("tenorclef.courier.ledger", ledgerFile.toString());
    //$$     Files.deleteIfExists(ledgerFile);
    //$$     buildArena(server);
    //$$     Thread.sleep(600L);
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         AltoClef.getCommandExecutor().execute("@replenish chest home " + HOME_POS.getX() + " " + HOME_POS.getY() + " " + HOME_POS.getZ());
    //$$         AltoClef.getCommandExecutor().execute("@replenish chest quarry " + QUARRY_POS.getX() + " " + QUARRY_POS.getY() + " " + QUARRY_POS.getZ());
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     List<Scenario> scenarios = new ArrayList<>();
    //$$     // 1a. two worksites, two couriers, shared home: both reach 64, reserve intact, nothing delivered twice.
    //$$     scenarios.add(new Scenario("pass1a_two_couriers_two_worksites",
    //$$             new int[]{64, 64, 64}, new int[]{10}, new int[]{20}, 0, 0, PeerMode.OTHER_DEST, 0, 90_000L,
    //$$             a -> a.quarry() == 64 && a.quarryB() == 64 && a.bot() == 0 && a.peerCarried() == 0,
    //$$             (a, minHome, bot, peer, ms) -> a.quarry() == 64 && a.quarryB() == 64 && a.home() == 192 - 54 - 44
    //$$                     && a.bot() == 0 && a.peerCarried() == 0 && a.cursor() == 0 && minHome >= 16));
    //$$     // 1b. one heavily consumed quarry, two couriers: the 64 deficit is fetched once, never twice.
    //$$     scenarios.add(new Scenario("pass1b_two_couriers_one_quarry_no_duplicate",
    //$$             new int[]{64, 64, 64}, new int[]{0}, new int[]{}, 0, 0, PeerMode.SAME_DEST, 0, 90_000L,
    //$$             a -> a.quarry() == 64 && a.bot() == 0 && a.peerCarried() == 0,
    //$$             (a, minHome, bot, peer, ms) -> a.quarry() == 64 && a.home() == 192 - 64 && a.bot() == 0
    //$$                     && a.peerCarried() == 0 && a.cursor() == 0 && minHome >= 16));
    //$$     // 2. source shortage: home surplus is 14, quarry needs 54; courier crafts exactly 40 from coal+sticks nearby.
    //$$     scenarios.add(new Scenario("pass2_shortage_crafts_only_the_shortfall",
    //$$             new int[]{30}, new int[]{10}, new int[]{}, 20, 20, PeerMode.NONE, 64, 120_000L,
    //$$             a -> a.quarry() == 64 && a.bot() == 0,
    //$$             (a, minHome, bot, peer, ms) -> a.quarry() == 64 && a.home() == 16 && a.bot() == 0 && a.cursor() == 0
    //$$                     && minHome >= 16 && bot.metrics().snapshot().itemsCrafted() == 40
    //$$                     && a.coalLeft() == 10 && a.sticksLeft() == 10));
    //$$     // 3. peer disconnects mid-transit after withdrawing the full deficit; its claim expires and the real
    //$$     //    courier covers the verified deficit (peer's torches are gone with it).
    //$$     scenarios.add(new Scenario("pass3_peer_disconnects_claim_expires_courier_finishes",
    //$$             new int[]{64, 64, 64}, new int[]{10}, new int[]{}, 0, 0, PeerMode.DISCONNECTS_AFTER_WITHDRAW, 0, 120_000L,
    //$$             a -> a.quarry() == 64 && a.bot() == 0,
    //$$             (a, minHome, bot, peer, ms) -> a.quarry() == 64 && a.home() == 192 - 54 - 54 && a.bot() == 0
    //$$                     && a.peerCarried() == 54 && minHome >= 16 && ms >= 10_000L
    //$$                     && bot.metrics().snapshot().peerCovered() >= 1
    //$$                     && bot.metrics().snapshot().staleClaimsExpired() >= 1));
    //$$     // F. failure: home at reserve and no craft inputs at all: exact missing inputs, clean backoff, reserve intact.
    //$$     scenarios.add(new Scenario("fail_source_and_inputs_depleted_reports_missing",
    //$$             new int[]{16}, new int[]{10}, new int[]{}, 0, 0, PeerMode.NONE, 64, 40_000L,
    //$$             a -> true,
    //$$             (a, minHome, bot, peer, ms) -> a.home() == 16 && a.quarry() == 10 && a.bot() == 0 && minHome >= 16
    //$$                     && bot.phase() == ReplenishmentSession.Phase.BACKOFF
    //$$                     && bot.lastReport().contains("missing 14 coal, 14 stick")
    //$$                     && bot.metrics().snapshot().acquisitionShortages() == 1));
    //$$
    //$$     List<Result> results = new ArrayList<>();
    //$$     for (Scenario s : scenarios) {
    //$$         results.add(runScenario(mc, server, mod, s));
    //$$     }
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@replenish stop");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     StringBuilder report = new StringBuilder();
    //$$     int passed = 0;
    //$$     int emptyTrips = 0, unnecessary = 0, dupTravel = 0, destChecks = 0, sourceVisits = 0, crafts = 0, peerCovered = 0, stale = 0;
    //$$     int breaches = 0;
    //$$     for (Result r : results) {
    //$$         if (r.passed()) passed++;
    //$$         if (r.minHome() < 16 && !r.name().startsWith("fail_")) breaches++;
    //$$         for (ReplenishmentMetrics.Snapshot m : new ReplenishmentMetrics.Snapshot[]{r.bot(), r.peer()}) {
    //$$             if (m == null) continue;
    //$$             emptyTrips += m.emptyTrips();
    //$$             unnecessary += m.unnecessaryChestOpens();
    //$$             dupTravel += m.duplicateTravel();
    //$$             destChecks += m.destChecks();
    //$$             sourceVisits += m.sourceVisits();
    //$$             crafts += m.craftOperations();
    //$$             peerCovered += m.peerCovered();
    //$$             stale += m.staleClaimsExpired();
    //$$         }
    //$$         String line = "REPLENISH_V2_FIXTURE CASE " + r.name() + " => " + (r.passed() ? "PASS" : "FAIL") + " | " + r.detail();
    //$$         Debug.logHarness(line);
    //$$         report.append(line).append('\n');
    //$$     }
    //$$     String cost = "REPLENISH_V2_FIXTURE COST reserveBreaches=" + breaches + " emptyTrips=" + emptyTrips
    //$$             + " unnecessaryChestOpens=" + unnecessary + " duplicateTravel=" + dupTravel + " destChecks=" + destChecks
    //$$             + " sourceVisits=" + sourceVisits + " craftOperations=" + crafts + " peerCovered=" + peerCovered
    //$$             + " staleClaimsExpired=" + stale;
    //$$     String summary = "REPLENISH_V2_FIXTURE SUMMARY passed=" + passed + "/" + results.size() + " reserveBreaches=" + breaches;
    //$$     Debug.logHarness(cost);
    //$$     Debug.logHarness(summary);
    //$$     report.append(cost).append('\n').append(summary).append('\n');
    //$$     Path out = mc.gameDirectory.toPath().resolve("worksite-replenishment-v2-fixture-report.txt");
    //$$     Files.writeString(out, report.toString());
    //$$     Debug.logHarness("REPLENISH_V2_FIXTURE wrote report: " + out.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static Result runScenario(Minecraft mc, MinecraftServer server, AltoClef mod, Scenario s) throws Exception {
    //$$     CourierClaimLedger ledger = CourierCoordination.sharedLedger();
    //$$     AtomicReference<String> botId = new AtomicReference<>("");
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         botId.set(mod.getPlayer().getName().getString());
    //$$         try {
    //$$             Files.deleteIfExists(mc.gameDirectory.toPath().resolve("altoclef").resolve(ReplenishWorksiteTask.JOURNAL_FILE_NAME));
    //$$         } catch (Exception ignored) {
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     ledger.releaseAll(botId.get());
    //$$     ledger.releaseAll(PEER_ID);
    //$$
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         AABB box = new AABB(ARENA_X - 16, ARENA_Y - 4, ARENA_Z - 16, ARENA_X + 16, ARENA_Y + 12, ARENA_Z + 16);
    //$$         for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof ItemEntity)) {
    //$$             e.discard();
    //$$         }
    //$$         fillChest(level, HOME_POS, s.homeStacks());
    //$$         fillChest(level, QUARRY_POS, s.quarryStacks());
    //$$         fillChest(level, QUARRY_B_POS, s.quarryBStacks());
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         sp.closeContainer();
    //$$         sp.getInventory().clearContent();
    //$$         sp.containerMenu.setCarried(ItemStack.EMPTY);
    //$$         sp.setHealth(sp.getMaxHealth());
    //$$         sp.getFoodData().setFoodLevel(20);
    //$$         sp.teleportTo(ARENA_X + 0.5, ARENA_Y, ARENA_Z + 2.5);
    //$$         sp.inventoryMenu.broadcastChanges();
    //$$         // Crafting supplies lying nearby: ordinary dropped items the acquisition policy picks up.
    //$$         if (s.coal() > 0) {
    //$$             level.addFreshEntity(new ItemEntity(level, ARENA_X + 2.5, ARENA_Y + 0.5, ARENA_Z + 3.5, new ItemStack(Items.COAL, s.coal())));
    //$$         }
    //$$         if (s.sticks() > 0) {
    //$$             level.addFreshEntity(new ItemEntity(level, ARENA_X + 3.5, ARENA_Y + 0.5, ARENA_Z + 3.5, new ItemStack(Items.STICK, s.sticks())));
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(500L);
    //$$
    //$$     // A courier that disconnects mid-transit must already be gone (holding its reservation) when ours starts.
    //$$     ScriptedPeer peer = null;
    //$$     if (s.peer() == PeerMode.DISCONNECTS_AFTER_WITHDRAW) {
    //$$         peer = new ScriptedPeer(server, s.peer());
    //$$         peer.start();
    //$$         long waitUntil = System.currentTimeMillis() + 15_000L;
    //$$         while (!peer.silent() && System.currentTimeMillis() < waitUntil) {
    //$$             Thread.sleep(50L);
    //$$         }
    //$$     }
    //$$     AtomicReference<ReplenishWorksiteTask> taskRef = new AtomicReference<>();
    //$$     long startedAt = System.currentTimeMillis();
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute(s.craftCap() > 0 ? RULE_CMD_CRAFT : RULE_CMD_NO_CRAFT);
    //$$         Task current = mod.getUserTaskChain().getCurrentTask();
    //$$         if (current instanceof ReplenishWorksiteTask rwt) {
    //$$             taskRef.set(rwt);
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     if (peer == null && s.peer() != PeerMode.NONE) {
    //$$         peer = new ScriptedPeer(server, s.peer());
    //$$         peer.start();
    //$$     }
    //$$
    //$$     int minHome = auditServer(server).home();
    //$$     long deadline = startedAt + s.deadlineMs();
    //$$     boolean settled = false;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         Thread.sleep(80L);
    //$$         ReplenishWorksiteTask task = taskRef.get();
    //$$         if (task == null) {
    //$$             break;
    //$$         }
    //$$         Audit live = auditServer(server);
    //$$         if (live.cursor() == 0 && live.home() < minHome) {
    //$$             minHome = live.home();
    //$$         }
    //$$         ReplenishmentSession.Phase ph = task.getSession().phase();
    //$$         boolean botQuiet = ph == ReplenishmentSession.Phase.IDLE_MONITORING || ph == ReplenishmentSession.Phase.BACKOFF
    //$$                 || task.getSession().isTerminal();
    //$$         boolean peerQuiet = peer == null || peer.quiet();
    //$$         if (botQuiet && peerQuiet && s.done().test(live)) {
    //$$             Thread.sleep(1_500L); // confirm nothing else triggers after settling
    //$$             settled = true;
    //$$             break;
    //$$         }
    //$$     }
    //$$     long elapsed = System.currentTimeMillis() - startedAt;
    //$$     ReplenishWorksiteTask task = taskRef.get();
    //$$     Audit audit = auditServer(server);
    //$$     if (audit.cursor() == 0 && audit.home() < minHome) {
    //$$         minHome = audit.home();
    //$$     }
    //$$     ReplenishmentSession botSession = task == null ? null : task.getSession();
    //$$     ReplenishmentMetrics.Snapshot botSnap = botSession == null ? null : botSession.metrics().snapshot();
    //$$     ReplenishmentMetrics.Snapshot peerSnap = peer == null ? null : peer.session().metrics().snapshot();
    //$$     boolean ok = settled && botSession != null
    //$$             && s.verifier().check(audit, minHome, botSession, peer == null ? null : peer.session(), elapsed);
    //$$     String detail = "settled=" + settled + " elapsedMs=" + elapsed + " audit=" + audit + " minHome=" + minHome
    //$$             + " botPhase=" + (botSession == null ? "-" : botSession.phase())
    //$$             + " bot[" + (botSnap == null ? "-" : botSnap.summary()) + "]"
    //$$             + (peerSnap == null ? "" : " peer[" + peerSnap.summary() + "]")
    //$$             + " botReport='" + (botSession == null ? "-" : botSession.lastReport()) + "'";
    //$$     if (peer != null) {
    //$$         peer.shutdown();
    //$$     }
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         StorageHelper.closeScreen();
    //$$         return null;
    //$$     }).get();
    //$$     ledger.releaseAll(botId.get());
    //$$     ledger.releaseAll(PEER_ID);
    //$$     return new Result(s.name(), ok, detail, minHome, botSnap, peerSnap);
    //$$ }
    //$$
    //$$ /**
    //$$  * Second courier: the real policy ({@link ReplenishmentSession} + {@link CourierCoordination}) against the shared
    //$$  * ledger, with walking replaced by a sleep and chest transfers done server-side.
    //$$  */
    //$$ private static final class ScriptedPeer extends Thread {
    //$$     private final MinecraftServer server;
    //$$     private final PeerMode mode;
    //$$     private final ReplenishmentSession session;
    //$$     private volatile boolean stop = false;
    //$$     private volatile boolean silent = false;
    //$$     private volatile boolean quiet = false;
    //$$     private int inv = 0;
    //$$
    //$$     ScriptedPeer(MinecraftServer server, PeerMode mode) {
    //$$         super("ScriptedPeerCourier");
    //$$         setDaemon(true);
    //$$         this.server = server;
    //$$         this.mode = mode;
    //$$         BlockPos dest = mode == PeerMode.OTHER_DEST ? QUARRY_B_POS : QUARRY_POS;
    //$$         String destName = mode == PeerMode.OTHER_DEST ? "quarry_b" : "quarry";
    //$$         ReplenishmentRule rule = new ReplenishmentRule("torch", "home", destName, 32, 64, 16, 64, 1_000L, 0);
    //$$         CourierCoordination coord = new CourierCoordination(CourierCoordination.sharedLedger(), PEER_ID, "torch",
    //$$                 ReplenishWorksiteTask.chestKeyFor(Dimension.OVERWORLD, HOME_POS),
    //$$                 ReplenishWorksiteTask.chestKeyFor(Dimension.OVERWORLD, dest));
    //$$         this.session = new ReplenishmentSession(rule, null, coord);
    //$$         this.destPos = dest;
    //$$     }
    //$$
    //$$     private final BlockPos destPos;
    //$$
    //$$     ReplenishmentSession session() {
    //$$         return session;
    //$$     }
    //$$
    //$$     boolean quiet() {
    //$$         return quiet || silent;
    //$$     }
    //$$
    //$$     boolean silent() {
    //$$         return silent;
    //$$     }
    //$$
    //$$     int carried() {
    //$$         return inv;
    //$$     }
    //$$
    //$$     void shutdown() {
    //$$         stop = true;
    //$$         try {
    //$$             join(5_000L); // a late iteration must not leave a claim behind for the next case
    //$$         } catch (InterruptedException ignored) {
    //$$             Thread.currentThread().interrupt();
    //$$         }
    //$$         PEER_CARRIED.set(0);
    //$$     }
    //$$
    //$$     @Override
    //$$     public void run() {
    //$$         try {
    //$$             session.reconcileOnStartOrResume(0, System.currentTimeMillis());
    //$$             while (!stop) {
    //$$                 if (silent) {
    //$$                     Thread.sleep(100L);
    //$$                     continue;
    //$$                 }
    //$$                 long now = System.currentTimeMillis();
    //$$                 session.tickScheduler(now, inv);
    //$$                 ReplenishmentSession.Phase ph = session.phase();
    //$$                 quiet = ph == ReplenishmentSession.Phase.IDLE_MONITORING || ph == ReplenishmentSession.Phase.BACKOFF
    //$$                         || session.isTerminal();
    //$$                 switch (ph) {
    //$$                     case CHECK_DEST, DELIVER_DEST -> {
    //$$                         Thread.sleep(700L); // "walk" to the quarry
    //$$                         destVisit();
    //$$                     }
    //$$                     case WITHDRAW_SOURCE, RETURN_SURPLUS -> {
    //$$                         Thread.sleep(700L); // "walk" home
    //$$                         sourceVisit(ph == ReplenishmentSession.Phase.RETURN_SURPLUS);
    //$$                         if (mode == PeerMode.DISCONNECTS_AFTER_WITHDRAW && inv > 0) {
    //$$                             silent = true; // disconnects mid-transit: no further ticks, no heartbeats
    //$$                             PEER_CARRIED.set(inv);
    //$$                         }
    //$$                     }
    //$$                     default -> Thread.sleep(150L);
    //$$                 }
    //$$             }
    //$$         } catch (Exception e) {
    //$$             Debug.logHarness("REPLENISH_V2_FIXTURE peer died: " + e);
    //$$         }
    //$$     }
    //$$
    //$$     private void destVisit() throws Exception {
    //$$         long now = System.currentTimeMillis();
    //$$         int[] counts = server.submit(() -> new int[]{countChestTorches(server.overworld(), destPos)}).get();
    //$$         ReplenishmentSession.ScreenPlan plan = session.onDestinationOpened(counts[0], 27 * 64 - counts[0], inv, now);
    //$$         int moved = 0;
    //$$         if (plan.kind() == ReplenishmentSession.ScreenActionKind.DEPOSIT) {
    //$$             moved = server.submit(() -> putTorches(server.overworld(), destPos, plan.exactAmount())).get();
    //$$             inv -= moved;
    //$$         }
    //$$         int after = server.submit(() -> countChestTorches(server.overworld(), destPos)).get();
    //$$         session.onDestinationVisitFinished(counts[0], after, moved, 27 * 64 - after, inv, System.currentTimeMillis());
    //$$     }
    //$$
    //$$     private void sourceVisit(boolean isReturn) throws Exception {
    //$$         long now = System.currentTimeMillis();
    //$$         int before = server.submit(() -> countChestTorches(server.overworld(), HOME_POS)).get();
    //$$         ReplenishmentSession.ScreenPlan plan = session.onSourceOpened(before, 27 * 64 - before, 36 * 64 - inv, inv, now);
    //$$         int moved = 0;
    //$$         if (plan.kind() == ReplenishmentSession.ScreenActionKind.WITHDRAW) {
    //$$             moved = server.submit(() -> takeTorches(server.overworld(), HOME_POS, plan.exactAmount())).get();
    //$$             inv += moved;
    //$$         } else if (plan.kind() == ReplenishmentSession.ScreenActionKind.DEPOSIT) {
    //$$             moved = server.submit(() -> putTorches(server.overworld(), HOME_POS, plan.exactAmount())).get();
    //$$             inv -= moved;
    //$$         }
    //$$         int after = server.submit(() -> countChestTorches(server.overworld(), HOME_POS)).get();
    //$$         session.onSourceVisitFinished(before, after, moved, isReturn, 36 * 64 - inv, inv, System.currentTimeMillis());
    //$$     }
    //$$ }
    //$$
    //$$ /** Torches the scripted peer still holds (it vanished with them); counted in the conservation audit. */
    //$$ private static final java.util.concurrent.atomic.AtomicInteger PEER_CARRIED = new java.util.concurrent.atomic.AtomicInteger();
    //$$
    //$$ private static void buildArena(MinecraftServer server) throws Exception {
    //$$     server.submit(() -> {
    //$$         server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$         ServerLevel level = server.overworld();
    //$$         for (int dx = -8; dx <= 8; dx++) {
    //$$             for (int dz = -6; dz <= 8; dz++) {
    //$$                 level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y - 1, ARENA_Z + dz), Blocks.STONE.defaultBlockState());
    //$$                 for (int dy = 0; dy <= 5; dy++) {
    //$$                     level.setBlockAndUpdate(new BlockPos(ARENA_X + dx, ARENA_Y + dy, ARENA_Z + dz), Blocks.AIR.defaultBlockState());
    //$$                 }
    //$$             }
    //$$         }
    //$$         for (BlockPos p : new BlockPos[]{HOME_POS, QUARRY_POS, QUARRY_B_POS}) {
    //$$             level.setBlockAndUpdate(p, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH));
    //$$         }
    //$$         return null;
    //$$     }).get();
    //$$ }
    //$$
    //$$ private static void fillChest(ServerLevel level, BlockPos pos, int[] torchStacks) {
    //$$     BlockEntity be = level.getBlockEntity(pos);
    //$$     if (!(be instanceof ChestBlockEntity chest)) {
    //$$         throw new IllegalStateException("Expected ChestBlockEntity at " + pos);
    //$$     }
    //$$     chest.clearContent();
    //$$     for (int i = 0; i < torchStacks.length && i < chest.getContainerSize(); i++) {
    //$$         if (torchStacks[i] > 0) {
    //$$             chest.setItem(i, new ItemStack(Items.TORCH, torchStacks[i]));
    //$$         }
    //$$     }
    //$$     chest.setChanged();
    //$$ }
    //$$
    //$$ private static int countChestTorches(ServerLevel level, BlockPos pos) {
    //$$     BlockEntity be = level.getBlockEntity(pos);
    //$$     if (!(be instanceof ChestBlockEntity chest)) {
    //$$         return -1;
    //$$     }
    //$$     int total = 0;
    //$$     for (int i = 0; i < chest.getContainerSize(); i++) {
    //$$         ItemStack st = chest.getItem(i);
    //$$         if (!st.isEmpty() && st.is(Items.TORCH)) {
    //$$             total += st.getCount();
    //$$         }
    //$$     }
    //$$     return total;
    //$$ }
    //$$
    //$$ /** Removes up to {@code n} torches from a chest (server thread). Returns how many were removed. */
    //$$ private static int takeTorches(ServerLevel level, BlockPos pos, int n) {
    //$$     ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(pos);
    //$$     int left = n;
    //$$     for (int i = chest.getContainerSize() - 1; i >= 0 && left > 0; i--) {
    //$$         ItemStack st = chest.getItem(i);
    //$$         if (!st.isEmpty() && st.is(Items.TORCH)) {
    //$$             int take = Math.min(left, st.getCount());
    //$$             st.shrink(take);
    //$$             left -= take;
    //$$             if (st.isEmpty()) {
    //$$                 chest.setItem(i, ItemStack.EMPTY);
    //$$             }
    //$$         }
    //$$     }
    //$$     chest.setChanged();
    //$$     return n - left;
    //$$ }
    //$$
    //$$ /** Inserts up to {@code n} torches into a chest (server thread). Returns how many fit. */
    //$$ private static int putTorches(ServerLevel level, BlockPos pos, int n) {
    //$$     ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(pos);
    //$$     int left = n;
    //$$     for (int i = 0; i < chest.getContainerSize() && left > 0; i++) {
    //$$         ItemStack st = chest.getItem(i);
    //$$         if (st.isEmpty()) {
    //$$             int put = Math.min(left, 64);
    //$$             chest.setItem(i, new ItemStack(Items.TORCH, put));
    //$$             left -= put;
    //$$         } else if (st.is(Items.TORCH) && st.getCount() < 64) {
    //$$             int put = Math.min(left, 64 - st.getCount());
    //$$             st.grow(put);
    //$$             left -= put;
    //$$         }
    //$$     }
    //$$     chest.setChanged();
    //$$     return n - left;
    //$$ }
    //$$
    //$$ private static Audit auditServer(MinecraftServer server) throws Exception {
    //$$     return server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         int home = countChestTorches(level, HOME_POS);
    //$$         int quarry = countChestTorches(level, QUARRY_POS);
    //$$         int quarryB = countChestTorches(level, QUARRY_B_POS);
    //$$         ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
    //$$         int bot = 0;
    //$$         int coal = 0;
    //$$         int sticks = 0;
    //$$         for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
    //$$             ItemStack s = sp.getInventory().getItem(i);
    //$$             if (s.isEmpty()) continue;
    //$$             if (s.is(Items.TORCH)) bot += s.getCount();
    //$$             if (s.is(Items.COAL)) coal += s.getCount();
    //$$             if (s.is(Items.STICK)) sticks += s.getCount();
    //$$         }
    //$$         AABB box = new AABB(ARENA_X - 16, ARENA_Y - 4, ARENA_Z - 16, ARENA_X + 16, ARENA_Y + 12, ARENA_Z + 16);
    //$$         for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof ItemEntity)) {
    //$$             ItemStack st = ((ItemEntity) e).getItem();
    //$$             if (st.is(Items.COAL)) coal += st.getCount();
    //$$             if (st.is(Items.STICK)) sticks += st.getCount();
    //$$             if (st.is(Items.TORCH)) bot += st.getCount();
    //$$         }
    //$$         ItemStack carried = sp.containerMenu.getCarried();
    //$$         int cursor = carried.isEmpty() ? 0 : carried.getCount();
    //$$         return new Audit(home, quarry, quarryB, bot, PEER_CARRIED.get(), cursor, coal, sticks);
    //$$     }).get();
    //$$ }
    //#endif
}

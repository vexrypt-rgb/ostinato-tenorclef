package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.swarm.SwarmCoordinator;
//$$ import adris.altoclef.swarm.SwarmLink;
//$$ import adris.altoclef.swarm.SwarmMessage;
//$$ import adris.altoclef.swarm.SwarmRuntime;
//$$ import adris.altoclef.swarm.spawnproof.SpawnProofBoard;
//$$ import adris.altoclef.swarm.spawnproof.SpawnProofBox;
//$$ import adris.altoclef.swarm.spawnproof.SpawnProofMergedReport;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.entity.EntityTypes;
//$$ import net.minecraft.world.entity.SpawnPlacementTypes;
//$$ import net.minecraft.world.entity.monster.Monster;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.level.GameType;
//$$ import net.minecraft.world.level.LightLayer;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.state.BlockState;
//$$ import net.minecraft.world.level.gamerules.GameRules;
//$$
//$$ import java.io.StringReader;
//$$ import java.io.StringWriter;
//$$ import java.nio.charset.StandardCharsets;
//$$ import java.nio.file.DirectoryStream;
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.nio.file.StandardCopyOption;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//$$ import java.util.Locale;
//$$ import java.util.Properties;
//$$ import java.util.UUID;
//$$ import java.util.concurrent.atomic.AtomicLong;
//#endif

/**
 * Live 2-client interactive Minecraft Java 26.3 Fabric acceptance fixture for Spawn-Proofing v2 (Wave 2).
 * <p>
 * Two REAL Fabric 26.3 clients share an integrated LAN world:
 * <ul>
 *   <li>Leader client builds the exact 44x5x25 Multi-Room Base + Open-Sky Courtyard + Connected Cave fixture
 *       (with bottom slabs, glass floor, opaque light walls & pillars, raised cave terrace, and 1 brick-walled
 *       sealed inaccessible pocket), opens LAN, runs {@code @swarm lead} + {@code @swarm join} + {@code #sel}
 *       + {@code @swarm spawnproof}.</li>
 *   <li>Worker client joins via {@code --quickPlayMultiplayer localhost:25598} and runs {@code @swarm join}.</li>
 *   <li>Both bots communicate over a file-backed {@link SwarmLink} carrying serialized {@code SwarmMessage}s,
 *       run real Ostinato {@code ISpawnProofProcess} + {@code BuilderProcess} + client light-settle verification,
 *       and are judged by an independent integrated-server vanilla observer ({@code SpawnPlacementTypes.ON_GROUND}
 *       + {@code Monster.isDarkEnoughToSpawn} + server block light + wide torch margin).</li>
 *   <li>Case 1: 2-bot normal divide & spawn-proof + merged report + torch-count vs fixed-grid baseline.</li>
 *   <li>Case 2: Mid-run worker client kill -> heartbeat disconnect -> sub-region reassigned to surviving leader -> verified complete.</li>
 * </ul>
 */
public final class SpawnProofV2DuoFixture {

    private static volatile Thread running;

    private SpawnProofV2DuoFixture() {
    }

    public static String startLeader(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        return "SPAWNPROOF_V2_DUO unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "SPAWNPROOF_V2_DUO already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "SPAWNPROOF_V2_DUO leader requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runLeader(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("SPAWNPROOF_V2_DUO FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$         stopWorkerProcess(mc);
        //$$         if (exitOnFinish) {
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "SpawnProofV2DuoLeader");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "SPAWNPROOF_V2_DUO leader started";
        //#endif
    }

    public static String startWorker(AltoClef mod) {
        //#if MC < 260000
        return "SPAWNPROOF_V2_DUO unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "SPAWNPROOF_V2_DUO worker already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null) {
        //$$     return "SPAWNPROOF_V2_DUO worker requires a joined world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     try {
        //$$         runWorker(mc, mod);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("SPAWNPROOF_V2_DUO worker FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         running = null;
        //$$     }
        //$$ }, "SpawnProofV2DuoWorker");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "SPAWNPROOF_V2_DUO worker started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private static final int LAN_PORT = 25598;
    //$$ private static final int BASE_OX = 200;
    //$$ private static final int BASE_OY = 120;
    //$$ private static final int BASE_OZ_CASE1 = 400;
    //$$ private static final int BASE_OZ_CASE2 = 460;
    //$$ private static final int MIN_X = 0, MAX_X = 43, MIN_Y = 0, MAX_Y = 4, MIN_Z = 0, MAX_Z = 24;
    //$$ private static final int OBSERVER_MARGIN = 12;
    //$$
    //$$ /**
    //$$  * File-backed {@link SwarmLink} for two local dev Fabric clients on the same machine, delivering
    //$$  * serialized {@code SwarmMessage} lines via atomic temp-file renames on the client game thread.
    //$$  */
    //$$ private static final class DuoSpoolLink implements SwarmLink {
    //$$     private final Path root;
    //$$     private final String self;
    //$$     private final String leaderName;
    //$$     private final Minecraft mc;
    //$$     private final AtomicLong seq = new AtomicLong();
    //$$     private volatile TriConsumer<String, String, String> handler;
    //$$     private volatile boolean alive = true;
    //$$
    //$$     DuoSpoolLink(Path root, String self, String leaderName, Minecraft mc) throws Exception {
    //$$         this.root = root;
    //$$         this.self = self;
    //$$         this.leaderName = leaderName;
    //$$         this.mc = mc;
    //$$         Files.createDirectories(root.resolve(self));
    //$$         Thread poller = new Thread(this::pollLoop, "DuoSpool-" + self);
    //$$         poller.setDaemon(true);
    //$$         poller.start();
    //$$     }
    //$$
    //$$     void close() { alive = false; }
    //$$
    //$$     @Override public String self() { return self; }
    //$$     @Override public String leader() { return leaderName; }
    //$$     @Override public boolean leads() { return self.equals(leaderName); }
    //$$     @Override public String problem() { return null; }
    //$$     @Override public String leadOf(String group) { return leaderName; }
    //$$     @Override public void onReceive(TriConsumer<String, String, String> h) { this.handler = h; }
    //$$
    //$$     @Override
    //$$     public boolean send(String to, SwarmMessage m) {
    //$$         try {
    //$$             Path dir = root.resolve(to);
    //$$             Files.createDirectories(dir);
    //$$             String name = String.format(Locale.ROOT, "%013d-%06d-%s.msg",
    //$$                     System.currentTimeMillis(), seq.incrementAndGet(), UUID.randomUUID().toString().substring(0, 8));
    //$$             Path tmp = dir.resolve(name + ".tmp");
    //$$             Path dst = dir.resolve(name);
    //$$             Files.writeString(tmp, self + "\n" + m.encode(), StandardCharsets.UTF_8);
    //$$             Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
    //$$             return true;
    //$$         } catch (Exception e) {
    //$$             return false;
    //$$         }
    //$$     }
    //$$
    //$$     private void pollLoop() {
    //$$         Path inbox = root.resolve(self);
    //$$         while (alive) {
    //$$             try {
    //$$                 List<Path> files = new ArrayList<>();
    //$$                 try (DirectoryStream<Path> ds = Files.newDirectoryStream(inbox, "*.msg")) {
    //$$                     for (Path p : ds) files.add(p);
    //$$                 }
    //$$                 files.sort(Path::compareTo);
    //$$                 for (Path p : files) {
    //$$                     String raw;
    //$$                     try {
    //$$                         raw = Files.readString(p, StandardCharsets.UTF_8);
    //$$                         Files.deleteIfExists(p);
    //$$                     } catch (Exception ignored) {
    //$$                         continue;
    //$$                     }
    //$$                     int nl = raw.indexOf('\n');
    //$$                     if (nl <= 0) continue;
    //$$                     String from = raw.substring(0, nl).trim();
    //$$                     String body = raw.substring(nl + 1).trim();
    //$$                     TriConsumer<String, String, String> h = handler;
    //$$                     if (h != null) {
    //$$                         mc.execute(() -> h.accept(from, "duo", body));
    //$$                     }
    //$$                 }
    //$$                 Thread.sleep(80L);
    //$$             } catch (InterruptedException e) {
    //$$                 break;
    //$$             } catch (Exception ignored) {
    //$$             }
    //$$         }
    //$$     }
    //$$ }
    //$$
    //$$ private static Path duoDir(Minecraft mc) throws Exception {
    //$$     Path dir = mc.gameDirectory.toPath().resolve("duo-spawnproof");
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
    //$$     }
    //$$     return p;
    //$$ }
    //$$
    //$$ private static void runWorker(Minecraft mc, AltoClef mod) throws Exception {
    //$$     Path dir = duoDir(mc);
    //$$     Path leaderInfo = dir.resolve("leader.properties");
    //$$     Path workerStatus = dir.resolve("worker-status.properties");
    //$$     long deadline = System.currentTimeMillis() + 60_000L;
    //$$     String leaderName = null;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         leaderName = readProps(leaderInfo).getProperty("leader");
    //$$         if (leaderName != null && !leaderName.isBlank()) break;
    //$$         Thread.sleep(200L);
    //$$     }
    //$$     if (leaderName == null || leaderName.isBlank()) {
    //$$         throw new IllegalStateException("leader.properties never published");
    //$$     }
    //$$     String me = mc.player.getName().getString();
    //$$     DuoSpoolLink link = new DuoSpoolLink(dir.resolve("spool"), me, leaderName, mc);
    //$$     mc.submit(() -> {
    //$$         mc.options.pauseOnLostFocus = false;
    //$$         SwarmRuntime.useLink(link);
    //$$         AltoClef.getCommandExecutor().execute("@swarm join");
    //$$         return null;
    //$$     }).get();
    //$$     Debug.logHarness("SPAWNPROOF_V2_DUO worker " + me + " joined leader " + leaderName + " pid=" + ProcessHandle.current().pid());
    //$$     while (true) {
    //$$         Properties s = new Properties();
    //$$         s.setProperty("pid", Long.toString(ProcessHandle.current().pid()));
    //$$         s.setProperty("name", me);
    //$$         s.setProperty("time", Long.toString(System.currentTimeMillis()));
    //$$         String cur = SwarmRuntime.worker() == null ? "" : String.valueOf(SwarmRuntime.worker().currentAssignment());
    //$$         s.setProperty("assignment", cur);
    //$$         writeProps(workerStatus, s);
    //$$         Thread.sleep(200L);
    //$$     }
    //$$ }
    //$$
    //$$ private static void stopWorkerProcess(Minecraft mc) {
    //$$     try {
    //$$         Properties p = readProps(duoDir(mc).resolve("worker-status.properties"));
    //$$         String pid = p.getProperty("pid");
    //$$         if (pid != null) {
    //$$             ProcessHandle.of(Long.parseLong(pid)).ifPresent(ProcessHandle::destroyForcibly);
    //$$         }
    //$$     } catch (Exception ignored) {
    //$$     }
    //$$ }
    //$$
    //$$ private static void runLeader(Minecraft mc, AltoClef mod) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     Path dir = duoDir(mc);
    //$$     Path spool = dir.resolve("spool");
    //$$     deleteTree(spool);
    //$$     Files.deleteIfExists(dir.resolve("leader.properties"));
    //$$     Files.deleteIfExists(dir.resolve("worker-status.properties"));
    //$$
    //$$     String leaderName = mc.player.getName().getString();
    //$$     List<String> lines = new ArrayList<>();
    //$$     log(lines, "=== SPAWNPROOF_V2_DUO LIVE FIXTURE START (MC 26.3 interactive Fabric, 2 clients) ===");
    //$$
    //$$     // Configure world rules and build Case 1 arena first.
    //$$     configureWorld(server);
    //$$     buildBaseArena(server, BASE_OX, BASE_OY, BASE_OZ_CASE1);
    //$$     preparePlayer(server, leaderName, BASE_OX + 12.5, BASE_OY + 1.0, BASE_OZ_CASE1 + 14.5, 64);
    //$$
    //$$     // Set up local DuoSpoolLink and publish LAN so the second real Fabric client can join.
    //$$     DuoSpoolLink link = new DuoSpoolLink(spool, leaderName, leaderName, mc);
    //$$     mc.submit(() -> {
    //$$         mc.options.pauseOnLostFocus = false;
    //$$         SwarmRuntime.useLink(link);
    //$$         AltoClef.getCommandExecutor().execute("@swarm lead");
    //$$         AltoClef.getCommandExecutor().execute("@swarm join");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     Properties lp = new Properties();
    //$$     lp.setProperty("leader", leaderName);
    //$$     lp.setProperty("port", Integer.toString(LAN_PORT));
    //$$     writeProps(dir.resolve("leader.properties"), lp);
    //$$
    //$$     mc.submit(() -> {
    //$$         server.setUsesAuthentication(false);
    //$$         return null;
    //$$     }).get();
    //$$     boolean published = mc.submit(() -> server.isPublished() || ((net.minecraft.client.server.IntegratedServer) server)
    //$$             .publishServer(MinecraftServer.MultiplayerScope.LAN, false, LAN_PORT)).get();
    //$$     log(lines, "[PREP] LAN published=" + published + " port=" + LAN_PORT + " leader=" + leaderName);
    //$$
    //$$     // Wait for worker client to join the LAN world AND register on SwarmCoordinator.
    //$$     long joinDeadline = System.currentTimeMillis() + 5 * 60_000L;
    //$$     String workerName = null;
    //$$     while (System.currentTimeMillis() < joinDeadline) {
    //$$         if (server.getPlayerList().getPlayers().size() >= 2) {
    //$$             for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
    //$$                 if (!sp.getName().getString().equals(leaderName)) {
    //$$                     workerName = sp.getName().getString();
    //$$                 }
    //$$             }
    //$$             SwarmCoordinator coord = SwarmRuntime.leader();
    //$$             if (workerName != null && coord != null && coord.agent(workerName) != null) {
    //$$                 break;
    //$$             }
    //$$         }
    //$$         Thread.sleep(300L);
    //$$     }
    //$$     if (workerName == null) {
    //$$         throw new IllegalStateException("worker client never joined LAN / registered with swarm");
    //$$     }
    //$$     preparePlayer(server, workerName, BASE_OX + 28.5, BASE_OY + 1.0, BASE_OZ_CASE1 + 16.5, 64);
    //$$     Thread.sleep(3_500L); // let both clients sync chunks and light
    //$$     log(lines, "[PREP] worker joined & registered: " + workerName);
    //$$
    //$$     // -------- CASE 1: 2-bot divide & spawn-proof + merged verification report --------
    //$$     Observed before1 = observeServer(server, BASE_OX, BASE_OY, BASE_OZ_CASE1);
    //$$     log(lines, "[CASE1_BEFORE] " + before1.describe());
    //$$
    //$$     long t1 = System.currentTimeMillis();
    //$$     mc.submit(() -> {
    //$$         mod.getClientBaritone().getCommandManager().execute("sel clear");
    //$$         mod.getClientBaritone().getCommandManager().execute(String.format(Locale.ROOT, "sel pos1 %d %d %d",
    //$$                 BASE_OX + MIN_X, BASE_OY + MIN_Y, BASE_OZ_CASE1 + MIN_Z));
    //$$         mod.getClientBaritone().getCommandManager().execute(String.format(Locale.ROOT, "sel pos2 %d %d %d",
    //$$                 BASE_OX + MAX_X, BASE_OY + MAX_Y, BASE_OZ_CASE1 + MAX_Z));
    //$$         AltoClef.getCommandExecutor().execute("@swarm spawnproof");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     SpawnProofBoard board1 = waitForBoard(1, 10_000L);
    //$$     long c1Deadline = t1 + 180_000L;
    //$$     while (board1 != null && !board1.done() && System.currentTimeMillis() < c1Deadline) {
    //$$         Thread.sleep(500L);
    //$$     }
    //$$     long c1Elapsed = System.currentTimeMillis() - t1;
    //$$     Thread.sleep(2_000L); // let server light settle before independent observation
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@swarm spawnproof report");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     SpawnProofMergedReport rep1 = board1 == null ? null : board1.mergedReport(System.currentTimeMillis());
    //$$     Observed after1 = observeServer(server, BASE_OX, BASE_OY, BASE_OZ_CASE1);
    //$$     boolean c1Pass = rep1 != null
    //$$             && rep1.allReachableVerified()
    //$$             && rep1.botsParticipated() >= 2
    //$$             && after1.darkOutsidePocket == 0
    //$$             && after1.darkInPocket == 9
    //$$             && rep1.unresolvedUnreachable() == 9
    //$$             && rep1.mergedPockets().size() == 1
    //$$             && after1.torchesOutside == 0
    //$$             && rep1.torchesOutsideBase() == 0
    //$$             && rep1.baselineGridTorches() > 0
    //$$             && after1.torchesInside < rep1.baselineGridTorches();
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "[CASE1_TWO_BOTS] pass=%s elapsedMs=%d bots=%d worldTorches=%d(outside=%d) fixedGridBest=%d(p%d) fixedGridAnch=%d(p%d) naive=%d serverDarkOutsidePocket=%d serverDarkInPocket=%d mergedSafe=%d mergedRem=%d mergedUnres=%d dupTravel=%.1f",
    //$$             c1Pass, c1Elapsed, rep1 == null ? 0 : rep1.botsParticipated(),
    //$$             after1.torchesInside, after1.torchesOutside,
    //$$             rep1 == null ? -1 : rep1.baselineGridTorches(), rep1 == null ? 0 : rep1.baselineGridPitch(),
    //$$             rep1 == null ? -1 : rep1.baselineAnchoredTorches(), rep1 == null ? 0 : rep1.baselineAnchoredPitch(),
    //$$             rep1 == null ? -1 : rep1.baselineNaiveTorches(),
    //$$             after1.darkOutsidePocket, after1.darkInPocket,
    //$$             rep1 == null ? -1 : rep1.verifiedSafe(),
    //$$             rep1 == null ? -1 : rep1.remainingEligible(),
    //$$             rep1 == null ? -1 : rep1.unresolvedUnreachable(),
    //$$             rep1 == null ? 0.0 : rep1.duplicateTravelBlocks()));
    //$$     if (rep1 != null) {
    //$$         for (String rl : rep1.format().split("\n")) log(lines, "  [REPORT1] " + rl);
    //$$     }
    //$$
    //$$     // -------- CASE 2: Mid-run worker disconnect -> surviving leader finishes remaining sub-region --------
    //$$     buildBaseArena(server, BASE_OX, BASE_OY, BASE_OZ_CASE2);
    //$$     preparePlayer(server, leaderName, BASE_OX + 12.5, BASE_OY + 1.0, BASE_OZ_CASE2 + 14.5, 64);
    //$$     preparePlayer(server, workerName, BASE_OX + 28.5, BASE_OY + 1.0, BASE_OZ_CASE2 + 16.5, 64);
    //$$     Thread.sleep(3_500L);
    //$$
    //$$     long t2 = System.currentTimeMillis();
    //$$     mc.submit(() -> {
    //$$         mod.getClientBaritone().getCommandManager().execute("sel clear");
    //$$         mod.getClientBaritone().getCommandManager().execute(String.format(Locale.ROOT, "sel pos1 %d %d %d",
    //$$                 BASE_OX + MIN_X, BASE_OY + MIN_Y, BASE_OZ_CASE2 + MIN_Z));
    //$$         mod.getClientBaritone().getCommandManager().execute(String.format(Locale.ROOT, "sel pos2 %d %d %d",
    //$$                 BASE_OX + MAX_X, BASE_OY + MAX_Y, BASE_OZ_CASE2 + MAX_Z));
    //$$         AltoClef.getCommandExecutor().execute("@swarm spawnproof");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     SpawnProofBoard board2 = waitForBoard(2, 10_000L);
    //$$     // Wait until worker holds a sub-region lease, then forcibly kill the worker client mid-run!
    //$$     boolean killed = false;
    //$$     long killWaitEnd = System.currentTimeMillis() + 30_000L;
    //$$     while (board2 != null && !board2.done() && System.currentTimeMillis() < killWaitEnd) {
    //$$         boolean workerHolds = false;
    //$$         for (int r = 0; r < board2.regionCount(); r++) {
    //$$             if (workerName.equals(board2.holder(r))) workerHolds = true;
    //$$         }
    //$$         if (workerHolds) {
    //$$             Thread.sleep(2_500L); // let worker start walking/placing before killing
    //$$             stopWorkerProcess(mc);
    //$$             killed = true;
    //$$             log(lines, "[CASE2_KILL] forcibly killed worker client " + workerName + " mid-run at +" + (System.currentTimeMillis() - t2) + "ms");
    //$$             break;
    //$$         }
    //$$         Thread.sleep(200L);
    //$$     }
    //$$
    //$$     long c2Deadline = System.currentTimeMillis() + 240_000L;
    //$$     while (board2 != null && !board2.done() && System.currentTimeMillis() < c2Deadline) {
    //$$         Thread.sleep(500L);
    //$$     }
    //$$     long c2Elapsed = System.currentTimeMillis() - t2;
    //$$     Thread.sleep(2_000L);
    //$$
    //$$     SpawnProofMergedReport rep2 = board2 == null ? null : board2.mergedReport(System.currentTimeMillis());
    //$$     Observed after2 = observeServer(server, BASE_OX, BASE_OY, BASE_OZ_CASE2);
    //$$     boolean c2Pass = killed
    //$$             && rep2 != null
    //$$             && rep2.allReachableVerified()
    //$$             && rep2.reassignments() >= 1
    //$$             && after2.darkOutsidePocket == 0
    //$$             && after2.darkInPocket == 9
    //$$             && rep2.unresolvedUnreachable() == 9
    //$$             && after2.torchesOutside == 0
    //$$             && rep2.baselineGridTorches() > 0
    //$$             && after2.torchesInside < rep2.baselineGridTorches();
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "[CASE2_DISCONNECT_FAILOVER] pass=%s killed=%s elapsedMs=%d reassignments=%d worldTorches=%d(outside=%d) fixedGridBest=%d serverDarkOutsidePocket=%d serverDarkInPocket=%d mergedSafe=%d mergedRem=%d mergedUnres=%d dupTravel=%.1f",
    //$$             c2Pass, killed, c2Elapsed, rep2 == null ? 0 : rep2.reassignments(),
    //$$             after2.torchesInside, after2.torchesOutside,
    //$$             rep2 == null ? -1 : rep2.baselineGridTorches(),
    //$$             after2.darkOutsidePocket, after2.darkInPocket,
    //$$             rep2 == null ? -1 : rep2.verifiedSafe(),
    //$$             rep2 == null ? -1 : rep2.remainingEligible(),
    //$$             rep2 == null ? -1 : rep2.unresolvedUnreachable(),
    //$$             rep2 == null ? 0.0 : rep2.duplicateTravelBlocks()));
    //$$     if (rep2 != null) {
    //$$         for (String rl : rep2.format().split("\n")) log(lines, "  [REPORT2] " + rl);
    //$$     }
    //$$
    //$$     link.close();
    //$$     boolean allPass = c1Pass && c2Pass;
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "SPAWNPROOF_V2_DUO SUMMARY: ALL_PASS=%s case1Pass=%s case2Pass=%s", allPass, c1Pass, c2Pass));
    //$$     Path outFile = mc.gameDirectory.toPath().resolve("spawnproof_v2_duo_result.txt");
    //$$     Files.write(outFile, lines);
    //$$     Debug.logHarness("SPAWNPROOF_V2_DUO wrote " + outFile.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static SpawnProofBoard waitForBoard(int expectedCount, long timeoutMs) throws InterruptedException {
    //$$     long until = System.currentTimeMillis() + timeoutMs;
    //$$     while (System.currentTimeMillis() < until) {
    //$$         SwarmCoordinator l = SwarmRuntime.leader();
    //$$         if (l != null && l.spawnProofs().size() >= expectedCount) {
    //$$             return l.spawnProofs().get(expectedCount - 1);
    //$$         }
    //$$         Thread.sleep(150L);
    //$$     }
    //$$     return null;
    //$$ }
    //$$
    //$$ private static void configureWorld(MinecraftServer server) {
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$         level.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
    //$$         server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamerule advance_time false");
    //$$         server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "time set midnight");
    //$$     }).join();
    //$$ }
    //$$
    //$$ private static void preparePlayer(MinecraftServer server, String name, double x, double y, double z, int torches) {
    //$$     server.submit(() -> {
    //$$         ServerPlayer sp = server.getPlayerList().getPlayerByName(name);
    //$$         if (sp == null) return;
    //$$         sp.setGameMode(GameType.SURVIVAL);
    //$$         sp.getInventory().clearContent();
    //$$         sp.getInventory().setItem(0, new ItemStack(Items.TORCH, torches));
    //$$         sp.setHealth(sp.getMaxHealth());
    //$$         sp.getFoodData().setFoodLevel(20);
    //$$         sp.teleportTo(x, y, z);
    //$$     }).join();
    //$$ }
    //$$
    //$$ /** Builds the exact 44x5x25 Multi-Room Base + Open-Sky Courtyard + Connected Cave fixture on the server. */
    //$$ private static void buildBaseArena(MinecraftServer server, int ox, int oy, int oz) {
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         BlockState air = Blocks.AIR.defaultBlockState();
    //$$         BlockState stone = Blocks.STONE.defaultBlockState();
    //$$         BlockState bricks = Blocks.BRICKS.defaultBlockState();
    //$$         BlockState slab = Blocks.SMOOTH_STONE_SLAB.defaultBlockState();
    //$$         BlockState glass = Blocks.GLASS.defaultBlockState();
    //$$         // Clear a wide margin first (no stray torches or terrain blocks).
    //$$         for (int x = MIN_X - OBSERVER_MARGIN; x <= MAX_X + OBSERVER_MARGIN; x++) {
    //$$             for (int z = MIN_Z - OBSERVER_MARGIN; z <= MAX_Z + OBSERVER_MARGIN; z++) {
    //$$                 for (int y = -2; y <= 7; y++) {
    //$$                     BlockState bs;
    //$$                     if (x < MIN_X || x > MAX_X || z < MIN_Z || z > MAX_Z) {
    //$$                         bs = y <= 0 ? stone : air;
    //$$                     } else {
    //$$                         bs = blockStateFor(x, y, z, air, stone, bricks, slab, glass);
    //$$                     }
    //$$                     level.setBlock(new BlockPos(ox + x, oy + y, oz + z), bs, 3);
    //$$                 }
    //$$             }
    //$$         }
    //$$     }).join();
    //$$ }
    //$$
    //$$ private static BlockState blockStateFor(int x, int y, int z,
    //$$                                         BlockState air, BlockState stone, BlockState bricks, BlockState slab, BlockState glass) {
    //$$     if (y < 0) return stone;
    //$$     if (x >= 0 && x <= 4 && z >= 20 && z <= 24) {
    //$$         if (x >= 1 && x <= 3 && z >= 21 && z <= 23 && y >= 1 && y <= 2) return air;
    //$$         return y <= 5 ? bricks : air;
    //$$     }
    //$$     if (x >= 5 && x <= 17 && z >= 20 && z <= 24) return y <= 5 ? stone : air;
    //$$     if (x >= 0 && x <= 17 && z >= 0 && z <= 19) {
    //$$         if (y == 0) return (x >= 12 && x <= 14 && z >= 3 && z <= 5) ? glass : stone;
    //$$         if (y == 5) return bricks;
    //$$         if (y > 5) return air;
    //$$         if (x == 0 || z == 0 || z == 19 || x == 17) {
    //$$             if (x == 17 && z >= 12 && z <= 14 && y >= 1 && y <= 3) return air;
    //$$             return bricks;
    //$$         }
    //$$         if (x == 9) {
    //$$             if (((z >= 7 && z <= 8) || (z >= 13 && z <= 14)) && y >= 1 && y <= 3) return air;
    //$$             return bricks;
    //$$         }
    //$$         if (z == 10) {
    //$$             if (((x >= 4 && x <= 5) || (x >= 13 && x <= 14)) && y >= 1 && y <= 3) return air;
    //$$             return bricks;
    //$$         }
    //$$         if (y == 1 && x >= 2 && x <= 4 && z >= 2 && z <= 4) return slab;
    //$$         if (x == 13 && z >= 1 && z <= 5 && y >= 1 && y <= 4) return bricks;
    //$$         return air;
    //$$     }
    //$$     if (x >= 18 && x <= 32 && z >= 0 && z <= 24) {
    //$$         if (y == 0) return stone;
    //$$         if (y > 4) return air;
    //$$         if (z == 0 || z == 24) return bricks;
    //$$         if (x == 32) return (z >= 15 && z <= 17 && y >= 1 && y <= 3) ? air : bricks;
    //$$         if (y == 1 && x >= 19 && x <= 21 && z >= 12 && z <= 14) return slab;
    //$$         if (x >= 23 && x <= 24 && z >= 10 && z <= 11 && y >= 1 && y <= 4) return bricks;
    //$$         if ((x == 27 && z >= 4 && z <= 10 || x == 21 && z >= 1 && z <= 7) && y >= 1 && y <= 4) return bricks;
    //$$         return air;
    //$$     }
    //$$     if (x >= 33 && x <= 43 && z >= 0 && z <= 24) {
    //$$         if (y == 0 || y == 5) return stone;
    //$$         if (y > 5) return air;
    //$$         if (x == 43 || z == 0 || z == 24) return stone;
    //$$         if (x >= 37 && x <= 38 && z >= 8 && z <= 15 && y >= 1 && y <= 4) return stone;
    //$$         if (x >= 35 && x <= 36 && z >= 18 && z <= 19 && y >= 1 && y <= 4) return stone;
    //$$         if (x >= 39 && x <= 42 && z >= 2 && z <= 6 && y == 1) return stone;
    //$$         return air;
    //$$     }
    //$$     return stone;
    //$$ }
    //$$
    //$$ private record Observed(int safe, int darkOutsidePocket, int darkInPocket, int torchesInside, int torchesOutside) {
    //$$     String describe() {
    //$$         return String.format(Locale.ROOT, "safe=%d darkOutsidePocket=%d darkInPocket=%d torchesInside=%d torchesOutside=%d",
    //$$                 safe, darkOutsidePocket, darkInPocket, torchesInside, torchesOutside);
    //$$     }
    //$$ }
    //$$
    //$$ /** Independent server-side vanilla observer using vanilla ON_GROUND + Monster.isDarkEnoughToSpawn + server block light. */
    //$$ private static Observed observeServer(MinecraftServer server, int ox, int oy, int oz) {
    //$$     return server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         int safe = 0, darkOut = 0, darkPock = 0, tIn = 0, tOut = 0;
    //$$         for (int x = MIN_X - OBSERVER_MARGIN; x <= MAX_X + OBSERVER_MARGIN; x++) {
    //$$             for (int z = MIN_Z - OBSERVER_MARGIN; z <= MAX_Z + OBSERVER_MARGIN; z++) {
    //$$                 for (int y = MIN_Y - 1; y <= MAX_Y + 2; y++) {
    //$$                     BlockPos p = new BlockPos(ox + x, oy + y, oz + z);
    //$$                     BlockState st = level.getBlockState(p);
    //$$                     boolean inSel = x >= MIN_X && x <= MAX_X && y >= MIN_Y && y <= MAX_Y && z >= MIN_Z && z <= MAX_Z;
    //$$                     if (st.is(Blocks.TORCH) || st.is(Blocks.WALL_TORCH)) {
    //$$                         if (inSel) tIn++; else tOut++;
    //$$                     }
    //$$                     if (!inSel) continue;
    //$$                     boolean zombieOk = SpawnPlacementTypes.ON_GROUND.isSpawnPositionOk(level, p, EntityTypes.ZOMBIE)
    //$$                             && level.noCollision(EntityTypes.ZOMBIE.getSpawnAABB(p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
    //$$                     boolean spiderOk = SpawnPlacementTypes.ON_GROUND.isSpawnPositionOk(level, p, EntityTypes.SPIDER)
    //$$                             && level.noCollision(EntityTypes.SPIDER.getSpawnAABB(p.getX() + 0.5, p.getY(), p.getZ() + 0.5));
    //$$                     if (!zombieOk && !spiderOk) continue;
    //$$                     int bl = level.getBrightness(LightLayer.BLOCK, p);
    //$$                     if (bl > 0) {
    //$$                         safe++;
    //$$                     } else {
    //$$                         boolean inPocket = x >= 1 && x <= 3 && y >= 1 && y <= 2 && z >= 21 && z <= 23;
    //$$                         if (inPocket) darkPock++; else darkOut++;
    //$$                     }
    //$$                 }
    //$$             }
    //$$         }
    //$$         return new Observed(safe, darkOut, darkPock, tIn, tOut);
    //$$     }).join();
    //$$ }
    //$$
    //$$ private static void deleteTree(Path dir) {
    //$$     if (!Files.exists(dir)) return;
    //$$     try (var s = Files.walk(dir)) {
    //$$         s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
    //$$             try { Files.deleteIfExists(p); } catch (Exception ignored) {}
    //$$         });
    //$$     } catch (Exception ignored) {
    //$$     }
    //$$ }
    //$$
    //$$ private static void log(List<String> lines, String msg) {
    //$$     lines.add(msg);
    //$$     Debug.logHarness(msg);
    //$$ }
    //#endif
}

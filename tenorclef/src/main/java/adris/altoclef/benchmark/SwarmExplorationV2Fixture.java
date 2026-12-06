package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.swarm.Assignment;
//$$ import adris.altoclef.swarm.AssignmentState;
//$$ import adris.altoclef.swarm.SwarmCoordinator;
//$$ import adris.altoclef.swarm.SwarmRuntime;
//$$ import adris.altoclef.swarm.survey.CorridorJob;
//$$ import adris.altoclef.swarm.survey.SurveyBoard;
//$$ import adris.altoclef.swarm.survey.SurveyGrid;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.level.GameType;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.level.block.state.BlockState;
//$$ import net.minecraft.world.level.gamerules.GameRules;
//$$
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//$$ import java.util.Locale;
//#endif

/**
 * Live interactive Minecraft Java 26.3 Fabric loopback fixture for Swarm Exploration v2:
 * exercises {@code @swarm local}, {@code @swarm survey corridor ...}, {@code @swarm survey status},
 * {@code @swarm corridor status}, {@code @swarm corridor ...}, {@code AltoClefExecutor},
 * {@code AltoClefSurveyPort}, {@code AltoClefCorridorBuilderPort}, real Baritone {@code GoalXZ}
 * pathing, and real client-visible {@code SimpleChunkTracker} observations.
 */
public final class SwarmExplorationV2Fixture {

    private static volatile Thread running;

    private SwarmExplorationV2Fixture() {
    }

    public static String start(AltoClef mod, boolean exitOnFinish) {
        //#if MC < 260000
        Debug.logWarning("SWARM_EXPLORATION_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "SWARM_EXPLORATION_V2_FIXTURE unsupported on this MC version";
        //#else
        //$$ if (running != null && running.isAlive()) {
        //$$     return "SWARM_EXPLORATION_V2_FIXTURE already running";
        //$$ }
        //$$ Minecraft mc = Minecraft.getInstance();
        //$$ if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
        //$$     return "SWARM_EXPLORATION_V2_FIXTURE requires an interactive singleplayer world";
        //$$ }
        //$$ Thread t = new Thread(() -> {
        //$$     int prevRenderDist = mc.options.renderDistance().get();
        //$$     try {
        //$$         runAll(mc, mod, prevRenderDist);
        //$$     } catch (Throwable e) {
        //$$         Debug.logHarness("SWARM_EXPLORATION_V2_FIXTURE FATAL: " + e);
        //$$         e.printStackTrace();
        //$$     } finally {
        //$$         try {
        //$$             mc.submit(() -> {
        //$$                 mc.options.renderDistance().set(prevRenderDist);
        //$$                 return null;
        //$$             }).get();
        //$$         } catch (Throwable ignored) {
        //$$         }
        //$$         running = null;
        //$$         if (exitOnFinish || Boolean.getBoolean("tenorclef.swarmV2Fixture.exit")) {
        //$$             Debug.logHarness("SWARM_EXPLORATION_V2_FIXTURE exiting client as requested");
        //$$             mc.execute(mc::stop);
        //$$         }
        //$$     }
        //$$ }, "SwarmExplorationV2Fixture");
        //$$ t.setDaemon(true);
        //$$ running = t;
        //$$ t.start();
        //$$ return "SWARM_EXPLORATION_V2_FIXTURE started";
        //#endif
    }

    //#if MC >= 260000
    //$$ private static final int OX = 400;
    //$$ private static final int DECK_Y = 128;
    //$$ private static final int OZ = 400;
    //$$ private static final int CORRIDOR_LEN = 96; // 6 chunks east (400..496), beyond renderDistance=2
    //$$
    //$$ private static void runAll(Minecraft mc, AltoClef mod, int prevRenderDist) throws Exception {
    //$$     MinecraftServer server = mc.getSingleplayerServer();
    //$$     List<String> lines = new ArrayList<>();
    //$$     log(lines, "=== SWARM_EXPLORATION_V2_FIXTURE START (MC 26.3 interactive Fabric) ===");
    //$$
    //$$     // Lower client render distance to 2 chunks so far corridor chunks start genuinely unloaded on the client.
    //$$     mc.submit(() -> {
    //$$         mc.options.renderDistance().set(2);
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     buildFlatCorridorBridge(server, mc);
    //$$     Thread.sleep(2_500L); // let client drop distant chunks outside renderDistance=2
    //$$
    //$$     boolean farLoadedBefore = mc.submit(() ->
    //$$             mod.getChunkTracker().isChunkLoaded(new BlockPos(OX + CORRIDOR_LEN, DECK_Y + 1, OZ))).get();
    //$$     log(lines, "[PREP] prevRenderDist=" + prevRenderDist + " activeRenderDist=2 farChunkLoadedBefore=" + farLoadedBefore);
    //$$
    //$$     // 1. Start local loopback swarm + priority corridor survey through normal @swarm commands.
    //$$     mc.submit(() -> {
    //$$         mod.cancelUserTask();
    //$$         AltoClef.getCommandExecutor().execute("@swarm local");
    //$$         AltoClef.getCommandExecutor().execute("@swarm survey mode central");
    //$$         AltoClef.getCommandExecutor().execute("@swarm survey corridor "
    //$$                 + OX + " " + OZ + " " + (OX + CORRIDOR_LEN) + " " + OZ + " 4");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     long tStart = System.currentTimeMillis();
    //$$     long deadline = tStart + 120_000L;
    //$$     CorridorJob scoutJob = null;
    //$$     SurveyBoard board = null;
    //$$     while (System.currentTimeMillis() < deadline) {
    //$$         SwarmCoordinator leader = SwarmRuntime.leader();
    //$$         if (leader != null && !leader.corridors().isEmpty()) {
    //$$             scoutJob = leader.corridors().get(leader.corridors().size() - 1);
    //$$             board = leader.survey(scoutJob.surveyId());
    //$$             if (scoutJob.status().fullyVerified() && board != null && board.done()) {
    //$$                 break;
    //$$             }
    //$$         }
    //$$         Thread.sleep(250L);
    //$$     }
    //$$     long scoutElapsedMs = System.currentTimeMillis() - tStart;
    //$$
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@swarm survey status");
    //$$         AltoClef.getCommandExecutor().execute("@swarm corridor status");
    //$$         return null;
    //$$     }).get();
    //$$     Thread.sleep(300L);
    //$$
    //$$     boolean scoutPass = scoutJob != null && board != null
    //$$             && scoutJob.status().fullyVerified()
    //$$             && scoutJob.status().unreachable() == 0
    //$$             && board.done();
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "[CASE1_LIVE_CORRIDOR_SCOUT] pass=%s elapsedMs=%d verified=%d/%d prefix=%d metrics=%s",
    //$$             scoutPass, scoutElapsedMs,
    //$$             scoutJob == null ? 0 : scoutJob.status().verified(),
    //$$             scoutJob == null ? 0 : scoutJob.status().total(),
    //$$             scoutJob == null ? 0 : scoutJob.status().unlockedPrefix(),
    //$$             board == null ? "none" : board.metrics().summary()));
    //$$
    //$$     // 2. Exercise @swarm corridor (builder assignment unlocking immediately from Case 1's verified chunks).
    //$$     int bX1 = OX + CORRIDOR_LEN - 16;
    //$$     int bX2 = OX + CORRIDOR_LEN;
    //$$     mc.submit(() -> {
    //$$         AltoClef.getCommandExecutor().execute("@swarm corridor " + bX1 + " " + OZ + " " + bX2 + " " + OZ + " 4");
    //$$         return null;
    //$$     }).get();
    //$$
    //$$     long bStart = System.currentTimeMillis();
    //$$     long bDeadline = bStart + 60_000L;
    //$$     CorridorJob buildJob = null;
    //$$     Assignment buildAssign = null;
    //$$     while (System.currentTimeMillis() < bDeadline) {
    //$$         SwarmCoordinator leader = SwarmRuntime.leader();
    //$$         if (leader != null && leader.corridors().size() >= 2) {
    //$$             buildJob = leader.corridors().get(leader.corridors().size() - 1);
    //$$             buildAssign = leader.assignment(buildJob.builderAssignmentId());
    //$$             if (buildAssign != null && buildAssign.state().isTerminal()) {
    //$$                 break;
    //$$             }
    //$$         }
    //$$         Thread.sleep(250L);
    //$$     }
    //$$     long buildElapsedMs = System.currentTimeMillis() - bStart;
    //$$     boolean buildPass = buildJob != null && buildAssign != null
    //$$             && buildAssign.state() == AssignmentState.SUCCEEDED
    //$$             && buildJob.status().fullyVerified();
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "[CASE2_LIVE_CORRIDOR_BUILD] pass=%s elapsedMs=%d state=%s verified=%d/%d",
    //$$             buildPass, buildElapsedMs,
    //$$             buildAssign == null ? "null" : buildAssign.state(),
    //$$             buildJob == null ? 0 : buildJob.status().verified(),
    //$$             buildJob == null ? 0 : buildJob.status().total()));
    //$$
    //$$     boolean allPass = !farLoadedBefore && scoutPass && buildPass;
    //$$     log(lines, String.format(Locale.ROOT,
    //$$             "SWARM_EXPLORATION_V2_FIXTURE SUMMARY: ALL_PASS=%s farInitiallyUnloaded=%s scoutPass=%s buildPass=%s scoutMs=%d buildMs=%d",
    //$$             allPass, !farLoadedBefore, scoutPass, buildPass, scoutElapsedMs, buildElapsedMs));
    //$$
    //$$     Path outFile = mc.gameDirectory.toPath().resolve("swarm_exploration_v2_fixture_result.txt");
    //$$     Files.write(outFile, lines);
    //$$     Debug.logHarness("SWARM_EXPLORATION_V2_FIXTURE wrote " + outFile.toAbsolutePath());
    //$$ }
    //$$
    //$$ private static void buildFlatCorridorBridge(MinecraftServer server, Minecraft mc) {
    //$$     server.submit(() -> {
    //$$         ServerLevel level = server.overworld();
    //$$         ServerPlayer player = server.getPlayerList().getPlayer(mc.player.getUUID());
    //$$         server.setDifficulty(Difficulty.PEACEFUL, true);
    //$$         level.getGameRules().set(GameRules.SPAWN_MOBS, false, server);
    //$$         server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamerule advance_time false");
    //$$         server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "time set noon");
    //$$         BlockState stone = Blocks.STONE.defaultBlockState();
    //$$         BlockState air = Blocks.AIR.defaultBlockState();
    //$$         for (int x = OX - 8; x <= OX + CORRIDOR_LEN + 16; x++) {
    //$$             for (int z = OZ - 8; z <= OZ + 8; z++) {
    //$$                 level.setBlock(new BlockPos(x, DECK_Y, z), stone, 3);
    //$$                 for (int y = DECK_Y + 1; y <= DECK_Y + 4; y++) {
    //$$                     level.setBlock(new BlockPos(x, y, z), air, 3);
    //$$                 }
    //$$             }
    //$$         }
    //$$         if (player != null) {
    //$$             player.setGameMode(GameType.SURVIVAL);
    //$$             player.teleportTo(OX + 0.5, DECK_Y + 1.0, OZ + 0.5);
    //$$         }
    //$$     }).join();
    //$$ }
    //$$
    //$$ private static void log(List<String> lines, String msg) {
    //$$     lines.add(msg);
    //$$     Debug.logHarness(msg);
    //$$ }
    //#endif
}

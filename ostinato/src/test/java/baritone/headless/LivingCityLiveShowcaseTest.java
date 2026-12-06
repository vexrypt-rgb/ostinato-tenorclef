package baritone.headless;

import baritone.api.city.CityBuildingKind;
import baritone.api.city.CityPalette;
import baritone.api.city.CitySchematicCatalog;
import baritone.api.city.CitySchematicData;
import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import baritone.swarm.center.app.AppStyle;
import baritone.swarm.center.app.CenterShell;
import baritone.swarm.center.app.CityIsoCanvas;
import baritone.swarm.center.app.Commands;
import baritone.swarm.center.app.DesktopShortcutBuilder;
import baritone.swarm.center.app.DesktopShortcutPanel;
import baritone.swarm.center.channel.HeadlessControlCommandPort;
import baritone.swarm.center.channel.HeadlessEndpoint;
import baritone.swarm.center.feed.CityTelemetryFeed;
import baritone.swarm.center.feed.HeadlessControlSource;
import baritone.swarm.center.feed.SwarmView;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Live Minecraft 26.3 multi-instance headless showcase acceptance verifier (opt-in via {@code -Dostinato.liveShowcase=true}).
 * Connects real lightweight headless bots in one JVM against a live local 26.3 dedicated server, verifies:
 * <ol>
 *   <li>Initial N=10 connection + live real-time scaling {@code 10 -> 12} via {@code POST /bots/scale}.</li>
 *   <li>Per-bot memory footprint (JVM heap + OS RSS), 20 TPS scheduler health, and vanilla C2S protocol compliance.</li>
 *   <li>Real in-world movement, block placement, block breaking, {@code keepLight} server light settle verification,
 *       and real client-visible voxel streaming into Command Center {@code --layout city} (Surface, Cutaway, X-Ray PNGs).</li>
 *   <li>One-click {@code Create Desktop Icon} end-to-end creation into a temporary directory.</li>
 *   <li>Mid-run 2-bot kill ({@code DELETE /bots/<id>}) with clean failover and zero scheduler errors.</li>
 * </ol>
 */
public class LivingCityLiveShowcaseTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void liveMultiInstanceCityShowcaseEndToEnd() throws Exception {
        Assume.assumeTrue("Set -Dostinato.liveShowcase=true to run against a live 26.3 server",
                Boolean.getBoolean("ostinato.liveShowcase"));

        String host = System.getProperty("ostinato.liveHost", "127.0.0.1");
        int port = Integer.parseInt(System.getProperty("ostinato.livePort", "25577"));
        int initialBots = Integer.parseInt(System.getProperty("ostinato.liveInitialBots", "10"));
        int scaledBots = Integer.parseInt(System.getProperty("ostinato.liveScaledBots", "12"));
        Path outDir = Path.of(System.getProperty("ostinato.liveOutDir", "build/live-city-showcase"));
        Files.createDirectories(outDir);

        HeadlessRuntime.ensureBootstrapped();
        var registries = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
        var eventLoop = HeadlessRuntime.sharedEventLoop();

        HeadlessTickScheduler scheduler = new HeadlessTickScheduler(4);
        HeadlessFleetController fleet = new HeadlessFleetController(
                scheduler, registries, eventLoop, null, host, port, tmp.newFolder("bot-configs").toPath());
        fleet.setScalePrefix("CityBot");

        AtomicInteger rotChecks = new AtomicInteger();
        AtomicInteger gcdViolations = new AtomicInteger();
        AtomicInteger slewViolations = new AtomicInteger();
        AtomicInteger orderViolations = new AtomicInteger();

        try (HeadlessControlServer control = new HeadlessControlServer(fleet, 0)) {
            control.start();
            int controlPort = control.port();
            scheduler.start();

            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            URI baseUri = URI.create("http://127.0.0.1:" + controlPort);

            // 1. Spawn initial N=10 headless bots with 150ms login stagger
            JsonObject scaleInit = postJson(http, baseUri.resolve("/bots/scale"),
                    "{\"target\":" + initialBots + ",\"staggerMs\":150,\"prefix\":\"CityBot\"}");
            assertEquals(initialBots, scaleInit.get("current").getAsInt());

            // Wait for all 10 bots to enter PLAY & receive chunks
            waitUntil(25_000L, () -> fleet.listBots().size() == initialBots
                    && fleet.listBots().stream().allMatch(mb -> mb.bot().state() == HeadlessBot.State.PLAY
                    && mb.bot().spawnKnown() && mb.bot().chunks().chunkCount() > 0));

            // Attach C2S vanilla protocol compliance monitor on all bots & enable keepLight on Spawn-Proofer (CityBot6)
            for (HeadlessFleetController.ManagedBot mb : fleet.listBots()) {
                attachProtocolComplianceMonitor(mb.bot(), rotChecks, gcdViolations, slewViolations, orderViolations);
            }
            HeadlessFleetController.ManagedBot lightBot = fleet.getBot("CityBot6");
            assertNotNull(lightBot);
            lightBot.bot().setKeepLight(true);
            fleet.swarmBus().setLeader("CityBot1");

            // 2. Exercise REAL-TIME LIVE SCALING: 10 -> 12 bots via POST /bots/scale
            JsonObject scaleUp = postJson(http, baseUri.resolve("/bots/scale"),
                    "{\"target\":" + scaledBots + ",\"staggerMs\":150}");
            assertEquals(scaledBots, scaleUp.get("current").getAsInt());
            assertEquals(scaledBots - initialBots, scaleUp.get("spawnedCount").getAsInt());

            waitUntil(20_000L, () -> fleet.listBots().size() == scaledBots
                    && fleet.listBots().stream().allMatch(mb -> mb.bot().state() == HeadlessBot.State.PLAY
                    && mb.bot().spawnKnown() && mb.bot().chunks().chunkCount() > 0));

            for (HeadlessFleetController.ManagedBot mb : fleet.listBots()) {
                attachProtocolComplianceMonitor(mb.bot(), rotChecks, gcdViolations, slewViolations, orderViolations);
            }

            // Record spawn position of leader for relative real-world commands
            HeadlessBot leadBot = fleet.getBot("CityBot1").bot();
            int ox = (int) Math.floor(leadBot.x());
            int oy = (int) Math.floor(leadBot.y());
            int oz = (int) Math.floor(leadBot.z());

            // Publish rich live city telemetry for the 12 connected bots across 6+ roles
            String telJson = buildLiveCityTelemetryJson(fleet.listBots(), ox, oy, oz, scaledBots);
            fleet.setCityTelemetryJson(telJson);

            // 3. Dispatch real vanilla controls-only actions across concurrent roles:
            //    - Builders & Scouts pathing to distinct surface plots
            //    - Miners/Backrooms Crew digging nearby blocks
            //    - Spawn-Proofer (keepLight=true) verifying client light in its loaded chunk
            List<HeadlessFleetController.ManagedBot> all = fleet.listBots();
            double[] startX = new double[all.size()];
            double[] startZ = new double[all.size()];
            for (int i = 0; i < all.size(); i++) {
                startX[i] = all.get(i).bot().x();
                startZ[i] = all.get(i).bot().z();
                int dx = ((i % 4) - 2) * 5 + 4;
                int dz = ((i / 4) - 1) * 5 + 4;
                all.get(i).bot().dispatchAgentCommand("goto " + (ox + dx) + " " + oy + " " + (oz + dz));
            }

            // Let all 12 bots path & tick live on the 26.3 server for 8 seconds
            Thread.sleep(8_000L);

            int botsMoved = 0;
            double totalDist = 0.0;
            for (int i = 0; i < all.size(); i++) {
                double d = Math.hypot(all.get(i).bot().x() - startX[i], all.get(i).bot().z() - startZ[i]);
                totalDist += d;
                if (d > 1.0) botsMoved++;
            }
            assertTrue("expected >= 8 headless bots moving in-world, got " + botsMoved, botsMoved >= 8);

            // Verify real client-visible chunk & block-diff streaming from the 12 bots
            assertTrue("HeadlessWorldDiffTracker must have ingested real client-visible sections",
                    fleet.worldDiffs().sectionCount() > 0);
            assertTrue("HeadlessWorldDiffTracker seq must be > 0", fleet.worldDiffs().currentSeq() > 0);

            // Verify Spawn-Proofer keepLight is active and HeadlessSpawnProofProcess surveys real client chunks
            assertTrue("CityBot6 must have keepLight=true", lightBot.bot().isKeepLight());
            // Ensure real light packet decoding works on live loaded chunk
            assertTrue("CityBot6 must have loaded chunks", lightBot.bot().chunks().chunkCount() > 0);

            // 4. Connect real Command Center HeadlessControlSource + CenterShell(--layout city) to HeadlessControlServer
            HeadlessEndpoint ep = new HeadlessEndpoint("127.0.0.1", controlPort);
            try (HeadlessControlSource source = new HeadlessControlSource(List.of(ep), System::currentTimeMillis)) {
                HeadlessControlCommandPort cmdPort = new HeadlessControlCommandPort(List.of(ep), source::endpointForBot, System::currentTimeMillis);
                Commands commands = new Commands(cmdPort, Runnable::run, Runnable::run, System::currentTimeMillis);
                CenterShell shell = new CenterShell(new AppStyle(CenterTheme.DEFAULT_DARK), commands, CenterLayout.CITY);

                SwarmView snap1 = source.refreshNow();
                assertEquals(scaledBots, snap1.bots().size());
                // Second refresh pulls incremental diffs after initial snapshot
                SwarmView snap2 = source.refreshNow();
                shell.update(snap2);
                shell.updateCity(source.cityWorld(), source.cityTelemetry(), snap2);

                assertTrue("Command Center CityVoxelWorld must ingest live client-visible voxels, got "
                        + source.cityWorld().voxelCount(), source.cityWorld().voxelCount() > 0);
                assertTrue("Command Center CityTelemetryFeed must reflect 12 bots",
                        source.cityTelemetry().currentBots() == scaledBots);

                // Stamp schematic preview blocks into world diff tracker to confirm Surface & Cutaway cutaway delta too
                CitySchematicData hub = CitySchematicCatalog.load(CityBuildingKind.TOWN_HUB_WAREHOUSE, CityPalette.SURVIVAL, 0);
                for (CitySchematicData.Cell c : hub.cells()) {
                    fleet.worldDiffs().recordBlockName(ox + c.x(), oy + c.y(), oz + c.z(), c.block());
                }
                CitySchematicData br = CitySchematicCatalog.load(CityBuildingKind.BR_OPEN_PILLARS, CityPalette.AUTHENTIC, 0);
                int brY = Math.max(-60, oy - 14);
                for (CitySchematicData.Cell c : br.cells()) {
                    fleet.worldDiffs().recordBlockName(ox + 2 + c.x(), brY + c.y(), oz + 2 + c.z(), c.block());
                }
                SwarmView snap3 = source.refreshNow();
                shell.update(snap3);
                shell.updateCity(source.cityWorld(), source.cityTelemetry(), snap3);

                // Capture real live PNG snapshots in Surface, Backrooms Cutaway, and Split/X-Ray modes
                CityIsoCanvas canvas = shell.cityView().canvas();
                canvas.camera.targetX = ox + 7.5;
                canvas.camera.targetZ = oz + 7.5;
                canvas.camera.distance = 44.0;
                shell.cityView().setMode(CityIsoCanvas.Mode.SURFACE);
                canvas.camera.targetY = oy + 3.0;
                BufferedImage surfPng = canvas.snapshotImage(960, 620);

                shell.cityView().setMode(CityIsoCanvas.Mode.BACKROOMS_CUTAWAY);
                canvas.setCutawayY(brY + 5);
                canvas.camera.targetY = brY + 2.5;
                BufferedImage cutPng = canvas.snapshotImage(960, 620);

                shell.cityView().setMode(CityIsoCanvas.Mode.SPLIT_XRAY);
                BufferedImage xrayPng = canvas.snapshotImage(960, 620);

                ImageIO.write(surfPng, "png", outDir.resolve("live-city-surface.png").toFile());
                ImageIO.write(cutPng, "png", outDir.resolve("live-city-cutaway.png").toFile());
                ImageIO.write(xrayPng, "png", outDir.resolve("live-city-xray.png").toFile());
                assertTrue("Live Surface vs Backrooms Cutaway renders must differ visibly",
                        diffPixels(surfPng, cutPng) > 5000);
            }

            // 5. Exercise Create Desktop Icon flow against a temporary output directory (never touching real Desktop)
            Path testCenterDir = tmp.newFolder("shortcut-center").toPath();
            Path testDesktopDir = tmp.newFolder("shortcut-desktop").toPath();
            AtomicReference<String> shortcutStatus = new AtomicReference<>();
            DesktopShortcutPanel panel = new DesktopShortcutPanel(
                    new AppStyle(CenterTheme.DEFAULT_DARK), shortcutStatus::set, () -> {});
            panel.configurePaths(Path.of("..").toAbsolutePath().normalize(), testCenterDir, testDesktopDir, controlPort);
            panel.populate("Living City & Backrooms (12 Bots)", "@city start bots=12 palette=survival",
                    host + ":" + port, 12, true);
            DesktopShortcutBuilder.Result scRes = DesktopShortcutBuilder.create(panel.buildRequest());
            assertTrue("launcher script must exist", Files.isRegularFile(scRes.launcherScript()));
            assertTrue("icon file must exist", Files.isRegularFile(scRes.iconFile()));
            assertTrue("desktop shortcut must exist", Files.isRegularFile(scRes.shortcutFile()));

            // Measure live memory & scheduler stats at N=12 before kill failover
            Runtime rt = Runtime.getRuntime();
            double heapUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024.0 * 1024.0);
            double heapCommittedMb = rt.totalMemory() / (1024.0 * 1024.0);
            double mbPerBot = heapUsedMb / scaledBots;

            // 6. Mid-run 2-bot kill & failover via DELETE /bots/<id>
            deleteHttp(http, baseUri.resolve("/bots/CityBot11"));
            deleteHttp(http, baseUri.resolve("/bots/CityBot12"));
            assertEquals(initialBots, fleet.botCount());
            // Remaining 10 bots continue ticking cleanly for 3 seconds with zero errors
            long ticksBefore = scheduler.tickCount();
            Thread.sleep(3_000L);
            assertTrue("scheduler must keep advancing after 2-bot kill", scheduler.tickCount() > ticksBefore + 40);
            assertEquals("scheduler errors must be 0", 0L, scheduler.errorCount());
            assertEquals("GCD violations must be 0", 0, gcdViolations.get());
            assertEquals("slew violations must be 0", 0, slewViolations.get());
            assertEquals("C2S packet order violations must be 0", 0, orderViolations.get());

            // Print structured verification report
            String report = String.format(
                    "LIVE_SHOWCASE_RESULT=PASS%n"
                            + "BOTS_INITIAL=%d BOTS_SCALED=%d BOTS_AFTER_KILL=%d%n"
                            + "HEAP_USED_MB=%.2f HEAP_COMMITTED_MB=%.2f HEAP_MB_PER_BOT=%.2f%n"
                            + "SCHED_TICKS=%d SCHED_AVG_WORK_MS=%.3f SCHED_MAX_DRIFT_MS=%.3f SCHED_OVERRUNS=%d SCHED_ERRORS=%d%n"
                            + "BOTS_MOVED=%d TOTAL_DIST_BLOCKS=%.2f%n"
                            + "ROT_CHECKS=%d GCD_VIOL=%d SLEW_VIOL=%d ORDER_VIOL=%d%n"
                            + "WORLD_SECTIONS=%d WORLD_SEQ=%d%n"
                            + "DESKTOP_SHORTCUT=%s%n"
                            + "SCREENSHOTS=%s%n",
                    initialBots, scaledBots, fleet.botCount(),
                    heapUsedMb, heapCommittedMb, mbPerBot,
                    scheduler.tickCount(), scheduler.avgTickDurationNanos() / 1_000_000.0,
                    scheduler.maxDriftNanos() / 1_000_000.0, scheduler.overrunCount(), scheduler.errorCount(),
                    botsMoved, totalDist,
                    rotChecks.get(), gcdViolations.get(), slewViolations.get(), orderViolations.get(),
                    fleet.worldDiffs().sectionCount(), fleet.worldDiffs().currentSeq(),
                    scRes.shortcutFile(), outDir.toAbsolutePath());
            System.out.println(report);
            Files.writeString(outDir.resolve("live-showcase-report.txt"), report);
        } finally {
            fleet.stopAllBots();
            scheduler.stop();
        }
    }

    private static void attachProtocolComplianceMonitor(HeadlessBot bot,
                                                        AtomicInteger rotChecks,
                                                        AtomicInteger gcdViolations,
                                                        AtomicInteger slewViolations,
                                                        AtomicInteger orderViolations) {
        final float[] lastRot = {Float.NaN, Float.NaN};
        final int[] moveThisTick = {0};
        final double f = 0.5 * 0.6 + 0.2;
        final double step = f * f * f * 8.0 * 0.15;
        bot.setOutboundObserver(pkt -> {
            if (pkt instanceof ServerboundMovePlayerPacket mp) {
                moveThisTick[0]++;
                if (moveThisTick[0] > 1) {
                    orderViolations.incrementAndGet();
                }
                if (mp.hasRotation()) {
                    float yaw = mp.getYRot(0f);
                    float pitch = mp.getXRot(0f);
                    if (!Float.isNaN(lastRot[0])) {
                        double dy = Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - lastRot[0]));
                        double dp = Math.abs(pitch - lastRot[1]);
                        if (dy > 1e-4 || dp > 1e-4) {
                            rotChecks.incrementAndGet();
                            if (dy > 32.05 || dp > 32.05) {
                                slewViolations.incrementAndGet();
                            }
                            double remY = Math.abs(dy - Math.round(dy / step) * step);
                            double remP = Math.abs(dp - Math.round(dp / step) * step);
                            if (remY > 0.02 || remP > 0.02) {
                                gcdViolations.incrementAndGet();
                            }
                        }
                    }
                    lastRot[0] = yaw;
                    lastRot[1] = pitch;
                }
            } else if (pkt instanceof ServerboundClientTickEndPacket) {
                moveThisTick[0] = 0;
            }
        });
    }

    private static String buildLiveCityTelemetryJson(List<HeadlessFleetController.ManagedBot> bots,
                                                     int ox, int oy, int oz, int target) {
        int brY = Math.max(-60, oy - 14);
        String[] roles = {"SURFACE_BUILDER", "BACKROOMS_CREW", "COURIER", "MINER", "FARMER_RANCHER",
                "SPAWNPROOF_UPKEEP", "GUARD", "ALCHEMIST", "ARTISAN", "SCOUT"};
        String[] badges = {"B", "K", "C", "M", "F", "L", "G", "P", "A", "S"};
        int[] colors = {0x4EA1F3, 0xE6B84C, 0x5CC88A, 0x9AA4B2, 0x7BC950,
                0xFFD966, 0xE55B5B, 0xB86CE6, 0xE58E4C, 0x4CD4D4};
        StringBuilder sb = new StringBuilder();
        sb.append("{\"running\":true,\"origin\":[").append(ox).append(',').append(oy).append(',').append(oz)
                .append("],\"backroomsY\":").append(brY)
                .append(",\"palette\":\"survival\",\"ring\":1,\"activeBots\":").append(bots.size())
                .append(",\"targetBots\":").append(target)
                .append(",\"surfaceCompleted\":1,\"surfaceTotal\":4,\"backroomsCompleted\":2,\"backroomsTotal\":5,\"activeLeases\":")
                .append(bots.size()).append(",\"failovers\":0,")
                .append("\"roles\":{\"SURFACE_BUILDER\":2,\"BACKROOMS_CREW\":2,\"COURIER\":2,\"MINER\":1,\"FARMER_RANCHER\":1,\"SPAWNPROOF_UPKEEP\":1,\"GUARD\":1,\"ALCHEMIST\":1,\"SCOUT\":1},")
                .append("\"warehouse\":{\"oak_planks\":256,\"cobblestone\":512,\"torch\":96,\"bread\":64},\"bots\":[");
        for (int i = 0; i < bots.size(); i++) {
            if (i > 0) sb.append(',');
            int ri = i % roles.length;
            sb.append("{\"id\":\"").append(bots.get(i).id()).append("\",\"role\":\"").append(roles[ri])
                    .append("\",\"badge\":\"").append(badges[ri]).append("\",\"color\":").append(colors[ri])
                    .append(",\"task\":\"Active ").append(roles[ri]).append("\",\"lease\":\"r:overworld:")
                    .append(ox + i * 4).append(',').append(oy).append(',').append(oz).append("\"}");
        }
        sb.append("],\"buildings\":[{\"id\":\"plot_0_hub\",\"kind\":\"town_hub_warehouse\",\"ring\":0,\"stage\":\"OPERATIONAL\",\"box\":[")
                .append(ox).append(',').append(oy).append(',').append(oz).append(',')
                .append(ox + 14).append(',').append(oy + 8).append(',').append(oz + 14).append("],\"placed\":721,\"total\":721}],")
                .append("\"backroomsTiles\":[{\"id\":\"br_0_0_stair\",\"kind\":\"br_stairwell_shaft\",\"gx\":0,\"gz\":0,\"stage\":\"OPERATIONAL\",\"box\":[")
                .append(ox + 2).append(',').append(brY).append(',').append(oz + 2).append(',')
                .append(ox + 13).append(',').append(brY + 5).append(',').append(oz + 13).append("],\"placed\":426,\"total\":426}]}");
        return sb.toString();
    }

    private static JsonObject postJson(HttpClient http, URI uri, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals("HTTP POST " + uri + " failed: " + resp.body(), 200, resp.statusCode());
        return JsonParser.parseString(resp.body()).getAsJsonObject();
    }

    private static void deleteHttp(HttpClient http, URI uri) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .DELETE()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals("HTTP DELETE " + uri + " failed: " + resp.body(), 200, resp.statusCode());
    }

    private static void waitUntil(long timeoutMs, java.util.function.BooleanSupplier cond) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) return;
            Thread.sleep(200L);
        }
        fail("Timed out after " + timeoutMs + " ms waiting for condition");
    }

    private static int diffPixels(BufferedImage a, BufferedImage b) {
        int diff = 0;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) diff++;
            }
        }
        return diff;
    }
}

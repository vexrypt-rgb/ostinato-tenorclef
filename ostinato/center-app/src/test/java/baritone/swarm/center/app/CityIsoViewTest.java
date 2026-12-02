package baritone.swarm.center.app;

import baritone.api.city.CityBuildingKind;
import baritone.api.city.CityPalette;
import baritone.api.city.CitySchematicCatalog;
import baritone.api.city.CitySchematicData;
import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import baritone.swarm.center.app.fake.FakeCommandPort;
import baritone.swarm.center.feed.BotFeed;
import baritone.swarm.center.feed.CityTelemetryFeed;
import baritone.swarm.center.feed.CityVoxelWorld;
import baritone.swarm.center.feed.SwarmView;
import org.junit.Test;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Tests the pure-JDK {@code --layout city} real-time isometric renderer ({@link CityVoxelWorld},
 * {@link CityIsoCanvas}, {@link CityView}), cutaway Y-clipping, bounded memory under continuous chunk
 * updates, live bot-count scaling controls, and headless PNG rendering.
 */
public class CityIsoViewTest {

    @Test
    public void voxelWorldBoundsMemoryAndIngestsSnapshotAndDiffs() {
        CityVoxelWorld world = new CityVoxelWorld(24);
        // Feed 40 distinct 16x16x16 sections -> must stay bounded at <= 24 via LRU eviction
        for (int s = 0; s < 40; s++) {
            world.setBlock(s * 16 + 2, 64, 2, "stone_bricks");
        }
        assertTrue("section count must stay <= 24, got " + world.sectionCount(), world.sectionCount() <= 24);
        assertTrue("expected LRU evictions", world.evictedSections() >= 16);

        // Ingest pure-Java snapshot JSON + incremental diff JSON
        String snapJson = "{\"seq\":10,\"palette\":[\"air\",\"oak_planks\",\"yellow_terracotta\"],"
                + "\"sections\":[{\"sx\":0,\"sy\":4,\"sz\":0,\"c\":[0,1,1,2]}]}";
        world.ingestSnapshotJson(snapJson);
        assertEquals(10L, world.seq());
        assertEquals("oak_planks", world.blockAt(0, 64, 0));
        assertEquals("yellow_terracotta", world.blockAt(1, 64, 0));

        String diffJson = "{\"seq\":12,\"nextSeq\":12,\"reset\":false,"
                + "\"palette\":[\"air\",\"oak_planks\",\"ochre_froglight\"],"
                + "\"diffs\":[2,50,2,2, 0,64,0,0]}";
        assertFalse(world.ingestDiffsJson(diffJson));
        assertEquals(12L, world.seq());
        assertEquals("ochre_froglight", world.blockAt(2, 50, 2));
        assertEquals("air", world.blockAt(0, 64, 0));
    }

    @Test
    public void surfaceCutawayAndXrayModesRenderDistinctViewsAndScaleLive() throws Exception {
        CityVoxelWorld world = new CityVoxelWorld(128);
        // Populate real surface town_hub_warehouse at y=64 AND Backrooms br_stairwell_shaft + br_open_pillars at y=50
        stamp(world, CitySchematicCatalog.load(CityBuildingKind.TOWN_HUB_WAREHOUSE, CityPalette.SURVIVAL, 0), 0, 64, 0);
        stamp(world, CitySchematicCatalog.load(CityBuildingKind.COTTAGE_HOUSE, CityPalette.SURVIVAL, 0), 18, 64, 2);
        stamp(world, CitySchematicCatalog.load(CityBuildingKind.BR_STAIRWELL_SHAFT, CityPalette.AUTHENTIC, 0), 2, 50, 2);
        stamp(world, CitySchematicCatalog.load(CityBuildingKind.BR_OPEN_PILLARS, CityPalette.AUTHENTIC, 0), 14, 50, 2);

        CityTelemetryFeed tel = new CityTelemetryFeed(
                true, 0, 64, 0, 50, "authentic", 1,
                12, 12, 395.4, 32.95, 4200L,
                2, 4, 2, 5, 10, 0,
                Map.of("SURFACE_BUILDER", 3, "BACKROOMS_CREW", 3, "COURIER", 2, "MINER", 2, "GUARD", 1, "SPAWNPROOF_UPKEEP", 1),
                Map.of("oak_planks", 256, "cobblestone", 512, "torch", 96, "bread", 64),
                List.of(
                        new CityTelemetryFeed.BotRoleInfo("CityBot1", "SURFACE_BUILDER", "B", 0x4EA1F3, "Building cottage_house", "r:overworld:18,64,2:26,70,10"),
                        new CityTelemetryFeed.BotRoleInfo("CityBot2", "BACKROOMS_CREW", "K", 0xE6B84C, "Paneling br_open_pillars", "r:overworld:14,50,2:25,55,13")),
                List.of(
                        new CityTelemetryFeed.StructureInfo("plot_0_hub", "town_hub_warehouse", 0, 0, "OPERATIONAL", 0, 64, 0, 14, 72, 14, 721, 721, false),
                        new CityTelemetryFeed.StructureInfo("plot_1_cottage", "cottage_house", 1, 0, "BUILDING", 18, 64, 2, 26, 70, 10, 160, 234, false)),
                List.of(
                        new CityTelemetryFeed.StructureInfo("br_0_0_stair", "br_stairwell_shaft", 0, 0, "OPERATIONAL", 2, 50, 2, 13, 55, 13, 426, 426, true),
                        new CityTelemetryFeed.StructureInfo("br_1_1_0", "br_open_pillars", 1, 0, "BUILDING", 14, 50, 2, 25, 55, 13, 280, 432, true)));

        List<SwarmView.BotState> botStates = new ArrayList<>();
        botStates.add(botState("CityBot1", 20.5, 65.0, 5.5));
        botStates.add(botState("CityBot2", 18.5, 51.0, 6.5));
        SwarmView sv = new SwarmView(1000L, botStates, null, null, null, Map.of(), List.of(), List.of());

        FakeCommandPort fakePort = new FakeCommandPort("CityBot1");
        Commands commands = new Commands(fakePort, Runnable::run, Runnable::run, () -> 1000L);
        CenterShell shell = new CenterShell(new AppStyle(CenterTheme.DEFAULT_DARK), commands, CenterLayout.CITY);
        assertEquals(CenterLayout.CITY, shell.cityView().layout());

        AtomicInteger scaledTo = new AtomicInteger(-1);
        shell.setOnScaleFleet(scaledTo::set);
        shell.update(sv);
        shell.updateCity(world, tel, sv);

        // Render Surface, Backrooms Cutaway, and Split / X-Ray snapshots & verify cutaway changes pixels
        CityIsoCanvas canvas = shell.cityView().canvas();
        shell.cityView().setMode(CityIsoCanvas.Mode.SURFACE);
        BufferedImage surfaceImg = canvas.snapshotImage(800, 540);

        shell.cityView().setMode(CityIsoCanvas.Mode.BACKROOMS_CUTAWAY);
        canvas.setCutawayY(55);
        BufferedImage cutawayImg = canvas.snapshotImage(800, 540);

        shell.cityView().setMode(CityIsoCanvas.Mode.SPLIT_XRAY);
        BufferedImage xrayImg = canvas.snapshotImage(800, 540);

        assertTrue("Surface and Backrooms Cutaway renders must differ visibly",
                diffPixels(surfaceImg, cutawayImg) > 5000);
        assertTrue("Cutaway and Split/X-Ray renders must differ visibly",
                diffPixels(cutawayImg, xrayImg) > 200);

        Path screens = Path.of("build/screens");
        Files.createDirectories(screens);
        ImageIO.write(surfaceImg, "png", screens.resolve("city-surface-dark.png").toFile());
        ImageIO.write(cutawayImg, "png", screens.resolve("city-cutaway-dark.png").toFile());
        ImageIO.write(xrayImg, "png", screens.resolve("city-xray-dark.png").toFile());

        // Exercise live real-time bot count +2 button -> invokes scale handler immediately
        AbstractButton plusBtn = findButton(shell.component(), "city:bots:plus");
        assertNotNull("city:bots:plus button missing", plusBtn);
        plusBtn.doClick();
        assertEquals(14, scaledTo.get());
    }

    private static void stamp(CityVoxelWorld world, CitySchematicData data, int ox, int oy, int oz) {
        for (CitySchematicData.Cell c : data.cells()) {
            world.setBlock(ox + c.x(), oy + c.y(), oz + c.z(), c.block());
        }
    }

    private static SwarmView.BotState botState(String name, double x, double y, double z) {
        BotFeed bf = new BotFeed(name, 1000L, 1L, "127.0.0.1:25565", "headless",
                name.equals("CityBot1"), name.equals("CityBot1"),
                new BotFeed.Pos('o', x, y, z, 0f),
                20, 20, 20, false, "city", BotFeed.Route.IDLE, BotFeed.Inventory.UNKNOWN,
                List.of(), List.of(), new BotFeed.Perf(2, 200, 1, 395, 2048, 0, 0, 0, 0),
                null, 100L);
        return new SwarmView.BotState(bf, 0L, SwarmView.Freshness.FRESH);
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

    private static AbstractButton findButton(Component root, String name) {
        if (root instanceof AbstractButton ab && name.equals(ab.getName())) return ab;
        if (root instanceof Container c) {
            for (Component child : c.getComponents()) {
                AbstractButton hit = findButton(child, name);
                if (hit != null) return hit;
            }
        }
        return null;
    }
}

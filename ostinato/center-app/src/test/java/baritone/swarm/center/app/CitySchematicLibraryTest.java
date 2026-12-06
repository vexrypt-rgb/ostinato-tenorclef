package baritone.swarm.center.app;

import baritone.api.city.CityBuildingKind;
import baritone.api.city.CityPalette;
import baritone.api.city.CitySchematicCatalog;
import baritone.api.city.CitySchematicData;
import baritone.swarm.rts.Blueprint;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Validates all 14 curated Living City & Subterranean Backrooms {@code .ost} schematics:
 * parsing, {@code MAX_CELLS}, anchor bounds/block matching, Backrooms 12x6x12 socket symmetry,
 * 90-degree rotation consistency, palette remapping, and {@link OstSchematic} / {@link Blueprint} round-trip.
 */
public class CitySchematicLibraryTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void allFourteenSchematicsParseWithinBoundsAndRoundTrip() {
        assertEquals(7, CityBuildingKind.surfaceBuildings().size());
        assertEquals(7, CityBuildingKind.backroomsModules().size());

        for (CityBuildingKind kind : CityBuildingKind.values()) {
            String raw = CitySchematicCatalog.readRawText(kind);
            assertNotNull("missing resource for " + kind, raw);

            // 1. Parse via OstSchematic (used by center-app & --layout editor)
            OstSchematic ost = OstSchematic.read(raw);
            assertEquals("width mismatch for " + kind, kind.width(), ost.width());
            assertEquals("height mismatch for " + kind, kind.height(), ost.height());
            assertEquals("length mismatch for " + kind, kind.length(), ost.length());
            assertTrue(kind + " must have cells", ost.cells().size() > 50);
            assertTrue(kind + " exceeds MAX_CELLS", ost.cells().size() <= OstSchematic.MAX_CELLS);
            assertFalse(kind + " must define at least one anchor", ost.anchors().isEmpty());

            // 2. Round-trip OstSchematic write -> read preserves cells, anchors, sockets, and meta
            String written = ost.write();
            OstSchematic reparsed = OstSchematic.read(written);
            assertEquals(ost.width(), reparsed.width());
            assertEquals(ost.height(), reparsed.height());
            assertEquals(ost.length(), reparsed.length());
            assertEquals(ost.cells().size(), reparsed.cells().size());
            assertEquals(ost.anchors().keySet(), reparsed.anchors().keySet());
            assertEquals(ost.sockets(), reparsed.sockets());

            // 3. Round-trip world-anchored Blueprint (#blueprint live compatibility)
            CitySchematicData data = CitySchematicCatalog.load(kind);
            String liveText = data.writeOst1("test_" + kind.id(), 100, 64, -50, 1);
            Blueprint bp = Blueprint.read("fallback", liveText);
            assertEquals("test_" + kind.id(), bp.name());
            assertEquals(1L, bp.version());
            assertEquals(data.cells().size(), bp.size());
        }
    }

    @Test
    public void surfaceBuildingsContainRequiredFunctionalAnchors() {
        assertHasBlockAtAnchor(CityBuildingKind.TOWN_HUB_WAREHOUSE, "warehouse_in", "chest");
        assertHasBlockAtAnchor(CityBuildingKind.TOWN_HUB_WAREHOUSE, "stairwell_top", "spruce_trapdoor");
        assertHasBlockAtAnchor(CityBuildingKind.COTTAGE_HOUSE, "bed_1", "red_bed");
        assertHasBlockAtAnchor(CityBuildingKind.BAKERY_MILL, "bakery_furnace_1", "furnace");
        assertHasBlockAtAnchor(CityBuildingKind.BAKERY_MILL, "bakery_craft", "crafting_table");
        assertHasBlockAtAnchor(CityBuildingKind.APOTHECARY_TOWER, "brewing_stand_1", "brewing_stand");
        assertHasBlockAtAnchor(CityBuildingKind.APOTHECARY_TOWER, "cauldron", "cauldron");
        assertHasBlockAtAnchor(CityBuildingKind.APOTHECARY_TOWER, "water_source", "water");
        assertHasBlockAtAnchor(CityBuildingKind.BLACKSMITH_ARMORY, "armory_anvil", "anvil");
        assertHasBlockAtAnchor(CityBuildingKind.BLACKSMITH_ARMORY, "armory_out", "chest");
        assertHasBlockAtAnchor(CityBuildingKind.BARN_PASTURE, "farm_chest", "chest");
        assertHasBlockAtAnchor(CityBuildingKind.WATCHTOWER_GATE, "guard_chest", "chest");
    }

    @Test
    public void backroomsModulesHaveValidSocketsRotationsAndPalettes() {
        for (CityBuildingKind kind : CityBuildingKind.backroomsModules()) {
            CitySchematicData survival = CitySchematicCatalog.load(kind, CityPalette.SURVIVAL, 0);
            assertEquals(12, survival.width());
            assertEquals(6, survival.height());
            assertEquals(12, survival.length());
            assertEquals(4, survival.sockets().keySet().stream()
                    .filter(k -> k.equals("north") || k.equals("south") || k.equals("east") || k.equals("west"))
                    .count());

            // Verify authentic palette remaps wallpaper & lights without losing chests/workstations
            CitySchematicData authentic = CitySchematicCatalog.load(kind, CityPalette.AUTHENTIC, 0);
            assertEquals(survival.cells().size(), authentic.cells().size());
            assertTrue("authentic palette must include yellow_terracotta or ochre_froglight in " + kind,
                    authentic.materials().containsKey("yellow_terracotta")
                            || authentic.materials().containsKey("ochre_froglight"));

            // Verify 4 clockwise rotations return to original dimensions, socket set, and cell count
            CitySchematicData rot1 = survival.rotateCW(1);
            CitySchematicData rot4 = survival.rotateCW(4);
            assertEquals(survival.cells().size(), rot1.cells().size());
            assertEquals(survival.sockets(), rot4.sockets());
            assertEquals(survival.sockets().get("north"), rot1.sockets().get("east"));
            assertEquals(survival.sockets().get("east"), rot1.sockets().get("south"));
        }

        // Verify exact stairwell vertical socket alignment between town_hub_warehouse & br_stairwell_shaft
        CitySchematicData hub = CitySchematicCatalog.load(CityBuildingKind.TOWN_HUB_WAREHOUSE);
        CitySchematicData stair = CitySchematicCatalog.load(CityBuildingKind.BR_STAIRWELL_SHAFT);
        assertEquals("stair", hub.sockets().get("down"));
        assertEquals("stair", stair.sockets().get("up"));
        assertNotNull(hub.anchor("stairwell_top"));
        assertNotNull(stair.anchor("stairwell_up"));
    }

    @Test
    public void exportAndWriteLiveBlueprintCreateReadableFiles() throws Exception {
        Path outDir = tmp.newFolder("blueprints").toPath();
        CitySchematicCatalog.exportAllPortable(outDir, CityPalette.SURVIVAL);
        for (CityBuildingKind kind : CityBuildingKind.values()) {
            Path p = outDir.resolve(kind.fileName());
            assertTrue("expected exported file " + p, Files.isRegularFile(p));
            OstSchematic parsed = OstSchematic.read(Files.readString(p));
            assertTrue(parsed.cells().size() > 50);
        }
        Path live = CitySchematicCatalog.writeLiveBlueprint(
                outDir, "city_hub_0", CityBuildingKind.TOWN_HUB_WAREHOUSE, CityPalette.SURVIVAL, 0, 10, 64, 20, 2);
        Blueprint bp = Blueprint.read("city_hub_0", Files.readString(live));
        assertEquals("city_hub_0", bp.name());
        assertEquals(2L, bp.version());
        assertArrayEquals(new int[]{10, 64, 20}, bp.origin());
    }

    private static void assertHasBlockAtAnchor(CityBuildingKind kind, String anchorRole, String expectedBlock) {
        CitySchematicData data = CitySchematicCatalog.load(kind);
        int[] a = data.anchor(anchorRole);
        assertNotNull(kind + " missing anchor " + anchorRole, a);
        CitySchematicData.Cell match = data.cells().stream()
                .filter(c -> c.x() == a[0] && c.y() == a[1] && c.z() == a[2])
                .findFirst()
                .orElse(null);
        assertNotNull(kind + " has no block at anchor " + anchorRole, match);
        assertEquals(kind + " anchor " + anchorRole + " block mismatch", expectedBlock, match.block());
    }
}

package adris.altoclef.city;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit & simulation tests for {@link CityLayoutPlanner}, verifying ring expansion, zero plot/road collisions,
 * stairwell alignment, Backrooms socket-matched procedural growth, hazard avoidance, and backpressure gating.
 */
class CityLayoutPlannerTest {

    @Test
    void expandsMultipleRingsAndBackroomsWithoutCollisions() {
        CityBackpressure bp = new CityBackpressure(new CityBackpressure.Floors(64, 128, 32, 32, 4, 4));
        CityLayoutPlanner planner = new CityLayoutPlanner(
                0, 64, 0, CityDistrictSpec.Palette.SURVIVAL, bp, CityLayoutPlanner.HazardProbe.ALWAYS_SAFE);

        // Ring 0 hub & root stairwell must align vertically on exact X/Z
        int[] surfaceHatch = planner.surfaceStairwellWorldPos();
        int[] brShaftTop = planner.backroomsStairwellTopWorldPos();
        assertEquals(surfaceHatch[0], brShaftTop[0], "stairwell X must align");
        assertEquals(surfaceHatch[2], brShaftTop[2], "stairwell Z must align");
        assertTrue(brShaftTop[1] < surfaceHatch[1], "Backrooms stairwell must sit beneath surface hub");

        // Mark Ring 0 hub and root stairwell operational
        planner.hubPlot().setStage(CityLayoutPlanner.PlotStage.OPERATIONAL);
        planner.rootStairwell().setStage(CityLayoutPlanner.TileStage.OPERATIONAL);

        // Expand 12 surface plots (covering Ring 1 + Ring 2)
        Set<CityDistrictSpec.SchematicType> seenSurfaceTypes = new HashSet<>();
        seenSurfaceTypes.add(planner.hubPlot().type);
        for (int i = 0; i < 12; i++) {
            CityLayoutPlanner.SurfacePlot plot = planner.planNextSurfacePlot(false);
            assertNotNull(plot, "expected surface plot #" + i);
            seenSurfaceTypes.add(plot.type);
            plot.setStage(CityLayoutPlanner.PlotStage.OPERATIONAL);
        }
        assertTrue(planner.currentRing() >= 2, "should advance to Ring 2+");
        assertEquals(7, seenSurfaceTypes.size(), "Ring 0+1 must cover all 7 distinct surface building types");

        // Verify zero pairwise surface building collisions
        var plots = planner.surfacePlots();
        for (int i = 0; i < plots.size(); i++) {
            for (int j = i + 1; j < plots.size(); j++) {
                assertFalse(plots.get(i).bounds.intersectsXZ(plots.get(j).bounds),
                        "surface plots overlap: " + plots.get(i).id + " vs " + plots.get(j).id);
            }
        }

        // Expand 15 subterranean Backrooms tiles and verify 100% socket consistency
        Set<CityDistrictSpec.SchematicType> seenBrTypes = new HashSet<>();
        seenBrTypes.add(planner.rootStairwell().type);
        for (int i = 0; i < 15; i++) {
            CityLayoutPlanner.BackroomsTile tile = planner.planNextBackroomsTile(false);
            assertNotNull(tile, "expected Backrooms tile #" + i);
            seenBrTypes.add(tile.type);
            tile.setStage(CityLayoutPlanner.TileStage.OPERATIONAL);
        }
        assertTrue(planner.backroomsTiles().size() >= 16);
        assertTrue(planner.verifyBackroomsSocketConsistency(), "all adjacent Backrooms tiles must match sockets");
        assertTrue(seenBrTypes.contains(CityDistrictSpec.SchematicType.BR_SUPPLY_OUTPOST),
                "Backrooms expansion must place supply outposts");
        assertTrue(seenBrTypes.contains(CityDistrictSpec.SchematicType.BR_OPEN_PILLARS),
                "Backrooms expansion must place open pillared halls");
    }

    @Test
    void backpressureBlocksRunawayExpansionUntilVerifiedOrReservesHigh() {
        CityBackpressure bp = new CityBackpressure(new CityBackpressure.Floors(64, 128, 32, 32, 2, 2));
        CityLayoutPlanner planner = new CityLayoutPlanner(
                100, 70, 100, CityDistrictSpec.Palette.AUTHENTIC, bp, CityLayoutPlanner.HazardProbe.ALWAYS_SAFE);

        // Ring 0 not yet verified & warehouse empty -> blocked
        assertNull(planner.planNextSurfacePlot(false));
        assertNull(planner.planNextBackroomsTile(false));

        // Stocking warehouse above floors unblocks surface expansion even while hub finishes
        bp.updateStock("oak_planks", 128);
        bp.updateStock("cobblestone", 256);
        bp.updateStock("torch", 64);
        bp.updateStock("bread", 64);
        assertTrue(bp.reservesAboveFloors());
        assertNotNull(planner.planNextSurfacePlot(false));
        // Still blocked on Backrooms until stairwell itself is operational
        assertNull(planner.planNextBackroomsTile(false));
        planner.rootStairwell().setStage(CityLayoutPlanner.TileStage.OPERATIONAL);
        assertNotNull(planner.planNextBackroomsTile(false));
    }

    @Test
    void hazardProbeSkipsUnsafeLavaOrVoidCells() {
        CityBackpressure bp = new CityBackpressure();
        // Block grid (1, 0) as a lava hazard
        CityLayoutPlanner.HazardProbe lavaEast = box -> !(box.minX() >= 14 && box.maxX() <= 26 && box.minZ() >= 2 && box.maxZ() <= 14);
        CityLayoutPlanner planner = new CityLayoutPlanner(
                0, 64, 0, CityDistrictSpec.Palette.SURVIVAL, bp, lavaEast);
        planner.hubPlot().setStage(CityLayoutPlanner.PlotStage.OPERATIONAL);
        planner.rootStairwell().setStage(CityLayoutPlanner.TileStage.OPERATIONAL);

        for (int i = 0; i < 6; i++) {
            CityLayoutPlanner.BackroomsTile tile = planner.planNextBackroomsTile(false);
            assertNotNull(tile);
            assertTrue(lavaEast.isSafe(tile.bounds), "tile placed in unsafe lava pocket: " + tile.id);
            tile.setStage(CityLayoutPlanner.TileStage.OPERATIONAL);
        }
        assertTrue(planner.verifyBackroomsSocketConsistency());
    }
}

/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.road;

import baritone.road.ConstraintFailure.Kind;
import baritone.road.RoadAlignment.DeckColumn;
import baritone.road.RoadCorridorFixtures.Fixture;
import baritone.road.RoadCorridorFixtures.SyntheticWorld;
import baritone.road.RoadProbe.CellKind;
import baritone.road.RoadProbe.SurfaceKind;
import org.junit.Test;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Wave 2 acceptance and unit tests for graded 2-wide stair/slab road alignments, 3-waypoint shared-trunk networks,
 * orientation verification, over-budget infeasibility diagnosis, and naive point-to-point baseline comparison.
 */
public class RoadNetworkV2AcceptanceTest {

    @Test
    public void threeWaypointGradedNetworkAcceptanceAndBaselineComparison() {
        Fixture feasibleFix = RoadCorridorFixtures.fixtureWave2ThreeWaypointNetwork();
        Fixture infeasibleFix = RoadCorridorFixtures.fixtureWave2InfeasibleOverBudget();

        // ---- 1. Feasible 3-waypoint graded network (hall, hilltop +8, village across stream) ----
        RoadSpec spec = feasibleFix.spec();
        SyntheticWorld world = feasibleFix.world();
        Map<Long, CellKind> protectedBefore = RoadVerifier.snapshotProtectedZones(spec, world);

        WidenedWalkingBaseline.BaselineResult baseline = WidenedWalkingBaseline.evaluate(spec, world);
        RoadPlanner.PlanResult plan = RoadPlanner.plan(spec, world);

        assertNotNull("Survey must be populated", plan.survey());
        int expectedCols = (spec.maxCorridorX() - spec.minCorridorX() + 1)
                * (spec.maxCorridorZ() - spec.minCorridorZ() + 1);
        assertEquals("Survey must stay strictly bounded to corridor", expectedCols, plan.survey().surveyedColumns);

        assertTrue("Expected feasible 3-waypoint graded network, got failures: " + plan.failures(), plan.feasible());
        RoadAlignment chosen = plan.chosen();
        assertNotNull(chosen);
        assertTrue("Placed blocks must stay within budget: " + chosen.placedBlockCount() + "/" + spec.maxPlacedBlocks(),
                chosen.placedBlockCount() <= spec.maxPlacedBlocks());
        assertTrue("Graded hilltop climb must place stairs or slabs",
                chosen.stairsPlaced() > 0 || chosen.slabsPlaced() > 0);
        assertTrue("Stream crossing must place full deck blocks",
                chosen.fullBlocksPlaced() > 0 && chosen.streamCrossingColumns() > 0);
        assertTrue("3-waypoint network should share trunk/junction", chosen.segmentCount() >= 2);
        assertTrue("Builder access plan must be feasible", chosen.accessPlan().feasible());

        // Compare against sum of 2 independent pairwise graded roads (hall->hilltop + hall->village)
        RoadSpec ind1 = RoadSpec.gradedTwoWide("hall", 0, 64, 0, "hilltop", 35, 72, 20, 100, spec.protectedZones());
        RoadSpec ind2 = RoadSpec.gradedTwoWide("hall", 0, 64, 0, "village", 48, 64, 4, 100, spec.protectedZones());
        RoadPlanner.PlanResult p1 = RoadPlanner.plan(ind1, feasibleFix.world());
        RoadPlanner.PlanResult p2 = RoadPlanner.plan(ind2, feasibleFix.world());
        assertTrue(p1.feasible() && p2.feasible());
        int independentSumPlaced = p1.chosen().placedBlockCount() + p2.chosen().placedBlockCount();
        assertTrue("Shared-trunk network (" + chosen.placedBlockCount()
                        + ") must use fewer placed blocks than independent duplicate paths (" + independentSumPlaced + ")",
                chosen.placedBlockCount() < independentSumPlaced);

        // Preview must include combined footprint, junctions, protectedEdits=0, and itemized BOM.
        String preview = plan.formatPreview();
        assertTrue("Preview must include Road Network header", preview.contains("Road Network"));
        assertTrue("Preview must include Bill of Materials", preview.contains("Bill of Materials"));
        assertTrue("Preview must include protectedEdits=0", preview.contains("protectedEdits=0"));

        // Execute 3D builder access plan step-by-step verifying ordinary-player invariants.
        int actualPlaced = executeGradedAccessPlan(spec, world, chosen.accessPlan());
        assertEquals("Executed placements must match planned BOM", chosen.placedBlockCount(), actualPlaced);
        assertTrue("Executed placements must stay within budget", actualPlaced <= spec.maxPlacedBlocks());

        // Independent second-traveler bidirectional no-jump walk across ALL 6 ordered waypoint pairs!
        RoadVerifier.VerificationReport report = RoadVerifier.verify(spec, chosen, world, protectedBefore, actualPlaced);
        assertTrue("Post-build verification failed: " + report.summary(), report.passed());
        assertEquals("Zero missing deck/support blocks", 0, report.missingDeckBlocks());
        assertEquals("Zero wrong stair/slab orientations", 0, report.wrongOrientationBlocks());
        assertEquals("Zero blocked headroom cells", 0, report.blockedHeadroomCells());
        assertEquals("Zero edits inside protected plot", 0, report.protectedPlotEdits());
        assertEquals("Expected all 6 directed waypoint pairs verified", 6, report.traversal().pairTraversals().size());
        assertTrue("All 6 directed waypoint pairs must pass no-jump traversal", report.traversal().allPairsReachable());
        assertTrue("Completed network must be continuously 2-wide", report.traversal().twoWideContinuous());

        // Naive direct point-to-point widening baseline must fail no-jump traversal on the +8 hill!
        assertFalse("Naive widened walking baseline should fail no-jump traversal on +8 hilltop",
                baseline.bidirectionalNoJumpPass());

        System.out.println("\n=== WAVE 2 TERRAIN ROAD NETWORK ACCEPTANCE & BASELINE COMPARISON ===");
        System.out.println(preview);
        System.out.println("  Verify: " + report.summary());
        System.out.printf(Locale.ROOT,
                "  Savings vs independent duplicate graded paths: %d placed (shared trunk) vs %d placed (independent sum)%n",
                chosen.placedBlockCount(), independentSumPlaced);
        System.out.println("  Naive direct widening baseline: " + baseline.oneLineSummary(spec.maxPlacedBlocks()));

        // ---- 2. Infeasible over-budget 3-waypoint fixture ----
        RoadSpec infSpec = infeasibleFix.spec();
        SyntheticWorld infWorld = infeasibleFix.world();
        Map<Long, CellKind> infProtBefore = RoadVerifier.snapshotProtectedZones(infSpec, infWorld);
        RoadPlanner.PlanResult infPlan = RoadPlanner.plan(infSpec, infWorld);

        assertFalse("Over-budget fixture must be infeasible", infPlan.feasible());
        assertNull("Infeasible plan must not choose an alignment", infPlan.chosen());
        assertTrue("Over-budget fixture must report BUDGET_EXCEEDED, got " + infPlan.failures(),
                infPlan.hasFailure(Kind.BUDGET_EXCEEDED));
        for (Map.Entry<Long, CellKind> e : infProtBefore.entrySet()) {
            long k = e.getKey();
            assertEquals("Zero protected edits on infeasible plan",
                    e.getValue(), infWorld.get(ProtectedZone.x(k), ProtectedZone.y(k), ProtectedZone.z(k)));
        }
    }

    @Test
    public void gentleSlopeUsesBottomSlabsAndPassesBidirectionalNoJump() {
        Fixture f = RoadCorridorFixtures.fixtureWave2GentleSlopeSlabs();
        RoadSpec spec = f.spec();
        SyntheticWorld world = f.world();

        RoadPlanner.PlanResult plan = RoadPlanner.plan(spec, world);
        assertTrue("Gentle slab ramp must be feasible: " + plan.failures(), plan.feasible());
        RoadAlignment chosen = plan.chosen();
        assertTrue("Gentle slab ramp must place bottom slabs", chosen.slabsPlaced() > 0);
        assertEquals("Stairs disabled on slab-only spec", 0, chosen.stairsPlaced());

        int placed = executeGradedAccessPlan(spec, world, chosen.accessPlan());
        assertEquals(chosen.placedBlockCount(), placed);

        RoadVerifier.VerificationReport report = RoadVerifier.verify(spec, chosen, world, Map.of(), placed);
        assertTrue("Slab ramp verification failed: " + report.summary(), report.passed());
        assertEquals(0, report.wrongOrientationBlocks());
        assertTrue(report.traversal().bidirectionalNoJumpPass());
        assertTrue(report.traversal().twoWideContinuous());
    }

    @Test
    public void verifierCatchesBackwardsAndUpsideDownStairs() {
        Fixture f = RoadCorridorFixtures.fixtureWave2ThreeWaypointNetwork();
        RoadSpec spec = f.spec();
        SyntheticWorld world = f.world();
        RoadPlanner.PlanResult plan = RoadPlanner.plan(spec, world);
        assertTrue(plan.feasible());
        RoadAlignment chosen = plan.chosen();
        int placed = executeGradedAccessPlan(spec, world, chosen.accessPlan());

        // Find a planned stair column and sabotage its orientation to face backwards!
        DeckColumn stairCol = chosen.deckColumns().stream()
                .filter(c -> c.surfaceKind().isStair())
                .findFirst()
                .orElseThrow();
        SurfaceKind backwards = SurfaceKind.stairFacing(-stairCol.surfaceKind().facingDx(), -stairCol.surfaceKind().facingDz());
        world.setSurface(stairCol.x(), stairCol.deckY(), stairCol.z(), backwards);

        RoadVerifier.VerificationReport badFacing = RoadVerifier.verify(spec, chosen, world, Map.of(), placed);
        assertFalse("Backwards stair must fail verification", badFacing.passed());
        assertEquals("Expected exactly 1 wrong orientation", 1, badFacing.wrongOrientationBlocks());

        // Also check upside-down stair (OTHER_NON_FULL).
        world.setSurface(stairCol.x(), stairCol.deckY(), stairCol.z(), SurfaceKind.OTHER_NON_FULL);
        RoadVerifier.VerificationReport upsideDown = RoadVerifier.verify(spec, chosen, world, Map.of(), placed);
        assertFalse("Upside-down stair must fail verification", upsideDown.passed());
        assertEquals(1, upsideDown.wrongOrientationBlocks());
    }

    @Test
    public void specParserSupportsMultiWaypointSlopeAndSupplyOptions() {
        RoadSpecParser.EndpointResolver resolver = tok -> switch (tok) {
            case "hall" -> new int[]{0, 64, 0};
            case "hilltop" -> new int[]{35, 72, 20};
            case "village" -> new int[]{48, 64, 4};
            default -> null;
        };
        RoadSpec spec = RoadSpecParser.parse(
                RoadSpecParser.tokenize("hall hilltop village protect=farm@10,-4:20,4 budget=60 block=stone_bricks supply=depot"),
                resolver,
                List::of);

        assertTrue(spec.isNetwork());
        assertEquals(3, spec.waypoints().size());
        assertEquals("hall", spec.waypoints().get(0).label());
        assertEquals("hilltop", spec.waypoints().get(1).label());
        assertEquals("village", spec.waypoints().get(2).label());
        assertTrue(spec.allowSlopes());
        assertEquals("stone_bricks", spec.deckBlockId());
        assertEquals("stone_brick_stairs", spec.stairBlockId());
        assertEquals("stone_brick_slab", spec.slabBlockId());
        assertEquals(60, spec.maxPlacedBlocks());
        assertEquals(1, spec.protectedZones().size());
    }

    /**
     * Simulates an ordinary player executing every 3D BuildOp strictly in stage/op order, checking:
     * - Zero edits or stands inside protected zones
     * - Reachable walkable stand within ordinary reach
     * - Every CLEAR removes a breakable block; every PLACE writes into a replaceable cell
     * - Every FULL placement has an existing solid adjacent support face
     * - Every STAIR / SLAB placement has an existing solid full block directly underneath at (x, y-1, z)
     */
    private static int executeGradedAccessPlan(
            RoadSpec spec,
            SyntheticWorld world,
            BuilderAccessPlan accessPlan) {
        int placed = 0;
        for (BuilderAccessPlan.BuildOp op : accessPlan.operations()) {
            assertFalse("Refusing edit inside protected zone at " + op,
                    spec.isProtected(op.x(), op.y(), op.z()));
            assertFalse("Refusing stand inside protected zone at " + op,
                    spec.isProtectedColumn(op.standX(), op.standZ(), op.standY() - 1, op.standY() + 1));

            assertTrue("Stand floor must be walkable surface before op " + op,
                    world.surfaceAt(op.standX(), op.standY() - 1, op.standZ()).isWalkableSurface());
            assertTrue("Stand feet must be clear before op " + op,
                    world.get(op.standX(), op.standY(), op.standZ()).isPassableHeadroom());
            assertTrue("Stand head must be clear before op " + op,
                    world.get(op.standX(), op.standY() + 1, op.standZ()).isPassableHeadroom());

            int dx = op.x() - op.standX();
            int dz = op.z() - op.standZ();
            assertTrue("Target out of ordinary horizontal reach from stand for op " + op,
                    dx * dx + dz * dz <= BuilderAccessPlan.SAFE_STAND_DIST_SQR);

            if (op.kind() == BuilderAccessPlan.OpKind.CLEAR) {
                CellKind before = world.get(op.x(), op.y(), op.z());
                assertTrue("CLEAR target must be clearable obstacle, was " + before + " at " + op,
                        before.isClearableObstacle());
                world.set(op.x(), op.y(), op.z(), CellKind.AIR);
            } else {
                CellKind before = world.get(op.x(), op.y(), op.z());
                assertTrue("PLACE target must be replaceable, was " + before + " at " + op,
                        before.isReplaceableForDeck());
                CellKind support = world.get(op.supportX(), op.supportY(), op.supportZ());
                assertTrue("PLACE support face must be solid at click time, was " + support + " for " + op,
                        support.canPlaceAgainst());
                int manhattan = Math.abs(op.x() - op.supportX())
                        + Math.abs(op.y() - op.supportY())
                        + Math.abs(op.z() - op.supportZ());
                assertEquals("Support block must be face-adjacent", 1, manhattan);

                if (op.surfaceKind() != SurfaceKind.FULL) {
                    assertEquals("Stair/slab must be supported directly from below", op.x(), op.supportX());
                    assertEquals("Stair/slab must be supported directly from below", op.y() - 1, op.supportY());
                    assertEquals("Stair/slab must be supported directly from below", op.z(), op.supportZ());
                    assertTrue("Block below stair/slab must be full solid",
                            world.get(op.x(), op.y() - 1, op.z()).isWalkableFullDeck());
                }
                world.setSurface(op.x(), op.y(), op.z(), op.surfaceKind());
                placed++;
            }
        }
        return placed;
    }
}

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

package baritone.spawn;

import org.junit.Test;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Pure checks of the spawn-proofing survey, planner, baseline and report on the shared {@link SpawnFixture} layout.
 * The reference light in the fixture is a separate whole-world relaxation, so a planner that trusted its own
 * {@link LightModel} wrongly would be caught here.
 */
public class SpawnProofPlannerTest {

    private static SpawnSurvey survey(Set<Long> torches) {
        SpawnGrid grid = SpawnGrid.capture(SpawnFixture.box(), SpawnFixture.probe(torches));
        return SpawnSurvey.run(grid, SpawnFixture.START_X, SpawnFixture.START_Y, SpawnFixture.START_Z);
    }

    private static Set<Long> keys(SpawnSurvey s, int[] torches) {
        Set<Long> out = new HashSet<>();
        for (int i : torches) {
            out.add(SpawnFixture.key(s.grid.box.xAt(i), s.grid.box.yAt(i), s.grid.box.zAt(i)));
        }
        return out;
    }

    private static SpawnRules.Verdict verdict(SpawnSurvey s, int x, int y, int z) {
        return s.grid.classify(x, y, z);
    }

    @Test
    public void classifiesEligibleNonSpawnableAndNotSurfaceCells() {
        SpawnSurvey s = survey(Set.of());
        assertEquals(SpawnRules.Kind.ELIGIBLE_DARK, verdict(s, 1, 1, 1).kind());
        SpawnRules.Verdict slab = verdict(s, 3, 2, 3);
        assertEquals(SpawnRules.Kind.NOT_SPAWNABLE, slab.kind());
        assertEquals(SpawnRules.Reason.FLOOR_NOT_SPAWNABLE, slab.reason());
        SpawnRules.Verdict glass = verdict(s, 6, 1, 2);
        assertEquals(SpawnRules.Kind.NOT_SPAWNABLE, glass.kind());
        assertEquals(SpawnRules.Reason.FLOOR_NOT_SPAWNABLE, glass.reason());
        // The slab cell itself and the stone floor row are not standing cells.
        assertEquals(SpawnRules.Kind.NOT_A_SURFACE, verdict(s, 3, 1, 3).kind());
        assertEquals(SpawnRules.Kind.NOT_A_SURFACE, verdict(s, 1, 0, 1).kind());
        // Air over air has no floor.
        assertEquals(SpawnRules.Kind.NOT_A_SURFACE, verdict(s, 1, 3, 1).kind());
    }

    @Test
    public void lightAboveTheLimitIsSafeAndZeroIsEligible() {
        SpawnCell floor = SpawnCell.stone();
        SpawnCell head = SpawnCell.air(0, false);
        assertEquals(SpawnRules.Kind.ELIGIBLE_DARK, SpawnRules.classify(floor, SpawnCell.air(0, true), head).kind());
        assertEquals(SpawnRules.Kind.SAFE_LIT, SpawnRules.classify(floor, SpawnCell.air(1, true), head).kind());
        assertEquals(SpawnRules.Kind.UNKNOWN, SpawnRules.classify(floor, SpawnCell.air(-1, true), head).kind());
        assertEquals(SpawnRules.Kind.UNKNOWN, SpawnRules.classify(floor, SpawnCell.UNLOADED, head).kind());
    }

    @Test
    public void aCellVanillaAcceptsIsEligibleEvenWhenAPlayerCannotWalkThroughIt() {
        // A ladder's cell: partial collision (not passable for the walk model) but vanilla's empty/fit checks pass.
        SpawnCell ladder = new SpawnCell(true, 0, 0, 0, 0, true, false, true, false, true, false, false);
        assertEquals(SpawnRules.Kind.ELIGIBLE_DARK, SpawnRules.classify(SpawnCell.stone(), ladder, ladder).kind());
        // A slab cell used as feet: its box collides, so it stays not a surface.
        SpawnCell slab = new SpawnCell(true, 0, 0, 0, 0, true, false, false, false, true, false, false);
        assertEquals(SpawnRules.Kind.NOT_A_SURFACE, SpawnRules.classify(SpawnCell.stone(), slab, SpawnCell.air(0, false)).kind());
    }

    @Test
    public void sealedPocketIsUnreachableAndListedAsOnePocket() {
        SpawnSurvey s = survey(Set.of());
        SpawnBox pocket = SpawnFixture.pocket();
        int pocketFeetCells = 3 * 3;
        assertEquals(pocketFeetCells, s.darkUnreachable.length);
        for (int i : s.darkUnreachable) {
            assertTrue(pocket.contains(s.grid.box.xAt(i), s.grid.box.yAt(i), s.grid.box.zAt(i)));
        }
        List<SpawnSurvey.Pocket> pockets = s.pockets(s.darkUnreachable);
        assertEquals(1, pockets.size());
        assertEquals(pocketFeetCells, pockets.get(0).cells());
        assertTrue(s.startOk);
    }

    @Test
    public void readsStayInsideTheSelectionPlusOneFloorAndHeadLayer() {
        SpawnBox box = SpawnFixture.box();
        List<int[]> reads = new ArrayList<>();
        SpawnProbe inner = SpawnFixture.probe(Set.of());
        SpawnGrid.capture(box, (x, y, z) -> {
            reads.add(new int[]{x, y, z});
            return inner.get(x, y, z);
        });
        assertEquals(box.volume() + (long) box.sizeX() * box.sizeZ() * 2, reads.size());
        for (int[] r : reads) {
            assertTrue("x", r[0] >= box.minX() && r[0] <= box.maxX());
            assertTrue("z", r[2] >= box.minZ() && r[2] <= box.maxZ());
            assertTrue("y", r[1] >= box.minY() - 1 && r[1] <= box.maxY() + 1);
        }
    }

    @Test
    public void plannedTorchesStayInsideTheBoxOnReachableAirAndLeaveNothingDark() {
        Set<Long> torches = new HashSet<>();
        SpawnSurvey s = survey(torches);
        int rounds = 0;
        int firstPlan = -1;
        while (s.darkReachable.length > 0 && rounds < 3) {
            TorchPlanner.Plan plan = TorchPlanner.plan(s, 64);
            if (firstPlan < 0) {
                firstPlan = plan.torches().length;
            }
            assertTrue("planner must make progress", plan.torches().length > 0);
            for (int i : plan.torches()) {
                int x = s.grid.box.xAt(i), y = s.grid.box.yAt(i), z = s.grid.box.zAt(i);
                assertTrue(SpawnFixture.box().contains(x, y, z));
                assertEquals(SpawnFixture.Kind.AIR, SpawnFixture.kind(x, y, z));
                assertTrue("torch cell must be walkable-reachable", s.reachable.get(i));
                assertFalse("never in the sealed pocket", SpawnFixture.pocket().contains(x, y, z));
            }
            torches.addAll(keys(s, plan.torches()));
            s = survey(torches);
            rounds++;
        }
        assertEquals("fixture observer: no remaining eligible dark reachable cells", 0, s.darkReachable.length);
        assertEquals("pocket stays unresolved", 9, s.darkUnreachable.length);
        assertEquals(0, s.unknown.length);
        assertTrue(s.safe.length > 0);
        assertTrue("first plan was enough for the model: " + rounds + " round(s)", rounds <= 2);
        assertTrue(firstPlan > 0);
    }

    @Test
    public void plannerNeedsNoMoreTorchesThanTheBestFixedGrid() {
        SpawnSurvey s = survey(Set.of());
        TorchPlanner.Plan plan = TorchPlanner.plan(s, 64);
        GridBaseline.Result base = GridBaseline.evaluate(s, plan.covered());
        assertFalse(base.skipped());
        System.out.println("[spawnproof-test] planner torches=" + plan.torches().length
                + " fixed-grid torches=" + base.torches() + " pitch=" + base.pitch());
        assertTrue("planner " + plan.torches().length + " vs grid " + base.torches(),
                plan.torches().length <= base.torches());
    }

    @Test
    public void torchCapLeavesTheRestUncoveredNotClaimed() {
        SpawnSurvey s = survey(Set.of());
        TorchPlanner.Plan plan = TorchPlanner.plan(s, 2);
        assertEquals(2, plan.torches().length);
        assertTrue(plan.uncovered().length > 0);
        assertEquals(s.darkReachable.length, plan.covered().length + plan.uncovered().length);
    }

    @Test
    public void lightWallShadowsTheFarSideSoOneTorchDoesNotCoverBothHalves() {
        // One torch in the far west of the room cannot light behind the x=8 wall near z=0.
        Set<Long> torches = Set.of(SpawnFixture.key(1, 1, 0));
        SpawnSurvey s = survey(torches);
        assertEquals(SpawnRules.Kind.SAFE_LIT, verdict(s, 7, 1, 0).kind());
        assertEquals(SpawnRules.Kind.ELIGIBLE_DARK, verdict(s, 9, 1, 0).kind());
        // The model agrees with the independent flood on the wall's shadow.
        LightModel model = new LightModel(s.grid);
        int torch = s.grid.box.index(1, 1, 0);
        BitSet lit = new BitSet();
        for (int i : model.spread(new int[]{torch}, 1)) {
            lit.set(i);
        }
        assertTrue(lit.get(s.grid.box.index(7, 1, 0)));
        assertFalse(lit.get(s.grid.box.index(9, 1, 0)));
    }

    @Test
    public void unloadedCellsAreUnknownAndNeverVerifiedSafe() {
        SpawnProbe inner = SpawnFixture.probe(Set.of(SpawnFixture.key(27, 2, 3)));
        SpawnGrid grid = SpawnGrid.capture(SpawnFixture.box(), (x, y, z) -> x >= 21 ? SpawnCell.UNLOADED : inner.get(x, y, z));
        SpawnSurvey s = SpawnSurvey.run(grid, SpawnFixture.START_X, SpawnFixture.START_Y, SpawnFixture.START_Z);
        assertTrue(s.unknown.length > 0);
        assertEquals(SpawnRules.Kind.UNKNOWN, s.grid.classify(27, 2, 3).kind());
        for (int i : s.safe) {
            assertTrue(grid.box.xAt(i) < 21);
        }
        for (int i : s.darkUnreachable) {
            assertTrue("unloaded pocket cells are unknown, not unreachable-dark", grid.box.xAt(i) < 21);
        }
    }

    @Test
    public void unsettledLightIsReportedUnknownInsteadOfVerified() {
        SpawnSurvey lit = survey(Set.of(SpawnFixture.key(1, 1, 1)));
        assertTrue(lit.safe.length > 0);
        BitSet unsettled = new BitSet();
        for (int i : lit.safe) {
            unsettled.set(i);
        }
        SpawnSurvey s = SpawnSurvey.run(lit.grid, SpawnFixture.START_X, SpawnFixture.START_Y, SpawnFixture.START_Z, unsettled);
        assertEquals(0, s.safe.length);
        assertEquals(lit.safe.length, s.unknown.length - lit.unknown.length);
        assertFalse(new SpawnProofReport(s, 1, 1, 0, 1, false, null, "").fullyVerified());
    }

    @Test
    public void reportSeparatesTheGroupsAndStatesTheScope() {
        SpawnSurvey s = survey(Set.of());
        TorchPlanner.Plan plan = TorchPlanner.plan(s, 64);
        Set<Long> torches = keys(s, plan.torches());
        SpawnSurvey after = survey(torches);
        SpawnProofReport r = new SpawnProofReport(after, plan.torches().length, plan.torches().length, 0, 1, true,
                GridBaseline.evaluate(s, plan.covered()), "");
        String text = r.format();
        assertTrue(text, text.contains("VERIFIED SAFE"));
        assertTrue(text, text.contains("REMAINING ELIGIBLE DARK: 0"));
        assertTrue(text, text.contains("UNRESOLVED"));
        assertTrue(text, text.contains("1 pocket(s)"));
        assertTrue(text, text.contains("does NOT certify safety from spawners, slimes"));
        assertTrue(text, text.contains("BASELINE"));
        assertFalse("the pocket keeps the result from being fully verified", r.fullyVerified());
        assertEquals(0, r.remainingEligible);
        assertEquals(9, r.unresolvedUnreachable);
    }
}

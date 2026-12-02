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

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Wave 2 Ostinato planner + baseline verification on the multi-room base + open-sky courtyard + connected cave
 * fixture ({@link SpawnBaseFixture}): verifies 0 remaining dark cells under independent reference light,
 * 1 unresolved sealed pocket (9 cells), 0 out-of-box placements, and torch count strictly lower than BOTH
 * fixed-grid baselines (best-offset and corner-anchored) AND naive one-by-one lighting.
 */
public class SpawnProofBaseFixtureTest {

    @Test
    public void baseWidePlanBeatsFixedGridAndNaiveOneByOneWithZeroRemainingDark() {
        SpawnBox box = SpawnBaseFixture.box();
        SpawnSurvey initial = SpawnSurvey.run(
                SpawnGrid.capture(box, SpawnBaseFixture.probe(Set.of())),
                SpawnBaseFixture.BOT_A_X, SpawnBaseFixture.BOT_A_Y, SpawnBaseFixture.BOT_A_Z);
        assertTrue(initial.startOk);
        assertTrue("base must have substantial reachable dark floor", initial.darkReachable.length > 400);

        // Sealed pocket must be strictly unreachable (3x3 = 9 cells in 1 pocket).
        assertEquals(9, initial.darkUnreachable.length);
        List<SpawnSurvey.Pocket> pockets = initial.pockets(initial.darkUnreachable);
        assertEquals(1, pockets.size());
        assertEquals(9, pockets.get(0).cells());
        for (int idx : initial.darkUnreachable) {
            assertTrue(SpawnBaseFixture.pocket().contains(box.xAt(idx), box.yAt(idx), box.zAt(idx)));
        }

        // Non-spawnable surfaces (bottom slabs + glass) must be classified NOT_SPAWNABLE.
        assertEquals(SpawnRules.Kind.NOT_SPAWNABLE, initial.grid.classify(3, 2, 3).kind()); // Room 1 slab
        assertEquals(SpawnRules.Kind.NOT_SPAWNABLE, initial.grid.classify(12, 1, 4).kind()); // Room 3 glass
        assertEquals(SpawnRules.Kind.NOT_SPAWNABLE, initial.grid.classify(20, 2, 13).kind()); // Courtyard slab

        TorchPlanner.Plan plan = TorchPlanner.plan(initial, 256);
        assertEquals("plan must cover every reachable dark cell", 0, plan.uncovered().length);

        Set<Long> placed = new HashSet<>();
        for (int idx : plan.torches()) {
            int x = box.xAt(idx), y = box.yAt(idx), z = box.zAt(idx);
            assertTrue("torch must stay inside selection", box.contains(x, y, z));
            assertFalse("torch must never be placed in sealed pocket", SpawnBaseFixture.pocket().contains(x, y, z));
            placed.add(SpawnFixture.key(x, y, z));
        }

        // Independent whole-world reference light verification.
        SpawnSurvey after = SpawnSurvey.run(
                SpawnGrid.capture(box, SpawnBaseFixture.probe(placed)),
                SpawnBaseFixture.BOT_A_X, SpawnBaseFixture.BOT_A_Y, SpawnBaseFixture.BOT_A_Z);
        assertEquals("independent reference observer finds 0 remaining dark reachable cells", 0, after.darkReachable.length);
        assertEquals("sealed pocket remains unresolved", 9, after.darkUnreachable.length);
        assertEquals(0, after.unknown.length);

        GridBaseline.Result base = GridBaseline.evaluate(initial, plan.covered());
        assertFalse("fixed-grid baseline must evaluate cleanly", base.skipped());
        assertTrue("naive baseline must evaluate cleanly", base.naiveTorches() > 0);

        System.out.println("[spawnproof-v2-base] reachableDark=" + initial.darkReachable.length
                + " plannerTorches=" + plan.torches().length
                + " fixedGridBest=" + base.torches() + "(pitch " + base.pitch() + ")"
                + " fixedGridAnchored=" + base.anchoredTorches() + "(pitch " + base.anchoredPitch() + ")"
                + " naiveOneByOne=" + base.naiveTorches()
                + " unresolvedPocket=" + after.darkUnreachable.length);

        assertTrue("planner (" + plan.torches().length + ") must be STRICTLY lower than best fixed-grid (" + base.torches() + ")",
                plan.torches().length < base.torches());
        assertTrue("planner (" + plan.torches().length + ") must be STRICTLY lower than anchored fixed-grid (" + base.anchoredTorches() + ")",
                plan.torches().length < base.anchoredTorches());
        assertTrue("planner (" + plan.torches().length + ") must be STRICTLY lower than naive one-by-one (" + base.naiveTorches() + ")",
                plan.torches().length < base.naiveTorches());
    }
}

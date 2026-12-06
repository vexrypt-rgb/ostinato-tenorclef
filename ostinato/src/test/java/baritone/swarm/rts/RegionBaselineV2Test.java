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

package baritone.swarm.rts;

import baritone.swarm.rts.BlueprintRepairSession.CellObservation;
import baritone.swarm.rts.RegionBaseline.Entry;
import baritone.swarm.rts.RegionBaseline.Origin;
import baritone.swarm.rts.RegionBaseline.PolicyMode;
import baritone.swarm.rts.RegionBaseline.Report;
import baritone.swarm.rts.RegionBaseline.Selection;
import baritone.swarm.rts.RegionBaseline.Verdict;
import org.junit.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Ostinato: Wave 2 region upkeep tests covering standing policies, cycle safety cap,
 * out-of-policy/container review, approved families, persistence round-trip, and Phase 8.1 invariants.
 */
public class RegionBaselineV2Test {

    // 10x4 outer wall: 40 cells (x=0..9, y=64..67, z=0)
    private static final int[] WALL_BOX = {0, 64, 0, 9, 67, 0};

    private static final class FakeWorld implements BlueprintRepairSession.WorldReader {
        final Map<Long, CellObservation> blocks = new HashMap<>();
        final Set<Long> unloaded = new java.util.HashSet<>();

        void set(int x, int y, int z, String block) {
            blocks.put(Blueprint.cellKey(x, y, z), CellObservation.of(block, Map.of()));
        }

        void set(int x, int y, int z, String block, Map<String, String> props) {
            blocks.put(Blueprint.cellKey(x, y, z), CellObservation.of(block, props));
        }

        void clear(int x, int y, int z) {
            blocks.remove(Blueprint.cellKey(x, y, z));
        }

        @Override
        public CellObservation read(int x, int y, int z) {
            long k = Blueprint.cellKey(x, y, z);
            if (unloaded.contains(k)) {
                return CellObservation.unloaded();
            }
            return blocks.getOrDefault(k, CellObservation.air());
        }
    }

    private static FakeWorld buildWall() {
        FakeWorld w = new FakeWorld();
        for (int x = 0; x <= 9; x++) {
            for (int y = 64; y <= 67; y++) {
                w.set(x, y, 0, "stone_bricks");
            }
        }
        return w;
    }

    private static RegionBaseline snapshotWithDoorway(FakeWorld w) {
        RegionBaseline b = new RegionBaseline("outer_wall", "sp:upkeep_v2", "minecraft:overworld", WALL_BOX, 100L);
        for (int x = 0; x <= 9; x++) {
            for (int y = 64; y <= 67; y++) {
                CellObservation o = w.read(x, y, 0);
                b.capture(new Entry(x, y, 0, o.block(), o.properties(), Origin.SNAPSHOT));
            }
        }
        // Register doorway at x=2, y=64..65
        w.clear(2, 64, 0);
        w.clear(2, 65, 0);
        b.accept(2, 64, 0, "air", Map.of());
        b.accept(2, 65, 0, "air", Map.of());
        b.setPolicyMode(PolicyMode.RESTORE_MISSING_MASONRY);
        b.setMaxBlocksPerCycle(16);
        b.setSupplyChest(new int[]{0, 64, -3});
        b.setAutoUpkeep(true);
        return b;
    }

    @Test
    public void passCase1SmallMasonryDamageRestoresExactPatchAndPreservesDoorway() {
        FakeWorld w = buildWall();
        RegionBaseline b = RegionBaseline.read(snapshotWithDoorway(w).write());

        // 6 missing masonry blocks (x=5..7, y=65..66)
        for (int x = 5; x <= 7; x++) {
            for (int y = 65; y <= 66; y++) {
                w.clear(x, y, 0);
            }
        }
        Report r = b.diff(w, id -> id.equals("chest") || id.equals("barrel"), Selection.NONE);
        assertFalse(r.capExceeded());
        assertEquals(6, r.restore());
        assertEquals(0, r.review());
        assertEquals(0, r.unknown());
        assertEquals(34, r.matched());

        Blueprint bp = b.restoreBlueprint(r, RegionBaseline.repairBlueprintName(b.name()));
        assertEquals(6, bp.size());
        assertNull("doorway lower cell must never be restored", bp.at(2, 64, 0));
        assertNull("doorway upper cell must never be restored", bp.at(2, 65, 0));
        assertEquals(Map.of("stone_bricks", 6), RegionSupplyPlan.billOfMaterials(bp));
    }

    @Test
    public void passCase2LargeRemovalExceedingCapPausesAndFlagsAllForReview() {
        FakeWorld w = buildWall();
        RegionBaseline b = RegionBaseline.read(snapshotWithDoorway(w).write());

        // 24 missing masonry blocks (x=4..9, y=64..67 = 6x4 = 24 > cap 16)
        for (int x = 4; x <= 9; x++) {
            for (int y = 64; y <= 67; y++) {
                w.clear(x, y, 0);
            }
        }
        Report r = b.diff(w, id -> false, Selection.NONE);
        assertTrue("24 missing > cap 16 must trip safety cap", r.capExceeded());
        assertEquals(16, r.capLimit());
        assertEquals(24, r.capCandidateCount());
        assertEquals("must NOT auto-restore any cell when cap is exceeded", 0, r.restore());
        assertEquals(24, r.review());
        assertTrue(r.summary().contains("PAUSED"));
        for (RegionBaseline.Finding f : r.of(Verdict.REVIEW)) {
            assertTrue(f.reason().contains("exceeds policy cap (24 > 16)"));
        }

        // Explicit player confirmation bypasses the standing cap.
        Report confirmed = b.diff(w, id -> false, Selection.NONE, true);
        assertFalse(confirmed.capExceeded());
        assertEquals(24, confirmed.restore());
        assertEquals(0, confirmed.review());

        // Explicit selection only restores the chosen cells, leaving the rest reviewed.
        Selection explicitPatch = new Selection(Set.of(), List.of(new int[]{4, 64, 0, 5, 65, 0}));
        Report partialExplicit = b.diff(w, id -> false, explicitPatch, false);
        assertTrue("remaining 20 standing cells still exceed cap 16", partialExplicit.capExceeded());
        assertEquals(4, partialExplicit.restore());
        assertEquals(20, partialExplicit.review());
    }

    @Test
    public void passCase3ContainerAndOutOfPolicyEditsAreUntouchedAndReviewed() {
        FakeWorld w = buildWall();
        RegionBaseline b = RegionBaseline.read(snapshotWithDoorway(w).write());

        // Container placed in wall
        w.set(4, 64, 0, "barrel");
        // Out-of-policy edits: player replaced stone_bricks with oak_planks and glass
        w.set(5, 65, 0, "oak_planks");
        w.set(6, 65, 0, "glass");
        // Separate 2 missing masonry blocks (in policy)
        w.clear(8, 65, 0);
        w.clear(8, 66, 0);

        Report r = b.diff(w, id -> id.equals("chest") || id.equals("barrel"), Selection.NONE);
        assertFalse(r.capExceeded());
        assertEquals(2, r.restore());
        assertEquals(3, r.review());

        Blueprint bp = b.restoreBlueprint(r, RegionBaseline.repairBlueprintName(b.name()));
        assertEquals(2, bp.size());
        assertNull("barrel must never be overwritten", bp.at(4, 64, 0));
        assertNull("oak_planks edit must never be overwritten", bp.at(5, 65, 0));
        assertNull("glass edit must never be overwritten", bp.at(6, 65, 0));

        List<RegionBaseline.Finding> reviews = r.of(Verdict.REVIEW);
        assertTrue(reviews.stream().anyMatch(f -> f.x() == 4 && f.reason().contains("container")));
        assertTrue(reviews.stream().anyMatch(f -> f.x() == 5 && f.reason().contains("out-of-policy")));
        assertTrue(reviews.stream().anyMatch(f -> f.x() == 6 && f.reason().contains("out-of-policy")));
    }

    @Test
    public void nonMasonryExpectedCellIsReviewedUnderMasonryOnlyPolicy() {
        FakeWorld w = buildWall();
        RegionBaseline b = snapshotWithDoorway(w);
        // Player accepted an oak_planks decorative inset, which later disappears.
        w.set(3, 66, 0, "oak_planks");
        b.accept(3, 66, 0, "oak_planks", Map.of());
        w.clear(3, 66, 0);

        Report r = b.diff(w, id -> false, Selection.NONE);
        assertEquals(0, r.restore());
        assertEquals(1, r.review());
        assertTrue(r.of(Verdict.REVIEW).get(0).reason().contains("non-masonry"));
    }

    @Test
    public void restoreApprovedFamiliesRestoresOnlyApprovedFamiliesAndNeverOverwritesReplacements() {
        FakeWorld w = new FakeWorld();
        RegionBaseline b = new RegionBaseline("mix", "sp:w", "minecraft:overworld", new int[]{0, 64, 0, 3, 64, 0}, 1L);
        b.capture(new Entry(0, 64, 0, "stone_bricks", Map.of(), Origin.SNAPSHOT));
        b.capture(new Entry(1, 64, 0, "oak_log", Map.of("axis", "y"), Origin.SNAPSHOT));
        b.capture(new Entry(2, 64, 0, "oak_planks", Map.of(), Origin.SNAPSHOT));
        b.capture(new Entry(3, 64, 0, "stone_bricks", Map.of(), Origin.SNAPSHOT));
        b.setPolicyMode(PolicyMode.RESTORE_APPROVED_FAMILIES);
        b.setApprovedFamilies(List.of("masonry", "oak_log"));
        b.setMaxBlocksPerCycle(10);

        // 0: missing masonry -> RESTORE
        w.clear(0, 64, 0);
        // 1: oak_log wrong axis -> RESTORE (approved family + same block wrong state)
        w.set(1, 64, 0, "oak_log", Map.of("axis", "x"));
        // 2: oak_planks missing -> REVIEW (not in approved families)
        w.clear(2, 64, 0);
        // 3: stone_bricks replaced with dirt -> REVIEW (out-of-policy replacement)
        w.set(3, 64, 0, "dirt");

        Report r = RegionBaseline.read(b.write()).diff(w, id -> false, Selection.NONE);
        assertEquals(2, r.restore());
        assertEquals(2, r.review());
        assertTrue(r.of(Verdict.RESTORE).stream().anyMatch(f -> f.x() == 0));
        assertTrue(r.of(Verdict.RESTORE).stream().anyMatch(f -> f.x() == 1));
        assertTrue(r.of(Verdict.REVIEW).stream().anyMatch(f -> f.x() == 2 && f.reason().contains("not approved")));
        assertTrue(r.of(Verdict.REVIEW).stream().anyMatch(f -> f.x() == 3 && f.reason().contains("replacement")));
    }

    @Test
    public void unloadedCellsNeverCountTowardCapOrRestore() {
        FakeWorld w = buildWall();
        RegionBaseline b = snapshotWithDoorway(w);
        // Mark 20 cells unloaded + 4 cells missing masonry (4 <= cap 16)
        for (int x = 0; x <= 4; x++) {
            for (int y = 64; y <= 67; y++) {
                w.unloaded.add(Blueprint.cellKey(x, y, 0));
            }
        }
        for (int x = 6; x <= 7; x++) {
            for (int y = 65; y <= 66; y++) {
                w.clear(x, y, 0);
            }
        }
        Report r = b.diff(w, id -> false, Selection.NONE);
        assertFalse("unloaded cells must not count toward cap", r.capExceeded());
        assertEquals(20, r.unknown());
        assertEquals(4, r.restore());
        assertEquals(0, r.review());
    }

    @Test
    public void persistenceRoundTripPreservesWave2PolicyCapFamiliesSupplyAndAutoUpkeep() {
        FakeWorld w = buildWall();
        RegionBaseline b = snapshotWithDoorway(w);
        b.setPolicyMode(PolicyMode.RESTORE_APPROVED_FAMILIES);
        b.setMaxBlocksPerCycle(12);
        b.setApprovedFamilies(List.of("masonry", "timber"));
        b.setSupplyChest(new int[]{3, 64, -2});
        b.setAutoUpkeep(true);
        b.setCheckIntervalTicks(60);

        String serialized = b.write();
        RegionBaseline reloaded = RegionBaseline.read(serialized);
        assertEquals(serialized, reloaded.write());
        assertEquals(PolicyMode.RESTORE_APPROVED_FAMILIES, reloaded.policyMode());
        assertEquals(12, reloaded.maxBlocksPerCycle());
        assertEquals(Set.of("masonry", "timber"), reloaded.approvedFamilies());
        assertArrayEquals(new int[]{3, 64, -2}, reloaded.supplyChest());
        assertTrue(reloaded.autoUpkeep());
        assertEquals(60, reloaded.checkIntervalTicks());
    }

    @Test
    public void masonryClassificationExcludesNonMasonryAndIncludesStoneBrickVariants() {
        assertTrue(RegionBaseline.isMasonryBlock("stone_bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("cracked_stone_bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("mossy_stone_bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("stone_brick_stairs"));
        assertTrue(RegionBaseline.isMasonryBlock("stone_brick_slab"));
        assertTrue(RegionBaseline.isMasonryBlock("stone_brick_wall"));
        assertTrue(RegionBaseline.isMasonryBlock("cobblestone"));
        assertTrue(RegionBaseline.isMasonryBlock("deepslate_bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("polished_blackstone_bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("cut_sandstone"));
        assertTrue(RegionBaseline.isMasonryBlock("bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("mud_bricks"));
        assertTrue(RegionBaseline.isMasonryBlock("white_concrete"));

        assertFalse(RegionBaseline.isMasonryBlock("oak_planks"));
        assertFalse(RegionBaseline.isMasonryBlock("oak_log"));
        assertFalse(RegionBaseline.isMasonryBlock("oak_stairs"));
        assertFalse(RegionBaseline.isMasonryBlock("chest"));
        assertFalse(RegionBaseline.isMasonryBlock("barrel"));
        assertFalse(RegionBaseline.isMasonryBlock("furnace"));
        assertFalse(RegionBaseline.isMasonryBlock("glass"));
        assertFalse(RegionBaseline.isMasonryBlock("dirt"));
        assertFalse(RegionBaseline.isMasonryBlock("stone_button"));
        assertFalse(RegionBaseline.isMasonryBlock("stone_pressure_plate"));
        assertFalse(RegionBaseline.isMasonryBlock("nether_brick_fence"));
        assertFalse(RegionBaseline.isMasonryBlock("deepslate_iron_ore"));
        assertFalse(RegionBaseline.isMasonryBlock("torch"));
        assertFalse(RegionBaseline.isMasonryBlock("crafting_table"));
    }
}

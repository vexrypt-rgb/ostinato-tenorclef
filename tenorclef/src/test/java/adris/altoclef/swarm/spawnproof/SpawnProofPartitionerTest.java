package adris.altoclef.swarm.spawnproof;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpawnProofPartitionerTest {

    @Test
    void partitionIsNonOverlappingAndExhaustivelyTilesBase() {
        SpawnProofBox base = SpawnProofBox.of(0, 0, 0, 43, 4, 24);
        int[] torches = new int[]{
                5, 1, 5,
                14, 1, 14,
                22, 1, 6,
                29, 1, 18,
                38, 1, 5,
                39, 1, 20
        };
        for (int parts : new int[]{1, 2, 3, 4}) {
            SpawnProofPartitioner.Partition p = SpawnProofPartitioner.partition(base, parts, torches, null);
            assertEquals(parts, p.boxes().size());
            long totalVol = 0;
            for (int i = 0; i < p.boxes().size(); i++) {
                SpawnProofBox bi = p.boxes().get(i);
                assertTrue(base.containsBox(bi), "sub-box must stay inside base");
                totalVol += bi.volume();
                for (int j = i + 1; j < p.boxes().size(); j++) {
                    assertFalse(bi.intersects(p.boxes().get(j)), "sub-boxes must never overlap");
                }
            }
            assertEquals(base.volume(), totalVol, "sub-boxes must exhaustively tile base");

            int assignedCount = 0;
            for (int r = 0; r < p.boxes().size(); r++) {
                int[] rt = p.plannedTorchesPerRegion().get(r);
                SpawnProofBox rb = p.boxes().get(r);
                for (int k = 0; k + 2 < rt.length; k += 3) {
                    assertTrue(rb.contains(rt[k], rt[k + 1], rt[k + 2]), "planned torch must belong to its region");
                    assignedCount++;
                }
            }
            assertEquals(torches.length / 3, assignedCount, "every in-base planned torch must be assigned once");
        }
    }

    @Test
    void partitionFiltersOutOfBaseTorches() {
        SpawnProofBox base = SpawnProofBox.of(10, 0, 10, 29, 4, 29);
        int[] torches = new int[]{
                0, 1, 0,     // outside
                15, 1, 15,   // inside
                25, 1, 25,   // inside
                100, 1, 100  // outside
        };
        SpawnProofPartitioner.Partition p = SpawnProofPartitioner.partition(base, 2, torches, null);
        int total = p.plannedTorchesPerRegion().stream().mapToInt(a -> a.length / 3).sum();
        assertEquals(2, total);
    }

    @Test
    void mergedBoardCombinesTouchingPocketsAcrossSeam() {
        SpawnProofBox base = SpawnProofBox.of(0, 0, 0, 19, 4, 9);
        SpawnProofBoard board = new SpawnProofBoard("sp1", "OVERWORLD", base, 2,
                SpawnProofBoard.BasePlan.empty("MC 26.3 scope"), 0L);
        assertEquals(2, board.regionCount());
        SpawnProofBox b0 = board.regionBox(0);
        SpawnProofBox b1 = board.regionBox(1);
        // Simulate a pocket touching across the split boundary between b0 and b1.
        SpawnProofRegionReport r0 = new SpawnProofRegionReport(
                "OVERWORLD", b0, 40, 0, 4, 0, 2, 10, 1, 1, 0, 1, true, false, 0, 0, 0, 12.0,
                List.of(new SpawnProofRegionReport.PocketBounds(4, SpawnProofBox.of(b0.maxX() - 1, 1, 2, b0.maxX(), 1, 3))), "");
        SpawnProofRegionReport r1 = new SpawnProofRegionReport(
                "OVERWORLD", b1, 45, 0, 4, 0, 1, 10, 1, 1, 0, 1, true, false, 0, 0, 0, 15.0,
                List.of(new SpawnProofRegionReport.PocketBounds(4, SpawnProofBox.of(b1.minX(), 1, 2, b1.minX() + 1, 1, 3))), "");
        board.claim(0, "botA", 10L);
        board.claim(1, "botB", 10L);
        board.recordVerified(0, "botA", r0, 100L);
        board.recordVerified(1, "botB", r1, 120L);

        SpawnProofMergedReport merged = board.mergedReport(120L);
        assertTrue(merged.allReachableVerified());
        assertFalse(merged.fullyVerified());
        assertEquals(85, merged.verifiedSafe());
        assertEquals(0, merged.remainingEligible());
        assertEquals(8, merged.unresolvedUnreachable());
        assertEquals(1, merged.mergedPockets().size(), "touching seam pockets must merge into 1 pocket");
        assertEquals(8, merged.mergedPockets().get(0).cells());
        assertTrue(merged.format().contains("MC 26.3 scope"));
    }
}

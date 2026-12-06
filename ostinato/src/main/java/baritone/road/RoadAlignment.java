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

import baritone.road.RoadProbe.SurfaceKind;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A single evaluated candidate road alignment or multi-segment road network, with its 3D deck columns,
 * itemized bill of materials (full blocks, stairs, slabs), shared junctions, access plan, and constraint verdict.
 */
public record RoadAlignment(
        String strategyName,
        int deckY,
        int minDeckY,
        int maxDeckY,
        int width,
        int headroom,
        List<Long> anchorPath,
        List<Long> footprintColumns,
        List<DeckColumn> deckColumns,
        List<Long> deckPlacements,
        List<Long> clearCells,
        int placedBlockCount,
        int fullBlocksPlaced,
        int stairsPlaced,
        int slabsPlaced,
        int clearedBlockCount,
        int streamCrossingColumns,
        int lengthSteps,
        int turnCount,
        int segmentCount,
        List<Long> junctionAnchors,
        boolean feasible,
        List<ConstraintFailure.Detail> violations,
        BuilderAccessPlan accessPlan,
        double score
) {
    /**
     * One planned column on a road or graded road network.
     */
    public record DeckColumn(
            int x,
            int deckY,
            int z,
            SurfaceKind surfaceKind,
            int requiredHeadroom
    ) {
        public long colKey() {
            return ProtectedZone.colKey(x, z);
        }

        public long blockKey() {
            return ProtectedZone.key(x, deckY, z);
        }
    }

    public RoadAlignment {
        anchorPath = List.copyOf(anchorPath);
        footprintColumns = List.copyOf(footprintColumns);
        deckColumns = List.copyOf(deckColumns);
        deckPlacements = List.copyOf(deckPlacements);
        clearCells = List.copyOf(clearCells);
        junctionAnchors = List.copyOf(junctionAnchors);
        violations = List.copyOf(violations);
    }

    /** Phase 7.1 compatibility factory for single-elevation full-block alignments. */
    public static RoadAlignment level(
            String strategyName,
            int deckY,
            int width,
            int headroom,
            List<Long> anchorPath,
            List<Long> footprintColumns,
            List<Long> deckPlacements,
            List<Long> clearCells,
            int placedBlockCount,
            int clearedBlockCount,
            int streamCrossingColumns,
            int lengthSteps,
            int turnCount,
            boolean feasible,
            List<ConstraintFailure.Detail> violations,
            BuilderAccessPlan accessPlan,
            double score) {
        List<DeckColumn> cols = new java.util.ArrayList<>(footprintColumns.size());
        for (long c : footprintColumns) {
            cols.add(new DeckColumn(ProtectedZone.colX(c), deckY, ProtectedZone.colZ(c), SurfaceKind.FULL, headroom));
        }
        return new RoadAlignment(
                strategyName, deckY, deckY, deckY, width, headroom,
                anchorPath, footprintColumns, cols, deckPlacements, clearCells,
                placedBlockCount, placedBlockCount, 0, 0,
                clearedBlockCount, streamCrossingColumns, lengthSteps, turnCount,
                1, List.of(), feasible, violations, accessPlan, score);
    }

    public int junctionCount() {
        return junctionAnchors.size();
    }

    /** Itemized bill of materials keyed by normalized Minecraft block id. */
    public Map<String, Integer> billOfMaterials(RoadSpec spec) {
        Map<String, Integer> bom = new LinkedHashMap<>();
        if (fullBlocksPlaced > 0) {
            bom.put(spec.deckBlockId(), fullBlocksPlaced);
        }
        if (stairsPlaced > 0 && !spec.stairBlockId().isEmpty()) {
            bom.put(spec.stairBlockId(), stairsPlaced);
        }
        if (slabsPlaced > 0 && !spec.slabBlockId().isEmpty()) {
            bom.put(spec.slabBlockId(), slabsPlaced);
        }
        return bom;
    }

    /** Bounding box of the road footprint as {@code {minX, minDeckY, minZ, maxX, maxDeckY + headroom, maxZ}}. */
    public int[] boundingBox() {
        int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        int y0 = minDeckY;
        int y1 = maxDeckY + headroom;
        for (DeckColumn col : deckColumns) {
            if (col.x() < x0) x0 = col.x();
            if (col.x() > x1) x1 = col.x();
            if (col.z() < z0) z0 = col.z();
            if (col.z() > z1) z1 = col.z();
            if (col.deckY() < y0) y0 = col.deckY();
            if (col.deckY() + col.requiredHeadroom() > y1) y1 = col.deckY() + col.requiredHeadroom();
        }
        if (x0 == Integer.MAX_VALUE) {
            return new int[]{0, deckY, 0, 0, deckY + headroom, 0};
        }
        return new int[]{x0, y0, z0, x1, y1, z1};
    }

    public String oneLineSummary(int budget) {
        String slopeInfo = (stairsPlaced > 0 || slabsPlaced > 0 || minDeckY != maxDeckY)
                ? String.format(Locale.ROOT, " (full=%d stairs=%d slabs=%d y=%d..%d)",
                        fullBlocksPlaced, stairsPlaced, slabsPlaced, minDeckY, maxDeckY)
                : "";
        String netInfo = segmentCount > 1
                ? String.format(Locale.ROOT, " segs=%d juncs=%d", segmentCount, junctionAnchors.size())
                : "";
        return String.format(Locale.ROOT,
                "[%s] %s placed=%d/%d%s cleared=%d streamCols=%d steps=%d turns=%d%s stages=%d score=%.1f",
                strategyName,
                feasible ? "FEASIBLE" : "INFEASIBLE(" + (violations.isEmpty() ? "?" : violations.get(0).kind()) + ")",
                placedBlockCount, budget, slopeInfo, clearedBlockCount, streamCrossingColumns,
                lengthSteps, turnCount, netInfo,
                accessPlan == null ? 0 : accessPlan.stages().size(),
                score);
    }
}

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

import baritone.road.RoadProbe.CellKind;
import baritone.road.RoadProbe.SurfaceKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Baseline comparison strategy: compute ordinary 1-wide point-to-point walking routes (allowing 1-block jumps/descents
 * and wading across streams, without shared-trunk network planning or stair/slab grading) and simply widen each route
 * to 2 blocks wide.
 * <p>
 * Used in acceptance evaluation to compare materials used, planner time, protected-plot safety, and bidirectional
 * no-jump traversal against {@link RoadPlanner}.
 */
public final class WidenedWalkingBaseline {

    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int MAX_SURFACE_SCAN = 12;

    private WidenedWalkingBaseline() {}

    public record BaselineResult(
            boolean walkingRouteFound,
            boolean withinBudget,
            boolean zeroProtectedViolations,
            int requiredPlacedBlocks,
            int appliedPlacedBlocks,
            int clearedBlocks,
            int protectedPlotColumnsClipped,
            int elevationChangesOnRoute,
            double plannerTimeMs,
            RoadVerifier.TraversalResult traversalAfterBuild,
            String failureNote
    ) {
        public boolean bidirectionalNoJumpPass() {
            return withinBudget && zeroProtectedViolations
                    && traversalAfterBuild != null && traversalAfterBuild.bidirectionalNoJumpPass();
        }

        public String oneLineSummary(int budget) {
            return String.format(Locale.ROOT,
                    "baseline: placed=%d/%d cleared=%d protClipped=%d elevSteps=%d time=%.2fms noJump=%s%s",
                    requiredPlacedBlocks, budget, clearedBlocks, protectedPlotColumnsClipped,
                    elevationChangesOnRoute, plannerTimeMs,
                    bidirectionalNoJumpPass() ? "PASS" : "FAIL",
                    failureNote.isEmpty() ? "" : " (" + failureNote + ")");
        }
    }

    /**
     * Evaluates the naive direct point-to-point widened-walking baseline on a read-only probe (simulating edits on an
     * isolated overlay so the caller's world is untouched) and verifies bidirectional no-jump walkability across all
     * waypoint pairs on the resulting terrain.
     */
    public static BaselineResult evaluate(RoadSpec spec, RoadProbe probe) {
        long t0 = System.nanoTime();
        int minX = spec.minCorridorX();
        int maxX = spec.maxCorridorX();
        int minZ = spec.minCorridorZ();
        int maxZ = spec.maxCorridorZ();

        List<RoadSpec.Waypoint> wps = spec.waypoints();
        // Direct point-to-point segments: for 2 waypoints (W0->W1); for 3+ waypoints independent direct paths (W0->W1, W0->W2, ...).
        List<List<long[]>> allWalkPaths = new ArrayList<>();
        for (int i = 1; i < wps.size(); i++) {
            RoadSpec.Waypoint a = wps.get(0);
            RoadSpec.Waypoint b = wps.get(i);
            List<long[]> walkPath = findOrdinaryWalkingRoute(spec, probe, a, b, minX, maxX, minZ, maxZ);
            if (walkPath == null) {
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                return new BaselineResult(false, true, true, 0, 0, 0, 0, 0, ms,
                        new RoadVerifier.TraversalResult(false, false, -1, -1, false),
                        "no walking route found for " + a.label() + "->" + b.label());
            }
            allWalkPaths.add(walkPath);
        }

        // Simply widen each point-to-point route independently to width=2 by adding the right-hand lateral column.
        LinkedHashSet<Long> widenedCols = new LinkedHashSet<>();
        Map<Long, Integer> colFloorY = new HashMap<>();
        int elevChanges = 0;

        for (List<long[]> walkPath : allWalkPaths) {
            int prevY = (int) walkPath.get(0)[1];
            for (int i = 0; i < walkPath.size(); i++) {
                int cx = ProtectedZone.colX(walkPath.get(i)[0]);
                int cz = ProtectedZone.colZ(walkPath.get(i)[0]);
                int fy = (int) walkPath.get(i)[1];
                if (fy != prevY) {
                    elevChanges++;
                    prevY = fy;
                }
                int dirX = i + 1 < walkPath.size()
                        ? Integer.signum(ProtectedZone.colX(walkPath.get(i + 1)[0]) - cx)
                        : (i > 0 ? Integer.signum(cx - ProtectedZone.colX(walkPath.get(i - 1)[0])) : 1);
                int dirZ = i + 1 < walkPath.size()
                        ? Integer.signum(ProtectedZone.colZ(walkPath.get(i + 1)[0]) - cz)
                        : (i > 0 ? Integer.signum(cz - ProtectedZone.colZ(walkPath.get(i - 1)[0])) : 0);
                int latX = -dirZ;
                int latZ = dirX;
                if (latX == 0 && latZ == 0) latZ = 1;

                long c0 = ProtectedZone.colKey(cx, cz);
                long c1 = ProtectedZone.colKey(cx + latX, cz + latZ);
                widenedCols.add(c0);
                colFloorY.putIfAbsent(c0, fy);
                if (cx + latX >= minX && cx + latX <= maxX && cz + latZ >= minZ && cz + latZ <= maxZ) {
                    widenedCols.add(c1);
                    colFloorY.putIfAbsent(c1, fy);
                }
            }
        }

        // Deck water/gaps with full blocks and clear headroom, leaving natural elevation steps ungraded.
        int requiredPlaced = 0;
        int cleared = 0;
        int protClipped = 0;
        Map<Long, CellKind> overlay = new HashMap<>();
        int appliedPlaced = 0;

        for (long col : widenedCols) {
            int cx = ProtectedZone.colX(col);
            int cz = ProtectedZone.colZ(col);
            int targetFloorY = colFloorY.getOrDefault(col, spec.deckY());
            if (spec.isProtectedColumn(cx, cz, targetFloorY - 1, targetFloorY + spec.headroom())) {
                protClipped++;
                continue;
            }
            CellKind floor = probe.get(cx, targetFloorY, cz);
            if (!floor.isWalkableFullDeck()) {
                requiredPlaced++;
                if (appliedPlaced < spec.maxPlacedBlocks() && floor != CellKind.HAZARD && floor != CellKind.UNKNOWN) {
                    if (floor == CellKind.SOLID_NON_FULL_CLEARABLE) {
                        cleared++;
                    }
                    overlay.put(ProtectedZone.key(cx, targetFloorY, cz), CellKind.SOLID_FULL);
                    appliedPlaced++;
                }
            }
            for (int dy = 1; dy <= spec.headroom(); dy++) {
                CellKind above = probe.get(cx, targetFloorY + dy, cz);
                if (above.isClearableObstacle()) {
                    cleared++;
                    overlay.put(ProtectedZone.key(cx, targetFloorY + dy, cz), CellKind.AIR);
                }
            }
        }

        double ms = (System.nanoTime() - t0) / 1_000_000.0;
        RoadProbe afterProbe = new RoadProbe() {
            @Override
            public CellKind get(int x, int y, int z) {
                return overlay.getOrDefault(ProtectedZone.key(x, y, z), probe.get(x, y, z));
            }

            @Override
            public SurfaceKind surfaceAt(int x, int y, int z) {
                CellKind ov = overlay.get(ProtectedZone.key(x, y, z));
                return ov != null ? SurfaceKind.fromCellKind(ov) : probe.surfaceAt(x, y, z);
            }
        };
        RoadVerifier.TraversalResult traversal = RoadVerifier.walkIndependentNoJump(spec, afterProbe);

        boolean withinBudget = requiredPlaced <= spec.maxPlacedBlocks();
        boolean zeroProt = protClipped == 0;
        List<String> notes = new ArrayList<>();
        if (!withinBudget) notes.add("exceeds budget " + requiredPlaced + ">" + spec.maxPlacedBlocks());
        if (!zeroProt) notes.add("clipped protected plot (" + protClipped + " cols)");
        if (elevChanges > 0) notes.add("requires " + elevChanges + " jump/step changes");
        if (!traversal.bidirectionalNoJumpPass()) notes.add("fails no-jump walk");

        return new BaselineResult(
                true, withinBudget, zeroProt,
                requiredPlaced, appliedPlaced, cleared, protClipped, elevChanges,
                ms, traversal, String.join("; ", notes));
    }

    /** Finds a standard 1-wide walking path (1-block jumps/descents + water wading allowed, shortest cost). */
    private static List<long[]> findOrdinaryWalkingRoute(
            RoadSpec spec, RoadProbe probe,
            RoadSpec.Waypoint a, RoadSpec.Waypoint b,
            int minX, int maxX, int minZ, int maxZ) {
        int startFloor = surfaceFloorY(probe, a.x(), a.z(), a.deckY());
        int endFloor = surfaceFloorY(probe, b.x(), b.z(), b.deckY());
        if (startFloor == Integer.MIN_VALUE || endFloor == Integer.MIN_VALUE) {
            return null;
        }
        long startKey = ProtectedZone.colKey(a.x(), a.z());
        long endKey = ProtectedZone.colKey(b.x(), b.z());

        Map<Long, Double> bestG = new HashMap<>();
        Map<Long, Long> parent = new HashMap<>();
        Map<Long, Integer> floorMap = new HashMap<>();

        bestG.put(startKey, 0.0);
        floorMap.put(startKey, startFloor);

        PriorityQueue<WalkNode> pq = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        pq.add(new WalkNode(startKey, startFloor, 0.0,
                Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z())));

        while (!pq.isEmpty()) {
            WalkNode cur = pq.poll();
            if (cur.g > bestG.getOrDefault(cur.col, Double.POSITIVE_INFINITY) + 1e-9) continue;
            if (cur.col == endKey) {
                List<long[]> path = new ArrayList<>();
                for (Long k = endKey; k != null; k = parent.get(k)) {
                    path.add(new long[]{k, floorMap.getOrDefault(k, a.deckY())});
                }
                Collections.reverse(path);
                return path;
            }
            int cx = ProtectedZone.colX(cur.col);
            int cz = ProtectedZone.colZ(cur.col);
            for (int[] d : CARDINAL) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                if (spec.isProtectedColumn(nx, nz, cur.floorY - 2, cur.floorY + spec.headroom() + 1)) continue;
                int nf = surfaceFloorY(probe, nx, nz, cur.floorY);
                if (nf == Integer.MIN_VALUE) continue;
                int dy = nf - cur.floorY;
                if (dy > 1 || dy < -2) continue;

                CellKind cellAtFloor = probe.get(nx, nf, nz);
                double moveCost = (cellAtFloor == CellKind.FLUID) ? 2.4
                        : (dy > 0 ? 2.2 : dy < 0 ? 1.4 : 1.0);
                double ng = cur.g + moveCost;
                long nk = ProtectedZone.colKey(nx, nz);
                if (ng + 1e-9 < bestG.getOrDefault(nk, Double.POSITIVE_INFINITY)) {
                    bestG.put(nk, ng);
                    parent.put(nk, cur.col);
                    floorMap.put(nk, nf);
                    double h = Math.abs(nx - b.x()) + Math.abs(nz - b.z());
                    pq.add(new WalkNode(nk, nf, ng, ng + h));
                }
            }
        }
        return null;
    }

    private static int surfaceFloorY(RoadProbe probe, int x, int z, int refY) {
        for (int y = refY + MAX_SURFACE_SCAN; y >= refY - MAX_SURFACE_SCAN; y--) {
            CellKind k = probe.get(x, y, z);
            if (k == CellKind.HAZARD || k == CellKind.UNKNOWN) continue;
            if (k.isWalkableFullDeck() || k == CellKind.FLUID) {
                CellKind h1 = probe.get(x, y + 1, z);
                CellKind h2 = probe.get(x, y + 2, z);
                if (h1.isPassableHeadroom() && h2.isPassableHeadroom()) {
                    return y;
                }
            }
        }
        return Integer.MIN_VALUE;
    }

    private record WalkNode(long col, int floorY, double g, double f) {}
}

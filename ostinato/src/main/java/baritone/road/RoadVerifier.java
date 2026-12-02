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

import baritone.road.RoadAlignment.DeckColumn;
import baritone.road.RoadProbe.CellKind;
import baritone.road.RoadProbe.SurfaceKind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Physical post-build road verifier + independent second-traveler bidirectional no-jump traversal checker.
 * <p>
 * Completely independent of {@link RoadPlanner}: operates directly on raw voxel &amp; surface queries
 * ({@link RoadProbe}) with jumping, digging, and placing disabled, verifying continuous footing across full blocks,
 * properly oriented bottom stairs, and bottom half-slabs, plus headroom clearance and zero protected-plot entry across
 * all ordered waypoint pairs in both directions.
 */
public final class RoadVerifier {

    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    /** Vanilla Minecraft auto-step limit is 0.6; stairs and half-slabs step cleanly at <= 0.5. */
    private static final double MAX_NO_JUMP_STEP_UP = 0.5 + 1e-6;
    private static final double MAX_SMOOTH_STEP_DOWN = 1.0 + 1e-6;

    private RoadVerifier() {}

    public record PairTraversal(
            String fromLabel,
            String toLabel,
            boolean reachable,
            int steps
    ) {}

    public record TraversalResult(
            boolean forwardReachable,
            boolean reverseReachable,
            int forwardSteps,
            int reverseSteps,
            boolean twoWideContinuous,
            List<PairTraversal> pairTraversals
    ) {
        /** Phase 7.1 compatibility constructor for single-pair traversals. */
        public TraversalResult(
                boolean forwardReachable,
                boolean reverseReachable,
                int forwardSteps,
                int reverseSteps,
                boolean twoWideContinuous) {
            this(forwardReachable, reverseReachable, forwardSteps, reverseSteps, twoWideContinuous, List.of());
        }

        public TraversalResult {
            pairTraversals = pairTraversals == null ? List.of() : List.copyOf(pairTraversals);
        }

        public boolean allPairsReachable() {
            if (pairTraversals.isEmpty()) {
                return forwardReachable && reverseReachable;
            }
            for (PairTraversal pt : pairTraversals) {
                if (!pt.reachable()) return false;
            }
            return true;
        }

        public boolean bidirectionalNoJumpPass() {
            return forwardReachable && reverseReachable && allPairsReachable();
        }
    }

    public record VerificationReport(
            boolean passed,
            int missingDeckBlocks,
            int wrongOrientationBlocks,
            int blockedHeadroomCells,
            int protectedPlotEdits,
            int placedBlocksUsed,
            int budgetLimit,
            TraversalResult traversal,
            List<String> issues
    ) {
        public String summary() {
            String pairNote = traversal.pairTraversals().size() > 2
                    ? " pairs=" + traversal.pairTraversals().stream().filter(PairTraversal::reachable).count()
                      + "/" + traversal.pairTraversals().size()
                    : "";
            return String.format(Locale.ROOT,
                    "Verify %s | deckMissing=%d badOrient=%d headroomBlocked=%d protectedEdits=%d placed=%d/%d | noJump(fwd=%s/%d, rev=%s/%d, 2wide=%s%s)%s",
                    passed ? "PASS" : "FAIL",
                    missingDeckBlocks, wrongOrientationBlocks, blockedHeadroomCells, protectedPlotEdits,
                    placedBlocksUsed, budgetLimit,
                    traversal.forwardReachable(), traversal.forwardSteps(),
                    traversal.reverseReachable(), traversal.reverseSteps(),
                    traversal.twoWideContinuous(),
                    pairNote,
                    issues.isEmpty() ? "" : " issues=" + issues);
        }
    }

    /** Captures the pre-build state of all cells inside all protected zones within the bounded 3D corridor. */
    public static Map<Long, CellKind> snapshotProtectedZones(RoadSpec spec, RoadProbe probe) {
        Map<Long, CellKind> snap = new HashMap<>();
        if (spec.protectedZones().isEmpty()) {
            return snap;
        }
        int minX = spec.minCorridorX();
        int maxX = spec.maxCorridorX();
        int minZ = spec.minCorridorZ();
        int maxZ = spec.maxCorridorZ();
        int yLo = spec.minSurveyDeckY() - 1;
        int yHi = spec.maxSurveyDeckY() + spec.headroom() + 1;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (!spec.isProtectedColumn(x, z, yLo, yHi)) continue;
                for (int y = yLo; y <= yHi; y++) {
                    if (spec.isProtected(x, y, z)) {
                        snap.put(ProtectedZone.key(x, y, z), probe.get(x, y, z));
                    }
                }
            }
        }
        return snap;
    }

    /** Audits physical deck, stair/slab orientation, headroom clearance, protected-plot immutability, budget, and no-jump traversal. */
    public static VerificationReport verify(
            RoadSpec spec,
            RoadAlignment alignment,
            RoadProbe probe,
            Map<Long, CellKind> preProtectedSnapshot,
            int actualPlacedBlocks) {
        List<String> issues = new ArrayList<>();
        int missingDeck = 0;
        int wrongOrientation = 0;
        int blockedHeadroom = 0;

        for (DeckColumn dc : alignment.deckColumns()) {
            int cx = dc.x();
            int dy = dc.deckY();
            int cz = dc.z();
            SurfaceKind want = dc.surfaceKind();
            SurfaceKind got = probe.surfaceAt(cx, dy, cz);

            if (want == SurfaceKind.FULL) {
                if (!probe.get(cx, dy, cz).isWalkableFullDeck()) {
                    missingDeck++;
                }
            } else {
                // Verify exact stair facing+bottom-half or bottom-slab type AND solid support underneath.
                if (got == SurfaceKind.NONE) {
                    missingDeck++;
                } else if (got != want) {
                    wrongOrientation++;
                }
                if (!probe.get(cx, dy - 1, cz).isWalkableFullDeck()) {
                    missingDeck++;
                }
            }

            for (int h = 1; h <= dc.requiredHeadroom(); h++) {
                if (!probe.get(cx, dy + h, cz).isPassableHeadroom()) {
                    blockedHeadroom++;
                }
            }
        }

        if (missingDeck > 0) {
            issues.add(missingDeck + " planned deck/support block(s) missing");
        }
        if (wrongOrientation > 0) {
            issues.add(wrongOrientation + " stair/slab cell(s) have wrong orientation or half/type");
        }
        if (blockedHeadroom > 0) {
            issues.add(blockedHeadroom + " headroom cell(s) obstructed above road deck");
        }

        int protectedEdits = 0;
        if (preProtectedSnapshot != null) {
            for (Map.Entry<Long, CellKind> e : preProtectedSnapshot.entrySet()) {
                long k = e.getKey();
                CellKind now = probe.get(ProtectedZone.x(k), ProtectedZone.y(k), ProtectedZone.z(k));
                if (now != e.getValue()) {
                    protectedEdits++;
                }
            }
        }
        if (protectedEdits > 0) {
            issues.add(protectedEdits + " unauthorized edit(s) detected inside protected plot");
        }

        if (actualPlacedBlocks > spec.maxPlacedBlocks()) {
            issues.add("Placed blocks " + actualPlacedBlocks + " exceeded budget " + spec.maxPlacedBlocks());
        }

        TraversalResult traversal = walkIndependentNoJump(spec, probe);
        if (!traversal.allPairsReachable()) {
            for (PairTraversal pt : traversal.pairTraversals()) {
                if (!pt.reachable()) {
                    issues.add("Independent no-jump traveler failed " + pt.fromLabel() + " -> " + pt.toLabel());
                }
            }
            if (traversal.pairTraversals().isEmpty()) {
                if (!traversal.forwardReachable()) {
                    issues.add("Independent no-jump traveler failed forward walk " + spec.startLabel() + " -> " + spec.endLabel());
                }
                if (!traversal.reverseReachable()) {
                    issues.add("Independent no-jump traveler failed reverse walk " + spec.endLabel() + " -> " + spec.startLabel());
                }
            }
        }
        if (!traversal.twoWideContinuous()) {
            issues.add("Completed road is not continuously " + spec.width() + " blocks wide");
        }

        boolean passed = issues.isEmpty();
        return new VerificationReport(
                passed, missingDeck, wrongOrientation, blockedHeadroom, protectedEdits,
                actualPlacedBlocks, spec.maxPlacedBlocks(), traversal, issues);
    }

    /**
     * Independent second traveler: strictly no-jump walking (jumping, digging, and placing completely disabled;
     * max upward step <= 0.5 blocks via bottom slabs or properly oriented bottom stairs), never entering any
     * {@link ProtectedZone}, staying inside the bounded corridor, checked across ALL ordered waypoint pairs.
     */
    public static TraversalResult walkIndependentNoJump(RoadSpec spec, RoadProbe probe) {
        if (!spec.allowSlopes() && !spec.isLevelEndpoints()) {
            return new TraversalResult(false, false, -1, -1, false, List.of());
        }
        int headroom = spec.headroom();
        int minX = spec.minCorridorX();
        int maxX = spec.maxCorridorX();
        int minZ = spec.minCorridorZ();
        int maxZ = spec.maxCorridorZ();
        int minY = spec.minSurveyDeckY();
        int maxY = spec.maxSurveyDeckY();

        List<RoadSpec.Waypoint> wps = spec.waypoints();
        List<PairTraversal> pairs = new ArrayList<>();
        int firstFwd = -1;
        int firstRev = -1;
        boolean allTwoWide = true;

        for (int i = 0; i < wps.size(); i++) {
            for (int j = 0; j < wps.size(); j++) {
                if (i == j) continue;
                RoadSpec.Waypoint a = wps.get(i);
                RoadSpec.Waypoint b = wps.get(j);
                int steps = spec.allowSlopes()
                        ? bfsGradedNoJump(spec, probe, a.x(), a.deckY(), a.z(), b.x(), b.deckY(), b.z(),
                                headroom, minX, maxX, minY, maxY, minZ, maxZ)
                        : bfsLevelNoJump(spec, probe, a.x(), a.z(), b.x(), b.z(),
                                a.deckY(), headroom, minX, maxX, minZ, maxZ);
                pairs.add(new PairTraversal(a.label(), b.label(), steps >= 0, steps));
                if (i == 0 && j == wps.size() - 1) {
                    firstFwd = steps;
                }
                if (i == wps.size() - 1 && j == 0) {
                    firstRev = steps;
                }
            }
        }

        // Check continuous width between waypoint 0 and every other waypoint (connected tree -> all pairs connected 2-wide).
        for (int j = 1; j < wps.size(); j++) {
            RoadSpec.Waypoint a = wps.get(0);
            RoadSpec.Waypoint b = wps.get(j);
            boolean ok = spec.allowSlopes()
                    ? checkContinuousGradedWidth(spec, probe, a, b, headroom, minX, maxX, minY, maxY, minZ, maxZ)
                    : checkContinuousLevelWidth(spec, probe, a.x(), a.z(), b.x(), b.z(), a.deckY(), headroom, minX, maxX, minZ, maxZ);
            if (!ok) {
                allTwoWide = false;
                break;
            }
        }

        return new TraversalResult(firstFwd >= 0, firstRev >= 0, firstFwd, firstRev, allTwoWide, pairs);
    }

    /**
     * Finds a step-by-step independent no-jump path (as standing feet positions {@code {x, y, z}}) between two
     * waypoints over raw client-visible terrain — reused by the live 26.3 Fabric harness to steer a real player
     * with jumping, digging, and placing disabled.
     */
    public static List<int[]> findIndependentNoJumpPath(
            RoadSpec spec,
            RoadProbe probe,
            int sx, int startDeckY, int sz,
            int ex, int endDeckY, int ez) {
        int headroom = spec.headroom();
        int minX = spec.minCorridorX(), maxX = spec.maxCorridorX();
        int minZ = spec.minCorridorZ(), maxZ = spec.maxCorridorZ();
        int minY = spec.minSurveyDeckY(), maxY = spec.maxSurveyDeckY();

        if (!canStandOnBlock(spec, probe, sx, startDeckY, sz, headroom)
                || !canStandOnBlock(spec, probe, ex, endDeckY, ez, headroom)) {
            return List.of();
        }
        long startKey = ProtectedZone.key(sx, startDeckY, sz);
        long endKey = ProtectedZone.key(ex, endDeckY, ez);
        if (startKey == endKey) {
            return List.of(new int[]{sx, startDeckY + 1, sz});
        }

        Map<Long, Long> parent = new HashMap<>();
        Set<Long> visited = new HashSet<>();
        ArrayDeque<Long> q = new ArrayDeque<>();
        visited.add(startKey);
        q.add(startKey);

        boolean found = false;
        while (!q.isEmpty()) {
            long cur = q.poll();
            if (cur == endKey) {
                found = true;
                break;
            }
            int cx = ProtectedZone.x(cur);
            int cy = ProtectedZone.y(cur);
            int cz = ProtectedZone.z(cur);
            SurfaceKind curSurf = probe.surfaceAt(cx, cy, cz);

            for (int[] d : CARDINAL) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = cy + dy;
                    if (ny < minY || ny > maxY) continue;
                    long nk = ProtectedZone.key(nx, ny, nz);
                    if (visited.contains(nk)) continue;
                    if (!canStepNoJump(spec, probe, cx, cy, cz, curSurf, nx, ny, nz, d[0], d[1], headroom)) {
                        continue;
                    }
                    visited.add(nk);
                    parent.put(nk, cur);
                    q.add(nk);
                }
            }
        }
        if (!found) {
            return List.of();
        }
        List<int[]> path = new ArrayList<>();
        for (Long k = endKey; k != null; k = parent.get(k)) {
            path.add(new int[]{ProtectedZone.x(k), ProtectedZone.y(k) + 1, ProtectedZone.z(k)});
        }
        Collections.reverse(path);
        return path;
    }

    /** True if standing on block {@code (x, blockY, z)} is valid and clear of protected plots and overhead obstacles. */
    public static boolean canStandOnBlock(RoadSpec spec, RoadProbe probe, int x, int blockY, int z, int headroom) {
        if (spec.isProtectedColumn(x, z, blockY, blockY + headroom)) {
            return false;
        }
        SurfaceKind surf = probe.surfaceAt(x, blockY, z);
        if (!surf.isWalkableSurface()) {
            return false;
        }
        if (surf != SurfaceKind.FULL && !probe.get(x, blockY - 1, z).isWalkableFullDeck()) {
            return false;
        }
        for (int dy = 1; dy <= headroom; dy++) {
            if (!probe.get(x, blockY + dy, z).isPassableHeadroom()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Exact Minecraft no-jump cardinal step check from standing block {@code (cx, cy, cz)} to {@code (nx, ny, nz)}.
     */
    public static boolean canStepNoJump(
            RoadSpec spec, RoadProbe probe,
            int cx, int cy, int cz, SurfaceKind curSurf,
            int nx, int ny, int nz,
            int dirX, int dirZ,
            int headroom) {
        if (!canStandOnBlock(spec, probe, nx, ny, nz, headroom)) {
            return false;
        }
        SurfaceKind nextSurf = probe.surfaceAt(nx, ny, nz);
        double exitY = curSurf.exitSurfaceY(cy, dirX, dirZ);
        double entryY = nextSurf.entrySurfaceY(ny, dirX, dirZ);
        if (Double.isNaN(exitY) || Double.isNaN(entryY)) {
            return false;
        }
        double delta = entryY - exitY;
        if (delta > MAX_NO_JUMP_STEP_UP || delta < -MAX_SMOOTH_STEP_DOWN) {
            return false;
        }
        // Check transition headroom so player AABB never bonks ceiling when stepping up onto a higher slab/stair.
        if (ny > cy) {
            int topNeed = ny + headroom;
            for (int y = cy + headroom + 1; y <= topNeed; y++) {
                if (!probe.get(cx, y, cz).isPassableHeadroom()) return false;
            }
        } else if (cy > ny) {
            int topNeed = cy + headroom;
            for (int y = ny + headroom + 1; y <= topNeed; y++) {
                if (!probe.get(nx, y, nz).isPassableHeadroom()) return false;
            }
        }
        return true;
    }

    private static int bfsGradedNoJump(
            RoadSpec spec, RoadProbe probe,
            int sx, int sy, int sz,
            int ex, int ey, int ez,
            int headroom,
            int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        if (!canStandOnBlock(spec, probe, sx, sy, sz, headroom)
                || !canStandOnBlock(spec, probe, ex, ey, ez, headroom)) {
            return -1;
        }
        long startKey = ProtectedZone.key(sx, sy, sz);
        long endKey = ProtectedZone.key(ex, ey, ez);
        if (startKey == endKey) return 0;

        Set<Long> visited = new HashSet<>();
        ArrayDeque<long[]> q = new ArrayDeque<>();
        visited.add(startKey);
        q.add(new long[]{startKey, 0});

        while (!q.isEmpty()) {
            long[] cur = q.poll();
            int cx = ProtectedZone.x(cur[0]);
            int cy = ProtectedZone.y(cur[0]);
            int cz = ProtectedZone.z(cur[0]);
            int dist = (int) cur[1];
            SurfaceKind curSurf = probe.surfaceAt(cx, cy, cz);

            for (int[] d : CARDINAL) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = cy + dy;
                    if (ny < minY || ny > maxY) continue;
                    long nk = ProtectedZone.key(nx, ny, nz);
                    if (visited.contains(nk)) continue;
                    if (!canStepNoJump(spec, probe, cx, cy, cz, curSurf, nx, ny, nz, d[0], d[1], headroom)) {
                        continue;
                    }
                    if (nk == endKey) {
                        return dist + 1;
                    }
                    visited.add(nk);
                    q.add(new long[]{nk, dist + 1});
                }
            }
        }
        return -1;
    }

    /**
     * Verifies a continuous 2-wide graded no-jump corridor exists between {@code start} and {@code end}.
     * At every step, a lateral pair of columns (width {@code w}) advances synchronously in a cardinal direction
     * where EVERY lane satisfies bidirectional {@link #canStepNoJump}.
     */
    private static boolean checkContinuousGradedWidth(
            RoadSpec spec, RoadProbe probe,
            RoadSpec.Waypoint start, RoadSpec.Waypoint end,
            int headroom,
            int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        int w = spec.width();
        if (w <= 1) {
            return bfsGradedNoJump(spec, probe, start.x(), start.deckY(), start.z(),
                    end.x(), end.deckY(), end.z(), headroom, minX, maxX, minY, maxY, minZ, maxZ) >= 0;
        }
        // State = (leadX, leadZ, leadY, orient) where orient=0 means cross-section spans Z (leadZ..leadZ+w-1)
        // and orient=1 means cross-section spans X (leadX..leadX+w-1). A flat 2x2 pad lets orient switch 0 <-> 1!
        Set<Long> visited = new HashSet<>();
        ArrayDeque<Long> q = new ArrayDeque<>();
        Set<Long> goals = new HashSet<>();

        for (int o = 0; o < w; o++) {
            // Start cross-sections covering start waypoint
            enqueueCrossSectionIfValid(spec, probe, start.x(), start.deckY(), start.z() - o, 0, w, headroom,
                    minX, maxX, minY, maxY, minZ, maxZ, visited, q);
            enqueueCrossSectionIfValid(spec, probe, start.x() - o, start.deckY(), start.z(), 1, w, headroom,
                    minX, maxX, minY, maxY, minZ, maxZ, visited, q);
            // Goal cross-sections covering end waypoint
            if (isCrossSectionValid(spec, probe, end.x(), end.deckY(), end.z() - o, 0, w, headroom, minX, maxX, minY, maxY, minZ, maxZ)) {
                goals.add(packCross(end.x(), end.deckY(), end.z() - o, 0));
            }
            if (isCrossSectionValid(spec, probe, end.x() - o, end.deckY(), end.z(), 1, w, headroom, minX, maxX, minY, maxY, minZ, maxZ)) {
                goals.add(packCross(end.x() - o, end.deckY(), end.z(), 1));
            }
        }
        if (q.isEmpty() || goals.isEmpty()) {
            return false;
        }

        while (!q.isEmpty()) {
            long cur = q.poll();
            if (goals.contains(cur)) {
                return true;
            }
            int orient = (int) (cur & 1L);
            long posKey = cur >>> 1;
            int cx = ProtectedZone.x(posKey);
            int cy = ProtectedZone.y(posKey);
            int cz = ProtectedZone.z(posKey);

            // 1. Advance perpendicular to cross-section (orient=0 advances in +X/-X; orient=1 advances in +Z/-Z).
            int[][] moveDirs = orient == 0 ? new int[][]{{1, 0}, {-1, 0}} : new int[][]{{0, 1}, {0, -1}};
            for (int[] d : moveDirs) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = cy + dy;
                    if (ny < minY || ny > maxY) continue;
                    long nk = packCross(nx, ny, nz, orient);
                    if (visited.contains(nk)) continue;
                    if (canAdvanceCrossSection(spec, probe, cx, cy, cz, nx, ny, nz, orient, d[0], d[1], w, headroom,
                            minX, maxX, minY, maxY, minZ, maxZ)) {
                        visited.add(nk);
                        q.add(nk);
                    }
                }
            }

            // 2. Turn 90 degrees on any flat full-block w x w pad containing this cross-section!
            if (isCrossSectionAllFull(probe, cx, cy, cz, orient, w)) {
                int otherOrient = 1 - orient;
                // A flat w x w pad anchored at (ax, az) overlaps cross-section (cx, cz, orient)
                for (int shift = -(w - 1); shift <= 0; shift++) {
                    int ax = orient == 0 ? cx + shift : cx;
                    int az = orient == 0 ? cz : cz + shift;
                    if (!isFlatPadWalkable(spec, probe, ax, cy, az, w, headroom, minX, maxX, minZ, maxZ)) continue;
                    for (int k = 0; k < w; k++) {
                        int tx = otherOrient == 0 ? ax + k : ax;
                        int tz = otherOrient == 0 ? az : az + k;
                        long tk = packCross(tx, cy, tz, otherOrient);
                        if (!visited.contains(tk)) {
                            visited.add(tk);
                            q.add(tk);
                        }
                    }
                }
            }
        }
        return false;
    }

    private static long packCross(int x, int y, int z, int orient) {
        return (ProtectedZone.key(x, y, z) << 1) | (orient & 1L);
    }

    private static void enqueueCrossSectionIfValid(
            RoadSpec spec, RoadProbe probe, int x, int y, int z, int orient, int w, int headroom,
            int minX, int maxX, int minY, int maxY, int minZ, int maxZ,
            Set<Long> visited, ArrayDeque<Long> q) {
        if (isCrossSectionValid(spec, probe, x, y, z, orient, w, headroom, minX, maxX, minY, maxY, minZ, maxZ)) {
            long k = packCross(x, y, z, orient);
            if (visited.add(k)) q.add(k);
        }
    }

    private static boolean isCrossSectionValid(
            RoadSpec spec, RoadProbe probe, int x, int y, int z, int orient, int w, int headroom,
            int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        if (y < minY || y > maxY) return false;
        for (int k = 0; k < w; k++) {
            int lx = orient == 0 ? x : x + k;
            int lz = orient == 0 ? z + k : z;
            if (lx < minX || lx > maxX || lz < minZ || lz > maxZ) return false;
            if (!canStandOnBlock(spec, probe, lx, y, lz, headroom)) return false;
        }
        return true;
    }

    private static boolean isCrossSectionAllFull(RoadProbe probe, int x, int y, int z, int orient, int w) {
        for (int k = 0; k < w; k++) {
            int lx = orient == 0 ? x : x + k;
            int lz = orient == 0 ? z + k : z;
            if (probe.surfaceAt(lx, y, lz) != SurfaceKind.FULL) return false;
        }
        return true;
    }

    private static boolean isFlatPadWalkable(
            RoadSpec spec, RoadProbe probe, int ax, int y, int az, int w, int headroom,
            int minX, int maxX, int minZ, int maxZ) {
        if (ax < minX || ax + w - 1 > maxX || az < minZ || az + w - 1 > maxZ) return false;
        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < w; dz++) {
                if (probe.surfaceAt(ax + dx, y, az + dz) != SurfaceKind.FULL) return false;
                if (!canStandOnBlock(spec, probe, ax + dx, y, az + dz, headroom)) return false;
            }
        }
        return true;
    }

    private static boolean canAdvanceCrossSection(
            RoadSpec spec, RoadProbe probe,
            int cx, int cy, int cz, int nx, int ny, int nz,
            int orient, int dx, int dz, int w, int headroom,
            int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        if (!isCrossSectionValid(spec, probe, nx, ny, nz, orient, w, headroom, minX, maxX, minY, maxY, minZ, maxZ)) {
            return false;
        }
        for (int k = 0; k < w; k++) {
            int x0 = orient == 0 ? cx : cx + k;
            int z0 = orient == 0 ? cz + k : cz;
            int x1 = orient == 0 ? nx : nx + k;
            int z1 = orient == 0 ? nz + k : nz;
            SurfaceKind s0 = probe.surfaceAt(x0, cy, z0);
            SurfaceKind s1 = probe.surfaceAt(x1, ny, z1);
            // Both forward AND reverse must be no-jump on every lane!
            if (!canStepNoJump(spec, probe, x0, cy, z0, s0, x1, ny, z1, dx, dz, headroom)) return false;
            if (!canStepNoJump(spec, probe, x1, ny, z1, s1, x0, cy, z0, -dx, -dz, headroom)) return false;
        }
        return true;
    }

    // ---- Phase 7.1 level-only helpers ----

    private static boolean canStandNoJump(RoadSpec spec, RoadProbe probe, int x, int z, int deckY, int headroom) {
        if (spec.isProtectedColumn(x, z, deckY - 1, deckY + headroom)) {
            return false;
        }
        if (!probe.get(x, deckY, z).isWalkableFullDeck()) {
            return false;
        }
        for (int dy = 1; dy <= headroom; dy++) {
            if (!probe.get(x, deckY + dy, z).isPassableHeadroom()) {
                return false;
            }
        }
        return true;
    }

    private static int bfsLevelNoJump(
            RoadSpec spec, RoadProbe probe,
            int sx, int sz, int ex, int ez,
            int deckY, int headroom,
            int minX, int maxX, int minZ, int maxZ) {
        if (!canStandNoJump(spec, probe, sx, sz, deckY, headroom)
                || !canStandNoJump(spec, probe, ex, ez, deckY, headroom)) {
            return -1;
        }
        if (sx == ex && sz == ez) {
            return 0;
        }
        Set<Long> visited = new HashSet<>();
        ArrayDeque<long[]> q = new ArrayDeque<>();
        long startKey = ProtectedZone.colKey(sx, sz);
        long endKey = ProtectedZone.colKey(ex, ez);
        visited.add(startKey);
        q.add(new long[]{startKey, 0});

        while (!q.isEmpty()) {
            long[] cur = q.poll();
            int cx = ProtectedZone.colX(cur[0]);
            int cz = ProtectedZone.colZ(cur[0]);
            int dist = (int) cur[1];
            for (int[] d : CARDINAL) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                long nk = ProtectedZone.colKey(nx, nz);
                if (visited.contains(nk)) continue;
                if (!canStandNoJump(spec, probe, nx, nz, deckY, headroom)) continue;
                if (nk == endKey) {
                    return dist + 1;
                }
                visited.add(nk);
                q.add(new long[]{nk, dist + 1});
            }
        }
        return -1;
    }

    private static boolean checkContinuousLevelWidth(
            RoadSpec spec, RoadProbe probe,
            int sx, int sz, int ex, int ez,
            int deckY, int headroom,
            int minX, int maxX, int minZ, int maxZ) {
        int w = spec.width();
        Set<Long> starts = new HashSet<>();
        Set<Long> ends = new HashSet<>();
        for (int ox = 0; ox < w; ox++) {
            for (int oz = 0; oz < w; oz++) {
                int sax = sx - ox, saz = sz - oz;
                if (anchorWalkable(spec, probe, sax, saz, w, deckY, headroom, minX, maxX, minZ, maxZ)) {
                    starts.add(ProtectedZone.colKey(sax, saz));
                }
                int eax = ex - ox, eaz = ez - oz;
                if (anchorWalkable(spec, probe, eax, eaz, w, deckY, headroom, minX, maxX, minZ, maxZ)) {
                    ends.add(ProtectedZone.colKey(eax, eaz));
                }
            }
        }
        if (starts.isEmpty() || ends.isEmpty()) {
            return false;
        }
        Set<Long> visited = new HashSet<>(starts);
        ArrayDeque<Long> q = new ArrayDeque<>(starts);
        while (!q.isEmpty()) {
            long cur = q.poll();
            if (ends.contains(cur)) {
                return true;
            }
            int ax = ProtectedZone.colX(cur);
            int az = ProtectedZone.colZ(cur);
            for (int[] d : CARDINAL) {
                int nx = ax + d[0];
                int nz = az + d[1];
                long nk = ProtectedZone.colKey(nx, nz);
                if (visited.contains(nk)) continue;
                if (anchorWalkable(spec, probe, nx, nz, w, deckY, headroom, minX, maxX, minZ, maxZ)) {
                    visited.add(nk);
                    q.add(nk);
                }
            }
        }
        return false;
    }

    private static boolean anchorWalkable(
            RoadSpec spec, RoadProbe probe,
            int ax, int az, int w, int deckY, int headroom,
            int minX, int maxX, int minZ, int maxZ) {
        if (ax < minX || ax + w - 1 > maxX || az < minZ || az + w - 1 > maxZ) return false;
        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < w; dz++) {
                if (!canStandNoJump(spec, probe, ax + dx, az + dz, deckY, headroom)) {
                    return false;
                }
            }
        }
        return true;
    }
}

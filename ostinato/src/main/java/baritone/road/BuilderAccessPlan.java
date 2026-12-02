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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Plans an ordered, wavefront construction sequence for a candidate road alignment or 3D graded road network so an
 * ordinary player/bot can clear headroom/hillside obstacles, place support/deck full blocks, and place properly
 * oriented stairs and bottom slabs without stranding itself or entering/editing any protected plot.
 */
public final class BuilderAccessPlan {

    /** Conservative ordinary player reach squared in XZ (3 blocks horizontally -> safely within 4.5-block reach). */
    public static final int SAFE_STAND_DIST_SQR = 9;
    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    public enum OpKind {
        CLEAR,
        PLACE
    }

    public record BuildOp(
            OpKind kind,
            int x, int y, int z,
            int standX, int standY, int standZ,
            int supportX, int supportY, int supportZ,
            SurfaceKind surfaceKind
    ) {
        /** Phase 7.1 backwards-compatible constructor (defaults to {@link SurfaceKind#FULL} for PLACE, NONE for CLEAR). */
        public BuildOp(
                OpKind kind,
                int x, int y, int z,
                int standX, int standY, int standZ,
                int supportX, int supportY, int supportZ) {
            this(kind, x, y, z, standX, standY, standZ, supportX, supportY, supportZ,
                    kind == OpKind.CLEAR ? SurfaceKind.NONE : SurfaceKind.FULL);
        }

        public long cellKey() {
            return ProtectedZone.key(x, y, z);
        }
    }

    private final boolean feasible;
    private final List<BuildOp> operations;
    private final List<List<BuildOp>> stages;
    private final String refusalReason;

    private BuilderAccessPlan(boolean feasible, List<BuildOp> operations, List<List<BuildOp>> stages, String refusalReason) {
        this.feasible = feasible;
        this.operations = List.copyOf(operations);
        this.stages = List.copyOf(stages);
        this.refusalReason = refusalReason;
    }

    public boolean feasible() {
        return feasible;
    }

    public List<BuildOp> operations() {
        return operations;
    }

    /** Wavefront batches suitable for staged execution through {@code BuilderProcess}. */
    public List<List<BuildOp>> stages() {
        return stages;
    }

    public String refusalReason() {
        return refusalReason;
    }

    public int placeOpCount() {
        int n = 0;
        for (BuildOp op : operations) {
            if (op.kind() == OpKind.PLACE) n++;
        }
        return n;
    }

    public int clearOpCount() {
        int n = 0;
        for (BuildOp op : operations) {
            if (op.kind() == OpKind.CLEAR) n++;
        }
        return n;
    }

    /**
     * Phase 7.1 level-only fast builder access planner.
     */
    public static BuilderAccessPlan plan(RoadSpec spec, CorridorSurvey survey, List<Long> orderedFootprintCols) {
        int deckY = survey.deckY;
        int headroom = survey.headroom;
        int minX = survey.minX, minZ = survey.minZ;
        int sizeX = survey.sizeX, sizeZ = survey.sizeZ;
        int total = sizeX * sizeZ;

        for (long col : orderedFootprintCols) {
            int cx = ProtectedZone.colX(col);
            int cz = ProtectedZone.colZ(col);
            if (survey.isProtected(cx, cz)) {
                return new BuilderAccessPlan(false, List.of(), List.of(),
                        "Footprint column (" + cx + "," + cz + ") intersects protected zone");
            }
        }

        Map<Long, Integer> progressOrder = new HashMap<>(orderedFootprintCols.size() * 2);
        for (int i = 0; i < orderedFootprintCols.size(); i++) {
            progressOrder.putIfAbsent(orderedFootprintCols.get(i), i);
        }

        boolean[] allowedCol = new boolean[total];
        boolean[] solidDeck = new boolean[total];
        byte[] pendingClear = new byte[total];
        for (int x = survey.minX; x <= survey.maxX; x++) {
            int ox = x - minX;
            for (int z = survey.minZ; z <= survey.maxZ; z++) {
                int idx = ox * sizeZ + (z - minZ);
                boolean ok = !survey.isProtected(x, z) && !survey.isUnloaded(x, z) && !survey.isClearanceBlocked(x, z);
                allowedCol[idx] = ok;
                if (ok) {
                    solidDeck[idx] = survey.hasSolidDeck(x, z);
                    pendingClear[idx] = (byte) survey.clearMask(x, z);
                }
            }
        }

        LinkedHashSet<Long> remainingPlaces = new LinkedHashSet<>();
        LinkedHashMap<Long, List<Integer>> remainingClearsByCol = new LinkedHashMap<>();
        int totalClearOps = 0;
        for (long col : orderedFootprintCols) {
            int cx = ProtectedZone.colX(col);
            int cz = ProtectedZone.colZ(col);
            int mask = survey.clearMask(cx, cz);
            if (mask != 0) {
                List<Integer> ys = new ArrayList<>();
                for (int dy = headroom; dy >= 0; dy--) {
                    if ((mask & (1 << dy)) != 0) {
                        ys.add(deckY + dy);
                    }
                }
                if (!ys.isEmpty()) {
                    remainingClearsByCol.put(col, ys);
                    totalClearOps += ys.size();
                }
            }
            if (!survey.hasSolidDeck(cx, cz)) {
                remainingPlaces.add(col);
            }
        }

        int[] startSeeds = findInitialStandSeeds(spec, survey, orderedFootprintCols, allowedCol, solidDeck, pendingClear);
        if (startSeeds.length == 0) {
            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "No safe non-protected walkable starting stand near " + spec.startLabel());
        }

        int[] visitStamp = new int[total];
        int[] bfsQueue = new int[total];
        int stamp = 1;
        List<BuildOp> ops = new ArrayList<>(totalClearOps + remainingPlaces.size());
        int maxIterations = (totalClearOps + remainingPlaces.size()) * 2 + 16;

        boolean dirtyReachable = true;

        for (int iter = 0; iter < maxIterations; iter++) {
            if (remainingClearsByCol.isEmpty() && remainingPlaces.isEmpty()) {
                break;
            }
            if (dirtyReachable) {
                stamp++;
                runBfs(minX, minZ, sizeX, sizeZ, startSeeds, allowedCol, solidDeck, pendingClear, visitStamp, stamp, bfsQueue);
                dirtyReachable = false;
            }

            BuildOp nextOp = pickNextClearOp(minX, minZ, sizeX, sizeZ, deckY, visitStamp, stamp, remainingClearsByCol, progressOrder);
            if (nextOp != null) {
                ops.add(nextOp);
                long col = ProtectedZone.colKey(nextOp.x(), nextOp.z());
                List<Integer> ys = remainingClearsByCol.get(col);
                ys.remove(Integer.valueOf(nextOp.y()));
                if (ys.isEmpty()) {
                    remainingClearsByCol.remove(col);
                }
                int idx = (nextOp.x() - minX) * sizeZ + (nextOp.z() - minZ);
                int dy = nextOp.y() - deckY;
                pendingClear[idx] = (byte) ((pendingClear[idx] & 0xFF) & ~(1 << dy));
                if (solidDeck[idx] && ((pendingClear[idx] & 0xFF) & ~1) == 0) {
                    dirtyReachable = true;
                }
                continue;
            }

            nextOp = pickNextPlaceOp(survey, minX, minZ, sizeX, sizeZ, deckY, visitStamp, stamp,
                    solidDeck, pendingClear, remainingPlaces, progressOrder);
            if (nextOp != null) {
                ops.add(nextOp);
                long col = ProtectedZone.colKey(nextOp.x(), nextOp.z());
                remainingPlaces.remove(col);
                int idx = (nextOp.x() - minX) * sizeZ + (nextOp.z() - minZ);
                solidDeck[idx] = true;
                if (((pendingClear[idx] & 0xFF) & ~1) == 0) {
                    dirtyReachable = true;
                }
                continue;
            }

            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "Builder access blocked: " + remainingPlaces.size() + " deck placements and "
                            + remainingClearsByCol.size() + " clear columns unreachable without stranding or entering protected zone");
        }

        if (!remainingClearsByCol.isEmpty() || !remainingPlaces.isEmpty()) {
            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "Builder access planner exceeded iteration bound with unfinished work");
        }

        if (dirtyReachable) {
            stamp++;
            runBfs(minX, minZ, sizeX, sizeZ, startSeeds, allowedCol, solidDeck, pendingClear, visitStamp, stamp, bfsQueue);
        }
        int endIdx = (spec.endX() - minX) * sizeZ + (spec.endZ() - minZ);
        if (endIdx < 0 || endIdx >= total || visitStamp[endIdx] != stamp) {
            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "Post-construction walkable check cannot reach destination " + spec.endLabel() + " from " + spec.startLabel());
        }

        List<List<BuildOp>> stages = groupIntoStages(ops, 4);
        return new BuilderAccessPlan(true, ops, stages, "");
    }

    /**
     * Wave 2 3D builder access planner for graded stair/slab alignments and multi-waypoint road networks.
     * Orders hillside/headroom clears, support full blocks, deck full blocks, and oriented stairs/slabs so an
     * ordinary player never strands itself, always has a valid adjacent support face, and never edits or stands
     * inside any protected plot.
     */
    public static BuilderAccessPlan planGraded(
            RoadSpec spec,
            CorridorSurvey survey,
            List<RoadAlignment.DeckColumn> deckColumns) {
        int minX = survey.minX, minY = survey.minY, minZ = survey.minZ;
        int sizeX = survey.sizeX, sizeY = survey.sizeY, sizeZ = survey.sizeZ;
        int total3d = sizeX * sizeZ * sizeY;

        // Defense-in-depth: never permit any planned column or vertical envelope inside a protected zone.
        for (RoadAlignment.DeckColumn dc : deckColumns) {
            int yLo = dc.deckY() - (dc.surfaceKind() == SurfaceKind.FULL ? 0 : 1);
            int yHi = dc.deckY() + dc.requiredHeadroom();
            if (spec.isProtectedColumn(dc.x(), dc.z(), yLo, yHi)) {
                return new BuilderAccessPlan(false, List.of(), List.of(),
                        "Footprint column (" + dc.x() + "," + dc.deckY() + "," + dc.z() + ") intersects protected zone");
            }
        }

        // Initialize mutable 3D simulation grids from the bounded survey.
        CellKind[] simCell = new CellKind[total3d];
        SurfaceKind[] simSurf = new SurfaceKind[total3d];
        boolean[] protectedCell = new boolean[total3d];
        for (int x = survey.minX; x <= survey.maxX; x++) {
            int ox = x - minX;
            for (int z = survey.minZ; z <= survey.maxZ; z++) {
                int colBase = (ox * sizeZ + (z - minZ)) * sizeY;
                boolean colProtPossible = survey.isProtectedColumn3d(x, z);
                for (int y = survey.minY; y <= survey.maxY; y++) {
                    int off = colBase + (y - minY);
                    simCell[off] = survey.cellAt(x, y, z);
                    simSurf[off] = survey.surfaceAt(x, y, z);
                    protectedCell[off] = colProtPossible && spec.isProtected(x, y, z);
                }
            }
        }

        record PendingPlace(int x, int y, int z, SurfaceKind surface, int order, boolean isSupport) {}
        record PendingClear(int x, int y, int z, int order) {}

        Map<Long, PendingClear> remainingClears = new LinkedHashMap<>();
        Map<Long, PendingPlace> remainingPlaces = new LinkedHashMap<>();

        for (int i = 0; i < deckColumns.size(); i++) {
            RoadAlignment.DeckColumn dc = deckColumns.get(i);
            int x = dc.x(), dy = dc.deckY(), z = dc.z();
            SurfaceKind want = dc.surfaceKind();

            // 1. Support block directly underneath stairs/slabs if not already solid full.
            if (want != SurfaceKind.FULL) {
                int sy = dy - 1;
                CellKind below = survey.cellAt(x, sy, z);
                if (!below.isWalkableFullDeck()) {
                    long sk = ProtectedZone.key(x, sy, z);
                    if (below == CellKind.SOLID_NON_FULL_CLEARABLE) {
                        remainingClears.putIfAbsent(sk, new PendingClear(x, sy, z, i));
                    }
                    remainingPlaces.putIfAbsent(sk, new PendingPlace(x, sy, z, SurfaceKind.FULL, i, true));
                }
            }

            // 2. Deck cell itself (clear obstacle if needed, then place full/slab/stair).
            CellKind deckCell = survey.cellAt(x, dy, z);
            SurfaceKind existingSurf = survey.surfaceAt(x, dy, z);
            long dk = ProtectedZone.key(x, dy, z);
            if (want == SurfaceKind.FULL) {
                if (!deckCell.isWalkableFullDeck()) {
                    if (deckCell == CellKind.SOLID_NON_FULL_CLEARABLE) {
                        remainingClears.putIfAbsent(dk, new PendingClear(x, dy, z, i));
                    }
                    remainingPlaces.put(dk, new PendingPlace(x, dy, z, SurfaceKind.FULL, i, false));
                }
            } else {
                if (existingSurf != want) {
                    if (deckCell.isClearableObstacle()) {
                        remainingClears.putIfAbsent(dk, new PendingClear(x, dy, z, i));
                    }
                    remainingPlaces.put(dk, new PendingPlace(x, dy, z, want, i, false));
                }
            }

            // 3. Headroom cells (top-down order preferred during execution).
            for (int h = dc.requiredHeadroom(); h >= 1; h--) {
                int hy = dy + h;
                CellKind above = survey.cellAt(x, hy, z);
                if (!above.isPassableHeadroom()) {
                    if (!above.isClearableObstacle()) {
                        return new BuilderAccessPlan(false, List.of(), List.of(),
                                "Unbreakable/impassable headroom cell at (" + x + "," + hy + "," + z + ")");
                    }
                    long hk = ProtectedZone.key(x, hy, z);
                    remainingClears.putIfAbsent(hk, new PendingClear(x, hy, z, i));
                }
            }
        }

        // Seed 3D builder reachability from start waypoint.
        int[] startSeeds = findInitial3dSeeds(spec, survey, simCell, simSurf, protectedCell);
        if (startSeeds.length == 0) {
            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "No safe non-protected walkable starting stand near " + spec.startLabel());
        }

        int[] visitStamp = new int[total3d];
        int[] bfsQueue = new int[total3d];
        int stamp = 1;
        boolean dirtyReach = true;

        int totalOps = remainingClears.size() + remainingPlaces.size();
        List<BuildOp> ops = new ArrayList<>(totalOps);
        int maxIters = totalOps * 2 + 32;

        for (int iter = 0; iter < maxIters; iter++) {
            if (remainingClears.isEmpty() && remainingPlaces.isEmpty()) {
                break;
            }
            if (dirtyReach) {
                stamp++;
                runBfs3d(survey, startSeeds, simCell, simSurf, protectedCell, visitStamp, stamp, bfsQueue);
                dirtyReach = false;
            }

            // 1. Pick reachable CLEAR op (prefer top-most pending clear in column, earliest progress order).
            PendingClear chosenClear = null;
            int[] chosenClearStand = null;
            int bestClearScore = Integer.MAX_VALUE;
            for (PendingClear pc : remainingClears.values()) {
                // Clear top-down within the same column when higher clear exists.
                if (remainingClears.containsKey(ProtectedZone.key(pc.x(), pc.y() + 1, pc.z()))) {
                    continue;
                }
                int[] stand = findNearestStand3d(survey, pc.x(), pc.y(), pc.z(), visitStamp, stamp, true, 0, 0);
                if (stand == null) continue;
                int dist = (stand[0] - pc.x()) * (stand[0] - pc.x()) + (stand[2] - pc.z()) * (stand[2] - pc.z());
                int score = pc.order() * 32 + dist;
                if (score < bestClearScore) {
                    bestClearScore = score;
                    chosenClear = pc;
                    chosenClearStand = stand;
                }
            }
            if (chosenClear != null) {
                ops.add(new BuildOp(OpKind.CLEAR,
                        chosenClear.x(), chosenClear.y(), chosenClear.z(),
                        chosenClearStand[0], chosenClearStand[1], chosenClearStand[2],
                        chosenClear.x(), chosenClear.y(), chosenClear.z(),
                        SurfaceKind.NONE));
                remainingClears.remove(ProtectedZone.key(chosenClear.x(), chosenClear.y(), chosenClear.z()));
                int off = idx3d(survey, chosenClear.x(), chosenClear.y(), chosenClear.z());
                simCell[off] = CellKind.AIR;
                simSurf[off] = SurfaceKind.NONE;
                dirtyReach = true;
                continue;
            }

            // 2. Pick reachable PLACE op (support & full blocks before stairs/slabs; stairs prefer -facing stand).
            PendingPlace chosenPlace = null;
            int[] chosenPlaceStand = null;
            int[] chosenSupport = null;
            int bestPlaceScore = Integer.MAX_VALUE;
            for (PendingPlace pp : remainingPlaces.values()) {
                long pk = ProtectedZone.key(pp.x(), pp.y(), pp.z());
                if (remainingClears.containsKey(pk)) {
                    continue; // cell must be cleared first
                }
                int[] support;
                if (pp.surface() == SurfaceKind.FULL) {
                    support = findSupportFace3d(survey, simCell, pp.x(), pp.y(), pp.z());
                } else {
                    // Stairs and slabs require solid support directly underneath at (x, y-1, z).
                    if (!survey.inBounds3d(pp.x(), pp.y() - 1, pp.z())) continue;
                    CellKind below = simCell[idx3d(survey, pp.x(), pp.y() - 1, pp.z())];
                    if (!below.isWalkableFullDeck()) continue;
                    support = new int[]{pp.x(), pp.y() - 1, pp.z()};
                }
                if (support == null) continue;

                int preferDx = pp.surface().isStair() ? pp.surface().facingDx() : 0;
                int preferDz = pp.surface().isStair() ? pp.surface().facingDz() : 0;
                int[] stand = findNearestStand3d(survey, pp.x(), pp.y(), pp.z(), visitStamp, stamp, true, preferDx, preferDz);
                if (stand == null) continue;

                int dist = (stand[0] - pp.x()) * (stand[0] - pp.x()) + (stand[2] - pp.z()) * (stand[2] - pp.z());
                boolean goodStairSide = !pp.surface().isStair()
                        || ((pp.x() - stand[0]) * preferDx + (pp.z() - stand[2]) * preferDz > 0);
                // Prefer support blocks first, then full blocks, then well-oriented stairs/slabs in progress order.
                int kindBias = pp.isSupport() ? 0 : (pp.surface() == SurfaceKind.FULL ? 8 : (goodStairSide ? 16 : 200));
                int score = pp.order() * 32 + kindBias + dist;
                if (score < bestPlaceScore) {
                    bestPlaceScore = score;
                    chosenPlace = pp;
                    chosenPlaceStand = stand;
                    chosenSupport = support;
                }
            }
            if (chosenPlace != null) {
                ops.add(new BuildOp(OpKind.PLACE,
                        chosenPlace.x(), chosenPlace.y(), chosenPlace.z(),
                        chosenPlaceStand[0], chosenPlaceStand[1], chosenPlaceStand[2],
                        chosenSupport[0], chosenSupport[1], chosenSupport[2],
                        chosenPlace.surface()));
                remainingPlaces.remove(ProtectedZone.key(chosenPlace.x(), chosenPlace.y(), chosenPlace.z()));
                int off = idx3d(survey, chosenPlace.x(), chosenPlace.y(), chosenPlace.z());
                simCell[off] = chosenPlace.surface() == SurfaceKind.FULL
                        ? CellKind.SOLID_FULL
                        : CellKind.SOLID_NON_FULL_CLEARABLE;
                simSurf[off] = chosenPlace.surface();
                dirtyReach = true;
                continue;
            }

            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "Builder access blocked: " + remainingPlaces.size() + " placements and "
                            + remainingClears.size() + " clears unreachable without stranding or entering protected zone");
        }

        if (!remainingClears.isEmpty() || !remainingPlaces.isEmpty()) {
            return new BuilderAccessPlan(false, List.of(), List.of(),
                    "Builder access planner exceeded iteration bound with unfinished work");
        }

        if (dirtyReach) {
            stamp++;
            runBfs3d(survey, startSeeds, simCell, simSurf, protectedCell, visitStamp, stamp, bfsQueue);
        }
        for (int i = 1; i < spec.waypoints().size(); i++) {
            RoadSpec.Waypoint wp = spec.waypoints().get(i);
            if (!survey.inBounds3d(wp.x(), wp.y(), wp.z())
                    || visitStamp[idx3d(survey, wp.x(), wp.y(), wp.z())] != stamp) {
                return new BuilderAccessPlan(false, List.of(), List.of(),
                        "Post-construction walkable check cannot reach waypoint " + wp.label() + " from " + spec.startLabel());
            }
        }

        List<List<BuildOp>> stages = groupIntoStages(ops, 4);
        return new BuilderAccessPlan(true, ops, stages, "");
    }

    private static int idx3d(CorridorSurvey survey, int x, int y, int z) {
        return ((x - survey.minX) * survey.sizeZ + (z - survey.minZ)) * survey.sizeY + (y - survey.minY);
    }

    private static boolean isStandWalkable3d(
            CorridorSurvey survey,
            int x, int feetY, int z,
            CellKind[] simCell,
            SurfaceKind[] simSurf,
            boolean[] protectedCell) {
        if (!survey.inBounds(x, z)) return false;
        if (feetY - 1 < survey.minY || feetY + 1 > survey.maxY) return false;
        int floorOff = idx3d(survey, x, feetY - 1, z);
        int feetOff = floorOff + 1;
        int headOff = floorOff + 2;
        if (protectedCell[floorOff] || protectedCell[feetOff] || protectedCell[headOff]) {
            return false;
        }
        return simSurf[floorOff].isWalkableSurface()
                && simCell[feetOff].isPassableHeadroom()
                && simCell[headOff].isPassableHeadroom();
    }

    private static int[] findInitial3dSeeds(
            RoadSpec spec,
            CorridorSurvey survey,
            CellKind[] simCell,
            SurfaceKind[] simSurf,
            boolean[] protectedCell) {
        List<Integer> seeds = new ArrayList<>();
        RoadSpec.Waypoint start = spec.waypoints().get(0);
        if (isStandWalkable3d(survey, start.x(), start.y(), start.z(), simCell, simSurf, protectedCell)) {
            seeds.add(idx3d(survey, start.x(), start.y(), start.z()));
        }
        if (seeds.isEmpty()) {
            for (int r = 1; r <= 2 && seeds.isEmpty(); r++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        for (int dy = -1; dy <= 1; dy++) {
                            int x = start.x() + dx;
                            int y = start.y() + dy;
                            int z = start.z() + dz;
                            if (isStandWalkable3d(survey, x, y, z, simCell, simSurf, protectedCell)) {
                                seeds.add(idx3d(survey, x, y, z));
                            }
                        }
                    }
                }
            }
        }
        int[] out = new int[seeds.size()];
        for (int i = 0; i < seeds.size(); i++) out[i] = seeds.get(i);
        return out;
    }

    private static void runBfs3d(
            CorridorSurvey survey,
            int[] seeds,
            CellKind[] simCell,
            SurfaceKind[] simSurf,
            boolean[] protectedCell,
            int[] visitStamp,
            int stamp,
            int[] queue) {
        int head = 0, tail = 0;
        int sizeY = survey.sizeY;
        int sizeZ = survey.sizeZ;
        for (int seed : seeds) {
            if (visitStamp[seed] != stamp) {
                visitStamp[seed] = stamp;
                queue[tail++] = seed;
            }
        }
        while (head < tail) {
            int cur = queue[head++];
            int oy = cur % sizeY;
            int col = cur / sizeY;
            int oz = col % sizeZ;
            int ox = col / sizeZ;
            int cx = survey.minX + ox;
            int cy = survey.minY + oy;
            int cz = survey.minZ + oz;

            for (int[] d : CARDINAL) {
                int nx = cx + d[0];
                int nz = cz + d[1];
                if (!survey.inBounds(nx, nz)) continue;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = cy + dy;
                    if (!isStandWalkable3d(survey, nx, ny, nz, simCell, simSurf, protectedCell)) {
                        continue;
                    }
                    // Step-up needs overhead clearance at source; step-down needs overhead clearance at dest.
                    if (dy == 1 && cy + 2 <= survey.maxY && !simCell[idx3d(survey, cx, cy + 2, cz)].isPassableHeadroom()) {
                        continue;
                    }
                    if (dy == -1 && ny + 2 <= survey.maxY && !simCell[idx3d(survey, nx, ny + 2, nz)].isPassableHeadroom()) {
                        continue;
                    }
                    int nOff = idx3d(survey, nx, ny, nz);
                    if (visitStamp[nOff] != stamp) {
                        visitStamp[nOff] = stamp;
                        queue[tail++] = nOff;
                    }
                }
            }
        }
    }

    private static int[] findSupportFace3d(CorridorSurvey survey, CellKind[] simCell, int x, int y, int z) {
        if (survey.inBounds3d(x, y - 1, z) && simCell[idx3d(survey, x, y - 1, z)].canPlaceAgainst()) {
            return new int[]{x, y - 1, z};
        }
        for (int[] d : CARDINAL) {
            int nx = x + d[0];
            int nz = z + d[1];
            if (survey.inBounds3d(nx, y, nz) && simCell[idx3d(survey, nx, y, nz)].canPlaceAgainst()) {
                return new int[]{nx, y, nz};
            }
        }
        return null;
    }

    private static int[] findNearestStand3d(
            CorridorSurvey survey,
            int tx, int ty, int tz,
            int[] visitStamp, int stamp,
            boolean forbidInsideTarget,
            int preferFacingDx, int preferFacingDz) {
        int bestX = 0, bestY = 0, bestZ = 0;
        int bestScore = Integer.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            int sx = tx + dx;
            if (sx < survey.minX || sx > survey.maxX) continue;
            for (int dz = -3; dz <= 3; dz++) {
                int d2 = dx * dx + dz * dz;
                if (d2 > SAFE_STAND_DIST_SQR) continue;
                int sz = tz + dz;
                if (sz < survey.minZ || sz > survey.maxZ) continue;
                for (int dy = -1; dy <= 2; dy++) {
                    int sy = ty + dy;
                    if (sy < survey.minY || sy > survey.maxY) continue;
                    // Never stand inside the block being placed/cleared (feet at sy, head at sy+1).
                    if (forbidInsideTarget && sx == tx && sz == tz && (sy == ty || sy == ty - 1)) {
                        continue;
                    }
                    if (visitStamp[idx3d(survey, sx, sy, sz)] != stamp) {
                        continue;
                    }
                    int score = d2 * 4 + Math.abs(dy - 1) * 3;
                    if (preferFacingDx != 0 || preferFacingDz != 0) {
                        // Look vector from stand to target is (tx - sx, tz - sz) = (-dx, -dz).
                        int along = (-dx) * preferFacingDx + (-dz) * preferFacingDz;
                        int perp = Math.abs((-dx) * preferFacingDz - (-dz) * preferFacingDx);
                        if (along > 0 && along > perp) {
                            // Clean yaw margin on the required stair facing side!
                            score -= 100;
                        } else if (along > 0) {
                            score -= 20;
                        } else {
                            score += 50;
                        }
                    }
                    if (score < bestScore) {
                        bestScore = score;
                        bestX = sx;
                        bestY = sy;
                        bestZ = sz;
                    }
                }
            }
        }
        return bestScore == Integer.MAX_VALUE ? null : new int[]{bestX, bestY, bestZ};
    }

    // ---- Phase 7.1 2D helpers ----

    private static boolean isWalkableIdx(int idx, boolean[] allowedCol, boolean[] solidDeck, byte[] pendingClear) {
        return allowedCol[idx] && solidDeck[idx] && ((pendingClear[idx] & 0xFF) & ~1) == 0;
    }

    private static int[] findInitialStandSeeds(
            RoadSpec spec,
            CorridorSurvey survey,
            List<Long> footprintCols,
            boolean[] allowedCol,
            boolean[] solidDeck,
            byte[] pendingClear) {
        int minX = survey.minX, minZ = survey.minZ, sizeZ = survey.sizeZ;
        List<Integer> seeds = new ArrayList<>();
        if (survey.inBounds(spec.startX(), spec.startZ())) {
            int sIdx = (spec.startX() - minX) * sizeZ + (spec.startZ() - minZ);
            if (isWalkableIdx(sIdx, allowedCol, solidDeck, pendingClear)) {
                seeds.add(sIdx);
            }
        }
        if (seeds.isEmpty()) {
            for (int r = 1; r <= 2 && seeds.isEmpty(); r++) {
                for (int dx = -r; dx <= r; dx++) {
                    for (int dz = -r; dz <= r; dz++) {
                        int x = spec.startX() + dx;
                        int z = spec.startZ() + dz;
                        if (survey.inBounds(x, z)) {
                            int idx = (x - minX) * sizeZ + (z - minZ);
                            if (isWalkableIdx(idx, allowedCol, solidDeck, pendingClear)) {
                                seeds.add(idx);
                            }
                        }
                    }
                }
            }
        }
        if (seeds.isEmpty()) {
            for (long col : footprintCols) {
                int x = ProtectedZone.colX(col);
                int z = ProtectedZone.colZ(col);
                if (Math.abs(x - spec.startX()) <= 2 && Math.abs(z - spec.startZ()) <= 2 && survey.inBounds(x, z)) {
                    int idx = (x - minX) * sizeZ + (z - minZ);
                    if (isWalkableIdx(idx, allowedCol, solidDeck, pendingClear)) {
                        seeds.add(idx);
                    }
                }
            }
        }
        int[] out = new int[seeds.size()];
        for (int i = 0; i < seeds.size(); i++) out[i] = seeds.get(i);
        return out;
    }

    private static void runBfs(
            int minX, int minZ, int sizeX, int sizeZ,
            int[] seeds,
            boolean[] allowedCol,
            boolean[] solidDeck,
            byte[] pendingClear,
            int[] visitStamp,
            int stamp,
            int[] queue) {
        int head = 0, tail = 0;
        for (int seed : seeds) {
            if (visitStamp[seed] != stamp) {
                visitStamp[seed] = stamp;
                queue[tail++] = seed;
            }
        }
        while (head < tail) {
            int cur = queue[head++];
            int ox = cur / sizeZ;
            int oz = cur % sizeZ;
            if (ox + 1 < sizeX) {
                int n = cur + sizeZ;
                if (visitStamp[n] != stamp && isWalkableIdx(n, allowedCol, solidDeck, pendingClear)) {
                    visitStamp[n] = stamp;
                    queue[tail++] = n;
                }
            }
            if (ox > 0) {
                int n = cur - sizeZ;
                if (visitStamp[n] != stamp && isWalkableIdx(n, allowedCol, solidDeck, pendingClear)) {
                    visitStamp[n] = stamp;
                    queue[tail++] = n;
                }
            }
            if (oz + 1 < sizeZ) {
                int n = cur + 1;
                if (visitStamp[n] != stamp && isWalkableIdx(n, allowedCol, solidDeck, pendingClear)) {
                    visitStamp[n] = stamp;
                    queue[tail++] = n;
                }
            }
            if (oz > 0) {
                int n = cur - 1;
                if (visitStamp[n] != stamp && isWalkableIdx(n, allowedCol, solidDeck, pendingClear)) {
                    visitStamp[n] = stamp;
                    queue[tail++] = n;
                }
            }
        }
    }

    private static BuildOp pickNextClearOp(
            int minX, int minZ, int sizeX, int sizeZ,
            int deckY,
            int[] visitStamp, int stamp,
            Map<Long, List<Integer>> remainingClearsByCol,
            Map<Long, Integer> progressOrder) {
        BuildOp best = null;
        int bestProgress = Integer.MAX_VALUE;
        int bestDist = Integer.MAX_VALUE;
        for (Map.Entry<Long, List<Integer>> entry : remainingClearsByCol.entrySet()) {
            long col = entry.getKey();
            int tx = ProtectedZone.colX(col);
            int tz = ProtectedZone.colZ(col);
            int ty = entry.getValue().get(0);
            boolean isDeckClear = (ty == deckY);
            int[] stand = findNearestStand(tx, tz, minX, minZ, sizeX, sizeZ, visitStamp, stamp, isDeckClear);
            if (stand == null) continue;
            int prog = progressOrder.getOrDefault(col, Integer.MAX_VALUE);
            int dist = (stand[0] - tx) * (stand[0] - tx) + (stand[1] - tz) * (stand[1] - tz);
            if (prog < bestProgress || (prog == bestProgress && dist < bestDist)) {
                bestProgress = prog;
                bestDist = dist;
                best = new BuildOp(OpKind.CLEAR, tx, ty, tz, stand[0], deckY + 1, stand[1], tx, ty, tz, SurfaceKind.NONE);
            }
        }
        return best;
    }

    private static BuildOp pickNextPlaceOp(
            CorridorSurvey survey,
            int minX, int minZ, int sizeX, int sizeZ,
            int deckY,
            int[] visitStamp, int stamp,
            boolean[] solidDeck,
            byte[] pendingClear,
            LinkedHashSet<Long> remainingPlaces,
            Map<Long, Integer> progressOrder) {
        BuildOp best = null;
        int bestProgress = Integer.MAX_VALUE;
        int bestSupportScore = Integer.MAX_VALUE;
        for (long col : remainingPlaces) {
            int tx = ProtectedZone.colX(col);
            int tz = ProtectedZone.colZ(col);
            int idx = (tx - minX) * sizeZ + (tz - minZ);
            if (((pendingClear[idx] & 0xFF) & 1) != 0) {
                continue;
            }
            int[] support = findSupportFace(survey, tx, deckY, tz, minX, minZ, sizeX, sizeZ, solidDeck);
            if (support == null) {
                continue;
            }
            int[] stand = findNearestStand(tx, tz, minX, minZ, sizeX, sizeZ, visitStamp, stamp, true);
            if (stand == null) {
                continue;
            }
            int prog = progressOrder.getOrDefault(col, Integer.MAX_VALUE);
            int standDist = (stand[0] - tx) * (stand[0] - tx) + (stand[1] - tz) * (stand[1] - tz);
            if (prog < bestProgress || (prog == bestProgress && standDist < bestSupportScore)) {
                bestProgress = prog;
                bestSupportScore = standDist;
                best = new BuildOp(OpKind.PLACE, tx, deckY, tz,
                        stand[0], deckY + 1, stand[1],
                        support[0], support[1], support[2], SurfaceKind.FULL);
            }
        }
        return best;
    }

    private static int[] findSupportFace(
            CorridorSurvey survey,
            int x, int deckY, int z,
            int minX, int minZ, int sizeX, int sizeZ,
            boolean[] solidDeck) {
        for (int[] d : CARDINAL) {
            int ox = (x + d[0]) - minX;
            int oz = (z + d[1]) - minZ;
            if (ox >= 0 && ox < sizeX && oz >= 0 && oz < sizeZ && solidDeck[ox * sizeZ + oz]) {
                return new int[]{x + d[0], deckY, z + d[1]};
            }
        }
        if (survey.hasSolidBelow(x, z)) {
            return new int[]{x, deckY - 1, z};
        }
        return null;
    }

    private static int[] findNearestStand(
            int tx, int tz,
            int minX, int minZ, int sizeX, int sizeZ,
            int[] visitStamp, int stamp,
            boolean forbidSelf) {
        int bestX = 0, bestZ = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int dx = -3; dx <= 3; dx++) {
            int ox = (tx + dx) - minX;
            if (ox < 0 || ox >= sizeX) continue;
            for (int dz = -3; dz <= 3; dz++) {
                int d2 = dx * dx + dz * dz;
                if (d2 > SAFE_STAND_DIST_SQR || (forbidSelf && d2 == 0) || d2 >= bestDist) continue;
                int oz = (tz + dz) - minZ;
                if (oz < 0 || oz >= sizeZ) continue;
                if (visitStamp[ox * sizeZ + oz] == stamp) {
                    bestDist = d2;
                    bestX = tx + dx;
                    bestZ = tz + dz;
                }
            }
        }
        return bestDist == Integer.MAX_VALUE ? null : new int[]{bestX, bestZ};
    }

    private static List<List<BuildOp>> groupIntoStages(List<BuildOp> ops, int maxStageOps) {
        if (ops.isEmpty()) {
            return List.of();
        }
        List<List<BuildOp>> out = new ArrayList<>();
        List<BuildOp> current = new ArrayList<>();
        Set<Long> currentCells = new HashSet<>();
        OpKind curKind = null;
        SurfaceKind curSurface = null;
        int anchorX = 0, anchorY = 0, anchorZ = 0;
        for (BuildOp op : ops) {
            boolean sameCellConflict = currentCells.contains(op.cellKey())
                    || (op.kind() == OpKind.PLACE && currentCells.contains(ProtectedZone.key(op.supportX(), op.supportY(), op.supportZ())));
            boolean startNew = current.isEmpty()
                    || sameCellConflict
                    || op.kind() != curKind
                    || op.surfaceKind() != curSurface
                    || current.size() >= maxStageOps
                    || Math.abs(op.x() - anchorX) > 4
                    || Math.abs(op.y() - anchorY) > 2
                    || Math.abs(op.z() - anchorZ) > 4;
            if (startNew && !current.isEmpty()) {
                out.add(List.copyOf(current));
                current = new ArrayList<>();
                currentCells.clear();
            }
            if (current.isEmpty()) {
                curKind = op.kind();
                curSurface = op.surfaceKind();
                anchorX = op.x();
                anchorY = op.y();
                anchorZ = op.z();
            }
            current.add(op);
            currentCells.add(op.cellKey());
        }
        if (!current.isEmpty()) {
            out.add(List.copyOf(current));
        }
        return out;
    }
}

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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Classifies every feet cell of the selection with {@link SpawnRules} and separates the eligible dark ones the bot
 * can walk to from the ones it cannot (sealed pockets, cells behind unloaded chunks). Everything is computed from one
 * {@link SpawnGrid} snapshot, so a survey is deterministic and strictly bounded to the selection.
 */
public final class SpawnSurvey {

    /** Largest drop the walk model takes without a ladder or water. */
    public static final int MAX_DROP = 3;

    public final SpawnGrid grid;
    public final boolean startOk;
    /** Standable cells the bot can walk to from the start (box indexes). */
    public final BitSet reachable;
    public final int[] safe;
    public final int[] darkReachable;
    public final int[] darkUnreachable;
    public final int[] unknown;
    public final Map<SpawnRules.Reason, Integer> unknownReasons;
    public final Map<SpawnRules.Reason, Integer> nonSpawnable;
    public final int notSurface;
    public final int standableCells;

    private SpawnSurvey(SpawnGrid grid, boolean startOk, BitSet reachable, int[] safe, int[] darkReachable,
                        int[] darkUnreachable, int[] unknown, Map<SpawnRules.Reason, Integer> unknownReasons,
                        Map<SpawnRules.Reason, Integer> nonSpawnable, int notSurface, int standableCells) {
        this.grid = grid;
        this.startOk = startOk;
        this.reachable = reachable;
        this.safe = safe;
        this.darkReachable = darkReachable;
        this.darkUnreachable = darkUnreachable;
        this.unknown = unknown;
        this.unknownReasons = unknownReasons;
        this.nonSpawnable = nonSpawnable;
        this.notSurface = notSurface;
        this.standableCells = standableCells;
    }

    public static SpawnSurvey run(SpawnGrid grid, int startX, int startY, int startZ) {
        return run(grid, startX, startY, startZ, null);
    }

    /**
     * @param unsettled box indexes whose light reading cannot be trusted (the light engine had not gone quiet); a cell
     *                  in it that would read as safe is reported unknown instead, never verified
     */
    public static SpawnSurvey run(SpawnGrid grid, int startX, int startY, int startZ, BitSet unsettled) {
        return run(grid, startX, startY, startZ, unsettled, null);
    }

    /**
     * @param reach box indexes the bot can reach, from the real movement set ({@code SpawnReach}); when null a plain
     *              walk model (flat steps, one-block climbs, drops up to {@link #MAX_DROP}) is used instead
     */
    public static SpawnSurvey run(SpawnGrid grid, int startX, int startY, int startZ, BitSet unsettled, BitSet reach) {
        SpawnBox box = grid.box;
        boolean startOk;
        BitSet reachable;
        if (reach != null) {
            startOk = grid.inBox(startX, startY, startZ)
                    ? grid.get(startX, startY, startZ).loaded()
                    : !reach.isEmpty();
            reachable = startOk ? reach : new BitSet();
        } else {
            startOk = grid.inBox(startX, startY, startZ) && grid.standable(startX, startY, startZ);
            reachable = startOk ? walk(grid, startX, startY, startZ) : new BitSet();
        }

        IntList safe = new IntList();
        IntList darkReach = new IntList();
        IntList darkUnreach = new IntList();
        IntList unknown = new IntList();
        Map<SpawnRules.Reason, Integer> unknownReasons = new EnumMap<>(SpawnRules.Reason.class);
        Map<SpawnRules.Reason, Integer> nonSpawnable = new EnumMap<>(SpawnRules.Reason.class);
        int notSurface = 0;
        int standable = 0;
        int n = (int) box.volume();
        for (int i = 0; i < n; i++) {
            int x = box.xAt(i);
            int y = box.yAt(i);
            int z = box.zAt(i);
            if (grid.standable(x, y, z)) {
                standable++;
            }
            SpawnRules.Verdict v = grid.classify(x, y, z);
            switch (v.kind()) {
                case NOT_A_SURFACE -> notSurface++;
                case NOT_SPAWNABLE -> nonSpawnable.merge(v.reason(), 1, Integer::sum);
                case UNKNOWN -> {
                    unknown.add(i);
                    unknownReasons.merge(v.reason(), 1, Integer::sum);
                }
                case SAFE_LIT -> {
                    if (unsettled != null && unsettled.get(i)) {
                        unknown.add(i);
                        unknownReasons.merge(SpawnRules.Reason.LIGHT_UNSETTLED, 1, Integer::sum);
                    } else {
                        safe.add(i);
                    }
                }
                case ELIGIBLE_DARK -> {
                    if (unsettled != null && unsettled.get(i)) {
                        unknown.add(i);
                        unknownReasons.merge(SpawnRules.Reason.LIGHT_UNSETTLED, 1, Integer::sum);
                    } else if (reachable.get(i)) {
                        darkReach.add(i);
                    } else {
                        darkUnreach.add(i);
                    }
                }
            }
        }
        return new SpawnSurvey(grid, startOk, reachable, safe.toArray(), darkReach.toArray(), darkUnreach.toArray(),
                unknown.toArray(), unknownReasons, nonSpawnable, notSurface, standable);
    }

    /** Flood fill over standable cells inside the box: flat steps, one-block climbs, drops up to {@link #MAX_DROP}. */
    private static BitSet walk(SpawnGrid grid, int sx, int sy, int sz) {
        SpawnBox box = grid.box;
        BitSet seen = new BitSet();
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        seen.set(box.index(sx, sy, sz));
        queue.add(new int[]{sx, sy, sz});
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        while (!queue.isEmpty()) {
            int[] c = queue.poll();
            for (int[] d : dirs) {
                int nx = c[0] + d[0];
                int nz = c[2] + d[1];
                int ny = nextStandY(grid, c[0], c[1], c[2], nx, nz);
                if (ny == Integer.MIN_VALUE) {
                    continue;
                }
                int ni = box.index(nx, ny, nz);
                if (ni < 0 || seen.get(ni)) {
                    continue;
                }
                seen.set(ni);
                queue.add(new int[]{nx, ny, nz});
            }
        }
        return seen;
    }

    /** The feet y a walker at (x,y,z) lands on when stepping into column (nx,nz), or MIN_VALUE when it cannot. */
    private static int nextStandY(SpawnGrid grid, int x, int y, int z, int nx, int nz) {
        if (grid.standable(nx, y, nz)) {
            return y;
        }
        // Climb one block: the target is a step up and there must be headroom above the walker to jump.
        if (grid.standable(nx, y + 1, nz) && grid.get(x, y + 2, z).passableBody()) {
            return y + 1;
        }
        // Walk off an edge: the column must be open from head height down to the landing.
        for (int drop = 1; drop <= MAX_DROP; drop++) {
            int ty = y - drop;
            boolean open = true;
            for (int yy = y + 1; yy >= ty && open; yy--) {
                open = grid.get(nx, yy, nz).passableBody();
            }
            if (!open) {
                return Integer.MIN_VALUE;
            }
            if (grid.standable(nx, ty, nz)) {
                return ty;
            }
        }
        return Integer.MIN_VALUE;
    }

    /** Connected groups (6-neighbour, in-box) of the given box indexes: the "pockets" a report names. */
    public List<Pocket> pockets(int[] indexes) {
        SpawnBox box = grid.box;
        BitSet members = new BitSet();
        for (int i : indexes) {
            members.set(i);
        }
        BitSet done = new BitSet();
        List<Pocket> out = new ArrayList<>();
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int start : indexes) {
            if (done.get(start)) {
                continue;
            }
            int count = 0;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            ArrayDeque<Integer> q = new ArrayDeque<>();
            q.add(start);
            done.set(start);
            while (!q.isEmpty()) {
                int i = q.poll();
                int x = box.xAt(i), y = box.yAt(i), z = box.zAt(i);
                count++;
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                maxZ = Math.max(maxZ, z);
                for (int[] d : dirs) {
                    int ni = box.index(x + d[0], y + d[1], z + d[2]);
                    if (ni >= 0 && members.get(ni) && !done.get(ni)) {
                        done.set(ni);
                        q.add(ni);
                    }
                }
            }
            out.add(new Pocket(count, SpawnBox.of(minX, minY, minZ, maxX, maxY, maxZ)));
        }
        out.sort((a, b) -> Integer.compare(b.cells(), a.cells()));
        return out;
    }

    public record Pocket(int cells, SpawnBox bounds) {
    }

    /** Minimal growable int array (the survey touches up to {@link SpawnBox#MAX_CELLS} cells). */
    private static final class IntList {
        private int[] a = new int[16];
        private int n;

        void add(int v) {
            if (n == a.length) {
                a = java.util.Arrays.copyOf(a, n * 2);
            }
            a[n++] = v;
        }

        int[] toArray() {
            return java.util.Arrays.copyOf(a, n);
        }
    }
}

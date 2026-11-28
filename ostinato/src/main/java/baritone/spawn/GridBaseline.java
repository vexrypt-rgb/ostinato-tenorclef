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

import java.util.BitSet;

/**
 * The comparison the planner is judged against: a fixed square grid of torches. For every pitch from wide to narrow
 * and every grid offset it puts a torch on each torch-capable cell whose x and z sit on the grid (one per floor level
 * of that column), and keeps the widest pitch whose best offset lights every target the planner lit. Same light model,
 * same candidates, same coverage requirement; the only difference is that the grid ignores where the dark cells are.
 * <p>
 * This is a model count, not a placed one.
 */
public final class GridBaseline {

    public static final int MAX_PITCH = 16;
    /** Work cap (cells visited) so a big selection skips the offset search instead of stalling the client. */
    private static final long WORK_CAP = 400_000_000L;

    /**
     * @param torches         torch count of the best fixed grid over every offset (it is tuned after seeing which cells
     *                        were dark, so it is the strongest grid there is), or {@code -1} when skipped
     * @param pitch           grid spacing of that grid, or {@code 0} when skipped
     * @param anchoredTorches torch count of the widest grid anchored at the selection's min corner (offset 0,0), the
     *                        grid a builder lays down without knowing where the dark cells are; {@code -1} when none works
     * @param anchoredPitch   grid spacing of that grid
     */
    public record Result(int torches, int pitch, int offsetX, int offsetZ, int anchoredTorches, int anchoredPitch,
                         boolean skipped, String note) {
    }

    private GridBaseline() {
    }

    /**
     * @param required the targets the planned torches light by the model; the grid must light all of them
     */
    public static Result evaluate(SpawnSurvey survey, int[] required) {
        if (required.length == 0) {
            return new Result(-1, 0, 0, 0, -1, 0, true, "no cell was lit and verified, so there is no coverage to compare");
        }
        SpawnGrid grid = survey.grid;
        SpawnBox box = grid.box;
        int[] cands = TorchPlanner.candidates(survey);
        long work = (long) box.volume() * MAX_PITCH * MAX_PITCH * 2;
        if (work > WORK_CAP) {
            return new Result(-1, 0, 0, 0, -1, 0, true, "selection too large for the offset search");
        }
        LightModel model = new LightModel(grid);
        int[] best = null;
        int[] anchored = null;
        for (int pitch = MAX_PITCH; pitch >= 1 && (best == null || anchored == null); pitch--) {
            for (int ox = 0; ox < pitch; ox++) {
                for (int oz = 0; oz < pitch; oz++) {
                    boolean isAnchor = ox == 0 && oz == 0;
                    if (best != null && best[1] != pitch && !(isAnchor && anchored == null)) {
                        continue;
                    }
                    int count = gridCovers(model, box, cands, required, pitch, ox, oz);
                    if (count < 0) {
                        continue;
                    }
                    if (best == null || (best[1] == pitch && count < best[0])) {
                        best = new int[]{count, pitch, ox, oz};
                    }
                    if (isAnchor && anchored == null) {
                        anchored = new int[]{count, pitch};
                    }
                }
            }
        }
        if (best == null) {
            return new Result(-1, 0, 0, 0, -1, 0, true, "no fixed grid lights the same cells");
        }
        return new Result(best[0], best[1], best[2], best[3], anchored == null ? -1 : anchored[0],
                anchored == null ? 0 : anchored[1], false, "");
    }

    /** Torch count when the grid (pitch, ox, oz) lights every required cell, else -1. */
    private static int gridCovers(LightModel model, SpawnBox box, int[] cands, int[] required, int pitch, int ox, int oz) {
        int[] torches = new int[cands.length];
        int n = 0;
        for (int c : cands) {
            if (Math.floorMod(box.xAt(c) - ox, pitch) == 0 && Math.floorMod(box.zAt(c) - oz, pitch) == 0) {
                torches[n++] = c;
            }
        }
        if (n == 0) {
            return -1;
        }
        BitSet lit = new BitSet();
        for (int i : model.spread(torches, n)) {
            lit.set(i);
        }
        for (int t : required) {
            if (!lit.get(t)) {
                return -1;
            }
        }
        return n;
    }
}

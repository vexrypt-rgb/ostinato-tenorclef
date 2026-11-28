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
import java.util.Arrays;

/**
 * Block-light spread used only to CHOOSE torch cells. A torch is 14 and light loses {@code max(1, opacity)} entering
 * a cell, so it reaches {@link SpawnRules#REACH} steps through open air. The model stays inside the selection and
 * ignores shape occlusion, so it can disagree with the world; that is why the process re-reads the real client light
 * after the light engine settles and never treats a modelled cell as verified.
 */
public final class LightModel {

    private final SpawnGrid grid;
    private final SpawnBox box;
    private final int[] best;
    private final int[] stamp;
    private int generation;
    private final ArrayDeque<Integer>[] buckets;

    @SuppressWarnings("unchecked")
    public LightModel(SpawnGrid grid) {
        this.grid = grid;
        this.box = grid.box;
        int n = (int) box.volume();
        this.best = new int[n];
        this.stamp = new int[n];
        this.buckets = new ArrayDeque[SpawnRules.TORCH_LIGHT + 1];
        for (int i = 0; i < buckets.length; i++) {
            buckets[i] = new ArrayDeque<>();
        }
    }

    /**
     * Spreads torch light from the given box indexes.
     *
     * @return box indexes whose modelled light is at least 1 (sources included), in no particular order
     */
    public int[] spread(int[] sources, int sourceCount) {
        generation++;
        int[] lit = new int[Math.max(16, sourceCount * 8)];
        int litCount = 0;
        for (int s = 0; s < sourceCount; s++) {
            int i = sources[s];
            if (stamp[i] != generation) {
                stamp[i] = generation;
                best[i] = SpawnRules.TORCH_LIGHT;
                buckets[SpawnRules.TORCH_LIGHT].add(i);
                lit = push(lit, litCount++, i);
            }
        }
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int level = SpawnRules.TORCH_LIGHT; level >= 2; level--) {
            ArrayDeque<Integer> bucket = buckets[level];
            while (!bucket.isEmpty()) {
                int i = bucket.poll();
                if (best[i] != level) {
                    continue;
                }
                int x = box.xAt(i), y = box.yAt(i), z = box.zAt(i);
                for (int[] d : dirs) {
                    int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                    int ni = box.index(nx, ny, nz);
                    if (ni < 0) {
                        continue;
                    }
                    SpawnCell c = grid.get(nx, ny, nz);
                    if (!c.transmitsLight()) {
                        continue;
                    }
                    int nl = level - Math.max(1, c.opacity());
                    if (nl < 1) {
                        continue;
                    }
                    if (stamp[ni] != generation) {
                        stamp[ni] = generation;
                        best[ni] = nl;
                        lit = push(lit, litCount++, ni);
                        buckets[nl].add(ni);
                    } else if (nl > best[ni]) {
                        best[ni] = nl;
                        buckets[nl].add(ni);
                    }
                }
            }
        }
        return Arrays.copyOf(lit, litCount);
    }

    private static int[] push(int[] a, int n, int v) {
        if (n == a.length) {
            a = Arrays.copyOf(a, n * 2);
        }
        a[n] = v;
        return a;
    }
}

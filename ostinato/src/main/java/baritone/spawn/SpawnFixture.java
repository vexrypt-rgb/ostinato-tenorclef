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
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The acceptance layout shared by the unit tests and the live Fabric fixture: a bounded room joined by a doorway
 * and a tunnel to a cave chamber, with eligible dark floors, surfaces vanilla never spawns on (a bottom-slab patch
 * and a glass patch), a light-blocking wall, a stepped terrace, a drop pit and one sealed inaccessible pocket.
 * <pre>
 *   local x 0..15   room            z 0..9   floor y=0, air y=1..4, roof y=5
 *   x = 8           light wall      z 0..6   (opaque, full height; the gap z 7..9 is the doorway)
 *   x 2..4, z 2..4  bottom slabs on the floor (not a valid spawn floor)
 *   x 6..7, z 2..3  glass floor (not a valid spawn floor)
 *   x 16..20        tunnel          z 4..5
 *   x 21..31        cave chamber    z 0..12  terrace floor y=1 for x 26..31, z 0..5; pit floor y=-1 for x 21..23, z 8..12
 *   x 22..24, z 15..17, y 1..2      sealed pocket (walled in by player-built bricks: protected, never dug)
 * </pre>
 * The surveyed selection is {@link #box()}; the stone margin around it is part of the fixture.
 */
public final class SpawnFixture {

    public enum Kind {
        AIR, STONE, SLAB_BOTTOM, GLASS, WATER, LADDER, BRICKS
    }

    public static final int MIN_X = 0, MAX_X = 31, MIN_Z = 0, MAX_Z = 18, MIN_Y = 0, MAX_Y = 4;
    /** Where the player stands when the command runs. */
    public static final int START_X = 2, START_Y = 1, START_Z = 6;

    private SpawnFixture() {
    }

    public static SpawnBox box() {
        return new SpawnBox(MIN_X, MIN_Y, MIN_Z, MAX_X, MAX_Y, MAX_Z);
    }

    /** The pocket's eligible dark cells (feet cells), all unreachable by construction. */
    public static SpawnBox pocket() {
        return new SpawnBox(22, 1, 15, 24, 2, 17);
    }

    public static Kind kind(int x, int y, int z) {
        // Floor patches first: they sit on the y=0 floor / y=1 layer inside the room.
        if (inRoom(x, z)) {
            if (y == 0) {
                return x >= 6 && x <= 7 && z >= 2 && z <= 3 ? Kind.GLASS : Kind.STONE;
            }
            if (y == 1 && x >= 2 && x <= 4 && z >= 2 && z <= 4) {
                return Kind.SLAB_BOTTOM;
            }
            if (y >= 1 && y <= 4) {
                return x == 8 && z <= 6 ? Kind.STONE : Kind.AIR;
            }
            return Kind.STONE;
        }
        if (x >= 16 && x <= 20 && z >= 4 && z <= 5) {
            return y >= 1 && y <= 3 ? Kind.AIR : Kind.STONE;
        }
        if (x >= 21 && x <= 31 && z >= 0 && z <= 12) {
            boolean pit = x <= 23 && z >= 8;
            boolean terrace = x >= 26 && z <= 5;
            int floor = pit ? -1 : terrace ? 1 : 0;
            if (y <= floor) {
                return Kind.STONE;
            }
            return y <= 4 ? Kind.AIR : Kind.STONE;
        }
        if (x >= 22 && x <= 24 && z >= 15 && z <= 17 && y >= 1 && y <= 2) {
            return Kind.AIR;
        }
        // The pocket is walled in by player-built bricks on every side: protected, so digging must never open it.
        if (x >= 21 && x <= 25 && z >= 14 && z <= 18 && y >= 0 && y <= 3) {
            return Kind.BRICKS;
        }
        return Kind.STONE;
    }

    private static boolean inRoom(int x, int z) {
        return x >= 0 && x <= 15 && z >= 0 && z <= 9;
    }

    /** A {@link SpawnProbe} over the fixture whose block light comes from torches at the given cells. */
    public static SpawnProbe probe(Set<Long> torches) {
        Map<Long, Integer> light = floodLight(torches);
        return (x, y, z) -> cell(x, y, z, light, torches);
    }

    /** Independent reference light: a plain relaxation over the whole fixture (not box-limited), unlike {@link LightModel}. */
    public static Map<Long, Integer> floodLight(Set<Long> torches) {
        Map<Long, Integer> light = new HashMap<>();
        ArrayDeque<long[]> queue = new ArrayDeque<>();
        for (long t : torches) {
            light.put(t, SpawnRules.TORCH_LIGHT);
            queue.add(new long[]{t, SpawnRules.TORCH_LIGHT});
        }
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!queue.isEmpty()) {
            long[] cur = queue.poll();
            int cx = x(cur[0]), cy = y(cur[0]), cz = z(cur[0]);
            if (light.get(cur[0]) != (int) cur[1]) {
                continue;
            }
            for (int[] d : dirs) {
                int nx = cx + d[0], ny = cy + d[1], nz = cz + d[2];
                int op = opacity(kind(nx, ny, nz));
                if (op >= 15) {
                    continue;
                }
                int nl = (int) cur[1] - Math.max(1, op);
                long k = key(nx, ny, nz);
                if (nl >= 1 && nl > light.getOrDefault(k, 0)) {
                    light.put(k, nl);
                    queue.add(new long[]{k, nl});
                }
            }
        }
        return light;
    }

    private static int opacity(Kind k) {
        return k == Kind.STONE || k == Kind.BRICKS ? 15 : 0;
    }

    private static SpawnCell cell(int x, int y, int z, Map<Long, Integer> light, Set<Long> torches) {
        Kind k = kind(x, y, z);
        int bl = light.getOrDefault(key(x, y, z), 0);
        boolean torch = torches.contains(key(x, y, z));
        switch (k) {
            case STONE:
            case BRICKS:
                return new SpawnCell(true, bl, 0, 15, 0, false, true, false, false, true, false, false);
            case GLASS:
                return new SpawnCell(true, bl, 0, 0, 0, false, false, false, false, true, false, false);
            case SLAB_BOTTOM:
                return new SpawnCell(true, bl, 0, 0, 0, true, false, false, false, true, false, false);
            case WATER:
                return new SpawnCell(true, bl, 0, 1, 0, false, false, false, false, false, false, false);
            case LADDER:
                return new SpawnCell(true, bl, 0, 0, 0, false, false, false, true, false, false, false);
            default:
                Kind below = kind(x, y - 1, z);
                boolean torchSlot = below == Kind.STONE || below == Kind.GLASS;
                return new SpawnCell(true, bl, 0, 0, torch ? 14 : 0, true, false, true, true, false,
                        torchSlot && !torch, torch);
        }
    }

    public static long key(int x, int y, int z) {
        return ((long) (x + 4096) << 40) | ((long) (y + 4096) << 20) | (z + 4096);
    }

    public static int x(long k) {
        return (int) (k >> 40) - 4096;
    }

    public static int y(long k) {
        return (int) ((k >> 20) & 0xFFFFF) - 4096;
    }

    public static int z(long k) {
        return (int) (k & 0xFFFFF) - 4096;
    }
}

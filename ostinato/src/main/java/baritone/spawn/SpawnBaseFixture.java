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
 * Wave 2 acceptance layout: a multi-room base + open-sky courtyard + connected cave with non-spawnable surfaces
 * (bottom slabs, glass), light-blocking walls and pillars, a raised cave terrace, and 1 brick-walled sealed
 * inaccessible pocket.
 * <pre>
 *   Selection: x 0..43, y 0..4, z 0..24  (44 x 5 x 25 = 5,500 cells)
 *   - West Multi-Room Base (x 0..17, z 0..19, roof y=5, brick outer walls):
 *       Room 1 NW (x 1..8, z 1..9), bottom-slab patch (x 2..4, z 2..4, y=1)
 *       Room 2 SW (x 1..8, z 11..18), separated from Room 1 by brick wall z=10 (doorway x 4..5)
 *       Room 3 NE (x 10..16, z 1..9), glass floor patch (x 12..14, z 3..5, y=0), wall x=9 (doorways z 7..8, z 13..14)
 *       Room 4 SE (x 10..16, z 11..18), doorway at x=17, z 12..14 into courtyard
 *   - Sealed Inaccessible Pocket (x 1..3, z 21..23, y 1..2), completely walled by BRICKS (x 0..4, z 20..24, y 0..3)
 *   - Central Courtyard (x 18..31, z 1..23, open sky, brick perimeter walls, doorway x=32, z 15..17 into cave):
 *       Bottom-slab walkway (x 19..21, z 12..14, y=1)
 *       Light-blocking brick fountain pillar (x 23..24, z 10..11, y 1..4)
 *       Light-blocking brick garden wall (x=27, z 4..10, y 1..3)
 *   - East Connected Cave (x 33..42, z 1..23, stone floor y=0, roof y=5):
 *       Stone light pillars (x 37..38, z 8..9) and (x 35..36, z 18..19)
 *       Raised terrace (x 39..42, z 2..6, floor y=1)
 * </pre>
 */
public final class SpawnBaseFixture {

    public enum Kind {
        AIR, STONE, BRICKS, SLAB_BOTTOM, GLASS
    }

    public static final int MIN_X = 0, MAX_X = 43;
    public static final int MIN_Y = 0, MAX_Y = 4;
    public static final int MIN_Z = 0, MAX_Z = 24;

    public static final int BOT_A_X = 12, BOT_A_Y = 1, BOT_A_Z = 14;
    public static final int BOT_B_X = 28, BOT_B_Y = 1, BOT_B_Z = 16;

    private SpawnBaseFixture() {
    }

    public static SpawnBox box() {
        return new SpawnBox(MIN_X, MIN_Y, MIN_Z, MAX_X, MAX_Y, MAX_Z);
    }

    /** The brick-walled sealed pocket's interior feet cells (3x3 = 9 cells at y=1), unreachable by construction. */
    public static SpawnBox pocket() {
        return new SpawnBox(1, 1, 21, 3, 2, 23);
    }

    public static Kind kind(int x, int y, int z) {
        // Below selection floor is solid stone everywhere.
        if (y < 0) {
            return Kind.STONE;
        }
        // Outside horizontal selection: solid stone surround below y=5 so light doesn't leak around walls.
        if (x < MIN_X || x > MAX_X || z < MIN_Z || z > MAX_Z) {
            return y <= 4 ? Kind.STONE : Kind.AIR;
        }
        // 1. Sealed inaccessible pocket (SW corner, z 20..24, x 0..4), walled on every side by protected BRICKS.
        if (x >= 0 && x <= 4 && z >= 20 && z <= 24) {
            if (x >= 1 && x <= 3 && z >= 21 && z <= 23 && y >= 1 && y <= 2) {
                return Kind.AIR;
            }
            return y <= 5 ? Kind.BRICKS : Kind.AIR;
        }
        // Solid stone filler between pocket and courtyard south of house (x 5..17, z 20..24).
        if (x >= 5 && x <= 17 && z >= 20 && z <= 24) {
            return y <= 5 ? Kind.STONE : Kind.AIR;
        }

        // 2. West Multi-Room House (x 0..17, z 0..19)
        if (x >= 0 && x <= 17 && z >= 0 && z <= 19) {
            if (y == 0) {
                // Glass floor patch in Room 3 (non-spawnable).
                if (x >= 12 && x <= 14 && z >= 3 && z <= 5) {
                    return Kind.GLASS;
                }
                return Kind.STONE;
            }
            if (y == 5) {
                return Kind.BRICKS; // roof
            }
            if (y > 5) {
                return Kind.AIR;
            }
            // Outer walls of the house (brick, protected).
            boolean outer = x == 0 || z == 0 || z == 19 || x == 17;
            if (outer) {
                // Doorway into courtyard at x=17, z=12..14, y=1..3.
                if (x == 17 && z >= 12 && z <= 14 && y >= 1 && y <= 3) {
                    return Kind.AIR;
                }
                return Kind.BRICKS;
            }
            // Interior partition wall at x=9 (doorways at z=7..8 and z=13..14, y=1..3).
            if (x == 9) {
                if (((z >= 7 && z <= 8) || (z >= 13 && z <= 14)) && y >= 1 && y <= 3) {
                    return Kind.AIR;
                }
                return Kind.BRICKS;
            }
            // Interior partition wall at z=10 (doorways at x=4..5 and x=13..14, y=1..3).
            if (z == 10) {
                if (((x >= 4 && x <= 5) || (x >= 13 && x <= 14)) && y >= 1 && y <= 3) {
                    return Kind.AIR;
                }
                return Kind.BRICKS;
            }
            // Bottom-slab patch in Room 1 (x 2..4, z 2..4, y=1, non-spawnable).
            if (y == 1 && x >= 2 && x <= 4 && z >= 2 && z <= 4) {
                return Kind.SLAB_BOTTOM;
            }
            // Storage nook divider baffle in Room 3 (x=13, z 1..5, y=1..4): light obstruction creating a shadow nook.
            if (x == 13 && z >= 1 && z <= 5 && y >= 1 && y <= 4) {
                return Kind.BRICKS;
            }
            return Kind.AIR;
        }

        // 3. Central Open-Sky Courtyard (x 18..32, z 0..24)
        if (x >= 18 && x <= 32 && z >= 0 && z <= 24) {
            if (y == 0) {
                return Kind.STONE;
            }
            if (y > 4) {
                return Kind.AIR; // open sky!
            }
            // Perimeter walls at z=0, z=24, and x=32 (cave tunnel doorway at x=32, z=15..17, y=1..3).
            if (z == 0 || z == 24) {
                return Kind.BRICKS;
            }
            if (x == 32) {
                if (z >= 15 && z <= 17 && y >= 1 && y <= 3) {
                    return Kind.AIR;
                }
                return Kind.BRICKS;
            }
            // Bottom-slab courtyard walkway (x 19..21, z 12..14, y=1, non-spawnable).
            if (y == 1 && x >= 19 && x <= 21 && z >= 12 && z <= 14) {
                return Kind.SLAB_BOTTOM;
            }
            // Light-blocking fountain pillar (x 23..24, z 10..11, y=1..4).
            if (x >= 23 && x <= 24 && z >= 10 && z <= 11 && y >= 1 && y <= 4) {
                return Kind.BRICKS;
            }
            // Light-blocking garden walls (x=27, z 4..10 and x=21, z 1..7, y=1..4).
            if ((x == 27 && z >= 4 && z <= 10 || x == 21 && z >= 1 && z <= 7) && y >= 1 && y <= 4) {
                return Kind.BRICKS;
            }
            return Kind.AIR;
        }

        // 4. East Connected Cave (x 33..43, z 0..24)
        if (x >= 33 && x <= 43 && z >= 0 && z <= 24) {
            if (y == 0) {
                return Kind.STONE;
            }
            if (y == 5) {
                return Kind.STONE; // cave roof
            }
            if (y > 5) {
                return Kind.AIR;
            }
            if (x == 43 || z == 0 || z == 24) {
                return Kind.STONE;
            }
            // Cave pillars & winding spur wall (light obstructions).
            if (x >= 37 && x <= 38 && z >= 8 && z <= 15 && y >= 1 && y <= 4) {
                return Kind.STONE;
            }
            if (x >= 35 && x <= 36 && z >= 18 && z <= 19 && y >= 1 && y <= 4) {
                return Kind.STONE;
            }
            // Raised cave terrace (x 39..42, z 2..6, floor y=1).
            if (x >= 39 && x <= 42 && z >= 2 && z <= 6 && y == 1) {
                return Kind.STONE;
            }
            return Kind.AIR;
        }

        return Kind.STONE;
    }

    /** Independent whole-world light relaxation (not box-limited) + SpawnProbe for unit tests. */
    public static SpawnProbe probe(Set<Long> torches) {
        Map<Long, Integer> light = floodLight(torches);
        return (x, y, z) -> cell(x, y, z, light, torches);
    }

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
            int cx = SpawnFixture.x(cur[0]), cy = SpawnFixture.y(cur[0]), cz = SpawnFixture.z(cur[0]);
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
                long k = SpawnFixture.key(nx, ny, nz);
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
        int bl = light.getOrDefault(SpawnFixture.key(x, y, z), 0);
        boolean torch = torches.contains(SpawnFixture.key(x, y, z));
        switch (k) {
            case STONE:
            case BRICKS:
                return new SpawnCell(true, bl, 0, 15, 0, false, true, false, false, true, false, false);
            case GLASS:
                return new SpawnCell(true, bl, 0, 0, 0, false, false, false, false, true, false, false);
            case SLAB_BOTTOM:
                return new SpawnCell(true, bl, 0, 0, 0, true, false, false, false, true, false, false);
            default:
                Kind below = kind(x, y - 1, z);
                boolean torchSlot = below == Kind.STONE || below == Kind.BRICKS || below == Kind.GLASS;
                return new SpawnCell(true, bl, 0, 0, torch ? 14 : 0, true, false, true, true, false,
                        torchSlot && !torch, torch);
        }
    }
}

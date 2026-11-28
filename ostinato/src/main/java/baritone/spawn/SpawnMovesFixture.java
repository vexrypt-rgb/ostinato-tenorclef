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

/**
 * Live-only layout whose dark floor can be reached ONLY by climbing a ladder or swimming, so a walk-only reachability
 * model would call it unreachable. There is no sealed pocket: a correct run ends with nothing left to report.
 * <pre>
 *   x 0..7, z 0..9   room A      y 1..3 (floor y=0, ceiling y=4); the player starts at (2,1,5)
 *   x 1, z 0         ladder      y 1..5, climbs through the ceiling onto the ledge
 *   x 1..6, z 0..1   ledge       y 5..6 air, floor y=4 stone (reachable only by the ladder)
 *   x 6, z 5         shaft A     water y -3..0 (a pool in the room floor)
 *   x 6..14, z 5     tunnel      water y -3..-2
 *   x 14, z 5        shaft B     water y -3..0 (a pool in chamber B's floor)
 *   x 13..18, z 3..7 chamber B   y 1..3, floor y=0 (reachable only by swimming through the tunnel)
 * </pre>
 * Every water cell sits under stone or the lone air cell above a pool, so nothing flows.
 */
public final class SpawnMovesFixture {

    public static final int MIN_X = 0, MAX_X = 19, MIN_Z = 0, MAX_Z = 9, MIN_Y = -3, MAX_Y = 6;
    public static final int START_X = 2, START_Y = 1, START_Z = 5;

    private SpawnMovesFixture() {
    }

    public static SpawnBox box() {
        return new SpawnBox(MIN_X, MIN_Y, MIN_Z, MAX_X, MAX_Y, MAX_Z);
    }

    public static SpawnFixture.Kind kind(int x, int y, int z) {
        if (x == 1 && z == 0 && y >= 1 && y <= 5) {
            return SpawnFixture.Kind.LADDER;
        }
        if (x >= 1 && x <= 6 && z >= 0 && z <= 1 && y >= 5 && y <= 6) {
            return SpawnFixture.Kind.AIR;
        }
        if ((x == 6 || x == 14) && z == 5 && y >= -3 && y <= 0) {
            return SpawnFixture.Kind.WATER;
        }
        if (x >= 6 && x <= 14 && z == 5 && y >= -3 && y <= -2) {
            return SpawnFixture.Kind.WATER;
        }
        if (x >= 0 && x <= 7 && z >= 0 && z <= 9 && y >= 1 && y <= 3) {
            return SpawnFixture.Kind.AIR;
        }
        if (x >= 13 && x <= 18 && z >= 3 && z <= 7 && y >= 1 && y <= 3) {
            return SpawnFixture.Kind.AIR;
        }
        return SpawnFixture.Kind.STONE;
    }
}

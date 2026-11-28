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
 * Live-only layout for the dig rules. Dark floor sits behind natural stone (must be dug into) and behind player-built
 * bricks (must NOT be dug into, so it stays unresolved).
 * <pre>
 *   x 0..6, z 0..9      room A       y 1..3, floor y=0; the player starts at (2,1,5)
 *   x 7..8, z 1..3      natural stone wall (2 thick) between the room and pocket N
 *   x 9..11, z 1..3     pocket N     y 1..2, natural stone all round: reachable by digging
 *   x 8..12, z 5..9     bricks shell y 0..3 around pocket P (a player-built wall: protected)
 *   x 9..11, z 6..8     pocket P     y 1..2, bricks all round: unreachable without breaking protected blocks
 * </pre>
 */
public final class SpawnDigFixture {

    public static final int MIN_X = 0, MAX_X = 13, MIN_Z = 0, MAX_Z = 10, MIN_Y = 0, MAX_Y = 4;
    public static final int START_X = 2, START_Y = 1, START_Z = 5;

    private SpawnDigFixture() {
    }

    public static SpawnBox box() {
        return new SpawnBox(MIN_X, MIN_Y, MIN_Z, MAX_X, MAX_Y, MAX_Z);
    }

    /** Pocket P's feet cells: they must stay dark and be listed unresolved. */
    public static SpawnBox protectedPocket() {
        return new SpawnBox(9, 1, 6, 11, 1, 8);
    }

    public static SpawnFixture.Kind kind(int x, int y, int z) {
        if (x >= 0 && x <= 6 && z >= 0 && z <= 9 && y >= 1 && y <= 3) {
            return SpawnFixture.Kind.AIR;
        }
        if (x >= 9 && x <= 11 && z >= 1 && z <= 3 && y >= 1 && y <= 2) {
            return SpawnFixture.Kind.AIR;
        }
        if (x >= 9 && x <= 11 && z >= 6 && z <= 8 && y >= 1 && y <= 2) {
            return SpawnFixture.Kind.AIR;
        }
        if (x >= 8 && x <= 12 && z >= 5 && z <= 9 && y >= 0 && y <= 3) {
            return SpawnFixture.Kind.BRICKS;
        }
        return SpawnFixture.Kind.STONE;
    }
}

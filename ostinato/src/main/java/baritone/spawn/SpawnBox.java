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
 * The selection the whole feature is bounded by (inclusive corners). Every surveyed cell, every torch and every
 * light-model step stays inside it; the only reads outside are the one-cell floor and head layers a feet cell needs.
 */
public record SpawnBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    /** Hard cap on feet cells so a stray huge selection cannot stall the client thread. */
    public static final long MAX_CELLS = 120_000L;

    public SpawnBox {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("inverted box");
        }
    }

    public static SpawnBox of(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new SpawnBox(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    public int sizeX() {
        return maxX - minX + 1;
    }

    public int sizeY() {
        return maxY - minY + 1;
    }

    public int sizeZ() {
        return maxZ - minZ + 1;
    }

    public long volume() {
        return (long) sizeX() * sizeY() * sizeZ();
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    /** Row-major index of an in-box cell, {@code -1} outside. */
    public int index(int x, int y, int z) {
        if (!contains(x, y, z)) {
            return -1;
        }
        return ((y - minY) * sizeZ() + (z - minZ)) * sizeX() + (x - minX);
    }

    public int xAt(int index) {
        return minX + index % sizeX();
    }

    public int zAt(int index) {
        return minZ + (index / sizeX()) % sizeZ();
    }

    public int yAt(int index) {
        return minY + index / (sizeX() * sizeZ());
    }

    public String describe() {
        return "(" + minX + "," + minY + "," + minZ + ")..(" + maxX + "," + maxY + "," + maxZ + ")";
    }
}

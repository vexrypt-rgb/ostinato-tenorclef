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

package baritone.utils.compat;

/**
 * Ostinato: vanilla's Mth.sin and Mth.cos, bit for bit, for code that must match the game without calling it
 * (the movement simulator, the physics engine). 26.3 copy: the table index is truncated.
 */
public final class SineTable {
    private SineTable() {}

    private static final double K = 10430.378350470453;
    private static final float[] SIN = new float[65536];

    static {
        for (int i = 0; i < SIN.length; i++) SIN[i] = (float) StrictMath.sin(i / K);
    }

    public static float sin(double r) {
        return SIN[(int) ((long) (r * K) & 0xFFFFL)];
    }

    public static float cos(double r) {
        return SIN[(int) ((long) (r * K + 16384.0) & 0xFFFFL)];
    }
}

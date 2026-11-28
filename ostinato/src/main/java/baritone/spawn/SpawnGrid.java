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
 * A one-shot snapshot of the selection plus its floor and head layers. This is the ONLY place the probe is read, so
 * "scanning stays inside the selection" is a property of this class: reads happen for {@code box} widened by exactly
 * one layer below and one above, nothing else, and every later step works from the snapshot.
 */
public final class SpawnGrid {

    public final SpawnBox box;
    /** The box widened by one vertical layer each way: the floor under the lowest row and the head over the highest. */
    public final SpawnBox ext;
    private final SpawnCell[] cells;
    public final int reads;

    private SpawnGrid(SpawnBox box, SpawnBox ext, SpawnCell[] cells) {
        this.box = box;
        this.ext = ext;
        this.cells = cells;
        this.reads = cells.length;
    }

    public static SpawnGrid capture(SpawnBox box, SpawnProbe probe) {
        if (box.volume() > SpawnBox.MAX_CELLS) {
            throw new IllegalArgumentException("selection has " + box.volume() + " cells, cap is " + SpawnBox.MAX_CELLS);
        }
        SpawnBox ext = new SpawnBox(box.minX(), box.minY() - 1, box.minZ(), box.maxX(), box.maxY() + 1, box.maxZ());
        SpawnCell[] cells = new SpawnCell[(int) ext.volume()];
        for (int i = 0; i < cells.length; i++) {
            SpawnCell c = probe.get(ext.xAt(i), ext.yAt(i), ext.zAt(i));
            cells[i] = c == null ? SpawnCell.UNLOADED : c;
        }
        return new SpawnGrid(box, ext, cells);
    }

    /** The snapshot cell, or {@link SpawnCell#UNLOADED} outside the widened box. */
    public SpawnCell get(int x, int y, int z) {
        int i = ext.index(x, y, z);
        return i < 0 ? SpawnCell.UNLOADED : cells[i];
    }

    public boolean inBox(int x, int y, int z) {
        return box.contains(x, y, z);
    }

    public SpawnRules.Verdict classify(int x, int y, int z) {
        return SpawnRules.classify(get(x, y - 1, z), get(x, y, z), get(x, y + 1, z));
    }

    public boolean standable(int x, int y, int z) {
        return SpawnRules.standable(get(x, y - 1, z), get(x, y, z), get(x, y + 1, z));
    }
}

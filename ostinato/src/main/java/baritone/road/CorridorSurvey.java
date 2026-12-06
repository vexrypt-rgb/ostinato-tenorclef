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

package baritone.road;

import baritone.road.RoadProbe.CellKind;
import baritone.road.RoadProbe.SurfaceKind;

/**
 * Bounded 3D terrain survey for a road corridor or multi-waypoint road network.
 * Strictly probes only columns inside {@code [minX..maxX] x [minZ..maxZ]} and vertical slice
 * {@code [minY..maxY]} where {@code minY = spec.minSurveyDeckY() - 1} and
 * {@code maxY = spec.maxSurveyDeckY() + spec.headroom() + 1}.
 * <p>
 * Preserves all Phase 7.1 single-elevation {@code deckY} fast queries while providing O(1) 3D cell/surface
 * queries for Wave 2 graded stair/slab planning and 3D builder access planning.
 */
public final class CorridorSurvey {

    public static final int FLAG_PROTECTED = 1 << 0;
    public static final int FLAG_UNLOADED = 1 << 1;
    public static final int FLAG_CLEARANCE_BLOCKED = 1 << 2;
    public static final int FLAG_DECK_IMPASSABLE = 1 << 3;
    public static final int FLAG_SOLID_DECK = 1 << 4;
    public static final int FLAG_DECK_NEEDS_CLEAR = 1 << 5;
    public static final int FLAG_STREAM = 1 << 6;
    public static final int FLAG_SOLID_BELOW = 1 << 7;

    private static final CellKind[] CELL_KINDS = CellKind.values();
    private static final SurfaceKind[] SURFACE_KINDS = SurfaceKind.values();

    public final int minX, maxX, minZ, maxZ;
    public final int minY, maxY;
    public final int minDeckY, maxDeckY;
    public final int sizeX, sizeY, sizeZ;
    public final int deckY, headroom;
    public final int surveyedColumns;
    public final int surveyedBlocks;
    public final int protectedColumns;
    public final int streamColumns;
    public final int unloadedColumns;
    public final long surveyTimeNanos;

    // 3D flat arrays indexed by ((x - minX) * sizeZ + (z - minZ)) * sizeY + (y - minY)
    private final byte[] cells3d;
    private final byte[] surfaces3d;

    // Phase 7.1 single-deckY compatibility caches (indexed by (x - minX) * sizeZ + (z - minZ))
    private final int[] flags;
    private final byte[] placedCost;
    private final byte[] clearCost;
    /** Bitmask of clearable Y offsets relative to {@code deckY}: bit 0 = deckY, bit 1 = deckY+1, ... */
    private final byte[] clearMask;
    private final boolean[] protectedColMask;
    private final boolean[] unloadedColMask;

    private CorridorSurvey(
            int minX, int maxX, int minY, int maxY, int minZ, int maxZ,
            int minDeckY, int maxDeckY, int deckY, int headroom,
            int surveyedColumns, int surveyedBlocks,
            int protectedColumns, int streamColumns, int unloadedColumns,
            long surveyTimeNanos,
            byte[] cells3d, byte[] surfaces3d,
            int[] flags, byte[] placedCost, byte[] clearCost, byte[] clearMask,
            boolean[] protectedColMask, boolean[] unloadedColMask) {
        this.minX = minX;
        this.maxX = maxX;
        this.minY = minY;
        this.maxY = maxY;
        this.minZ = minZ;
        this.maxZ = maxZ;
        this.minDeckY = minDeckY;
        this.maxDeckY = maxDeckY;
        this.sizeX = maxX - minX + 1;
        this.sizeY = maxY - minY + 1;
        this.sizeZ = maxZ - minZ + 1;
        this.deckY = deckY;
        this.headroom = headroom;
        this.surveyedColumns = surveyedColumns;
        this.surveyedBlocks = surveyedBlocks;
        this.protectedColumns = protectedColumns;
        this.streamColumns = streamColumns;
        this.unloadedColumns = unloadedColumns;
        this.surveyTimeNanos = surveyTimeNanos;
        this.cells3d = cells3d;
        this.surfaces3d = surfaces3d;
        this.flags = flags;
        this.placedCost = placedCost;
        this.clearCost = clearCost;
        this.clearMask = clearMask;
        this.protectedColMask = protectedColMask;
        this.unloadedColMask = unloadedColMask;
    }

    public static CorridorSurvey survey(RoadSpec spec, RoadProbe probe) {
        long t0 = System.nanoTime();
        int minX = spec.minCorridorX();
        int maxX = spec.maxCorridorX();
        int minZ = spec.minCorridorZ();
        int maxZ = spec.maxCorridorZ();
        int deckY = spec.deckY();
        int headroom = spec.headroom();
        int minDeckY = spec.minSurveyDeckY();
        int maxDeckY = spec.maxSurveyDeckY();
        int minY = minDeckY - 1;
        int maxY = maxDeckY + headroom + (spec.allowSlopes() ? 1 : 0);

        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        int totalCols = sizeX * sizeZ;

        byte[] cells3d = new byte[totalCols * sizeY];
        byte[] surfaces3d = new byte[totalCols * sizeY];

        int[] flags = new int[totalCols];
        byte[] placedCost = new byte[totalCols];
        byte[] clearCost = new byte[totalCols];
        byte[] clearMask = new byte[totalCols];
        boolean[] protectedColMask = new boolean[totalCols];
        boolean[] unloadedColMask = new boolean[totalCols];

        int blocks = 0;
        int protCount = 0;
        int streamCount = 0;
        int unloadedCount = 0;

        for (int x = minX; x <= maxX; x++) {
            int ox = x - minX;
            for (int z = minZ; z <= maxZ; z++) {
                int idx = ox * sizeZ + (z - minZ);
                int base3d = idx * sizeY;

                boolean prot = spec.isProtectedColumn(x, z, minY, maxY);
                protectedColMask[idx] = prot;
                if (prot) {
                    protCount++;
                }

                boolean colUnloaded = false;
                boolean colStream = false;
                for (int y = minY; y <= maxY; y++) {
                    CellKind ck = probe.get(x, y, z);
                    blocks++;
                    int off = base3d + (y - minY);
                    cells3d[off] = (byte) ck.ordinal();
                    if (ck == CellKind.SOLID_NON_FULL_CLEARABLE) {
                        surfaces3d[off] = (byte) probe.surfaceAt(x, y, z).ordinal();
                    } else {
                        surfaces3d[off] = (byte) SurfaceKind.fromCellKind(ck).ordinal();
                    }
                    if (ck == CellKind.UNKNOWN) {
                        colUnloaded = true;
                    } else if (ck == CellKind.FLUID && y >= minDeckY - 1 && y <= maxDeckY) {
                        colStream = true;
                    }
                }
                unloadedColMask[idx] = colUnloaded;
                if (colUnloaded) {
                    unloadedCount++;
                }
                if (colStream) {
                    streamCount++;
                }

                // Populate Phase 7.1 single-deckY flags/costs for fast level pathing & compatibility.
                int f = 0;
                byte pCost = 0;
                byte cCost = 0;
                byte cMask = 0;
                if (spec.isProtectedColumn(x, z, deckY - 1, deckY + headroom)) {
                    f |= FLAG_PROTECTED;
                }
                CellKind below = CELL_KINDS[cells3d[base3d + ((deckY - 1) - minY)] & 0xFF];
                CellKind deck = CELL_KINDS[cells3d[base3d + (deckY - minY)] & 0xFF];

                if (below == CellKind.UNKNOWN || deck == CellKind.UNKNOWN) {
                    f |= FLAG_UNLOADED;
                }
                if (below.canPlaceAgainst()) {
                    f |= FLAG_SOLID_BELOW;
                }
                if (deck == CellKind.FLUID || (deck.isPassableHeadroom() && below == CellKind.FLUID)) {
                    f |= FLAG_STREAM;
                }
                if (deck.isWalkableFullDeck()) {
                    f |= FLAG_SOLID_DECK;
                    pCost = 0;
                } else if (deck.isReplaceableForDeck()) {
                    pCost = 1;
                } else if (deck == CellKind.SOLID_NON_FULL_CLEARABLE) {
                    f |= FLAG_DECK_NEEDS_CLEAR;
                    pCost = 1;
                    cCost++;
                    cMask |= 1;
                } else if (deck == CellKind.HAZARD) {
                    f |= FLAG_DECK_IMPASSABLE;
                }

                for (int dy = 1; dy <= headroom; dy++) {
                    CellKind above = CELL_KINDS[cells3d[base3d + ((deckY + dy) - minY)] & 0xFF];
                    if (above == CellKind.UNKNOWN) {
                        f |= FLAG_UNLOADED;
                    } else if (above.isPassableHeadroom()) {
                        // already clear
                    } else if (above.isClearableObstacle()) {
                        cCost++;
                        cMask |= (byte) (1 << dy);
                    } else {
                        f |= FLAG_CLEARANCE_BLOCKED;
                    }
                }
                flags[idx] = f;
                placedCost[idx] = pCost;
                clearCost[idx] = cCost;
                clearMask[idx] = cMask;
            }
        }

        long elapsed = System.nanoTime() - t0;
        return new CorridorSurvey(
                minX, maxX, minY, maxY, minZ, maxZ,
                minDeckY, maxDeckY, deckY, headroom,
                totalCols, blocks, protCount, streamCount, unloadedCount, elapsed,
                cells3d, surfaces3d,
                flags, placedCost, clearCost, clearMask,
                protectedColMask, unloadedColMask);
    }

    public boolean inBounds(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public boolean inBounds3d(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    public int colIndex(int x, int z) {
        return (x - minX) * sizeZ + (z - minZ);
    }

    public CellKind cellAt(int x, int y, int z) {
        if (!inBounds3d(x, y, z)) {
            return CellKind.UNKNOWN;
        }
        int off = colIndex(x, z) * sizeY + (y - minY);
        return CELL_KINDS[cells3d[off] & 0xFF];
    }

    public SurfaceKind surfaceAt(int x, int y, int z) {
        if (!inBounds3d(x, y, z)) {
            return SurfaceKind.NONE;
        }
        int off = colIndex(x, z) * sizeY + (y - minY);
        return SURFACE_KINDS[surfaces3d[off] & 0xFF];
    }

    public boolean isProtectedColumn3d(int x, int z) {
        return inBounds(x, z) && protectedColMask[colIndex(x, z)];
    }

    public boolean isUnloadedColumn3d(int x, int z) {
        return !inBounds(x, z) || unloadedColMask[colIndex(x, z)];
    }

    /**
     * Evaluates whether column {@code (x, z)} can host a road deck of {@code wantSurface} at block {@code y}
     * with clearable headroom up to {@code y + clearHeadroom} (e.g. {@code headroom} for flat, {@code headroom + 1}
     * for transitions). Returns packed {@code (placedCost << 8) | clearCost}, or {@code -1} if blocked.
     */
    public int evaluateColumnAt(
            RoadSpec spec,
            int x, int y, int z,
            SurfaceKind wantSurface,
            int clearHeadroom,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        if (!inBounds(x, z) || y < minDeckY || y > maxDeckY) {
            return -1;
        }
        int yTop = y + clearHeadroom;
        if (y - 1 < minY || yTop > maxY) {
            return -1;
        }
        if (!ignoreProtected && spec.isProtectedColumn(x, z, y - 1, yTop)) {
            return -1;
        }

        int base = colIndex(x, z) * sizeY;
        CellKind below = CELL_KINDS[cells3d[base + ((y - 1) - minY)] & 0xFF];
        CellKind deck = CELL_KINDS[cells3d[base + (y - minY)] & 0xFF];
        SurfaceKind existingSurf = SURFACE_KINDS[surfaces3d[base + (y - minY)] & 0xFF];

        if (!ignoreUnloaded && (below == CellKind.UNKNOWN || deck == CellKind.UNKNOWN)) {
            return -1;
        }
        if (deck == CellKind.HAZARD) {
            return -1;
        }

        int placed = 0;
        int cleared = 0;

        if (wantSurface == SurfaceKind.FULL) {
            if (deck.isWalkableFullDeck()) {
                // Reuse existing solid full block for free.
            } else if (deck.isReplaceableForDeck()) {
                placed += 1;
            } else if (deck == CellKind.SOLID_NON_FULL_CLEARABLE) {
                cleared += 1;
                placed += 1;
            } else if (deck == CellKind.UNKNOWN) {
                placed += 1;
            } else {
                return -1;
            }
        } else {
            // SLAB_BOTTOM or STAIR_*: require solid support directly underneath at (x, y - 1, z)
            if (below == CellKind.HAZARD) {
                return -1;
            }
            if (!below.isWalkableFullDeck()) {
                if (below.isReplaceableForDeck()) {
                    placed += 1; // place full support block beneath the stair/slab
                } else if (below == CellKind.SOLID_NON_FULL_CLEARABLE) {
                    cleared += 1;
                    placed += 1;
                } else if (below == CellKind.UNKNOWN && ignoreUnloaded) {
                    placed += 1;
                } else {
                    return -1;
                }
            }
            if (existingSurf == wantSurface) {
                // Existing matching stair/slab already in place.
            } else if (deck.isReplaceableForDeck()) {
                placed += 1;
            } else if (deck.isClearableObstacle()) {
                cleared += 1;
                placed += 1;
            } else if (deck == CellKind.UNKNOWN && ignoreUnloaded) {
                placed += 1;
            } else {
                // UNBREAKABLE or HAZARD at stair/slab cell cannot be replaced by stair/slab.
                return -1;
            }
        }

        for (int dy = 1; dy <= clearHeadroom; dy++) {
            CellKind above = CELL_KINDS[cells3d[base + ((y + dy) - minY)] & 0xFF];
            if (above == CellKind.UNKNOWN) {
                if (!ignoreUnloaded) return -1;
            } else if (above.isPassableHeadroom()) {
                // clear
            } else if (above.isClearableObstacle()) {
                cleared += 1;
            } else {
                if (!ignoreClearance) return -1;
            }
        }

        return (placed << 8) | (cleared & 0xFF);
    }

    // ---- Phase 7.1 single-deckY compatibility methods ----

    public int flags(int x, int z) {
        return inBounds(x, z) ? flags[colIndex(x, z)] : FLAG_UNLOADED;
    }

    public boolean isProtected(int x, int z) {
        return (flags(x, z) & FLAG_PROTECTED) != 0;
    }

    public boolean isUnloaded(int x, int z) {
        return (flags(x, z) & FLAG_UNLOADED) != 0;
    }

    public boolean isClearanceBlocked(int x, int z) {
        return (flags(x, z) & FLAG_CLEARANCE_BLOCKED) != 0;
    }

    public boolean isDeckImpassable(int x, int z) {
        return (flags(x, z) & FLAG_DECK_IMPASSABLE) != 0;
    }

    public boolean hasSolidDeck(int x, int z) {
        return (flags(x, z) & FLAG_SOLID_DECK) != 0;
    }

    public boolean hasSolidBelow(int x, int z) {
        return (flags(x, z) & FLAG_SOLID_BELOW) != 0;
    }

    public boolean isStream(int x, int z) {
        return (flags(x, z) & FLAG_STREAM) != 0;
    }

    public int placedCost(int x, int z) {
        return inBounds(x, z) ? placedCost[colIndex(x, z)] : 1;
    }

    public int clearCost(int x, int z) {
        return inBounds(x, z) ? clearCost[colIndex(x, z)] : 0;
    }

    public int clearMask(int x, int z) {
        return inBounds(x, z) ? (clearMask[colIndex(x, z)] & 0xFF) : 0;
    }

    /** True when this column is currently walkable at {@code deckY + 1} without any edits or protected-zone entry. */
    public boolean isCurrentlyWalkableSafe(int x, int z) {
        int f = flags(x, z);
        if ((f & (FLAG_PROTECTED | FLAG_UNLOADED | FLAG_CLEARANCE_BLOCKED | FLAG_DECK_IMPASSABLE)) != 0) {
            return false;
        }
        return (f & FLAG_SOLID_DECK) != 0 && clearCost(x, z) == 0;
    }

    /** True when this column can be part of a level road footprint under the given constraint relaxations. */
    public boolean isColumnUsable(int x, int z, boolean ignoreProtected, boolean ignoreClearance, boolean ignoreUnloaded) {
        if (!inBounds(x, z)) {
            return false;
        }
        int f = flags[colIndex(x, z)];
        if (!ignoreUnloaded && (f & FLAG_UNLOADED) != 0) {
            return false;
        }
        if (!ignoreProtected && (f & FLAG_PROTECTED) != 0) {
            return false;
        }
        if ((f & FLAG_DECK_IMPASSABLE) != 0) {
            return false;
        }
        if (!ignoreClearance && (f & FLAG_CLEARANCE_BLOCKED) != 0) {
            return false;
        }
        return true;
    }
}

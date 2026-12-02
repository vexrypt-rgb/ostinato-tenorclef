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

/**
 * Pure client-visible terrain probe for road corridor survey and physical verification.
 * No Minecraft classes, so planning and verification are deterministic and unit-testable.
 */
public interface RoadProbe {

    CellKind get(int x, int y, int z);

    /**
     * Exact walkable surface &amp; orientation classification at {@code (x, y, z)} for graded stair/slab verification.
     * Defaults to inferring {@link SurfaceKind#FULL} or {@link SurfaceKind#NONE} from {@link #get(int, int, int)}.
     */
    default SurfaceKind surfaceAt(int x, int y, int z) {
        return SurfaceKind.fromCellKind(get(x, y, z));
    }

    /**
     * Terrain classification relevant to road decks, graded slopes, headroom clearance, and ordinary edits.
     */
    enum CellKind {
        /** Empty passable space (air). */
        AIR,
        /** Non-colliding replaceable plant/cover (short grass, flowers, thin snow) — walkable and replaceable. */
        PASSABLE_PLANT,
        /** Ordinary full-cube solid block (stone, dirt, grass block, cobblestone, planks) — valid walkable deck. */
        SOLID_FULL,
        /** Breakable non-full or obstacle solid block (slab, stair, farmland, fence, leaves, dirt_path) — clearable. */
        SOLID_NON_FULL_CLEARABLE,
        /** Water or stream fluid — replaceable by placing a full deck block, impassable as a no-jump walking floor. */
        FLUID,
        /** Lava, fire, magma, cactus, berry bush, powder snow — never walkable or safe to build into. */
        HAZARD,
        /** Unbreakable full solid block (bedrock, barrier, end portal frame) — walkable as floor, impassable obstacle above. */
        UNBREAKABLE,
        /** Unloaded chunk or outside vertical world bounds — cannot assume safe or walkable. */
        UNKNOWN;

        /** True when a standing player can walk through this cell at feet or head level without clearing it. */
        public boolean isPassableHeadroom() {
            return this == AIR || this == PASSABLE_PLANT;
        }

        /** True when this cell is already a valid level full-block walking deck at {@code deckY}. */
        public boolean isWalkableFullDeck() {
            return this == SOLID_FULL || this == UNBREAKABLE;
        }

        /** True when an ordinary player can place a block directly into this cell without breaking first. */
        public boolean isReplaceableForDeck() {
            return this == AIR || this == PASSABLE_PLANT || this == FLUID;
        }

        /** True when an ordinary player can break/clear this block (outside protected zones). */
        public boolean isClearableObstacle() {
            return this == SOLID_FULL || this == SOLID_NON_FULL_CLEARABLE;
        }

        /** True when an ordinary player can click a face of this block to place an adjacent deck block. */
        public boolean canPlaceAgainst() {
            return this == SOLID_FULL || this == SOLID_NON_FULL_CLEARABLE || this == UNBREAKABLE;
        }
    }

    /**
     * Pure surface geometry and stair/slab orientation classification for graded no-jump roads.
     * Stair facing follows Minecraft vanilla {@code StairBlock.FACING}: the high (full-height) half lies on the
     * {@code facing} side, and the low (0.5-height) step lies on the opposite side, so ascending players walk in
     * the {@code facing} direction.
     */
    enum SurfaceKind {
        NONE(0, 0, ""),
        FULL(0, 0, ""),
        SLAB_BOTTOM(0, 0, ""),
        STAIR_EAST(1, 0, "east"),
        STAIR_WEST(-1, 0, "west"),
        STAIR_SOUTH(0, 1, "south"),
        STAIR_NORTH(0, -1, "north"),
        OTHER_NON_FULL(0, 0, "");

        private final int facingDx;
        private final int facingDz;
        private final String facingName;

        SurfaceKind(int facingDx, int facingDz, String facingName) {
            this.facingDx = facingDx;
            this.facingDz = facingDz;
            this.facingName = facingName;
        }

        public static SurfaceKind fromCellKind(CellKind kind) {
            if (kind == null) return NONE;
            return switch (kind) {
                case SOLID_FULL, UNBREAKABLE -> FULL;
                case SOLID_NON_FULL_CLEARABLE -> OTHER_NON_FULL;
                default -> NONE;
            };
        }

        public static SurfaceKind stairFacing(int dx, int dz) {
            if (dx == 1 && dz == 0) return STAIR_EAST;
            if (dx == -1 && dz == 0) return STAIR_WEST;
            if (dx == 0 && dz == 1) return STAIR_SOUTH;
            if (dx == 0 && dz == -1) return STAIR_NORTH;
            throw new IllegalArgumentException("Stair facing must be cardinal unit vector, got (" + dx + "," + dz + ")");
        }

        public boolean isFull() {
            return this == FULL;
        }

        public boolean isSlab() {
            return this == SLAB_BOTTOM;
        }

        public boolean isStair() {
            return this == STAIR_EAST || this == STAIR_WEST || this == STAIR_SOUTH || this == STAIR_NORTH;
        }

        public boolean isWalkableSurface() {
            return this == FULL || this == SLAB_BOTTOM || isStair();
        }

        public int facingDx() {
            return facingDx;
        }

        public int facingDz() {
            return facingDz;
        }

        public String facingName() {
            return facingName;
        }

        /** Maximum standing surface Y on top of this block at integer block coordinate {@code blockY}. */
        public double maxSurfaceY(int blockY) {
            return switch (this) {
                case FULL, STAIR_EAST, STAIR_WEST, STAIR_SOUTH, STAIR_NORTH -> blockY + 1.0;
                case SLAB_BOTTOM -> blockY + 0.5;
                default -> Double.NaN;
            };
        }

        /**
         * Surface height when exiting this block in cardinal direction {@code (dirX, dirZ)}.
         * For a stair, moving in {@code facing} exits from its high half ({@code blockY + 1.0});
         * moving opposite {@code facing} exits from its low half ({@code blockY + 0.5});
         * moving perpendicular to a stair is disallowed for clean straight no-jump walking ({@code NaN}).
         */
        public double exitSurfaceY(int blockY, int dirX, int dirZ) {
            return switch (this) {
                case FULL -> blockY + 1.0;
                case SLAB_BOTTOM -> blockY + 0.5;
                case STAIR_EAST, STAIR_WEST, STAIR_SOUTH, STAIR_NORTH -> {
                    if (dirX == facingDx && dirZ == facingDz) {
                        yield blockY + 1.0;
                    }
                    if (dirX == -facingDx && dirZ == -facingDz) {
                        yield blockY + 0.5;
                    }
                    yield Double.NaN;
                }
                default -> Double.NaN;
            };
        }

        /**
         * Surface height when entering this block while travelling in cardinal direction {@code (dirX, dirZ)}.
         * For a stair facing {@code (dirX, dirZ)} (ascending), the traveler first steps onto its low half
         * ({@code blockY + 0.5}), then smoothly climbs +0.5 inside the stair to {@code blockY + 1.0}.
         * For a stair facing {@code (-dirX, -dirZ)} (descending), the traveler enters its high half
         * ({@code blockY + 1.0}) and steps down -0.5 to its low half ({@code blockY + 0.5}).
         */
        public double entrySurfaceY(int blockY, int dirX, int dirZ) {
            return switch (this) {
                case FULL -> blockY + 1.0;
                case SLAB_BOTTOM -> blockY + 0.5;
                case STAIR_EAST, STAIR_WEST, STAIR_SOUTH, STAIR_NORTH -> {
                    if (dirX == facingDx && dirZ == facingDz) {
                        yield blockY + 0.5;
                    }
                    if (dirX == -facingDx && dirZ == -facingDz) {
                        yield blockY + 1.0;
                    }
                    yield Double.NaN;
                }
                default -> Double.NaN;
            };
        }
    }
}

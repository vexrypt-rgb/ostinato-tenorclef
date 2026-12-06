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

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Specification for a terrain road or multi-waypoint road network request.
 * Supports both Phase 7.1 strictly-level 2-wide decks ({@code allowSlopes=false}) and Wave 2 graded 2-wide
 * stair/slab road networks connecting 2 or 3+ named waypoints ({@code allowSlopes=true}).
 */
public final class RoadSpec {

    public static final int DEFAULT_WIDTH = 2;
    public static final int DEFAULT_HEADROOM = 2;
    public static final int DEFAULT_MAX_PLACED_BLOCKS = 48;
    public static final int DEFAULT_NETWORK_MAX_PLACED_BLOCKS = 128;
    public static final int DEFAULT_CORRIDOR_MARGIN = 24;
    public static final int MIN_CORRIDOR_MARGIN = 4;
    public static final int MAX_CORRIDOR_MARGIN = 48;
    public static final int DEFAULT_VERTICAL_MARGIN_BELOW = 2;
    public static final int DEFAULT_VERTICAL_MARGIN_ABOVE = 3;
    public static final String DEFAULT_DECK_BLOCK_ID = "cobblestone";

    public record Waypoint(String label, int x, int y, int z) {
        public Waypoint {
            label = (label == null || label.isBlank()) ? (x + "," + y + "," + z) : label.trim();
        }

        /** Deck block Y beneath this waypoint's standing feet coordinate {@code y}. */
        public int deckY() {
            return y - 1;
        }

        public String describe() {
            return label + " (" + x + "," + y + "," + z + ")";
        }
    }

    private final List<Waypoint> waypoints;
    private final int width;
    private final int headroom;
    private final int maxPlacedBlocks;
    private final int corridorMargin;
    private final String deckBlockId;
    private final String stairBlockId;
    private final String slabBlockId;
    private final boolean allowSlopes;
    private final List<ProtectedZone> protectedZones;

    /**
     * Phase 7.1 backwards-compatible 2-endpoint level road constructor ({@code allowSlopes=false}).
     */
    public RoadSpec(
            String startLabel, int startX, int startY, int startZ,
            String endLabel, int endX, int endY, int endZ,
            int width, int headroom, int maxPlacedBlocks, int corridorMargin,
            String deckBlockId, List<ProtectedZone> protectedZones) {
        this(
                List.of(new Waypoint(startLabel, startX, startY, startZ), new Waypoint(endLabel, endX, endY, endZ)),
                width, headroom, maxPlacedBlocks, corridorMargin,
                deckBlockId, null, null, false, protectedZones);
    }

    /** Full Wave 2 constructor supporting 2+ waypoints and graded stair/slab slopes. */
    public RoadSpec(
            List<Waypoint> waypoints,
            int width,
            int headroom,
            int maxPlacedBlocks,
            int corridorMargin,
            String deckBlockId,
            String stairBlockId,
            String slabBlockId,
            boolean allowSlopes,
            List<ProtectedZone> protectedZones) {
        if (waypoints == null || waypoints.size() < 2) {
            throw new IllegalArgumentException("RoadSpec requires at least 2 waypoints");
        }
        if (width < 1 || width > 4) {
            throw new IllegalArgumentException("Road width must be 1..4, got " + width);
        }
        if (headroom < 2 || headroom > 6) {
            throw new IllegalArgumentException("Road headroom must be 2..6, got " + headroom);
        }
        if (maxPlacedBlocks < 0) {
            throw new IllegalArgumentException("maxPlacedBlocks must be >= 0, got " + maxPlacedBlocks);
        }
        this.waypoints = List.copyOf(waypoints);
        this.width = width;
        this.headroom = headroom;
        this.maxPlacedBlocks = maxPlacedBlocks;
        this.corridorMargin = Math.max(MIN_CORRIDOR_MARGIN, Math.min(MAX_CORRIDOR_MARGIN, corridorMargin));
        this.deckBlockId = (deckBlockId == null || deckBlockId.isBlank())
                ? DEFAULT_DECK_BLOCK_ID
                : normalizeBlockId(deckBlockId);
        this.allowSlopes = allowSlopes;
        if (allowSlopes) {
            this.stairBlockId = normalizeOptionalSlopeBlock(stairBlockId, deriveStairBlockId(this.deckBlockId));
            this.slabBlockId = normalizeOptionalSlopeBlock(slabBlockId, deriveSlabBlockId(this.deckBlockId));
        } else {
            this.stairBlockId = "";
            this.slabBlockId = "";
        }
        this.protectedZones = protectedZones == null ? List.of() : List.copyOf(protectedZones);
    }

    /** Convenience factory with Phase 7.1 slice-1 level-only defaults (width=2, headroom=2, margin=24, cobblestone). */
    public static RoadSpec levelTwoWide(
            String startLabel, int startX, int startY, int startZ,
            String endLabel, int endX, int endY, int endZ,
            int maxPlacedBlocks,
            List<ProtectedZone> protectedZones) {
        return new RoadSpec(
                startLabel, startX, startY, startZ,
                endLabel, endX, endY, endZ,
                DEFAULT_WIDTH, DEFAULT_HEADROOM, maxPlacedBlocks, DEFAULT_CORRIDOR_MARGIN,
                DEFAULT_DECK_BLOCK_ID, protectedZones);
    }

    /** Convenience factory for a Wave 2 graded 2-wide road between 2 waypoints (stairs + slabs enabled). */
    public static RoadSpec gradedTwoWide(
            String startLabel, int startX, int startY, int startZ,
            String endLabel, int endX, int endY, int endZ,
            int maxPlacedBlocks,
            List<ProtectedZone> protectedZones) {
        return gradedNetwork(
                List.of(new Waypoint(startLabel, startX, startY, startZ), new Waypoint(endLabel, endX, endY, endZ)),
                maxPlacedBlocks,
                protectedZones);
    }

    /** Convenience factory for a Wave 2 graded 2-wide multi-waypoint road network (3+ waypoints, stairs + slabs). */
    public static RoadSpec gradedNetwork(
            List<Waypoint> waypoints,
            int maxPlacedBlocks,
            List<ProtectedZone> protectedZones) {
        return new RoadSpec(
                waypoints,
                DEFAULT_WIDTH, DEFAULT_HEADROOM, maxPlacedBlocks, DEFAULT_CORRIDOR_MARGIN,
                DEFAULT_DECK_BLOCK_ID, null, null, true, protectedZones);
    }

    public List<Waypoint> waypoints() {
        return waypoints;
    }

    public boolean isNetwork() {
        return waypoints.size() >= 3;
    }

    public String startLabel() {
        return waypoints.get(0).label();
    }

    public int startX() {
        return waypoints.get(0).x();
    }

    public int startY() {
        return waypoints.get(0).y();
    }

    public int startZ() {
        return waypoints.get(0).z();
    }

    public String endLabel() {
        return waypoints.get(waypoints.size() - 1).label();
    }

    public int endX() {
        return waypoints.get(waypoints.size() - 1).x();
    }

    public int endY() {
        return waypoints.get(waypoints.size() - 1).y();
    }

    public int endZ() {
        return waypoints.get(waypoints.size() - 1).z();
    }

    public int width() {
        return width;
    }

    public int headroom() {
        return headroom;
    }

    public int maxPlacedBlocks() {
        return maxPlacedBlocks;
    }

    public int corridorMargin() {
        return corridorMargin;
    }

    public String deckBlockId() {
        return deckBlockId;
    }

    /** Normalized stair block id (e.g. {@code "cobblestone_stairs"}), or empty string if stairs disabled. */
    public String stairBlockId() {
        return stairBlockId;
    }

    /** Normalized slab block id (e.g. {@code "cobblestone_slab"}), or empty string if slabs disabled. */
    public String slabBlockId() {
        return slabBlockId;
    }

    public boolean allowSlopes() {
        return allowSlopes;
    }

    public boolean allowStairs() {
        return allowSlopes && !stairBlockId.isEmpty();
    }

    public boolean allowSlabs() {
        return allowSlopes && !slabBlockId.isEmpty();
    }

    public List<ProtectedZone> protectedZones() {
        return protectedZones;
    }

    /** Deck block Y beneath the start feet position. */
    public int deckY() {
        return startY() - 1;
    }

    /** True when all waypoints share the same elevation. */
    public boolean isLevelEndpoints() {
        int y0 = waypoints.get(0).y();
        for (int i = 1; i < waypoints.size(); i++) {
            if (waypoints.get(i).y() != y0) return false;
        }
        return true;
    }

    /** Lowest waypoint deck Y. */
    public int minWaypointDeckY() {
        int m = Integer.MAX_VALUE;
        for (Waypoint wp : waypoints) {
            if (wp.deckY() < m) m = wp.deckY();
        }
        return m;
    }

    /** Highest waypoint deck Y. */
    public int maxWaypointDeckY() {
        int m = Integer.MIN_VALUE;
        for (Waypoint wp : waypoints) {
            if (wp.deckY() > m) m = wp.deckY();
        }
        return m;
    }

    /** Lowest deck Y surveyed and searchable in the 3D corridor. */
    public int minSurveyDeckY() {
        if (!allowSlopes) {
            return deckY();
        }
        return minWaypointDeckY() - DEFAULT_VERTICAL_MARGIN_BELOW;
    }

    /** Highest deck Y surveyed and searchable in the 3D corridor. */
    public int maxSurveyDeckY() {
        if (!allowSlopes) {
            return deckY();
        }
        return maxWaypointDeckY() + DEFAULT_VERTICAL_MARGIN_ABOVE;
    }

    public int minCorridorX() {
        int m = Integer.MAX_VALUE;
        for (Waypoint wp : waypoints) {
            if (wp.x() < m) m = wp.x();
        }
        return m - corridorMargin;
    }

    public int maxCorridorX() {
        int m = Integer.MIN_VALUE;
        for (Waypoint wp : waypoints) {
            if (wp.x() > m) m = wp.x();
        }
        return m + corridorMargin;
    }

    public int minCorridorZ() {
        int m = Integer.MAX_VALUE;
        for (Waypoint wp : waypoints) {
            if (wp.z() < m) m = wp.z();
        }
        return m - corridorMargin;
    }

    public int maxCorridorZ() {
        int m = Integer.MIN_VALUE;
        for (Waypoint wp : waypoints) {
            if (wp.z() > m) m = wp.z();
        }
        return m + corridorMargin;
    }

    /** True if {@code (x, y, z)} lies inside any protected zone. */
    public boolean isProtected(int x, int y, int z) {
        for (int i = 0; i < protectedZones.size(); i++) {
            if (protectedZones.get(i).contains(x, y, z)) {
                return true;
            }
        }
        return false;
    }

    /** True if column {@code (x, z)} overlaps any protected zone across {@code [yLo, yHi]}. */
    public boolean isProtectedColumn(int x, int z, int yLo, int yHi) {
        for (int i = 0; i < protectedZones.size(); i++) {
            if (protectedZones.get(i).overlapsColumn(x, z, yLo, yHi)) {
                return true;
            }
        }
        return false;
    }

    /** True if column {@code (x, z)} overlaps any protected zone across the surveyed vertical road envelope. */
    public boolean isProtectedColumn(int x, int z) {
        int yLo = minSurveyDeckY() - 1;
        int yHi = maxSurveyDeckY() + headroom + 1;
        return isProtectedColumn(x, z, yLo, yHi);
    }

    /** Returns a shifted copy of this spec (for placing offline fixtures in a live world arena). */
    public RoadSpec shifted(int ox, int oy, int oz) {
        List<Waypoint> shiftedWps = new ArrayList<>(waypoints.size());
        for (Waypoint wp : waypoints) {
            shiftedWps.add(new Waypoint(wp.label(), wp.x() + ox, wp.y() + oy, wp.z() + oz));
        }
        List<ProtectedZone> shiftedZones = new ArrayList<>(protectedZones.size());
        for (ProtectedZone z : protectedZones) {
            int y0 = z.minY() == Integer.MIN_VALUE ? Integer.MIN_VALUE : z.minY() + oy;
            int y1 = z.maxY() == Integer.MAX_VALUE ? Integer.MAX_VALUE : z.maxY() + oy;
            shiftedZones.add(new ProtectedZone(z.name(), z.minX() + ox, y0, z.minZ() + oz,
                    z.maxX() + ox, y1, z.maxZ() + oz));
        }
        return new RoadSpec(
                shiftedWps, width, headroom, maxPlacedBlocks, corridorMargin,
                deckBlockId, allowSlopes ? (stairBlockId.isEmpty() ? "none" : stairBlockId) : null,
                allowSlopes ? (slabBlockId.isEmpty() ? "none" : slabBlockId) : null,
                allowSlopes, shiftedZones);
    }

    /** Derives the matching vanilla stair block id for a deck block id (e.g. {@code cobblestone -> cobblestone_stairs}). */
    public static String deriveStairBlockId(String deckBlockId) {
        String id = normalizeBlockId(deckBlockId == null ? DEFAULT_DECK_BLOCK_ID : deckBlockId);
        if (id.endsWith("_planks")) {
            return id.substring(0, id.length() - "_planks".length()) + "_stairs";
        }
        if (id.endsWith("_bricks")) {
            return id.substring(0, id.length() - 1) + "_stairs";
        }
        if ("bricks".equals(id)) {
            return "brick_stairs";
        }
        if ("nether_bricks".equals(id)) {
            return "nether_brick_stairs";
        }
        if ("quartz_block".equals(id)) {
            return "quartz_stairs";
        }
        return id + "_stairs";
    }

    /** Derives the matching vanilla slab block id for a deck block id (e.g. {@code cobblestone -> cobblestone_slab}). */
    public static String deriveSlabBlockId(String deckBlockId) {
        String id = normalizeBlockId(deckBlockId == null ? DEFAULT_DECK_BLOCK_ID : deckBlockId);
        if (id.endsWith("_planks")) {
            return id.substring(0, id.length() - "_planks".length()) + "_slab";
        }
        if (id.endsWith("_bricks")) {
            return id.substring(0, id.length() - 1) + "_slab";
        }
        if ("bricks".equals(id)) {
            return "brick_slab";
        }
        if ("nether_bricks".equals(id)) {
            return "nether_brick_slab";
        }
        if ("quartz_block".equals(id)) {
            return "quartz_slab";
        }
        return id + "_slab";
    }

    private static String normalizeOptionalSlopeBlock(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String norm = normalizeBlockId(raw);
        if ("none".equals(norm) || "off".equals(norm) || "false".equals(norm)) {
            return "";
        }
        return norm;
    }

    private static String normalizeBlockId(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("minecraft:") ? s.substring("minecraft:".length()) : s;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RoadSpec other)) return false;
        return width == other.width
                && headroom == other.headroom
                && maxPlacedBlocks == other.maxPlacedBlocks
                && corridorMargin == other.corridorMargin
                && allowSlopes == other.allowSlopes
                && waypoints.equals(other.waypoints)
                && deckBlockId.equals(other.deckBlockId)
                && stairBlockId.equals(other.stairBlockId)
                && slabBlockId.equals(other.slabBlockId)
                && protectedZones.equals(other.protectedZones);
    }

    @Override
    public int hashCode() {
        return Objects.hash(waypoints, width, headroom, maxPlacedBlocks, corridorMargin,
                deckBlockId, stairBlockId, slabBlockId, allowSlopes, protectedZones);
    }
}

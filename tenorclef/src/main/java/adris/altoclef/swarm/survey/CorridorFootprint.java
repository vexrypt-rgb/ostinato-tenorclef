package adris.altoclef.swarm.survey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Planned construction footprint (road corridor, multi-waypoint trunk, or schematic/blueprint box)
 * as an ordered, deduplicated list of chunk coordinates in ONE dimension.
 * Order follows construction progression from start to end so scouts prioritize the builder's
 * immediate frontier first and unlock chunks progressively without blind stalls.
 */
public final class CorridorFootprint {
    public static final int MAX_CHUNKS = 256;

    private final String dimension;
    private final String label;
    private final List<Long> orderedChunks;
    private final SurveyArea bounds;

    private CorridorFootprint(String dimension, String label, List<Long> orderedChunks, SurveyArea bounds) {
        this.dimension = dimension;
        this.label = label;
        this.orderedChunks = Collections.unmodifiableList(orderedChunks);
        this.bounds = bounds;
    }

    public static CorridorFootprint fromChunks(String dimension, String label, List<Long> chunks) {
        if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("dimension required");
        if (chunks == null || chunks.isEmpty()) throw new IllegalArgumentException("corridor footprint requires at least one chunk");
        LinkedHashSet<Long> unique = new LinkedHashSet<>();
        int minCx = Integer.MAX_VALUE, minCz = Integer.MAX_VALUE;
        int maxCx = Integer.MIN_VALUE, maxCz = Integer.MIN_VALUE;
        for (long packed : chunks) {
            if (unique.add(packed)) {
                int cx = SurveyGrid.unpackX(packed), cz = SurveyGrid.unpackZ(packed);
                if (cx < minCx) minCx = cx;
                if (cz < minCz) minCz = cz;
                if (cx > maxCx) maxCx = cx;
                if (cz > maxCz) maxCz = cz;
            }
        }
        if (unique.size() > MAX_CHUNKS) {
            throw new IllegalArgumentException("corridor footprint too large: " + unique.size() + " chunks (max " + MAX_CHUNKS + ")");
        }
        SurveyArea area = new SurveyArea(dimension, minCx, minCz, maxCx, maxCz);
        // Validate that the bounding area fits inside a bounded SurveyGrid.
        SurveyGrid.plan(area, SurveyGrid.DEFAULT_SIDE);
        String cleanLabel = (label == null || label.isBlank()) ? "corridor" : label.trim();
        return new CorridorFootprint(dimension, cleanLabel, new ArrayList<>(unique), area);
    }

    /** Builds a road/corridor footprint from two block endpoints with an optional lateral half-width in blocks. */
    public static CorridorFootprint fromLine(String dimension, String label,
                                             int x1, int z1, int x2, int z2, int halfWidthBlocks) {
        return fromWaypoints(dimension, label, List.of(new int[]{x1, z1}, new int[]{x2, z2}), halfWidthBlocks);
    }

    /** Builds a multi-waypoint road network footprint in waypoint order with a lateral half-width in blocks. */
    public static CorridorFootprint fromWaypoints(String dimension, String label,
                                                  List<int[]> waypointsXZ, int halfWidthBlocks) {
        if (waypointsXZ == null || waypointsXZ.isEmpty()) {
            throw new IllegalArgumentException("corridor requires at least one waypoint");
        }
        int hw = Math.max(0, halfWidthBlocks);
        LinkedHashSet<Long> ordered = new LinkedHashSet<>();
        if (waypointsXZ.size() == 1) {
            addBlockBand(ordered, waypointsXZ.get(0)[0], waypointsXZ.get(0)[1], hw);
        } else {
            for (int i = 0; i < waypointsXZ.size() - 1; i++) {
                int x1 = waypointsXZ.get(i)[0], z1 = waypointsXZ.get(i)[1];
                int x2 = waypointsXZ.get(i + 1)[0], z2 = waypointsXZ.get(i + 1)[1];
                double dist = Math.hypot(x2 - x1, z2 - z1);
                int steps = Math.max(1, (int) Math.ceil(dist / 4.0));
                for (int s = 0; s <= steps; s++) {
                    double t = (double) s / steps;
                    int bx = (int) Math.round(x1 + (x2 - x1) * t);
                    int bz = (int) Math.round(z1 + (z2 - z1) * t);
                    addBlockBand(ordered, bx, bz, hw);
                }
            }
        }
        return fromChunks(dimension, label, new ArrayList<>(ordered));
    }

    /** Builds a blueprint/schematic footprint covering the inclusive block rectangle in progression order. */
    public static CorridorFootprint fromBox(String dimension, String label, int x1, int z1, int x2, int z2) {
        int minCx = Math.min(x1, x2) >> 4, maxCx = Math.max(x1, x2) >> 4;
        int minCz = Math.min(z1, z2) >> 4, maxCz = Math.max(z1, z2) >> 4;
        List<Long> chunks = new ArrayList<>();
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                chunks.add(SurveyGrid.pack(cx, cz));
            }
        }
        return fromChunks(dimension, label, chunks);
    }

    private static void addBlockBand(Set<Long> out, int bx, int bz, int hw) {
        int minCx = (bx - hw) >> 4, maxCx = (bx + hw) >> 4;
        int minCz = (bz - hw) >> 4, maxCz = (bz + hw) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                out.add(SurveyGrid.pack(cx, cz));
            }
        }
    }

    public String dimension() { return dimension; }
    public String label() { return label; }
    public List<Long> orderedChunks() { return orderedChunks; }
    public int size() { return orderedChunks.size(); }
    public SurveyArea bounds() { return bounds; }

    public int indexOf(int cx, int cz) {
        return orderedChunks.indexOf(SurveyGrid.pack(cx, cz));
    }

    public String encodeChunks() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < orderedChunks.size(); i++) {
            if (i > 0) b.append(';');
            long p = orderedChunks.get(i);
            b.append(SurveyGrid.unpackX(p)).append(',').append(SurveyGrid.unpackZ(p));
        }
        return b.toString();
    }

    public static CorridorFootprint decodeChunks(String dimension, String label, String raw) {
        if (dimension == null || raw == null || raw.isBlank()) return null;
        List<Long> chunks = new ArrayList<>();
        for (String token : raw.split(";")) {
            int comma = token.indexOf(',');
            if (comma <= 0) return null;
            try {
                int cx = Integer.parseInt(token.substring(0, comma));
                int cz = Integer.parseInt(token.substring(comma + 1));
                chunks.add(SurveyGrid.pack(cx, cz));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        try {
            return fromChunks(dimension, label, chunks);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public String toString() {
        return label + " (" + dimension + ", " + orderedChunks.size() + " chunks, bounds " + bounds.encodeRect() + ")";
    }
}

package adris.altoclef.city;

/**
 * Axis-aligned 3D inclusive world bounding box used by {@link CityLayoutPlanner} and
 * {@code CityCoordinator} for collision checks, road corridor clearance, and non-overlapping
 * region lease keys ({@code r:<dim>:x1,y1,z1:x2,y2,z2}).
 */
public record CityBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    public CityBounds {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("invalid bounds: " + minX + "," + minY + "," + minZ
                    + " -> " + maxX + "," + maxY + "," + maxZ);
        }
    }

    public static CityBounds fromOriginAndSize(int ox, int oy, int oz, int width, int height, int length) {
        return new CityBounds(ox, oy, oz, ox + width - 1, oy + height - 1, oz + length - 1);
    }

    public boolean intersectsXZ(CityBounds other) {
        return this.minX <= other.maxX && this.maxX >= other.minX
                && this.minZ <= other.maxZ && this.maxZ >= other.minZ;
    }

    public boolean intersects3D(CityBounds other) {
        return intersectsXZ(other)
                && this.minY <= other.maxY && this.maxY >= other.minY;
    }

    public CityBounds expandXZ(int margin) {
        return new CityBounds(minX - margin, minY, minZ - margin, maxX + margin, maxY, maxZ + margin);
    }

    public int centerX() { return (minX + maxX) / 2; }
    public int centerZ() { return (minZ + maxZ) / 2; }
    public int width() { return maxX - minX + 1; }
    public int height() { return maxY - minY + 1; }
    public int length() { return maxZ - minZ + 1; }

    public String regionLeaseKey(String dimension) {
        String dim = (dimension == null || dimension.isBlank()) ? "overworld" : dimension.toLowerCase();
        return "r:" + dim + ":" + minX + "," + minY + "," + minZ + ":" + maxX + "," + maxY + "," + maxZ;
    }

    /** Splits this box along X into {@code parts} non-overlapping vertical strips for multi-bot building. */
    public CityBounds[] splitX(int parts) {
        int count = Math.max(1, Math.min(parts, width()));
        CityBounds[] out = new CityBounds[count];
        int base = width() / count;
        int rem = width() % count;
        int cur = minX;
        for (int i = 0; i < count; i++) {
            int span = base + (i < rem ? 1 : 0);
            int end = cur + span - 1;
            out[i] = new CityBounds(cur, minY, minZ, end, maxY, maxZ);
            cur = end + 1;
        }
        return out;
    }
}

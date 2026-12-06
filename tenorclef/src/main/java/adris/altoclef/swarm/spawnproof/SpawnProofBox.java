package adris.altoclef.swarm.spawnproof;

/**
 * Pure 3D inclusive integer bounding box for multi-bot spawn-proofing (no Minecraft or Baritone internal classes).
 * Every sub-region lease, planned torch check, and merged verification report is bounded strictly by this box.
 */
public record SpawnProofBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    public SpawnProofBox {
        if (minX > maxX || minY > maxY || minZ > maxZ) {
            throw new IllegalArgumentException("inverted box: "
                    + minX + "," + minY + "," + minZ + ".." + maxX + "," + maxY + "," + maxZ);
        }
    }

    public static SpawnProofBox of(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new SpawnProofBox(
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    public int sizeX() { return maxX - minX + 1; }
    public int sizeY() { return maxY - minY + 1; }
    public int sizeZ() { return maxZ - minZ + 1; }
    public long volume() { return (long) sizeX() * sizeY() * sizeZ(); }

    public double centerX() { return (minX + maxX + 1) / 2.0; }
    public double centerY() { return (minY + maxY + 1) / 2.0; }
    public double centerZ() { return (minZ + maxZ + 1) / 2.0; }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    public boolean containsBox(SpawnProofBox o) {
        return o.minX >= minX && o.maxX <= maxX
                && o.minY >= minY && o.maxY <= maxY
                && o.minZ >= minZ && o.maxZ <= maxZ;
    }

    public boolean intersects(SpawnProofBox o) {
        return minX <= o.maxX && maxX >= o.minX
                && minY <= o.maxY && maxY >= o.minY
                && minZ <= o.maxZ && maxZ >= o.minZ;
    }

    /** True when two boxes touch face-to-face or overlap (used to merge pockets spanning a sub-region seam). */
    public boolean touchesOrOverlaps(SpawnProofBox o) {
        int dx = Math.max(0, Math.max(minX - o.maxX, o.minX - maxX));
        int dy = Math.max(0, Math.max(minY - o.maxY, o.minY - maxY));
        int dz = Math.max(0, Math.max(minZ - o.maxZ, o.minZ - maxZ));
        return dx + dy + dz <= 1;
    }

    public SpawnProofBox union(SpawnProofBox o) {
        return new SpawnProofBox(
                Math.min(minX, o.minX), Math.min(minY, o.minY), Math.min(minZ, o.minZ),
                Math.max(maxX, o.maxX), Math.max(maxY, o.maxY), Math.max(maxZ, o.maxZ));
    }

    /** Euclidean distance from a point to the nearest point inside this box (0 when inside). */
    public double distanceTo(double x, double y, double z) {
        double dx = x < minX ? minX - x : (x > maxX + 1 ? x - (maxX + 1) : 0.0);
        double dy = y < minY ? minY - y : (y > maxY + 1 ? y - (maxY + 1) : 0.0);
        double dz = z < minZ ? minZ - z : (z > maxZ + 1 ? z - (maxZ + 1) : 0.0);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public String encode() {
        return minX + "," + minY + "," + minZ + "," + maxX + "," + maxY + "," + maxZ;
    }

    public static SpawnProofBox decode(String s) {
        if (s == null || s.isEmpty()) return null;
        String[] p = s.split(",");
        if (p.length != 6) return null;
        try {
            return of(
                    Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]),
                    Integer.parseInt(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public String describe() {
        return "(" + minX + "," + minY + "," + minZ + ")..(" + maxX + "," + maxY + "," + maxZ + ")";
    }

    @Override
    public String toString() {
        return describe();
    }
}

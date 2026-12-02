package adris.altoclef.swarm.spawnproof;

import adris.altoclef.swarm.SwarmMessage;

import java.util.Arrays;

/**
 * What one worker bot is asked to spawn-proof: one non-overlapping sub-region of a base selection, with optional
 * pre-planned base-wide minimum-torch coordinates falling inside {@code regionBox}.
 */
public final class SpawnProofTask {
    private final String jobId;
    private final int regionId;
    private final String dimension;
    private final SpawnProofBox baseBox;
    private final SpawnProofBox regionBox;
    private final int[] plannedTorchesXYZ;
    private final boolean allowLocalFallback;
    private final boolean verifyOnly;

    public SpawnProofTask(String jobId, int regionId, String dimension,
                          SpawnProofBox baseBox, SpawnProofBox regionBox,
                          int[] plannedTorchesXYZ, boolean allowLocalFallback, boolean verifyOnly) {
        if (jobId == null || jobId.isBlank()) throw new IllegalArgumentException("jobId required");
        if (regionId < 0) throw new IllegalArgumentException("regionId must be >= 0");
        if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("dimension required");
        if (baseBox == null || regionBox == null) throw new IllegalArgumentException("baseBox and regionBox required");
        if (!baseBox.containsBox(regionBox)) {
            throw new IllegalArgumentException("regionBox " + regionBox + " must lie inside baseBox " + baseBox);
        }
        this.jobId = jobId;
        this.regionId = regionId;
        this.dimension = dimension;
        this.baseBox = baseBox;
        this.regionBox = regionBox;
        this.plannedTorchesXYZ = plannedTorchesXYZ == null ? null : Arrays.copyOf(plannedTorchesXYZ, plannedTorchesXYZ.length);
        this.allowLocalFallback = allowLocalFallback;
        this.verifyOnly = verifyOnly;
    }

    public String jobId() { return jobId; }
    public int regionId() { return regionId; }
    public String dimension() { return dimension; }
    public SpawnProofBox baseBox() { return baseBox; }
    public SpawnProofBox regionBox() { return regionBox; }
    public int[] plannedTorchesXYZ() {
        return plannedTorchesXYZ == null ? null : Arrays.copyOf(plannedTorchesXYZ, plannedTorchesXYZ.length);
    }
    public int plannedTorchCount() { return plannedTorchesXYZ == null ? 0 : plannedTorchesXYZ.length / 3; }
    public boolean allowLocalFallback() { return allowLocalFallback; }
    public boolean verifyOnly() { return verifyOnly; }

    public SpawnProofTask forFollowUpVerification() {
        return new SpawnProofTask(jobId, regionId, dimension, baseBox, regionBox, new int[0], true, true);
    }

    public SpawnProofTask withFallback(boolean fallback) {
        return new SpawnProofTask(jobId, regionId, dimension, baseBox, regionBox, plannedTorchesXYZ, fallback, verifyOnly);
    }

    public void writeTo(SwarmMessage m) {
        m.put("kind", "spawnproof")
                .put("sp", jobId)
                .put("rg", regionId)
                .put("dim", dimension)
                .put("base", baseBox.encode())
                .put("box", regionBox.encode())
                .put("fb", allowLocalFallback ? "1" : "0")
                .put("vo", verifyOnly ? "1" : "0");
        if (plannedTorchesXYZ != null) {
            m.put("pt", encodeTriplets(plannedTorchesXYZ));
        }
    }

    public static SpawnProofTask from(SwarmMessage m) {
        try {
            String sp = m.get("sp");
            int rg = Integer.parseInt(m.get("rg", "-1"));
            String dim = m.get("dim");
            SpawnProofBox base = SpawnProofBox.decode(m.get("base"));
            SpawnProofBox box = SpawnProofBox.decode(m.get("box"));
            if (sp == null || rg < 0 || dim == null || base == null || box == null) return null;
            boolean fb = !"0".equals(m.get("fb", "1"));
            boolean vo = "1".equals(m.get("vo", "0"));
            String rawPt = m.get("pt");
            int[] pt = rawPt == null ? null : decodeTriplets(rawPt);
            return new SpawnProofTask(sp, rg, dim, base, box, pt, fb, vo);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static String encodeTriplets(int[] xyz) {
        if (xyz == null || xyz.length < 3) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 2 < xyz.length; i += 3) {
            if (sb.length() > 0) sb.append(';');
            sb.append(xyz[i]).append(',').append(xyz[i + 1]).append(',').append(xyz[i + 2]);
        }
        return sb.toString();
    }

    public static int[] decodeTriplets(String raw) {
        if (raw == null || raw.isEmpty()) return new int[0];
        String[] parts = raw.split(";");
        int[] out = new int[parts.length * 3];
        int n = 0;
        for (String p : parts) {
            if (p.isEmpty()) continue;
            String[] c = p.split(",");
            if (c.length != 3) continue;
            out[n++] = Integer.parseInt(c[0]);
            out[n++] = Integer.parseInt(c[1]);
            out[n++] = Integer.parseInt(c[2]);
        }
        return Arrays.copyOf(out, n);
    }
}

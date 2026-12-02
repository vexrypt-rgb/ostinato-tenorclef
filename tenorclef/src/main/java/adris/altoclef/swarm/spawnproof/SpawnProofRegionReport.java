package adris.altoclef.swarm.spawnproof;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Structured verification evidence produced by one bot for one leased sub-region after waiting for client block light
 * to settle and rereading the real world. Carried on {@code result} messages so the leader merges verified/remaining/
 * unreachable counts without trusting unverified claims.
 */
public record SpawnProofRegionReport(
        String dimension,
        SpawnProofBox regionBox,
        int verifiedSafe,
        int remainingEligible,
        int unresolvedUnreachable,
        int unknown,
        int notSpawnable,
        int notSurface,
        int torchesPlanned,
        int torchesPlaced,
        int torchesOutsideBox,
        int rounds,
        boolean settled,
        boolean outOfTorches,
        int dugBlocks,
        int digOnlyDarkCells,
        int protectedBreakAttempts,
        double travelBlocks,
        List<PocketBounds> pockets,
        String note
) {
    public record PocketBounds(int cells, SpawnProofBox bounds) {
        public String encode() {
            return cells + "@" + bounds.encode();
        }

        public static PocketBounds decode(String s) {
            if (s == null || s.isEmpty()) return null;
            int at = s.indexOf('@');
            if (at <= 0) return null;
            try {
                int c = Integer.parseInt(s.substring(0, at));
                SpawnProofBox b = SpawnProofBox.decode(s.substring(at + 1));
                return b == null ? null : new PocketBounds(c, b);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    public boolean regionVerified() {
        return settled && remainingEligible == 0 && unknown == 0 && torchesOutsideBox == 0 && protectedBreakAttempts == 0;
    }

    public Map<String, String> toEvidenceMap() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("dim", dimension == null ? "" : dimension);
        if (regionBox != null) m.put("box", regionBox.encode());
        m.put("safe", Integer.toString(verifiedSafe));
        m.put("rem", Integer.toString(remainingEligible));
        m.put("unres", Integer.toString(unresolvedUnreachable));
        m.put("unk", Integer.toString(unknown));
        m.put("ns", Integer.toString(notSpawnable));
        m.put("nsurf", Integer.toString(notSurface));
        m.put("tplan", Integer.toString(torchesPlanned));
        m.put("tpl", Integer.toString(torchesPlaced));
        m.put("tout", Integer.toString(torchesOutsideBox));
        m.put("rnd", Integer.toString(rounds));
        m.put("set", settled ? "1" : "0");
        m.put("oot", outOfTorches ? "1" : "0");
        m.put("dug", Integer.toString(dugBlocks));
        m.put("digd", Integer.toString(digOnlyDarkCells));
        m.put("pbrk", Integer.toString(protectedBreakAttempts));
        m.put("trav", String.format(Locale.ROOT, "%.1f", travelBlocks));
        if (pockets != null && !pockets.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (PocketBounds p : pockets) {
                if (sb.length() > 0) sb.append(';');
                sb.append(p.encode());
            }
            m.put("pock", sb.toString());
        }
        if (note != null && !note.isEmpty()) {
            m.put("note", note.length() > 180 ? note.substring(0, 180) : note);
        }
        return m;
    }

    public static SpawnProofRegionReport fromEvidenceMap(Map<String, String> m, SpawnProofBox fallbackBox) {
        if (m == null || !m.containsKey("safe") || !m.containsKey("rem")) return null;
        try {
            SpawnProofBox box = SpawnProofBox.decode(m.get("box"));
            if (box == null) box = fallbackBox;
            List<PocketBounds> pocks = new ArrayList<>();
            String rawP = m.get("pock");
            if (rawP != null && !rawP.isEmpty()) {
                for (String part : rawP.split(";")) {
                    PocketBounds pb = PocketBounds.decode(part);
                    if (pb != null) pocks.add(pb);
                }
            }
            return new SpawnProofRegionReport(
                    m.getOrDefault("dim", ""),
                    box,
                    Integer.parseInt(m.get("safe")),
                    Integer.parseInt(m.get("rem")),
                    parseInt(m.get("unres"), 0),
                    parseInt(m.get("unk"), 0),
                    parseInt(m.get("ns"), 0),
                    parseInt(m.get("nsurf"), 0),
                    parseInt(m.get("tplan"), 0),
                    parseInt(m.get("tpl"), 0),
                    parseInt(m.get("tout"), 0),
                    parseInt(m.get("rnd"), 0),
                    "1".equals(m.get("set")),
                    "1".equals(m.get("oot")),
                    parseInt(m.get("dug"), 0),
                    parseInt(m.get("digd"), 0),
                    parseInt(m.get("pbrk"), 0),
                    parseDouble(m.get("trav"), 0.0),
                    List.copyOf(pocks),
                    m.getOrDefault("note", "")
            );
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int parseInt(String s, int def) {
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return def; }
    }

    private static double parseDouble(String s, double def) {
        if (s == null || s.isEmpty()) return def;
        try { return Double.parseDouble(s); } catch (NumberFormatException e) { return def; }
    }
}

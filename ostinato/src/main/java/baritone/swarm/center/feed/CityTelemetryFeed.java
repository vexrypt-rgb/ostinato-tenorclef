package baritone.swarm.center.feed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JDK snapshot of live Living City &amp; Subterranean Backrooms telemetry received from
 * {@code HeadlessControlServer} ({@code centerSnapshotJson().city} or {@code GET /city/status}).
 */
public record CityTelemetryFeed(
        boolean running,
        int originX, int originY, int originZ,
        int backroomsY,
        String palette,
        int ring,
        int currentBots,
        int targetBots,
        double ramUsedMb,
        double ramPerBotMb,
        long worldSeq,
        int surfaceCompleted,
        int surfaceTotal,
        int backroomsCompleted,
        int backroomsTotal,
        int activeLeases,
        int failovers,
        Map<String, Integer> roleCounts,
        Map<String, Integer> warehouseStock,
        List<BotRoleInfo> bots,
        List<StructureInfo> buildings,
        List<StructureInfo> backroomsTiles) {

    public record BotRoleInfo(String id, String role, String badge, int colorRgb, String task, String lease) {}

    public record StructureInfo(String id, String kind, int ringOrGx, int gz, String stage,
                                int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                                int placed, int total, boolean backrooms) {
        public double progressRatio() {
            if ("OPERATIONAL".equalsIgnoreCase(stage)) return 1.0;
            if (total <= 0) return 0.0;
            return Math.max(0.0, Math.min(1.0, placed / (double) total));
        }
    }

    public static final CityTelemetryFeed EMPTY = new CityTelemetryFeed(
            false, 0, 64, 0, 50, "survival", 0, 0, 0, 0.0, 0.0, 0L,
            0, 0, 0, 0, 0, 0, Map.of(), Map.of(), List.of(), List.of(), List.of());

    public BotRoleInfo botInfo(String id) {
        if (id == null) return null;
        for (BotRoleInfo b : bots) {
            if (b.id().equalsIgnoreCase(id)) return b;
        }
        return null;
    }

    /** Parses the {@code "city"} object inside {@code /center/snapshot} or {@code GET /city/status}. */
    @SuppressWarnings("unchecked")
    public static CityTelemetryFeed fromCityObject(Map<String, Object> city) {
        if (city == null || city.isEmpty()) {
            return EMPTY;
        }
        int currentBots = Json.i32(city, "currentBots", 0);
        int targetBots = Json.i32(city, "targetBots", currentBots);
        double ramUsed = Json.dbl(city, "ramUsedMb", 0.0);
        double ramPerBot = Json.dbl(city, "ramPerBotMb", 0.0);
        long worldSeq = Json.num(city, "worldSeq", 0L);

        Map<String, Object> tel = Json.obj(city, "telemetry");
        if (tel == null) {
            return new CityTelemetryFeed(false, 0, 64, 0, 50, "survival", 0,
                    currentBots, targetBots, ramUsed, ramPerBot, worldSeq,
                    0, 0, 0, 0, 0, 0, Map.of(), Map.of(), List.of(), List.of(), List.of());
        }

        boolean running = Json.bool(tel, "running", false);
        int ox = 0, oy = 64, oz = 0;
        Object origObj = tel.get("origin");
        if (origObj instanceof List<?> l && l.size() >= 3) {
            ox = toInt(l.get(0));
            oy = toInt(l.get(1));
            oz = toInt(l.get(2));
        }
        int brY = Json.i32(tel, "backroomsY", oy - 14);
        String palette = Json.str(tel, "palette", "survival");
        int ring = Json.i32(tel, "ring", 0);
        int sDone = Json.i32(tel, "surfaceCompleted", 0);
        int sTot = Json.i32(tel, "surfaceTotal", 0);
        int bDone = Json.i32(tel, "backroomsCompleted", 0);
        int bTot = Json.i32(tel, "backroomsTotal", 0);
        int leases = Json.i32(tel, "activeLeases", 0);
        int failovers = Json.i32(tel, "failovers", 0);

        Map<String, Integer> roleCounts = new LinkedHashMap<>();
        Map<String, Object> rolesObj = Json.obj(tel, "roles");
        if (rolesObj != null) {
            for (Map.Entry<String, Object> e : rolesObj.entrySet()) {
                roleCounts.put(e.getKey(), toInt(e.getValue()));
            }
        }
        Map<String, Integer> warehouse = new LinkedHashMap<>();
        Map<String, Object> whObj = Json.obj(tel, "warehouse");
        if (whObj != null) {
            for (Map.Entry<String, Object> e : whObj.entrySet()) {
                warehouse.put(e.getKey(), toInt(e.getValue()));
            }
        }

        List<BotRoleInfo> bots = new ArrayList<>();
        for (Map<String, Object> bm : Json.objs(tel, "bots")) {
            bots.add(new BotRoleInfo(
                    Json.str(bm, "id", ""),
                    Json.str(bm, "role", ""),
                    Json.str(bm, "badge", "?"),
                    Json.i32(bm, "color", 0x4EA1F3),
                    Json.str(bm, "task", ""),
                    Json.str(bm, "lease", "")));
        }

        List<StructureInfo> buildings = parseStructures(Json.objs(tel, "buildings"), false);
        List<StructureInfo> tiles = parseStructures(Json.objs(tel, "backroomsTiles"), true);

        return new CityTelemetryFeed(running, ox, oy, oz, brY, palette, ring,
                currentBots > 0 ? currentBots : bots.size(),
                targetBots > 0 ? targetBots : Json.i32(tel, "targetBots", bots.size()),
                ramUsed, ramPerBot, worldSeq,
                sDone, sTot, bDone, bTot, leases, failovers,
                Map.copyOf(roleCounts), Map.copyOf(warehouse),
                List.copyOf(bots), List.copyOf(buildings), List.copyOf(tiles));
    }

    private static List<StructureInfo> parseStructures(List<Map<String, Object>> list, boolean backrooms) {
        List<StructureInfo> out = new ArrayList<>();
        for (Map<String, Object> m : list) {
            int x1 = 0, y1 = 0, z1 = 0, x2 = 0, y2 = 0, z2 = 0;
            Object box = m.get("box");
            if (box instanceof List<?> l && l.size() >= 6) {
                x1 = toInt(l.get(0));
                y1 = toInt(l.get(1));
                z1 = toInt(l.get(2));
                x2 = toInt(l.get(3));
                y2 = toInt(l.get(4));
                z2 = toInt(l.get(5));
            }
            out.add(new StructureInfo(
                    Json.str(m, "id", ""),
                    Json.str(m, "kind", ""),
                    backrooms ? Json.i32(m, "gx", 0) : Json.i32(m, "ring", 0),
                    backrooms ? Json.i32(m, "gz", 0) : 0,
                    Json.str(m, "stage", "PLANNED"),
                    x1, y1, z1, x2, y2, z2,
                    Json.i32(m, "placed", 0),
                    Json.i32(m, "total", 0),
                    backrooms));
        }
        return out;
    }

    private static int toInt(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }
}

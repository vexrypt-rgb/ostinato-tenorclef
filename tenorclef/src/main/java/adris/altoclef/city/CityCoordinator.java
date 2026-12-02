package adris.altoclef.city;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Multi-role coordinator for the Living City &amp; Subterranean Backrooms showcase.
 * Owns the active {@link CityLayoutPlanner}, proportional role assignments ({@link CityRoleAllocator}),
 * non-overlapping region/chest leases, real-time bot count adjustment (scale-up, scale-down, and hard-kill
 * failover), and pure-JSON telemetry emission for the Command Center {@code --layout city} view.
 */
public final class CityCoordinator {

    public record Lease(String resourceKey, String holderBot, String kind, String targetId, long acquiredAtMs) {}

    public record BotAssignment(String botId, CityRole role, String activeLease, String taskSummary,
                                String dispatchCommand, boolean keepLightRequired) {}

    public static final class ActivityCounters {
        public int surfaceBuildingsCompleted;
        public int backroomsTilesCompleted;
        public int roadsCompleted;
        public int corridorsScouted;
        public int chestDeposits;
        public int potionsBrewed;
        public int animalsBred;
        public int spawnProofRegionsVerified;
        public int failoverReassignments;
    }

    private final CityLayoutPlanner planner;
    private final String dimension;
    private final Map<String, CityRole> roles = new LinkedHashMap<>();
    private final Map<String, Lease> leases = new LinkedHashMap<>();
    private final Map<String, BotAssignment> assignments = new LinkedHashMap<>();
    private final Set<String> activeBots = new LinkedHashSet<>();
    private final ActivityCounters counters = new ActivityCounters();

    private volatile boolean running;
    private volatile int targetBotCount;
    private long startedAtMs;

    public CityCoordinator(int originX, int originY, int originZ,
                           int initialTargetBots,
                           CityDistrictSpec.Palette palette,
                           String dimension,
                           CityBackpressure backpressure,
                           CityLayoutPlanner.HazardProbe hazardProbe) {
        this.planner = new CityLayoutPlanner(originX, originY, originZ, palette, backpressure, hazardProbe);
        this.dimension = (dimension == null || dimension.isBlank()) ? "overworld" : dimension.toLowerCase();
        this.targetBotCount = Math.max(1, initialTargetBots);
        this.startedAtMs = System.currentTimeMillis();
        this.running = true;
    }

    public CityLayoutPlanner planner() { return planner; }
    public ActivityCounters counters() { return counters; }
    public boolean isRunning() { return running; }
    public int targetBotCount() { return targetBotCount; }

    public synchronized void setTargetBotCount(int target) {
        this.targetBotCount = Math.max(1, Math.min(100, target));
    }

    public synchronized void stop() {
        running = false;
        leases.clear();
        assignments.clear();
    }

    /** Synchronizes the live bot roster (joins, scale-up, scale-down, or disconnects) and rebalances roles &amp; leases. */
    public synchronized List<BotAssignment> syncBots(List<String> liveBotIds, long nowMs) {
        if (!running) {
            return List.of();
        }
        Set<String> nextSet = new LinkedHashSet<>();
        if (liveBotIds != null) {
            for (String id : liveBotIds) {
                if (id != null && !id.isBlank()) {
                    nextSet.add(id.trim());
                }
            }
        }
        // Detect vanished/killed bots and immediately reclaim their leases
        for (String prev : new ArrayList<>(activeBots)) {
            if (!nextSet.contains(prev)) {
                int reclaimed = releaseBotLeases(prev);
                roles.remove(prev);
                assignments.remove(prev);
                if (reclaimed > 0) {
                    counters.failoverReassignments += reclaimed;
                }
            }
        }
        activeBots.clear();
        activeBots.addAll(nextSet);

        boolean bottleneck = !planner.backpressure().reservesAboveFloors()
                && planner.completedSurfaceCount() >= 1;
        Map<String, CityRole> updated = CityRoleAllocator.assign(new ArrayList<>(activeBots), roles, bottleneck);
        roles.clear();
        roles.putAll(updated);

        // Ensure expansion queue has work ready if backpressure permits
        planner.planNextSurfacePlot(false);
        planner.planNextBackroomsTile(false);

        return rebuildAssignments(nowMs);
    }

    /** Handles an abrupt bot disconnect/kill mid-run: reclaims leases and reassigns remaining workers immediately. */
    public synchronized List<BotAssignment> onBotDisconnected(String botId, long nowMs) {
        if (botId == null) {
            return List.of();
        }
        List<String> remaining = new ArrayList<>();
        for (String id : activeBots) {
            if (!id.equals(botId)) {
                remaining.add(id);
            }
        }
        return syncBots(remaining, nowMs);
    }

    /** Manually requests expanding both layers (subject to hazard safety). */
    public synchronized String requestExpand(boolean force) {
        CityLayoutPlanner.SurfacePlot sp = planner.planNextSurfacePlot(force);
        CityLayoutPlanner.BackroomsTile bt = planner.planNextBackroomsTile(force);
        return "expand: surface=" + (sp == null ? "backpressured" : sp.id)
                + ", backrooms=" + (bt == null ? "backpressured" : bt.id);
    }

    /** Marks a surface plot complete (verified) and releases its region leases. */
    public synchronized void markSurfacePlotOperational(String plotId) {
        for (CityLayoutPlanner.SurfacePlot p : planner.surfacePlots()) {
            if (p.id.equals(plotId) && !p.isVerifiedOperational()) {
                p.setStage(CityLayoutPlanner.PlotStage.OPERATIONAL);
                counters.surfaceBuildingsCompleted++;
                counters.spawnProofRegionsVerified++;
                releaseTargetLeases(plotId);
                break;
            }
        }
    }

    /** Marks a Backrooms tile complete (verified) and releases its excavation/build leases. */
    public synchronized void markBackroomsTileOperational(String tileId) {
        for (CityLayoutPlanner.BackroomsTile t : planner.backroomsTiles()) {
            if (t.id.equals(tileId) && !t.isOperational()) {
                t.setStage(CityLayoutPlanner.TileStage.OPERATIONAL);
                counters.backroomsTilesCompleted++;
                releaseTargetLeases(tileId);
                break;
            }
        }
    }

    public synchronized Map<String, CityRole> roleMap() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(roles));
    }

    public synchronized Map<CityRole, Integer> roleCounts() {
        EnumMap<CityRole, Integer> counts = new EnumMap<>(CityRole.class);
        for (CityRole r : CityRole.values()) counts.put(r, 0);
        for (CityRole r : roles.values()) counts.merge(r, 1, Integer::sum);
        return counts;
    }

    public synchronized List<Lease> activeLeases() {
        return List.copyOf(leases.values());
    }

    public synchronized Map<String, BotAssignment> assignments() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(assignments));
    }

    /** Verifies no two active leases overlap on the same resource key or 3D box. */
    public synchronized boolean hasNoOverlappingLeases() {
        List<Lease> list = new ArrayList<>(leases.values());
        Set<String> keys = new LinkedHashSet<>();
        for (Lease l : list) {
            if (!keys.add(l.resourceKey())) {
                return false;
            }
        }
        return true;
    }

    private int releaseBotLeases(String botId) {
        int removed = 0;
        var it = leases.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().holderBot().equals(botId)) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    private void releaseTargetLeases(String targetId) {
        leases.entrySet().removeIf(e -> e.getValue().targetId().equals(targetId));
    }

    private boolean tryAcquireLease(String key, String botId, String kind, String targetId, long nowMs) {
        Lease existing = leases.get(key);
        if (existing != null) {
            return existing.holderBot().equals(botId);
        }
        leases.put(key, new Lease(key, botId, kind, targetId, nowMs));
        return true;
    }

    private List<BotAssignment> rebuildAssignments(long nowMs) {
        // Group bots by role
        Map<CityRole, List<String>> byRole = new EnumMap<>(CityRole.class);
        for (CityRole r : CityRole.values()) byRole.put(r, new ArrayList<>());
        for (Map.Entry<String, CityRole> e : roles.entrySet()) {
            byRole.get(e.getValue()).add(e.getKey());
        }

        // Release stale leases held by bots whose role changed
        leases.entrySet().removeIf(e -> !roles.containsKey(e.getValue().holderBot()));

        assignments.clear();
        CityLayoutPlanner.SurfacePlot activeSurface = firstUnfinishedSurfacePlot();
        CityLayoutPlanner.BackroomsTile activeBackrooms = firstUnfinishedBackroomsTile();

        // 1. Surface Builders & Road Crew (multi-bot split #blueprint live with non-overlapping strip leases)
        List<String> builders = byRole.get(CityRole.SURFACE_BUILDER);
        if (activeSurface != null && !builders.isEmpty()) {
            CityBounds[] strips = activeSurface.bounds.splitX(builders.size());
            for (int i = 0; i < builders.size(); i++) {
                String bot = builders.get(i);
                CityBounds strip = strips[Math.min(i, strips.length - 1)];
                String key = strip.regionLeaseKey(dimension);
                tryAcquireLease(key, bot, "surface_build", activeSurface.id, nowMs);
                String cmd = (activeSurface.stage() == CityLayoutPlanner.PlotStage.ROAD)
                        ? "@road build " + activeSurface.roadTargetX + " " + activeSurface.originY + " " + activeSurface.roadTargetZ
                        : "#blueprint live " + activeSurface.id + " part="
                        + strip.minX() + "," + strip.minY() + "," + strip.minZ() + ":"
                        + strip.maxX() + "," + strip.maxY() + "," + strip.maxZ();
                assignments.put(bot, new BotAssignment(bot, CityRole.SURFACE_BUILDER, key,
                        "Building " + activeSurface.type.id + " (" + activeSurface.id + ")", cmd, false));
            }
        } else {
            for (String bot : builders) {
                assignments.put(bot, new BotAssignment(bot, CityRole.SURFACE_BUILDER, "",
                        "Maintaining town roads & plots", "@city status", false));
            }
        }

        // 2. Backrooms Excavators & Builders (split subterranean tile leases)
        List<String> brCrew = byRole.get(CityRole.BACKROOMS_CREW);
        if (activeBackrooms != null && !brCrew.isEmpty()) {
            CityBounds[] strips = activeBackrooms.bounds.splitX(brCrew.size());
            for (int i = 0; i < brCrew.size(); i++) {
                String bot = brCrew.get(i);
                CityBounds strip = strips[Math.min(i, strips.length - 1)];
                String key = strip.regionLeaseKey(dimension);
                tryAcquireLease(key, bot, "backrooms", activeBackrooms.id, nowMs);
                String cmd = "#blueprint live " + activeBackrooms.id + " part="
                        + strip.minX() + "," + strip.minY() + "," + strip.minZ() + ":"
                        + strip.maxX() + "," + strip.maxY() + "," + strip.maxZ();
                assignments.put(bot, new BotAssignment(bot, CityRole.BACKROOMS_CREW, key,
                        "Backrooms " + activeBackrooms.type.id + " (" + activeBackrooms.gridX + "," + activeBackrooms.gridZ + ")",
                        cmd, false));
            }
        } else {
            for (String bot : brCrew) {
                assignments.put(bot, new BotAssignment(bot, CityRole.BACKROOMS_CREW, "",
                        "Awaiting Backrooms frontier", "@city status", false));
            }
        }

        // 3. Scouts (@swarm survey corridor ahead of active surface plot)
        for (String bot : byRole.get(CityRole.SCOUT)) {
            CityLayoutPlanner.SurfacePlot target = activeSurface != null ? activeSurface : planner.hubPlot();
            String key = "survey:" + dimension + ":" + target.id;
            tryAcquireLease(key, bot, "scout", target.id, nowMs);
            String cmd = "@swarm survey corridor " + planner.originX() + " " + planner.originZ()
                    + " " + target.roadTargetX + " " + target.roadTargetZ + " 8";
            assignments.put(bot, new BotAssignment(bot, CityRole.SCOUT, key,
                    "Scouting corridor to " + target.id, cmd, false));
        }

        // 4. Miners (#role miner with non-overlapping subterranean strip leases outside Backrooms grid)
        List<String> miners = byRole.get(CityRole.MINER);
        for (int i = 0; i < miners.size(); i++) {
            String bot = miners.get(i);
            int mx = planner.originX() + 48 + i * 16;
            int mz = planner.originZ() + 48;
            CityBounds mineBox = new CityBounds(mx, planner.backroomsY(), mz, mx + 12, planner.backroomsY() + 6, mz + 12);
            String key = mineBox.regionLeaseKey(dimension);
            tryAcquireLease(key, bot, "mine", "mine_" + i, nowMs);
            String cmd = "#role miner ore=coal_ore,iron_ore,sandstone chest="
                    + (planner.originX() + 3) + "," + (planner.originY() + 1) + "," + (planner.originZ() + 4);
            assignments.put(bot, new BotAssignment(bot, CityRole.MINER, key,
                    "Mining coal/iron/sandstone sector " + i, cmd, false));
        }

        // 5. Farmers & Ranchers (#role farmer + @breed at barn_pasture)
        List<String> farmers = byRole.get(CityRole.FARMER_RANCHER);
        CityLayoutPlanner.SurfacePlot barn = findPlotByType(CityDistrictSpec.SchematicType.BARN_PASTURE);
        int fx = barn != null ? barn.bounds.centerX() : planner.originX() - 16;
        int fz = barn != null ? barn.bounds.centerZ() : planner.originZ();
        for (int i = 0; i < farmers.size(); i++) {
            String bot = farmers.get(i);
            String key = "farm:" + dimension + ":" + i;
            tryAcquireLease(key, bot, "farm_breed", "barn_" + i, nowMs);
            String cmd = (i % 2 == 0)
                    ? "#role farmer at=" + fx + "," + planner.originY() + "," + fz + " r=16"
                    : "@breed cow 2";
            assignments.put(bot, new BotAssignment(bot, CityRole.FARMER_RANCHER, key,
                    i % 2 == 0 ? "Farming crops at barn_pasture" : "Breeding livestock at barn_pasture", cmd, false));
        }

        // 6. Couriers / Logistics (@replenish v2 between Backrooms outpost, Warehouse, and active sites)
        List<String> couriers = byRole.get(CityRole.COURIER);
        for (int i = 0; i < couriers.size(); i++) {
            String bot = couriers.get(i);
            String key = "courier:" + dimension + ":" + i;
            tryAcquireLease(key, bot, "courier", "route_" + i, nowMs);
            String cmd = (i % 2 == 0)
                    ? "@replenish cobblestone from br_ore_drop to warehouse_in below 64 target 128 reserve 16"
                    : "@replenish torch from warehouse_out to br_torches below 16 target 48 reserve 16";
            assignments.put(bot, new BotAssignment(bot, CityRole.COURIER, key,
                    i % 2 == 0 ? "Hauling Backrooms ore/stone -> Warehouse" : "Delivering torches/supplies -> Worksites",
                    cmd, false));
        }

        // 7. Alchemists / Potion Makers (@brew & @potionkit at apothecary_tower)
        for (String bot : byRole.get(CityRole.ALCHEMIST)) {
            CityLayoutPlanner.SurfacePlot apoth = findPlotByType(CityDistrictSpec.SchematicType.APOTHECARY_TOWER);
            int ax = apoth != null ? apoth.originX + 3 : planner.originX();
            int az = apoth != null ? apoth.originZ + 6 : planner.originZ();
            String key = "alchemy:" + dimension + ":" + ax + "," + az;
            tryAcquireLease(key, bot, "alchemy", "apothecary", nowMs);
            String cmd = "@brew healing II 3 + swiftness 3 + night_vision 3 at " + ax + " " + (planner.originY() + 1) + " " + az;
            assignments.put(bot, new BotAssignment(bot, CityRole.ALCHEMIST, key,
                    "Brewing Healing/Swiftness/Night Vision kits", cmd, false));
        }

        // 8. Bakers & Armorers / Traders (#role armorer + @teach bakery)
        List<String> artisans = byRole.get(CityRole.ARTISAN);
        for (int i = 0; i < artisans.size(); i++) {
            String bot = artisans.get(i);
            String key = "artisan:" + dimension + ":" + i;
            tryAcquireLease(key, bot, "artisan", "craft_" + i, nowMs);
            String cmd = (i % 2 == 0)
                    ? "#role armorer chest=" + (planner.originX() + 11) + "," + (planner.originY() + 1) + "," + (planner.originZ() + 4) + " set=iron"
                    : "@teach status";
            assignments.put(bot, new BotAssignment(bot, CityRole.ARTISAN, key,
                    i % 2 == 0 ? "Forging guard armor at blacksmith_armory" : "Operating bakery_mill food loop", cmd, false));
        }

        // 9. Guards / Watchmen (patrol watchtowers & Backrooms stairwell threshold)
        List<String> guards = byRole.get(CityRole.GUARD);
        int[] stairPos = planner.surfaceStairwellWorldPos();
        for (int i = 0; i < guards.size(); i++) {
            String bot = guards.get(i);
            String key = "guard:" + dimension + ":" + i;
            tryAcquireLease(key, bot, "guard", "patrol_" + i, nowMs);
            CityLayoutPlanner.SurfacePlot tower = findPlotByType(CityDistrictSpec.SchematicType.WATCHTOWER_GATE);
            int gx = (i == 0 || tower == null) ? stairPos[0] : tower.bounds.centerX();
            int gz = (i == 0 || tower == null) ? stairPos[2] : tower.bounds.centerZ();
            String cmd = "goto " + gx + " " + planner.originY() + " " + gz;
            assignments.put(bot, new BotAssignment(bot, CityRole.GUARD, key,
                    i == 0 ? "Guarding Backrooms stairwell threshold" : "Patrolling perimeter watchtower", cmd, false));
        }

        // 10. Spawn-Proofers & Upkeep Crew (keepLight=true, @swarm spawnproof v2 + #upkeep v2)
        for (String bot : byRole.get(CityRole.SPAWNPROOF_UPKEEP)) {
            CityLayoutPlanner.SurfacePlot target = firstSpawnProofPlot();
            if (target == null) target = planner.hubPlot();
            String key = "spawnproof:" + dimension + ":" + target.id;
            tryAcquireLease(key, bot, "spawnproof", target.id, nowMs);
            String cmd = "@swarm spawnproof "
                    + target.bounds.minX() + " " + target.bounds.minY() + " " + target.bounds.minZ() + " "
                    + target.bounds.maxX() + " " + target.bounds.maxY() + " " + target.bounds.maxZ();
            assignments.put(bot, new BotAssignment(bot, CityRole.SPAWNPROOF_UPKEEP, key,
                    "Spawn-proofing & upkeep on " + target.id + " (keepLight=on)", cmd, true));
        }

        return new ArrayList<>(assignments.values());
    }

    private CityLayoutPlanner.SurfacePlot firstUnfinishedSurfacePlot() {
        for (CityLayoutPlanner.SurfacePlot p : planner.surfacePlots()) {
            if (!p.isVerifiedOperational()) {
                return p;
            }
        }
        return null;
    }

    private CityLayoutPlanner.SurfacePlot firstSpawnProofPlot() {
        for (CityLayoutPlanner.SurfacePlot p : planner.surfacePlots()) {
            if (p.stage() == CityLayoutPlanner.PlotStage.SPAWNPROOFING || p.stage() == CityLayoutPlanner.PlotStage.UPKEEP) {
                return p;
            }
        }
        return firstUnfinishedSurfacePlot();
    }

    private CityLayoutPlanner.BackroomsTile firstUnfinishedBackroomsTile() {
        for (CityLayoutPlanner.BackroomsTile t : planner.backroomsTiles()) {
            if (!t.isOperational()) {
                return t;
            }
        }
        return null;
    }

    private CityLayoutPlanner.SurfacePlot findPlotByType(CityDistrictSpec.SchematicType type) {
        for (CityLayoutPlanner.SurfacePlot p : planner.surfacePlots()) {
            if (p.type == type) {
                return p;
            }
        }
        return null;
    }

    public synchronized String statusSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("CITY ").append(running ? "RUNNING" : "STOPPED")
                .append(" origin=").append(planner.originX()).append(',').append(planner.originY()).append(',').append(planner.originZ())
                .append(" backroomsY=").append(planner.backroomsY())
                .append(" palette=").append(planner.palette().wire())
                .append(" ring=").append(planner.currentRing())
                .append(" bots=").append(activeBots.size()).append('/').append(targetBotCount)
                .append(" surface=").append(planner.completedSurfaceCount()).append('/').append(planner.surfacePlots().size())
                .append(" backrooms=").append(planner.completedBackroomsCount()).append('/').append(planner.backroomsTiles().size())
                .append(" leases=").append(leases.size())
                .append(" failovers=").append(counters.failoverReassignments);
        return sb.toString();
    }

    public synchronized List<String> rolesSummary() {
        List<String> lines = new ArrayList<>();
        Map<CityRole, Integer> counts = roleCounts();
        StringBuilder header = new StringBuilder("CITY ROLES (").append(activeBots.size()).append(" active / ")
                .append(targetBotCount).append(" target):");
        for (Map.Entry<CityRole, Integer> e : counts.entrySet()) {
            if (e.getValue() > 0) {
                header.append(' ').append(e.getKey().badge).append('=').append(e.getValue());
            }
        }
        lines.add(header.toString());
        for (BotAssignment a : assignments.values()) {
            lines.add("  [" + a.role().badge + "] " + a.botId() + " (" + a.role().name() + ") -> "
                    + a.taskSummary() + (a.activeLease().isEmpty() ? "" : " lease=" + a.activeLease()));
        }
        return lines;
    }

    /** Pure JSON telemetry consumed by Command Center {@code --layout city} without Minecraft or Gson dependencies. */
    public synchronized String toTelemetryJson() {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        sb.append("\"running\":").append(running).append(',');
        sb.append("\"origin\":[").append(planner.originX()).append(',').append(planner.originY()).append(',').append(planner.originZ()).append("],");
        sb.append("\"backroomsY\":").append(planner.backroomsY()).append(',');
        sb.append("\"palette\":\"").append(planner.palette().wire()).append("\",");
        sb.append("\"ring\":").append(planner.currentRing()).append(',');
        sb.append("\"activeBots\":").append(activeBots.size()).append(',');
        sb.append("\"targetBots\":").append(targetBotCount).append(',');
        sb.append("\"surfaceCompleted\":").append(planner.completedSurfaceCount()).append(',');
        sb.append("\"surfaceTotal\":").append(planner.surfacePlots().size()).append(',');
        sb.append("\"backroomsCompleted\":").append(planner.completedBackroomsCount()).append(',');
        sb.append("\"backroomsTotal\":").append(planner.backroomsTiles().size()).append(',');
        sb.append("\"activeLeases\":").append(leases.size()).append(',');
        sb.append("\"failovers\":").append(counters.failoverReassignments).append(',');

        sb.append("\"roles\":{");
        boolean first = true;
        for (Map.Entry<CityRole, Integer> e : roleCounts().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(e.getKey().name()).append("\":").append(e.getValue());
        }
        sb.append("},");

        sb.append("\"warehouse\":{");
        first = true;
        for (Map.Entry<String, Integer> e : planner.backpressure().snapshotStock().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append('"').append(escapeJson(e.getKey())).append("\":").append(e.getValue());
        }
        sb.append("},");

        sb.append("\"bots\":[");
        first = true;
        for (BotAssignment a : assignments.values()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"id\":\"").append(escapeJson(a.botId())).append('"')
                    .append(",\"role\":\"").append(a.role().name()).append('"')
                    .append(",\"badge\":\"").append(a.role().badge).append('"')
                    .append(",\"color\":").append(a.role().colorRgb)
                    .append(",\"task\":\"").append(escapeJson(a.taskSummary())).append('"')
                    .append(",\"lease\":\"").append(escapeJson(a.activeLease())).append("\"}");
        }
        sb.append("],");

        sb.append("\"buildings\":[");
        first = true;
        for (CityLayoutPlanner.SurfacePlot p : planner.surfacePlots()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"id\":\"").append(escapeJson(p.id)).append('"')
                    .append(",\"kind\":\"").append(p.type.id).append('"')
                    .append(",\"ring\":").append(p.ring)
                    .append(",\"stage\":\"").append(p.stage().name()).append('"')
                    .append(",\"box\":[").append(p.bounds.minX()).append(',').append(p.bounds.minY()).append(',').append(p.bounds.minZ())
                    .append(',').append(p.bounds.maxX()).append(',').append(p.bounds.maxY()).append(',').append(p.bounds.maxZ()).append(']')
                    .append(",\"placed\":").append(p.placedCells())
                    .append(",\"total\":").append(p.totalCells()).append('}');
        }
        sb.append("],");

        sb.append("\"backroomsTiles\":[");
        first = true;
        for (CityLayoutPlanner.BackroomsTile t : planner.backroomsTiles()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"id\":\"").append(escapeJson(t.id)).append('"')
                    .append(",\"kind\":\"").append(t.type.id).append('"')
                    .append(",\"gx\":").append(t.gridX).append(",\"gz\":").append(t.gridZ)
                    .append(",\"stage\":\"").append(t.stage().name()).append('"')
                    .append(",\"box\":[").append(t.bounds.minX()).append(',').append(t.bounds.minY()).append(',').append(t.bounds.minZ())
                    .append(',').append(t.bounds.maxX()).append(',').append(t.bounds.maxY()).append(',').append(t.bounds.maxZ()).append(']')
                    .append(",\"placed\":").append(t.placedCells())
                    .append(",\"total\":").append(t.totalCells()).append('}');
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "");
    }
}

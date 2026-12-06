package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.city.CityBackpressure;
import adris.altoclef.city.CityCoordinator;
import adris.altoclef.city.CityDistrictSpec;
import adris.altoclef.city.CityLayoutPlanner;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.util.math.BlockPos;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Player / CLI / Command Center entrypoint for the Living City &amp; Subterranean Backrooms showcase:
 * <pre>
 *   @city start [bots=N] [palette=survival|authentic] [origin=x,y,z]
 *   @city scale &lt;N&gt;       (or @city bots &lt;N&gt;: adjust active bot count in real time)
 *   @city rebalance
 *   @city status
 *   @city roles
 *   @city expand
 *   @city stop
 * </pre>
 */
public class CityCommand extends Command {

    private static volatile CityCoordinator activeCoordinator;
    private static volatile String coordinatorLeaderBot = "";
    private static volatile long lastHeartbeatMs = 0L;
    private static volatile long dispatchCycle = 0L;
    private static final java.util.Map<String, String> lastDispatchedByBot = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> lastWorkerTickMs = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> lastCraftAttemptMs = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> lastDefenseMs = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Integer> workerStepCounter = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> lastAttemptedCellKey = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Long, Long> cellCooldownUntilMs = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Long, Integer> cellFailCounts = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Boolean> botGatherMode = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Integer> botGatherCycles = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Boolean> lastAttemptWasMine = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> plotStartedMs = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Object> schematicCache = new java.util.concurrent.ConcurrentHashMap<>();
    //#if MC >= 260000
    //$$ private static volatile baritone.api.city.CitySchematicData cachedHubSchematic;
    //$$ private static volatile baritone.api.city.CitySchematicData cachedStairSchematic;
    //#endif

    public CityCommand() {
        super("city",
                "Run and scale the Living City & Subterranean Backrooms autonomous multi-bot showcase",
                new StringArg("action", "status"),
                new StringArg("arg1", ""),
                new StringArg("arg2", ""),
                new StringArg("arg3", ""),
                new StringArg("arg4", ""));
    }

    public static CityCoordinator active() {
        return activeCoordinator;
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        String action = parser.get(String.class);
        List<String> extras = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String tok = parser.get(String.class);
            if (tok != null && !tok.isBlank()) {
                extras.add(tok.trim());
            }
        }
        String sub = action == null ? "status" : action.trim().toLowerCase(Locale.ROOT);
        switch (sub) {
            case "start" -> handleStart(mod, extras);
            case "scale", "bots" -> handleScale(mod, extras);
            case "rebalance" -> handleRebalance(mod);
            case "status" -> handleStatus();
            case "roles" -> handleRoles();
            case "expand" -> handleExpand(mod);
            case "stop" -> handleStop(mod);
            case "keeplight" -> handleKeepLight(extras);
            default -> Debug.logWarning("Usage: @city start [bots=N] [palette=survival|authentic] [origin=x,y,z] | scale <N> | status | roles | expand | stop");
        }
        finish();
    }

    private void handleStart(AltoClef mod, List<String> extras) {
        int bots = Math.max(1, currentFleetCount());
        CityDistrictSpec.Palette palette = CityDistrictSpec.Palette.SURVIVAL;
        BlockPos playerPos = mod.getPlayer() != null ? mod.getPlayer().getBlockPos() : new BlockPos(0, 64, 0);
        int ox = playerPos.getX();
        int oy = resolveGroundY(mod, playerPos.getX(), playerPos.getY(), playerPos.getZ());
        int oz = playerPos.getZ();

        for (String tok : extras) {
            String low = tok.toLowerCase(Locale.ROOT);
            if (low.startsWith("bots=")) {
                try {
                    bots = Math.max(1, Math.min(100, Integer.parseInt(tok.substring(5).trim())));
                } catch (NumberFormatException e) {
                    Debug.logWarning("CITY: invalid bots= value: " + tok);
                    return;
                }
            } else if (low.startsWith("palette=")) {
                try {
                    palette = CityDistrictSpec.Palette.parse(tok.substring(8).trim());
                } catch (IllegalArgumentException e) {
                    Debug.logWarning("CITY: " + e.getMessage());
                    return;
                }
            } else if (low.startsWith("origin=")) {
                String[] c = tok.substring(7).trim().split(",");
                if (c.length != 3) {
                    Debug.logWarning("CITY: origin= expects x,y,z");
                    return;
                }
                try {
                    ox = Integer.parseInt(c[0].trim());
                    oy = Integer.parseInt(c[1].trim());
                    oz = Integer.parseInt(c[2].trim());
                } catch (NumberFormatException e) {
                    Debug.logWarning("CITY: invalid origin= coordinates: " + tok);
                    return;
                }
            }
        }

        // Guard against duplicate start if @city start was broadcast to /bots/all/command
        String selfId = currentBotId(mod);
        CityCoordinator existing = activeCoordinator;
        if (existing != null && existing.isRunning()
                && !coordinatorLeaderBot.isEmpty() && !coordinatorLeaderBot.equals(selfId)) {
            Debug.logMessage("CITY already coordinated by " + coordinatorLeaderBot + "; syncing.");
            return;
        }

        String dim = WorldHelper.getCurrentDimension().name().toLowerCase(Locale.ROOT);
        CityBackpressure backpressure = new CityBackpressure(
                new CityBackpressure.Floors(64, 128, 32, 32, 6, 6));
        CityCoordinator coord = new CityCoordinator(
                ox, oy, oz, bots, palette, dim, backpressure, CityLayoutPlanner.HazardProbe.ALWAYS_SAFE);
        coord.planner().setSurfaceYProbe((cx, cz, fallbackY) ->
                resolveGroundYWithFallback(mod, cx, Math.min(120, fallbackY + 20), cz, fallbackY));
        activeCoordinator = coord;
        coordinatorLeaderBot = selfId;
        lastDispatchedByBot.clear();
        lastWorkerTickMs.clear();
        lastCraftAttemptMs.clear();
        lastDefenseMs.clear();
        workerStepCounter.clear();
        lastAttemptedCellKey.clear();
        cellCooldownUntilMs.clear();
        cellFailCounts.clear();
        botGatherMode.clear();
        botGatherCycles.clear();
        plotStartedMs.clear();
        schematicCache.clear();
        lastHeartbeatMs = System.currentTimeMillis();

        loadCachedSchematics(coord);
        exportInitialBlueprints(coord);
        List<String> roster = currentFleetRoster(mod);
        List<CityCoordinator.BotAssignment> assigned = coord.syncBots(roster, System.currentTimeMillis());
        applyKeepLightAndPublish(coord, assigned, true);

        // Request real-time scale if requested bots differs from current fleet size
        if (bots != roster.size()) {
            requestFleetScaleIfHeadless(bots);
        }

        Debug.logMessage("CITY started: " + coord.statusSummary());
        for (String line : coord.rolesSummary()) {
            Debug.logMessage(line);
        }
    }

    private void handleScale(AltoClef mod, List<String> extras) {
        if (extras.isEmpty()) {
            Debug.logWarning("Usage: @city scale <N> (1..100)");
            return;
        }
        int target;
        try {
            String raw = extras.get(0);
            if (raw.toLowerCase(Locale.ROOT).startsWith("bots=")) {
                raw = raw.substring(5);
            }
            target = Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            Debug.logWarning("CITY scale expects an integer bot count: " + extras.get(0));
            return;
        }
        target = Math.max(1, Math.min(100, target));
        CityCoordinator coord = activeCoordinator;
        if (coord != null) {
            coord.setTargetBotCount(target);
        }
        requestFleetScaleIfHeadless(target);
        if (coord != null) {
            List<CityCoordinator.BotAssignment> assigned = coord.syncBots(currentFleetRoster(mod), System.currentTimeMillis());
            applyKeepLightAndPublish(coord, assigned, true);
        }
        Debug.logMessage("CITY scaling fleet in real time to target=" + target + " bot(s)");
    }

    private void handleRebalance(AltoClef mod) {
        CityCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) {
            Debug.logMessage("CITY: not running");
            return;
        }
        List<CityCoordinator.BotAssignment> assigned = coord.syncBots(currentFleetRoster(mod), System.currentTimeMillis());
        applyKeepLightAndPublish(coord, assigned, true);
        Debug.logMessage("CITY rebalanced: " + coord.statusSummary());
    }

    private void handleStatus() {
        CityCoordinator coord = activeCoordinator;
        if (coord == null) {
            Debug.logMessage("CITY: idle (run @city start [bots=N] [palette=survival|authentic] [origin=x,y,z])");
            return;
        }
        Debug.logMessage(coord.statusSummary());
    }

    private void handleRoles() {
        CityCoordinator coord = activeCoordinator;
        if (coord == null) {
            Debug.logMessage("CITY: idle");
            return;
        }
        for (String line : coord.rolesSummary()) {
            Debug.logMessage(line);
        }
    }

    private void handleExpand(AltoClef mod) {
        CityCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) {
            Debug.logWarning("CITY: start the city first with @city start");
            return;
        }
        String res = coord.requestExpand(false);
        List<CityCoordinator.BotAssignment> assigned = coord.syncBots(currentFleetRoster(mod), System.currentTimeMillis());
        applyKeepLightAndPublish(coord, assigned, true);
        Debug.logMessage("CITY " + res);
    }

    private void handleStop(AltoClef mod) {
        CityCoordinator coord = activeCoordinator;
        if (coord == null) {
            Debug.logMessage("CITY: already stopped");
            return;
        }
        coord.stop();
        lastDispatchedByBot.clear();
        coordinatorLeaderBot = "";
        publishTelemetryIfHeadless(coord.toTelemetryJson());
        Debug.logMessage("CITY stopped; all region/chest leases released.");
    }

    private void handleKeepLight(List<String> extras) {
        boolean enable = extras.isEmpty() || !"off".equalsIgnoreCase(extras.get(0));
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) {
        //$$     h.setKeepLight(enable);
        //$$ }
        //#endif
    }

    /** Called periodically from headless ticks to keep roles, real construction, and Command Center telemetry live. */
    public static void tickCoordinator(AltoClef mod) {
        CityCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) {
            return;
        }
        String selfId = currentBotId(mod);
        long now = System.currentTimeMillis();
        // Every bot drives its own real vanilla construction/gathering loop when idle
        tickWorkerBuildLoop(mod, coord, selfId, now);

        if (!coordinatorLeaderBot.isEmpty() && !coordinatorLeaderBot.equals(selfId)) {
            return;
        }
        if (now - lastHeartbeatMs < 4000L) {
            return;
        }
        lastHeartbeatMs = now;
        dispatchCycle++;
        updateLiveBuildProgress(mod, coord);
        List<CityCoordinator.BotAssignment> assigned = coord.syncBots(currentFleetRoster(mod), now);
        applyKeepLightAndPublish(coord, assigned, true);
    }

    private static int resolveGroundY(AltoClef mod, int x, int startY, int z) {
        return resolveGroundYWithFallback(mod, x, startY, z, startY);
    }

    private static int resolveGroundYWithFallback(AltoClef mod, int x, int startY, int z, int fallbackY) {
        if (mod.getWorld() == null) return fallbackY;
        for (int y = startY; y >= Math.max(-60, startY - 72); y--) {
            BlockPos p = new BlockPos(x, y, z);
            var st = mod.getWorld().getBlockState(p);
            if (st.isAir()) continue;
            String key = st.getBlock().getTranslationKey();
            if (key.contains("leaves") || key.contains("log") || (key.contains("grass") && !key.contains("grass_block"))
                    || key.contains("fern") || key.contains("flower") || key.contains("vine") || key.contains("litter")
                    || key.contains("water") || key.contains("seagrass") || key.contains("kelp")
                    || key.contains("snow") || key.contains("sugar_cane") || key.contains("bamboo")
                    || key.contains("bush") || key.contains("_planks") || key.contains("cobblestone")
                    || key.contains("stone_bricks") || key.contains("_slab") || key.contains("_stairs")
                    || key.contains("glass") || key.contains("fence") || key.contains("chest")
                    || key.contains("lantern") || key.contains("torch") || key.contains("wool")
                    || key.contains("terracotta")) {
                continue;
            }
            return y + 1;
        }
        return fallbackY;
    }

    //#if MC >= 260000
    //$$ private static baritone.api.city.CitySchematicData loadSchematicFor(
    //$$         CityCoordinator coord, String typeId, int rotation) {
    //$$     String palWire = coord.planner().palette().wire();
    //$$     String cacheKey = typeId + ":" + rotation + ":" + palWire;
    //$$     Object existing = schematicCache.get(cacheKey);
    //$$     if (existing instanceof baritone.api.city.CitySchematicData d) {
    //$$         return d;
    //$$     }
    //$$     try {
    //$$         baritone.api.city.CityPalette pal = baritone.api.city.CityPalette.parse(palWire);
    //$$         baritone.api.city.CityBuildingKind kind = baritone.api.city.CityBuildingKind.byId(typeId);
    //$$         baritone.api.city.CitySchematicData loaded = baritone.api.city.CitySchematicCatalog.load(kind, pal, rotation);
    //$$         schematicCache.put(cacheKey, loaded);
    //$$         return loaded;
    //$$     } catch (Exception e) {
    //$$         Debug.logWarning("CITY: failed loading schematic " + typeId + ": " + e.getMessage());
    //$$         return null;
    //$$     }
    //$$ }
    //#endif

    private static void loadCachedSchematics(CityCoordinator coord) {
        //#if MC >= 260000
        //$$ cachedHubSchematic = loadSchematicFor(coord, coord.planner().hubPlot().type.id, coord.planner().hubPlot().rotation);
        //$$ cachedStairSchematic = loadSchematicFor(coord, coord.planner().rootStairwell().type.id, coord.planner().rootStairwell().rotation);
        //$$ if (cachedHubSchematic != null) {
        //$$     coord.planner().hubPlot().updateProgress(0, cachedHubSchematic.cells().size());
        //$$ }
        //$$ if (cachedStairSchematic != null) {
        //$$     coord.planner().rootStairwell().updateProgress(0, cachedStairSchematic.cells().size());
        //$$ }
        //#endif
    }

    private static void ensureExpansionQueue(CityCoordinator coord) {
        CityLayoutPlanner planner = coord.planner();
        // Open up to 6 concurrent surface plots once the Hub is operational (or 3 once Hub >= 70% to avoid 20-bot overcrowding)
        CityLayoutPlanner.SurfacePlot hub = planner.hubPlot();
        boolean hubMostlyDone = hub.isVerifiedOperational()
                || (hub.totalCells() > 0 && hub.placedCells() * 10 >= hub.totalCells() * 7);
        int desiredSurface = hub.isVerifiedOperational() ? 6 : (hubMostlyDone ? 3 : 1);
        int guard = 0;
        while (planner.activeSurfaceCount() < desiredSurface && guard++ < 8) {
            CityLayoutPlanner.SurfacePlot next = planner.planNextSurfacePlot(false);
            if (next == null && hubMostlyDone && planner.activeSurfaceCount() < desiredSurface) {
                next = planner.planNextSurfacePlot(true);
            }
            if (next == null) break;
        }
        // Keep up to 6 concurrent Backrooms tiles open once stairwell is operational (or 4 once >= 70% built)
        CityLayoutPlanner.BackroomsTile stair = planner.rootStairwell();
        boolean stairMostlyDone = stair.isOperational()
                || (stair.totalCells() > 0 && stair.placedCells() * 10 >= stair.totalCells() * 7);
        int desiredBackrooms = stair.isOperational() ? 6 : (stairMostlyDone ? 4 : 1);
        guard = 0;
        while (planner.activeBackroomsCount() < desiredBackrooms && guard++ < 8) {
            CityLayoutPlanner.BackroomsTile next = planner.planNextBackroomsTile(false);
            if (next == null && stairMostlyDone && planner.activeBackroomsCount() < desiredBackrooms) {
                next = planner.planNextBackroomsTile(true);
            }
            if (next == null) break;
        }
    }

    private static void updateLiveBuildProgress(AltoClef mod, CityCoordinator coord) {
        //#if MC >= 260000
        //$$ if (mod.getWorld() == null) return;
        //$$ long now = System.currentTimeMillis();
        //$$ for (CityLayoutPlanner.SurfacePlot plot : coord.planner().surfacePlots()) {
        //$$     if (!plot.isVerifiedOperational()) {
        //$$         updateSinglePlotProgress(mod, coord, plot, now);
        //$$     }
        //$$ }
        //$$ for (CityLayoutPlanner.BackroomsTile tile : coord.planner().backroomsTiles()) {
        //$$     if (!tile.isOperational()) {
        //$$         updateSingleTileProgress(mod, coord, tile, now);
        //$$     }
        //$$ }
        //$$ ensureExpansionQueue(coord);
        //#endif
    }

    //#if MC >= 260000
    //$$ private static void updateSinglePlotProgress(AltoClef mod, CityCoordinator coord,
    //$$                                              CityLayoutPlanner.SurfacePlot plot, long now) {
    //$$     var world = mod.getWorld();
    //$$     if (world == null || plot.isVerifiedOperational()) return;
    //$$     BlockPos minCorner = new BlockPos(plot.bounds.minX(), plot.originY, plot.bounds.minZ());
    //$$     BlockPos maxCorner = new BlockPos(plot.bounds.maxX(), plot.originY, plot.bounds.maxZ());
    //$$     if (!world.isLoaded(minCorner) || !world.isLoaded(maxCorner)) return;
    //$$     baritone.api.city.CitySchematicData data = loadSchematicFor(coord, plot.type.id, plot.rotation);
    //$$     if (data == null || data.cells().isEmpty()) return;
    //$$     // If an outer-ring plot was planned while its chunks were unloaded (or missed terrain), snap originY to real loaded dry ground!
    //$$     if (plot.ring > 0 && plot.placedCells() == 0 && plot.stage() == CityLayoutPlanner.PlotStage.PLANNED) {
    //$$         int existingPlaced = 0;
    //$$         for (baritone.api.city.CitySchematicData.Cell c : data.cells()) {
    //$$             BlockPos bp = new BlockPos(plot.originX + c.x(), plot.originY + c.y(), plot.originZ + c.z());
    //$$             if (isPlacedBuildingBlock(world.getBlockState(bp), c.block())) {
    //$$                 existingPlaced++;
    //$$             }
    //$$         }
    //$$         if (existingPlaced == 0) {
    //$$             int scanTop = Math.min(120, Math.max(plot.originY + 28, 100));
    //$$             int[][] probes = {
    //$$                 {plot.bounds.centerX(), plot.bounds.centerZ()},
    //$$                 {plot.bounds.minX() + 1, plot.bounds.minZ() + 1},
    //$$                 {plot.bounds.maxX() - 1, plot.bounds.minZ() + 1},
    //$$                 {plot.bounds.minX() + 1, plot.bounds.maxZ() - 1},
    //$$                 {plot.bounds.maxX() - 1, plot.bounds.maxZ() - 1}
    //$$             };
    //$$             int bestDryY = Integer.MIN_VALUE;
    //$$             int bestAnyY = Integer.MIN_VALUE;
    //$$             for (int[] pr : probes) {
    //$$                 int gy = resolveGroundYWithFallback(mod, pr[0], scanTop, pr[1], Integer.MIN_VALUE);
    //$$                 if (gy == Integer.MIN_VALUE) continue;
    //$$                 if (gy > bestAnyY) bestAnyY = gy;
    //$$                 if (gy >= 63) {
    //$$                     // Verify the block directly beneath gy is truly solid (dry land, not water)
    //$$                     var under = world.getBlockState(new BlockPos(pr[0], gy - 1, pr[1]));
    //$$                     if (!under.isAir() && !under.canBeReplaced() && !under.getBlock().getDescriptionId().contains("water")) {
    //$$                         if (gy > bestDryY) bestDryY = gy;
    //$$                     }
    //$$                 }
    //$$             }
    //$$             if (bestDryY != Integer.MIN_VALUE) {
    //$$                 plot.snapOriginY(bestDryY);
    //$$             } else if (!plot.isTerrainSnapped() && bestAnyY != Integer.MIN_VALUE) {
    //$$                 plot.snapOriginY(Math.max(63, bestAnyY));
    //$$             }
    //$$         }
    //$$     }
    //$$     int placed = 0;
    //$$     int actionable = 0;
    //$$     for (baritone.api.city.CitySchematicData.Cell c : data.cells()) {
    //$$         int wx = plot.originX + c.x();
    //$$         int wy = plot.originY + c.y();
    //$$         int wz = plot.originZ + c.z();
    //$$         BlockPos bp = new BlockPos(wx, wy, wz);
    //$$         var st = world.getBlockState(bp);
    //$$         if (isPlacedBuildingBlock(st, c.block())) {
    //$$             placed++;
    //$$         } else {
    //$$             Long cool = cellCooldownUntilMs.get(packPos(wx, wy, wz));
    //$$             boolean cooled = cool != null && now < cool;
    //$$             if (!cooled && ((st.isAir() || st.canBeReplaced()) && hasAdjacentSolid(mod, bp) || isClearableNaturalBlock(st))) {
    //$$                 actionable++;
    //$$             }
    //$$         }
    //$$     }
    //$$     // If an outer-ring PLANNED plot is fully loaded, has 0 placed and 0 actionable cells (100% open deep water), abandon & replace it!
    //$$     if (plot.ring > 0 && placed == 0 && actionable == 0 && plot.stage() == CityLayoutPlanner.PlotStage.PLANNED) {
    //$$         if (coord.planner().abandonEmptyPlot(plot.id)) {
    //$$             ensureExpansionQueue(coord);
    //$$             return;
    //$$         }
    //$$     }
    //$$     int total = data.cells().size();
    //$$     plot.updateProgress(placed, total);
    //$$     if (placed > 0 && plot.stage() == CityLayoutPlanner.PlotStage.PLANNED) {
    //$$         plot.setStage(CityLayoutPlanner.PlotStage.BUILDING);
    //$$         plotStartedMs.putIfAbsent(plot.id, now);
    //$$     }
    //$$     int completionFloor = (int) Math.ceil(total * 0.85);
    //$$     if (placed >= total || (placed >= completionFloor && actionable == 0)) {
    //$$         coord.markSurfacePlotOperational(plot.id);
    //$$         ensureExpansionQueue(coord);
    //$$     }
    //$$ }
    //$$
    //$$ private static void updateSingleTileProgress(AltoClef mod, CityCoordinator coord,
    //$$                                              CityLayoutPlanner.BackroomsTile tile, long now) {
    //$$     var world = mod.getWorld();
    //$$     if (world == null || tile.isOperational()) return;
    //$$     BlockPos minCorner = new BlockPos(tile.bounds.minX(), tile.originY, tile.bounds.minZ());
    //$$     BlockPos maxCorner = new BlockPos(tile.bounds.maxX(), tile.originY, tile.bounds.maxZ());
    //$$     if (!world.isLoaded(minCorner) || !world.isLoaded(maxCorner)) return;
    //$$     baritone.api.city.CitySchematicData data = loadSchematicFor(coord, tile.type.id, tile.rotation);
    //$$     if (data == null || data.cells().isEmpty()) return;
    //$$     int placed = 0;
    //$$     int actionable = 0;
    //$$     for (baritone.api.city.CitySchematicData.Cell c : data.cells()) {
    //$$         int wx = tile.originX + c.x();
    //$$         int wy = tile.originY + c.y();
    //$$         int wz = tile.originZ + c.z();
    //$$         BlockPos bp = new BlockPos(wx, wy, wz);
    //$$         var st = world.getBlockState(bp);
    //$$         if (isPlacedBuildingBlock(st, c.block())) {
    //$$             placed++;
    //$$         } else {
    //$$             Long cool = cellCooldownUntilMs.get(packPos(wx, wy, wz));
    //$$             boolean cooled = cool != null && now < cool;
    //$$             if (!cooled && ((st.isAir() || st.canBeReplaced()) && hasAdjacentSolid(mod, bp) || isClearableNaturalBlock(st))) {
    //$$                 actionable++;
    //$$             }
    //$$         }
    //$$     }
    //$$     int total = data.cells().size();
    //$$     tile.updateProgress(placed, total);
    //$$     if (placed > 0 && tile.stage() == CityLayoutPlanner.TileStage.PLANNED) {
    //$$         tile.setStage(CityLayoutPlanner.TileStage.BUILDING);
    //$$         plotStartedMs.putIfAbsent(tile.id, now);
    //$$     }
    //$$     int completionFloor = (int) Math.ceil(total * 0.80);
    //$$     if (placed >= total || (placed >= completionFloor && actionable == 0)) {
    //$$         coord.markBackroomsTileOperational(tile.id);
    //$$         ensureExpansionQueue(coord);
    //$$     }
    //$$ }
    //$$
    //$$ private static boolean isClearableNaturalBlock(net.minecraft.world.level.block.state.BlockState st) {
    //$$     if (st == null || st.isAir() || st.canBeReplaced()) return false;
    //$$     String dk = st.getBlock().getDescriptionId();
    //$$     int dot = dk.lastIndexOf('.');
    //$$     String id = dot >= 0 ? dk.substring(dot + 1) : dk;
    //$$     return id.equals("dirt") || id.equals("grass_block") || id.equals("podzol") || id.equals("coarse_dirt")
    //$$             || id.endsWith("_leaves") || id.endsWith("_log") || id.equals("sand") || id.equals("gravel")
    //$$             || id.equals("stone") || id.equals("andesite") || id.equals("diorite") || id.equals("granite")
    //$$             || id.equals("tuff") || id.equals("deepslate") || id.equals("clay");
    //$$ }
    //$$
    //$$ private static boolean isPlacedBuildingBlock(net.minecraft.world.level.block.state.BlockState st, String wantBlock) {
    //$$     if (st == null || st.isAir() || st.canBeReplaced()) return false;
    //$$     String dk = st.getBlock().getDescriptionId();
    //$$     int dot = dk.lastIndexOf('.');
    //$$     String actual = dot >= 0 ? dk.substring(dot + 1) : dk;
    //$$     if (actual.equals(wantBlock)) return true;
    //$$     // Accept survival building substitutes (planks/cobblestone/stone_bricks/slabs/stairs), never natural grass/dirt/stone/leaves
    //$$     return actual.endsWith("_planks") || actual.equals("stone_bricks") || actual.equals("cobblestone")
    //$$             || actual.endsWith("_slab") || actual.endsWith("_stairs") || actual.contains("glass")
    //$$             || actual.equals("chest") || actual.equals("lantern") || actual.equals("torch")
    //$$             || actual.equals("crafting_table") || actual.equals("furnace") || actual.equals("yellow_terracotta")
    //$$             || actual.equals("smooth_sandstone") || actual.equals("brown_wool") || actual.equals("ochre_froglight")
    //$$             || actual.equals("glowstone") || actual.equals("ladder") || actual.endsWith("_fence");
    //$$ }
    //#endif

    private static void tickWorkerBuildLoop(AltoClef mod, CityCoordinator coord, String selfId, long now) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h == null || mod.getPlayer() == null || mod.getWorld() == null) return;
        //$$ Long prevMs = lastWorkerTickMs.get(selfId);
        //$$ if (prevMs != null && now - prevMs < 350L) return;
        //$$ // CRITICAL: wait until active mine/place/craft/pickup/pathing finishes — never abort a chop or placement mid-action!
        //$$ if (h.isDriverBusy()) return;
        //$$ CityCoordinator.BotAssignment assignment = coord.assignments().get(selfId);
        //$$ if (assignment == null) return;
        //$$ adris.altoclef.city.CityRole role = assignment.role();
        //$$ if (role == adris.altoclef.city.CityRole.GUARD) {
        //$$     return; // Guards stay on hostile defense & town perimeter patrol
        //$$ }
        //$$ lastWorkerTickMs.put(selfId, now);
        //$$ // Cooldown any cell that failed to change state after our last place or mine_at attempt
        //$$ Long prevCellKey = lastAttemptedCellKey.remove(selfId);
        //$$ Boolean wasMine = lastAttemptWasMine.remove(selfId);
        //$$ if (prevCellKey != null) {
        //$$     int px = (int) (prevCellKey >> 42);
        //$$     int py = (int) ((prevCellKey << 22) >> 44);
        //$$     int pz = (int) ((prevCellKey << 42) >> 42);
        //$$     var prevSt = mod.getWorld().getBlockState(new BlockPos(px, py, pz));
        //$$     boolean isAirOrRep = prevSt.isAir() || prevSt.canBeReplaced();
        //$$     if (Boolean.TRUE.equals(wasMine)) {
        //$$         if (!isAirOrRep) {
        //$$             int fails = cellFailCounts.merge(prevCellKey, 1, Integer::sum);
        //$$             long cd = fails == 1 ? 15_000L : (fails == 2 ? 60_000L : 180_000L);
        //$$             cellCooldownUntilMs.put(prevCellKey, now + cd);
        //$$         }
        //$$     } else if (isAirOrRep) {
        //$$         int fails = cellFailCounts.merge(prevCellKey, 1, Integer::sum);
        //$$         long cd = fails == 1 ? 15_000L : (fails == 2 ? 60_000L : 180_000L);
        //$$         cellCooldownUntilMs.put(prevCellKey, now + cd);
        //$$     }
        //$$ }
        //$$ int step = workerStepCounter.merge(selfId, 1, Integer::sum);
        //$$ var inv = mod.getPlayer().getInventory();
        //$$ int totalPlanks = 0;
        //$$ int oakPlanks = 0;
        //$$ int birchPlanks = 0;
        //$$ int sprucePlanks = 0;
        //$$ int oakLogs = 0;
        //$$ int birchLogs = 0;
        //$$ int darkOakLogs = 0;
        //$$ int spruceLogs = 0;
        //$$ boolean hasPickaxe = false;
        //$$ boolean hasCraftingTable = false;
        //$$ for (int s = 0; s < 36; s++) {
        //$$     var st = inv.getItem(s);
        //$$     if (st.isEmpty()) continue;
        //$$     String tk = st.getItem().getDescriptionId();
        //$$     int dot = tk.lastIndexOf('.');
        //$$     String itemId = dot >= 0 ? tk.substring(dot + 1) : tk;
        //$$     if (itemId.endsWith("_planks") || itemId.equals("cobblestone") || itemId.equals("stone_bricks")
        //$$             || itemId.equals("sandstone")) {
        //$$         totalPlanks += st.getCount();
        //$$     }
        //$$     if (itemId.equals("oak_log")) oakLogs += st.getCount();
        //$$     else if (itemId.equals("birch_log")) birchLogs += st.getCount();
        //$$     else if (itemId.equals("dark_oak_log")) darkOakLogs += st.getCount();
        //$$     else if (itemId.equals("spruce_log")) spruceLogs += st.getCount();
        //$$     if (itemId.endsWith("_pickaxe")) hasPickaxe = true;
        //$$     if (itemId.equals("crafting_table")) hasCraftingTable = true;
        //$$ }
        //$$ int totalLogs = oakLogs + birchLogs + darkOakLogs + spruceLogs;
        //$$ boolean isBackrooms = role == adris.altoclef.city.CityRole.BACKROOMS_CREW
        //$$         || role == adris.altoclef.city.CityRole.MINER
        //$$         || role == adris.altoclef.city.CityRole.SPAWNPROOF_UPKEEP;
        //$$ int botNum = parseBotNumber(selfId);
        //$$ // Determine target center for outward forest roam if local trees run thin
        //$$ int plotCenterX = coord.planner().originX() + 7;
        //$$ int plotCenterZ = coord.planner().originZ() + 7;
        //$$ CityLayoutPlanner.SurfacePlot assignedSurface = null;
        //$$ CityLayoutPlanner.BackroomsTile assignedBackrooms = null;
        //$$ if (isBackrooms) {
        //$$     List<CityLayoutPlanner.BackroomsTile> openTiles = new ArrayList<>();
        //$$     for (CityLayoutPlanner.BackroomsTile t : coord.planner().backroomsTiles()) {
        //$$         if (!t.isOperational()) openTiles.add(t);
        //$$     }
        //$$     if (!openTiles.isEmpty()) {
        //$$         int idx = Math.floorMod(botNum, openTiles.size());
        //$$         assignedBackrooms = openTiles.get(idx);
        //$$         plotCenterX = assignedBackrooms.bounds.centerX();
        //$$         plotCenterZ = assignedBackrooms.bounds.centerZ();
        //$$         updateSingleTileProgress(mod, coord, assignedBackrooms, now);
        //$$     }
        //$$ } else {
        //$$     List<CityLayoutPlanner.SurfacePlot> openPlots = new ArrayList<>();
        //$$     for (CityLayoutPlanner.SurfacePlot p : coord.planner().surfacePlots()) {
        //$$         if (!p.isVerifiedOperational()) openPlots.add(p);
        //$$     }
        //$$     if (!openPlots.isEmpty()) {
        //$$         int idx = Math.floorMod(botNum, openPlots.size());
        //$$         assignedSurface = openPlots.get(idx);
        //$$         plotCenterX = assignedSurface.bounds.centerX();
        //$$         plotCenterZ = assignedSurface.bounds.centerZ();
        //$$         updateSinglePlotProgress(mod, coord, assignedSurface, now);
        //$$     }
        //$$ }
        //$$ BlockPos botPosNow = mod.getPlayer().blockPosition();
        //$$ // 0. Vanilla self-defense: if a hostile mob is right next to this builder (<= 7 blocks), fight back!
        //$$ Long lastDef = lastDefenseMs.get(selfId);
        //$$ if ((lastDef == null || now - lastDef >= 15_000L) && mod.getEntityTracker() != null) {
        //$$     for (var hostile : mod.getEntityTracker().getHostiles()) {
        //$$         if (hostile != null && hostile.isAlive() && hostile.blockPosition().distSqr(botPosNow) <= 49.0) {
        //$$             lastDefenseMs.put(selfId, now);
        //$$             h.dispatchFleetCommand(selfId, "kill");
        //$$             return;
        //$$         }
        //$$     }
        //$$ }
        //$$ // 1. Batched resource gathering:
        //$$ //    - Backrooms crew WITH a pickaxe mines stone right underground for unlimited cobblestone!
        //$$ //    - Surface builders (or Backrooms crew before pickaxe) batch-chop 8 logs -> 32-36 planks per trip,
        //$$ //      progressively roaming 70 -> 115 blocks outward into untouched forest when local trees are cleared.
        //$$ boolean underground = isBackrooms && botPosNow.getY() <= coord.planner().backroomsY() + 6;
        //$$ boolean gathering = Boolean.TRUE.equals(botGatherMode.get(selfId));
        //$$ if (!gathering && totalPlanks < 4 && totalLogs < 8) {
        //$$     gathering = true;
        //$$     botGatherMode.put(selfId, Boolean.TRUE);
        //$$     botGatherCycles.put(selfId, 0);
        //$$ }
        //$$ if (gathering) {
        //$$     int gCycles = botGatherCycles.merge(selfId, 1, Integer::sum);
        //$$     if (isBackrooms && hasPickaxe) {
        //$$         if (totalPlanks >= 16 || gCycles >= 12) {
        //$$             botGatherMode.put(selfId, Boolean.FALSE);
        //$$             botGatherCycles.put(selfId, 0);
        //$$         } else {
        //$$             String brGather = (gCycles % 3 == 0) ? "pickup" : "mine stone";
        //$$             h.dispatchFleetCommand(selfId, brGather);
        //$$             return;
        //$$         }
        //$$     } else if (totalLogs >= 10 || totalPlanks + totalLogs * 4 >= 44 || gCycles >= 22) {
        //$$         botGatherMode.put(selfId, Boolean.FALSE);
        //$$         botGatherCycles.put(selfId, 0);
        //$$     } else {
        //$$         // Never try to mine oak_log while trapped underground (y ± 8 has zero trees!)
        //$$         if (underground) {
        //$$             int sx = coord.planner().originX() + 7;
        //$$             int sy = coord.planner().originY();
        //$$             int sz = coord.planner().originZ() + 7;
        //$$             h.dispatchFleetCommand(selfId, "goto " + sx + " " + sy + " " + sz);
        //$$             return;
        //$$         }
        //$$         // Progressive outward forest roam around the bot's OWN assigned plot (36 -> 64 blocks)
        //$$         if ((gCycles == 4 || gCycles == 10) && totalLogs == 0) {
        //$$             double radius = (gCycles == 4) ? 38.0 : 68.0;
        //$$             double ang = (Math.floorMod(botNum + step + gCycles, 16)) * (Math.PI / 8.0);
        //$$             int fx = plotCenterX + (int) Math.round(Math.cos(ang) * radius);
        //$$             int fz = plotCenterZ + (int) Math.round(Math.sin(ang) * radius);
        //$$             h.dispatchFleetCommand(selfId, "goto " + fx + " " + fz);
        //$$             return;
        //$$         }
        //$$         String gatherCmd = switch ((gCycles - 1) % 8) {
        //$$             case 0, 1 -> "mine oak_log";
        //$$             case 2 -> "pickup";
        //$$             case 3, 4 -> "mine birch_log";
        //$$             case 5 -> "pickup";
        //$$             case 6 -> "mine dark_oak_log";
        //$$             default -> "pickup";
        //$$         };
        //$$         h.dispatchFleetCommand(selfId, gatherCmd);
        //$$         return;
        //$$     }
        //$$ }
        //$$ // 2. Craft carried logs into a full stack of 24-32 planks before returning to build
        //$$ Long lastCraft = lastCraftAttemptMs.get(selfId);
        //$$ boolean craftReady = lastCraft == null || now - lastCraft >= 4_000L;
        //$$ if (totalPlanks < 32 && craftReady && totalLogs > 0) {
        //$$     String planks;
        //$$     int matchingLogs;
        //$$     if (oakLogs >= birchLogs && oakLogs >= darkOakLogs && oakLogs >= spruceLogs) {
        //$$         planks = "oak_planks";
        //$$         matchingLogs = oakLogs;
        //$$     } else if (birchLogs >= darkOakLogs && birchLogs >= spruceLogs) {
        //$$         planks = "birch_planks";
        //$$         matchingLogs = birchLogs;
        //$$     } else if (darkOakLogs >= spruceLogs) {
        //$$         planks = "dark_oak_planks";
        //$$         matchingLogs = darkOakLogs;
        //$$     } else {
        //$$         planks = "spruce_planks";
        //$$         matchingLogs = spruceLogs;
        //$$     }
        //$$     // HeadlessRecipes.available() counts ALL plank types combined -> base want on totalPlanks!
        //$$     int want = totalPlanks + Math.min(44, matchingLogs * 4);
        //$$     lastCraftAttemptMs.put(selfId, now);
        //$$     h.dispatchFleetCommand(selfId, "craft " + planks + " " + want);
        //$$     return;
        //$$ }
        //$$ // Backrooms crew crafts a crafting_table then wooden_pickaxe so underground stone breaks 7x faster & drops cobblestone
        //$$ if (isBackrooms && !hasPickaxe && craftReady) {
        //$$     if (!hasCraftingTable && totalPlanks >= 4) {
        //$$         lastCraftAttemptMs.put(selfId, now);
        //$$         h.dispatchFleetCommand(selfId, "craft crafting_table 1");
        //$$         return;
        //$$     } else if (hasCraftingTable && totalPlanks >= 5) {
        //$$         lastCraftAttemptMs.put(selfId, now);
        //$$         h.dispatchFleetCommand(selfId, "craft wooden_pickaxe 1");
        //$$         return;
        //$$     }
        //$$ }
        //$$ if (totalPlanks < 2) {
        //$$     botGatherMode.put(selfId, Boolean.TRUE);
        //$$     botGatherCycles.put(selfId, 0);
        //$$     h.dispatchFleetCommand(selfId, "mine oak_log");
        //$$     return;
        //$$ }
        //$$ BlockPos botPos = mod.getPlayer().blockPosition();
        //$$ // 3. Walk to assigned structure first if > 36 blocks away (so its chunks load)
        //$$ double dxPlot = botPos.getX() - plotCenterX;
        //$$ double dzPlot = botPos.getZ() - plotCenterZ;
        //$$ if (dxPlot * dxPlot + dzPlot * dzPlot > 36.0 * 36.0) {
        //$$     h.dispatchFleetCommand(selfId, "goto " + plotCenterX + " " + plotCenterZ);
        //$$     return;
        //$$ }
        //$$ // 4. Execute next clear-or-place cell on assigned SurfacePlot or BackroomsTile!
        //$$ if (isBackrooms && assignedBackrooms != null) {
        //$$     // For br_0_0_stair, first open a 2x2 vertical access shaft down from surface hatch to backroomsY+2
        //$$     if (assignedBackrooms.id.equals("br_0_0_stair")) {
        //$$         int[] top = coord.planner().surfaceStairwellWorldPos();
        //$$         for (int sy = top[1] - 1; sy >= coord.planner().backroomsY() + 2; sy--) {
        //$$             for (int sx = top[0]; sx <= top[0] + 1; sx++) {
        //$$                 for (int sz = top[2]; sz <= top[2] + 1; sz++) {
        //$$                     BlockPos sp = new BlockPos(sx, sy, sz);
        //$$                     long key = packPos(sx, sy, sz);
        //$$                     Long cool = cellCooldownUntilMs.get(key);
        //$$                     if (cool != null && now < cool) continue;
        //$$                     if (isClearableNaturalBlock(mod.getWorld().getBlockState(sp))) {
        //$$                         lastAttemptedCellKey.put(selfId, key);
        //$$                         lastAttemptWasMine.put(selfId, Boolean.TRUE);
        //$$                         h.dispatchFleetCommand(selfId, "mine_at " + sx + " " + sy + " " + sz);
        //$$                         return;
        //$$                     }
        //$$                 }
        //$$             }
        //$$         }
        //$$     }
        //$$     baritone.api.city.CitySchematicData tileData = loadSchematicFor(coord, assignedBackrooms.type.id, assignedBackrooms.rotation);
        //$$     boolean dispatched = false;
        //$$     if (tileData != null) {
        //$$         // First carve a walkable hollow room interior (ly=1..3) so bots can move freely through underground tiles
        //$$         dispatched = dispatchBackroomsInteriorDig(mod, h, selfId, tileData,
        //$$                 assignedBackrooms.originX, assignedBackrooms.originY, assignedBackrooms.originZ, botPos, now);
        //$$         if (!dispatched) {
        //$$             dispatched = dispatchNextWorkCell(mod, h, selfId, tileData,
        //$$                     assignedBackrooms.originX, assignedBackrooms.originY, assignedBackrooms.originZ, botPos, now);
        //$$         }
        //$$     }
        //$$     if (!dispatched) {
        //$$         for (CityLayoutPlanner.BackroomsTile alt : coord.planner().backroomsTiles()) {
        //$$             if (alt.isOperational() || alt == assignedBackrooms) continue;
        //$$             baritone.api.city.CitySchematicData altData = loadSchematicFor(coord, alt.type.id, alt.rotation);
        //$$             if (altData == null) continue;
        //$$             if (dispatchBackroomsInteriorDig(mod, h, selfId, altData,
        //$$                     alt.originX, alt.originY, alt.originZ, botPos, now)
        //$$                     || dispatchNextWorkCell(mod, h, selfId, altData,
        //$$                             alt.originX, alt.originY, alt.originZ, botPos, now)) {
        //$$                 break;
        //$$             }
        //$$         }
        //$$     }
        //$$ } else if (assignedSurface != null) {
        //$$     baritone.api.city.CitySchematicData plotData = loadSchematicFor(coord, assignedSurface.type.id, assignedSurface.rotation);
        //$$     boolean dispatched = false;
        //$$     if (plotData != null) {
        //$$         dispatched = dispatchNextWorkCell(mod, h, selfId, plotData,
        //$$                 assignedSurface.originX, assignedSurface.originY, assignedSurface.originZ, botPos, now);
        //$$     }
        //$$     // If our assigned plot has zero actionable cells right now, immediately help another open surface plot!
        //$$     if (!dispatched) {
        //$$         for (CityLayoutPlanner.SurfacePlot alt : coord.planner().surfacePlots()) {
        //$$             if (alt.isVerifiedOperational() || alt == assignedSurface) continue;
        //$$             baritone.api.city.CitySchematicData altData = loadSchematicFor(coord, alt.type.id, alt.rotation);
        //$$             if (altData != null && dispatchNextWorkCell(mod, h, selfId, altData,
        //$$                     alt.originX, alt.originY, alt.originZ, botPos, now)) {
        //$$                 break;
        //$$             }
        //$$         }
        //$$     }
        //$$ }
        //#endif
    }

    private static int parseBotNumber(String botId) {
        if (botId == null || botId.isEmpty()) return 0;
        int acc = 0;
        boolean found = false;
        for (int i = 0; i < botId.length(); i++) {
            char c = botId.charAt(i);
            if (c >= '0' && c <= '9') {
                acc = acc * 10 + (c - '0');
                found = true;
            }
        }
        return found ? acc : botId.hashCode();
    }

    private static long packPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFL) << 42) | (((long) y & 0xFFFFFL) << 22) | ((long) z & 0x3FFFFFL);
    }

    //#if MC >= 260000
    //$$ private static boolean dispatchBackroomsInteriorDig(
    //$$         AltoClef mod, baritone.api.headless.IHeadlessHost h, String selfId,
    //$$         baritone.api.city.CitySchematicData data, int ox, int oy, int oz, BlockPos botPos, long now) {
    //$$     var world = mod.getWorld();
    //$$     // Build quick lookup of solid blueprint cells so we only excavate hollow air interior cells
    //$$     java.util.Set<Integer> solidLocal = new java.util.HashSet<>(data.cells().size() * 2);
    //$$     for (baritone.api.city.CitySchematicData.Cell c : data.cells()) {
    //$$         solidLocal.add((c.x() << 10) | (c.y() << 5) | c.z());
    //$$     }
    //$$     BlockPos best = null;
    //$$     long bestKey = 0L;
    //$$     double bestDistSq = Double.MAX_VALUE;
    //$$     for (int ly = 1; ly <= 3; ly++) {
    //$$         for (int lx = 1; lx <= 10; lx++) {
    //$$             for (int lz = 1; lz <= 10; lz++) {
    //$$                 if (solidLocal.contains((lx << 10) | (ly << 5) | lz)) continue;
    //$$                 int wx = ox + lx;
    //$$                 int wy = oy + ly;
    //$$                 int wz = oz + lz;
    //$$                 long key = packPos(wx, wy, wz);
    //$$                 Long cool = cellCooldownUntilMs.get(key);
    //$$                 if (cool != null && now < cool) continue;
    //$$                 boolean claimedByOther = false;
    //$$                 for (var e : lastAttemptedCellKey.entrySet()) {
    //$$                     if (!e.getKey().equals(selfId) && e.getValue().longValue() == key) {
    //$$                         claimedByOther = true;
    //$$                         break;
    //$$                     }
    //$$                 }
    //$$                 if (claimedByOther) continue;
    //$$                 BlockPos pos = new BlockPos(wx, wy, wz);
    //$$                 if (!world.isLoaded(pos)) continue;
    //$$                 var st = world.getBlockState(pos);
    //$$                 if (!isClearableNaturalBlock(st)) continue;
    //$$                 double dSq = pos.distSqr(botPos);
    //$$                 if (dSq < bestDistSq) {
    //$$                     bestDistSq = dSq;
    //$$                     best = pos;
    //$$                     bestKey = key;
    //$$                 }
    //$$             }
    //$$         }
    //$$     }
    //$$     if (best == null) return false;
    //$$     lastAttemptedCellKey.put(selfId, bestKey);
    //$$     lastAttemptWasMine.put(selfId, Boolean.TRUE);
    //$$     h.dispatchFleetCommand(selfId, "mine_at " + best.getX() + " " + best.getY() + " " + best.getZ());
    //$$     return true;
    //$$ }
    //$$
    //$$ private static boolean dispatchNextWorkCell(
    //$$         AltoClef mod, baritone.api.headless.IHeadlessHost h, String selfId,
    //$$         baritone.api.city.CitySchematicData data, int ox, int oy, int oz, BlockPos botPos, long now) {
    //$$     var world = mod.getWorld();
    //$$     baritone.api.city.CitySchematicData.Cell best = null;
    //$$     boolean bestIsMine = false;
    //$$     int bestLayer = Integer.MAX_VALUE;
    //$$     double bestDistSq = Double.MAX_VALUE;
    //$$     for (baritone.api.city.CitySchematicData.Cell c : data.cells()) {
    //$$         if (c.y() > bestLayer) continue; // Always finish lower layers before climbing
    //$$         int wx = ox + c.x();
    //$$         int wy = oy + c.y();
    //$$         int wz = oz + c.z();
    //$$         long key = packPos(wx, wy, wz);
    //$$         Long cool = cellCooldownUntilMs.get(key);
    //$$         if (cool != null && now < cool) continue;
    //$$         boolean claimedByOther = false;
    //$$         for (var e : lastAttemptedCellKey.entrySet()) {
    //$$             if (!e.getKey().equals(selfId) && e.getValue().longValue() == key) {
    //$$                 claimedByOther = true;
    //$$                 break;
    //$$             }
    //$$         }
    //$$         if (claimedByOther) continue;
    //$$         BlockPos pos = new BlockPos(wx, wy, wz);
    //$$         var st = world.getBlockState(pos);
    //$$         if (isPlacedBuildingBlock(st, c.block())) continue;
    //$$         boolean needsMine;
    //$$         if (st.isAir() || st.canBeReplaced()) {
    //$$             if (!hasAdjacentSolid(mod, pos)) continue;
    //$$             needsMine = false;
    //$$         } else if (isClearableNaturalBlock(st)) {
    //$$             needsMine = true;
    //$$         } else {
    //$$             continue;
    //$$         }
    //$$         double dSq = pos.distSqr(botPos);
    //$$         // Slightly prefer ready-to-place air cells over mining obstacles on the same layer
    //$$         double score = dSq + (needsMine ? 16.0 : 0.0);
    //$$         if (c.y() < bestLayer || score < bestDistSq) {
    //$$             bestLayer = c.y();
    //$$             bestDistSq = score;
    //$$             best = c;
    //$$             bestIsMine = needsMine;
    //$$         }
    //$$     }
    //$$     if (best != null) {
    //$$         int wx = ox + best.x();
    //$$         int wy = oy + best.y();
    //$$         int wz = oz + best.z();
    //$$         lastAttemptedCellKey.put(selfId, packPos(wx, wy, wz));
    //$$         lastAttemptWasMine.put(selfId, bestIsMine);
    //$$         if (bestIsMine) {
    //$$             h.dispatchFleetCommand(selfId, "mine_at " + wx + " " + wy + " " + wz);
    //$$         } else {
    //$$             h.queuePlaceBlock(wx, wy, wz, best.block());
    //$$         }
    //$$         return true;
    //$$     }
    //$$     return false;
    //$$ }
    //$$
    //$$ private static boolean hasAdjacentSolid(AltoClef mod, BlockPos pos) {
    //$$     var world = mod.getWorld();
    //$$     BlockPos[] neighbors = { pos.below(), pos.north(), pos.south(), pos.east(), pos.west() };
    //$$     for (BlockPos nb : neighbors) {
    //$$         var st = world.getBlockState(nb);
    //$$         if (!st.isAir() && !st.canBeReplaced()) {
    //$$             return true;
    //$$         }
    //$$     }
    //$$     return false;
    //$$ }
    //#endif

    private static String currentBotId(AltoClef mod) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null && h.botId() != null) return h.botId();
        //#endif
        return mod.getPlayer() != null ? mod.getPlayer().getName().getString() : "Player";
    }

    private static int currentFleetCount() {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) return h.fleetBotCount();
        //#endif
        return 1;
    }

    private static List<String> currentFleetRoster(AltoClef mod) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) return h.fleetBotIds();
        //#endif
        String self = mod.getPlayer() != null ? mod.getPlayer().getName().getString() : "Player";
        return List.of(self);
    }

    private static void requestFleetScaleIfHeadless(int target) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) h.requestFleetScale(target);
        //#endif
    }

    private static void publishTelemetryIfHeadless(String json) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) h.publishCityTelemetry(json);
        //#endif
    }

    private static void applyKeepLightAndPublish(CityCoordinator coord, List<CityCoordinator.BotAssignment> assigned, boolean dispatchToFleet) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) {
        //$$     String selfId = h.botId();
        //$$     int idx = 0;
        //$$     for (CityCoordinator.BotAssignment a : assigned) {
        //$$         if (a.botId().equals(selfId)) {
        //$$             h.setKeepLight(a.keepLightRequired());
        //$$         } else if (dispatchToFleet && a.keepLightRequired()) {
        //$$             String klKey = "kl:" + a.botId();
        //$$             if (!"on".equals(lastDispatchedByBot.get(klKey))) {
        //$$                 lastDispatchedByBot.put(klKey, "on");
        //$$                 h.dispatchFleetCommand(a.botId(), "@city keeplight on");
        //$$             }
        //$$         }
        //$$         if (dispatchToFleet) {
        //$$             // Only GUARD uses the heartbeat patrol/kill dispatcher; all other roles run tickWorkerBuildLoop
        //$$             if (a.role() == adris.altoclef.city.CityRole.GUARD) {
        //$$                 String liveCmd = executableHeadlessCommand(coord, a, idx);
        //$$                 String prev = lastDispatchedByBot.put(a.botId(), liveCmd);
        //$$                 if (!liveCmd.equals(prev)) {
        //$$                     h.dispatchFleetCommand(a.botId(), liveCmd);
        //$$                 }
        //$$             }
        //$$         }
        //$$         idx++;
        //$$     }
        //$$     h.publishCityTelemetry(coord.toTelemetryJson());
        //$$ }
        //#endif
    }

    /**
     * Translates a city role assignment into continuous vanilla controls-only movement &amp; work commands
     * ({@code goto x z} surface navigation and {@code mine} harvesting/excavation) so every role actively
     * patrols, scouts, clears plots, hauls between sites, and digs instead of idling after a single waypoint.
     */
    private static String executableHeadlessCommand(CityCoordinator coord, CityCoordinator.BotAssignment a, int idx) {
        int ox = coord.planner().originX();
        int oz = coord.planner().originZ();
        // Advance each bot's waypoint/work phase every ~15s (staggered per bot index so bots move continuously)
        int phase = (int) (((dispatchCycle + idx) / 3L) % 6L);
        return switch (a.role()) {
            case SURFACE_BUILDER -> switch (phase) {
                case 0 -> "goto " + (ox + 1) + " " + (oz + 1);
                case 1 -> "mine 3 oak_log";
                case 2 -> "goto " + (ox + 14) + " " + (oz + 1);
                case 3 -> "goto " + (ox + 14) + " " + (oz + 14);
                case 4 -> "mine 3 birch_log";
                default -> "goto " + (ox + 1) + " " + (oz + 14);
            };
            case BACKROOMS_CREW -> switch (phase) {
                case 0 -> "goto " + (ox + 7) + " " + (oz + 7);
                case 1 -> "mine 4 dirt";
                case 2 -> "goto " + (ox + 10) + " " + (oz + 10);
                case 3 -> "mine 4 stone";
                case 4 -> "goto " + (ox + 5) + " " + (oz + 11);
                default -> "mine 4 cobblestone";
            };
            case SCOUT -> switch (phase) {
                case 0 -> "goto " + (ox + 26) + " " + (oz + 4);
                case 1 -> "goto " + (ox + 20) + " " + (oz + 26);
                case 2 -> "goto " + (ox - 16) + " " + (oz + 24);
                case 3 -> "goto " + (ox - 24) + " " + (oz - 12);
                case 4 -> "goto " + (ox + 6) + " " + (oz - 24);
                default -> "goto " + (ox + 24) + " " + (oz - 16);
            };
            case MINER -> switch (phase) {
                case 0 -> "goto " + (ox + 22 + (idx % 3) * 4) + " " + (oz - 10);
                case 1, 2 -> "mine 6 stone";
                case 3 -> "goto " + (ox + 18) + " " + (oz - 16);
                case 4 -> "mine 4 coal_ore";
                default -> "goto " + (ox + 5) + " " + (oz + 4);
            };
            case FARMER_RANCHER -> switch (phase) {
                case 0 -> "goto " + (ox - 14) + " " + (oz + 2);
                case 1 -> "goto " + (ox - 18) + " " + (oz + 12);
                case 2 -> "goto " + (ox - 8) + " " + (oz + 14);
                case 3 -> "mine 3 oak_log";
                case 4 -> "goto " + (ox - 10) + " " + (oz + 4);
                default -> "goto " + (ox + 3) + " " + (oz + 6);
            };
            case COURIER -> switch (phase % 4) {
                case 0 -> "goto " + (ox + 4) + " " + (oz + 4);
                case 1 -> "goto " + (ox + 18) + " " + (oz - 8);
                case 2 -> "goto " + (ox + 8) + " " + (oz + 9);
                default -> "goto " + (ox - 12) + " " + (oz + 8);
            };
            case ALCHEMIST -> switch (phase % 4) {
                case 0 -> "goto " + (ox - 12) + " " + (oz - 10);
                case 1 -> "goto " + (ox - 4) + " " + (oz - 14);
                case 2 -> "goto " + (ox + 4) + " " + (oz + 2);
                default -> "goto " + (ox - 10) + " " + (oz - 2);
            };
            case ARTISAN -> switch (phase % 4) {
                case 0 -> "goto " + (ox + 14) + " " + (oz - 8);
                case 1 -> "goto " + (ox + 18) + " " + (oz + 4);
                case 2 -> "goto " + (ox + 8) + " " + (oz - 2);
                default -> "goto " + (ox + 12) + " " + (oz + 12);
            };
            case GUARD -> switch (phase) {
                case 0 -> "kill";
                case 1 -> "goto " + (ox + 20) + " " + (oz - 4);
                case 2 -> "kill";
                case 3 -> "goto " + (ox - 6) + " " + (oz + 18);
                case 4 -> "goto " + (ox - 6) + " " + (oz - 6);
                default -> "goto " + (ox + 7) + " " + (oz + 7);
            };
            case SPAWNPROOF_UPKEEP -> switch (phase) {
                case 0 -> "goto " + (ox + 2) + " " + (oz + 18);
                case 1 -> "goto " + (ox + 14) + " " + (oz + 18);
                case 2 -> "goto " + (ox + 16) + " " + (oz + 6);
                case 3 -> "goto " + (ox + 12) + " " + (oz - 4);
                case 4 -> "goto " + (ox - 2) + " " + (oz - 2);
                default -> "goto " + (ox - 2) + " " + (oz + 12);
            };
        };
    }

    private static void exportInitialBlueprints(CityCoordinator coord) {
        //#if MC >= 260000
        //$$ try {
        //$$     baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$     Path base = (h != null && h.configDir() != null) ? h.configDir().resolve("blueprints") : Path.of("blueprints");
        //$$     baritone.api.city.CityPalette pal = baritone.api.city.CityPalette.parse(coord.planner().palette().wire());
        //$$     CityLayoutPlanner.SurfacePlot hub = coord.planner().hubPlot();
        //$$     baritone.api.city.CitySchematicCatalog.writeLiveBlueprint(
        //$$             base, hub.id, baritone.api.city.CityBuildingKind.TOWN_HUB_WAREHOUSE, pal, hub.rotation,
        //$$             hub.originX, hub.originY, hub.originZ, 1L);
        //$$     CityLayoutPlanner.BackroomsTile stair = coord.planner().rootStairwell();
        //$$     baritone.api.city.CitySchematicCatalog.writeLiveBlueprint(
        //$$             base, stair.id, baritone.api.city.CityBuildingKind.BR_STAIRWELL_SHAFT, pal, stair.rotation,
        //$$             stair.originX, stair.originY, stair.originZ, 1L);
        //$$ } catch (Exception e) {
        //$$     Debug.logWarning("CITY: failed writing initial blueprints: " + e.getMessage());
        //$$ }
        //#endif
    }
}

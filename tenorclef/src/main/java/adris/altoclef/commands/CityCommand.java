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
    private static final java.util.Map<String, Integer> workerStepCounter = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<String, Long> lastAttemptedCellKey = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Long, Long> cellCooldownUntilMs = new java.util.concurrent.ConcurrentHashMap<>();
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
        CityCoordinator coord = new CityCoordinator(
                ox, oy, oz, bots, palette, dim, new CityBackpressure(), CityLayoutPlanner.HazardProbe.ALWAYS_SAFE);
        activeCoordinator = coord;
        coordinatorLeaderBot = selfId;
        lastDispatchedByBot.clear();
        lastWorkerTickMs.clear();
        workerStepCounter.clear();
        lastAttemptedCellKey.clear();
        cellCooldownUntilMs.clear();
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
        if (mod.getWorld() == null) return startY;
        for (int y = startY; y >= Math.max(-60, startY - 24); y--) {
            BlockPos p = new BlockPos(x, y, z);
            var st = mod.getWorld().getBlockState(p);
            if (st.isAir()) continue;
            String key = st.getBlock().getTranslationKey();
            if (key.contains("leaves") || key.contains("log") || key.contains("grass") && !key.contains("grass_block")
                    || key.contains("fern") || key.contains("flower") || key.contains("vine") || key.contains("litter")) {
                continue;
            }
            return y + 1;
        }
        return startY;
    }

    private static void loadCachedSchematics(CityCoordinator coord) {
        //#if MC >= 260000
        //$$ try {
        //$$     baritone.api.city.CityPalette pal = baritone.api.city.CityPalette.parse(coord.planner().palette().wire());
        //$$     cachedHubSchematic = baritone.api.city.CitySchematicCatalog.load(
        //$$             baritone.api.city.CityBuildingKind.TOWN_HUB_WAREHOUSE, pal, coord.planner().hubPlot().rotation);
        //$$     cachedStairSchematic = baritone.api.city.CitySchematicCatalog.load(
        //$$             baritone.api.city.CityBuildingKind.BR_STAIRWELL_SHAFT, pal, coord.planner().rootStairwell().rotation);
        //$$     coord.planner().hubPlot().updateProgress(0, cachedHubSchematic.cells().size());
        //$$     coord.planner().rootStairwell().updateProgress(0, cachedStairSchematic.cells().size());
        //$$ } catch (Exception e) {
        //$$     Debug.logWarning("CITY: failed loading schematics: " + e.getMessage());
        //$$ }
        //#endif
    }

    private static void updateLiveBuildProgress(AltoClef mod, CityCoordinator coord) {
        //#if MC >= 260000
        //$$ if (mod.getWorld() == null) return;
        //$$ baritone.api.city.CitySchematicData hubData = cachedHubSchematic;
        //$$ if (hubData != null) {
        //$$     CityLayoutPlanner.SurfacePlot hub = coord.planner().hubPlot();
        //$$     int placed = 0;
        //$$     for (baritone.api.city.CitySchematicData.Cell c : hubData.cells()) {
        //$$         BlockPos bp = new BlockPos(hub.originX + c.x(), hub.originY + c.y(), hub.originZ + c.z());
        //$$         if (isPlacedBuildingBlock(mod.getWorld().getBlockState(bp), c.block())) {
        //$$             placed++;
        //$$         }
        //$$     }
        //$$     hub.updateProgress(placed, hubData.cells().size());
        //$$     if (placed > 0 && hub.stage() == CityLayoutPlanner.PlotStage.PLANNED) {
        //$$         hub.setStage(CityLayoutPlanner.PlotStage.BUILDING);
        //$$     }
        //$$ }
        //$$ baritone.api.city.CitySchematicData stairData = cachedStairSchematic;
        //$$ if (stairData != null) {
        //$$     CityLayoutPlanner.BackroomsTile stair = coord.planner().rootStairwell();
        //$$     int placed = 0;
        //$$     for (baritone.api.city.CitySchematicData.Cell c : stairData.cells()) {
        //$$         BlockPos bp = new BlockPos(stair.originX + c.x(), stair.originY + c.y(), stair.originZ + c.z());
        //$$         if (isPlacedBuildingBlock(mod.getWorld().getBlockState(bp), c.block())) {
        //$$             placed++;
        //$$         }
        //$$     }
        //$$     stair.updateProgress(placed, stairData.cells().size());
        //$$     if (placed > 0 && stair.stage() == CityLayoutPlanner.TileStage.PLANNED) {
        //$$         stair.setStage(CityLayoutPlanner.TileStage.BUILDING);
        //$$     }
        //$$ }
        //#endif
    }

    //#if MC >= 260000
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
        //$$ if (prevMs != null && now - prevMs < 400L) return;
        //$$ // CRITICAL: wait until active mine/place/craft/pickup/pathing finishes — never abort a chop or placement mid-action!
        //$$ if (h.isDriverBusy()) return;
        //$$ CityCoordinator.BotAssignment assignment = coord.assignments().get(selfId);
        //$$ if (assignment == null) return;
        //$$ adris.altoclef.city.CityRole role = assignment.role();
        //$$ // Ring 0 Hub bootstrap: Builders, Artisans, Couriers, Alchemists & Farmers collaborate on building the Central Warehouse first
        //$$ boolean isHubBuilder = role == adris.altoclef.city.CityRole.SURFACE_BUILDER
        //$$         || role == adris.altoclef.city.CityRole.ARTISAN
        //$$         || role == adris.altoclef.city.CityRole.COURIER
        //$$         || role == adris.altoclef.city.CityRole.ALCHEMIST
        //$$         || role == adris.altoclef.city.CityRole.FARMER_RANCHER;
        //$$ if (!isHubBuilder) {
        //$$     return;
        //$$ }
        //$$ lastWorkerTickMs.put(selfId, now);
        //$$ // If our previous attempted cell is STILL air after finishing, put it on a 45s cooldown so we never get stuck on one blocked block!
        //$$ Long prevCellKey = lastAttemptedCellKey.remove(selfId);
        //$$ if (prevCellKey != null) {
        //$$     int px = (int) (prevCellKey >> 42);
        //$$     int py = (int) ((prevCellKey << 22) >> 44);
        //$$     int pz = (int) ((prevCellKey << 42) >> 42);
        //$$     var prevSt = mod.getWorld().getBlockState(new BlockPos(px, py, pz));
        //$$     if (prevSt.isAir() || prevSt.canBeReplaced()) {
        //$$         cellCooldownUntilMs.put(prevCellKey, now + 45_000L);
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
        //$$ int spruceLogs = 0;
        //$$ for (int s = 0; s < 36; s++) {
        //$$     var st = inv.getItem(s);
        //$$     if (st.isEmpty()) continue;
        //$$     String tk = st.getItem().getDescriptionId();
        //$$     int dot = tk.lastIndexOf('.');
        //$$     String itemId = dot >= 0 ? tk.substring(dot + 1) : tk;
        //$$     if (itemId.endsWith("_planks") || itemId.equals("cobblestone") || itemId.equals("stone_bricks")
        //$$             || itemId.equals("sandstone")) {
        //$$         totalPlanks += st.getCount();
        //$$         if (itemId.equals("oak_planks")) oakPlanks += st.getCount();
        //$$         else if (itemId.equals("birch_planks")) birchPlanks += st.getCount();
        //$$         else if (itemId.equals("spruce_planks")) sprucePlanks += st.getCount();
        //$$     }
        //$$     if (itemId.equals("oak_log")) oakLogs += st.getCount();
        //$$     else if (itemId.equals("birch_log")) birchLogs += st.getCount();
        //$$     else if (itemId.equals("spruce_log")) spruceLogs += st.getCount();
        //$$ }
        //$$ // 1. Only craft when low on planks (< 4) and carrying logs, requesting strictly more than currently held
        //$$ // so HeadlessCraft never returns "already had" in a tight loop.
        //$$ Long lastCraft = lastCraftAttemptMs.get(selfId);
        //$$ boolean craftReady = lastCraft == null || now - lastCraft >= 4_000L;
        //$$ if (totalPlanks < 4 && craftReady && (oakLogs > 0 || birchLogs > 0 || spruceLogs > 0)) {
        //$$     String planks;
        //$$     int haveOfType;
        //$$     int matchingLogs;
        //$$     if (oakLogs >= birchLogs && oakLogs >= spruceLogs) {
        //$$         planks = "oak_planks";
        //$$         haveOfType = totalPlanks; // HeadlessCraft.have(OAK_PLANKS) counts all planks
        //$$         matchingLogs = oakLogs;
        //$$     } else if (birchLogs >= spruceLogs) {
        //$$         planks = "birch_planks";
        //$$         haveOfType = birchPlanks;
        //$$         matchingLogs = birchLogs;
        //$$     } else {
        //$$         planks = "spruce_planks";
        //$$         haveOfType = sprucePlanks;
        //$$         matchingLogs = spruceLogs;
        //$$     }
        //$$     int want = haveOfType + Math.min(28, matchingLogs * 4);
        //$$     lastCraftAttemptMs.put(selfId, now);
        //$$     h.dispatchFleetCommand(selfId, "craft " + planks + " " + want);
        //$$     return;
        //$$ }
        //$$ // 2. If we have < 2 building blocks, chop real trees FIRST & pick up drops (alternating oak/birch)!
        //$$ if (totalPlanks < 2) {
        //$$     String gatherCmd = switch ((step - 1) % 4) {
        //$$         case 0 -> "mine oak_log";
        //$$         case 1 -> "pickup";
        //$$         case 2 -> "mine birch_log";
        //$$         default -> "pickup";
        //$$     };
        //$$     h.dispatchFleetCommand(selfId, gatherCmd);
        //$$     return;
        //$$ }
        //$$ // 3. We HAVE real planks/stone -> place the CLOSEST unclaimed supported bottom-up cell of town_hub_warehouse.ost!
        //$$ baritone.api.city.CitySchematicData hubData = cachedHubSchematic;
        //$$ if (hubData == null) return;
        //$$ CityLayoutPlanner.SurfacePlot hub = coord.planner().hubPlot();
        //$$ BlockPos botPos = mod.getPlayer().blockPosition();
        //$$ baritone.api.city.CitySchematicData.Cell chosen = findClosestPlaceableCell(
        //$$         mod, hubData, hub.originX, hub.originY, hub.originZ, botPos, selfId, now);
        //$$ if (chosen != null) {
        //$$     int wx = hub.originX + chosen.x();
        //$$     int wy = hub.originY + chosen.y();
        //$$     int wz = hub.originZ + chosen.z();
        //$$     lastAttemptedCellKey.put(selfId, packPos(wx, wy, wz));
        //$$     h.queuePlaceBlock(wx, wy, wz, chosen.block());
        //$$ }
        //#endif
    }

    private static long packPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFL) << 42) | (((long) y & 0xFFFFFL) << 22) | ((long) z & 0x3FFFFFL);
    }

    //#if MC >= 260000
    //$$ private static baritone.api.city.CitySchematicData.Cell findClosestPlaceableCell(
    //$$         AltoClef mod, baritone.api.city.CitySchematicData data, int ox, int oy, int oz,
    //$$         BlockPos botPos, String selfId, long now) {
    //$$     var world = mod.getWorld();
    //$$     baritone.api.city.CitySchematicData.Cell best = null;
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
    //$$         if (!st.isAir() && !st.canBeReplaced()) continue;
    //$$         if (!hasAdjacentSolid(mod, pos)) continue;
    //$$         double dSq = pos.distSqr(botPos);
    //$$         if (c.y() < bestLayer || dSq < bestDistSq) {
    //$$             bestLayer = c.y();
    //$$             bestDistSq = dSq;
    //$$             best = c;
    //$$         }
    //$$     }
    //$$     return best;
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
        //$$             // Builders, Artisans, Couriers, Alchemists & Farmers run the live gather/craft/place schematic loop in tickWorkerBuildLoop
        //$$             if (a.role() != adris.altoclef.city.CityRole.SURFACE_BUILDER
        //$$                     && a.role() != adris.altoclef.city.CityRole.ARTISAN
        //$$                     && a.role() != adris.altoclef.city.CityRole.COURIER
        //$$                     && a.role() != adris.altoclef.city.CityRole.ALCHEMIST
        //$$                     && a.role() != adris.altoclef.city.CityRole.FARMER_RANCHER) {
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

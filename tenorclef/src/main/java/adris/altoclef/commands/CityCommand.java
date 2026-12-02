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
            default -> Debug.logWarning("Usage: @city start [bots=N] [palette=survival|authentic] [origin=x,y,z] | scale <N> | status | roles | expand | stop");
        }
        finish();
    }

    private void handleStart(AltoClef mod, List<String> extras) {
        int bots = Math.max(1, currentFleetCount());
        CityDistrictSpec.Palette palette = CityDistrictSpec.Palette.SURVIVAL;
        BlockPos playerPos = mod.getPlayer() != null ? mod.getPlayer().getBlockPos() : new BlockPos(0, 64, 0);
        int ox = playerPos.getX();
        int oy = playerPos.getY();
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

        String dim = WorldHelper.getCurrentDimension().name().toLowerCase(Locale.ROOT);
        CityCoordinator coord = new CityCoordinator(
                ox, oy, oz, bots, palette, dim, new CityBackpressure(), CityLayoutPlanner.HazardProbe.ALWAYS_SAFE);
        activeCoordinator = coord;

        exportInitialBlueprints(coord);
        List<String> roster = currentFleetRoster(mod);
        List<CityCoordinator.BotAssignment> assigned = coord.syncBots(roster, System.currentTimeMillis());
        applyKeepLightAndPublish(coord, assigned);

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
            applyKeepLightAndPublish(coord, assigned);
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
        applyKeepLightAndPublish(coord, assigned);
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
        applyKeepLightAndPublish(coord, assigned);
        Debug.logMessage("CITY " + res);
    }

    private void handleStop(AltoClef mod) {
        CityCoordinator coord = activeCoordinator;
        if (coord == null) {
            Debug.logMessage("CITY: already stopped");
            return;
        }
        coord.stop();
        publishTelemetryIfHeadless(coord.toTelemetryJson());
        Debug.logMessage("CITY stopped; all region/chest leases released.");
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

    private static void applyKeepLightAndPublish(CityCoordinator coord, List<CityCoordinator.BotAssignment> assigned) {
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost h = BotClientBridge.hostOrNull();
        //$$ if (h != null) {
        //$$     String selfId = h.botId();
        //$$     for (CityCoordinator.BotAssignment a : assigned) {
        //$$         if (a.botId().equals(selfId)) {
        //$$             h.setKeepLight(a.keepLightRequired());
        //$$         }
        //$$     }
        //$$     h.publishCityTelemetry(coord.toTelemetryJson());
        //$$ }
        //#endif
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

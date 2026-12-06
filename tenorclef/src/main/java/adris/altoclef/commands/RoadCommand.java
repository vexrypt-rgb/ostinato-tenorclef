package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.StringReader;
import adris.altoclef.commandsystem.args.Arg;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.replenish.NamedChestRegistry;
import adris.altoclef.tasks.road.RoadBuildTask;
import adris.altoclef.tasks.road.RoadSupplyPlanner;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.trackers.storage.ContainerType;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Block;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * {@code @road} high-level TenorClef command delegating terrain survey, graded alignment/network planning,
 * construction, and verification strictly through {@code baritone.api.process.IRoadProcess}, while owning
 * supply-chest registration ({@link NamedChestRegistry}) and automatic mid-build material replenishment
 * ({@link RoadBuildTask}).
 * <pre>
 * @road chest supply 4 64 -2
 * @road plan hall hilltop village protect=10,-4:20,4 budget=48
 * @road preview
 * @road accept [supply=supply]
 * @road build hall hilltop village protect=10,-4:20,4 budget=48 supply=supply
 * @road verify
 * @road status
 * @road cancel
 * </pre>
 */
public class RoadCommand extends Command {

    public RoadCommand() {
        super("road", "Plan, preview, build, restock, and verify graded 2-wide terrain roads and networks via Ostinato.",
                new StringArg("action", "status"),
                new RestStringArg("args", ""));
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        String action = parser.get(String.class);
        String rest = parser.get(String.class);
        String sub = action == null ? "status" : action.trim().toLowerCase(Locale.ROOT);
        NamedChestRegistry registry = NamedChestRegistry.defaultRegistry();

        if ("chest".equals(sub)) {
            handleRegisterChest(mod, registry, rest);
            finish();
            return;
        }
        if ("chests".equals(sub)) {
            handleListChests(registry);
            finish();
            return;
        }

        //#if MC < 260000
        Debug.logWarning("@road is only supported on Minecraft 26.3 with Ostinato IRoadProcess.");
        finish();
        //#else
        //$$ baritone.api.process.IRoadProcess road = mod.getClientBaritone().getRoadProcess();
        //$$ if (road == null) {
        //$$     Debug.logWarning("Ostinato road process is not available.");
        //$$     finish();
        //$$     return;
        //$$ }
        //$$ RoadSupplyPlanner.ParsedRoadArgs parsed = RoadSupplyPlanner.extractSupplyArg(rest);
        //$$ switch (sub) {
        //$$     case "plan" -> {
        //$$         logMultiline(road.plan(parsed.roadSpecArgs()));
        //$$         finish();
        //$$     }
        //$$     case "preview", "bom" -> {
        //$$         logMultiline(road.preview());
        //$$         finish();
        //$$     }
        //$$     case "accept", "confirm", "go" -> {
        //$$         if (parsed.hasSupplyChest()) {
        //$$             startManagedRoadTask(mod, registry, "", true, parsed.supplyChestRef());
        //$$             return;
        //$$         }
        //$$         logMultiline(road.accept());
        //$$         finish();
        //$$     }
        //$$     case "build" -> {
        //$$         if (parsed.hasSupplyChest()) {
        //$$             startManagedRoadTask(mod, registry, parsed.roadSpecArgs(), false, parsed.supplyChestRef());
        //$$             return;
        //$$         }
        //$$         logMultiline(road.planAndBuild(parsed.roadSpecArgs()));
        //$$         finish();
        //$$     }
        //$$     case "verify", "check" -> {
        //$$         logMultiline(road.verify());
        //$$         finish();
        //$$     }
        //$$     case "status" -> {
        //$$         logMultiline(road.status());
        //$$         finish();
        //$$     }
        //$$     case "cancel", "stop" -> {
        //$$         Task cur = mod.getUserTaskChain().getCurrentTask();
        //$$         if (cur instanceof RoadBuildTask rbt) {
        //$$             rbt.requestCancel();
        //$$             mod.getUserTaskChain().cancel(mod);
        //$$         }
        //$$         logMultiline(road.cancel());
        //$$         finish();
        //$$     }
        //$$     default -> {
        //$$         Debug.logMessage("Usage: @road chest|chests|plan|preview|accept|build|verify|status|cancel ...");
        //$$         finish();
        //$$     }
        //$$ }
        //#endif
    }

    private void startManagedRoadTask(AltoClef mod,
                                      NamedChestRegistry registry,
                                      String roadSpecArgs,
                                      boolean acceptExistingPlan,
                                      String supplyRef) {
        BlockPos chestPos;
        Dimension dim = WorldHelper.getCurrentDimension();
        String chestName = supplyRef;
        int[] coords = RoadSupplyPlanner.tryParseCoords3(supplyRef);
        if (coords != null) {
            chestPos = new BlockPos(coords[0], coords[1], coords[2]);
        } else {
            Optional<NamedChestRegistry.NamedChest> resolved = registry.resolve(mod, supplyRef);
            if (resolved.isEmpty()) {
                Debug.logWarning("ROAD: unknown supply chest '" + supplyRef
                        + "' (register via '@road chest " + supplyRef + " <x> <y> <z>' or pass x,y,z)");
                finish();
                return;
            }
            chestPos = resolved.get().pos();
            dim = resolved.get().dimension();
            chestName = resolved.get().name();
        }
        RoadBuildTask task = new RoadBuildTask(roadSpecArgs, acceptExistingPlan, chestName, chestPos, dim);
        mod.runUserTask(task, this::finish);
    }

    private void handleRegisterChest(AltoClef mod, NamedChestRegistry registry, String rest) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            Debug.logWarning("ROAD: not in a world");
            return;
        }
        String[] parts = rest == null ? new String[0] : rest.trim().split("\\s+");
        if (parts.length == 0 || parts[0].isBlank()) {
            Debug.logWarning("Usage: @road chest <name> [<x> <y> <z> | <x,y,z>]");
            return;
        }
        String name = parts[0].trim();
        BlockPos pos;
        if (parts.length == 2) {
            int[] c = RoadSupplyPlanner.tryParseCoords3(parts[1]);
            if (c == null) {
                Debug.logWarning("ROAD: invalid coordinates '" + parts[1] + "'");
                return;
            }
            pos = new BlockPos(c[0], c[1], c[2]);
        } else if (parts.length >= 4) {
            try {
                pos = new BlockPos(Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
            } catch (NumberFormatException e) {
                Debug.logWarning("ROAD: invalid coordinates in '" + rest + "'");
                return;
            }
        } else {
            HitResult hit = BotClientBridge.crosshairTarget();
            if (hit instanceof BlockHitResult bhr) {
                pos = bhr.getBlockPos();
            } else {
                Debug.logWarning("ROAD: look at a chest or pass coordinates: @road chest " + name + " <x> <y> <z>");
                return;
            }
        }
        if (mod.getChunkTracker().isChunkLoaded(pos)) {
            Block block = mod.getWorld().getBlockState(pos).getBlock();
            if (ContainerType.getFromBlock(block) == ContainerType.EMPTY) {
                Debug.logWarning("ROAD: block at " + pos.toShortString() + " is not a storage container");
                return;
            }
        }
        Dimension dim = WorldHelper.getCurrentDimension();
        registry.register(name, dim, pos);
        Debug.logMessage("ROAD: registered supply chest '" + name + "' at " + pos.toShortString() + " (" + dim + ")");
    }

    private void handleListChests(NamedChestRegistry registry) {
        Map<String, NamedChestRegistry.NamedChest> all = registry.all();
        if (all.isEmpty()) {
            Debug.logMessage("ROAD: no named supply chests registered.");
            return;
        }
        StringBuilder sb = new StringBuilder("ROAD chests: ");
        int i = 0;
        for (NamedChestRegistry.NamedChest nc : all.values()) {
            if (i++ > 0) sb.append(", ");
            sb.append(nc.describe());
        }
        Debug.logMessage(sb.toString());
    }

    private static void logMultiline(String out) {
        if (out == null || out.isEmpty()) return;
        for (String line : out.split("\n")) {
            Debug.logMessage(line);
        }
    }

    private static final class RestStringArg extends Arg<String> {
        RestStringArg(String name, String defaultValue) {
            super(name, defaultValue);
        }

        @Override
        public Stream<String> getSuggestions(StringReader reader) {
            return Stream.empty();
        }

        @Override
        protected StringParser<String> getParser() {
            return reader -> {
                StringBuilder sb = new StringBuilder();
                while (reader.hasNext()) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(reader.next());
                }
                return sb.toString();
            };
        }

        @Override
        public String getTypeName() {
            return "RoadArgs";
        }

        @Override
        public Class<String> getType() {
            return String.class;
        }
    }
}

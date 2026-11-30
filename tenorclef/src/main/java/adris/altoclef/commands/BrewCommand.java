package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.brewing.BrewPotionTask;
import adris.altoclef.tasks.brewing.BrewRequest;
import adris.altoclef.tasks.brewing.BrewRequestParser;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Blocks;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Normal player command entry point for potion brewing:
 * <ul>
 *     <li>{@code @brew <potion> [count] [+ <potion> [count] ...] [at <x> <y> <z>] [radius=<r>]}, e.g.
 *         {@code @brew splash healing II 3 + extended fire_resistance 3}</li>
 *     <li>{@code @brew status}</li>
 *     <li>{@code @brew stop}</li>
 * </ul>
 * The request is validated against the 26.3 brewing graph before anything starts; an impossible potion is
 * reported with the rule it breaks and no ingredient is touched.
 */
public class BrewCommand extends Command {

    private static final int MAX_ARGS = 32;

    private static volatile String lastReport = "";

    public BrewCommand() {
        super("brew",
                "Brew any standard 26.3 potion (extended, strong, splash, lingering) from supplies beside a brewing stand (e.g. @brew splash healing II 3)",
                buildOptionalArgs());
    }

    private static StringArg[] buildOptionalArgs() {
        StringArg[] args = new StringArg[MAX_ARGS];
        for (int i = 0; i < MAX_ARGS; i++) {
            args[i] = new StringArg("arg" + (i + 1), "");
        }
        return args;
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < MAX_ARGS; i++) {
            String tok = parser.get(String.class);
            if (tok == null || tok.isBlank()) {
                break;
            }
            tokens.add(tok.trim());
        }

        BrewRequestParser.ParsedCommand parsed;
        try {
            parsed = BrewRequestParser.parseTokens(tokens);
        } catch (IllegalArgumentException e) {
            report(true, "rejected before brewing anything: " + e.getMessage());
            finish();
            return;
        }

        switch (parsed.action()) {
            case STATUS -> {
                handleStatus(mod);
                finish();
            }
            case STOP -> {
                handleStop(mod);
                finish();
            }
            case START -> handleStart(mod, parsed.request());
        }
    }

    /** The last thing this command told the player; lets fixtures and tools read back rejections. */
    public static String lastReport() {
        return lastReport;
    }

    private static void report(boolean warning, String message) {
        lastReport = message;
        if (warning) {
            Debug.logWarning("BREW: " + message);
        } else {
            Debug.logMessage("BREW: " + message);
        }
    }

    private void handleStatus(AltoClef mod) {
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current instanceof BrewPotionTask task) {
            report(false, task.getStatusLine());
        } else {
            report(false, "idle (no active brewing task)");
        }
    }

    private void handleStop(AltoClef mod) {
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current instanceof BrewPotionTask task) {
            task.requestCancel();
            mod.cancelUserTask();
            report(false, "stopped (" + task.getOutcome() + ")");
        } else {
            report(false, "no active brewing task to stop");
        }
    }

    private void handleStart(AltoClef mod, BrewRequest request) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            report(true, "not in a world");
            finish();
            return;
        }
        BlockPos standPos = resolveBrewingStand(mod, request.hasExplicitStandPos(), request.standX(), request.standY(), request.standZ());
        if (standPos == null) {
            report(true, "no reachable brewing stand found nearby (look at a brewing stand or pass 'at <x> <y> <z>')");
            finish();
            return;
        }
        BrewPotionTask task = new BrewPotionTask(request, standPos);
        report(false, "starting " + request.describe() + " at stand " + standPos.toShortString());
        mod.runUserTask(task, this::finish);
    }

    /** The stand given by coordinates, else the one looked at, else the nearest reachable one; {@code null} when none. */
    public static BlockPos resolveBrewingStand(AltoClef mod, boolean hasExplicitPos, int x, int y, int z) {
        if (hasExplicitPos) {
            return new BlockPos(x, y, z);
        }
        // Prefer a brewing stand the player is directly looking at ("this brewing stand").
        HitResult hit = BotClientBridge.crosshairTarget();
        if (hit instanceof BlockHitResult bhr) {
            BlockPos looked = bhr.getBlockPos();
            if (mod.getChunkTracker().isChunkLoaded(looked)
                    && mod.getWorld().getBlockState(looked).getBlock() == Blocks.BREWING_STAND) {
                return looked.toImmutable();
            }
        }
        // Otherwise locate the nearest reachable brewing stand around the player.
        Optional<BlockPos> nearest = mod.getBlockScanner().getNearestBlock(
                mod.getPlayer().getPos(), WorldHelper::canReach, Blocks.BREWING_STAND);
        if (nearest.isPresent()) {
            return nearest.get().toImmutable();
        }
        // Fallback: direct local scan within 16 blocks in case block scanner has not indexed it yet.
        BlockPos center = mod.getPlayer().getBlockPos();
        BlockPos best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (int dx = -16; dx <= 16; dx++) {
            for (int dy = -6; dy <= 6; dy++) {
                for (int dz = -16; dz <= 16; dz++) {
                    BlockPos p = center.add(dx, dy, dz);
                    if (!mod.getChunkTracker().isChunkLoaded(p)) continue;
                    if (mod.getWorld().getBlockState(p).getBlock() == Blocks.BREWING_STAND) {
                        double d2 = p.getSquaredDistance(center);
                        if (d2 < bestDistSq) {
                            bestDistSq = d2;
                            best = p.toImmutable();
                        }
                    }
                }
            }
        }
        return best;
    }
}

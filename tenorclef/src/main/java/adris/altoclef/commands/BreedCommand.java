package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.tasks.husbandry.AnimalSpecies;
import adris.altoclef.tasks.husbandry.BreedCowsTask;
import adris.altoclef.tasks.husbandry.HusbandryRequest;
import adris.altoclef.tasks.husbandry.HusbandryRequestParser;
import adris.altoclef.tasks.husbandry.PenBounds;
import adris.altoclef.tasks.husbandry.PenDetector;
import adris.altoclef.tasks.husbandry.PenHusbandryTask;
import adris.altoclef.tasksystem.Task;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Normal player command entry point for animal husbandry:
 * <ul>
 *     <li>{@code @breed [cows|sheep|pigs|chickens] <targetCount> [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @breed maintain <species> <cap> [floor <n>] [lead <k>] [at ... | box ...]}</li>
 *     <li>{@code @breed cull <species> <cap> [floor <n>] [at ... | box ...]}</li>
 *     <li>{@code @breed lead <species> <count> [at ... | box ...]}</li>
 *     <li>{@code @breed tempt <species> <count> [at ... | box ...]}</li>
 *     <li>{@code @breed status}</li>
 *     <li>{@code @breed stop}</li>
 * </ul>
 */
public class BreedCommand extends Command {

    private static final int MAX_ARGS = 12;

    public BreedCommand() {
        super("breed",
                "Manage farm animals in a fenced pen (cows, sheep, pigs, chickens: grow, maintain, cull, lead/tempt)",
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

        HusbandryRequestParser.ParsedCommand parsed;
        try {
            parsed = HusbandryRequestParser.parseTokens(tokens);
        } catch (IllegalArgumentException e) {
            Debug.logWarning("BREED: " + e.getMessage());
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

    private void handleStatus(AltoClef mod) {
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current instanceof BreedCowsTask task) {
            Debug.logMessage("BREED: " + task.getStatusLine());
        } else if (current instanceof PenHusbandryTask task) {
            Debug.logMessage("BREED: " + task.getStatusLine());
        } else {
            Debug.logMessage("BREED: idle (no active husbandry task)");
        }
    }

    private void handleStop(AltoClef mod) {
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current instanceof BreedCowsTask task) {
            task.requestCancel();
            mod.cancelUserTask();
            Debug.logMessage("BREED: stopped (" + task.getOutcome() + ")");
        } else if (current instanceof PenHusbandryTask task) {
            task.requestCancel();
            mod.cancelUserTask();
            Debug.logMessage("BREED: stopped (" + task.getOutcome() + ")");
        } else {
            Debug.logMessage("BREED: no active husbandry task to stop");
        }
    }

    private void handleStart(AltoClef mod, HusbandryRequest request) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            Debug.logWarning("BREED: not in a world");
            finish();
            return;
        }

        PenBounds pen = resolvePen(mod, request);
        if (pen == null) {
            Debug.logWarning("BREED: no enclosed fenced pen found nearby (look at the pen, stand inside/beside it, or pass 'at <x> <y> <z>' / 'box ...')");
            finish();
            return;
        }

        // Preserve Phase 6.1 BreedCowsTask entry point for plain cow-grow requests; use PenHusbandryTask for Wave 2 features.
        Task task;
        if (request.mode() == HusbandryRequest.Mode.GROW && request.animalSpecies() == AnimalSpecies.COW) {
            task = new BreedCowsTask(request, pen);
        } else {
            task = new PenHusbandryTask(request, pen);
        }
        Debug.logMessage("BREED: starting " + request.describe() + " in pen " + pen.describe());
        mod.runUserTask(task, this::finish);
    }

    private static PenBounds resolvePen(AltoClef mod, HusbandryRequest request) {
        if (request.hasExplicitBox()) {
            return PenDetector.fromExplicitBox(mod,
                    request.minX(), request.minY(), request.minZ(),
                    request.maxX(), request.maxY(), request.maxZ());
        }
        if (request.hasExplicitSeedPos()) {
            BlockPos seed = new BlockPos(request.seedX(), request.seedY(), request.seedZ());
            return PenDetector.detectAround(mod, seed).orElse(null);
        }
        return RanchCommand.resolvePenFromPlayerContext(mod, request.animalSpecies());
    }
}

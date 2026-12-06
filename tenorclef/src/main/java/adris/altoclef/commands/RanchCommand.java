package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.husbandry.AnimalSpecies;
import adris.altoclef.tasks.husbandry.HusbandryRequest;
import adris.altoclef.tasks.husbandry.HusbandrySpeciesHelper;
import adris.altoclef.tasks.husbandry.PenBounds;
import adris.altoclef.tasks.husbandry.PenDetector;
import adris.altoclef.tasks.husbandry.PenHusbandryTask;
import adris.altoclef.tasks.husbandry.RanchCommandParser;
import adris.altoclef.tasks.husbandry.RanchPenAssignment;
import adris.altoclef.tasks.husbandry.RanchRoleService;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Normal player command entry point for multi-pen recurring ranch management:
 * <ul>
 *     <li>{@code @ranch add <species> <cap> [floor <n>] [lead <k>] [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @ranch lead <species> <count> [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @ranch start [interval <seconds>] [chest <x> <y> <z>]}</li>
 *     <li>{@code @ranch cycle}</li>
 *     <li>{@code @ranch status}</li>
 *     <li>{@code @ranch stop}</li>
 *     <li>{@code @ranch clear}</li>
 * </ul>
 */
public class RanchCommand extends Command {

    private static final int MAX_ARGS = 14;

    public RanchCommand() {
        super("ranch",
                "Manage recurring multi-pen animal husbandry (transport, breeding, culling, and RTS rancher role)",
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

        RanchCommandParser.ParsedCommand parsed;
        try {
            parsed = RanchCommandParser.parseTokens(tokens);
        } catch (IllegalArgumentException e) {
            Debug.logWarning("RANCH: " + e.getMessage());
            finish();
            return;
        }

        RanchRoleService service = RanchRoleService.get();
        switch (parsed.action()) {
            case STATUS -> {
                Debug.logMessage(service.detailedStatus());
                finish();
            }
            case STOP -> {
                Debug.logMessage("RANCH: " + service.stopRole(mod));
                finish();
            }
            case CLEAR -> {
                Debug.logMessage("RANCH: " + service.clearAll(mod));
                finish();
            }
            case ADD_PEN -> {
                handleAddPen(mod, service, parsed.penSpec());
                finish();
            }
            case START -> {
                Debug.logMessage("RANCH: " + service.startRole(mod, parsed.startSpec()));
                finish();
            }
            case CYCLE -> {
                if (service.runImmediateCycle(mod)) {
                    Debug.logMessage("RANCH: started bounded cycle across " + service.activePenCount() + " pen(s)");
                } else {
                    Debug.logWarning("RANCH: cannot start cycle (no assigned pens or cycle already running)");
                }
                finish();
            }
            case ONE_SHOT_LEAD -> handleOneShotLead(mod, parsed.penSpec());
        }
    }

    private void handleAddPen(AltoClef mod, RanchRoleService service, RanchCommandParser.PenSpec spec) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            Debug.logWarning("RANCH: not in a world");
            return;
        }
        PenBounds pen = resolvePen(mod, spec);
        if (pen == null) {
            Debug.logWarning("RANCH: no enclosed fenced pen found for " + spec.species().plural()
                    + " (look at pen, stand in/beside it, or pass 'at <x> <y> <z>' / 'box ...')");
            return;
        }
        RanchPenAssignment assigned = service.addPen(spec, pen);
        Debug.logMessage("RANCH: assigned pen " + assigned.describe()
                + " (total assigned pens: " + service.activePenCount() + ")");
    }

    private void handleOneShotLead(AltoClef mod, RanchCommandParser.PenSpec spec) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            Debug.logWarning("RANCH: not in a world");
            finish();
            return;
        }
        PenBounds pen = resolvePen(mod, spec);
        if (pen == null) {
            Debug.logWarning("RANCH: no enclosed fenced pen found for leading " + spec.species().plural());
            finish();
            return;
        }
        HusbandryRequest req = HusbandryRequest.transport(spec.species(), spec.leadCount(), spec.transportMode());
        PenHusbandryTask task = new PenHusbandryTask(req, pen);
        Debug.logMessage("RANCH: starting " + req.describe() + " in pen " + pen.describe());
        mod.runUserTask(task, this::finish);
    }

    private static PenBounds resolvePen(AltoClef mod, RanchCommandParser.PenSpec spec) {
        if (spec.hasBox()) {
            return PenDetector.fromExplicitBox(mod,
                    spec.minX(), spec.minY(), spec.minZ(),
                    spec.maxX(), spec.maxY(), spec.maxZ());
        }
        if (spec.hasSeed()) {
            return PenDetector.detectAround(mod, new BlockPos(spec.seedX(), spec.seedY(), spec.seedZ())).orElse(null);
        }
        return resolvePenFromPlayerContext(mod, spec.species());
    }

    public static PenBounds resolvePenFromPlayerContext(AltoClef mod, AnimalSpecies species) {
        HitResult hit = BotClientBridge.crosshairTarget();
        if (hit instanceof BlockHitResult bhr) {
            Optional<PenBounds> lookedPen = PenDetector.detectAround(mod, bhr.getBlockPos());
            if (lookedPen.isPresent()) {
                return lookedPen.get();
            }
            Optional<PenBounds> aboveLooked = PenDetector.detectAround(mod, bhr.getBlockPos().up());
            if (aboveLooked.isPresent()) {
                return aboveLooked.get();
            }
        }
        Optional<PenBounds> playerPen = PenDetector.detectAround(mod, mod.getPlayer().getBlockPos());
        if (playerPen.isPresent()) {
            return playerPen.get();
        }
        Entity nearest = HusbandrySpeciesHelper.findNearestSpeciesEntity(mod, species, 16.0);
        if (nearest != null) {
            Optional<PenBounds> animalPen = PenDetector.detectAround(mod, nearest.getBlockPos());
            if (animalPen.isPresent()) {
                return animalPen.get();
            }
        }
        return null;
    }
}

package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.swarm.Assignment;
import adris.altoclef.swarm.Capability;
import adris.altoclef.swarm.Objective;
import adris.altoclef.swarm.SwarmAdapter;
import adris.altoclef.swarm.SwarmCoordinator;
import adris.altoclef.swarm.SwarmLedger;
import adris.altoclef.swarm.SwarmRuntime;
import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;

import java.util.EnumSet;
import java.util.Set;

/**
 * {@code @swarm} drives TenorClef's Swarm Coordinator and Ostinato's swarm link.
 */
public class SwarmCommand extends Command {

    public SwarmCommand() {
        super("swarm", "Drive the Swarm coordinator and Ostinato swarm link",
                new StringArg("sub", "status"),
                new StringArg("arg1", ""),
                new StringArg("arg2", ""),
                new StringArg("arg3", ""),
                new StringArg("arg4", ""),
                new StringArg("arg5", ""),
                new StringArg("arg6", ""),
                new StringArg("arg7", ""));
    }

    /**
     * {@code @swarm survey}: scouts that joined this leader survey the marked area; the leader hands out bounded regions,
     * merges what each scout's client actually loaded, takes back claims of scouts that vanish or stall, and shows exactly
     * what is claimed, observed, unknown or unreachable.
     */
    private static void survey(AltoClef mod, String[] p) {
        SwarmCoordinator leader = SwarmRuntime.leader();
        if (leader == null) {
            Debug.logWarning("SWARM not leading (run @swarm lead first)");
            return;
        }
        adris.altoclef.swarm.survey.SurveyCommandSpec.Request req;
        try {
            req = adris.altoclef.swarm.survey.SurveyCommandSpec.parse(p);
        } catch (IllegalArgumentException e) {
            Debug.logWarning("SWARM " + e.getMessage());
            return;
        }
        long now = System.currentTimeMillis();
        switch (req.action()) {
            case START -> {
                int[] c = req.corners();
                if (c == null) {
                    baritone.api.selection.ISelection[] marked = mod.getClientBaritone().getSelectionManager().getSelections();
                    if (marked.length != 1) {
                        Debug.logWarning("SWARM mark exactly one area first (#sel pos1 / pos2), or give x1 z1 x2 z2 (marked: " + marked.length + ")");
                        return;
                    }
                    c = new int[]{marked[0].pos1().x, marked[0].pos1().z, marked[0].pos2().x, marked[0].pos2().z};
                }
                adris.altoclef.swarm.survey.SurveyArea area = adris.altoclef.swarm.survey.SurveyArea.fromBlocks(
                        adris.altoclef.util.helpers.WorldHelper.getCurrentDimension().name(), c[0], c[1], c[2], c[3]);
                try {
                    adris.altoclef.swarm.survey.SurveyBoard b = leader.startSurvey(area, now);
                    Debug.logMessage("SWARM survey " + b.id() + " started: " + area + " as " + b.regionCount()
                            + " regions; scouts: " + leader.agents().stream().filter(a -> !a.lifecycle().isGone()
                            && a.capabilities().contains(Capability.CAN_SCOUT)).count() + " (@swarm survey status)");
                } catch (IllegalArgumentException | IllegalStateException e) {
                    Debug.logWarning("SWARM survey refused: " + e.getMessage());
                }
            }
            case STATUS -> {
                adris.altoclef.swarm.survey.SurveyBoard b = pickSurvey(leader, req.surveyId());
                if (b == null) {
                    Debug.logMessage("SWARM no survey" + (req.surveyId() == null ? "" : " " + req.surveyId()));
                    return;
                }
                for (String line : b.describe()) Debug.logMessage("SWARM " + line);
                Debug.logMessage("SWARM " + b.metrics().summary());
            }
            case STOP -> {
                adris.altoclef.swarm.survey.SurveyBoard b = pickSurvey(leader, req.surveyId());
                boolean stopped = b != null && leader.stopSurvey(b.id(), now);
                Debug.logMessage(stopped ? "SWARM survey " + b.id() + " stopped; observed chunks are kept" : "SWARM no running survey to stop");
            }
            case CORRIDOR -> {
                int[] c = req.corners();
                if (c == null) {
                    baritone.api.selection.ISelection[] marked = mod.getClientBaritone().getSelectionManager().getSelections();
                    if (marked.length != 1) {
                        Debug.logWarning("SWARM mark one area (#sel pos1 / pos2) or give x1 z1 x2 z2 [hw]");
                        return;
                    }
                    c = new int[]{marked[0].pos1().x, marked[0].pos1().z, marked[0].pos2().x, marked[0].pos2().z};
                }
                String dim = adris.altoclef.util.helpers.WorldHelper.getCurrentDimension().name();
                try {
                    adris.altoclef.swarm.survey.CorridorFootprint fp = adris.altoclef.swarm.survey.CorridorFootprint.fromLine(
                            dim, "corridor", c[0], c[1], c[2], c[3], req.halfWidth());
                    adris.altoclef.swarm.survey.CorridorJob job = leader.requestCorridorScout(fp, now);
                    Debug.logMessage("SWARM corridor scout " + job.id() + " started on " + job.surveyId()
                            + ": " + fp + " (@swarm corridor status " + job.id() + ")");
                } catch (IllegalArgumentException | IllegalStateException e) {
                    Debug.logWarning("SWARM corridor scout refused: " + e.getMessage());
                }
            }
            case MODE -> {
                boolean bid = "bidding".equals(req.mode());
                leader.setDistributedBidding(bid);
                Debug.logMessage("SWARM survey scheduling mode = " + (bid ? "distributed-bidding" : "central-scheduler"));
            }
        }
    }

    /**
     * {@code @swarm corridor [x1 z1 x2 z2 [hw]] | status [id]}: launches construction-integrated corridor scouting
     * + {@code CAN_BUILD} builder coordination, or prints verified/unlocked/unreachable pocket status.
     */
    private static void corridor(AltoClef mod, String[] p) {
        SwarmCoordinator leader = SwarmRuntime.leader();
        if (leader == null) {
            Debug.logWarning("SWARM not leading (run @swarm lead first)");
            return;
        }
        long now = System.currentTimeMillis();
        if (p.length >= 2 && "status".equalsIgnoreCase(p[1])) {
            String id = p.length >= 3 ? p[2] : null;
            adris.altoclef.swarm.survey.CorridorJob job = pickCorridor(leader, id);
            if (job == null) {
                Debug.logMessage("SWARM no corridor" + (id == null ? "" : " " + id));
                return;
            }
            for (String line : job.describe()) Debug.logMessage("SWARM " + line);
            return;
        }
        int[] c = null;
        int hw = 8;
        if (p.length == 1) {
            baritone.api.selection.ISelection[] marked = mod.getClientBaritone().getSelectionManager().getSelections();
            if (marked.length != 1) {
                Debug.logWarning("SWARM mark one area (#sel pos1 / pos2) or use @swarm corridor x1 z1 x2 z2 [hw]");
                return;
            }
            c = new int[]{marked[0].pos1().x, marked[0].pos1().z, marked[0].pos2().x, marked[0].pos2().z};
        } else if (p.length == 5 || p.length == 6) {
            c = new int[4];
            try {
                for (int i = 0; i < 4; i++) c[i] = Integer.parseInt(p[i + 1]);
                if (p.length == 6) hw = Math.max(0, Integer.parseInt(p[5]));
            } catch (NumberFormatException e) {
                Debug.logWarning("SWARM @swarm corridor [x1 z1 x2 z2 [hw]] | status [id]");
                return;
            }
        } else {
            Debug.logWarning("SWARM @swarm corridor [x1 z1 x2 z2 [hw]] | status [id]");
            return;
        }
        String dim = adris.altoclef.util.helpers.WorldHelper.getCurrentDimension().name();
        try {
            adris.altoclef.swarm.survey.CorridorFootprint fp = adris.altoclef.swarm.survey.CorridorFootprint.fromLine(
                    dim, "corridor", c[0], c[1], c[2], c[3], hw);
            adris.altoclef.swarm.survey.CorridorJob job = leader.startCorridorBuild(fp, "", now);
            Debug.logMessage("SWARM corridor build " + job.id() + " started (survey " + job.surveyId()
                    + ", builder " + job.builderAssignmentId() + "): " + fp);
        } catch (IllegalArgumentException | IllegalStateException e) {
            Debug.logWarning("SWARM corridor refused: " + e.getMessage());
        }
    }

    private static adris.altoclef.swarm.survey.CorridorJob pickCorridor(SwarmCoordinator leader, String id) {
        if (id != null) return leader.corridor(id);
        java.util.List<adris.altoclef.swarm.survey.CorridorJob> all = leader.corridors();
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }

    private static adris.altoclef.swarm.survey.SurveyBoard pickSurvey(SwarmCoordinator leader, String id) {
        if (id != null) return leader.survey(id);
        java.util.List<adris.altoclef.swarm.survey.SurveyBoard> all = leader.surveys();
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }

    private static adris.altoclef.swarm.spawnproof.SpawnProofBoard pickSpawnProof(SwarmCoordinator leader, String id) {
        if (id != null) return leader.spawnProof(id);
        java.util.List<adris.altoclef.swarm.spawnproof.SpawnProofBoard> all = leader.spawnProofs();
        return all.isEmpty() ? null : all.get(all.size() - 1);
    }

    /**
     * {@code @swarm spawnproof [x1 y1 z1 x2 y2 z2] | status [id] | report [id] | stop [id]}:
     * computes a base-wide minimum-torch plan through Ostinato's {@code ISpawnProofProcess}, partitions the base
     * selection into non-overlapping sub-regions with leases, coordinates joined bots, reassigns unfinished regions
     * on disconnect or torch depletion, and prints one merged verification report.
     */
    private static void spawnProof(AltoClef mod, String[] p) {
        SwarmCoordinator leader = SwarmRuntime.leader();
        if (leader == null) {
            Debug.logWarning("SWARM not leading (run @swarm lead first)");
            return;
        }
        adris.altoclef.swarm.spawnproof.SpawnProofCommandSpec.Request req;
        try {
            req = adris.altoclef.swarm.spawnproof.SpawnProofCommandSpec.parse(p);
        } catch (IllegalArgumentException e) {
            Debug.logWarning("SWARM " + e.getMessage());
            return;
        }
        long now = System.currentTimeMillis();
        switch (req.action()) {
            case START -> {
                adris.altoclef.swarm.spawnproof.SpawnProofBox box = req.explicitBox();
                if (box == null) {
                    baritone.api.selection.ISelection[] marked = mod.getClientBaritone().getSelectionManager().getSelections();
                    if (marked.length != 1) {
                        Debug.logWarning("SWARM mark exactly one base selection first (#sel pos1 / pos2), or pass x1 y1 z1 x2 y2 z2 (marked: " + marked.length + ")");
                        return;
                    }
                    baritone.api.utils.BetterBlockPos min = marked[0].min();
                    baritone.api.utils.BetterBlockPos max = marked[0].max();
                    box = adris.altoclef.swarm.spawnproof.SpawnProofBox.of(min.x, min.y, min.z, max.x, max.y, max.z);
                }
                String dim = adris.altoclef.util.helpers.WorldHelper.getCurrentDimension().name();
                adris.altoclef.swarm.spawnproof.SpawnProofBoard.BasePlan basePlan = buildBasePlan(mod, box);
                int liveBuilders = (int) leader.agents().stream()
                        .filter(a -> !a.lifecycle().isGone() && a.capabilities().contains(Capability.CAN_BUILD))
                        .count();
                int parts = Math.max(1, liveBuilders);
                try {
                    adris.altoclef.swarm.spawnproof.SpawnProofBoard b = leader.startSpawnProof(dim, box, basePlan, parts, now);
                    Debug.logMessage("SWARM spawnproof " + b.id() + " started for " + box.describe()
                            + " as " + b.regionCount() + " non-overlapping sub-region(s), builders=" + liveBuilders
                            + (basePlan.plannedTorchesXYZ() != null ? ", base-wide plan=" + (basePlan.plannedTorchesXYZ().length / 3) + " torch(es)" : "")
                            + " (@swarm spawnproof status | report)");
                } catch (IllegalArgumentException | IllegalStateException e) {
                    Debug.logWarning("SWARM spawnproof refused: " + e.getMessage());
                }
            }
            case STATUS -> {
                adris.altoclef.swarm.spawnproof.SpawnProofBoard b = pickSpawnProof(leader, req.jobId());
                if (b == null) {
                    Debug.logMessage("SWARM no spawnproof job" + (req.jobId() == null ? "" : " " + req.jobId()));
                    return;
                }
                for (String line : b.statusLines(now)) Debug.logMessage("SWARM " + line);
            }
            case REPORT -> {
                adris.altoclef.swarm.spawnproof.SpawnProofBoard b = pickSpawnProof(leader, req.jobId());
                if (b == null) {
                    Debug.logMessage("SWARM no spawnproof job" + (req.jobId() == null ? "" : " " + req.jobId()));
                    return;
                }
                for (String line : b.mergedReport(now).format().split("\n")) Debug.logMessage("SWARM " + line);
            }
            case STOP -> {
                adris.altoclef.swarm.spawnproof.SpawnProofBoard b = pickSpawnProof(leader, req.jobId());
                boolean stopped = b != null && leader.stopSpawnProof(b.id(), now);
                Debug.logMessage(stopped ? "SWARM spawnproof " + b.id() + " stopped; all sub-region leases released"
                        : "SWARM no running spawnproof job to stop");
            }
        }
    }

    private static adris.altoclef.swarm.spawnproof.SpawnProofBoard.BasePlan buildBasePlan(
            AltoClef mod, adris.altoclef.swarm.spawnproof.SpawnProofBox box) {
        //#if MC < 260000
        return adris.altoclef.swarm.spawnproof.SpawnProofBoard.BasePlan.empty("MC 26.3 required for Ostinato ISpawnProofProcess");
        //#else
        //$$ baritone.api.process.ISpawnProofProcess proc = mod.getClientBaritone().getSpawnProofProcess();
        //$$ if (proc == null) {
        //$$     return adris.altoclef.swarm.spawnproof.SpawnProofBoard.BasePlan.empty("");
        //$$ }
        //$$ baritone.api.process.ISpawnProofProcess.Snapshot s = proc.surveyBox(
        //$$         box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        //$$ if (s == null || !s.ok()) {
        //$$     return adris.altoclef.swarm.spawnproof.SpawnProofBoard.BasePlan.empty(proc.ruleScope());
        //$$ }
        //$$ return new adris.altoclef.swarm.spawnproof.SpawnProofBoard.BasePlan(
        //$$         s.scope(),
        //$$         s.plannedTorchesXYZ(),
        //$$         s.darkReachableXYZ(),
        //$$         s.baselineGridTorches(),
        //$$         s.baselineGridPitch(),
        //$$         s.baselineAnchoredTorches(),
        //$$         s.baselineAnchoredPitch(),
        //$$         s.baselineNaiveTorches());
        //#endif
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        java.util.List<String> tokens = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String tok = parser.get(String.class);
            if (tok == null || tok.isBlank()) {
                break;
            }
            tokens.add(tok.trim());
        }
        String raw = tokens.isEmpty() ? "status" : String.join(" ", tokens);

        String[] p = raw.split("\\s+");
        String sub = p[0].toLowerCase();
        boolean coordOp = sub.equals("lead") || sub.equals("join") || sub.equals("leave")
                || sub.equals("acquire") || sub.equals("split") || sub.equals("jobs")
                || sub.equals("coord") || sub.equals("why") || sub.equals("local")
                || sub.equals("survey") || sub.equals("corridor") || sub.equals("spawnproof");

        if (!coordOp && !SwarmAdapter.available() && SwarmRuntime.problem() != null) {
            Debug.logWarning("SWARM " + SwarmAdapter.detail());
            finish();
            return;
        }

        switch (sub) {
            case "lead" -> {
                try {
                    SwarmRuntime.lead(mod);
                    Debug.logMessage("SWARM leading as " + SwarmRuntime.link().self());
                } catch (RuntimeException e) {
                    Debug.logWarning("SWARM lead failed: " + e.getMessage());
                }
            }
            case "join" -> {
                try {
                    Set<Capability> caps = p.length >= 2 ? Capability.decode(p[1]) : EnumSet.allOf(Capability.class);
                    if (caps.isEmpty()) caps = EnumSet.allOf(Capability.class);
                    SwarmRuntime.join(mod, caps);
                    Debug.logMessage("SWARM joined leader " + SwarmRuntime.link().leader() + " caps=" + caps);
                } catch (RuntimeException e) {
                    Debug.logWarning("SWARM join failed: " + e.getMessage());
                }
            }
            case "leave" -> {
                SwarmRuntime.leave();
                Debug.logMessage("SWARM left");
            }
            case "acquire", "split" -> {
                SwarmCoordinator leader = SwarmRuntime.leader();
                if (leader == null) {
                    Debug.logWarning("SWARM not leading (run @swarm lead first)");
                    break;
                }
                if (p.length < 2) {
                    Debug.logWarning("SWARM @swarm " + sub + " <item> [count]");
                    break;
                }
                String item = p[1];
                int count = 1;
                if (p.length >= 3) {
                    try {
                        count = Math.max(1, Integer.parseInt(p[2]));
                    } catch (NumberFormatException e) {
                        Debug.logWarning("SWARM invalid count: " + p[2]);
                        break;
                    }
                }
                Objective obj = Objective.acquire(item, count);
                if (sub.equals("split") || (p.length >= 4 && "split".equalsIgnoreCase(p[3]))) {
                    int ready = Math.max(1, (int) leader.agents().stream()
                            .filter(a -> !a.lifecycle().isGone()).count());
                    int parts = Math.min(ready, count);
                    int base = count / parts;
                    int rem = count % parts;
                    long now = System.currentTimeMillis();
                    for (int i = 0; i < parts; i++) {
                        int share = base + (i < rem ? 1 : 0);
                        if (share > 0) {
                            Objective partObj = Objective.acquire(item, share);
                            Assignment a = leader.submit(leader.create(partObj, 5, partObj.defaultCapabilities()), now);
                            Debug.logMessage("SWARM submitted " + a.id + " (" + partObj.describe() + ")");
                        }
                    }
                } else {
                    Assignment a = leader.submit(leader.create(obj, 5, EnumSet.noneOf(Capability.class)), System.currentTimeMillis());
                    Debug.logMessage("SWARM submitted " + a.id + " (" + obj.describe() + ")");
                }
            }
            case "survey" -> survey(mod, p);
            case "corridor" -> corridor(mod, p);
            case "spawnproof" -> spawnProof(mod, p);
            case "jobs", "coord" -> {
                SwarmCoordinator leader = SwarmRuntime.leader();
                if (leader != null) {
                    for (String line : leader.status()) {
                        Debug.logMessage("SWARM " + line);
                    }
                } else if (SwarmRuntime.worker() != null) {
                    Debug.logMessage("SWARM worker=" + SwarmRuntime.worker().id()
                            + " current=" + SwarmRuntime.worker().currentAssignment());
                } else {
                    Debug.logMessage("SWARM neither leading nor joined");
                }
            }
            case "why" -> {
                SwarmCoordinator leader = SwarmRuntime.leader();
                if (leader == null) {
                    Debug.logWarning("SWARM not leading");
                    break;
                }
                if (p.length >= 2) {
                    String story = leader.ledger().why(p[1]);
                    Debug.logMessage(story.isEmpty() ? "SWARM no events for " + p[1] : story);
                } else {
                    var events = leader.ledger().all();
                    int from = Math.max(0, events.size() - 10);
                    for (int i = from; i < events.size(); i++) {
                        Debug.logMessage("SWARM " + events.get(i));
                    }
                }
            }
            case "local" -> {
                SwarmCoordinator leader = SwarmRuntime.local(mod);
                if (p.length >= 2) {
                    int count = p.length >= 3 ? Math.max(1, Integer.parseInt(p[2])) : 1;
                    Objective obj = Objective.acquire(p[1], count);
                    Assignment a = leader.submit(leader.create(obj, 5, EnumSet.noneOf(Capability.class)), System.currentTimeMillis());
                    Debug.logMessage("SWARM local " + a.id + " (" + obj.describe() + ")");
                } else {
                    Debug.logMessage("SWARM local loopback ready");
                }
            }
            case "on" -> {
                SwarmAdapter.setEnabled(true);
                Debug.logMessage("SWARM on (roster=" + SwarmAdapter.getString("swarmRosterFile") + ")");
            }
            case "off" -> {
                SwarmAdapter.setEnabled(false);
                Debug.logMessage("SWARM off");
            }
            case "menu" -> {
                adris.altoclef.tasks.speedrun.testrun2.gui.T2MenuScreen.openTab(6);
            }
            case "set" -> {
                if (p.length < 3) {
                    Debug.logWarning("SWARM @swarm set <setting> <value>");
                } else {
                    String name = p[1].startsWith("swarm") ? p[1] : "swarm" + Character.toUpperCase(p[1].charAt(0)) + p[1].substring(1);
                    String err = SwarmAdapter.set(name, raw.substring(raw.indexOf(p[1]) + p[1].length()).trim());
                    Debug.logMessage(err == null ? "SWARM " + name + " = " + SwarmAdapter.getString(name) : "SWARM " + err);
                }
            }
            case "status" -> {
                SwarmCoordinator leader = SwarmRuntime.leader();
                if (leader != null) {
                    for (String line : leader.status()) {
                        Debug.logMessage("SWARM " + line);
                    }
                } else if (SwarmRuntime.worker() != null) {
                    Debug.logMessage("SWARM worker=" + SwarmRuntime.worker().id()
                            + " current=" + SwarmRuntime.worker().currentAssignment());
                }
                if (SwarmAdapter.available()) {
                    SwarmAdapter.run(raw);
                }
            }
            case "ping", "reload", "build", "stop", "spawn", "despawn", "bots" -> { // Ostinato: unified OWNER command.
                if (!SwarmAdapter.run(raw)) {
                    Debug.logWarning("SWARM '" + raw + "' was not accepted");
                }
            }
            case "send" -> {
                if (p.length < 3) {
                    Debug.logWarning("SWARM @swarm send <bot> <command...>");
                } else {
                    String command = raw.substring(raw.indexOf(p[1]) + p[1].length()).trim();
                    Debug.logMessage("SWARM " + protocolCall("submitCommand", p[1], command));
                }
            }
            case "outcome" -> {
                if (p.length < 2) {
                    Debug.logWarning("SWARM @swarm outcome <command-id>");
                } else {
                    Debug.logMessage("SWARM " + protocolCall("commandOutcome", p[1]));
                }
            }
            case "cancel" -> {
                SwarmCoordinator leader = SwarmRuntime.leader();
                if (leader != null && (p.length < 2 || leader.assignment(p[1]) != null)) {
                    long now = System.currentTimeMillis();
                    if (p.length >= 2) {
                        Debug.logMessage("SWARM cancel " + p[1] + " -> " + leader.cancel(p[1], now));
                    } else {
                        int cancelled = 0;
                        for (Assignment a : leader.assignments()) {
                            if (leader.cancel(a.id, now)) cancelled++;
                        }
                        Debug.logMessage("SWARM cancelled " + cancelled + " assignment(s)");
                    }
                } else if (p.length < 2) {
                    Debug.logWarning("SWARM @swarm cancel <command-id>");
                } else {
                    Debug.logMessage("SWARM " + protocolCall("cancelCommand", p[1]));
                }
            }
            default -> Debug.logWarning("SWARM lead|join|leave|acquire|split|survey|corridor|spawnproof|jobs|why|local|status|on|off|ping|reload|build|stop|set|menu|send|outcome|cancel|spawn|despawn|bots");
        }
        finish();
    }

    /**
     * Phase 1 methods are invoked by name so this source still compiles against a Baritone jar that
     * does not have them. When the flag is off the implementation returns without sending.
     */
    private static String protocolCall(String method, String... args) {
        try {
            IBaritone baritone = BaritoneAPI.getProvider().getPrimaryBaritone();
            if (baritone == null || baritone.getSwarm() == null) {
                return "swarm: no baritone";
            }
            Object swarm = baritone.getSwarm();
            Class<?>[] types = new Class<?>[args.length];
            for (int i = 0; i < args.length; i++) {
                types[i] = String.class;
            }
            Object result = swarm.getClass().getMethod(method, types).invoke(swarm, (Object[]) args);
            return result == null ? "" : String.valueOf(result);
        } catch (Throwable t) {
            Throwable cause = t.getCause() == null ? t : t.getCause();
            String message = cause.getMessage();
            return "swarm: " + (message == null ? cause.getClass().getSimpleName() : message);
        }
    }
}

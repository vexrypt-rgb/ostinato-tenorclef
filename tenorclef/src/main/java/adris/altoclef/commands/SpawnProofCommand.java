package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;

import java.util.Locale;

/**
 * {@code @spawnproof} (thin TenorClef wrapper delegating strictly through
 * {@code baritone.api.process.ISpawnProofProcess}): find the dark floor in the single #sel region where an ordinary
 * hostile could spawn, light it with torches placed only inside the region, and report what could be verified.
 * <pre>
 * @spawnproof survey   read-only survey and torch plan
 * @spawnproof light    place torches, wait for the light to settle, reread, report
 * @spawnproof report
 * @spawnproof status
 * @spawnproof cancel
 * </pre>
 * Scope: ordinary darkness-based hostile ground spawns on Minecraft 26.3; not spawners, slimes or special-rule mobs.
 */
public class SpawnProofCommand extends Command {

    public SpawnProofCommand() {
        super("spawnproof", "Torch-light the dark spawnable floor in the #sel region and report what was verified (Ostinato / Swarm).",
                new StringArg("action", "status"),
                new StringArg("arg1", ""),
                new StringArg("arg2", ""));
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        String action = parser.get(String.class);
        String arg1 = parser.get(String.class);
        String arg2 = parser.get(String.class);
        String sub = action == null ? "status" : action.trim().toLowerCase(Locale.ROOT);
        if ("swarm".equals(sub)) {
            StringBuilder cmd = new StringBuilder("@swarm spawnproof");
            if (arg1 != null && !arg1.isBlank()) cmd.append(' ').append(arg1.trim());
            if (arg2 != null && !arg2.isBlank()) cmd.append(' ').append(arg2.trim());
            AltoClef.getCommandExecutor().execute(cmd.toString());
            finish();
            return;
        }
        //#if MC < 260000
        Debug.logWarning("@spawnproof is only supported on Minecraft 26.3 with Ostinato ISpawnProofProcess.");
        finish();
        //#else
        //$$ baritone.api.process.ISpawnProofProcess proc = mod.getClientBaritone().getSpawnProofProcess();
        //$$ if (proc == null) {
        //$$     Debug.logWarning("Ostinato spawn-proof process is not available.");
        //$$     finish();
        //$$     return;
        //$$ }
        //$$ String out;
        //$$ switch (sub) {
        //$$     case "survey", "plan", "check" -> out = proc.survey();
        //$$     case "light", "run", "go" -> out = proc.light();
        //$$     case "report" -> out = proc.report();
        //$$     case "status" -> out = proc.status();
        //$$     case "cancel", "stop" -> out = proc.cancel();
        //$$     default -> out = "Usage: @spawnproof survey|light|report|status|cancel|swarm [status|report|stop]";
        //$$ }
        //$$ if (out != null && !out.isEmpty()) {
        //$$     for (String line : out.split("\n")) {
        //$$         Debug.logMessage(line);
        //$$     }
        //$$ }
        //$$ finish();
        //#endif
    }
}

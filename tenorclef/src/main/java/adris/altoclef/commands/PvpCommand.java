package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.tasks.brewing.CombatKitPolicy;
import adris.altoclef.tasks.brewing.CombatKitStore;
import adris.altoclef.tasks.brewing.CombatPotionKit;
import adris.altoclef.tasks.brewing.StockCombatKitTask;
import adris.altoclef.tasks.pvp.PvpBenchTask;
import adris.altoclef.tasks.pvp.PvpTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.tasksystem.TaskResult;
import net.minecraft.util.math.BlockPos;

/**
 * {@code @pvp [player|players|mobs|bench N] [nokit]}.
 * <p>
 * When a combat potion kit is configured ({@code @potionkit add ...}) and a potion in it is below its threshold, a
 * brewing stand is restocked first (only the missing batch) and the fight starts after. No stand nearby, or a restock that
 * fails, never blocks the fight: it goes ahead with what is held. Cancelling the restock cancels the fight too.
 * {@code nokit} skips the check.
 */
public class PvpCommand extends Command {

    public PvpCommand() {
        super("pvp", "Fight a player (or nearest player / hostiles). 'pvp bench N' runs the singleplayer bench. "
                        + "A configured @potionkit is restocked first unless the last argument is 'nokit'",
                new StringArg("target", "players"), new StringArg("rounds", "8"));
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        String t = parser.get(String.class);
        String n = parser.get(String.class);
        boolean skipKit = "nokit".equalsIgnoreCase(n) || "nokit".equalsIgnoreCase(t);
        if ("nokit".equalsIgnoreCase(t)) {
            t = "players";
        }
        if (t.equalsIgnoreCase("bench")) {
            mod.runUserTask(new PvpBenchTask(parseRounds(n)), this::finish);
            return;
        }
        Task fight = switch (t.toLowerCase()) {
            case "mobs" -> PvpTask.hostiles();
            case "players" -> PvpTask.nearestPlayer();
            default -> PvpTask.player(t);
        };
        if (!skipKit && restockFirst(mod, fight)) {
            return;
        }
        mod.runUserTask(fight, this::finish);
    }

    private static int parseRounds(String n) {
        try {
            return Integer.parseInt(n);
        } catch (NumberFormatException e) {
            return 8;
        }
    }

    /** Starts a kit restock followed by {@code fight}; false when there is nothing to restock first. */
    private boolean restockFirst(AltoClef mod, Task fight) {
        if (mod.getPlayer() == null || mod.getWorld() == null) {
            return false;
        }
        CombatKitStore store = PotionKitCommand.defaultStore();
        CombatPotionKit kit = store.load();
        if (kit.isEmpty()) {
            return false;
        }
        CombatKitPolicy.Report report = StockCombatKitTask.check(mod, kit);
        if (!report.needsBrewing()) {
            return false;
        }
        BlockPos stand = BrewCommand.resolveBrewingStand(mod, false, 0, 0, 0);
        if (stand == null) {
            Debug.logWarning("PVP: combat potion kit is below threshold (" + report.describe()
                    + ") but no brewing stand is nearby; fighting with what is held");
            return false;
        }
        Debug.logMessage("PVP: restocking the combat potion kit first: " + report.describe());
        StockCombatKitTask stock = new StockCombatKitTask(store, stand, 8, false, 15, false);
        mod.runUserTask(stock, () -> {
            TaskResult result = stock.getLastResult();
            if (result == TaskResult.SUCCESS) {
                mod.runUserTask(fight, this::finish);
            } else if (result == TaskResult.FAILURE || result == TaskResult.BLOCKED) {
                Debug.logWarning("PVP: kit restock did not complete (" + stock.getStatusLine() + "); fighting with what is held");
                mod.runUserTask(fight, this::finish);
            } else {
                finish();
            }
        });
        return true;
    }
}

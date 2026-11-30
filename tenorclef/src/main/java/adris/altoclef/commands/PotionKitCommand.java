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
import adris.altoclef.tasks.brewing.KitCommandParser;
import adris.altoclef.tasks.brewing.StockCombatKitTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.tasks.speedrun.testrun2.util.GameFiles;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Normal player command entry point for the combat potion kit:
 * <ul>
 *     <li>{@code @potionkit add <potion> below=<n> target=<m>} / {@code remove <potion>} / {@code list} / {@code clear}</li>
 *     <li>{@code @potionkit check}: what is held against each threshold, nothing is brewed</li>
 *     <li>{@code @potionkit stock}: brew exactly the missing batch now and stop</li>
 *     <li>{@code @potionkit watch}: keep the kit stocked, brewing again whenever a threshold is crossed</li>
 * </ul>
 */
public class PotionKitCommand extends Command {

    private static final int MAX_ARGS = 24;

    private static volatile String lastReport = "";

    public PotionKitCommand() {
        super(List.of("potionkit", "kit"),
                "Keep configured combat potions stocked: brews only the missing batch when a potion drops below its threshold",
                buildOptionalArgs());
    }

    private static StringArg[] buildOptionalArgs() {
        StringArg[] args = new StringArg[MAX_ARGS];
        for (int i = 0; i < MAX_ARGS; i++) {
            args[i] = new StringArg("arg" + (i + 1), "");
        }
        return args;
    }

    /** The last thing this command told the player; lets fixtures and tools read back results. */
    public static String lastReport() {
        return lastReport;
    }

    /** {@code ~/.tenorclef/combat-potion-kit.properties}, or the file named by {@code -Dtenorclef.kit.file} (fixtures use a scratch kit). */
    public static CombatKitStore defaultStore() {
        String override = System.getProperty("tenorclef.kit.file");
        if (override != null && !override.isBlank()) {
            return new CombatKitStore(java.nio.file.Path.of(override.trim()));
        }
        return new CombatKitStore(GameFiles.dir().resolve(CombatKitStore.FILE_NAME));
    }

    private static void report(boolean warning, String message) {
        lastReport = message;
        if (warning) {
            Debug.logWarning("KIT: " + message);
        } else {
            Debug.logMessage("KIT: " + message);
        }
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

        KitCommandParser.Parsed parsed;
        try {
            parsed = KitCommandParser.parse(tokens);
        } catch (IllegalArgumentException e) {
            report(true, "rejected: " + e.getMessage());
            finish();
            return;
        }

        CombatKitStore store = defaultStore();
        switch (parsed.action()) {
            case ADD -> handleAdd(store, parsed);
            case REMOVE -> handleRemove(store, parsed);
            case LIST -> report(false, store.load().describe());
            case CLEAR -> handleClear(store);
            case CHECK -> handleCheck(mod, store);
            case STATUS -> handleStatus(mod);
            case STOP -> handleStop(mod);
            case STOCK, WATCH -> {
                handleStart(mod, store, parsed);
                return; // finish() is wired to the runUserTask callback
            }
        }
        finish();
    }

    private void handleAdd(CombatKitStore store, KitCommandParser.Parsed p) {
        try {
            CombatPotionKit.Entry entry = new CombatPotionKit.Entry(p.spec(), p.below(), p.target());
            CombatPotionKit kit = store.load().with(entry);
            store.save(kit);
            String note = entry.isThrowable() ? ""
                    : " (note: Ostinato combat only throws splash and lingering potions; this one is drinkable)";
            report(false, "configured " + entry.describe() + note);
        } catch (IllegalArgumentException e) {
            report(true, "rejected: " + e.getMessage());
        } catch (IOException e) {
            report(true, "could not save kit: " + e.getMessage());
        }
    }

    private void handleRemove(CombatKitStore store, KitCommandParser.Parsed p) {
        try {
            CombatPotionKit before = store.load();
            CombatPotionKit after = before.without(p.spec());
            if (after.entries().size() == before.entries().size()) {
                report(true, p.spec().displayName() + " is not in the kit");
                return;
            }
            store.save(after);
            report(false, "removed " + p.spec().displayName());
        } catch (IOException e) {
            report(true, "could not save kit: " + e.getMessage());
        }
    }

    private void handleClear(CombatKitStore store) {
        try {
            store.save(CombatPotionKit.empty());
            report(false, "kit cleared");
        } catch (IOException e) {
            report(true, "could not save kit: " + e.getMessage());
        }
    }

    private void handleCheck(AltoClef mod, CombatKitStore store) {
        if (mod.getPlayer() == null) {
            report(true, "not in a world");
            return;
        }
        CombatPotionKit kit = store.load();
        report(false, StockCombatKitTask.check(mod, kit).describe());
    }

    private void handleStatus(AltoClef mod) {
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current instanceof StockCombatKitTask task) {
            report(false, task.getStatusLine());
        } else {
            report(false, "idle (no kit task running)");
        }
    }

    private void handleStop(AltoClef mod) {
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current instanceof StockCombatKitTask) {
            mod.cancelUserTask();
            report(false, "stopped");
        } else {
            report(false, "no kit task to stop");
        }
    }

    private void handleStart(AltoClef mod, CombatKitStore store, KitCommandParser.Parsed p) {
        if (mod.getWorld() == null || mod.getPlayer() == null) {
            report(true, "not in a world");
            finish();
            return;
        }
        CombatPotionKit kit = store.load();
        if (kit.isEmpty()) {
            report(true, "no combat potions configured (use @potionkit add <potion> below=<n> target=<m>)");
            finish();
            return;
        }
        CombatKitPolicy.Report now = StockCombatKitTask.check(mod, kit);
        if (!now.needsBrewing() && p.action() == KitCommandParser.Action.STOCK) {
            report(false, "kit already stocked, nothing to brew: " + now.describe());
            finish();
            return;
        }
        BlockPos stand = BrewCommand.resolveBrewingStand(mod, p.hasPos(), p.x(), p.y(), p.z());
        if (stand == null) {
            report(true, "no reachable brewing stand found nearby (look at one or pass 'at <x> <y> <z>')");
            finish();
            return;
        }
        boolean watch = p.action() == KitCommandParser.Action.WATCH;
        report(false, (watch ? "watching " : "stocking ") + now.describe());
        mod.runUserTask(new StockCombatKitTask(store, stand, p.radius(), watch, p.intervalSeconds(), p.acquire()), this::finish);
    }
}

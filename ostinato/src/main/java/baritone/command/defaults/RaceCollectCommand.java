package baritone.command.defaults;

// Ostinato: the live half of every_block_item. `#train every_block_item run|status|stop` drives the
// RaceCollectProcess in the current world. It is opt-in (raceEveryBlockItem), and it never re-scores the
// harness row: the living run is a separate, longer race on the same recorder.

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.command.Command;
import baritone.api.command.exception.CommandException;
import baritone.api.command.exception.CommandInvalidStateException;
import baritone.training.race.RaceCollectProcess;
import baritone.training.race.RaceCircuit;

import java.util.Arrays;
import java.util.List;

/** The three live words of {@code #train every_block_item}. */
final class RaceCollectCommand {

    private RaceCollectCommand() {}

    static boolean owns(String word) {
        return "run".equalsIgnoreCase(word) || "status".equalsIgnoreCase(word) || "stop".equalsIgnoreCase(word);
    }

    static void run(Command command, IBaritone baritone, String action, boolean raceOn) throws CommandException {
        if (!RaceCircuit.optedIn(raceOn)) {
            throw new CommandInvalidStateException("raceEveryBlockItem is off");
        }
        if ("run".equalsIgnoreCase(action)) {
            // Ostinato: a gate can mine one seeded family by setting raceCollectJobs before run.
            String raw = Baritone.settings().raceCollectJobs.value;
            List<String> only = raw == null || raw.isBlank() ? List.of() : Arrays.stream(raw.split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
            RaceCollectProcess runner = RaceCollectProcess.start(baritone, only);
            command.logDirect("every_block_item live: " + runner.jobsTotal() + " jobs, " + runner.givesLeft().size()
                    + " harness fixtures");
            return;
        }
        RaceCollectProcess runner = RaceCollectProcess.instance();
        if (runner == null) {
            throw new CommandInvalidStateException("every_block_item has not run in this world yet");
        }
        if ("stop".equalsIgnoreCase(action)) {
            runner.stop();
            baritone.getPathingBehavior().cancelEverything();
            command.logDirect("every_block_item stopped " + runner.score().summary());
            return;
        }
        command.logDirect("every_block_item " + (runner.running() ? "running" : runner.finished() ? "finished" : "idle")
                + " jobs " + runner.jobsDone() + "/" + runner.jobsTotal() + " fixtures " + runner.givesLeft().size()
                + "/" + runner.givesTotal() + " " + runner.score().summary());
        if (!runner.givesLeft().isEmpty() && runner.givesLeft().size() <= 12) {
            command.logDirect("fixtures needed " + String.join(",", runner.givesLeft()));
        }
    }
}

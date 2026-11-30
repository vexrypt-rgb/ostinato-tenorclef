package baritone.training.race;

// Ostinato: opt-in every_block_item circuit. Off, nothing here runs and pathing is unchanged.
// Plays stone-step plus three authored checklist layouts, then records a RaceRun.

import baritone.agent.JsonlRaceRecorder;
import baritone.api.training.ITrainingModel;
import baritone.api.training.TrainingResult;
import baritone.training.CircuitRunner;
import baritone.training.RaceWorldScript;
import baritone.training.TrainingModels;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public final class RaceCircuit {

    public static final String ID = "every_block_item";

    /** Recorded on the race row; seed 71006 is now the authored collect-yard layout, not part of the suite. */
    public static final long SEED = 71006L;

    /** Headless opt-in. In game the setting {@code raceEveryBlockItem} is the switch. */
    public static final String PROPERTY = "ostinato.raceEveryBlockItem";

    private RaceCircuit() {}

    public static boolean optedIn(boolean setting) {
        return setting || Boolean.getBoolean(PROPERTY);
    }

    /**
     * Enumerates the registry, plays stone-step and the three checklist layouts, and credits what each
     * world actually did. Does not write {@code races.jsonl}; the recorder writes its own line when it opts in.
     */
    public static RaceScore scoreCircuit(boolean legit, String modelId, Path modelFile) throws IOException {
        return play(legit, modelId, modelFile).score;
    }

    /** Same play as {@link #scoreCircuit}, plus one JSON line in {@code races.jsonl}. */
    public static TrainingResult execute(boolean legit, String modelId, Path modelFile, Path outDir) throws IOException {
        Played played = play(legit, modelId, modelFile);
        String mode = legit ? "LEGIT" : "FULL";
        String runId = ID + "-" + SEED + "-" + mode + "-" + played.model.id();
        if (outDir != null) {
            new JsonlRaceRecorder(outDir.resolve("races.jsonl")).record(
                    played.score.toRun(runId, "harness", "local", played.model.id()));
        }
        int ticks = played.score.timeTicks > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) played.score.timeTicks;
        TrainingResult stone = played.stone;
        return new TrainingResult(runId, ID, SEED, mode, played.model.id(), played.score.passed(), ticks, stone.mineTicks,
                stone.craftTicks, stone.placeTicks, stone.deaths, stone.deathCauses, played.score.failures, 0, 0, 0,
                "NONE", "NONE", "", "NONE|WALK|FLAT|NONE|NONE", "NONE", 0.0, "NONE", "NONE", "", played.score.summary());
    }

    private static Played play(boolean legit, String modelId, Path modelFile) throws IOException {
        CollectableCatalog catalog = CollectableCatalog.fromRegistry();
        ITrainingModel model = TrainingModels.load(modelId, modelFile);
        TrainingResult stone = CircuitRunner.run("stone-step", legit, model, null);
        RaceProgress progress = RaceProgress.start(catalog);
        for (String step : RaceStages.fromTraining(stone)) {
            progress.complete(RaceStages.INTERACT, step);
        }
        // Ostinato: the authored layouts score the checklist steps through the same world actions the harness records.
        long ticks = stone.totalTicks;
        int failures = stone.pathFailures + stone.deaths;
        for (String circuit : List.of(RaceWorldScript.ENCHANT, RaceWorldScript.NETHERITE, RaceWorldScript.INTERACT)) {
            RaceWorldScript.Outcome outcome = RaceWorldScript.run(circuit);
            for (String token : outcome.steps) {
                int dot = token.indexOf('.');
                if (dot > 0) {
                    progress.complete(token.substring(0, dot), token.substring(dot + 1));
                }
            }
            ticks += outcome.ticks;
            failures += outcome.failures;
        }
        progress.addFailures(failures);
        progress.setTimeTicks(ticks);
        // Ostinato: a live collection run in this world is the longer race; its score replaces the 65-tick slice.
        RaceCollectProcess live = RaceCollectProcess.instance();
        if (live != null && (live.jobsDone() > 0 || !live.givesLeft().isEmpty() || live.running())) {
            live.drain();
            return new Played(live.score(), stone, model);
        }
        return new Played(progress.score(), stone, model);
    }

    private static final class Played {
        final RaceScore score;
        final TrainingResult stone;
        final ITrainingModel model;

        Played(RaceScore score, TrainingResult stone, ITrainingModel model) {
            this.score = score;
            this.stone = stone;
            this.model = model;
        }
    }
}

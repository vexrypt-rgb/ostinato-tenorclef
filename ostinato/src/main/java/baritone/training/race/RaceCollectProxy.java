package baritone.training.race;

// Ostinato: always-registered, always-inactive unless the opt-in runner exists. This keeps Baritone's
// process list fixed and avoids touching the registry when raceEveryBlockItem is off.

import baritone.Baritone;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.utils.BaritoneProcessHelper;

/** Thin control-manager entry point for the lazily created {@link RaceCollectProcess} or {@link RaceChecklistProcess}. */
public final class RaceCollectProxy extends BaritoneProcessHelper {

    public RaceCollectProxy(Baritone baritone) {
        super(baritone);
    }

    @Override
    public boolean isActive() {
        RaceCollectProcess runner = RaceCollectProcess.instance();
        if (runner != null && runner.running()) {
            return true;
        }
        RaceChecklistProcess checklist = RaceChecklistProcess.instance();
        return checklist != null && checklist.running();
    }

    @Override
    public boolean isTemporary() {
        // Ostinato: the collector defers to MineProcess, so it must stay temporary. The checklist
        // issues its own SET_GOAL_AND_PATH and has to be a real owner or the path is calculated
        // and then not walked.
        RaceChecklistProcess checklist = RaceChecklistProcess.instance();
        return checklist == null || !checklist.running();
    }

    @Override
    public double priority() {
        return 1.85;
    }

    @Override
    public String displayName0() {
        RaceChecklistProcess checklist = RaceChecklistProcess.instance();
        if (checklist != null && checklist.running()) {
            return checklist.displayName0();
        }
        RaceCollectProcess runner = RaceCollectProcess.instance();
        return runner == null ? RaceCollectProcess.NAME + " idle" : runner.displayName0();
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        RaceCollectProcess runner = RaceCollectProcess.instance();
        if (runner != null && runner.running()) {
            return runner.onTick(calcFailed, isSafeToCancel);
        }
        RaceChecklistProcess checklist = RaceChecklistProcess.instance();
        if (checklist != null && checklist.running()) {
            return checklist.onTick(calcFailed, isSafeToCancel);
        }
        return new PathingCommand(null, PathingCommandType.DEFER);
    }

    @Override
    public void onLostControl() {
        // Ostinato: temporary proxy; the runner owns cleanup in stop().
    }
}

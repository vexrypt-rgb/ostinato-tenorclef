package adris.altoclef.tasks.husbandry;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.tasksystem.Task;

import java.util.List;
import java.util.Objects;

/**
 * Executes one bounded recurring-ranch pass across all assigned pens in {@link RanchScheduler}.
 * <p>
 * Visits each pen once in round-robin order using {@link PenHusbandryTask} (in recurring-visit mode),
 * records per-pen and aggregate cost metrics (visits, transports, births, culls, drops, feed, leads,
 * frozen/shortage events), and terminates cleanly so Ostinato's {@code RoleBehavior} can sleep until
 * the next scheduled interval (zero busy-looping).
 */
public final class RanchCycleTask extends Task {

    private final RanchScheduler scheduler;
    private final List<RanchPenAssignment> plannedPens;
    private final Runnable onFinishedCallback;

    private int index = 0;
    private PenHusbandryTask activePenTask = null;
    private RanchPenAssignment activePen = null;
    private boolean cancelRequested = false;
    private boolean finished = false;

    public RanchCycleTask(RanchScheduler scheduler,
                          List<RanchPenAssignment> plannedPens,
                          Runnable onFinishedCallback) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.plannedPens = List.copyOf(Objects.requireNonNull(plannedPens, "plannedPens"));
        this.onFinishedCallback = onFinishedCallback;
    }

    public void requestCancel() {
        cancelRequested = true;
        if (activePenTask != null) {
            activePenTask.requestCancel();
        }
    }

    public String getStatusLine() {
        if (activePen != null && activePenTask != null) {
            return "pen " + (index + 1) + "/" + plannedPens.size() + " " + activePen.id()
                    + ": " + activePenTask.getStatusLine();
        }
        return "ranch cycle " + index + "/" + plannedPens.size() + " (" + scheduler.metrics().summary() + ")";
    }

    @Override
    public boolean isFinished() {
        return finished || cancelRequested;
    }

    @Override
    protected void onStart() {
        if (plannedPens.isEmpty()) {
            finished = true;
        }
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getWorld() == null || mod.getPlayer() == null) {
            return null;
        }
        if (cancelRequested) {
            finishCycle();
            return null;
        }

        // Record completion of active pen visit before advancing.
        if (activePenTask != null && activePenTask.isFinished()) {
            long tick = mod.getWorld().getTime();
            HusbandryOutcome out = activePenTask.getOutcome();
            int adults = activePenTask.getSession().lastObservedAdults();
            int babies = activePenTask.getSession().lastObservedBabies();
            scheduler.recordVisitResult(activePen.id(), out, adults, babies, tick);
            Debug.logMessage("RANCH VISIT [" + activePen.id() + "]: " + out
                    + " (adults=" + adults + ", babies=" + babies + ")");
            activePenTask = null;
            activePen = null;
            index++;
        }

        if (activePenTask != null) {
            setDebugState(getStatusLine());
            return activePenTask;
        }

        if (index >= plannedPens.size()) {
            finishCycle();
            return null;
        }

        // Start next pen in this bounded cycle.
        RanchPenAssignment pen = plannedPens.get(index);
        activePen = pen;
        HusbandryRequest visitReq = pen.toVisitRequest();
        activePenTask = new PenHusbandryTask(visitReq, pen.pen(), scheduler.cooldownMapForPen(pen.id()));
        setDebugState("Starting ranch visit " + (index + 1) + "/" + plannedPens.size() + " for " + pen.id());
        return activePenTask;
    }

    @Override
    protected void onStop(Task interruptTask) {
        if (interruptTask == null) {
            finishCycle();
        }
    }

    private void finishCycle() {
        if (!finished) {
            finished = true;
            if (onFinishedCallback != null) {
                try {
                    onFinishedCallback.run();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    @Override
    protected boolean isEqual(Task other) {
        return this == other;
    }

    @Override
    protected String toDebugString() {
        return "RanchCycle(" + index + "/" + plannedPens.size() + ")";
    }
}

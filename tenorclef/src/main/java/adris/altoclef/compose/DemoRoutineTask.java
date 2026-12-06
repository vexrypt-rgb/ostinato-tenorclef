package adris.altoclef.compose;

import adris.altoclef.Debug;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.tasksystem.TaskFailure;
import adris.altoclef.tasksystem.TaskResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.IntFunction;

/**
 * Executes a resolved {@link DemoRoutine}'s semantic steps (container transfers and crafting-table
 * crafts) in order, optionally repeating under a bounded {@link DemoLoopSpec} governed by
 * {@link DemoLoopController}.
 * <p>
 * Stops immediately on the first unsatisfied step or when the loop stop condition / safety cap is
 * reached, preserving the exact iteration, unsatisfied step index, and diagnostic message for both
 * {@link CompositionRun} and {@link DemoService}.
 */
public final class DemoRoutineTask extends Task {

    private final DemoRoutine routine;
    private final IntFunction<List<DemoStepTask>> iterationStepFactory;

    private DemoLoopController loopController;
    private List<DemoStepTask> currentSteps = List.of();
    private int index = 0;
    private boolean succeeded = false;
    private boolean terminalFailed = false;
    private int failedStepIndex = 0;
    private String failureMessage = "";
    private String completionMessage = "";

    public DemoRoutineTask(DemoRoutine routine, List<? extends DemoStepTask> stepTasks) {
        this.routine = Objects.requireNonNull(routine, "routine");
        List<DemoStepTask> fixed = Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(stepTasks, "stepTasks")));
        if (fixed.isEmpty()) {
            throw new IllegalArgumentException("DemoRoutineTask requires at least one step");
        }
        this.iterationStepFactory = iter -> {
            for (DemoStepTask t : fixed) {
                t.reset();
            }
            return fixed;
        };
    }

    public DemoRoutineTask(DemoRoutine routine, IntFunction<List<DemoStepTask>> iterationStepFactory) {
        this.routine = Objects.requireNonNull(routine, "routine");
        this.iterationStepFactory = Objects.requireNonNull(iterationStepFactory, "iterationStepFactory");
        if (routine.isEmpty()) {
            throw new IllegalArgumentException("DemoRoutineTask requires at least one step");
        }
    }

    public DemoRoutine routine() {
        return routine;
    }

    public int currentStepOneBased() {
        return Math.min(index + 1, Math.max(1, currentSteps.size()));
    }

    public int currentIteration() {
        return loopController == null ? 1 : loopController.currentIteration();
    }

    public int completedIterations() {
        return loopController == null ? 0 : loopController.completedIterations();
    }

    public int failedStepIndex() {
        return failedStepIndex;
    }

    public String failureMessage() {
        return failureMessage;
    }

    public String completionMessage() {
        return completionMessage;
    }

    public boolean isSucceeded() {
        return succeeded;
    }

    public boolean isTerminalFailed() {
        return terminalFailed;
    }

    @Override
    protected void onStart() {
        loopController = new DemoLoopController(routine);
        index = 0;
        succeeded = false;
        terminalFailed = false;
        failedStepIndex = 0;
        failureMessage = "";
        completionMessage = "";
        currentSteps = buildIterationSteps(1);
    }

    @Override
    protected Task onTick() {
        if (succeeded || terminalFailed) {
            return null;
        }
        if (currentSteps.isEmpty()) {
            currentSteps = buildIterationSteps(loopController.currentIteration());
        }
        if (index >= currentSteps.size()) {
            return handleIterationCompleted();
        }

        DemoStepTask cur = currentSteps.get(index);
        if (cur.isSucceeded()) {
            loopController.onStepSucceeded(cur.step(), cur.observedPostContainerCount(), cur.observedPostPlayerCount());
            index++;
            if (index >= currentSteps.size()) {
                return handleIterationCompleted();
            }
            return currentSteps.get(index);
        }

        if (cur.isFailed() || cur.getExplicitResult() == TaskResult.FAILURE) {
            TaskFailure childFailure = cur.getLastFailure();
            String childMsg = !cur.getFailureMessage().isEmpty()
                    ? cur.getFailureMessage()
                    : (childFailure != null ? childFailure.toString() : "Step " + cur.oneBasedStepIndex() + " failed");

            DemoLoopController.Decision dec = loopController.onStepFailed(
                    cur.oneBasedStepIndex(),
                    cur.step(),
                    cur.isMissingItemInSourceFailure(),
                    cur.observedFoundInSource(),
                    childMsg);

            if (dec.action() == DemoLoopController.Action.STOP_SUCCEEDED) {
                succeeded = true;
                completionMessage = dec.message();
                setDebugState(completionMessage);
                Debug.logInternal("TEACH REPLAY: " + completionMessage);
                succeed();
                return null;
            }

            failedStepIndex = dec.failedStepIndex();
            failureMessage = dec.message();
            terminalFailed = true;
            setDebugState("FAILED at step " + failedStepIndex + ": " + failureMessage);
            FailureReason reason = childFailure != null ? childFailure.getReason() : FailureReason.UNKNOWN;
            fail(reason, failureMessage, false);
            return null;
        }

        String iterPrefix = routine.loopSpec().isLooping()
                ? ("Iter " + loopController.currentIteration() + "/" + loopController.maxIterations() + " ")
                : "";
        setDebugState(iterPrefix + "Step " + (index + 1) + "/" + currentSteps.size() + ": " + cur.step().describeShort());
        return cur;
    }

    private Task handleIterationCompleted() {
        DemoLoopController.Decision dec = loopController.onIterationCompleted();
        switch (dec.action()) {
            case CONTINUE -> {
                index = 0;
                currentSteps = buildIterationSteps(loopController.currentIteration());
                setDebugState(dec.message());
                Debug.logInternal("TEACH REPLAY LOOP: " + dec.message());
                return currentSteps.get(0);
            }
            case STOP_SUCCEEDED -> {
                succeeded = true;
                completionMessage = dec.message();
                setDebugState(completionMessage);
                Debug.logInternal("TEACH REPLAY: " + completionMessage);
                succeed();
                return null;
            }
            case STOP_FAILED_SAFETY_CAP -> {
                failedStepIndex = 0;
                failureMessage = dec.message();
                terminalFailed = true;
                setDebugState("STOPPED (safety cap): " + failureMessage);
                Debug.logWarning("TEACH REPLAY SAFETY CAP: " + failureMessage);
                fail(FailureReason.TIMEOUT, failureMessage, false);
                return null;
            }
            default -> {
                failedStepIndex = dec.failedStepIndex();
                failureMessage = dec.message();
                terminalFailed = true;
                fail(FailureReason.UNKNOWN, failureMessage, false);
                return null;
            }
        }
    }

    private List<DemoStepTask> buildIterationSteps(int iteration) {
        List<DemoStepTask> built = iterationStepFactory.apply(iteration);
        if (built == null || built.isEmpty()) {
            throw new IllegalStateException("Iteration " + iteration + " produced no steps for routine " + routine.name());
        }
        return built;
    }

    @Override
    protected void onStop(Task interruptTask) {
    }

    @Override
    public boolean isFinished() {
        return succeeded || terminalFailed;
    }

    @Override
    protected boolean isEqual(Task other) {
        return other == this;
    }

    @Override
    protected String toDebugString() {
        String iterStr = routine.loopSpec().isLooping()
                ? (" iter=" + currentIteration() + "/" + routine.loopSpec().maxIterations())
                : "";
        return "DemoRoutine \"" + routine.name() + "\"" + iterStr + " [" + currentStepOneBased() + "/" + Math.max(1, routine.steps().size()) + "]";
    }
}

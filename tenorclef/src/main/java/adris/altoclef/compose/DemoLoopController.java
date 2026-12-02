package adris.altoclef.compose;

import java.util.Objects;

/**
 * Pure-Java bounded loop controller for {@link DemoRoutineTask}.
 * <p>
 * Tracks fresh post-step container/inventory observations across iterations and enforces:
 * <ul>
 *     <li>Explicit stop conditions ({@code ONCE}, {@code MAX_ITERATIONS}, {@code UNTIL_SOURCE_EMPTY},
 *     {@code UNTIL_TARGET_COUNT}).</li>
 *     <li>Mandatory safety cap ({@link DemoLoopSpec#maxIterations()}) so loops can never spin forever.</li>
 *     <li>Zero false success: hitting the safety cap without satisfying a conditional goal, missing a
 *     crafting table, or running out of inputs before reaching a target count all fail cleanly and
 *     identify the exact unsatisfied step and iteration.</li>
 * </ul>
 */
public final class DemoLoopController {

    public enum Action {
        CONTINUE,
        STOP_SUCCEEDED,
        STOP_FAILED_SAFETY_CAP,
        STOP_FAILED_STEP
    }

    public record Decision(Action action, String message, int failedStepIndex) {
    }

    private final DemoRoutine routine;
    private final DemoLoopSpec loopSpec;
    private final String watchedSourceStationKey;
    private final String watchedSourceStationDisplay;
    private final String watchedSourceItem;
    private final int minSourceRequiredPerIteration;

    private final String watchedTargetStationKey;
    private final String watchedTargetStationDisplay;
    private final String watchedTargetItem;
    private final boolean targetWatchesContainer;

    private int iteration = 1;
    private int completedIterations = 0;
    private int lastObservedSourceRemaining = -1;
    private int lastObservedTargetCount = -1;

    public DemoLoopController(DemoRoutine routine) {
        this.routine = Objects.requireNonNull(routine, "routine");
        this.loopSpec = routine.loopSpec();

        // Resolve effective watched source station + item for UNTIL_SOURCE_EMPTY.
        DemoStep firstWithdraw = findFirstStep(routine, DemoStep.Action.WITHDRAW,
                loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY ? loopSpec.stationKey() : "",
                loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY ? loopSpec.itemId() : "");
        this.watchedSourceStationKey = (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY && !loopSpec.stationKey().isEmpty())
                ? loopSpec.stationKey()
                : (firstWithdraw != null ? firstWithdraw.stationKey() : "");
        this.watchedSourceStationDisplay = (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY && !loopSpec.stationName().isEmpty())
                ? loopSpec.stationName()
                : (firstWithdraw != null ? firstWithdraw.stationName() : "source");
        this.watchedSourceItem = (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY && !loopSpec.itemId().isEmpty())
                ? loopSpec.itemId()
                : (firstWithdraw != null ? firstWithdraw.itemId() : "");
        int reqPerIter = 0;
        for (DemoStep s : routine.steps()) {
            if (s.action() == DemoStep.Action.WITHDRAW
                    && s.stationKey().equals(this.watchedSourceStationKey)
                    && (this.watchedSourceItem.isEmpty() || s.itemId().equals(this.watchedSourceItem))) {
                reqPerIter += s.count();
            }
        }
        this.minSourceRequiredPerIteration = Math.max(1, reqPerIter);

        // Resolve effective watched destination station + item for UNTIL_TARGET_COUNT.
        DemoStep lastDeposit = findLastStep(routine, DemoStep.Action.DEPOSIT,
                loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT ? loopSpec.stationKey() : "",
                loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT ? loopSpec.itemId() : "");
        DemoStep lastCraft = findLastStep(routine, DemoStep.Action.CRAFT, "",
                loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT ? loopSpec.itemId() : "");
        this.targetWatchesContainer = lastDeposit != null;
        this.watchedTargetStationKey = (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT && !loopSpec.stationKey().isEmpty())
                ? loopSpec.stationKey()
                : (lastDeposit != null ? lastDeposit.stationKey() : "");
        this.watchedTargetStationDisplay = (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT && !loopSpec.stationName().isEmpty())
                ? loopSpec.stationName()
                : (lastDeposit != null ? lastDeposit.stationName() : "inventory");
        this.watchedTargetItem = (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT && !loopSpec.itemId().isEmpty())
                ? loopSpec.itemId()
                : (lastDeposit != null ? lastDeposit.itemId()
                : (lastCraft != null ? lastCraft.itemId() : ""));
    }

    public int currentIteration() {
        return iteration;
    }

    public int completedIterations() {
        return completedIterations;
    }

    public int maxIterations() {
        return loopSpec.maxIterations();
    }

    public int lastObservedSourceRemaining() {
        return lastObservedSourceRemaining;
    }

    public int lastObservedTargetCount() {
        return lastObservedTargetCount;
    }

    /** Records fresh post-step container/player counts observed when a step verified and succeeded. */
    public void onStepSucceeded(DemoStep step, int postContainerCount, int postPlayerCount) {
        if (step == null) {
            return;
        }
        if (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY
                && step.action() == DemoStep.Action.WITHDRAW
                && step.stationKey().equals(watchedSourceStationKey)
                && (watchedSourceItem.isEmpty() || step.itemId().equals(watchedSourceItem))
                && postContainerCount >= 0) {
            lastObservedSourceRemaining = postContainerCount;
        }
        if (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_TARGET_COUNT) {
            if (targetWatchesContainer
                    && step.action() == DemoStep.Action.DEPOSIT
                    && step.stationKey().equals(watchedTargetStationKey)
                    && (watchedTargetItem.isEmpty() || step.itemId().equals(watchedTargetItem))
                    && postContainerCount >= 0) {
                lastObservedTargetCount = postContainerCount;
            } else if (!targetWatchesContainer
                    && step.action() == DemoStep.Action.CRAFT
                    && (watchedTargetItem.isEmpty() || step.itemId().equals(watchedTargetItem))
                    && postPlayerCount >= 0) {
                lastObservedTargetCount = postPlayerCount;
            }
        }
    }

    /** Evaluates whether to run another iteration or stop after all steps of the current iteration succeeded. */
    public Decision onIterationCompleted() {
        completedIterations++;
        return switch (loopSpec.mode()) {
            case ONCE -> new Decision(Action.STOP_SUCCEEDED,
                    "Completed \"" + routine.name() + "\" (" + routine.steps().size() + " steps)", 0);
            case MAX_ITERATIONS -> {
                if (completedIterations >= loopSpec.maxIterations()) {
                    yield new Decision(Action.STOP_SUCCEEDED,
                            "Completed \"" + routine.name() + "\" (" + completedIterations + "/"
                                    + loopSpec.maxIterations() + " iterations)", 0);
                }
                iteration++;
                yield new Decision(Action.CONTINUE,
                        "Starting iteration " + iteration + "/" + loopSpec.maxIterations(), 0);
            }
            case UNTIL_SOURCE_EMPTY -> {
                if (lastObservedSourceRemaining >= 0 && lastObservedSourceRemaining < minSourceRequiredPerIteration) {
                    yield new Decision(Action.STOP_SUCCEEDED,
                            "Completed \"" + routine.name() + "\" in " + completedIterations + " iteration(s); \""
                                    + watchedSourceStationDisplay + "\" exhausted (" + lastObservedSourceRemaining
                                    + "x " + watchedSourceItem + " remaining, need " + minSourceRequiredPerIteration + ")",
                            0);
                }
                if (completedIterations >= loopSpec.maxIterations()) {
                    yield new Decision(Action.STOP_FAILED_SAFETY_CAP,
                            "Safety cap reached (" + completedIterations + "/" + loopSpec.maxIterations()
                                    + " iterations) while \"" + watchedSourceStationDisplay + "\" still has "
                                    + lastObservedSourceRemaining + "x " + watchedSourceItem,
                            0);
                }
                iteration++;
                yield new Decision(Action.CONTINUE,
                        "Starting iteration " + iteration + " (" + lastObservedSourceRemaining + "x "
                                + watchedSourceItem + " left in \"" + watchedSourceStationDisplay + "\")", 0);
            }
            case UNTIL_TARGET_COUNT -> {
                if (lastObservedTargetCount >= loopSpec.targetCount()) {
                    yield new Decision(Action.STOP_SUCCEEDED,
                            "Completed \"" + routine.name() + "\" in " + completedIterations + " iteration(s); \""
                                    + watchedTargetStationDisplay + "\" reached " + lastObservedTargetCount + "/"
                                    + loopSpec.targetCount() + "x " + watchedTargetItem,
                            0);
                }
                if (completedIterations >= loopSpec.maxIterations()) {
                    yield new Decision(Action.STOP_FAILED_SAFETY_CAP,
                            "Safety cap reached (" + completedIterations + "/" + loopSpec.maxIterations()
                                    + " iterations) before \"" + watchedTargetStationDisplay + "\" reached "
                                    + loopSpec.targetCount() + "x " + watchedTargetItem
                                    + " (currently " + lastObservedTargetCount + ")",
                            0);
                }
                iteration++;
                yield new Decision(Action.CONTINUE,
                        "Starting iteration " + iteration + " (" + lastObservedTargetCount + "/"
                                + loopSpec.targetCount() + "x " + watchedTargetItem + ")", 0);
            }
        };
    }

    /**
     * Evaluates a step failure during the current iteration.
     * Only treats external source exhaustion on iteration >= 2 as clean completion when in
     * {@link DemoLoopSpec.Mode#UNTIL_SOURCE_EMPTY}; every other failure aborts cleanly with exact
     * iteration and step identification.
     */
    public Decision onStepFailed(int oneBasedStepIndex,
                                 DemoStep step,
                                 boolean missingItemInSource,
                                 int foundInSource,
                                 String failureDetail) {
        if (loopSpec.mode() == DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY
                && completedIterations >= 1
                && missingItemInSource
                && step != null
                && step.action() == DemoStep.Action.WITHDRAW
                && step.stationKey().equals(watchedSourceStationKey)
                && (watchedSourceItem.isEmpty() || step.itemId().equals(watchedSourceItem))) {
            return new Decision(Action.STOP_SUCCEEDED,
                    "Completed \"" + routine.name() + "\" in " + completedIterations + " iteration(s); \""
                            + watchedSourceStationDisplay + "\" is now empty ("
                            + Math.max(0, foundInSource) + "x " + watchedSourceItem + " remaining)",
                    0);
        }
        String prefix = loopSpec.isLooping() ? ("Iteration " + iteration + ": ") : "";
        String msg = prefix + (failureDetail == null || failureDetail.isBlank()
                ? ("Step " + oneBasedStepIndex + " failed")
                : failureDetail);
        return new Decision(Action.STOP_FAILED_STEP, msg, oneBasedStepIndex);
    }

    private static DemoStep findFirstStep(DemoRoutine routine, DemoStep.Action action, String stationKey, String itemId) {
        for (DemoStep s : routine.steps()) {
            if (s.action() != action) continue;
            if (!stationKey.isEmpty() && !s.stationKey().equals(stationKey)) continue;
            if (!itemId.isEmpty() && !s.itemId().equals(itemId)) continue;
            return s;
        }
        // Fallback: first step matching action only
        for (DemoStep s : routine.steps()) {
            if (s.action() == action) return s;
        }
        return null;
    }

    private static DemoStep findLastStep(DemoRoutine routine, DemoStep.Action action, String stationKey, String itemId) {
        DemoStep fallback = null;
        DemoStep exact = null;
        for (DemoStep s : routine.steps()) {
            if (s.action() != action) continue;
            fallback = s;
            if (!stationKey.isEmpty() && !s.stationKey().equals(stationKey)) continue;
            if (!itemId.isEmpty() && !s.itemId().equals(itemId)) continue;
            exact = s;
        }
        return exact != null ? exact : fallback;
    }
}

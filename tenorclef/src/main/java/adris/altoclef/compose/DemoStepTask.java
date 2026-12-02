package adris.altoclef.compose;

import adris.altoclef.tasksystem.Task;
import net.minecraft.util.math.BlockPos;

/**
 * Common base task for verified replay of one resolved {@link DemoStep} (container transfer or
 * crafting-table craft) inside a {@link DemoRoutineTask}.
 */
public abstract class DemoStepTask extends Task {

    public abstract int oneBasedStepIndex();

    public abstract DemoStep step();

    public abstract BlockPos targetPos();

    public abstract boolean isSucceeded();

    public abstract boolean isFailed();

    public abstract String getFailureMessage();

    /** Fresh post-step count of {@code step().itemId()} in the container, or -1 if not applicable. */
    public int observedPostContainerCount() {
        return -1;
    }

    /** Fresh post-step count of {@code step().itemId()} in the player inventory, or -1 if not observed. */
    public int observedPostPlayerCount() {
        return -1;
    }

    /** True when this step failed specifically because the source container lacked the required item count. */
    public boolean isMissingItemInSourceFailure() {
        return false;
    }

    /** Count observed in source container when {@link #isMissingItemInSourceFailure()} is true, else -1. */
    public int observedFoundInSource() {
        return -1;
    }
}

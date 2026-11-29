/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.process;

import baritone.Baritone;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.api.utils.input.Input;
import baritone.behavior.BlueprintStateHelper;
import baritone.swarm.rts.BlockStateSpec;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.core.BlockPos;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Ostinato: the right-click half of a blueprint repair. Some block states cannot be chosen when a block is placed and
 * are changed afterwards with a plain right-click: a repeater's delay (1 to 4, one click per step), a comparator's
 * mode, and a door's, trapdoor's or fence gate's {@code open}. This process walks near each block, turns to it with
 * the normal look step, presses use once the crosshair is on that block, and rereads the client-visible state after
 * each click, never assuming a click worked. Each job is bounded by a click budget and a tick budget; whatever it
 * could not adjust is simply left for the repair session's own bounded retries to report.
 */
public final class BlueprintAdjustProcess extends BaritoneProcessHelper {

    /** One block to adjust: {@code want} holds the ADJUST properties the blueprint states for it. */
    public record Job(long key, BlockPos pos, String block, Map<String, String> want) {}

    private static final int MAX_JOB_TICKS = 20 * 45;
    private static final int EXTRA_CLICKS = 3;
    private static final int WAIT_TICKS = 8;
    /** Ticks the crosshair may rest on something else (a door in the way) before the bot walks right up to the cell. */
    private static final int AIM_TICKS = 15;
    /** Ticks the walk-up may take before the cell goes back to the repair session for an ordinary retry. */
    private static final int CLOSE_IN_TICKS = 100;

    private enum Stage { WALK, AIM, WAIT }

    private final Deque<Job> queue = new ArrayDeque<>();
    private Job current;
    private Stage stage = Stage.WALK;
    private int jobTicks;
    private int waitTicks;
    private int clicks;
    private int clickBudget;
    private int aimTicks;
    private boolean closeIn; // Ostinato: the ray from the first stand hit another block; stand next to the cell instead
    private int closeInTicks;
    private Map<String, String> beforeClick = Map.of();
    private String note = "";

    public BlueprintAdjustProcess(Baritone baritone) {
        super(baritone);
    }

    /** Starts (replacing any earlier work) adjusting {@code jobs} one after another. */
    public synchronized void start(List<Job> jobs) {
        releaseClick();
        queue.clear();
        queue.addAll(jobs);
        current = null;
        note = "";
    }

    /** Drops all work and releases the use key. */
    public synchronized void stop() {
        releaseClick();
        queue.clear();
        current = null;
    }

    public synchronized String note() {
        return note;
    }

    @Override
    public synchronized boolean isActive() {
        return current != null || !queue.isEmpty();
    }

    @Override
    public synchronized PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (ctx.player() == null || ctx.world() == null) {
            return null;
        }
        if (current == null) {
            current = pollNearest();
            if (current == null) {
                return null;
            }
            begin();
        }
        PathingCommand pause = new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        BlueprintRepairSession.CellObservation obs = BlueprintStateHelper.observe(ctx.world(), current.pos());
        if (!obs.loaded() || !current.block().equals(obs.block())) {
            return next("block changed", pause); // the repair session judges what is there now
        }
        if (BlockStateSpec.clicksToAdjust(current.block(), obs.properties(), current.want()) == 0) {
            return next(null, pause); // reads as wanted; the session confirms it after its settle window
        }
        if (++jobTicks > MAX_JOB_TICKS) {
            return next("timed out adjusting " + current.block() + " at " + current.pos().toShortString(), pause);
        }
        if (clicks >= clickBudget) {
            return next("click budget spent on " + current.block() + " at " + current.pos().toShortString(), pause);
        }
        if (closeIn && ++closeInTicks > CLOSE_IN_TICKS) {
            return next("no clear click on " + current.block() + " at " + current.pos().toShortString(), pause);
        }
        double reach = ctx.playerController().getBlockReachDistance();
        switch (stage) {
            case WALK -> {
                Goal goal = closeIn ? new GoalGetToBlock(current.pos()) : new GoalNear(current.pos(), 2);
                Optional<Rotation> rot = RotationUtils.reachable(ctx, current.pos(), reach);
                if (rot.isPresent() && ctx.player().onGround() && (!closeIn || goal.isInGoal(ctx.playerFeet()))) {
                    stage = Stage.AIM;
                    aimTicks = 0;
                    return pause;
                }
                if (calcFailed && jobTicks > 40) {
                    return next("no route to " + current.pos().toShortString(), pause);
                }
                return new PathingCommand(goal, PathingCommandType.SET_GOAL_AND_PATH);
            }
            case AIM -> {
                Optional<Rotation> rot = RotationUtils.reachable(ctx, current.pos(), reach);
                if (rot.isEmpty()) {
                    stage = Stage.WALK;
                    return pause;
                }
                baritone.getLookBehavior().updateTarget(rot.get(), true);
                // press use only once the crosshair is on the block: vanilla sends the use packet
                if (current.pos().equals(ctx.getSelectedBlock().orElse(null))) {
                    beforeClick = obs.properties();
                    baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, true);
                    clicks++;
                    waitTicks = 0;
                    stage = Stage.WAIT;
                } else if (++aimTicks >= AIM_TICKS && !closeIn) {
                    closeIn = true; // something else is under the crosshair: walk right up to the cell
                    stage = Stage.WALK;
                }
                return pause;
            }
            case WAIT -> {
                baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                boolean changed = !adjustable(obs.properties()).equals(adjustable(beforeClick));
                if (changed || ++waitTicks >= WAIT_TICKS) {
                    stage = Stage.AIM; // reread, then click again only if it still reads wrong
                }
                return pause;
            }
        }
        return pause;
    }

    /** The queued job closest to the player, so the bot does not cross the room and back between cells. */
    private Job pollNearest() {
        Job best = null;
        double bd = Double.MAX_VALUE;
        for (Job j : queue) {
            double d = ctx.player() == null ? 0 : j.pos().distToCenterSqr(ctx.player().position());
            if (d < bd) {
                bd = d;
                best = j;
            }
        }
        if (best != null) {
            queue.remove(best);
        }
        return best;
    }

    private Map<String, String> adjustable(Map<String, String> props) {
        return BlockStateSpec.propsOfKind(current.block(), props, BlockStateSpec.PropKind.ADJUST);
    }

    private void begin() {
        stage = Stage.WALK;
        closeIn = false;
        closeInTicks = 0;
        aimTicks = 0;
        jobTicks = 0;
        waitTicks = 0;
        clicks = 0;
        BlueprintRepairSession.CellObservation obs = BlueprintStateHelper.observe(ctx.world(), current.pos());
        int need = obs.loaded() && current.block().equals(obs.block())
                ? BlockStateSpec.clicksToAdjust(current.block(), obs.properties(), current.want()) : 0;
        clickBudget = need + EXTRA_CLICKS;
        beforeClick = obs.properties();
    }

    private PathingCommand next(String why, PathingCommand pause) {
        releaseClick();
        if (why != null) {
            note = why;
            logDirect("blueprint adjust: " + why);
        }
        current = pollNearest();
        if (current != null) {
            begin();
        }
        return pause;
    }

    private void releaseClick() {
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
    }

    @Override
    public synchronized void onLostControl() {
        releaseClick();
        queue.clear();
        current = null;
    }

    @Override
    public String displayName0() {
        Job j = current;
        return "Blueprint adjust " + (j == null ? "(idle)" : j.block() + " " + j.pos().toShortString());
    }

    @Override
    public double priority() {
        return 2;
    }
}

/*
 * Ostinato: fully headless 26.3 protocol bot (Phase 3). New file, replaces no Baritone code.
 *
 * Ostinato: A* runs on a single daemon worker. The tick thread installs paths and owns execution.
 * The executor writes forced inputs and look targets exactly as on the client.
 */
package baritone.headless;

import baritone.Baritone;
import baritone.api.context.BotContext;
import baritone.api.context.BotContextScope;
import baritone.api.pathing.calc.IPath;
import baritone.api.pathing.movement.IMovement;
import baritone.api.pathing.goals.Goal;
import baritone.api.utils.interfaces.IGoalRenderPos;
import baritone.api.pathing.path.IPathExecutor;
import baritone.api.pathing.calc.IPathFinder;
import baritone.api.behavior.IPathingBehavior;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.input.Input;
import baritone.api.utils.PathCalculationResult;
import baritone.pathing.calc.AStarPathFinder;
import baritone.pathing.movement.CalculationContext;
import baritone.pathing.movement.MovementHelper;
import baritone.pathing.path.PathExecutor;
import baritone.utils.ToolSet;
import baritone.utils.pathing.Favoring;

import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

public final class HeadlessPathingBehavior implements IPathingBehavior {

    private final HeadlessBaritone host;

    private volatile Goal goal;
    private PathExecutor executor;
    private volatile boolean finished;

    HeadlessPathingBehavior(HeadlessBaritone host) {
        this.host = host;
    }

    // Ostinato: only the bot tick owns goal/executor/context; the worker publishes a path, never packets.
    private final java.util.concurrent.ExecutorService planner = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "headless-astar");
        thread.setDaemon(true);
        return thread;
    });
    private java.util.concurrent.Future<PathCalculationResult> pending;
    private AStarPathFinder finder;
    private volatile String status = "idle";
    private volatile long lastSearchMs = -1L;
    private int executionFailRetries;
    private BetterBlockPos lastFailedStart;
    private Goal lastFailedGoal;
    private int sameGoalFailures;
    private long lastFailureMs;


    // Ostinato: same start-retry map and timeout policy as client PathingBehavior.findPathInNewThread.
    private final HashMap<BetterBlockPos, Long> plannedStarts = new HashMap<>();
    private Goal plannedStartsGoal;
    private boolean mayEscalate;
    private boolean planAhead;

    private static boolean sameGoal(Goal a, Goal b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        return a.getClass() == b.getClass() && a.toString().equals(b.toString());
    }

    /** Ostinato: queue A*; true means accepted, not that a path has already been found. */
    public boolean gotoGoal(Goal goal) {
        if (goal != null && sameGoal(this.goal, goal) && (planning() || executor != null)) {
            return true;
        }
        if (goal != null && sameGoalFailures >= 2 && sameGoal(goal, lastFailedGoal)
                && System.currentTimeMillis() - lastFailureMs < 5000L
                && computePathStart().equals(lastFailedStart)) {
            return false;
        }
        cancelEverything();
        startSearch(goal, false);
        return true;
    }

    /**
     * Ostinato: start A* without clearing keys. A partial sneak-bridge must keep sneak
     * held through the wait; cancelEverything() would drop the bot off the 1-wide edge.
     *
     * Ostinato: first search uses primaryTimeoutMS/failureTimeoutMS (defaults 500/2000),
     * unchanged. A later segment uses planAhead timeouts. A timeout with nodes still
     * open retries from the same start with the client's doubling cap (failureTimeoutMaxMS).
     */
    /** Mirror of client PathingBehavior.pathStart() plus water-surface snap so A* never starts on an unwalkable edge or bobbing water top. */
    private BetterBlockPos computePathStart() {
        var ctx = host.getPlayerContext();
        BetterBlockPos feet = ctx.playerFeet();
        if (!MovementHelper.canWalkOn(ctx, feet.below())) {
            if (ctx.entity().onGround()) {
                double playerX = ctx.entity().position().x;
                double playerZ = ctx.entity().position().z;
                java.util.ArrayList<BetterBlockPos> closest = new java.util.ArrayList<>(9);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        closest.add(new BetterBlockPos(feet.x + dx, feet.y, feet.z + dz));
                    }
                }
                closest.sort(java.util.Comparator.comparingDouble(pos ->
                        ((pos.x + 0.5D) - playerX) * ((pos.x + 0.5D) - playerX)
                        + ((pos.z + 0.5D) - playerZ) * ((pos.z + 0.5D) - playerZ)));
                for (int i = 0; i < 4; i++) {
                    BetterBlockPos possibleSupport = closest.get(i);
                    double xDist = Math.abs((possibleSupport.x + 0.5D) - playerX);
                    double zDist = Math.abs((possibleSupport.z + 0.5D) - playerZ);
                    if (xDist > 0.8 && zDist > 0.8) {
                        continue;
                    }
                    if (MovementHelper.canWalkOn(ctx, possibleSupport.below())
                            && MovementHelper.canWalkThrough(ctx, possibleSupport)
                            && MovementHelper.canWalkThrough(ctx, possibleSupport.above())) {
                        return possibleSupport;
                    }
                }
            } else {
                // Midair / bobbing at water surface: check 1..2 blocks below for a valid standing/swimming cell
                if (MovementHelper.canWalkOn(ctx, feet.below().below())) {
                    return feet.below();
                }
                if (MovementHelper.isWater(ctx, feet.below()) && MovementHelper.canWalkOn(ctx, feet.below(2))) {
                    return feet.below();
                }
            }
        }
        return feet;
    }

    private void startSearch(Goal goal, boolean planAhead) {
        if (goal == null) {
            cancelEverything();
            this.finished = true;
            this.status = "idle";
            return;
        }
        BetterBlockPos start = computePathStart();
        if (goal.isInGoal(start)) {
            // Already at goal: do not spin A* or set goal!=null (which falsely reports isPathing()==true
            // and endlessly resets TenorClef's MovementProgressChecker on stuck interactions/pickups).
            cancelEverything();
            this.finished = true;
            this.status = "arrived";
            return;
        }
        this.finished = false;
        this.goal = goal;
        this.planAhead = planAhead;
        boolean allowPlace = Baritone.settings().allowPlace.value;
        boolean hasThrowaway = allowPlace && host.hasGenericThrowaway();
        int throwawayCount = host.countGenericThrowaway();
        String hotbar = host.describeHotbar();
        var searchBsi = host.bsi() instanceof HeadlessBlockStateInterface hbsi
                ? new HeadlessBlockStateInterface(hbsi.store(), hbsi.minY(), hbsi.height())
                : host.bsi();
        CalculationContext context = new CalculationContext(host, searchBsi,
                new ToolSet(host.getPlayerContext().entity()), hasThrowaway, searchBsi.minY(), searchBsi.height());
        host.setCalculationContext(context);

        long primary;
        long failure;
        if (planAhead) {
            primary = Baritone.settings().planAheadPrimaryTimeoutMS.value;
            failure = Baritone.settings().planAheadFailureTimeoutMS.value;
        } else {
            primary = Baritone.settings().primaryTimeoutMS.value;
            failure = Baritone.settings().failureTimeoutMS.value;
        }
        if (!Objects.equals(plannedStartsGoal, goal) || plannedStarts.size() > 512) {
            plannedStartsGoal = goal;
            plannedStarts.clear();
        }
        Long lastHere = plannedStarts.get(start);
        // Cap headless A* escalation so unreachable goals (e.g. treetop logs without throwaway blocks)
        // fail quickly and let TenorClef blacklist/switch targets instead of stalling 30s per attempt.
        long failureCap = hasThrowaway
                ? Math.min(4000L, Math.max(failure, Baritone.settings().failureTimeoutMaxMS.value))
                : failure;
        if (lastHere != null && hasThrowaway) {
            failure = Math.min(failureCap, Math.max(failure, Math.min(lastHere, failureCap) * 2));
            if (primary < failure) {
                System.out.println("[HeadlessPathing] A* retry from " + start + ", allowing the full " + failure + "ms");
                primary = failure;
            }
        }
        plannedStarts.put(start, primary);
        mayEscalate = hasThrowaway && failure < failureCap;

        finder = new AStarPathFinder(start, start.x, start.y, start.z, goal,
                new Favoring(null, context), context, 1);
        if (mayEscalate && goal instanceof IGoalRenderPos render && context.bsi != null
                && context.bsi.worldContainsLoadedChunk(render.getGoalPos().getX(), render.getGoalPos().getZ())) {
            finder.holdAtDrops = true;
        }
        AStarPathFinder search = finder;
        final long primaryMs = primary;
        final long failureMs = failure;
        System.out.println("[HeadlessPathing] A* start start=" + start + " goal=" + goal
                + " primaryMs=" + primaryMs + " failureMs=" + failureMs
                + " mayEscalate=" + mayEscalate + " planAhead=" + planAhead
                + " allowPlace=" + allowPlace + " hasThrowaway=" + hasThrowaway
                + " throwawayCount=" + throwawayCount + " " + hotbar);
        final BotContext boundCtx = BotContextScope.currentOrNull();
        pending = planner.submit(() -> {
            long t0 = System.nanoTime();
            try {
                if (boundCtx != null) {
                    return BotContextScope.callWith(boundCtx, () -> search.calculate(primaryMs, failureMs));
                }
                return search.calculate(primaryMs, failureMs);
            } finally {
                lastSearchMs = Math.max(0L, (System.nanoTime() - t0) / 1_000_000L);
            }
        });
        status = "planning " + goal;
    }

    /** Ostinato: hand off a completed search and advance exactly one executor tick. */
    public void tick() {
        if (pending != null) {
            if (!pending.isDone()) return;
            try {
                PathCalculationResult result = pending.get();
                AStarPathFinder done = finder;
                boolean timedOut = done != null && done.timedOut();
                boolean escalate = mayEscalate;
                Optional<IPath> path = result.getPath();
                pending = null;
                finder = null;
                PathCalculationResult.Type type = result.getType();
                int length = path.isPresent() ? path.get().length() : 0;
                String dest = path.isPresent() ? String.valueOf(path.get().getDest()) : "none";
                int nodes = path.isPresent() ? path.get().getNumNodesConsidered() : -1;
                System.out.println("[HeadlessPathing] A* result type=" + type
                        + " timedOut=" + timedOut
                        + " pathLength=" + length
                        + " dest=" + dest
                        + " nodes=" + nodes
                        + " start=" + host.getPlayerContext().playerFeet()
                        + " goal=" + goal
                        + " mayEscalate=" + escalate
                        + " planAhead=" + planAhead
                        + " allowPlace=" + Baritone.settings().allowPlace.value
                        + " hasThrowaway=" + (goal != null && host.hasGenericThrowaway())
                        + " throwawayCount=" + host.countGenericThrowaway()
                        + " " + host.describeHotbar());
                if (path.isEmpty() || length < 2) {
                    // Ostinato: match the client. A timeout with nodes still open is not a final
                    // failure while a longer search from the same start is still allowed.
                    if (type == PathCalculationResult.Type.FAILURE && timedOut && escalate && goal != null) {
                        Goal target = goal;
                        startSearch(target, planAhead);
                        return;
                    }
                    String reason;
                    if (type == PathCalculationResult.Type.FAILURE && timedOut) {
                        reason = "no path (timeout)";
                    } else if (type == PathCalculationResult.Type.FAILURE) {
                        reason = "no path";
                    } else if (type == PathCalculationResult.Type.CANCELLATION) {
                        reason = "cancelled";
                    } else {
                        reason = "no path (" + type + ")";
                    }
                    if (type == PathCalculationResult.Type.FAILURE && goal != null) {
                        BetterBlockPos feetNow = host.getPlayerContext().playerFeet();
                        if (feetNow.equals(lastFailedStart) && sameGoal(goal, lastFailedGoal)) {
                            sameGoalFailures++;
                        } else {
                            lastFailedStart = feetNow;
                            lastFailedGoal = goal;
                            sameGoalFailures = 1;
                        }
                        lastFailureMs = System.currentTimeMillis();
                    }
                    status = goal != null && goal.isInGoal(host.getPlayerContext().playerFeet()) ? "arrived" : reason;
                    cancelEverything();
                    finished = true;
                    return;
                }
                sameGoalFailures = 0;
                lastFailedStart = null;
                lastFailedGoal = null;
                executor = new PathExecutor(host, path.get());
                status = "executing " + goal;
                System.out.println("[HeadlessPathing] installed " + describePath(path.get()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                status = "planning interrupted";
                cancelEverything();
                finished = true;
                return;
            } catch (Exception e) {
                status = "planning failed: " + e;
                cancelEverything();
                finished = true;
                System.err.println("[HeadlessPathing] " + status);
                return;
            }
        }
        PathExecutor current = executor;
        if (current == null) return;
        current.onTick(); // returns safe-to-cancel, NOT path completion
        if (current.finished() || current.failed()) {
            boolean failed = current.failed();
            Goal target = goal;
            boolean arrived = target != null && target.isInGoal(host.getPlayerContext().playerFeet());
            System.out.println("[HeadlessPathing] segment end failed=" + failed + " arrived=" + arrived
                    + " finished=" + current.finished() + " feet=" + host.getPlayerContext().playerFeet()
                    + " goal=" + target);
            if (arrived) {
                cancelEverything();
                finished = true;
                status = "arrived";
            } else if (target != null && (!failed || executionFailRetries < 3)) {
                // Ostinato: drop only the finished executor. Keep sneak (and only sneak)
                // while A* plans the next segment so a 1-wide sneak-bridge does not fall.
                // Leaving sprint/forward held overshoots the dest on solid ground, the
                // next path is calculated from the old feet, and the executor fails.
                // If we did already drift off the new path, replan from current feet.
                if (failed) {
                    executionFailRetries++;
                    System.out.println("[HeadlessPathing] execution failed, replan "
                            + executionFailRetries + "/3 from " + host.getPlayerContext().playerFeet());
                } else {
                    executionFailRetries = 0;
                }
                executor = null;
                releaseTravelKeysKeepSneak();
                startSearch(target, true);
            } else {
                cancelEverything();
                finished = true;
                status = "execution failed";
            }
        }
    }

    private static String describePath(IPath path) {
        StringBuilder out = new StringBuilder();
        out.append("nodes=").append(path.length()).append(" dest=").append(path.getDest());
        for (IMovement movement : path.movements()) {
            out.append(" | ").append(movement.getClass().getSimpleName())
                    .append(' ').append(movement.getSrc()).append("->").append(movement.getDest());
        }
        return out.toString();
    }

    // Ostinato: cancel also invalidates unpublished results, including searches already completing.
    public void close() {
        cancelEverything();
        planner.shutdownNow();
        try {
            planner.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public String status() {
        return status;
    }

    public long lastSearchMs() {
        return lastSearchMs;
    }

    /** Ostinato: true while A* is running (including the wait between partial path segments). */
    public boolean planning() {
        return pending != null && !pending.isDone();
    }

    public boolean finished() {
        return finished;
    }

    // ------------------------------------------------------------------ IPathingBehavior

    @Override
    public BetterBlockPos pathStart() {
        return host.getPlayerContext().playerFeet();
    }

    @Override
    public Optional<Double> estimatedTicksToGoal() {
        return Optional.empty();
    }

    @Override
    public Goal getGoal() {
        return goal;
    }

    @Override
    public boolean isPathing() {
        if (executor != null) {
            return true;
        }
        if (goal != null && sameGoalFailures > 0 && sameGoal(goal, lastFailedGoal)) {
            return false;
        }
        return goal != null;
    }

    @Override
    public boolean cancelEverything() {
        boolean was = goal != null;
        if (finder != null) finder.cancel();
        if (pending != null) pending.cancel(false);
        pending = null;
        finder = null;
        executor = null;
        goal = null;
        plannedStarts.clear();
        plannedStartsGoal = null;
        mayEscalate = false;
        planAhead = false;
        var in = host.getInputOverrideHandler();
        boolean preserveRightClick = baritone.altoclef.AltoClefSettings.getInstance().isInteractionPaused()
                && in.isInputForcedDown(Input.CLICK_RIGHT);
        in.clearAllKeys();
        if (preserveRightClick) {
            in.setInputForceState(Input.CLICK_RIGHT, true);
        }
        host.getPlayerContext().playerController().resetBlockRemoving();
        executionFailRetries = 0;
        return was;
    }

    /** Keep sneak only, so inter-segment planning does not sprint off the dest. */
    private void releaseTravelKeysKeepSneak() {
        var in = host.getInputOverrideHandler();
        boolean sneak = in.isInputForcedDown(Input.SNEAK);
        in.clearAllKeys();
        if (sneak) {
            in.setInputForceState(Input.SNEAK, true);
        }
    }

    /** Ostinato: operator cancel. Planning failures set their own status after {@link #cancelEverything()}. */
    void noteCancelled() {
        status = "idle";
        finished = false;
    }

    @Override
    public void forceCancel() {
        cancelEverything();
    }

    @Override
    public void requestPause() {
    }

    @Override
    public boolean isSafeToCancel() {
        return true;
    }

    @Override
    public Optional<? extends IPathFinder> getInProgress() {
        return Optional.ofNullable(finder);
    }

    @Override
    public IPathExecutor getCurrent() {
        return executor;
    }

    @Override
    public IPathExecutor getNext() {
        return null;
    }
}

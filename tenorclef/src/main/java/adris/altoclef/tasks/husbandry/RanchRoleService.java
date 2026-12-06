package adris.altoclef.tasks.husbandry;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.tasksystem.Task;

import java.util.List;
import java.util.Locale;

/**
 * TenorClef singleton service owning recurring ranch pen assignments, policy, and metrics,
 * wired into Ostinato's RTS {@code RoleBehavior} via {@link RanchBridge}.
 */
public final class RanchRoleService {

    private static final RanchRoleService INSTANCE = new RanchRoleService();

    private final RanchScheduler scheduler = new RanchScheduler();
    private volatile RanchCycleTask activeCycleTask = null;
    private volatile boolean roleAssignedByOstinato = false;
    private volatile long visitIntervalMs = RanchScheduler.DEFAULT_VISIT_INTERVAL_TICKS * 50L;
    private volatile String lastOrderLine = "role idle";

    private RanchRoleService() {
    }

    public static RanchRoleService get() {
        return INSTANCE;
    }

    public RanchScheduler scheduler() {
        return scheduler;
    }

    public int activePenCount() {
        return scheduler.activePenCount();
    }

    public boolean isVisitActive() {
        RanchCycleTask t = activeCycleTask;
        return t != null && !t.isFinished();
    }

    public RanchPenAssignment addPen(RanchCommandParser.PenSpec spec, PenBounds pen) {
        String id = spec.name();
        if (id == null || id.isBlank()) {
            id = defaultPenId(spec.species());
        }
        RanchPenAssignment assignment = new RanchPenAssignment(
                id,
                spec.species(),
                pen,
                spec.targetAdults(),
                spec.minFloor(),
                spec.cullCap(),
                spec.cullEnabled(),
                spec.leadCount(),
                spec.transportMode());
        scheduler.addOrReplacePen(assignment);
        return assignment;
    }

    private String defaultPenId(AnimalSpecies species) {
        String base = species.plural().toLowerCase(Locale.ROOT);
        List<RanchPenAssignment> existing = scheduler.pens();
        boolean taken = existing.stream().anyMatch(p -> p.id().equalsIgnoreCase(base));
        if (!taken) {
            return base;
        }
        for (int n = 2; n <= 32; n++) {
            String cand = base + "-" + n;
            boolean used = existing.stream().anyMatch(p -> p.id().equalsIgnoreCase(cand));
            if (!used) {
                return cand;
            }
        }
        return base + "-" + (existing.size() + 1);
    }

    /**
     * Starts the recurring ranch role via Ostinato's RTS {@code #role rancher ...} command
     * (using strictly {@code baritone.api.command.manager.ICommandManager}) so Ostinato's
     * {@code RoleBehavior} owns the bounded visit schedule.
     */
    public String startRole(AltoClef mod, RanchCommandParser.StartSpec spec) {
        if (scheduler.activePenCount() == 0) {
            return "no pens assigned (add pens with @ranch add <species> <cap> ...)";
        }
        int intervalSec = spec != null ? spec.intervalSec() : 60;
        long intervalTicks = intervalSec * 20L;
        long nowTick = (mod != null && mod.getWorld() != null) ? mod.getWorld().getTime() : 0L;
        this.visitIntervalMs = intervalSec * 1000L;
        scheduler.start(intervalTicks, nowTick);

        StringBuilder roleCmd = new StringBuilder("role rancher");
        if (intervalSec != 60) {
            roleCmd.append(" interval=").append(intervalSec);
        }
        if (spec != null && spec.hasChest()) {
            roleCmd.append(" chest=").append(spec.chestX()).append(',').append(spec.chestY()).append(',').append(spec.chestZ());
        }
        if (mod != null && mod.getClientBaritone() != null) {
            try {
                mod.getClientBaritone().getCommandManager().execute(roleCmd.toString());
            } catch (RuntimeException e) {
                Debug.logWarning("RANCH: could not assign Ostinato role '" + roleCmd + "': " + e.getMessage());
            }
        }
        return "ranch role started (" + roleCmd + ", " + scheduler.activePenCount() + " pen(s))";
    }

    /** Stops the recurring ranch role cleanly and sets Ostinato back to {@code #role idle}. */
    public String stopRole(AltoClef mod) {
        scheduler.stop();
        cancelActiveVisit(mod);
        if (roleAssignedByOstinato && mod != null && mod.getClientBaritone() != null) {
            roleAssignedByOstinato = false;
            try {
                mod.getClientBaritone().getCommandManager().execute("role idle");
            } catch (RuntimeException ignored) {
            }
        }
        return "ranch role stopped (" + scheduler.metrics().summary() + ")";
    }

    public String clearAll(AltoClef mod) {
        String msg = stopRole(mod);
        scheduler.clearPens();
        scheduler.resetMetrics();
        return "ranch cleared (" + msg + ")";
    }

    /** Runs one immediate bounded ranch cycle across all assigned pens. */
    public boolean runImmediateCycle(AltoClef mod) {
        if (mod == null || mod.getWorld() == null || mod.getPlayer() == null) {
            return false;
        }
        if (scheduler.activePenCount() == 0 || isVisitActive()) {
            return false;
        }
        long nowTick = mod.getWorld().getTime();
        if (!scheduler.isRunning()) {
            scheduler.start(Math.max(RanchScheduler.MIN_VISIT_INTERVAL_TICKS, visitIntervalMs / 50L), nowTick);
        } else {
            scheduler.triggerImmediateCycle(nowTick);
        }
        return launchVisitTask(mod);
    }

    // ---- Ostinato IRanchRoleRunner callbacks (via RanchBridge) ----

    public String onRoleAssigned(String orderLine, long intervalMs) {
        this.roleAssignedByOstinato = true;
        this.lastOrderLine = orderLine == null ? "role rancher" : orderLine;
        this.visitIntervalMs = Math.max(5_000L, intervalMs);
        AltoClef mod = AltoClef.getInstance();
        long nowTick = (mod != null && mod.getWorld() != null) ? mod.getWorld().getTime() : 0L;
        scheduler.start(this.visitIntervalMs / 50L, nowTick);
        return describe();
    }

    public void onRoleStopped() {
        this.roleAssignedByOstinato = false;
        scheduler.stop();
        cancelActiveVisit(AltoClef.getInstance());
    }

    /**
     * Called by Ostinato's {@code RoleBehavior} ONLY when the bounded schedule says a visit cycle is due.
     */
    public boolean startScheduledVisit() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getWorld() == null || mod.getPlayer() == null) {
            return false;
        }
        if (scheduler.activePenCount() <= 0 || isVisitActive()) {
            return false;
        }
        // Do not clobber an unrelated active user task; wait for the next scheduled check.
        Task current = mod.getUserTaskChain().getCurrentTask();
        if (current != null && !current.isFinished()) {
            return false;
        }
        long nowTick = mod.getWorld().getTime();
        if (!scheduler.isRunning()) {
            scheduler.start(Math.max(RanchScheduler.MIN_VISIT_INTERVAL_TICKS, visitIntervalMs / 50L), nowTick);
        }
        scheduler.triggerImmediateCycle(nowTick);
        return launchVisitTask(mod);
    }

    private boolean launchVisitTask(AltoClef mod) {
        List<RanchPenAssignment> pens = scheduler.pens();
        if (pens.isEmpty()) {
            return false;
        }
        // Advance scheduler into cycleInProgress so recordVisitResult increments cyclesCompleted cleanly.
        scheduler.pollNextVisit(mod.getWorld().getTime());
        RanchCycleTask task = new RanchCycleTask(scheduler, pens, () -> activeCycleTask = null);
        activeCycleTask = task;
        Debug.logMessage("RANCH: starting scheduled visit across " + pens.size() + " pen(s)");
        mod.runUserTask(task, () -> activeCycleTask = null);
        return true;
    }

    private void cancelActiveVisit(AltoClef mod) {
        RanchCycleTask task = activeCycleTask;
        if (task != null) {
            task.requestCancel();
            activeCycleTask = null;
        }
        if (mod != null) {
            Task current = mod.getUserTaskChain().getCurrentTask();
            if (current instanceof RanchCycleTask || current instanceof PenHusbandryTask) {
                mod.cancelUserTask();
            }
        }
    }

    public String describe() {
        String state = isVisitActive() ? "visiting" : (scheduler.isRunning() ? "scheduled" : "idle");
        return state + " " + scheduler.metrics().summary();
    }

    public String detailedStatus() {
        StringBuilder sb = new StringBuilder();
        sb.append("RANCH [").append(describe()).append(", interval=").append(visitIntervalMs / 1000L).append("s]");
        if (isVisitActive() && activeCycleTask != null) {
            sb.append(" | active: ").append(activeCycleTask.getStatusLine());
        }
        for (RanchPenAssignment pen : scheduler.pens()) {
            RanchScheduler.PenStats st = scheduler.statsForPen(pen.id());
            sb.append("\n  - ").append(pen.describe());
            if (st != null) {
                sb.append(" => ").append(st.summary());
            }
        }
        return sb.toString();
    }
}

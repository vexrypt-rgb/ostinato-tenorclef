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

package baritone.behavior;

import baritone.Baritone;
import baritone.altoclef.AltoClefSettings;
import baritone.api.context.BotContext;
import baritone.api.context.BotContextScope;
import baritone.api.event.events.TickEvent;
import baritone.api.schematic.ISchematic;
import baritone.api.utils.Helper;
import baritone.swarm.center.feed.CenterFeed;
import baritone.swarm.center.host.CenterFeedService;
import baritone.swarm.lease.BotLeaseGuard;
import baritone.process.BlueprintAdjustProcess;
import baritone.swarm.rts.BlockStateSpec;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.swarm.rts.RoleOrder;
import baritone.swarm.rts.ScaffoldTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.Block;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ostinato: RTS mode live blueprint watch, state-aware verification, and scoped repair.
 * Watches one active blueprint file written by the command center, compares ONLY active blueprint cells against
 * client-visible world state, reports matched cells and discrepancies (including wrong-state and unsupported
 * explicit properties), and executes bounded, settle-verified ordinary-placement repairs that invalidate
 * stale pending work immediately when a live edit changes or removes a target cell.
 */
public final class BlueprintBehavior extends Behavior implements Helper {

    private static final int CHECK_TICKS = 20;

    private volatile String watching;
    private volatile int[] part; // Ostinato: this bot's share of a split live build (x/z columns), or null
    private volatile long generation;
    private boolean leased;
    private long leaseMissingSince = -1;
    private volatile boolean stopRequested;
    private volatile boolean inMemory; // Ostinato: scoped repair of a baseline's cells; no .ost file backs it
    private int repairProgress = -1;
    private ScaffoldTracker tracker; // Ostinato: what the repair placed around the region, taken down once it ends
    private java.util.Set<String> repairMaterials = java.util.Set.of();
    private volatile boolean cleaning;
    private List<int[]> cleanupCells = List.of();
    private int cleanupRestarts;
    private int cleanupLeft = -1;
    private int cleanupProgressTick;
    private volatile String cleanupNote = "";
    private static final int CLEANUP_STALL_TICKS = 600;
    private static final int CLEANUP_MAX_STARTS = 3;
    private int repairProgressTick;
    private AltoClefSettings.CellGuard installedGuard; // Ostinato: keeps a baseline repair off every other managed cell
    private AltoClefSettings.CellGuard previousGuard;
    private String lastText;
    private long lastFileMtime = Long.MIN_VALUE;
    private long lastFileSize = -1;
    private Blueprint current;
    private BlueprintRepairSession repairSession;
    private final Map<Long, Integer> liveAdjustTries = new java.util.HashMap<>(); // Ostinato: right-clicks per cell in a live build
    private Boolean savedAllowInventory; // Ostinato: allowInventory before the repair turned it on, or null
    private BlueprintRepairSession.Comparison lastComparison;
    private int tick;
    private String note = "";
    private int placed;
    private String lastStatusWritten;
    private long restartedMs;

    public BlueprintBehavior(Baritone baritone) {
        super(baritone);
    }

    public static Path dir() {
        BotContext ctx = BotContextScope.currentOrNull();
        if (ctx != null && ctx.configDir() != null) {
            return CenterFeedService.dir(ctx.settings(), ctx.configDir()).resolve("blueprints");
        }
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        Path game = mc != null ? mc.gameDirectory.toPath() : Path.of(".");
        return CenterFeedService.dir(Baritone.settings(), game).resolve("blueprints");
    }

    public void live(String name) {
        live(name, null);
    }

    /**
     * Ostinato: build {@code name} live; with {@code part} (x1,y1,z1,x2,y2,z2) only the cells in those columns. A
     * split build runs under a region lease on {@code part}; once held, losing it stops this bot's share.
     */
    public void live(String name, int[] part) {
        releaseGuard();
        watching = Blueprint.safeName(name);
        this.part = part == null ? null : part.clone();
        lastText = null;
        lastFileMtime = Long.MIN_VALUE;
        lastFileSize = -1;
        current = null;
        repairSession = null;
        lastComparison = null;
        lastStatusWritten = null;
        liveAdjustTries.clear();
        leased = false;
        leaseMissingSince = -1;
        generation++;
        stopRequested = false;
        inMemory = false;
    }

    /**
     * Compares {@code name} (or the active blueprint when {@code name} is null/blank) against client-visible
     * world state without modifying blocks, writes the status file with discrepancies, and returns a summary.
     */
    public String verify(String name) {
        String targetName = (name == null || name.isBlank()) ? watching : Blueprint.safeName(name);
        if (targetName == null) {
            throw new IllegalArgumentException("no active blueprint; pass blueprint verify <name>");
        }
        if (ctx.world() == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
        Blueprint bp = loadBlueprint(targetName);
        if (part != null && targetName.equals(watching)) {
            bp = bp.part(part);
        }
        BlueprintRepairSession.Comparison cmp = compareWorld(bp);
        // a repair of another blueprint says nothing about this one
        BlueprintRepairSession own = repairSession != null && targetName.equals(repairSession.blueprintName()) ? repairSession : null;
        if (targetName.equals(watching)) {
            lastComparison = cmp;
            placed = cmp.matched().size();
        }
        note = BlueprintRepairSession.summaryNote(cmp, baritone.getBuilderProcess().isActive(), own);
        writeStatusFile(targetName, bp, cmp, note, own);
        StringBuilder sb = new StringBuilder();
        sb.append(targetName).append(" v").append(bp.version()).append(": ")
                .append(cmp.matched().size()).append('/').append(bp.size()).append(" matched");
        if (cmp.transientIgnored() > 0) {
            sb.append(" (").append(cmp.transientIgnored()).append(" cells carry runtime states such as powered/lit, ignored)");
        }
        if (!cmp.discrepancies().isEmpty()) {
            sb.append(", ").append(cmp.discrepancies().size()).append(" discrepancies (")
                    .append(note).append(')');
            int limit = Math.min(8, cmp.discrepancies().size());
            for (int i = 0; i < limit; i++) {
                Blueprint.Discrepancy d = cmp.discrepancies().get(i);
                sb.append("\n  ").append(d.kind()).append(' ')
                        .append(d.x()).append(',').append(d.y()).append(',').append(d.z())
                        .append(' ').append(d.expected());
                if (!"-".equals(d.actual())) {
                    sb.append(" was ").append(d.actual());
                }
                if (!d.reason().isEmpty()) {
                    sb.append(" (").append(d.reason()).append(')');
                }
            }
            if (cmp.discrepancies().size() > limit) {
                sb.append("\n  ... and ").append(cmp.discrepancies().size() - limit).append(" more");
            }
        }
        return sb.toString();
    }

    /**
     * Starts a scoped, settle-verified repair session for {@code name}.
     * When {@code requestedKeys} is non-null and non-empty, ONLY those cells are targeted; otherwise targets
     * wrong-state cells (when {@code wrongStateOnly} is true) or all actionable discrepancies.
     */
    public String repair(String name, Set<Long> requestedKeys, boolean wrongStateOnly) {
        String targetName = (name == null || name.isBlank()) ? watching : Blueprint.safeName(name);
        if (targetName == null) {
            throw new IllegalArgumentException("no active blueprint; pass blueprint repair <name>");
        }
        if (ctx.world() == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
        releaseGuard();
        Path file = dir().resolve(Blueprint.fileName(targetName));
        String text = readFileText(file);
        Blueprint bp = Blueprint.read(targetName, text);
        if (part != null && targetName.equals(watching)) {
            bp = bp.part(part);
        } else {
            part = null;
        }
        watching = targetName;
        current = bp;
        lastText = text;
        recordFileStat(file);
        leased = false;
        leaseMissingSince = -1;
        stopRequested = false;
        inMemory = false;
        generation++;
        return beginRepair(targetName, bp, requestedKeys, wrongStateOnly);
    }

    /**
     * Ostinato: settle-verified repair of exactly the cells of {@code bp}, a blueprint built in memory from the
     * authorized restore cells of a {@link baritone.swarm.rts.RegionBaseline} ({@code #baseline repair}). No file is
     * watched, so a live edit of a design of the same name cannot redirect it, and nothing outside {@code bp} is
     * ever targeted. {@code protect} marks cells the builder and pathfinder must neither break nor place into (the
     * rest of the baseline: approved masonry, accepted openings, unclassified differences) for as long as the repair
     * runs. With {@code region}, the blocks the repair placed around it (scaffolding) are taken down afterwards.
     */
    public String repairCells(Blueprint bp, AltoClefSettings.CellGuard protect, int[] region) {
        if (bp == null || bp.size() == 0) {
            throw new IllegalArgumentException("nothing to repair");
        }
        if (ctx.world() == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
        releaseGuard();
        installGuard(protect);
        cleanupNote = "";
        java.util.Set<String> mats = new java.util.HashSet<>();
        for (Blueprint.Cell c : bp.cells()) {
            mats.add(c.block());
        }
        repairMaterials = mats;
        tracker = region == null ? null : new ScaffoldTracker(region, worldReader());
        String targetName = bp.name();
        part = null;
        watching = targetName;
        current = bp;
        lastText = null;
        lastFileMtime = Long.MIN_VALUE;
        lastFileSize = -1;
        leased = false;
        leaseMissingSince = -1;
        stopRequested = false;
        inMemory = true;
        generation++;
        return beginRepair(targetName, bp, null, false);
    }

    /** True while the builder is taking down scaffolding after a repair; the repair is not over until it is false. */
    public boolean cleaningUp() {
        return cleaning;
    }

    /** What the scaffolding cleanup of the last repair did, or empty. */
    public String cleanupNote() {
        return cleanupNote;
    }

    private boolean isScaffold(String blockId) {
        Block b = BlueprintStateHelper.lookupBlock(blockId);
        return b != null && (repairMaterials.contains(blockId)
                || Baritone.settings().acceptableThrowawayItems.value.contains(b.asItem()));
    }

    private void beginCleanup(String name) {
        ScaffoldTracker t = tracker;
        tracker = null;
        if (t == null || repairSession.state() == BlueprintRepairSession.SessionState.CANCELLED) {
            releaseGuard();
            return;
        }
        List<int[]> found = t.placedSince(worldReader(), this::isScaffold);
        if (found.isEmpty()) {
            cleanupNote = "no scaffolding left behind";
            releaseGuard();
            return;
        }
        cleanupCells = found;
        cleanupRestarts = 0;
        cleanupLeft = found.size();
        cleanupProgressTick = tick;
        cleaning = true;
        logDirect("blueprint: " + name + " taking down " + found.size() + " scaffolding blocks it placed");
        startCleanupBuild();
    }

    private void startCleanupBuild() {
        List<int[]> todo = remainingScaffold();
        int[] origin = new int[3];
        ISchematic schem = BlueprintStateHelper.clearSchematic(todo, origin);
        cleanupRestarts++;
        baritone.getBuilderProcess().build("blueprint scaffolding " + todo.size(), schem, new Vec3i(origin[0], origin[1], origin[2]));
    }

    private List<int[]> remainingScaffold() {
        List<int[]> left = new ArrayList<>();
        BlueprintRepairSession.WorldReader r = worldReader();
        for (int[] c : cleanupCells) {
            BlueprintRepairSession.CellObservation o = r.read(c[0], c[1], c[2]);
            if (o != null && o.loaded() && !o.isAir() && isScaffold(o.block())) {
                left.add(c);
            }
        }
        return left;
    }

    private void tickCleanup(String name) {
        List<int[]> left = remainingScaffold();
        if (left.isEmpty()) {
            finishCleanup(name, "took down " + cleanupCells.size() + " scaffolding blocks");
            return;
        }
        if (left.size() != cleanupLeft) {
            cleanupLeft = left.size();
            cleanupProgressTick = tick;
        }
        if (tick - cleanupProgressTick >= CLEANUP_STALL_TICKS) {
            finishCleanup(name, "left " + left.size() + " of " + cleanupCells.size() + " scaffolding blocks standing (no progress)");
        } else if (!baritone.getBuilderProcess().isActive()) {
            if (cleanupRestarts >= CLEANUP_MAX_STARTS) {
                finishCleanup(name, "left " + left.size() + " of " + cleanupCells.size() + " scaffolding blocks standing");
            } else {
                startCleanupBuild();
            }
        }
    }

    private void finishCleanup(String name, String result) {
        if (baritone.getBuilderProcess().isActive()) {
            baritone.getBuilderProcess().onLostControl();
        }
        cleanupNote = result;
        logDirect("blueprint: " + name + " " + result);
        releaseGuard();
    }

    private void installGuard(AltoClefSettings.CellGuard protect) {
        if (protect == null) {
            return;
        }
        AltoClefSettings acs = AltoClefSettings.getInstance();
        previousGuard = acs.ostinatoGuard();
        AltoClefSettings.CellGuard prev = previousGuard;
        installedGuard = (x, y, z) -> protect.test(x, y, z) || (prev != null && prev.test(x, y, z));
        acs.setOstinatoGuard(installedGuard);
    }

    /** Puts back the guard that was there before a baseline repair; idempotent, and leaves a newer guard alone. */
    private void releaseGuard() {
        restoreAllowInventory();
        tracker = null;
        cleaning = false;
        cleanupCells = List.of();
        if (installedGuard == null) {
            return;
        }
        AltoClefSettings acs = AltoClefSettings.getInstance();
        if (acs.ostinatoGuard() == installedGuard) {
            acs.setOstinatoGuard(previousGuard);
        }
        installedGuard = null;
        previousGuard = null;
    }

    /**
     * Ostinato: the builder only swaps items up from the main inventory with {@code allowInventory}; a repair of more
     * kinds than the hotbar holds stalls without it, so the repair turns it on and puts the old value back when it ends.
     */
    private void enableAllowInventory() {
        if (savedAllowInventory == null && !Baritone.settings().allowInventory.value) {
            savedAllowInventory = Boolean.FALSE;
            Baritone.settings().allowInventory.value = true;
            logDirect("blueprint: allowInventory on for the repair (restored when it ends)");
        }
    }

    private void restoreAllowInventory() {
        if (savedAllowInventory != null) {
            Baritone.settings().allowInventory.value = savedAllowInventory;
            savedAllowInventory = null;
        }
    }

    private String beginRepair(String targetName, Blueprint bp, Set<Long> requestedKeys, boolean wrongStateOnly) {
        enableAllowInventory();
        repairProgress = -1;
        repairProgressTick = tick;
        BlueprintRepairSession.WorldReader reader = worldReader();
        repairSession = new BlueprintRepairSession(bp, requestedKeys, wrongStateOnly, reader,
                BlueprintStateHelper::validateAgainstRegistry,
                BlueprintRepairSession.DEFAULT_SETTLE_TICKS,
                BlueprintRepairSession.DEFAULT_MAX_RETRIES);

        BlueprintRepairSession.Comparison cmp = compareWorld(bp);
        lastComparison = cmp;
        placed = cmp.matched().size();
        note = BlueprintRepairSession.summaryNote(cmp, false, repairSession);
        if (repairSession.isActive()) {
            BlueprintRepairSession.Action act = repairSession.tick(reader, false, false);
            applyRepairAction(bp, act);
        } else if (baritone.getBuilderProcess().isActive()) {
            baritone.getBuilderProcess().onLostControl();
        }
        writeStatusFile(targetName, bp, cmp, note, repairSession);
        return targetName + " v" + bp.version() + ": " + repairSession.statusNote();
    }

    public long generation() {
        return generation;
    }

    public String watchingName() {
        return watching;
    }

    public BlueprintRepairSession repairSession() {
        return repairSession;
    }

    public BlueprintRepairSession.Comparison lastComparison() {
        return lastComparison;
    }

    private String partKey() {
        int[] p = part;
        return p == null ? null : "r:" + baritone.getSwarmBehavior().dimLetter() + ":" + RoleOrder.boxText(p);
    }

    private String statusFile(String name) {
        return part == null ? Blueprint.statusName(name)
                : Blueprint.partStatusName(name, ctx.player() == null ? "bot" : ctx.player().getName().getString());
    }

    public void stop() {
        if (repairSession != null) {
            repairSession.cancel();
        }
        stopRequested = true;
    }

    public String describe() {
        String w = watching;
        if (w == null) {
            return "no live blueprint";
        }
        Blueprint b = current;
        int[] p = part;
        return "live " + w + (p == null ? "" : " part " + RoleOrder.boxText(p)) + (b == null ? " (waiting for " + dir().resolve(Blueprint.fileName(w)) + ")"
                : " v" + b.version() + " " + placed + "/" + b.size() + " placed" + (note.isEmpty() ? "" : ", " + note));
    }

    @Override
    public void onTick(TickEvent event) {
        if (event.getType() != TickEvent.Type.IN) {
            return;
        }
        if (stopRequested) {
            stopRequested = false;
            if (repairSession != null) {
                repairSession.cancel();
            }
            if (watching != null && baritone.getBuilderProcess().isActive()) {
                baritone.getBuilderProcess().onLostControl();
            }
            baritone.getBlueprintAdjustProcess().stop();
            if (watching != null && current != null && ctx.world() != null) {
                BlueprintRepairSession.Comparison cmp = compareWorld(current);
                writeStatusFile(watching, current, cmp,
                        repairSession != null ? "repair cancelled" : "stopped", repairSession);
            }
            logDirect("blueprint: stopped " + watching);
            releaseGuard();
            watching = null;
            part = null;
            inMemory = false;
            generation++;
            current = null;
            repairSession = null;
            lastComparison = null;
            lastText = null;
            lastFileMtime = Long.MIN_VALUE;
            lastFileSize = -1;
            lastStatusWritten = null;
            return;
        }
        String name = watching;
        if (name == null || ctx.player() == null || ctx.world() == null) {
            return;
        }
        tick++;
        boolean periodicCheck = (tick % CHECK_TICKS == 0);
        boolean activeRepair = repairSession != null && repairSession.isActive();

        // Keep background work proportional to active blueprints: only do full tick checks during active repair,
        // on periodic 1 s ticks, or when the single active blueprint file's mtime/size changed.
        Path file = dir().resolve(Blueprint.fileName(name));
        boolean fileChanged = !inMemory && hasFileChanged(file);
        if (!activeRepair && !periodicCheck && !fileChanged) {
            return;
        }

        // Ostinato: a split share keeps building only while its region lease is valid.
        if (periodicCheck) {
            String key = partKey();
            if (key != null && Baritone.settings().swarmLeases.value) {
                BotLeaseGuard g = baritone.getSwarmBehavior().leaseGuard();
                if (g != null && g.holds(key)) {
                    if (!leased) {
                        logDirect("blueprint: region lease " + key + " held");
                    }
                    leased = true;
                    leaseMissingSince = -1;
                } else if (leased) {
                    long now = System.currentTimeMillis();
                    if (leaseMissingSince < 0) {
                        leaseMissingSince = now;
                    } else if (now - leaseMissingSince > RoleBehavior.LEASE_GRACE_MS) {
                        logDirect("blueprint: region lease " + key + " ended; stopping this share");
                        stopRequested = true;
                        return;
                    }
                }
            }
        }

        if (!inMemory && (fileChanged || current == null)) {
            String text;
            try {
                text = Files.isRegularFile(file) ? Files.readString(file) : null;
            } catch (IOException e) {
                return; // the window is mid-rename; next check
            }
            if (text == null) {
                note = "no file yet";
                return;
            }
            recordFileStat(file);
            if (!text.equals(lastText)) {
                lastText = text;
                Blueprint updated;
                try {
                    updated = Blueprint.read(name, text);
                    if (part != null) {
                        updated = updated.part(part);
                    }
                } catch (RuntimeException e) {
                    note = "bad blueprint: " + e.getMessage();
                    logDirect("blueprint: " + note);
                    return;
                }
                current = updated;
                if (repairSession != null && repairSession.isActive()) {
                    // Immediate stale-target invalidation on live edit during repair.
                    boolean invalidated = repairSession.reconcile(updated, BlueprintStateHelper::validateAgainstRegistry);
                    if (invalidated) {
                        logDirect("blueprint: live edit updated repair targets for " + name + " v" + updated.version());
                    }
                } else {
                    repairSession = null;
                    restart(current, null);
                }
            }
        }

        Blueprint b = current;
        if (b == null) {
            return;
        }

        if (repairSession != null) {
            if (!repairSession.isActive()) {
                // Scoped repair already reached a terminal state (SUCCEEDED/PARTIAL/FAILED/CANCELLED):
                // never fall through and auto-restart full live building.
                if (cleaning) {
                    tickCleanup(name);
                    return;
                }
                releaseGuard();
                return;
            }
            boolean building = baritone.getBuilderProcess().isActive();
            boolean paused = building && baritone.getBuilderProcess().isPaused();
            BlueprintRepairSession.Action act = repairSession.tick(worldReader(), building, paused,
                    baritone.getBlueprintAdjustProcess().isActive());
            applyRepairAction(b, act);
            // Ostinato: a builder that searches forever never trips the retry count; no cell reaching its approved
            // state for DEFAULT_STALL_TICKS fails what is left and stops the builder.
            if (repairSession.isActive()) {
                int progress = repairSession.progress();
                if (progress != repairProgress) {
                    repairProgress = progress;
                    repairProgressTick = tick;
                } else if (tick - repairProgressTick >= BlueprintRepairSession.DEFAULT_STALL_TICKS) {
                    logDirect("blueprint: " + name + " made no progress for " + BlueprintRepairSession.DEFAULT_STALL_TICKS / 20
                            + " s; giving up on the remaining cells");
                    baritone.getBlueprintAdjustProcess().stop();
                    applyRepairAction(b, repairSession.failStalled(
                            "no progress for " + BlueprintRepairSession.DEFAULT_STALL_TICKS / 20 + " s (no route or no materials)",
                            baritone.getBuilderProcess().isActive()));
                }
            }
            if (!repairSession.isActive() || periodicCheck || fileChanged || act.kind() != BlueprintRepairSession.ActionKind.NONE) {
                BlueprintRepairSession.Comparison cmp = compareWorld(b);
                lastComparison = cmp;
                placed = cmp.matched().size();
                note = BlueprintRepairSession.summaryNote(cmp, baritone.getBuilderProcess().isActive(), repairSession);
                writeStatusFile(name, b, cmp, note, repairSession);
                if (!repairSession.isActive()) {
                    baritone.getBlueprintAdjustProcess().stop();
                    logDirect("blueprint: " + name + " " + repairSession.statusNote());
                    beginCleanup(name);
                    generation++;
                }
            }
            return;
        }

        if (!periodicCheck && !fileChanged) {
            return;
        }

        BlueprintRepairSession.Comparison cmp = compareWorld(b);
        lastComparison = cmp;
        boolean building = baritone.getBuilderProcess().isActive();
        placed = cmp.matched().size();
        boolean hasActionable = hasActionableDiscrepancy(cmp);
        if (cmp.allMatched()) {
            note = "done";
        } else if (building) {
            note = BlueprintRepairSession.summaryNote(cmp, true, null);
        } else if (baritone.getBlueprintAdjustProcess().isActive()) {
            note = "adjusting";
        } else if (startLiveAdjust(b, cmp)) {
            note = "adjusting";
        } else if (hasActionable && System.currentTimeMillis() - restartedMs > 10_000) {
            // Ostinato: the builder gave up or was taken over (a command, combat); pick the rest up again, at most
            // every 10 s so a build that cannot go on (no blocks) does not restart every second.
            restart(b, null);
            note = "resumed";
        } else {
            note = BlueprintRepairSession.summaryNote(cmp, false, null);
        }
        writeStatusFile(name, b, cmp, note, null);
    }

    private void applyRepairAction(Blueprint b, BlueprintRepairSession.Action act) {
        if (act == null || act.kind() == BlueprintRepairSession.ActionKind.NONE) {
            return;
        }
        if (act.kind() == BlueprintRepairSession.ActionKind.STOP_BUILDER) {
            if (baritone.getBuilderProcess().isActive()) {
                baritone.getBuilderProcess().onLostControl();
            }
            return;
        }
        if (act.kind() == BlueprintRepairSession.ActionKind.START_BUILDER) {
            baritone.getBlueprintAdjustProcess().stop();
            restart(b, act.targetCells(), act.replaceCells());
        }
        if (act.kind() == BlueprintRepairSession.ActionKind.ADJUST) {
            startAdjust(b, act.targetCells());
        }
    }

    /** Right-clicks the cells whose repeater delay, comparator mode or door / trapdoor / gate open still differs. */
    private void startAdjust(Blueprint b, Set<Long> keys) {
        List<BlueprintAdjustProcess.Job> jobs = new ArrayList<>();
        for (Blueprint.Cell c : b.cells()) {
            if (!keys.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                continue;
            }
            Map<String, String> want = BlockStateSpec.propsOfKind(c.block(), c.properties(), BlockStateSpec.PropKind.ADJUST);
            if (!want.isEmpty()) {
                jobs.add(new BlueprintAdjustProcess.Job(Blueprint.cellKey(c.x(), c.y(), c.z()),
                        new BlockPos(c.x(), c.y(), c.z()), c.block(), want));
            }
        }
        if (jobs.isEmpty()) {
            return;
        }
        if (baritone.getBuilderProcess().isActive()) {
            baritone.getBuilderProcess().onLostControl();
        }
        baritone.getBlueprintAdjustProcess().start(jobs);
        note = "adjusting " + jobs.size();
        logDirect("blueprint: " + b.name() + " v" + b.version() + " right-clicking " + jobs.size()
                + " cells (repeater delay, comparator mode, open)");
    }

    private void restart(Blueprint b, Set<Long> scopeKeys) {
        restart(b, scopeKeys, Set.of());
    }

    private void restart(Blueprint b, Set<Long> scopeKeys, Set<Long> replaceKeys) {
        restartedMs = System.currentTimeMillis();
        if (b.size() == 0 || (scopeKeys != null && scopeKeys.isEmpty())) {
            if (baritone.getBuilderProcess().isActive()) {
                baritone.getBuilderProcess().onLostControl();
            }
            note = b.size() == 0 ? "empty" : "idle";
            return;
        }
        int[] o = b.origin();
        ISchematic schem = BlueprintStateHelper.toSchematic(b, scopeKeys, replaceKeys);
        int supportedCount = 0;
        int unsupportedCount = 0;
        for (Blueprint.Cell c : b.cells()) {
            if (scopeKeys != null && !scopeKeys.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                continue;
            }
            if (BlueprintStateHelper.validateAgainstRegistry(c) != null
                    || !BlueprintRepairSession.cellProblems(b, c).isEmpty()) {
                unsupportedCount++;
            } else {
                supportedCount++;
            }
        }
        if (supportedCount == 0) {
            if (baritone.getBuilderProcess().isActive()) {
                baritone.getBuilderProcess().onLostControl();
            }
            note = unsupportedCount > 0 ? unsupportedCount + " unsupported" : "empty";
            return;
        }
        String label = (scopeKeys == null ? "blueprint " : "blueprint repair ") + b.name() + " v" + b.version();
        baritone.getBuilderProcess().build(label, schem, new Vec3i(o[0], o[1], o[2]));
        note = unsupportedCount > 0 ? unsupportedCount + " unsupported, building" : "building";
        logDirect("blueprint: " + b.name() + " v" + b.version() + " " + supportedCount
                + (scopeKeys == null ? " blocks" : " repair cells")
                + " at " + o[0] + "," + o[1] + "," + o[2]
                + (unsupportedCount > 0 ? " (" + unsupportedCount + " unsupported skipped)" : ""));
    }

    private BlueprintRepairSession.WorldReader worldReader() {
        return (x, y, z) -> BlueprintStateHelper.observe(ctx.world(), new BlockPos(x, y, z));
    }

    private BlueprintRepairSession.Comparison compareWorld(Blueprint b) {
        return BlueprintRepairSession.compare(b, worldReader(), BlueprintStateHelper::validateAgainstRegistry);
    }

    /**
     * Ostinato: a live build places blocks but the builder cannot right-click; cells whose block and placement are
     * right but whose repeater delay, comparator mode or open flag differ go to the adjuster, at most
     * {@link BlueprintRepairSession#DEFAULT_MAX_RETRIES} times per cell so a cell that will not turn cannot loop.
     */
    private boolean startLiveAdjust(Blueprint b, BlueprintRepairSession.Comparison cmp) {
        BlueprintRepairSession.WorldReader reader = worldReader();
        Set<Long> keys = new java.util.LinkedHashSet<>();
        Set<Long> wrong = new java.util.HashSet<>();
        for (Blueprint.Discrepancy d : cmp.discrepancies()) {
            if (d.kind() != Blueprint.DiscrepancyKind.WRONG_STATE) {
                continue;
            }
            long key = Blueprint.cellKey(d.x(), d.y(), d.z());
            wrong.add(key);
            Blueprint.Cell c = b.at(d.x(), d.y(), d.z());
            if (c == null || liveAdjustTries.getOrDefault(key, 0) >= BlueprintRepairSession.DEFAULT_MAX_RETRIES) {
                continue;
            }
            BlueprintRepairSession.CellObservation obs = reader.read(d.x(), d.y(), d.z());
            if (BlockStateSpec.need(c.block(), c.properties(), obs.block(), obs.properties()) == BlockStateSpec.Need.ADJUST) {
                keys.add(key);
            }
        }
        liveAdjustTries.keySet().retainAll(wrong); // a cell that came right (or was edited away) starts over
        if (keys.isEmpty()) {
            return false;
        }
        for (Long key : keys) {
            liveAdjustTries.merge(key, 1, Integer::sum);
        }
        startAdjust(b, keys);
        return baritone.getBlueprintAdjustProcess().isActive();
    }

    private static boolean hasActionableDiscrepancy(BlueprintRepairSession.Comparison cmp) {
        for (Blueprint.Discrepancy d : cmp.discrepancies()) {
            if (d.kind() == Blueprint.DiscrepancyKind.WRONG_STATE
                    || d.kind() == Blueprint.DiscrepancyKind.WRONG_BLOCK
                    || d.kind() == Blueprint.DiscrepancyKind.MISSING) {
                return true;
            }
        }
        return false;
    }

    private void writeStatusFile(String name, Blueprint b, BlueprintRepairSession.Comparison cmp,
                                 String statusNote, BlueprintRepairSession repair) {
        List<Blueprint.Discrepancy> allDiffs = mergeDiscrepancies(cmp, repair);
        String payload = Blueprint.writeStatus(b.version(), cmp.matched(), b.size(), statusNote, allDiffs);
        if (payload.equals(lastStatusWritten)) {
            return;
        }
        try {
            CenterFeed.writeAtomic(dir().resolve(statusFile(name)), payload);
            lastStatusWritten = payload;
        } catch (IOException ignored) {
            // next tick
        }
    }

    private static List<Blueprint.Discrepancy> mergeDiscrepancies(BlueprintRepairSession.Comparison cmp,
                                                                  BlueprintRepairSession repair) {
        Map<Long, Blueprint.Discrepancy> map = new LinkedHashMap<>();
        if (cmp != null) {
            for (Blueprint.Discrepancy d : cmp.discrepancies()) {
                map.put(Blueprint.cellKey(d.x(), d.y(), d.z()), d);
            }
        }
        if (repair != null) {
            for (Blueprint.Discrepancy f : repair.failedDiscrepancies()) {
                map.put(Blueprint.cellKey(f.x(), f.y(), f.z()), f);
            }
        }
        return new ArrayList<>(map.values());
    }

    private Blueprint loadBlueprint(String name) {
        Path file = dir().resolve(Blueprint.fileName(name));
        return Blueprint.read(name, readFileText(file));
    }

    private static String readFileText(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("blueprint file not found: " + file);
        }
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalArgumentException("could not read blueprint: " + e.getMessage());
        }
    }

    private boolean hasFileChanged(Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return lastFileMtime != Long.MIN_VALUE;
            }
            long mtime = Files.getLastModifiedTime(file).toMillis();
            long size = Files.size(file);
            return mtime != lastFileMtime || size != lastFileSize;
        } catch (IOException e) {
            return false;
        }
    }

    private void recordFileStat(Path file) {
        try {
            if (Files.isRegularFile(file)) {
                lastFileMtime = Files.getLastModifiedTime(file).toMillis();
                lastFileSize = Files.size(file);
            }
        } catch (IOException ignored) {
        }
    }

    static Block block(String id) {
        return BlueprintStateHelper.lookupBlock(id);
    }
}

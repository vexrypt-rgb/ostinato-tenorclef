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
import baritone.api.event.events.TickEvent;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.Helper;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.api.utils.input.Input;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.swarm.rts.ChestLeaseTable;
import baritone.swarm.rts.ContainerWithdrawPlanner;
import baritone.swarm.rts.RegionBaseline;
import baritone.swarm.rts.RegionBaseline.Finding;
import baritone.swarm.rts.RegionBaseline.PolicyMode;
import baritone.swarm.rts.RegionBaseline.Report;
import baritone.swarm.rts.RegionBaseline.Selection;
import baritone.swarm.rts.RegionBaseline.Verdict;
import baritone.swarm.rts.RegionSupplyPlan;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Ostinato: Region Upkeep v2 scheduled background coordinator and vanilla supply-chest withdrawal driver.
 * <p>
 * Background checks are strictly scheduled (bounded by each baseline's {@code checkIntervalTicks}) and bounded to saved
 * baselines belonging to the current world and dimension. Supply withdrawals reuse Phase 3's cooperative chest leases
 * ({@link ChestLeaseTable} via {@link SwarmBehavior#tryAcquireChestLease}) and act strictly as an ordinary player:
 * walking to the designated chest, aiming, right-clicking to open, inspecting live container slots, refusing atomically
 * on shortfall (zero partial broken claims), and withdrawing exact missing counts via {@link ContainerWithdrawPlanner}.
 */
public final class RegionUpkeepBehavior extends Behavior implements Helper {

    public enum Phase {
        IDLE,
        WITHDRAWING,
        REPAIRING
    }

    private static final long LEASE_TTL_MS = ChestLeaseTable.DEFAULT_TTL_MS;
    private static final int MAX_AUTO_RETRIES = 2;
    private static final int FILE_SCAN_INTERVAL_TICKS = 40;

    private final SupplyWithdrawProcess supplyProcess;

    private volatile Phase phase = Phase.IDLE;
    private volatile boolean stopRequested;
    private volatile boolean globallyPaused;

    // Active upkeep job state
    private String activeBaseline;
    private Selection activeSelection = Selection.NONE;
    private boolean activeBypassCap;
    private int[] activeRegionBox;
    private Map<String, Integer> activeBom = Map.of();
    private BlockPos activeChestPos;
    private String activeChestKey;
    private String activeLeaseOwner;

    // Scheduled background bookkeeping (bounded to saved baselines in the current world/dimension)
    private int tick;
    private int lastFileScanTick = -FILE_SCAN_INTERVAL_TICKS;
    private List<String> cachedBaselineNames = List.of();
    private int roundRobinIndex;

    private final Map<String, Integer> nextCheckTick = new HashMap<>();
    private final Map<String, String> lastStatusByBaseline = new HashMap<>();
    private final Map<String, String> lastShortfallByBaseline = new HashMap<>();
    private final Map<String, Boolean> pausedForReview = new HashMap<>();
    private final Map<String, String> suppressedDiffFingerprint = new HashMap<>();
    private final Map<String, String> lastReviewAlertFingerprint = new HashMap<>();
    private final Map<String, Integer> consecutiveFailures = new HashMap<>();

    public RegionUpkeepBehavior(Baritone baritone) {
        super(baritone);
        this.supplyProcess = new SupplyWithdrawProcess(baritone);
    }

    public IBaritoneProcess supplyProcess() {
        return supplyProcess;
    }

    public Phase phase() {
        return phase;
    }

    public String activeBaseline() {
        return activeBaseline;
    }

    public boolean isBusy() {
        return phase != Phase.IDLE || supplyProcess.isActive();
    }

    public boolean isGloballyPaused() {
        return globallyPaused;
    }

    public String lastStatus(String baselineName) {
        if (baselineName == null) {
            return "";
        }
        return lastStatusByBaseline.getOrDefault(RegionBaseline.safeName(baselineName), "");
    }

    public String lastShortfall(String baselineName) {
        if (baselineName == null) {
            return null;
        }
        return lastShortfallByBaseline.get(RegionBaseline.safeName(baselineName));
    }

    public boolean isPausedForReview(String baselineName) {
        if (baselineName == null) {
            return false;
        }
        return pausedForReview.getOrDefault(RegionBaseline.safeName(baselineName), false);
    }

    public void clearBaselinePause(String baselineName) {
        if (baselineName == null) {
            return;
        }
        String key = RegionBaseline.safeName(baselineName);
        pausedForReview.remove(key);
        suppressedDiffFingerprint.remove(key);
        lastReviewAlertFingerprint.remove(key);
        lastShortfallByBaseline.remove(key);
        consecutiveFailures.remove(key);
        nextCheckTick.put(key, tick);
        lastFileScanTick = -FILE_SCAN_INTERVAL_TICKS;
    }

    public void resume(String baselineName) {
        globallyPaused = false;
        if (baselineName != null && !baselineName.isBlank()) {
            clearBaselinePause(baselineName);
        } else {
            pausedForReview.clear();
            suppressedDiffFingerprint.clear();
            lastReviewAlertFingerprint.clear();
            lastShortfallByBaseline.clear();
            consecutiveFailures.clear();
            nextCheckTick.clear();
            lastFileScanTick = -FILE_SCAN_INTERVAL_TICKS;
        }
    }

    /** Immediately cancels any active supply withdrawal or repair and pauses background auto-upkeep. */
    public void stop() {
        stopRequested = true;
        globallyPaused = true;
        supplyProcess.cancel();
        releaseActiveLease();
        if (phase != Phase.IDLE) {
            String name = activeBaseline;
            clearActiveJob();
            if (name != null) {
                lastStatusByBaseline.put(name, "stopped by player");
            }
        }
    }

    /**
     * Starts an explicit or scheduled supply-chest withdrawal followed by a settle-verified scoped repair.
     * Refuses upfront if already busy, if the supply chest chunk is unloaded, if the block is not a container,
     * or if another bot currently holds the Phase 3 cooperative chest lease.
     */
    public String startSupplyAndRepair(RegionBaseline baseline,
                                       Blueprint bp,
                                       Map<String, Integer> bom,
                                       Selection selection,
                                       boolean bypassCap) {
        if (ctx.world() == null || ctx.player() == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
        if (isBusy()) {
            throw new IllegalArgumentException("region upkeep is already busy (" + phase + " for " + activeBaseline + ")");
        }
        int[] chestCoords = baseline.supplyChest();
        if (chestCoords == null) {
            throw new IllegalArgumentException("no supply chest configured for " + baseline.name());
        }
        BlockPos chestPos = new BlockPos(chestCoords[0], chestCoords[1], chestCoords[2]);
        if (!ctx.world().getChunkSource().hasChunk(chestPos.getX() >> 4, chestPos.getZ() >> 4)) {
            String msg = "supply chest at " + chestPos.toShortString() + " is in an unloaded chunk";
            lastStatusByBaseline.put(baseline.name(), msg);
            throw new IllegalArgumentException(msg);
        }
        BlockState state = ctx.world().getBlockState(chestPos);
        if (!state.hasBlockEntity()) {
            String found = BlueprintStateHelper.observeState(state).block();
            String msg = "no supply chest at " + chestPos.toShortString() + " (found " + found + ")";
            lastStatusByBaseline.put(baseline.name(), msg);
            throw new IllegalArgumentException(msg);
        }
        String chestKey = ChestLeaseTable.chestKey(baritone.getSwarmBehavior().dimLetter(),
                chestPos.getX(), chestPos.getY(), chestPos.getZ());
        String leaseOwner = "upkeep:" + baseline.name() + ":" + ctx.player().getName().getString();
        if (!baritone.getSwarmBehavior().tryAcquireChestLease(chestKey, leaseOwner, LEASE_TTL_MS)) {
            String msg = "supply chest " + chestPos.toShortString() + " is currently leased by another job";
            lastStatusByBaseline.put(baseline.name(), msg);
            throw new IllegalArgumentException(msg);
        }

        Map<String, Integer> missing = RegionSupplyPlan.missingFromInventory(bom, RegionUpkeep.playerInventoryCounts(ctx.player()));
        this.globallyPaused = false;
        this.stopRequested = false;
        this.activeBaseline = baseline.name();
        this.activeSelection = selection == null ? Selection.NONE : selection;
        this.activeBypassCap = bypassCap;
        this.activeRegionBox = baseline.box();
        this.activeBom = Map.copyOf(bom);
        this.activeChestPos = chestPos;
        this.activeChestKey = chestKey;
        this.activeLeaseOwner = leaseOwner;
        this.phase = Phase.WITHDRAWING;
        this.lastShortfallByBaseline.remove(baseline.name());
        this.pausedForReview.remove(baseline.name());
        String msg = "withdrawing " + RegionSupplyPlan.formatBom(missing) + " from supply chest "
                + chestPos.toShortString() + " for " + bp.size() + " repair cells";
        this.lastStatusByBaseline.put(baseline.name(), msg);
        this.supplyProcess.start(chestPos, bom);
        return msg;
    }

    /** Marks a direct (inventory-already-covered) repair started by {@link RegionUpkeep} so completion is tracked. */
    public void trackDirectRepair(RegionBaseline baseline, Map<String, Integer> bom) {
        this.globallyPaused = false;
        this.stopRequested = false;
        this.activeBaseline = baseline.name();
        this.activeSelection = Selection.NONE;
        this.activeBypassCap = false;
        this.activeRegionBox = baseline.box();
        this.activeBom = Map.copyOf(bom);
        this.activeChestPos = null;
        this.activeChestKey = null;
        this.activeLeaseOwner = null;
        this.phase = Phase.REPAIRING;
        this.lastShortfallByBaseline.remove(baseline.name());
        this.pausedForReview.remove(baseline.name());
        this.lastStatusByBaseline.put(baseline.name(), "repairing " + totalCount(bom) + " blocks");
    }

    @Override
    public void onTick(TickEvent event) {
        if (event.getType() != TickEvent.Type.IN) {
            return;
        }
        if (stopRequested) {
            stopRequested = false;
            supplyProcess.cancel();
            releaseActiveLease();
            clearActiveJob();
            return;
        }
        if (ctx.player() == null || ctx.world() == null) {
            if (phase != Phase.IDLE) {
                supplyProcess.cancel();
                releaseActiveLease();
                clearActiveJob();
            }
            return;
        }
        tick++;

        switch (phase) {
            case WITHDRAWING -> tickWithdrawing();
            case REPAIRING -> tickRepairing();
            case IDLE -> tickScheduledChecks();
        }
    }

    private void tickWithdrawing() {
        // Renew cooperative chest lease while actively withdrawing.
        if (activeChestKey != null && activeLeaseOwner != null && tick % 100 == 0) {
            baritone.getSwarmBehavior().tryAcquireChestLease(activeChestKey, activeLeaseOwner, LEASE_TTL_MS);
        }
        if (supplyProcess.isActive()) {
            return;
        }
        String name = activeBaseline;
        BlockPos chestPos = activeChestPos;
        Selection sel = activeSelection;
        boolean bypassCap = activeBypassCap;
        boolean ok = supplyProcess.succeeded();
        String shortfall = supplyProcess.shortfallMessage();
        String failure = supplyProcess.failureMessage();
        releaseActiveLease();

        if (!ok) {
            clearActiveJob();
            if (shortfall != null && !shortfall.isEmpty()) {
                String msg = "supply short at " + (chestPos == null ? "?" : chestPos.toShortString()) + ": " + shortfall;
                lastShortfallByBaseline.put(name, shortfall);
                lastStatusByBaseline.put(name, msg);
                pausedForReview.put(name, true);
                rememberSuppressedDiff(name);
                logDirect("baseline: " + name + ": " + msg);
            } else {
                String why = failure == null ? "supply withdrawal cancelled" : failure;
                String msg = "supply failed at " + (chestPos == null ? "?" : chestPos.toShortString()) + ": " + why;
                lastStatusByBaseline.put(name, msg);
                int fails = consecutiveFailures.merge(name, 1, Integer::sum);
                if (fails >= MAX_AUTO_RETRIES) {
                    pausedForReview.put(name, true);
                    rememberSuppressedDiff(name);
                    logDirect("baseline: " + name + ": " + msg + " (paused after " + fails + " attempts)");
                } else {
                    logDirect("baseline: " + name + ": " + msg);
                }
            }
            return;
        }

        // Supply withdrawal succeeded: re-diff against live client-visible world and re-verify inventory before starting!
        RegionUpkeep up = new RegionUpkeep(baritone);
        RegionBaseline b;
        try {
            b = up.loadHerePublic(name);
        } catch (IllegalArgumentException e) {
            clearActiveJob();
            lastStatusByBaseline.put(name, e.getMessage());
            logDirect("baseline: " + name + ": " + e.getMessage());
            return;
        }
        Report fresh = b.diff(up.readerPublic(), RegionUpkeep::isProtected, sel, bypassCap);
        if (fresh.capExceeded() && !bypassCap) {
            clearActiveJob();
            String msg = "paused for player review: " + fresh.capCandidateCount()
                    + " missing blocks exceed policy cap (" + fresh.capLimit() + ")";
            pausedForReview.put(name, true);
            suppressedDiffFingerprint.put(name, diffFingerprint(fresh));
            lastStatusByBaseline.put(name, msg);
            logDirect("baseline: " + name + ": " + msg);
            return;
        }
        if (fresh.restore() == 0) {
            clearActiveJob();
            lastStatusByBaseline.put(name, "nothing left to restore after supply withdrawal");
            logDirect("baseline: " + name + ": nothing left to restore after supply withdrawal");
            return;
        }
        Blueprint bp = b.restoreBlueprint(fresh, RegionBaseline.repairBlueprintName(b.name()));
        Map<String, Integer> freshBom = RegionSupplyPlan.billOfMaterials(bp);
        RegionSupplyPlan.Shortfall invShort = RegionSupplyPlan.inventoryShortfall(
                freshBom, RegionUpkeep.playerInventoryCounts(ctx.player()));
        if (!invShort.isEmpty() && !ctx.player().getAbilities().instabuild) {
            clearActiveJob();
            String msg = "inventory still short after withdrawal: " + invShort.describe();
            lastShortfallByBaseline.put(name, invShort.describe());
            lastStatusByBaseline.put(name, msg);
            pausedForReview.put(name, true);
            suppressedDiffFingerprint.put(name, diffFingerprint(fresh));
            logDirect("baseline: " + name + ": " + msg);
            return;
        }
        int[] region = b.box();
        this.activeRegionBox = region;
        this.activeBom = freshBom;
        this.phase = Phase.REPAIRING;
        this.lastStatusByBaseline.put(name, "repairing " + bp.size() + " blocks");
        String started = baritone.getBlueprintBehavior().repairCells(bp, (x, y, z) ->
                x >= region[0] && x <= region[3] && y >= region[1] && y <= region[4] && z >= region[2] && z <= region[5]
                        && bp.at(x, y, z) == null, region);
        logDirect("baseline: " + name + ": supply withdrawn, " + started);
    }

    private void tickRepairing() {
        BlueprintRepairSession s = baritone.getBlueprintBehavior().repairSession();
        boolean busy = (s != null && s.isActive()) || baritone.getBlueprintBehavior().cleaningUp();
        if (busy) {
            return;
        }
        String name = activeBaseline;
        clearActiveJob();
        if (name == null) {
            return;
        }
        if (s != null && s.state() == BlueprintRepairSession.SessionState.SUCCEEDED) {
            consecutiveFailures.remove(name);
            pausedForReview.remove(name);
            suppressedDiffFingerprint.remove(name);
            lastShortfallByBaseline.remove(name);
            String cn = baritone.getBlueprintBehavior().cleanupNote();
            String msg = "repaired and verified (" + s.statusNote() + (cn.isEmpty() ? "" : "; " + cn) + ")";
            lastStatusByBaseline.put(name, msg);
            logDirect("baseline: " + name + ": " + msg);
        } else if (s != null && s.state() == BlueprintRepairSession.SessionState.CANCELLED) {
            lastStatusByBaseline.put(name, "repair cancelled");
        } else {
            int fails = consecutiveFailures.merge(name, 1, Integer::sum);
            String why = s == null ? "repair stopped unexpectedly" : s.statusNote();
            if (fails >= MAX_AUTO_RETRIES) {
                pausedForReview.put(name, true);
                rememberSuppressedDiff(name);
                String msg = "paused after " + fails + " repair failures (" + why + ")";
                lastStatusByBaseline.put(name, msg);
                logDirect("baseline: " + name + ": " + msg);
            } else {
                String msg = "repair incomplete (" + why + "), attempt " + fails + "/" + MAX_AUTO_RETRIES;
                lastStatusByBaseline.put(name, msg);
                logDirect("baseline: " + name + ": " + msg);
            }
        }
    }

    private void tickScheduledChecks() {
        if (globallyPaused) {
            return;
        }
        // Do not interfere when a builder, adjuster, cleanup, or another repair session is active.
        BlueprintRepairSession activeRepair = baritone.getBlueprintBehavior().repairSession();
        if ((activeRepair != null && activeRepair.isActive())
                || baritone.getBlueprintBehavior().cleaningUp()
                || baritone.getBuilderProcess().isActive()
                || baritone.getBlueprintAdjustProcess().isActive()) {
            return;
        }

        if (tick - lastFileScanTick >= FILE_SCAN_INTERVAL_TICKS) {
            lastFileScanTick = tick;
            cachedBaselineNames = listBaselineNames();
        }
        if (cachedBaselineNames.isEmpty()) {
            return;
        }

        // Evaluate at most one due saved baseline per tick (bounded to saved regions).
        int count = cachedBaselineNames.size();
        for (int i = 0; i < count; i++) {
            String name = cachedBaselineNames.get((roundRobinIndex + i) % count);
            int due = nextCheckTick.getOrDefault(name, 0);
            if (tick < due) {
                continue;
            }
            roundRobinIndex = (roundRobinIndex + i + 1) % count;
            evaluateScheduledBaseline(name);
            return;
        }
    }

    private void evaluateScheduledBaseline(String name) {
        RegionUpkeep up = new RegionUpkeep(baritone);
        RegionBaseline b;
        try {
            b = up.load(name);
        } catch (RuntimeException e) {
            nextCheckTick.put(name, tick + RegionBaseline.DEFAULT_CHECK_INTERVAL_TICKS);
            return;
        }
        nextCheckTick.put(name, tick + b.checkIntervalTicks());

        if (!b.autoUpkeep() || (b.policyMode() == PolicyMode.MANUAL_REVIEW_ONLY && b.zones().isEmpty())) {
            return;
        }
        String worldId;
        String dimId;
        try {
            worldId = up.worldId();
            dimId = up.dimensionId();
        } catch (RuntimeException e) {
            return;
        }
        if (!b.sameWorld(worldId, dimId)) {
            return;
        }

        Report r = b.diff(up.readerPublic(), RegionUpkeep::isProtected, Selection.NONE, false);
        String fp = diffFingerprint(r);

        // If the world diff changed since an earlier cap/shortage pause, allow re-evaluation!
        String suppressed = suppressedDiffFingerprint.get(name);
        if (suppressed != null && !suppressed.equals(fp)) {
            suppressedDiffFingerprint.remove(name);
            pausedForReview.remove(name);
            lastShortfallByBaseline.remove(name);
        }

        // Case 1: Large unexpected removal exceeding policy cap -> pause and flag for player review!
        if (r.capExceeded()) {
            String msg = "paused for player review: " + r.capCandidateCount()
                    + " missing blocks exceed policy cap (" + r.capLimit()
                    + "); inspect with #baseline check " + name + " or confirm with #baseline repair " + name + " confirm";
            pausedForReview.put(name, true);
            lastStatusByBaseline.put(name, msg);
            if (!fp.equals(suppressedDiffFingerprint.get(name))) {
                suppressedDiffFingerprint.put(name, fp);
                logDirect("baseline: " + name + ": " + msg);
            }
            return;
        }

        // Surface out-of-policy / container review diffs once (deduplicated).
        List<Finding> reviews = r.of(Verdict.REVIEW);
        if (!reviews.isEmpty()) {
            String revFp = reviewFingerprint(reviews);
            if (!revFp.equals(lastReviewAlertFingerprint.get(name))) {
                lastReviewAlertFingerprint.put(name, revFp);
                StringBuilder sb = new StringBuilder("baseline: ").append(name).append(": ")
                        .append(reviews.size()).append(" cells need player review (untouched):");
                for (int i = 0; i < Math.min(4, reviews.size()); i++) {
                    Finding f = reviews.get(i);
                    sb.append("\n  ").append(f.x()).append(',').append(f.y()).append(',').append(f.z())
                            .append(' ').append(f.expected()).append(" was ").append(f.actual())
                            .append(" (").append(f.reason()).append(')');
                }
                if (reviews.size() > 4) {
                    sb.append("\n  ... and ").append(reviews.size() - 4).append(" more");
                }
                logDirect(sb.toString());
            }
        } else {
            lastReviewAlertFingerprint.remove(name);
        }

        // Case 2: Nothing authorized to restore.
        if (r.restore() == 0) {
            return;
        }
        // If this exact diff already hit a supply shortage or max retries, stay paused until state changes or player resumes.
        if (fp.equals(suppressedDiffFingerprint.get(name))) {
            return;
        }

        Blueprint bp = b.restoreBlueprint(r, RegionBaseline.repairBlueprintName(b.name()));
        Map<String, Integer> bom = RegionSupplyPlan.billOfMaterials(bp);
        RegionSupplyPlan.Shortfall invShort = RegionSupplyPlan.inventoryShortfall(
                bom, RegionUpkeep.playerInventoryCounts(ctx.player()));

        if (invShort.isEmpty() || ctx.player().getAbilities().instabuild) {
            int[] region = b.box();
            trackDirectRepair(b, bom);
            String started = baritone.getBlueprintBehavior().repairCells(bp, (x, y, z) ->
                    x >= region[0] && x <= region[3] && y >= region[1] && y <= region[4] && z >= region[2] && z <= region[5]
                            && bp.at(x, y, z) == null, region);
            logDirect("baseline: " + name + " (standing policy): " + started);
            return;
        }

        if (b.hasSupplyChest()) {
            try {
                String msg = startSupplyAndRepair(b, bp, bom, Selection.NONE, false);
                logDirect("baseline: " + name + " (standing policy): " + msg);
            } catch (IllegalArgumentException e) {
                lastStatusByBaseline.put(name, e.getMessage());
                suppressedDiffFingerprint.put(name, fp);
                logDirect("baseline: " + name + ": " + e.getMessage());
            }
        } else {
            String deficit = invShort.describe();
            String msg = "short of materials (no supply chest configured): " + deficit;
            lastShortfallByBaseline.put(name, deficit);
            lastStatusByBaseline.put(name, msg);
            pausedForReview.put(name, true);
            suppressedDiffFingerprint.put(name, fp);
            logDirect("baseline: " + name + ": " + msg);
        }
    }

    private void rememberSuppressedDiff(String name) {
        try {
            RegionUpkeep up = new RegionUpkeep(baritone);
            RegionBaseline b = up.loadHerePublic(name);
            Report r = b.diff(up.readerPublic(), RegionUpkeep::isProtected, Selection.NONE, false);
            suppressedDiffFingerprint.put(name, diffFingerprint(r));
        } catch (RuntimeException ignored) {
            // baseline unavailable
        }
    }

    private void releaseActiveLease() {
        if (activeChestKey != null && activeLeaseOwner != null) {
            baritone.getSwarmBehavior().releaseChestLease(activeChestKey, activeLeaseOwner);
        }
        activeChestKey = null;
        activeLeaseOwner = null;
    }

    private void clearActiveJob() {
        phase = Phase.IDLE;
        activeBaseline = null;
        activeSelection = Selection.NONE;
        activeBypassCap = false;
        activeRegionBox = null;
        activeBom = Map.of();
        activeChestPos = null;
        activeChestKey = null;
        activeLeaseOwner = null;
    }

    private static List<String> listBaselineNames() {
        Path d = RegionUpkeep.dir();
        if (!Files.isDirectory(d)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(d)) {
            s.filter(p -> p.getFileName().toString().endsWith(".baseline")).sorted().forEach(p -> {
                String fn = p.getFileName().toString();
                out.add(fn.substring(0, fn.length() - ".baseline".length()));
            });
        } catch (IOException ignored) {
            return List.of();
        }
        return out;
    }

    private static String diffFingerprint(Report r) {
        StringBuilder sb = new StringBuilder();
        sb.append(r.capExceeded()).append('|').append(r.capCandidateCount()).append('|');
        for (Finding f : r.findings()) {
            sb.append(f.x()).append(',').append(f.y()).append(',').append(f.z())
                    .append(':').append(f.verdict()).append(':').append(f.actual()).append(';');
        }
        return sb.toString();
    }

    private static String reviewFingerprint(List<Finding> reviews) {
        StringBuilder sb = new StringBuilder();
        for (Finding f : reviews) {
            sb.append(f.x()).append(',').append(f.y()).append(',').append(f.z())
                    .append(':').append(f.actual()).append(':').append(f.reason()).append(';');
        }
        return sb.toString();
    }

    private static int totalCount(Map<String, Integer> bom) {
        int sum = 0;
        for (int v : bom.values()) {
            sum += v;
        }
        return sum;
    }

    // ---- SupplyWithdrawProcess -----------------------------------------------------------------------------------

    /**
     * Ordinary-player process: walks to the designated supply chest, opens it with the use key, checks exact live
     * availability BEFORE taking any item (zero partial broken claims on shortfall), withdraws exact missing counts
     * using {@link ContainerWithdrawPlanner}, and closes the chest cleanly.
     */
    final class SupplyWithdrawProcess extends BaritoneProcessHelper {

        private static final int OPEN_TICKS = 60;
        private static final long WALK_TIMEOUT_MS = 60_000L;
        private static final int MAX_CALC_FAILS = 6;
        private static final int MAX_CLICKS = 256;
        private static final int MAX_STALL_CLICKS = 4;

        private enum Stage { WALK, OPEN, WITHDRAW, CLOSE }

        private Stage stage;
        private BlockPos chest;
        private Map<String, Integer> bom = Map.of();
        private long startedMs;
        private int ticks;
        private int calcFails;
        private int totalClicks;
        private int stallClicks;
        private boolean checkedSupply;
        private String lastSnapshotKey;
        private boolean walkRetryDone;

        private volatile boolean succeeded;
        private volatile String shortfallMessage;
        private volatile String failureMessage;

        SupplyWithdrawProcess(Baritone baritone) {
            super(baritone);
        }

        void start(BlockPos chest, Map<String, Integer> bom) {
            this.chest = chest;
            this.bom = new TreeMap<>(bom);
            this.stage = Stage.WALK;
            this.startedMs = System.currentTimeMillis();
            this.ticks = 0;
            this.calcFails = 0;
            this.totalClicks = 0;
            this.stallClicks = 0;
            this.checkedSupply = false;
            this.lastSnapshotKey = null;
            this.walkRetryDone = false;
            this.succeeded = false;
            this.shortfallMessage = null;
            this.failureMessage = null;
        }

        void cancel() {
            if (stage != null && ctx.player() != null && ctx.player().containerMenu != ctx.player().inventoryMenu) {
                ctx.player().closeContainer();
            }
            stage = null;
            baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        }

        boolean succeeded() {
            return succeeded;
        }

        String shortfallMessage() {
            return shortfallMessage;
        }

        String failureMessage() {
            return failureMessage;
        }

        private PathingCommand fail(String why) {
            cancel();
            failureMessage = why;
            return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
        }

        @Override
        public boolean isActive() {
            return stage != null;
        }

        @Override
        public double priority() {
            return 2.5;
        }

        @Override
        public String displayName0() {
            return "RegionUpkeepSupply " + (chest == null ? "" : chest.toShortString());
        }

        @Override
        public void onLostControl() {
            cancel();
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            LocalPlayer p = ctx.player();
            if (p == null || ctx.world() == null) {
                return fail("world or player not loaded");
            }
            PathingCommand pause = new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
            switch (stage) {
                case WALK -> {
                    Optional<Rotation> rot = RotationUtils.reachable(ctx, chest, ctx.playerController().getBlockReachDistance());
                    double distSq = p.distanceToSqr(chest.getX() + 0.5, chest.getY() + 0.5, chest.getZ() + 0.5);
                    if (rot.isPresent() && p.onGround() && distSq <= 16.0) {
                        stage = Stage.OPEN;
                        ticks = 0;
                        return pause;
                    }
                    if (calcFailed && ++calcFails > MAX_CALC_FAILS) {
                        return fail("supply chest " + chest.toShortString() + " unreachable");
                    }
                    if (System.currentTimeMillis() - startedMs > WALK_TIMEOUT_MS) {
                        return fail("walk to supply chest timed out");
                    }
                    return new PathingCommand(new GoalGetToBlock(chest), PathingCommandType.SET_GOAL_AND_PATH);
                }
                case OPEN -> {
                    if (p.containerMenu instanceof ChestMenu) {
                        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                        stage = Stage.WITHDRAW;
                        ticks = 0;
                        checkedSupply = false;
                        lastSnapshotKey = null;
                        return pause;
                    }
                    if (++ticks > OPEN_TICKS) {
                        return fail("supply chest did not open (crosshair "
                                + ctx.getSelectedBlock().map(BlockPos::toShortString).orElse("none") + ")");
                    }
                    Optional<Rotation> rot = RotationUtils.reachable(ctx, chest, ctx.playerController().getBlockReachDistance());
                    if (rot.isEmpty()) {
                        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                        stage = Stage.WALK;
                        return pause;
                    }
                    baritone.getLookBehavior().updateTarget(rot.get(), true);
                    boolean onChest = chest.equals(ctx.getSelectedBlock().orElse(null));
                    if (!onChest && ticks == 20 && !walkRetryDone) {
                        walkRetryDone = true;
                        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                        stage = Stage.WALK;
                        return new PathingCommand(new GoalGetToBlock(chest), PathingCommandType.SET_GOAL_AND_PATH);
                    }
                    baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, onChest);
                    return pause;
                }
                case WITHDRAW -> {
                    baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                    if (!(p.containerMenu instanceof ChestMenu menu)) {
                        return fail("supply chest closed before withdrawal finished");
                    }
                    if (++ticks < 4) {
                        return pause; // wait for server container contents packet
                    }
                    ContainerWithdrawPlanner.Snapshot snap = snapshotOf(p, menu);

                    // Atomic pre-check BEFORE touching any slot: refuse cleanly on shortfall or full inventory.
                    if (!checkedSupply) {
                        RegionSupplyPlan.Shortfall sf = RegionSupplyPlan.supplyShortfall(
                                bom, snap.playerCounts(), snap.containerCounts());
                        if (!sf.isEmpty()) {
                            shortfallMessage = sf.describe();
                            stage = Stage.CLOSE;
                            return pause;
                        }
                        Map<String, Integer> needed = RegionSupplyPlan.missingFromInventory(bom, snap.playerCounts());
                        Map<String, Integer> maxStacks = new HashMap<>();
                        for (String id : needed.keySet()) {
                            maxStacks.put(id, snap.maxStackFor(id));
                        }
                        if (!RegionSupplyPlan.hasRoomForAll(snap, needed, maxStacks)) {
                            failureMessage = "inventory full; make room for " + RegionSupplyPlan.formatBom(needed);
                            stage = Stage.CLOSE;
                            return pause;
                        }
                        checkedSupply = true;
                    }

                    if (ticks % 2 == 1) {
                        return pause; // ordinary player cadence: at most one click every other tick
                    }

                    Map<String, Integer> missing = RegionSupplyPlan.missingFromInventory(bom, snap.playerCounts());
                    if (missing.isEmpty() && snap.cursorEmpty()) {
                        succeeded = true;
                        stage = Stage.CLOSE;
                        return pause;
                    }

                    // Re-verify live availability (including cursor) in case another player edited the chest mid-visit.
                    Map<String, Integer> chestWithCursor = new LinkedHashMap<>(snap.containerCounts());
                    if (!snap.cursorEmpty()) {
                        chestWithCursor.merge(snap.cursorItemId(), snap.cursorCount(), Integer::sum);
                    }
                    RegionSupplyPlan.Shortfall liveSf = RegionSupplyPlan.supplyShortfall(
                            bom, snap.playerCounts(), chestWithCursor);
                    if (!liveSf.isEmpty()) {
                        if (!snap.cursorEmpty()) {
                            ContainerWithdrawPlanner.ClickAction cleanup = ContainerWithdrawPlanner.planCursorCleanup(snap, true);
                            if (cleanup != null && totalClicks < MAX_CLICKS) {
                                click(p, menu, cleanup);
                                return pause;
                            }
                        }
                        shortfallMessage = liveSf.describe();
                        stage = Stage.CLOSE;
                        return pause;
                    }

                    String key = snapshotKey(snap);
                    if (key.equals(lastSnapshotKey)) {
                        if (++stallClicks >= MAX_STALL_CLICKS) {
                            if (!snap.cursorEmpty()) {
                                ContainerWithdrawPlanner.ClickAction cleanup = ContainerWithdrawPlanner.planCursorCleanup(snap, true);
                                if (cleanup != null) {
                                    click(p, menu, cleanup);
                                }
                            }
                            failureMessage = "supply chest transfer stalled";
                            stage = Stage.CLOSE;
                            return pause;
                        }
                    } else {
                        stallClicks = 0;
                        lastSnapshotKey = key;
                    }

                    if (totalClicks >= MAX_CLICKS) {
                        failureMessage = "supply withdrawal exceeded click budget (" + MAX_CLICKS + ")";
                        stage = Stage.CLOSE;
                        return pause;
                    }

                    ContainerWithdrawPlanner.ClickAction action = ContainerWithdrawPlanner.planNextMultiWithdraw(snap, missing);
                    if (action == null) {
                        if (!snap.cursorEmpty()) {
                            ContainerWithdrawPlanner.ClickAction cleanup = ContainerWithdrawPlanner.planCursorCleanup(snap, true);
                            if (cleanup != null) {
                                click(p, menu, cleanup);
                                return pause;
                            }
                        }
                        if (missing.isEmpty()) {
                            succeeded = true;
                        } else {
                            shortfallMessage = RegionSupplyPlan.supplyShortfall(
                                    bom, snap.playerCounts(), snap.containerCounts()).describe();
                        }
                        stage = Stage.CLOSE;
                        return pause;
                    }
                    click(p, menu, action);
                    return pause;
                }
                case CLOSE -> {
                    if (p.containerMenu != p.inventoryMenu) {
                        p.closeContainer();
                    }
                    baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                    stage = null;
                    return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
                }
                default -> {
                    return pause;
                }
            }
        }

        private void click(LocalPlayer p, ChestMenu menu, ContainerWithdrawPlanner.ClickAction action) {
            totalClicks++;
            ContainerInput input = action.kind() == ContainerWithdrawPlanner.ClickKind.QUICK_MOVE
                    ? ContainerInput.QUICK_MOVE : ContainerInput.PICKUP;
            ctx.playerController().windowClick(menu.containerId, action.windowSlot(), action.button(), input, p);
        }

        private ContainerWithdrawPlanner.Snapshot snapshotOf(LocalPlayer p, ChestMenu menu) {
            List<ContainerWithdrawPlanner.SlotView> views = new ArrayList<>(menu.slots.size());
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot s = menu.slots.get(i);
                boolean isContainer = s.container != p.getInventory();
                ItemStack st = s.getItem();
                if (st.isEmpty()) {
                    views.add(new ContainerWithdrawPlanner.SlotView(i, isContainer, "", 0, 64));
                } else {
                    String id = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                    views.add(new ContainerWithdrawPlanner.SlotView(i, isContainer, id, st.getCount(), st.getMaxStackSize()));
                }
            }
            ItemStack carried = menu.getCarried();
            String cid = carried.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(carried.getItem()).getPath();
            int ccount = carried.isEmpty() ? 0 : carried.getCount();
            int cmax = carried.isEmpty() ? 64 : carried.getMaxStackSize();
            return new ContainerWithdrawPlanner.Snapshot(views, cid, ccount, cmax);
        }

        private static String snapshotKey(ContainerWithdrawPlanner.Snapshot snap) {
            StringBuilder sb = new StringBuilder();
            sb.append(snap.cursorItemId()).append(':').append(snap.cursorCount()).append('|');
            for (ContainerWithdrawPlanner.SlotView s : snap.slots()) {
                if (!s.isEmpty()) {
                    sb.append(s.windowSlot()).append('=').append(s.itemId()).append('x').append(s.count()).append(';');
                }
            }
            return sb.toString();
        }
    }
}

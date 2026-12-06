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
import baritone.altoclef.AltoClefSettings;
import baritone.api.pathing.goals.Goal;
import baritone.api.process.ISpawnProofProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.process.ProcessOutcome;
import baritone.api.selection.ISelection;
import baritone.api.utils.BetterBlockPos;
import baritone.spawn.GridBaseline;
import baritone.spawn.SpawnDigPolicy;
import baritone.spawn.SpawnBox;
import baritone.spawn.SpawnGrid;
import baritone.spawn.SpawnProofReport;
import baritone.spawn.SpawnRules;
import baritone.spawn.SpawnSurvey;
import baritone.spawn.SpawnWorldProbe;
import baritone.spawn.TorchPlanner;
import baritone.spawn.TorchSchematic;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Ostinato process behind {@code #spawnproof}: survey the single selection with the verified 26.3 ordinary hostile
 * ground-spawn rules, place torches only on planned cells inside it through {@link BuilderProcess}, wait for the
 * client light engine to go quiet, reread the real block light, and report what could and could not be verified.
 * <p>
 * Nothing is assumed: a torch counts only when its block is in the world, a cell counts as safe only when its
 * block light was read above the spawn limit after the settle wait, and a cell the walk model cannot reach is listed
 * as unresolved instead of being called safe. Rounds, placement retries and the settle wait are all bounded, and
 * cancelling releases every guard.
 */
public final class SpawnProofProcess extends BaritoneProcessHelper implements ISpawnProofProcess {

    public static final int MAX_ROUNDS = 3;
    public static final int MAX_PLACE_RETRIES = 3;
    public static final int STALL_TICKS = 600;
    /** Ticks the block-light readings of the whole selection must stay unchanged before they count as settled. */
    public static final int SETTLE_QUIET_TICKS = 20;
    public static final int SETTLE_MIN_TICKS = 10;
    public static final int SETTLE_MAX_TICKS = 300;
    /** Most torches one run may plan, whatever the stock: bounds work on a big selection. */
    public static final int PLAN_CAP = 256;
    /** Hard cap on distinct blocks one run may start breaking; past it the run stops and says so. */
    public static final int MAX_DUG_BLOCKS = 24;

    private enum Phase {
        IDLE, PLACING, SETTLING
    }

    private Phase phase = Phase.IDLE;
    private ProcessOutcome outcome = ProcessOutcome.NONE;
    private String summary = "Spawn-proof idle";
    private String lastError = "";
    private SpawnProofReport lastReport;
    private ISpawnProofProcess.Snapshot lastSnapshot;

    // Run state.
    private SpawnBox box;
    private int startX, startY, startZ;
    private boolean allowNearStart;
    private List<BlockPos> assignedPlanCells;
    private boolean allowLocalFallback = true;
    private SpawnSurvey firstSurvey;
    private SpawnSurvey current;
    private BitSet priorDark = new BitSet();
    private int round;
    private int firstPlanned;
    private int placedThisRound;
    private int placeRetries;
    private int stallTicks;
    private int lastPresent;
    private int lastDug;
    private int settleTicks;
    private int stableTicks;
    private int lastSignature;
    private boolean outOfTorches;
    private boolean reachTruncated;
    private int digOnlyDarkFirst;
    private final Set<Long> dug = new HashSet<>();
    private int protectedBreakAttempts;
    private boolean violationPending;
    private boolean abortedForViolation;
    private net.minecraft.world.level.block.state.BlockState[] watchBase;
    private int watchEvery = 5;
    private String giveUpNote = "";
    private final Set<Long> everPlanned = new HashSet<>();
    private List<BlockPos> roundCells = List.of();

    // Restorable guards and settings.
    private baritone.altoclef.AltoClefSettings.CellGuard prevGuard;
    private Boolean prevAllowBreak;
    private List<net.minecraft.world.item.Item> prevThrowaway;
    private java.util.function.Predicate<BlockPos> installedPlaceAvoider;
    private boolean guardsInstalled;
    private boolean restoreAllowInventory;
    private java.util.Map<net.minecraft.world.level.block.Block, List<net.minecraft.world.level.block.Block>> prevSubstitutes;

    public SpawnProofProcess(Baritone baritone) {
        super(baritone);
    }

    @Override
    public ProcessOutcome outcome() {
        return outcome;
    }

    public SpawnProofReport lastReport() {
        return lastReport;
    }

    @Override
    public String ruleScope() {
        return SpawnRules.SCOPE;
    }

    @Override
    public ISpawnProofProcess.Snapshot lastSnapshot() {
        return lastSnapshot;
    }

    @Override
    public boolean isRunning() {
        return busy();
    }

    @Override
    public int torchCount() {
        return countTorches();
    }

    private record Prep(SpawnBox box, SpawnSurvey survey, int sx, int sy, int sz, String error, int digOnlyDark) {
    }

    // ------------------------------------------------------------------ entry points

    @Override
    public String survey() {
        if (busy()) {
            return "Spawn-proof is running (" + phase + "); #spawnproof cancel first";
        }
        Prep p = prepareSelection(false);
        if (p.error != null) {
            return p.error;
        }
        TorchPlanner.Plan plan = TorchPlanner.plan(p.survey, PLAN_CAP);
        GridBaseline.Result base = GridBaseline.evaluate(p.survey, plan.covered());
        SpawnProofReport r = new SpawnProofReport(p.survey, plan.torches().length, 0, 0, 0, true, base,
                "Read-only survey: no torches placed. " + planText(p.survey, plan, countTorches())
                        + (reachTruncated ? " The reachability flood hit its time cap; some reachable cells may be listed unreachable." : ""),
                0, p.digOnlyDark, 0);
        lastReport = r;
        lastSnapshot = toSnapshot(r, p.survey, plan.torches(), false);
        return r.format();
    }

    @Override
    public ISpawnProofProcess.Snapshot surveyBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (busy()) {
            return ISpawnProofProcess.Snapshot.failed(ruleScope(), "Spawn-proof is running (" + phase + "); cancel first");
        }
        SpawnBox b = SpawnBox.of(minX, minY, minZ, maxX, maxY, maxZ);
        Prep p = prepareBox(b, false, true);
        if (p.error != null) {
            return ISpawnProofProcess.Snapshot.failed(ruleScope(), p.error);
        }
        TorchPlanner.Plan plan = TorchPlanner.plan(p.survey, PLAN_CAP);
        GridBaseline.Result base = GridBaseline.evaluate(p.survey, plan.covered());
        SpawnProofReport r = new SpawnProofReport(p.survey, plan.torches().length, 0, 0, 0, true, base,
                "Read-only base-wide survey: no torches placed. " + planText(p.survey, plan, countTorches())
                        + (reachTruncated ? " The reachability flood hit its time cap; some reachable cells may be listed unreachable." : ""),
                0, p.digOnlyDark, 0);
        lastReport = r;
        lastSnapshot = toSnapshot(r, p.survey, plan.torches(), false);
        return lastSnapshot;
    }

    @Override
    public String light() {
        if (busy()) {
            return "Spawn-proof is already running (" + phase + "); #spawnproof status, or #spawnproof cancel";
        }
        Prep p = prepareSelection(true);
        if (p.error != null) {
            outcome = outcome.accept().end(ProcessOutcome.State.FAILED, ProcessOutcome.Reason.REJECTED);
            lastError = p.error;
            return p.error;
        }
        return startRun(p, false, null, true);
    }

    @Override
    public String lightRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                              int[] plannedTorchesXYZ, boolean allowLocalFallback) {
        if (busy()) {
            return "Spawn-proof is already running (" + phase + "); cancel first";
        }
        SpawnBox b = SpawnBox.of(minX, minY, minZ, maxX, maxY, maxZ);
        Prep p = prepareBox(b, true, true);
        if (p.error != null) {
            outcome = outcome.accept().end(ProcessOutcome.State.FAILED, ProcessOutcome.Reason.REJECTED);
            lastError = p.error;
            lastSnapshot = ISpawnProofProcess.Snapshot.failed(ruleScope(), p.error);
            return p.error;
        }
        List<BlockPos> assigned = null;
        if (plannedTorchesXYZ != null) {
            assigned = new ArrayList<>();
            for (int i = 0; i + 2 < plannedTorchesXYZ.length; i += 3) {
                int x = plannedTorchesXYZ[i], y = plannedTorchesXYZ[i + 1], z = plannedTorchesXYZ[i + 2];
                if (b.contains(x, y, z)) {
                    assigned.add(new BlockPos(x, y, z));
                }
            }
        }
        return startRun(p, true, assigned, allowLocalFallback);
    }

    private String startRun(Prep p, boolean nearStart, List<BlockPos> assigned, boolean fallback) {
        outcome = outcome.accept().running();
        box = p.box;
        startX = p.sx;
        startY = p.sy;
        startZ = p.sz;
        allowNearStart = nearStart;
        assignedPlanCells = assigned;
        allowLocalFallback = fallback;
        firstSurvey = p.survey;
        current = p.survey;
        lastReport = null;
        lastSnapshot = null;
        lastError = "";
        round = 1;
        firstPlanned = -1;
        placeRetries = 0;
        outOfTorches = false;
        giveUpNote = "";
        everPlanned.clear();
        dug.clear();
        lastDug = 0;
        protectedBreakAttempts = 0;
        violationPending = false;
        abortedForViolation = false;
        digOnlyDarkFirst = p.digOnlyDark;
        startWatch();
        return beginRound();
    }

    @Override
    public String report() {
        return lastReport == null ? "No spawn-proof report yet. Run '#spawnproof survey' or '#spawnproof light'." : lastReport.format();
    }

    @Override
    public String status() {
        return String.format(Locale.ROOT, "Spawn-proof %s outcome=%s round=%d/%d placed-this-round=%d retries=%d%s%s",
                phase, outcome, round, MAX_ROUNDS, placedThisRound, placeRetries,
                lastReport == null ? "" : " | " + oneLine(lastReport),
                lastError.isEmpty() ? "" : " | err=" + lastError);
    }

    @Override
    public String cancel() {
        boolean was = busy();
        stopBuilder();
        cleanupGuards();
        phase = Phase.IDLE;
        assignedPlanCells = null;
        allowLocalFallback = true;
        allowNearStart = false;
        if (was) {
            outcome = outcome.end(ProcessOutcome.State.CANCELLED, ProcessOutcome.Reason.CANCELLED);
            summary = "Spawn-proof cancelled";
            return "Spawn-proof cancelled (guards released). Torches already placed stay; nothing is claimed verified.";
        }
        return "Spawn-proof idle";
    }

    // ------------------------------------------------------------------ process contract

    @Override
    public boolean isActive() {
        if (!busy() || ctx.world() == null || ctx.entity() == null) {
            return false;
        }
        if (violationPending) {
            abortForViolation();
            return false;
        }
        if (phase == Phase.PLACING) {
            if (ctx.entity().tickCount % watchEvery == 0) {
                scanDigs();
            }
            if (baritone.getBuilderProcess().isActive()) {
                watchPlacement();
                return false;
            }
            scanDigs();
            onPlacementEnded();
            return busy();
        }
        return true;
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (phase == Phase.SETTLING) {
            tickSettle();
        }
        return new PathingCommand((Goal) null, PathingCommandType.DEFER);
    }

    @Override
    public void onLostControl() {
        if (busy()) {
            stopBuilder();
            cleanupGuards();
            phase = Phase.IDLE;
            outcome = outcome.end(ProcessOutcome.State.CANCELLED, ProcessOutcome.Reason.OWNERSHIP_LOST);
            summary = "Spawn-proof cancelled";
        }
    }

    @Override
    public String displayName0() {
        return summary;
    }

    private boolean busy() {
        return phase != Phase.IDLE;
    }

    // ------------------------------------------------------------------ rounds

    /**
     * Validates the selection and surveys it. The break guard is installed BEFORE the reachability flood, so the dig
     * costing sees the same protection the run will; it stays installed for a run ({@code keepGuards}) and is released
     * straight away for a read-only survey or a refusal.
     */
    private Prep prepareSelection(boolean keepGuards) {
        Level world = ctx.world();
        if (world == null || ctx.entity() == null) {
            return err("Spawn-proof failed: no loaded client world");
        }
        ISelection[] sels = baritone.getSelectionManager().getSelections();
        if (sels == null || sels.length != 1) {
            return err("Spawn-proof needs exactly one selection (found " + (sels == null ? 0 : sels.length)
                    + "). Mark the room and cave with #sel pos1 / pos2 (or #sel 1 / #sel 2).");
        }
        BetterBlockPos min = sels[0].min();
        BetterBlockPos max = sels[0].max();
        SpawnBox b = SpawnBox.of(min.x, min.y, min.z, max.x, max.y, max.z);
        return prepareBox(b, keepGuards, false);
    }

    private Prep prepareBox(SpawnBox b, boolean keepGuards, boolean nearAllowed) {
        Level world = ctx.world();
        if (world == null || ctx.entity() == null) {
            return err("Spawn-proof failed: no loaded client world");
        }
        if (b.volume() > SpawnBox.MAX_CELLS) {
            return err("Selection has " + b.volume() + " cells; the cap is " + SpawnBox.MAX_CELLS + ". Select a smaller region.");
        }
        BetterBlockPos feet = ctx.playerFeet();
        if (!nearAllowed && !b.contains(feet.x, feet.y, feet.z)) {
            return err("Stand inside the selection " + b.describe() + " (you are at " + feet.x + "," + feet.y + "," + feet.z + ").");
        }
        box = b;
        installGuards();
        SpawnGrid grid = SpawnGrid.capture(b, new SpawnWorldProbe(world));
        SpawnReach reach = nearAllowed
                ? SpawnReach.floodFromNear(baritone, b, feet.x, feet.y, feet.z)
                : SpawnReach.flood(baritone, b, feet.x, feet.y, feet.z);
        reachTruncated = reach.truncated;
        SpawnSurvey s = SpawnSurvey.run(grid, feet.x, feet.y, feet.z, null, reach.reachable);
        if (!keepGuards || !s.startOk) {
            cleanupGuards();
        }
        if (!s.startOk) {
            return err("Cannot reach any cell inside " + b.describe() + " from (" + feet.x + "," + feet.y + "," + feet.z
                    + ") (unloaded or too far away). Zero world edits made.");
        }
        int digOnlyDark = 0;
        for (int i : s.darkReachable) {
            if (reach.digOnly.get(i)) {
                digOnlyDark++;
            }
        }
        return new Prep(b, s, feet.x, feet.y, feet.z, null, digOnlyDark);
    }

    private static Prep err(String message) {
        return new Prep(null, null, 0, 0, 0, message, 0);
    }

    /** Plans and starts placing this round, or goes straight to the settle wait when there is nothing to place. */
    private String beginRound() {
        int stock = countTorches();
        List<BlockPos> cells = new ArrayList<>();
        if (round == 1 && assignedPlanCells != null) {
            // Use the base-wide minimum-torch plan cells assigned to this sub-region (strictly inside box, not yet torches).
            List<BlockPos> usable = new ArrayList<>();
            for (BlockPos p : assignedPlanCells) {
                int idx = box.index(p.getX(), p.getY(), p.getZ());
                if (idx < 0 || isTorch(p)) {
                    continue;
                }
                if (current.reachable.get(idx) && current.grid.get(p.getX(), p.getY(), p.getZ()).airTorchSlot()) {
                    usable.add(p);
                }
            }
            if (firstPlanned < 0) {
                firstPlanned = usable.size();
            }
            if (stock < usable.size()) {
                outOfTorches = true;
                // Place nearest assigned torches within available stock.
                BetterBlockPos feet = ctx.playerFeet();
                usable.sort((a, b) -> Integer.compare(
                        Math.abs(a.getX() - feet.x) + Math.abs(a.getY() - feet.y) + Math.abs(a.getZ() - feet.z),
                        Math.abs(b.getX() - feet.x) + Math.abs(b.getY() - feet.y) + Math.abs(b.getZ() - feet.z)));
                usable = new ArrayList<>(usable.subList(0, stock));
            }
            cells.addAll(usable);
        } else {
            TorchPlanner.Plan plan = TorchPlanner.plan(current, PLAN_CAP);
            if (stock < plan.torches().length) {
                outOfTorches = true;
                plan = TorchPlanner.plan(current, stock);
            }
            if (firstPlanned < 0) {
                firstPlanned = plan.torches().length;
            }
            for (int i : plan.torches()) {
                cells.add(new BlockPos(box.xAt(i), box.yAt(i), box.zAt(i)));
            }
        }
        priorDark = new BitSet();
        for (int i : current.darkReachable) {
            priorDark.set(i);
        }
        for (int i : current.darkUnreachable) {
            priorDark.set(i);
        }
        placedThisRound = 0;
        stallTicks = 0;
        placeRetries = 0;
        resetSettle();
        if (cells.isEmpty()) {
            roundCells = List.of();
            phase = Phase.SETTLING;
            summary = "Spawn-proof settling (nothing to place)";
            return "Spawn-proof: nothing to place this round (reachable dark cells " + current.darkReachable.length
                    + ", torches in inventory " + stock + "); verifying light.";
        }
        for (BlockPos at : cells) {
            everPlanned.add(at.asLong());
        }
        roundCells = cells;
        lastPresent = countPresent(cells);
        startBuilder(cells);
        phase = Phase.PLACING;
        summary = String.format(Locale.ROOT, "Spawn-proof placing %d torch(es), round %d/%d", cells.size(), round, MAX_ROUNDS);
        StringBuilder where = new StringBuilder();
        for (BlockPos c : cells) {
            where.append(' ').append(c.getX()).append(',').append(c.getY()).append(',').append(c.getZ());
        }
        return String.format(Locale.ROOT, "Spawn-proof round %d: %d reachable dark cell(s), placing %d torch(es) at%s (inventory %d) inside %s",
                round, current.darkReachable.length, cells.size(), where, stock, box.describe());
    }

    private void startBuilder(List<BlockPos> cells) {
        List<BlockPos> todo = new ArrayList<>();
        for (BlockPos c : cells) {
            if (!isTorch(c)) {
                todo.add(c);
            }
        }
        if (todo.isEmpty()) {
            return;
        }
        TorchSchematic schematic = TorchSchematic.of(box, todo);
        baritone.getBuilderProcess().build("spawnproof-r" + round, schematic, schematic.origin);
    }

    private void watchPlacement() {
        if (ctx.world() == null || ctx.entity().tickCount % 20 != 0) {
            return;
        }
        int present = countPresent(roundCells);
        if (present > lastPresent || dug.size() > lastDug) {
            lastPresent = Math.max(lastPresent, present);
            lastDug = dug.size();
            stallTicks = 0;
        } else if ((stallTicks += 20) >= STALL_TICKS) {
            // Leave the builder first; the next isActive() sees it inactive and runs the bounded retry.
            baritone.getBuilderProcess().onLostControl();
        }
    }

    private void onPlacementEnded() {
        List<BlockPos> missing = new ArrayList<>();
        for (BlockPos c : roundCells) {
            if (!isTorch(c)) {
                missing.add(c);
            }
        }
        placedThisRound = roundCells.size() - missing.size();
        if (!missing.isEmpty() && ++placeRetries <= MAX_PLACE_RETRIES && countTorches() > 0) {
            stallTicks = 0;
            lastPresent = placedThisRound;
            summary = String.format(Locale.ROOT, "Spawn-proof retry %d/%d (%d torch cell(s) still empty)",
                    placeRetries, MAX_PLACE_RETRIES, missing.size());
            startBuilder(missing);
            return;
        }
        if (!missing.isEmpty()) {
            giveUpNote += String.format(Locale.ROOT, "Round %d: %d planned torch cell(s) were never placed. ", round, missing.size());
        }
        phase = Phase.SETTLING;
        resetSettle();
        summary = "Spawn-proof waiting for light to settle";
    }

    private void resetSettle() {
        settleTicks = 0;
        stableTicks = 0;
        lastSignature = Integer.MIN_VALUE;
    }

    /**
     * The client light engine's own "has work" flag also counts storage inconsistencies, which can stay set for good
     * (for example while a neighbouring light section is not loaded), so it cannot be the gate. Light counts as settled
     * when every placed torch itself reads at full strength and the block-light reading of every cell of the selection
     * has not changed for {@link #SETTLE_QUIET_TICKS} ticks.
     */
    private void tickSettle() {
        Level world = ctx.world();
        if (world == null) {
            return;
        }
        settleTicks++;
        int every = box.volume() > 20_000 ? 5 : 2;
        if (settleTicks % every == 0) {
            int sig = lightSignature(world);
            if (sig == lastSignature) {
                stableTicks += every;
            } else {
                stableTicks = 0;
                lastSignature = sig;
            }
        }
        boolean torchesLit = true;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (BlockPos c : roundCells) {
            if (isTorch(c)) {
                at.set(c);
                torchesLit &= world.getBrightness(LightLayer.BLOCK, at) >= 14;
            }
        }
        boolean settled = settleTicks >= SETTLE_MIN_TICKS && stableTicks >= SETTLE_QUIET_TICKS && torchesLit;
        if (settled || settleTicks >= SETTLE_MAX_TICKS) {
            finishRound(settled);
        }
    }

    private int lightSignature(Level world) {
        int h = 1;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        int n = (int) box.volume();
        for (int i = 0; i < n; i++) {
            at.set(box.xAt(i), box.yAt(i), box.zAt(i));
            h = 31 * h + (world.isLoaded(at) ? world.getBrightness(LightLayer.BLOCK, at) : -2);
        }
        return h;
    }

    private void finishRound(boolean settled) {
        scanDigs();
        Level world = ctx.world();
        SpawnGrid grid = SpawnGrid.capture(box, new SpawnWorldProbe(world));
        // An unsettled reading of a cell that was dark is never certified; it is reported unknown.
        SpawnReach reach = allowNearStart
                ? SpawnReach.floodFromNear(baritone, box, startX, startY, startZ)
                : SpawnReach.flood(baritone, box, startX, startY, startZ);
        reachTruncated |= reach.truncated;
        SpawnSurvey s = SpawnSurvey.run(grid, startX, startY, startZ, settled ? null : priorDark, reach.reachable);
        current = s;
        boolean canFallback = allowLocalFallback && (placedThisRound > 0 || (round == 1 && assignedPlanCells != null));
        boolean again = !abortedForViolation && settled && s.darkReachable.length > 0 && round < MAX_ROUNDS && canFallback && countTorches() > 0;
        if (again) {
            round++;
            beginRound();
            return;
        }
        if (settled && s.darkReachable.length > 0 && countTorches() == 0) {
            outOfTorches = true;
        }
        finalizeRun(settled);
    }

    private void finalizeRun(boolean settled) {
        SpawnSurvey s = current;
        BitSet verified = new BitSet();
        for (int i : s.safe) {
            verified.set(i);
        }
        List<Integer> required = new ArrayList<>();
        for (int i : firstSurvey.darkReachable) {
            if (verified.get(i)) {
                required.add(i);
            }
        }
        GridBaseline.Result base = GridBaseline.evaluate(firstSurvey, required.stream().mapToInt(Integer::intValue).toArray());
        int placed = 0;
        int outside = 0;
        for (long k : everPlanned) {
            BlockPos p = BlockPos.of(k);
            if (isTorch(p)) {
                placed++;
                if (!box.contains(p.getX(), p.getY(), p.getZ())) {
                    outside++;
                }
            }
        }
        String note = giveUpNote + (outOfTorches ? "Torch stock ran short of the plan. " : "")
                + (reachTruncated ? "The reachability flood hit its " + SpawnReach.TIME_CAP_MS + " ms cap, so some reachable cells may be listed unreachable. " : "")
                + (settled ? "" : "Light did not settle within " + SETTLE_MAX_TICKS + " ticks; cells that were dark are reported unknown. ");
        SpawnProofReport r = new SpawnProofReport(s, Math.max(firstPlanned, 0), placed, outside, round, settled, base, note.trim(),
                dug.size(), digOnlyDarkFirst, protectedBreakAttempts);
        lastReport = r;
        lastSnapshot = toSnapshot(r, s, new int[0], outOfTorches);
        cleanupGuards();
        phase = Phase.IDLE;
        assignedPlanCells = null;
        allowLocalFallback = true;
        allowNearStart = false;
        boolean ok = r.remainingEligible == 0 && r.unknown == 0 && !abortedForViolation;
        ProcessOutcome.Reason why = ok ? ProcessOutcome.Reason.NONE
                : abortedForViolation ? ProcessOutcome.Reason.REJECTED
                : !settled ? ProcessOutcome.Reason.TIMEOUT
                : outOfTorches ? ProcessOutcome.Reason.MISSING_RESOURCE
                : ProcessOutcome.Reason.UNREACHABLE;
        outcome = outcome.end(ok ? ProcessOutcome.State.SUCCEEDED : ProcessOutcome.State.FAILED, why);
        summary = "Spawn-proof " + (ok ? "done: " : "incomplete: ") + oneLine(r);
        for (String line : r.format().split("\n")) {
            logDirect(line);
        }
    }

    private static ISpawnProofProcess.Snapshot toSnapshot(SpawnProofReport r, SpawnSurvey s, int[] plannedIdx, boolean ranOut) {
        SpawnBox b = r.box;
        int[] plannedXYZ = new int[plannedIdx.length * 3];
        for (int i = 0; i < plannedIdx.length; i++) {
            int idx = plannedIdx[i];
            plannedXYZ[i * 3] = b.xAt(idx);
            plannedXYZ[i * 3 + 1] = b.yAt(idx);
            plannedXYZ[i * 3 + 2] = b.zAt(idx);
        }
        int[] darkXYZ = new int[s.darkReachable.length * 3];
        for (int i = 0; i < s.darkReachable.length; i++) {
            int idx = s.darkReachable[i];
            darkXYZ[i * 3] = b.xAt(idx);
            darkXYZ[i * 3 + 1] = b.yAt(idx);
            darkXYZ[i * 3 + 2] = b.zAt(idx);
        }
        List<ISpawnProofProcess.PocketInfo> pockets = new ArrayList<>(r.pockets.size());
        for (SpawnSurvey.Pocket p : r.pockets) {
            SpawnBox pb = p.bounds();
            pockets.add(new ISpawnProofProcess.PocketInfo(p.cells(), pb.minX(), pb.minY(), pb.minZ(), pb.maxX(), pb.maxY(), pb.maxZ()));
        }
        GridBaseline.Result base = r.baseline;
        return new ISpawnProofProcess.Snapshot(
                true, "", SpawnRules.SCOPE,
                b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ(),
                r.verifiedSafe, r.remainingEligible, r.unresolvedUnreachable, r.unknown,
                r.notSpawnable, r.notSurface,
                r.torchesPlannedFirst, r.torchesPlaced, r.torchesOutsideBox, r.rounds, r.settled, ranOut,
                base == null || base.skipped() ? -1 : base.torches(),
                base == null || base.skipped() ? 0 : base.pitch(),
                base == null || base.skipped() ? -1 : base.anchoredTorches(),
                base == null || base.skipped() ? 0 : base.anchoredPitch(),
                base == null ? -1 : base.naiveTorches(),
                r.dugBlocks, r.digOnlyDarkCells, r.protectedBreakAttempts,
                plannedXYZ, darkXYZ, pockets, r.note
        );
    }

    // ------------------------------------------------------------------ helpers

    private boolean isTorch(BlockPos p) {
        Level w = ctx.world();
        return w != null && w.isLoaded(p) && (w.getBlockState(p).is(Blocks.TORCH) || w.getBlockState(p).is(Blocks.WALL_TORCH));
    }

    private int countPresent(List<BlockPos> cells) {
        int n = 0;
        for (BlockPos c : cells) {
            if (isTorch(c)) {
                n++;
            }
        }
        return n;
    }

    private int countTorches() {
        if (ctx.entity() == null) {
            return 0;
        }
        int count = 0;
        var inv = ctx.entity().getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.is(Items.TORCH)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private static String planText(SpawnSurvey s, TorchPlanner.Plan plan, int stock) {
        StringBuilder sb = new StringBuilder();
        sb.append("Plan: ").append(plan.torches().length).append(" torch(es) for ").append(s.darkReachable.length)
                .append(" reachable dark cell(s) (").append(plan.uncovered().length).append(" the plan cannot light); inventory has ")
                .append(stock);
        int shown = 0;
        for (String c : TorchPlanner.describe(s.grid.box, plan.torches())) {
            sb.append(shown++ == 0 ? ": " : " ").append(c);
            if (shown >= 12) {
                sb.append(" ...");
                break;
            }
        }
        return sb.toString();
    }

    private static String oneLine(SpawnProofReport r) {
        return String.format(Locale.ROOT, "safe=%d remaining=%d unresolved=%d unknown=%d torches=%d",
                r.verifiedSafe, r.remainingEligible, r.unresolvedUnreachable, r.unknown, r.torchesPlaced);
    }

    private void stopBuilder() {
        if (baritone.getBuilderProcess().isActive()) {
            baritone.getBuilderProcess().onLostControl();
        }
    }

    /**
     * Digging is on, within rules. The break guard (the project's guard slot, composed with whatever guard was there)
     * refuses every block that is not natural terrain inside the selection; the engine's own protections (disallowed
     * blocks, the AltoClef avoiders, lava and ice adjacency) stay in force on top. Placement is limited to the
     * selection widened by its floor/head layer and no scaffolding items are allowed, so a torch is the only block
     * that can be placed. The place guard cannot be "only the planned cells": the pathing code asks the same question
     * about the block a click lands ON, so denying every floor block would make every placement impossible.
     */
    private void installGuards() {
        cleanupGuards();
        AltoClefSettings acs = AltoClefSettings.getInstance();
        final SpawnBox b = box;
        final AltoClefSettings.CellGuard prev = acs.ostinatoGuard();
        prevGuard = prev;
        acs.setOstinatoGuard((x, y, z) -> {
            if (prev != null && prev.test(x, y, z)) {
                return true;
            }
            Level w = ctx.world();
            return w != null && SpawnDigPolicy.avoidBreaking(b, x, y, z, w.getBlockState(new BlockPos(x, y, z)));
        });
        SpawnBox reach = new SpawnBox(b.minX(), b.minY() - 1, b.minZ(), b.maxX(), b.maxY() + 1, b.maxZ());
        installedPlaceAvoider = pos -> !reach.contains(pos.getX(), pos.getY(), pos.getZ());
        acs.avoidBlockPlace(installedPlaceAvoider);
        prevAllowBreak = Baritone.settings().allowBreak.value;
        Baritone.settings().allowBreak.value = true;
        prevThrowaway = Baritone.settings().acceptableThrowawayItems.value;
        Baritone.settings().acceptableThrowawayItems.value = new java.util.ArrayList<>();
        if (!Baritone.settings().allowInventory.value) {
            Baritone.settings().allowInventory.value = true;
            restoreAllowInventory = true;
        }
        // Clicking a torch onto the side of a wall places a WALL torch: same light, different block. Accept it for the cell.
        prevSubstitutes = Baritone.settings().buildValidSubstitutes.value;
        java.util.Map<net.minecraft.world.level.block.Block, List<net.minecraft.world.level.block.Block>> subs = new java.util.HashMap<>(prevSubstitutes);
        subs.put(Blocks.TORCH, List.of(Blocks.WALL_TORCH));
        Baritone.settings().buildValidSubstitutes.value = subs;
        guardsInstalled = true;
    }

    private void cleanupGuards() {
        if (!guardsInstalled) {
            return;
        }
        AltoClefSettings acs = AltoClefSettings.getInstance();
        acs.setOstinatoGuard(prevGuard);
        prevGuard = null;
        if (installedPlaceAvoider != null) {
            acs.getPlaceAvoiders().remove(installedPlaceAvoider);
            installedPlaceAvoider = null;
        }
        if (restoreAllowInventory) {
            Baritone.settings().allowInventory.value = false;
            restoreAllowInventory = false;
        }
        if (prevAllowBreak != null) {
            Baritone.settings().allowBreak.value = prevAllowBreak;
            prevAllowBreak = null;
        }
        if (prevThrowaway != null) {
            Baritone.settings().acceptableThrowawayItems.value = prevThrowaway;
            prevThrowaway = null;
        }
        if (prevSubstitutes != null) {
            Baritone.settings().buildValidSubstitutes.value = prevSubstitutes;
            prevSubstitutes = null;
        }
        guardsInstalled = false;
    }

    // ------------------------------------------------------------------ dig watch

    /** Baseline of every block in the selection, so what the run changes can be told apart from what it was allowed to. */
    private void startWatch() {
        Level w = ctx.world();
        int n = (int) box.volume();
        watchBase = new net.minecraft.world.level.block.state.BlockState[n];
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int i = 0; i < n; i++) {
            at.set(box.xAt(i), box.yAt(i), box.zAt(i));
            watchBase[i] = w.getBlockState(at);
        }
        watchEvery = n <= 20_000 ? 5 : 20;
    }

    /**
     * Baritone's own breaks do not raise the player block-interact event, so the selection is watched directly: a
     * natural block that became air (or a torch) counts as dug; any other change to a block that is not air is a
     * protected block altered, which stops the run. Past {@link #MAX_DUG_BLOCKS} the run stops too. The guards are meant
     * to make both impossible; this is what reports it if they ever are not.
     */
    private void scanDigs() {
        Level w = ctx.world();
        if (w == null || watchBase == null) {
            return;
        }
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int i = 0; i < watchBase.length; i++) {
            at.set(box.xAt(i), box.yAt(i), box.zAt(i));
            var cur = w.getBlockState(at);
            var was = watchBase[i];
            if (cur == was) {
                continue;
            }
            watchBase[i] = cur;
            boolean torch = cur.is(Blocks.TORCH) || cur.is(Blocks.WALL_TORCH);
            if (was.isAir() || (!was.getFluidState().isEmpty() && cur.isAir())) {
                continue; // placed into open air (our torch) or fluid levels moving
            }
            if (SpawnDigPolicy.diggable(was) && (cur.isAir() || torch)) {
                dug.add(at.asLong());
            } else if (!SpawnDigPolicy.diggable(was)) {
                protectedBreakAttempts++;
                violationPending = true;
            }
        }
        if (dug.size() > MAX_DUG_BLOCKS) {
            giveUpNote += "Stopped: more than " + MAX_DUG_BLOCKS + " blocks were dug. ";
            violationPending = true;
        }
    }

    private void abortForViolation() {
        stopBuilder();
        violationPending = false;
        giveUpNote += protectedBreakAttempts > 0
                ? "Stopped: a break outside the dig rules was attempted (" + protectedBreakAttempts + "). "
                : "";
        phase = Phase.SETTLING;
        resetSettle();
        abortedForViolation = true;
        summary = "Spawn-proof stopped (dig rule)";
    }
}

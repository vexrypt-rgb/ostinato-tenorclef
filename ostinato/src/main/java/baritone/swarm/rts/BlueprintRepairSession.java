package baritone.swarm.rts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Ostinato: Pure JDK live blueprint comparison and scoped repair state machine.
 * <ul>
 *   <li>Compares only active blueprint cells against client-visible observations.</li>
 *   <li>Preserves legacy name-only matching when a cell has no explicit properties.</li>
 *   <li>Surfaces unsupported explicit state requirements (and door / double-chest halves that cannot exist as
 *       written) as {@link Blueprint.DiscrepancyKind#UNSUPPORTED} so neither the bot nor editor silently marks them
 *       complete.</li>
 *   <li>Ignores runtime (dynamic) properties such as {@code powered} and {@code lit}, so a live circuit can never
 *       start a repair loop.</li>
 *   <li>Sequences work: a repeater, comparator, door, lever or button waits for the cell it stands on or is
 *       attached to; neighbour-derived properties (stair shape, wall / fence / pane connections) are judged only
 *       after the neighbours settle; plain right-click adjustments (repeater delay, comparator mode, door
 *       {@code open}) run after placement.</li>
 *   <li>Waits {@link #DEFAULT_SETTLE_TICKS} after a repaired cell matches before rereading and confirming,
 *       never treating placement clicks or builder exit alone as success, and rereads every confirmed cell once at
 *       the end so a neighbour update that undid one is caught.</li>
 *   <li>Bounds retries per cell ({@link #DEFAULT_MAX_RETRIES}) and honors cancellation.</li>
 *   <li>Immediately invalidates stale pending targets when a live edit removes or changes a cell.</li>
 * </ul>
 */
public final class BlueprintRepairSession {

    public static final int DEFAULT_SETTLE_TICKS = 5;
    public static final int DEFAULT_MAX_RETRIES = 3;
    /** Ticks without a single target reaching its approved state before a repair gives up (60 s). */
    public static final int DEFAULT_STALL_TICKS = 1200;
    /**
     * Distinct kinds of block handed to the builder at once. The builder keeps its items in the nine hotbar slots; with
     * about ten kinds plus tools it stood on a valid stand holding the wrong item until the stall limit (live run 7),
     * so placement goes in batches that leave room for an axe, a pickaxe and a throwaway block.
     */
    public static final int MAX_KINDS_PER_BATCH = 5;

    public record CellObservation(boolean loaded, String block, Map<String, String> properties) {
        public CellObservation {
            block = block == null ? "air" : BlockStateSpec.baseBlockId(block);
            properties = properties == null ? Map.of() : Map.copyOf(properties);
        }

        public static CellObservation unloaded() {
            return new CellObservation(false, "air", Map.of());
        }

        public static CellObservation air() {
            return new CellObservation(true, "air", Map.of());
        }

        public static CellObservation of(String block, Map<String, String> properties) {
            return new CellObservation(true, block, properties);
        }

        public boolean isAir() {
            return block.isEmpty() || "air".equals(block) || "cave_air".equals(block) || "void_air".equals(block);
        }
    }

    @FunctionalInterface
    public interface WorldReader {
        CellObservation read(int x, int y, int z);
    }

    public record Comparison(long version, int total, List<int[]> matched, List<Blueprint.Discrepancy> discrepancies,
                             int transientIgnored) {
        public Comparison {
            matched = matched == null ? List.of() : List.copyOf(matched);
            discrepancies = discrepancies == null ? List.of() : List.copyOf(discrepancies);
        }

        public Comparison(long version, int total, List<int[]> matched, List<Blueprint.Discrepancy> discrepancies) {
            this(version, total, matched, discrepancies, 0);
        }

        public List<Blueprint.Discrepancy> wrongState() {
            List<Blueprint.Discrepancy> out = new ArrayList<>();
            for (Blueprint.Discrepancy d : discrepancies) {
                if (d.kind() == Blueprint.DiscrepancyKind.WRONG_STATE) {
                    out.add(d);
                }
            }
            return List.copyOf(out);
        }

        public List<Blueprint.Discrepancy> unsupported() {
            List<Blueprint.Discrepancy> out = new ArrayList<>();
            for (Blueprint.Discrepancy d : discrepancies) {
                if (d.kind() == Blueprint.DiscrepancyKind.UNSUPPORTED) {
                    out.add(d);
                }
            }
            return List.copyOf(out);
        }

        public boolean allMatched() {
            return total > 0 && matched.size() == total && discrepancies.isEmpty();
        }
    }

    /**
     * Everything that keeps {@code c} from being built and verified as written: unsupported explicit state, plus
     * door / double-chest halves without a matching partner. Empty when the cell is fine.
     */
    public static List<String> cellProblems(Blueprint bp, Blueprint.Cell c) {
        List<String> reasons = new ArrayList<>(BlockStateSpec.unsupportedReasons(c.block(), c.properties()));
        if (reasons.isEmpty() && bp != null) {
            String pair = BlueprintDependencies.pairProblem(bp, c);
            if (pair != null) {
                reasons.add(pair);
            }
        }
        return reasons;
    }

    /** Static unsupported-property scan (works offline in the editor without a live world). */
    public static List<Blueprint.Discrepancy> unsupportedCells(Blueprint bp) {
        if (bp == null || bp.size() == 0) {
            return List.of();
        }
        List<Blueprint.Discrepancy> out = new ArrayList<>();
        for (Blueprint.Cell c : bp.cells()) {
            List<String> reasons = cellProblems(bp, c);
            if (!reasons.isEmpty()) {
                out.add(new Blueprint.Discrepancy(c.x(), c.y(), c.z(), Blueprint.DiscrepancyKind.UNSUPPORTED,
                        c.spec(), "-", String.join("; ", reasons)));
            }
        }
        return List.copyOf(out);
    }

    public static Comparison compare(Blueprint bp, WorldReader world) {
        return compare(bp, world, null);
    }

    /**
     * Compares every cell of {@code bp} against {@code world}. {@code extraUnsupportedValidator}, when non-null,
     * may return an additional unsupported reason from Minecraft's live block-state registry.
     */
    public static Comparison compare(Blueprint bp, WorldReader world,
                                     Function<Blueprint.Cell, String> extraUnsupportedValidator) {
        if (bp == null || bp.size() == 0) {
            return new Comparison(bp == null ? 0 : bp.version(), 0, List.of(), List.of());
        }
        List<int[]> matched = new ArrayList<>();
        List<Blueprint.Discrepancy> discrepancies = new ArrayList<>();
        int transientIgnored = 0;
        for (Blueprint.Cell c : bp.cells()) {
            List<String> reasons = cellProblems(bp, c);
            String extraReason = extraUnsupportedValidator == null ? null : extraUnsupportedValidator.apply(c);
            if (!reasons.isEmpty() || (extraReason != null && !extraReason.isBlank())) {
                String combined = !reasons.isEmpty() ? String.join("; ", reasons) : extraReason;
                if (!reasons.isEmpty() && extraReason != null && !extraReason.isBlank()
                        && !combined.contains(extraReason)) {
                    combined = combined + "; " + extraReason;
                }
                discrepancies.add(new Blueprint.Discrepancy(c.x(), c.y(), c.z(),
                        Blueprint.DiscrepancyKind.UNSUPPORTED, c.spec(), "-", combined));
                continue;
            }
            if (BlockStateSpec.hasDynamicProperties(c.block(), c.properties())) {
                transientIgnored++;
            }
            CellObservation obs = world == null ? CellObservation.unloaded() : world.read(c.x(), c.y(), c.z());
            if (obs == null || !obs.loaded()) {
                discrepancies.add(new Blueprint.Discrepancy(c.x(), c.y(), c.z(),
                        Blueprint.DiscrepancyKind.UNLOADED, c.spec(), "-", "chunk not loaded"));
                continue;
            }
            if (BlockStateSpec.matches(c.block(), c.properties(), obs.block(), obs.properties())) {
                matched.add(new int[]{c.x(), c.y(), c.z()});
                continue;
            }
            if (obs.isAir()) {
                discrepancies.add(new Blueprint.Discrepancy(c.x(), c.y(), c.z(),
                        Blueprint.DiscrepancyKind.MISSING, c.spec(), "air", "missing block"));
                continue;
            }
            if (c.block().equals(obs.block())) {
                Map<String, String> rel = BlockStateSpec.relevantActualProperties(c.block(), c.properties(), obs.properties());
                String actualSpec = BlockStateSpec.format(obs.block(), rel);
                String diff = BlockStateSpec.mismatchReason(c.block(), c.properties(), obs.properties());
                discrepancies.add(new Blueprint.Discrepancy(c.x(), c.y(), c.z(),
                        Blueprint.DiscrepancyKind.WRONG_STATE, c.spec(), actualSpec, diff));
            } else {
                discrepancies.add(new Blueprint.Discrepancy(c.x(), c.y(), c.z(),
                        Blueprint.DiscrepancyKind.WRONG_BLOCK, c.spec(), obs.block(),
                        "found " + obs.block() + " (want " + c.block() + ")"));
            }
        }
        return new Comparison(bp.version(), bp.size(), matched, discrepancies, transientIgnored);
    }

    public enum SessionState {
        ACTIVE,
        SUCCEEDED,
        PARTIAL,
        FAILED,
        CANCELLED
    }

    public enum CellPhase {
        PENDING,
        SETTLING,
        CONFIRMED,
        FAILED
    }

    public enum ActionKind {
        NONE,
        START_BUILDER,
        STOP_BUILDER,
        /** Right-click these cells until their adjustable properties (repeater delay, door open...) match. */
        ADJUST
    }

    /**
     * @param targetCells cells the builder (or adjuster) works on
     * @param replaceCells cells the builder must break and place again even though their block looks right (a
     *                     double chest whose halves did not merge)
     */
    public record Action(ActionKind kind, Set<Long> targetCells, Set<Long> replaceCells) {
        public static final Action NONE = new Action(ActionKind.NONE, Set.of(), Set.of());
        public static final Action STOP_BUILDER = new Action(ActionKind.STOP_BUILDER, Set.of(), Set.of());

        public Action(ActionKind kind, Set<Long> targetCells) {
            this(kind, targetCells, Set.of());
        }

        public static Action startBuilder(Set<Long> cells) {
            return startBuilder(cells, Set.of());
        }

        public static Action startBuilder(Set<Long> cells, Set<Long> replace) {
            return new Action(ActionKind.START_BUILDER, Collections.unmodifiableSet(new LinkedHashSet<>(cells)),
                    Collections.unmodifiableSet(new LinkedHashSet<>(replace)));
        }

        public static Action adjust(Set<Long> cells) {
            return new Action(ActionKind.ADJUST, Collections.unmodifiableSet(new LinkedHashSet<>(cells)), Set.of());
        }
    }

    private static final class Target {
        Blueprint.Cell cell;
        CellPhase phase = CellPhase.PENDING;
        int attempts;
        int settleRemaining;
        int derivedWaited;
        String lastReason = "";
        // refreshed every tick
        boolean loaded = true;
        BlockStateSpec.Need need = BlockStateSpec.Need.PLACE;
        String lastDescription = "";
        String lastObservedType = "";

        Target(Blueprint.Cell cell) {
            this.cell = cell;
        }
    }

    private final String blueprintName;
    private Blueprint blueprint;
    private long blueprintVersion;
    private final int settleTicks;
    private final int maxRetries;
    private final Map<Long, Target> targets = new LinkedHashMap<>();
    private final List<Blueprint.Discrepancy> unsupportedRequested = new ArrayList<>();
    private final Set<Long> lastPlaceStart = new LinkedHashSet<>();
    private final Set<Long> lastAdjustStart = new LinkedHashSet<>();
    private SessionState state = SessionState.ACTIVE;
    private boolean needsBuilderRestart;
    private boolean builderStartedOnce;
    private int sweeps;

    public BlueprintRepairSession(Blueprint bp, Set<Long> requestedKeys, boolean wrongStateOnly, WorldReader world) {
        this(bp, requestedKeys, wrongStateOnly, world, null, DEFAULT_SETTLE_TICKS, DEFAULT_MAX_RETRIES);
    }

    public BlueprintRepairSession(Blueprint bp, Set<Long> requestedKeys, boolean wrongStateOnly, WorldReader world,
                                  Function<Blueprint.Cell, String> extraUnsupportedValidator,
                                  int settleTicks, int maxRetries) {
        if (bp == null) {
            throw new IllegalArgumentException("blueprint is required");
        }
        this.blueprintName = bp.name();
        this.blueprint = bp;
        this.blueprintVersion = bp.version();
        this.settleTicks = Math.max(1, settleTicks);
        this.maxRetries = Math.max(1, maxRetries);

        Comparison initial = compare(bp, world, extraUnsupportedValidator);
        Map<Long, Blueprint.Discrepancy> byKey = new LinkedHashMap<>();
        for (Blueprint.Discrepancy d : initial.discrepancies()) {
            byKey.put(Blueprint.cellKey(d.x(), d.y(), d.z()), d);
        }

        if (requestedKeys != null && !requestedKeys.isEmpty()) {
            for (Long k : requestedKeys) {
                Blueprint.Cell cell = findCell(bp, k);
                if (cell == null) {
                    continue;
                }
                Blueprint.Discrepancy d = byKey.get(k);
                if (d != null && d.kind() == Blueprint.DiscrepancyKind.UNSUPPORTED) {
                    unsupportedRequested.add(d);
                    continue;
                }
                if (d == null) {
                    // Already matching right now: no need to rebuild a matched cell.
                    continue;
                }
                if (wrongStateOnly && d.kind() != Blueprint.DiscrepancyKind.WRONG_STATE) {
                    continue;
                }
                addTarget(bp, cell);
            }
        } else {
            for (Blueprint.Discrepancy d : initial.discrepancies()) {
                long k = Blueprint.cellKey(d.x(), d.y(), d.z());
                if (d.kind() == Blueprint.DiscrepancyKind.UNSUPPORTED) {
                    unsupportedRequested.add(d);
                    continue;
                }
                if (d.kind() == Blueprint.DiscrepancyKind.UNLOADED) {
                    continue;
                }
                if (wrongStateOnly && d.kind() != Blueprint.DiscrepancyKind.WRONG_STATE) {
                    continue;
                }
                Blueprint.Cell cell = findCell(bp, k);
                if (cell != null) {
                    addTarget(bp, cell);
                }
            }
        }

        if (targets.isEmpty()) {
            state = unsupportedRequested.isEmpty() ? SessionState.SUCCEEDED : SessionState.PARTIAL;
        } else {
            needsBuilderRestart = true;
        }
    }

    /** An upper door half is repaired through its lower half, which places both. */
    private void addTarget(Blueprint bp, Blueprint.Cell cell) {
        Blueprint.Cell anchor = BlueprintDependencies.anchor(bp, cell);
        targets.putIfAbsent(Blueprint.cellKey(anchor.x(), anchor.y(), anchor.z()), new Target(anchor));
    }

    private static Blueprint.Cell findCell(Blueprint bp, long key) {
        for (Blueprint.Cell c : bp.cells()) {
            if (Blueprint.cellKey(c.x(), c.y(), c.z()) == key) {
                return c;
            }
        }
        return null;
    }

    public String blueprintName() {
        return blueprintName;
    }

    public long blueprintVersion() {
        return blueprintVersion;
    }

    public SessionState state() {
        return state;
    }

    public boolean isActive() {
        return state == SessionState.ACTIVE;
    }

    /** Returns the keys of targets currently pending or settling. */
    public Set<Long> pendingKeys() {
        Set<Long> out = new LinkedHashSet<>();
        for (Map.Entry<Long, Target> e : targets.entrySet()) {
            if (e.getValue().phase == CellPhase.PENDING || e.getValue().phase == CellPhase.SETTLING) {
                out.add(e.getKey());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    /** Returns the keys of targets confirmed after neighbor-update settling and reread. */
    public Set<Long> confirmedKeys() {
        Set<Long> out = new LinkedHashSet<>();
        for (Map.Entry<Long, Target> e : targets.entrySet()) {
            if (e.getValue().phase == CellPhase.CONFIRMED) {
                out.add(e.getKey());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    public Set<Long> failedKeys() {
        Set<Long> out = new LinkedHashSet<>();
        for (Map.Entry<Long, Target> e : targets.entrySet()) {
            if (e.getValue().phase == CellPhase.FAILED) {
                out.add(e.getKey());
            }
        }
        return Collections.unmodifiableSet(out);
    }

    public List<Blueprint.Discrepancy> failedDiscrepancies() {
        List<Blueprint.Discrepancy> out = new ArrayList<>();
        for (Target t : targets.values()) {
            if (t.phase == CellPhase.FAILED) {
                out.add(new Blueprint.Discrepancy(t.cell.x(), t.cell.y(), t.cell.z(),
                        Blueprint.DiscrepancyKind.REPAIR_FAILED, t.cell.spec(), "-",
                        t.lastReason.isEmpty() ? "exceeded " + maxRetries + " repair attempts" : t.lastReason));
            }
        }
        return List.copyOf(out);
    }

    /** Targets that currently read as their approved state (settling or confirmed): the repair's measure of progress. */
    public int progress() {
        int n = 0;
        for (Target t : targets.values()) {
            if (t.phase == CellPhase.SETTLING || t.phase == CellPhase.CONFIRMED) {
                n++;
            }
        }
        return n;
    }

    /**
     * The builder has made no progress for too long (it is searching for a route that does not exist, or has no
     * materials): every target still pending or settling is failed with {@code reason} and the session ends.
     * Bounds a repair whose builder never stops by itself, which the per-attempt retry count cannot.
     */
    public Action failStalled(String reason, boolean builderActive) {
        if (state != SessionState.ACTIVE) {
            return Action.NONE;
        }
        for (Target t : targets.values()) {
            if (t.phase == CellPhase.PENDING || t.phase == CellPhase.SETTLING) {
                t.phase = CellPhase.FAILED;
                t.lastReason = reason;
            }
        }
        needsBuilderRestart = false;
        finishState();
        return builderActive ? Action.STOP_BUILDER : Action.NONE;
    }

    public void cancel() {
        if (state == SessionState.ACTIVE) {
            state = SessionState.CANCELLED;
            targets.clear();
            needsBuilderRestart = false;
        }
    }

    /**
     * Immediately reconciles pending repair targets against an updated live blueprint.
     * Any removed cell is dropped immediately; any changed cell is invalidated (removed from stale work and updated
     * or dropped if now unsupported) so the bot never restores a removed cell or places an outdated state.
     *
     * @return true if the active repair target set changed and the builder must be restarted or stopped immediately.
     */
    public boolean reconcile(Blueprint updated) {
        return reconcile(updated, null);
    }

    public boolean reconcile(Blueprint updated, Function<Blueprint.Cell, String> extraUnsupportedValidator) {
        if (state != SessionState.ACTIVE) {
            return false;
        }
        if (updated == null) {
            cancel();
            return true;
        }
        blueprint = updated;
        blueprintVersion = updated.version();
        boolean changed = false;
        List<Long> toRemove = new ArrayList<>();
        for (Map.Entry<Long, Target> e : targets.entrySet()) {
            long k = e.getKey();
            Target t = e.getValue();
            if (t.phase == CellPhase.CONFIRMED || t.phase == CellPhase.FAILED) {
                Blueprint.Cell now = updated.at(t.cell.x(), t.cell.y(), t.cell.z());
                if (now == null || !now.equals(t.cell)) {
                    toRemove.add(k);
                }
                continue;
            }
            Blueprint.Cell now = updated.at(t.cell.x(), t.cell.y(), t.cell.z());
            if (now == null) {
                // Live edit removed this target cell: immediately drop so bot never restores it.
                toRemove.add(k);
                changed = true;
                continue;
            }
            if (!now.equals(t.cell)) {
                // Live edit modified this target cell: invalidate stale attempt immediately.
                List<String> unsup = cellProblems(updated, now);
                String extra = extraUnsupportedValidator == null ? null : extraUnsupportedValidator.apply(now);
                if (!unsup.isEmpty() || (extra != null && !extra.isBlank())) {
                    toRemove.add(k);
                    unsupportedRequested.add(new Blueprint.Discrepancy(now.x(), now.y(), now.z(),
                            Blueprint.DiscrepancyKind.UNSUPPORTED, now.spec(), "-",
                            !unsup.isEmpty() ? String.join("; ", unsup) : extra));
                } else {
                    t.cell = now;
                    t.phase = CellPhase.PENDING;
                    t.settleRemaining = 0;
                    t.derivedWaited = 0;
                    t.attempts = 0;
                    t.lastReason = "updated by live edit";
                }
                changed = true;
            }
        }
        for (Long k : toRemove) {
            targets.remove(k);
        }
        if (changed) {
            lastPlaceStart.clear();
            lastAdjustStart.clear();
            if (activePendingOrSettling().isEmpty()) {
                finishState();
                needsBuilderRestart = false;
            } else {
                needsBuilderRestart = true;
            }
        }
        return changed;
    }

    public Action tick(WorldReader world, boolean builderActive, boolean builderPaused) {
        return tick(world, builderActive, builderPaused, false);
    }

    /**
     * Advances the repair state machine by one tick using client-visible world observations.
     *
     * @param adjusterActive true while the right-click adjuster still works on a previous {@link ActionKind#ADJUST}
     */
    public Action tick(WorldReader world, boolean builderActive, boolean builderPaused, boolean adjusterActive) {
        if (state == SessionState.CANCELLED) {
            return builderActive ? Action.STOP_BUILDER : Action.NONE;
        }
        if (state != SessionState.ACTIVE) {
            return Action.NONE;
        }

        // 1. Read every open target: what does it still need, and does it match right now?
        for (Target t : targets.values()) {
            if (t.phase == CellPhase.CONFIRMED || t.phase == CellPhase.FAILED) {
                continue;
            }
            probe(t, world);
        }

        // 2. Phase transitions of the settle window.
        Set<Long> stillPending = new LinkedHashSet<>();
        int settlingCount = 0;
        for (Map.Entry<Long, Target> e : targets.entrySet()) {
            long key = e.getKey();
            Target t = e.getValue();
            if (t.phase == CellPhase.CONFIRMED || t.phase == CellPhase.FAILED) {
                continue;
            }
            boolean matched = t.loaded && t.need == BlockStateSpec.Need.NONE;
            if (matched) {
                if (t.phase == CellPhase.PENDING) {
                    t.phase = CellPhase.SETTLING;
                    t.settleRemaining = settleTicks;
                    settlingCount++;
                } else if (t.phase == CellPhase.SETTLING) {
                    t.settleRemaining--;
                    if (t.settleRemaining <= 0) {
                        // Neighbor updates settled and reread still matches: confirmed!
                        t.phase = CellPhase.CONFIRMED;
                    } else {
                        settlingCount++;
                    }
                }
            } else {
                if (t.phase == CellPhase.SETTLING) {
                    // Neighbor update or server correction flipped state back after placement: retry bounded!
                    t.phase = CellPhase.PENDING;
                    t.settleRemaining = 0;
                    t.attempts++;
                    t.lastReason = describe(t);
                    if (t.attempts >= maxRetries) {
                        t.phase = CellPhase.FAILED;
                        continue;
                    }
                    if (t.need == BlockStateSpec.Need.PLACE) {
                        needsBuilderRestart = true;
                    }
                } else {
                    t.lastReason = describe(t);
                }
                stillPending.add(key);
            }
        }

        // 3. A cell that waits on a prerequisite that failed can never be built.
        boolean cascaded = true;
        while (cascaded) {
            cascaded = false;
            for (Long key : new ArrayList<>(stillPending)) {
                Target t = targets.get(key);
                for (Long pre : BlueprintDependencies.prerequisites(blueprint, t.cell)) {
                    Target p = targets.get(pre);
                    if (p != null && p.phase == CellPhase.FAILED) {
                        t.phase = CellPhase.FAILED;
                        t.lastReason = "prerequisite " + p.cell.x() + "," + p.cell.y() + "," + p.cell.z() + " failed";
                        stillPending.remove(key);
                        cascaded = true;
                        break;
                    }
                }
            }
        }

        if (stillPending.isEmpty() && settlingCount == 0) {
            // Everything open is done: reread every confirmed cell once before finishing, so a neighbour update
            // that undid one (a support block popping its lever) is repaired instead of reported as success.
            if (sweepConfirmed(world)) {
                needsBuilderRestart = true;
                return Action.NONE;
            }
            finishState();
            return builderActive ? Action.STOP_BUILDER : Action.NONE;
        }

        if (stillPending.isEmpty()) {
            // Every remaining target is in SETTLING: wait for settle window to finish before completing.
            return builderActive ? Action.STOP_BUILDER : Action.NONE;
        }

        // 4. What can be done now? Placement first, then right-click adjustments, derived cells only wait.
        Set<Long> placeReady = new LinkedHashSet<>();
        Set<Long> adjustReady = new LinkedHashSet<>();
        Set<Long> replace = new LinkedHashSet<>();
        for (Long key : stillPending) {
            Target t = targets.get(key);
            if (!t.loaded) {
                placeReady.add(key); // the builder walks there; nothing is judged until the chunk loads
                continue;
            }
            switch (t.need) {
                case PLACE -> {
                    if (prerequisitesStand(t)) {
                        placeReady.add(key);
                    } else {
                        t.lastReason = "waiting for the cell it stands on";
                    }
                }
                case ADJUST -> {
                    if (prerequisitesStand(t)) {
                        adjustReady.add(key);
                    }
                }
                case DERIVED -> {
                    if (!neighboursPlaced(t)) {
                        t.derivedWaited = 0;
                        t.lastReason = "waiting for neighbouring cells before judging " + describe(t);
                    } else if (++t.derivedWaited >= settleTicks) {
                        if (isUnmergedChest(t)) {
                            t.attempts++;
                            if (t.attempts >= maxRetries) {
                                failTarget(t, "double chest halves did not merge after " + maxRetries + " attempts");
                            } else {
                                replace.add(key);
                                placeReady.add(key);
                                t.derivedWaited = 0;
                            }
                        } else {
                            failTarget(t, describe(t) + " did not settle after the neighbouring cells matched");
                        }
                    }
                }
                case NONE -> { }
            }
        }
        stillPending.removeIf(k -> targets.get(k).phase == CellPhase.FAILED);
        placeReady.removeIf(k -> targets.get(k).phase == CellPhase.FAILED);
        adjustReady.removeIf(k -> targets.get(k).phase == CellPhase.FAILED);
        if (stillPending.isEmpty() && settlingCount == 0) {
            finishState();
            return builderActive ? Action.STOP_BUILDER : Action.NONE;
        }

        if (!placeReady.isEmpty()) {
            placeReady = batchByKind(placeReady);
            boolean unfinished = !lastPlaceStart.containsAll(placeReady);
            if (needsBuilderRestart || (unfinished && builderActive && !builderPaused)) {
                return startBuilder(placeReady, replace);
            }
            // Builder finished or paused while cells still mismatch -> bounded retry!
            if (!builderActive || builderPaused) {
                Set<Long> retryable = new LinkedHashSet<>();
                for (Long key : placeReady) {
                    Target t = targets.get(key);
                    if (builderStartedOnce && lastPlaceStart.contains(key) && !replace.contains(key)) {
                        t.attempts++;
                    }
                    if (t.attempts >= maxRetries) {
                        failTarget(t, t.lastReason.isEmpty() ? "failed after " + maxRetries + " attempts" : t.lastReason);
                    } else {
                        retryable.add(key);
                    }
                }
                if (retryable.isEmpty()) {
                    if (settlingCount == 0 && activePendingOrSettling().isEmpty()) {
                        finishState();
                    }
                    return builderActive ? Action.STOP_BUILDER : Action.NONE;
                }
                return startBuilder(retryable, replace);
            }
            return Action.NONE;
        }

        if (!adjustReady.isEmpty()) {
            if (builderActive) {
                return Action.STOP_BUILDER; // nothing left for it to place; it must not hold the adjuster off
            }
            if (adjusterActive) {
                return Action.NONE;
            }
            Set<Long> retryable = new LinkedHashSet<>();
            for (Long key : adjustReady) {
                Target t = targets.get(key);
                if (lastAdjustStart.contains(key)) {
                    t.attempts++;
                }
                if (t.attempts >= maxRetries) {
                    failTarget(t, t.lastReason.isEmpty() ? "adjusting failed after " + maxRetries + " attempts" : t.lastReason);
                } else {
                    retryable.add(key);
                }
            }
            if (retryable.isEmpty()) {
                if (settlingCount == 0 && activePendingOrSettling().isEmpty()) {
                    finishState();
                }
                return Action.NONE;
            }
            lastAdjustStart.clear();
            lastAdjustStart.addAll(retryable);
            return Action.adjust(retryable);
        }

        // Only waiting cells are left (derived cells, or cells behind a prerequisite that is still being placed).
        return Action.NONE;
    }

    /**
     * At most {@link #MAX_KINDS_PER_BATCH} kinds of block, keeping the kinds of the running batch first so the builder
     * is not restarted while it still works on them; the next kinds follow once a batch is confirmed or failed.
     */
    Set<Long> batchByKind(Set<Long> ready) {
        Set<String> kinds = new LinkedHashSet<>();
        for (Long key : ready) {
            if (lastPlaceStart.contains(key)) {
                kinds.add(targets.get(key).cell.block());
            }
        }
        for (Long key : ready) {
            if (kinds.size() >= MAX_KINDS_PER_BATCH) {
                break;
            }
            kinds.add(targets.get(key).cell.block());
        }
        Set<Long> batch = new LinkedHashSet<>();
        for (Long key : ready) {
            if (kinds.contains(targets.get(key).cell.block())) {
                batch.add(key);
            }
        }
        return batch;
    }

    private Action startBuilder(Set<Long> cells, Set<Long> replace) {
        needsBuilderRestart = false;
        builderStartedOnce = true;
        lastPlaceStart.clear();
        lastPlaceStart.addAll(cells);
        return Action.startBuilder(cells, replace);
    }

    private void failTarget(Target t, String reason) {
        t.phase = CellPhase.FAILED;
        if (t.lastReason.isEmpty() || reason != null) {
            t.lastReason = reason;
        }
    }

    /** Reads {@code t} and stores what it still needs. A door's upper half counts: the lower half places both. */
    private void probe(Target t, WorldReader world) {
        CellObservation obs = world == null ? CellObservation.unloaded() : world.read(t.cell.x(), t.cell.y(), t.cell.z());
        if (obs == null || !obs.loaded()) {
            t.loaded = false;
            t.need = BlockStateSpec.Need.PLACE;
            return;
        }
        t.loaded = true;
        t.lastDescription = describeObservation(t.cell, obs);
        t.lastObservedType = obs.properties().getOrDefault("type", "");
        BlockStateSpec.Need need = BlockStateSpec.need(t.cell.block(), t.cell.properties(), obs.block(), obs.properties());
        for (Blueprint.Cell comp : BlueprintDependencies.companions(blueprint, t.cell)) {
            CellObservation co = world == null ? CellObservation.unloaded() : world.read(comp.x(), comp.y(), comp.z());
            if (co == null || !co.loaded()) {
                continue;
            }
            BlockStateSpec.Need cn = BlockStateSpec.need(comp.block(), comp.properties(), co.block(), co.properties());
            if (cn != BlockStateSpec.Need.NONE && cn != BlockStateSpec.Need.DERIVED && need.compareTo(cn) < 0) {
                need = cn;
            }
        }
        t.need = need;
    }

    private boolean prerequisitesStand(Target t) {
        for (Long pre : BlueprintDependencies.prerequisites(blueprint, t.cell)) {
            Target p = targets.get(pre);
            if (p != null && p.phase != CellPhase.CONFIRMED && p.phase != CellPhase.SETTLING) {
                return false;
            }
        }
        return true;
    }

    /** No neighbour of {@code t} is still being placed or adjusted (neighbours that only await their own derived state do not block). */
    private boolean neighboursPlaced(Target t) {
        for (Long nk : BlueprintDependencies.derivedNeighbours(blueprint, t.cell)) {
            Target n = targets.get(nk);
            if (n == null || n == t) {
                continue;
            }
            if ((n.phase == CellPhase.PENDING || n.phase == CellPhase.SETTLING)
                    && (!n.loaded || n.need == BlockStateSpec.Need.PLACE || n.need == BlockStateSpec.Need.ADJUST
                    || n.phase == CellPhase.SETTLING)) {
                return false;
            }
        }
        return true;
    }

    private boolean isUnmergedChest(Target t) {
        return BlockStateSpec.familyOf(t.cell.block()) == BlockStateSpec.Family.CHEST
                && BlockStateSpec.chestPartnerOffset(t.cell.block(), t.cell.properties()) != null
                && "single".equals(t.lastObservedType);
    }

    private boolean sweepConfirmed(WorldReader world) {
        if (sweeps >= 2) {
            return false;
        }
        boolean regressed = false;
        for (Target t : targets.values()) {
            if (t.phase != CellPhase.CONFIRMED) {
                continue;
            }
            probe(t, world);
            if (t.loaded && t.need != BlockStateSpec.Need.NONE) {
                t.phase = CellPhase.PENDING;
                t.attempts++;
                t.derivedWaited = 0;
                t.lastReason = "changed back after it settled: " + describe(t);
                if (t.attempts >= maxRetries) {
                    t.phase = CellPhase.FAILED;
                } else {
                    regressed = true;
                }
            }
        }
        if (regressed) {
            sweeps++;
        }
        return regressed;
    }

    private Set<Long> activePendingOrSettling() {
        Set<Long> out = new LinkedHashSet<>();
        for (Map.Entry<Long, Target> e : targets.entrySet()) {
            if (e.getValue().phase == CellPhase.PENDING || e.getValue().phase == CellPhase.SETTLING) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    private void finishState() {
        boolean anyFailed = !failedKeys().isEmpty();
        boolean anyConfirmed = !confirmedKeys().isEmpty();
        if (anyFailed && !anyConfirmed) {
            state = SessionState.FAILED;
        } else if (anyFailed || !unsupportedRequested.isEmpty()) {
            state = SessionState.PARTIAL;
        } else {
            state = SessionState.SUCCEEDED;
        }
    }

    private String describe(Target t) {
        return t.loaded ? t.lastDescription : "chunk not loaded";
    }

    private static String describeObservation(Blueprint.Cell expected, CellObservation obs) {
        if (obs == null || !obs.loaded()) {
            return "chunk not loaded";
        }
        if (obs.isAir()) {
            return "cell is air";
        }
        if (expected.block().equals(obs.block())) {
            String diff = BlockStateSpec.mismatchReason(expected.block(), expected.properties(), obs.properties());
            return diff.isEmpty() ? "state mismatch" : diff;
        }
        return "found " + obs.block() + " (want " + expected.block() + ")";
    }

    public String statusNote() {
        int total = targets.size();
        int conf = confirmedKeys().size();
        int fail = failedKeys().size();
        int unsup = unsupportedRequested.size();
        return switch (state) {
            case ACTIVE -> "repairing " + conf + "/" + total
                    + (unsup > 0 ? " (" + unsup + " unsupported)" : "");
            case SUCCEEDED -> "repaired " + conf + "/" + total;
            case PARTIAL -> "repaired " + conf + "/" + total
                    + (fail > 0 ? ", " + fail + " failed" : "")
                    + (unsup > 0 ? ", " + unsup + " unsupported" : "");
            case FAILED -> "repair failed (" + fail + "/" + total + ")";
            case CANCELLED -> "repair cancelled";
        };
    }

    /** Formats a summary note for general blueprint status that never falsely claims "done". */
    public static String summaryNote(Comparison cmp, boolean building, BlueprintRepairSession repair) {
        if (repair != null) {
            if (repair.isActive()) {
                return repair.statusNote();
            }
            if (repair.state() == SessionState.CANCELLED) {
                return "repair cancelled";
            }
            if (repair.state() == SessionState.FAILED || repair.state() == SessionState.PARTIAL) {
                return repair.statusNote();
            }
        }
        if (cmp == null || cmp.total() == 0) {
            return "empty";
        }
        if (cmp.allMatched()) {
            return "done";
        }
        int unsup = 0, wrongState = 0, wrongBlock = 0, missing = 0, unloaded = 0;
        for (Blueprint.Discrepancy d : cmp.discrepancies()) {
            switch (d.kind()) {
                case UNSUPPORTED -> unsup++;
                case WRONG_STATE -> wrongState++;
                case WRONG_BLOCK -> wrongBlock++;
                case MISSING -> missing++;
                case UNLOADED -> unloaded++;
                case REPAIR_FAILED -> {}
            }
        }
        List<String> parts = new ArrayList<>();
        if (building) {
            parts.add("building");
        }
        if (wrongState > 0) {
            parts.add(wrongState + " wrong-state");
        }
        if (wrongBlock > 0) {
            parts.add(wrongBlock + " wrong-block");
        }
        if (missing > 0) {
            parts.add(missing + " missing");
        }
        if (unsup > 0) {
            parts.add(unsup + " unsupported");
        }
        if (unloaded > 0) {
            parts.add(unloaded + " unloaded");
        }
        return parts.isEmpty() ? "idle" : String.join(", ", parts);
    }
}

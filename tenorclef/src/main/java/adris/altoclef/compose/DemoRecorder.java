package adris.altoclef.compose;

import adris.altoclef.compose.DemoStationBindings.StationPos;
import adris.altoclef.compose.DemoStep.ObservedCandidate;
import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java state machine that observes block interactions, container &amp; crafting-table screen
 * open/close transitions, and confirmed slot/inventory snapshots during an explicit recording
 * session to infer semantic {@link DemoStep} actions ({@code WITHDRAW}, {@code DEPOSIT}, {@code CRAFT}).
 * <p>
 * Supports recording a second example ({@link #startSecondExample}) and merging it with the current
 * draft via {@link DemoGeneralizer}, as well as attaching a bounded {@link DemoLoopSpec}.
 * <p>
 * Key safety invariants:
 * <ul>
 *     <li>Initial container-sync packets (where container contents populate with zero player/cursor change)
 *     refresh the open baseline rather than producing phantom deposits.</li>
 *     <li>Pure inspection or internal slot rearrangement (net zero delta) produces no step.</li>
 *     <li>Any ambiguous transfer or craft (multiple items moved/crafted, conservation mismatch,
 *     unsettled cursor on close, or unidentified station block) is explicitly recorded as
 *     {@link DemoStep.Action#UNRESOLVED} until the player edits/confirms it or disambiguates it
 *     with a second example.</li>
 * </ul>
 */
public final class DemoRecorder {

    public enum State {
        IDLE,
        RECORDING,
        REVIEWING
    }

    public enum ScreenKind {
        NONE,
        CONTAINER,
        CRAFTING_TABLE
    }

    /** Number of initial open ticks during which pure container-sync packets refresh the baseline. */
    public static final int SYNC_SETTLE_TICKS = 5;
    /** Max age of a block interaction to associate it with a newly opened screen. */
    public static final long INTERACT_WINDOW_MS = 5_000L;

    private State state = State.IDLE;
    private String draftName = "draft";
    private DemoLoopSpec loopSpec = DemoLoopSpec.once();
    private final List<DemoStep> steps = new ArrayList<>();
    private final List<StationPos> stepObservedPositions = new ArrayList<>();
    private final List<String> stationHints = new ArrayList<>();
    private int nextHintIndex = 0;
    private DemoStationBindings referenceBindings;
    private final Map<StationPos, String> sessionStationNames = new LinkedHashMap<>();
    private final Map<StationPos, String> sessionStationBlockTypes = new LinkedHashMap<>();
    private int autoStationCounter = 0;

    // Second-example generalization state
    private boolean recordingSecondExample = false;
    private DemoRoutine baseExampleDraft;
    private List<StationPos> baseObservedPositions = List.of();
    private DemoGeneralizer.MergeResult lastMergeResult;

    // Last observed block interaction
    private StationPos lastInteractPos;
    private String lastInteractBlockType = "";
    private long lastInteractMs = 0L;

    // Active open screen visit (container OR crafting table)
    private ScreenKind openKind = ScreenKind.NONE;
    private int openSyncId = -1;
    private StationPos openPos;
    private String openBlockType = "";
    private int openTicks = 0;
    private boolean baselineLocked = false;
    private ContainerSlotSnapshot containerBaseline;
    private ContainerSlotSnapshot containerLastSnapshot;
    private DemoCraftingSnapshot craftBaseline;
    private DemoCraftingSnapshot craftLastSnapshot;

    public synchronized State state() {
        return state;
    }

    public synchronized boolean isRecording() {
        return state == State.RECORDING;
    }

    public synchronized boolean isRecordingSecondExample() {
        return state == State.RECORDING && recordingSecondExample;
    }

    public synchronized boolean isScreenOpen() {
        return openKind != ScreenKind.NONE;
    }

    public synchronized ScreenKind openScreenKind() {
        return openKind;
    }

    public synchronized int openSyncId() {
        return openSyncId;
    }

    public synchronized DemoLoopSpec loopSpec() {
        return loopSpec;
    }

    public synchronized Optional<DemoGeneralizer.MergeResult> lastMergeResult() {
        return Optional.ofNullable(lastMergeResult);
    }

    /** Starts a fresh explicit recording session. */
    public synchronized void start(List<String> optionalHints, DemoStationBindings existingBindings) {
        state = State.RECORDING;
        draftName = "draft";
        loopSpec = DemoLoopSpec.once();
        recordingSecondExample = false;
        baseExampleDraft = null;
        baseObservedPositions = List.of();
        lastMergeResult = null;
        steps.clear();
        stepObservedPositions.clear();
        initSessionHintsAndBindings(optionalHints, existingBindings);
        clearInteractionState();
        clearOpenVisitState();
    }

    /**
     * Starts recording a second example of the current draft routine so {@link #stopRecording()}
     * merges both demonstrations through {@link DemoGeneralizer}.
     */
    public synchronized void startSecondExample(List<String> optionalHints, DemoStationBindings existingBindings) {
        if (state == State.RECORDING) {
            throw new IllegalStateException("Already recording. Run '@teach stop' before starting a second example.");
        }
        if (steps.isEmpty()) {
            throw new IllegalStateException("No initial demonstration recorded yet. Run '@teach start' first.");
        }
        baseExampleDraft = currentDraft();
        baseObservedPositions = new ArrayList<>(stepObservedPositions);
        lastMergeResult = null;
        recordingSecondExample = true;
        state = State.RECORDING;
        steps.clear();
        stepObservedPositions.clear();
        initSessionHintsAndBindings(optionalHints, existingBindings);
        clearInteractionState();
        clearOpenVisitState();
    }

    private void initSessionHintsAndBindings(List<String> optionalHints, DemoStationBindings existingBindings) {
        stationHints.clear();
        if (optionalHints != null) {
            for (String h : optionalHints) {
                String d = DemoStep.normalizeStationDisplay(h);
                if (!d.isEmpty()) {
                    DemoStep.normalizeStationKey(d); // validate upfront
                    stationHints.add(d);
                }
            }
        }
        nextHintIndex = 0;
        referenceBindings = existingBindings;
        sessionStationNames.clear();
        sessionStationBlockTypes.clear();
        autoStationCounter = 0;
    }

    /** Loads an existing routine into REVIEWING state for inspection or editing. */
    public synchronized void loadForReview(DemoRoutine routine) {
        state = State.REVIEWING;
        draftName = routine.name();
        loopSpec = routine.loopSpec();
        recordingSecondExample = false;
        baseExampleDraft = null;
        baseObservedPositions = List.of();
        lastMergeResult = null;
        steps.clear();
        steps.addAll(routine.steps());
        stepObservedPositions.clear();
        for (int i = 0; i < steps.size(); i++) {
            stepObservedPositions.add(null);
        }
        clearInteractionState();
        clearOpenVisitState();
    }

    /** Cancels recording or clears transient open state. Restores Example 1 if cancelling a 2nd example. */
    public synchronized void cancel() {
        clearInteractionState();
        clearOpenVisitState();
        if (state == State.RECORDING) {
            if (recordingSecondExample && baseExampleDraft != null) {
                steps.clear();
                steps.addAll(baseExampleDraft.steps());
                stepObservedPositions.clear();
                stepObservedPositions.addAll(baseObservedPositions);
                loopSpec = baseExampleDraft.loopSpec();
                draftName = baseExampleDraft.name();
                recordingSecondExample = false;
                baseExampleDraft = null;
                baseObservedPositions = List.of();
                state = steps.isEmpty() ? State.IDLE : State.REVIEWING;
            } else {
                state = steps.isEmpty() ? State.IDLE : State.REVIEWING;
            }
        }
    }

    /** Records an ordinary client right-click block interaction on a storage container or crafting table. */
    public synchronized void onBlockInteract(String dimension, int x, int y, int z, String blockType, long nowMs) {
        if (state != State.RECORDING) {
            return;
        }
        lastInteractPos = new StationPos(dimension, x, y, z);
        lastInteractBlockType = blockType == null ? "" : blockType.trim().toLowerCase(Locale.ROOT);
        lastInteractMs = nowMs;
    }

    /**
     * Marks a storage container screen open.
     */
    public synchronized void onScreenOpened(int syncId,
                                            StationPos fallbackPos,
                                            String fallbackBlockType,
                                            long nowMs) {
        openScreen(ScreenKind.CONTAINER, syncId, fallbackPos, fallbackBlockType, nowMs);
    }

    /**
     * Marks a crafting table screen open.
     */
    public synchronized void onCraftingScreenOpened(int syncId,
                                                    StationPos fallbackPos,
                                                    String fallbackBlockType,
                                                    long nowMs) {
        openScreen(ScreenKind.CRAFTING_TABLE, syncId, fallbackPos,
                (fallbackBlockType == null || fallbackBlockType.isBlank()) ? "crafting_table" : fallbackBlockType,
                nowMs);
    }

    private void openScreen(ScreenKind kind,
                            int syncId,
                            StationPos fallbackPos,
                            String fallbackBlockType,
                            long nowMs) {
        if (state != State.RECORDING) {
            return;
        }
        if (openKind == kind && openSyncId == syncId) {
            return;
        }
        if (openKind != ScreenKind.NONE) {
            finalizeOpenVisit();
        }
        openKind = kind;
        openSyncId = syncId;
        boolean interactFresh = lastInteractPos != null && (nowMs - lastInteractMs) <= INTERACT_WINDOW_MS;
        boolean interactCompatible = interactFresh && (kind == ScreenKind.CRAFTING_TABLE
                ? "crafting_table".equals(lastInteractBlockType)
                : !"crafting_table".equals(lastInteractBlockType));
        if (interactCompatible) {
            openPos = lastInteractPos;
            openBlockType = lastInteractBlockType;
        } else if (fallbackPos != null) {
            openPos = fallbackPos;
            openBlockType = fallbackBlockType == null ? "" : fallbackBlockType.trim().toLowerCase(Locale.ROOT);
        } else {
            openPos = null;
            openBlockType = kind == ScreenKind.CRAFTING_TABLE ? "crafting_table" : "";
        }
        openTicks = 0;
        baselineLocked = false;
        containerBaseline = null;
        containerLastSnapshot = null;
        craftBaseline = null;
        craftLastSnapshot = null;
    }

    /** Notes an explicit slot click event so the baseline locks immediately against subsequent changes. */
    public synchronized void onSlotClickObserved() {
        if (state == State.RECORDING && openKind != ScreenKind.NONE
                && (containerBaseline != null || craftBaseline != null)) {
            baselineLocked = true;
        }
    }

    /** Observes the live client-visible container snapshot on each tick while a container screen is open. */
    public synchronized void onContainerTick(int syncId, ContainerSlotSnapshot snapshot, long nowMs) {
        if (state != State.RECORDING || snapshot == null) {
            return;
        }
        if (openKind != ScreenKind.CONTAINER || openSyncId != syncId) {
            onScreenOpened(syncId, null, "", nowMs);
        }
        openTicks++;
        if (containerBaseline == null) {
            containerBaseline = snapshot;
            containerLastSnapshot = snapshot;
            return;
        }
        if (!baselineLocked) {
            boolean playerChanged = !playerCounts(containerBaseline).equals(playerCounts(snapshot));
            boolean cursorChanged = !containerBaseline.cursorEmpty() || !snapshot.cursorEmpty();
            if (playerChanged || cursorChanged) {
                baselineLocked = true;
            } else if (openTicks <= SYNC_SETTLE_TICKS && !containerCounts(containerBaseline).equals(containerCounts(snapshot))) {
                // Server initial container contents packet arrived while player/cursor stayed untouched.
                containerBaseline = snapshot;
            } else if (openTicks > SYNC_SETTLE_TICKS) {
                baselineLocked = true;
            }
        }
        containerLastSnapshot = snapshot;
    }

    /** Observes the live client-visible crafting table snapshot on each tick while a crafting table screen is open. */
    public synchronized void onCraftingTick(int syncId, DemoCraftingSnapshot snapshot, long nowMs) {
        if (state != State.RECORDING || snapshot == null) {
            return;
        }
        if (openKind != ScreenKind.CRAFTING_TABLE || openSyncId != syncId) {
            onCraftingScreenOpened(syncId, null, "crafting_table", nowMs);
        }
        openTicks++;
        if (craftBaseline == null) {
            craftBaseline = snapshot;
            craftLastSnapshot = snapshot;
            baselineLocked = true;
            return;
        }
        craftLastSnapshot = snapshot;
    }

    /** Finalizes the open container or crafting-table visit when the screen closes. */
    public synchronized Optional<DemoStep> onScreenClosed(long nowMs) {
        if (state != State.RECORDING || openKind == ScreenKind.NONE) {
            return Optional.empty();
        }
        return finalizeOpenVisit();
    }

    /**
     * Stops recording, finalizes any open visit, merges with Example 1 if recording a second example,
     * and transitions to REVIEWING.
     */
    public synchronized DemoRoutine stopRecording() {
        if (state == State.RECORDING) {
            if (openKind != ScreenKind.NONE) {
                finalizeOpenVisit();
            }
            if (recordingSecondExample && baseExampleDraft != null) {
                DemoRoutine example2 = new DemoRoutine(baseExampleDraft.name(), steps, loopSpec);
                DemoGeneralizer.MergeResult merge = DemoGeneralizer.merge(baseExampleDraft, example2);
                lastMergeResult = merge;

                List<StationPos> mergedPositions = new ArrayList<>(merge.routine().steps().size());
                for (int i = 0; i < merge.routine().steps().size(); i++) {
                    StationPos p1 = i < baseObservedPositions.size() ? baseObservedPositions.get(i) : null;
                    StationPos p2 = i < stepObservedPositions.size() ? stepObservedPositions.get(i) : null;
                    mergedPositions.add(p1 != null ? p1 : p2);
                }

                draftName = merge.routine().name();
                loopSpec = merge.routine().loopSpec();
                steps.clear();
                steps.addAll(merge.routine().steps());
                stepObservedPositions.clear();
                stepObservedPositions.addAll(mergedPositions);

                recordingSecondExample = false;
                baseExampleDraft = null;
                baseObservedPositions = List.of();
            }
            state = State.REVIEWING;
        }
        clearInteractionState();
        clearOpenVisitState();
        return currentDraft();
    }

    public synchronized DemoRoutine currentDraft() {
        return new DemoRoutine(draftName, steps, loopSpec);
    }

    public synchronized List<DemoStep> steps() {
        return Collections.unmodifiableList(new ArrayList<>(steps));
    }

    public synchronized DemoRoutine setLoopSpec(DemoLoopSpec newLoopSpec) {
        this.loopSpec = newLoopSpec == null ? DemoLoopSpec.once() : newLoopSpec;
        return currentDraft();
    }

    /** Returns the observed station position for a 1-based step index, if recorded in this session. */
    public synchronized Optional<StationPos> observedPosForStep(int oneBasedIndex) {
        int idx = oneBasedIndex - 1;
        if (idx < 0 || idx >= stepObservedPositions.size()) {
            return Optional.empty();
        }
        return Optional.ofNullable(stepObservedPositions.get(idx));
    }

    /**
     * Binds all station positions observed during this recording session under their current
     * (possibly renamed) station names.
     */
    public synchronized int bindObservedStations(DemoStationBindings bindings) {
        if (bindings == null) {
            return 0;
        }
        int bound = 0;
        for (int i = 0; i < steps.size(); i++) {
            DemoStep step = steps.get(i);
            StationPos pos = i < stepObservedPositions.size() ? stepObservedPositions.get(i) : null;
            if (pos != null && !step.stationKey().isEmpty()) {
                bindings.bind(step.stationName(), pos.dimension(), pos.x(), pos.y(), pos.z());
                bound++;
            }
        }
        return bound;
    }

    public synchronized DemoStep editStep(int oneBasedIndex,
                                          DemoStep.Action action,
                                          String itemId,
                                          Integer count,
                                          String stationName,
                                          boolean confirm) {
        int idx = validateStepIndex(oneBasedIndex);
        DemoStep updated = steps.get(idx).withEdit(action, itemId, count, stationName, confirm);
        steps.set(idx, updated);
        StationPos pos = stepObservedPositions.get(idx);
        if (pos != null && !updated.stationName().isEmpty()) {
            sessionStationNames.put(pos, updated.stationName());
        }
        return updated;
    }

    public synchronized DemoStep renameStation(int oneBasedIndex, String newStationName) {
        int idx = validateStepIndex(oneBasedIndex);
        DemoStep updated = steps.get(idx).withStation(newStationName);
        steps.set(idx, updated);
        StationPos pos = stepObservedPositions.get(idx);
        if (pos != null) {
            sessionStationNames.put(pos, updated.stationName());
        }
        return updated;
    }

    public synchronized DemoStep removeStep(int oneBasedIndex) {
        int idx = validateStepIndex(oneBasedIndex);
        stepObservedPositions.remove(idx);
        return steps.remove(idx);
    }

    private int validateStepIndex(int oneBasedIndex) {
        int idx = oneBasedIndex - 1;
        if (idx < 0 || idx >= steps.size()) {
            throw new IllegalArgumentException("Step #" + oneBasedIndex + " does not exist (valid: 1.." + steps.size() + ")");
        }
        return idx;
    }

    private Optional<DemoStep> finalizeOpenVisit() {
        ScreenKind kind = this.openKind;
        if (kind == ScreenKind.CRAFTING_TABLE) {
            return finalizeCraftingVisit();
        }
        if (kind == ScreenKind.CONTAINER) {
            return finalizeContainerVisit();
        }
        clearOpenVisitState();
        return Optional.empty();
    }

    private Optional<DemoStep> finalizeContainerVisit() {
        StationPos pos = this.openPos;
        String blockType = this.openBlockType;
        ContainerSlotSnapshot start = this.containerBaseline;
        ContainerSlotSnapshot end = this.containerLastSnapshot;
        clearOpenVisitState();

        if (start == null || end == null) {
            return Optional.empty();
        }

        Map<String, Integer> startContainer = containerCounts(start);
        Map<String, Integer> endContainer = containerCounts(end);
        Map<String, Integer> startPlayer = playerCounts(start);
        Map<String, Integer> endPlayer = playerCounts(end);

        Set<String> allItems = new LinkedHashSet<>();
        allItems.addAll(startContainer.keySet());
        allItems.addAll(endContainer.keySet());
        allItems.addAll(startPlayer.keySet());
        allItems.addAll(endPlayer.keySet());

        Map<String, Integer> containerDeltas = new LinkedHashMap<>();
        Map<String, Integer> playerDeltas = new LinkedHashMap<>();
        for (String item : allItems) {
            int dc = endContainer.getOrDefault(item, 0) - startContainer.getOrDefault(item, 0);
            int dp = endPlayer.getOrDefault(item, 0) - startPlayer.getOrDefault(item, 0);
            if (dc != 0 || dp != 0) {
                containerDeltas.put(item, dc);
                playerDeltas.put(item, dp);
            }
        }

        // Case 1: Unsettled cursor when container closed -> always ambiguous (keep candidate if visible).
        if (!end.cursorEmpty()) {
            String station = resolveOrAssignStationName(pos, blockType);
            String reason = "Container closed while holding " + end.cursorCount() + "x " + end.cursorItemId()
                    + " on cursor; confirm intended transfer";
            List<ObservedCandidate> cands = new ArrayList<>();
            int cursorDc = containerDeltas.getOrDefault(end.cursorItemId(), 0);
            if (cursorDc < 0) {
                cands.add(new ObservedCandidate(DemoStep.Action.WITHDRAW, end.cursorItemId(), Math.abs(cursorDc), Map.of()));
            } else if (cursorDc > 0) {
                cands.add(new ObservedCandidate(DemoStep.Action.DEPOSIT, end.cursorItemId(), cursorDc, Map.of()));
            }
            DemoStep step = DemoStep.unresolvedWithCandidates(station, blockType, reason, cands);
            appendStep(step, pos);
            return Optional.of(step);
        }

        // Case 2: Pure inspection / internal slot shuffling (zero net transfer) -> ignore cleanly.
        if (containerDeltas.isEmpty()) {
            return Optional.empty();
        }

        String station = resolveOrAssignStationName(pos, blockType);

        // Case 3: Exactly one item moved cleanly with exact container <-> player conservation.
        if (containerDeltas.size() == 1) {
            String item = containerDeltas.keySet().iterator().next();
            int dc = containerDeltas.get(item);
            int dp = playerDeltas.get(item);
            if (dc != 0 && dc == -dp) {
                DemoStep.Action action = dc < 0 ? DemoStep.Action.WITHDRAW : DemoStep.Action.DEPOSIT;
                int qty = Math.abs(dc);
                if (pos == null) {
                    DemoStep step = DemoStep.unresolvedCandidate(action, item, qty, station, blockType,
                            "Interacted container block position could not be identified; bind/confirm station");
                    appendStep(step, null);
                    return Optional.of(step);
                }
                DemoStep step = DemoStep.resolved(action, item, qty, station, blockType);
                appendStep(step, pos);
                return Optional.of(step);
            }
            // Conservation mismatch (e.g., item dropped on ground or external hopper/player interference).
            String reason = "Conservation mismatch for " + item + ": container delta " + signed(dc)
                    + " did not match inventory delta " + signed(dp);
            DemoStep step = DemoStep.unresolved(station, blockType, reason);
            appendStep(step, pos);
            return Optional.of(step);
        }

        // Case 4: Multiple items transferred in one container visit -> explicitly UNRESOLVED with candidates.
        StringBuilder details = new StringBuilder("Multiple items changed in one container visit: ");
        List<ObservedCandidate> cands = new ArrayList<>();
        boolean first = true;
        for (String item : containerDeltas.keySet()) {
            if (!first) details.append("; ");
            first = false;
            int dc = containerDeltas.get(item);
            int dp = playerDeltas.get(item);
            if (dc != 0 && dc == -dp) {
                DemoStep.Action act = dc < 0 ? DemoStep.Action.WITHDRAW : DemoStep.Action.DEPOSIT;
                int qty = Math.abs(dc);
                cands.add(new ObservedCandidate(act, item, qty, Map.of()));
                details.append(dc < 0 ? "withdraw " : "deposit ").append(qty).append("x ").append(item);
            } else {
                details.append(item).append(" (container ").append(signed(dc))
                        .append(", inventory ").append(signed(dp)).append(")");
            }
        }
        DemoStep step = DemoStep.unresolvedWithCandidates(station, blockType, details.toString(), cands);
        appendStep(step, pos);
        return Optional.of(step);
    }

    private Optional<DemoStep> finalizeCraftingVisit() {
        StationPos pos = this.openPos;
        String blockType = (this.openBlockType == null || this.openBlockType.isBlank()) ? "crafting_table" : this.openBlockType;
        DemoCraftingSnapshot start = this.craftBaseline;
        DemoCraftingSnapshot end = this.craftLastSnapshot;
        clearOpenVisitState();

        if (start == null || end == null) {
            return Optional.empty();
        }

        Map<String, Integer> before = start.totalOwnedCounts();
        Map<String, Integer> after = end.totalOwnedCounts();

        Set<String> allItems = new LinkedHashSet<>();
        allItems.addAll(before.keySet());
        allItems.addAll(after.keySet());

        Map<String, Integer> produced = new LinkedHashMap<>();
        Map<String, Integer> consumed = new LinkedHashMap<>();
        for (String item : allItems) {
            int delta = after.getOrDefault(item, 0) - before.getOrDefault(item, 0);
            if (delta > 0) {
                produced.put(item, delta);
            } else if (delta < 0) {
                consumed.put(item, -delta);
            }
        }

        // Case 1: Unsettled cursor when crafting table closed -> ambiguous.
        if (!end.cursorEmpty()) {
            String station = resolveOrAssignStationName(pos, blockType);
            String reason = "Crafting table closed while holding " + end.cursorCount() + "x " + end.cursorItemId()
                    + " on cursor; confirm intended craft";
            List<ObservedCandidate> cands = new ArrayList<>();
            if (produced.size() == 1 && !consumed.isEmpty()) {
                Map.Entry<String, Integer> prod = produced.entrySet().iterator().next();
                cands.add(new ObservedCandidate(DemoStep.Action.CRAFT, prod.getKey(), prod.getValue(), consumed));
            }
            DemoStep step = DemoStep.unresolvedWithCandidates(station, blockType, reason, cands);
            appendStep(step, pos);
            return Optional.of(step);
        }

        // Case 2: Pure inspection / placed & removed grid items without crafting -> ignore cleanly.
        if (produced.isEmpty() && consumed.isEmpty()) {
            return Optional.empty();
        }

        String station = resolveOrAssignStationName(pos, blockType);

        // Filter out container-return byproducts (e.g. empty bucket returned from milk_bucket when crafting cake)
        Map<String, Integer> primaryProduced = filterCraftByproducts(produced, consumed);

        // Case 3: Clean single output crafted from consumed inputs.
        if (primaryProduced.size() == 1 && !consumed.isEmpty()) {
            Map.Entry<String, Integer> prod = primaryProduced.entrySet().iterator().next();
            String outputItem = prod.getKey();
            int outputCount = prod.getValue();
            if (pos == null) {
                DemoStep step = DemoStep.unresolvedCandidate(DemoStep.Action.CRAFT, outputItem, outputCount,
                        station, blockType, consumed,
                        "Interacted crafting table position could not be identified; bind/confirm station",
                        List.of(new ObservedCandidate(DemoStep.Action.CRAFT, outputItem, outputCount, consumed)));
                appendStep(step, null);
                return Optional.of(step);
            }
            DemoStep step = DemoStep.craft(outputItem, outputCount, station, blockType, consumed);
            appendStep(step, pos);
            return Optional.of(step);
        }

        // Case 4: Multiple distinct outputs crafted in one visit, or items lost/gained without matching inputs.
        List<ObservedCandidate> cands = new ArrayList<>();
        StringBuilder details = new StringBuilder();
        if (primaryProduced.size() > 1 && !consumed.isEmpty()) {
            details.append("Multiple items crafted in one crafting-table visit: ");
            boolean first = true;
            for (Map.Entry<String, Integer> e : primaryProduced.entrySet()) {
                if (!first) details.append("; ");
                first = false;
                details.append("craft ").append(e.getValue()).append("x ").append(e.getKey());
                cands.add(new ObservedCandidate(DemoStep.Action.CRAFT, e.getKey(), e.getValue(), Map.of()));
            }
        } else {
            details.append("Ambiguous crafting-table inventory change (produced=").append(produced)
                    .append(", consumed=").append(consumed).append(')');
        }
        DemoStep step = DemoStep.unresolvedWithCandidates(station, blockType, details.toString(), cands);
        appendStep(step, pos);
        return Optional.of(step);
    }

    /** Excludes vanilla container-return byproducts (empty bucket / glass bottle) when a filled vessel was consumed. */
    private static Map<String, Integer> filterCraftByproducts(Map<String, Integer> produced, Map<String, Integer> consumed) {
        if (produced.size() <= 1) {
            return produced;
        }
        Map<String, Integer> filtered = new LinkedHashMap<>(produced);
        if (filtered.containsKey("bucket") && consumed.keySet().stream().anyMatch(k -> k.endsWith("_bucket"))) {
            filtered.remove("bucket");
        }
        if (filtered.containsKey("glass_bottle") && consumed.containsKey("honey_bottle")) {
            filtered.remove("glass_bottle");
        }
        return filtered.isEmpty() ? produced : filtered;
    }

    private void appendStep(DemoStep step, StationPos pos) {
        steps.add(step);
        stepObservedPositions.add(pos);
    }

    private String resolveOrAssignStationName(StationPos pos, String blockType) {
        boolean allowDoubleChestAdjacency = "chest".equals(blockType);
        if (pos != null) {
            // 1. Exact position already visited in this recording session.
            String existing = sessionStationNames.get(pos);
            if (existing != null) {
                return existing;
            }
            // Only match horizontally adjacent half if BOTH blocks are chests (double chest).
            if (allowDoubleChestAdjacency) {
                for (Map.Entry<StationPos, String> entry : sessionStationNames.entrySet()) {
                    if ("chest".equals(sessionStationBlockTypes.get(entry.getKey()))
                            && entry.getKey().isSameOrAdjacentHorizontal(pos)) {
                        return entry.getValue();
                    }
                }
            }
            // 2. Existing station binding registered at this position.
            if (referenceBindings != null) {
                Optional<DemoStationBindings.Binding> bound = referenceBindings.findByPos(pos, allowDoubleChestAdjacency);
                if (bound.isPresent()) {
                    sessionStationNames.put(pos, bound.get().displayName());
                    sessionStationBlockTypes.put(pos, blockType);
                    return bound.get().displayName();
                }
            }
        }
        // 3. Explicit hint passed to @teach start <station1> <station2> ...
        if (nextHintIndex < stationHints.size()) {
            String hinted = stationHints.get(nextHintIndex++);
            if (pos != null) {
                sessionStationNames.put(pos, hinted);
                sessionStationBlockTypes.put(pos, blockType);
            }
            return hinted;
        }
        // 4. Clean editable default derived from station block type.
        autoStationCounter++;
        String base = (blockType == null || blockType.isBlank()) ? "station" : blockType;
        String fallback = base + "_" + autoStationCounter;
        if (pos != null) {
            sessionStationNames.put(pos, fallback);
            sessionStationBlockTypes.put(pos, blockType);
        }
        return fallback;
    }

    private void clearInteractionState() {
        lastInteractPos = null;
        lastInteractBlockType = "";
        lastInteractMs = 0L;
    }

    private void clearOpenVisitState() {
        openKind = ScreenKind.NONE;
        openSyncId = -1;
        openPos = null;
        openBlockType = "";
        openTicks = 0;
        baselineLocked = false;
        containerBaseline = null;
        containerLastSnapshot = null;
        craftBaseline = null;
        craftLastSnapshot = null;
    }

    private static Map<String, Integer> containerCounts(ContainerSlotSnapshot snap) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (ContainerSlotSnapshot.SlotEntry s : snap.slots()) {
            if (s.container() && !s.isEmpty()) {
                map.merge(s.itemId(), s.count(), Integer::sum);
            }
        }
        return map;
    }

    private static Map<String, Integer> playerCounts(ContainerSlotSnapshot snap) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (ContainerSlotSnapshot.SlotEntry s : snap.slots()) {
            if (!s.container() && !s.isEmpty()) {
                map.merge(s.itemId(), s.count(), Integer::sum);
            }
        }
        return map;
    }

    private static String signed(int n) {
        return n > 0 ? "+" + n : Integer.toString(n);
    }
}

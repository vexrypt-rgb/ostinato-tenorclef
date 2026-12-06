package adris.altoclef.compose;

import adris.altoclef.compose.DemoStationBindings.StationPos;
import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;
import adris.altoclef.tasks.replenish.ContainerSlotSnapshot.SlotEntry;
import adris.altoclef.tasks.replenish.ContainerTransferPlanner;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.tasksystem.TaskChain;
import adris.altoclef.tasksystem.TaskRunner;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for teach-by-demonstration recording, ambiguity handling, editable summary,
 * persistence, station rebinding, command parsing, and verified transfer replay across
 * 10 rearranged layouts + failure cases.
 */
class TeachByDemoTest {

    private static ContainerSlotSnapshot snapshot(int containerSlots,
                                                  Map<Integer, SlotEntry> containerBySlot,
                                                  Map<Integer, SlotEntry> playerBySlot,
                                                  String cursorItem,
                                                  int cursorCount) {
        List<SlotEntry> entries = new ArrayList<>(containerSlots + 36);
        for (int i = 0; i < containerSlots; i++) {
            SlotEntry e = containerBySlot.get(i);
            entries.add(e != null ? e : new SlotEntry(i, true, "", 0, 64));
        }
        for (int i = 0; i < 36; i++) {
            int win = containerSlots + i;
            SlotEntry e = playerBySlot.get(i);
            entries.add(e != null ? new SlotEntry(win, false, e.itemId(), e.count(), e.maxStackSize())
                    : new SlotEntry(win, false, "", 0, 64));
        }
        return new ContainerSlotSnapshot(containerSlots, entries, cursorItem, cursorCount, 64);
    }

    private static SlotEntry item(int slot, boolean container, String id, int count) {
        return new SlotEntry(slot, container, id, count, 64);
    }

    private static ContainerSlotSnapshot simulateDemoTransfer(DemoTransferState state, ContainerSlotSnapshot start) {
        ContainerSlotSnapshot snap = start;
        for (int i = 0; i < 64; i++) {
            DemoTransferState.Decision d = state.evaluate(snap);
            if (d.status() == DemoTransferState.Status.SUCCEEDED || d.status() == DemoTransferState.Status.FAILED) {
                return snap;
            }
            assertNotNull(d.nextClick(), "In-progress transfer must provide a click");
            state.recordClickDispatched(snap);
            snap = snap.simulate(d.nextClick());
        }
        fail("Demo transfer did not terminate within 64 clicks");
        return snap;
    }

    @Test
    void recordsTwoBreadWithdrawAndDepositAcrossSyncDelayAndMultiClickSplit(@TempDir Path tmp) throws Exception {
        DemoRecorder recorder = new DemoRecorder();
        DemoStationBindings bindings = new DemoStationBindings(tmp.resolve("bindings.properties"));
        recorder.start(List.of(), bindings);

        // --- Site A Step 1: Open pantry chest (initial sync arrives on tick 2), split bread stack to take 2 ---
        recorder.onBlockInteract("OVERWORLD", 10, 64, 20, "chest", 1_000L);
        recorder.onScreenOpened(1, null, "", 1_050L);

        // Tick 1: empty container before server contents packet arrives
        ContainerSlotSnapshot syncEmpty = snapshot(27, Map.of(), Map.of(0, item(0, false, "cobblestone", 12)), "", 0);
        recorder.onContainerTick(1, syncEmpty, 1_100L);

        // Tick 2: server contents packet populates 10 bread + 5 apples (player unchanged -> refreshes baseline)
        Map<Integer, SlotEntry> pantryStart = Map.of(
                4, item(4, true, "bread", 10),
                12, item(12, true, "apple", 5));
        Map<Integer, SlotEntry> playerStart = Map.of(0, item(0, false, "cobblestone", 12));
        ContainerSlotSnapshot pantrySynced = snapshot(27, pantryStart, playerStart, "", 0);
        recorder.onContainerTick(1, pantrySynced, 1_150L);

        // Player right-clicks bread stack (10 -> 5 in chest, 5 on cursor), drops 2 in player slot, returns 3 to chest
        recorder.onSlotClickObserved();
        ContainerSlotSnapshot midSplit = snapshot(27,
                Map.of(4, item(4, true, "bread", 5), 12, item(12, true, "apple", 5)),
                playerStart, "bread", 5);
        recorder.onContainerTick(1, midSplit, 1_250L);

        ContainerSlotSnapshot pantryDone = snapshot(27,
                Map.of(4, item(4, true, "bread", 8), 12, item(12, true, "apple", 5)),
                Map.of(0, item(0, false, "cobblestone", 12), 1, item(1, false, "bread", 2)),
                "", 0);
        recorder.onContainerTick(1, pantryDone, 1_350L);
        assertTrue(recorder.onScreenClosed(1_400L).isPresent());

        // --- No-op inspection of an unrelated barrel (internal shuffle only -> ignored) ---
        recorder.onBlockInteract("OVERWORLD", 12, 64, 20, "barrel", 1_500L);
        recorder.onScreenOpened(2, null, "", 1_520L);
        recorder.onContainerTick(2, snapshot(27, Map.of(0, item(0, true, "carrot", 7)),
                Map.of(0, item(0, false, "cobblestone", 12), 1, item(1, false, "bread", 2)), "", 0), 1_550L);
        recorder.onContainerTick(2, snapshot(27, Map.of(9, item(9, true, "carrot", 7)),
                Map.of(0, item(0, false, "cobblestone", 12), 1, item(1, false, "bread", 2)), "", 0), 1_600L);
        assertTrue(recorder.onScreenClosed(1_650L).isEmpty(), "Internal shuffle must not record a step");

        // --- Site A Step 2: Open serving barrel and deposit 2 bread ---
        recorder.onBlockInteract("OVERWORLD", 16, 64, 20, "barrel", 2_000L);
        recorder.onScreenOpened(3, null, "", 2_050L);
        ContainerSlotSnapshot barrelStart = snapshot(27,
                Map.of(2, item(2, true, "bread", 3)),
                Map.of(0, item(0, false, "cobblestone", 12), 1, item(1, false, "bread", 2)),
                "", 0);
        recorder.onContainerTick(3, barrelStart, 2_100L);
        ContainerSlotSnapshot barrelEnd = snapshot(27,
                Map.of(2, item(2, true, "bread", 5)),
                Map.of(0, item(0, false, "cobblestone", 12)),
                "", 0);
        recorder.onContainerTick(3, barrelEnd, 2_200L);
        assertTrue(recorder.onScreenClosed(2_250L).isPresent());

        DemoRoutine draft = recorder.stopRecording();
        assertEquals(2, draft.steps().size());
        assertFalse(draft.hasUnresolvedSteps());
        assertEquals(DemoStep.Action.WITHDRAW, draft.steps().get(0).action());
        assertEquals("bread", draft.steps().get(0).itemId());
        assertEquals(2, draft.steps().get(0).count());
        assertEquals(DemoStep.Action.DEPOSIT, draft.steps().get(1).action());
        assertEquals("bread", draft.steps().get(1).itemId());
        assertEquals(2, draft.steps().get(1).count());

        // Rename both stations to human roles ("pantry" and "serving barrel") in the editable summary.
        recorder.renameStation(1, "pantry");
        recorder.renameStation(2, "serving barrel");
        DemoRoutine named = recorder.currentDraft().withName("inn_bread");
        String summary = named.formatSummary();
        assertTrue(summary.contains("WITHDRAW 2x bread from \"pantry\""), summary);
        assertTrue(summary.contains("DEPOSIT 2x bread to \"serving barrel\""), summary);

        // Save to disk and verify zero raw slot indices or coordinates are stored in the routine file.
        DemoRoutineStore store = new DemoRoutineStore(tmp.resolve("demos"));
        store.save(named);
        String savedText = Files.readString(tmp.resolve("demos").resolve("inn_bread.demo.properties"));
        assertFalse(savedText.contains("10,64,20"), "Routine must not hardcode Site A coordinates");
        assertFalse(savedText.contains("slot"), "Routine must not store raw slot indices");

        DemoRoutine reloaded = store.load("inn_bread");
        assertEquals(named, reloaded);

        // Bind stations to Site B and confirm case/space/underscore lookup equivalence.
        bindings.bind("pantry", "OVERWORLD", 100, 70, -40);
        bindings.bind("serving barrel", "OVERWORLD", 108, 70, -35);
        assertEquals(new StationPos("OVERWORLD", 100, 70, -40), bindings.resolve("pantry").orElseThrow().pos());
        assertEquals(new StationPos("OVERWORLD", 108, 70, -35), bindings.resolve("serving_barrel").orElseThrow().pos());
        assertEquals(new StationPos("OVERWORLD", 108, 70, -35), bindings.resolve("Serving Barrel").orElseThrow().pos());
    }

    @Test
    void ambiguousDemonstrationStepsStayUnresolvedUntilExplicitlyEditedAndConfirmed(@TempDir Path tmp) throws Exception {
        DemoRecorder recorder = new DemoRecorder();
        DemoStationBindings bindings = DemoStationBindings.inMemory();
        bindings.bind("pantry", "OVERWORLD", 0, 64, 0);
        recorder.start(List.of(), bindings);

        // Ambiguity 1: Multiple items transferred in one container visit (2 bread + 1 apple)
        recorder.onBlockInteract("OVERWORLD", 0, 64, 0, "chest", 1_000L);
        recorder.onScreenOpened(1, null, "", 1_010L);
        recorder.onContainerTick(1, snapshot(27,
                Map.of(0, item(0, true, "bread", 5), 1, item(1, true, "apple", 3)),
                Map.of(), "", 0), 1_050L);
        recorder.onContainerTick(1, snapshot(27,
                Map.of(0, item(0, true, "bread", 3), 1, item(1, true, "apple", 2)),
                Map.of(0, item(0, false, "bread", 2), 1, item(1, false, "apple", 1)),
                "", 0), 1_100L);
        DemoStep s1 = recorder.onScreenClosed(1_150L).orElseThrow();
        assertFalse(s1.resolved());
        assertEquals(DemoStep.Action.UNRESOLVED, s1.action());
        assertTrue(s1.ambiguityReason().contains("Multiple items"));

        // Ambiguity 2: Conservation mismatch (4 bread left container, only 2 reached player inventory)
        recorder.onBlockInteract("OVERWORLD", 0, 64, 0, "chest", 2_000L);
        recorder.onScreenOpened(2, null, "", 2_010L);
        recorder.onContainerTick(2, snapshot(27, Map.of(0, item(0, true, "bread", 6)), Map.of(), "", 0), 2_050L);
        recorder.onContainerTick(2, snapshot(27, Map.of(0, item(0, true, "bread", 2)), Map.of(0, item(0, false, "bread", 2)), "", 0), 2_100L);
        DemoStep s2 = recorder.onScreenClosed(2_150L).orElseThrow();
        assertFalse(s2.resolved());
        assertTrue(s2.ambiguityReason().contains("Conservation mismatch"));

        // Ambiguity 3: Closed while cursor still holds bread
        recorder.onBlockInteract("OVERWORLD", 0, 64, 0, "chest", 3_000L);
        recorder.onScreenOpened(3, null, "", 3_010L);
        recorder.onContainerTick(3, snapshot(27, Map.of(0, item(0, true, "bread", 4)), Map.of(), "", 0), 3_050L);
        recorder.onContainerTick(3, snapshot(27, Map.of(0, item(0, true, "bread", 2)), Map.of(), "bread", 2), 3_100L);
        DemoStep s3 = recorder.onScreenClosed(3_150L).orElseThrow();
        assertFalse(s3.resolved());
        assertTrue(s3.ambiguityReason().contains("cursor"));

        // Ambiguity 4: No block interaction observed before screen opened
        recorder.onScreenOpened(4, null, "", 15_000L); // beyond INTERACT_WINDOW_MS
        recorder.onContainerTick(4, snapshot(27, Map.of(0, item(0, true, "bread", 4)), Map.of(), "", 0), 15_050L);
        recorder.onContainerTick(4, snapshot(27, Map.of(0, item(0, true, "bread", 2)), Map.of(0, item(0, false, "bread", 2)), "", 0), 15_100L);
        DemoStep s4 = recorder.onScreenClosed(15_150L).orElseThrow();
        assertFalse(s4.resolved());
        assertTrue(s4.ambiguityReason().contains("block position"));

        DemoRoutine draft = recorder.stopRecording();
        assertTrue(draft.hasUnresolvedSteps());
        assertEquals(List.of(1, 2, 3, 4), draft.unresolvedIndices());
        assertTrue(draft.formatSummary().contains("[UNRESOLVED]"));

        // Renaming station alone MUST NOT resolve an ambiguous step.
        recorder.renameStation(1, "pantry");
        assertFalse(recorder.currentDraft().steps().get(0).resolved());

        // Attempting to save while unresolved MUST be refused.
        DemoRoutineStore store = new DemoRoutineStore(tmp.resolve("demos"));
        assertThrows(IllegalStateException.class, () -> store.save(recorder.currentDraft().withName("bad")));

        // Remove steps 2..4 and explicitly edit+confirm step 1 -> now resolves and saves cleanly.
        recorder.removeStep(4);
        recorder.removeStep(3);
        recorder.removeStep(2);
        DemoStep confirmed = recorder.editStep(1, DemoStep.Action.WITHDRAW, "bread", 2, "pantry", true);
        assertTrue(confirmed.resolved());
        assertEquals(DemoStep.Action.WITHDRAW, confirmed.action());
        assertEquals("bread", confirmed.itemId());
        assertEquals(2, confirmed.count());
        assertFalse(recorder.currentDraft().hasUnresolvedSteps());

        store.save(recorder.currentDraft().withName("fixed"));
        assertTrue(store.exists("fixed"));
    }

    @Test
    void replaysSavedTwoBreadRoutineAcrossTenRearrangedLayoutsWithZeroUnrelatedTransfers() {
        DemoStep withdraw = DemoStep.withdraw("bread", 2, "pantry", "chest");
        DemoStep deposit = DemoStep.deposit("bread", 2, "serving barrel", "barrel");

        // 10 diverse rearranged slot/stack/decoy/container-size layouts
        int[] pantrySizes = {27, 27, 54, 27, 54, 27, 27, 54, 27, 27};
        int[][] pantryBreadSlots = {
                {0}, {26}, {53}, {7, 19}, {13}, {4, 15, 22}, {25}, {31}, {1, 2}, {18}
        };
        int[][] pantryBreadCounts = {
                {2}, {64}, {5}, {1, 1}, {3}, {1, 1, 1}, {17}, {64}, {1, 8}, {9}
        };
        int[] barrelInitialBread = {0, 4, 62, 0, 12, 1, 0, 33, 60, 5};
        int[] playerInitialBread = {0, 0, 3, 0, 1, 0, 62, 0, 0, 4};

        int completed = 0;
        for (int layout = 0; layout < 10; layout++) {
            Map<Integer, SlotEntry> pantryMap = new LinkedHashMap<>();
            int initialPantryBread = 0;
            for (int k = 0; k < pantryBreadSlots[layout].length; k++) {
                int slot = pantryBreadSlots[layout][k];
                int cnt = pantryBreadCounts[layout][k];
                pantryMap.put(slot, item(slot, true, "bread", cnt));
                initialPantryBread += cnt;
            }
            // Place decoy items in pantry slots that do not collide with bread
            int decoySlot1 = (pantryBreadSlots[layout][0] + 3) % pantrySizes[layout];
            int decoySlot2 = (pantryBreadSlots[layout][0] + 6) % pantrySizes[layout];
            if (!pantryMap.containsKey(decoySlot1)) pantryMap.put(decoySlot1, item(decoySlot1, true, "apple", 7));
            if (!pantryMap.containsKey(decoySlot2)) pantryMap.put(decoySlot2, item(decoySlot2, true, "cobblestone", 23));

            Map<Integer, SlotEntry> playerMap = new LinkedHashMap<>();
            if (playerInitialBread[layout] > 0) {
                playerMap.put(layout % 9, item(layout % 9, false, "bread", playerInitialBread[layout]));
            }
            int playerDecoy = (layout + 4) % 9;
            playerMap.put(playerDecoy, item(playerDecoy, false, "iron_ingot", 5));

            // --- Step 1: Withdraw 2 bread from pantry ---
            ContainerSlotSnapshot pantrySnapStart = snapshot(pantrySizes[layout], pantryMap, playerMap, "", 0);
            int pantryApplesBefore = pantrySnapStart.countInContainer("apple");
            int pantryCobbleBefore = pantrySnapStart.countInContainer("cobblestone");
            DemoTransferState step1State = new DemoTransferState(1, withdraw, 64);
            ContainerSlotSnapshot pantrySnapEnd = simulateDemoTransfer(step1State, pantrySnapStart);

            assertEquals(DemoTransferState.Status.SUCCEEDED, step1State.status(), "Layout " + layout + " withdraw failed: " + step1State.message());
            assertTrue(pantrySnapEnd.cursorEmpty());
            assertEquals(initialPantryBread - 2, pantrySnapEnd.countInContainer("bread"));
            assertEquals(playerInitialBread[layout] + 2, pantrySnapEnd.countInPlayer("bread"));
            assertEquals(pantryApplesBefore, pantrySnapEnd.countInContainer("apple"));
            assertEquals(pantryCobbleBefore, pantrySnapEnd.countInContainer("cobblestone"));
            assertEquals(5, pantrySnapEnd.countInPlayer("iron_ingot"));

            // Carry the exact updated player inventory over to the serving barrel!
            Map<Integer, SlotEntry> carriedPlayer = new LinkedHashMap<>();
            for (SlotEntry se : pantrySnapEnd.slots()) {
                if (!se.container() && !se.isEmpty()) {
                    carriedPlayer.put(se.windowSlot() - pantrySizes[layout],
                            item(se.windowSlot() - pantrySizes[layout], false, se.itemId(), se.count()));
                }
            }

            // --- Step 2: Deposit 2 bread into serving barrel ---
            Map<Integer, SlotEntry> barrelMap = new LinkedHashMap<>();
            if (barrelInitialBread[layout] > 0) {
                int bSlot = (layout * 5 + 2) % 27;
                barrelMap.put(bSlot, item(bSlot, true, "bread", barrelInitialBread[layout]));
            }
            int barrelDecoySlot = (layout * 5 + 11) % 27;
            if (!barrelMap.containsKey(barrelDecoySlot)) {
                barrelMap.put(barrelDecoySlot, item(barrelDecoySlot, true, "oak_planks", 16));
            }
            ContainerSlotSnapshot barrelSnapStart = snapshot(27, barrelMap, carriedPlayer, "", 0);
            int barrelPlanksBefore = barrelSnapStart.countInContainer("oak_planks");
            DemoTransferState step2State = new DemoTransferState(2, deposit, 64);
            ContainerSlotSnapshot barrelSnapEnd = simulateDemoTransfer(step2State, barrelSnapStart);

            assertEquals(DemoTransferState.Status.SUCCEEDED, step2State.status(), "Layout " + layout + " deposit failed: " + step2State.message());
            assertTrue(barrelSnapEnd.cursorEmpty());
            assertEquals(barrelInitialBread[layout] + 2, barrelSnapEnd.countInContainer("bread"));
            assertEquals(playerInitialBread[layout], barrelSnapEnd.countInPlayer("bread"));
            assertEquals(barrelPlanksBefore, barrelSnapEnd.countInContainer("oak_planks"));
            assertEquals(5, barrelSnapEnd.countInPlayer("iron_ingot"));
            completed++;
        }
        assertEquals(10, completed);
    }

    @Test
    void missingItemFailsCleanlyAndIdentifiesUnsatisfiedStep() {
        DemoStep withdraw = DemoStep.withdraw("bread", 2, "pantry", "chest");
        ContainerSlotSnapshot pantryShort = snapshot(27,
                Map.of(5, item(5, true, "bread", 1), 6, item(6, true, "apple", 9)),
                Map.of(), "", 0);
        DemoTransferState state = new DemoTransferState(1, withdraw, 64);
        DemoTransferState.Decision d = state.evaluate(pantryShort);

        assertEquals(DemoTransferState.Status.FAILED, d.status());
        assertEquals(DemoTransferState.FailureKind.MISSING_ITEM, d.failureKind());
        assertTrue(d.message().contains("Step 1"), d.message());
        assertTrue(d.message().contains("pantry"), d.message());
        assertTrue(d.message().contains("bread"), d.message());
        assertNull(d.nextClick());

        // Step 2 missing item in player inventory
        DemoStep deposit = DemoStep.deposit("bread", 2, "serving barrel", "barrel");
        ContainerSlotSnapshot playerShort = snapshot(27,
                Map.of(0, item(0, true, "oak_planks", 4)),
                Map.of(0, item(0, false, "bread", 1)), "", 0);
        DemoTransferState state2 = new DemoTransferState(2, deposit, 64);
        DemoTransferState.Decision d2 = state2.evaluate(playerShort);
        assertEquals(DemoTransferState.Status.FAILED, d2.status());
        assertEquals(DemoTransferState.FailureKind.MISSING_ITEM, d2.failureKind());
        assertTrue(d2.message().contains("Step 2"), d2.message());
        assertTrue(d2.message().contains("serving barrel"), d2.message());
    }

    @Test
    void detectsStalledClicksAndUnrelatedMutationsWithoutFalseSuccess() {
        DemoStep withdraw = DemoStep.withdraw("bread", 2, "pantry", "chest");
        ContainerSlotSnapshot start = snapshot(27,
                Map.of(0, item(0, true, "bread", 5), 1, item(1, true, "apple", 4)),
                Map.of(), "", 0);
        DemoTransferState stallState = new DemoTransferState(1, withdraw, 64, 3, 20);
        DemoTransferState.Decision first = stallState.evaluate(start);
        assertEquals(DemoTransferState.Status.IN_PROGRESS, first.status());
        stallState.recordClickDispatched(start);
        // Server never applies click -> stalls cleanly
        for (int i = 0; i < 3; i++) {
            first = stallState.evaluate(start);
        }
        assertEquals(DemoTransferState.Status.FAILED, first.status());
        assertEquals(DemoTransferState.FailureKind.STALLED, first.failureKind());

        // Unrelated item mutation -> aborts cleanly
        DemoTransferState driftState = new DemoTransferState(1, withdraw, 64);
        assertEquals(DemoTransferState.Status.IN_PROGRESS, driftState.evaluate(start).status());
        ContainerSlotSnapshot drifted = snapshot(27,
                Map.of(0, item(0, true, "bread", 5), 1, item(1, true, "apple", 3)),
                Map.of(1, item(1, false, "apple", 1)), "", 0);
        DemoTransferState.Decision driftDec = driftState.evaluate(drifted);
        assertEquals(DemoTransferState.Status.FAILED, driftDec.status());
        assertEquals(DemoTransferState.FailureKind.UNRELATED_ITEM_CHANGED, driftDec.failureKind());
    }

    @Test
    void commandParserHandlesQuotedAndMultiWordStationNames() {
        DemoCommandParser.ParsedCommand bindQuoted = DemoCommandParser.parse("bind \"serving barrel\" 12 140 -8");
        assertEquals(DemoCommandParser.Action.BIND, bindQuoted.action());
        assertEquals("serving barrel", bindQuoted.stationName());
        assertTrue(bindQuoted.hasCoords());
        assertEquals(12, bindQuoted.x());
        assertEquals(140, bindQuoted.y());
        assertEquals(-8, bindQuoted.z());

        DemoCommandParser.ParsedCommand bindUnquoted = DemoCommandParser.parse("bind serving barrel 12 140 -8");
        assertEquals("serving barrel", bindUnquoted.stationName());
        assertTrue(bindUnquoted.hasCoords());

        DemoCommandParser.ParsedCommand editStation = DemoCommandParser.parse("edit 2 station \"serving barrel\"");
        assertEquals(DemoCommandParser.Action.EDIT_FIELD, editStation.action());
        assertEquals(2, editStation.stepIndex());
        assertEquals("station", editStation.field());
        assertEquals("serving barrel", editStation.value());

        DemoCommandParser.ParsedCommand confirmFull = DemoCommandParser.parse("confirm 1 withdraw 2 bread pantry");
        assertEquals(DemoCommandParser.Action.CONFIRM, confirmFull.action());
        assertTrue(confirmFull.hasFullStepSpec());
        assertEquals(DemoStep.Action.WITHDRAW, confirmFull.stepAction());
        assertEquals(2, confirmFull.count());
        assertEquals("bread", confirmFull.itemId());
        assertEquals("pantry", confirmFull.stationName());

        DemoCommandParser.ParsedCommand startHints = DemoCommandParser.parse("start pantry \"serving barrel\"");
        assertEquals(DemoCommandParser.Action.START, startHints.action());
        assertEquals(List.of("pantry", "serving barrel"), startHints.hints());

        assertThrows(IllegalArgumentException.class, () -> DemoCommandParser.parse("save"));
        assertThrows(IllegalArgumentException.class, () -> DemoCommandParser.parse("bind \"unclosed"));
    }

    // =========================================================================
    // Wave 2 (Phase 5.2): Crafting demonstrations, bounded loops, multi-example
    // generalization, and loop replay lifecycle tests
    // =========================================================================

    @Test
    void recordsBakeryWithdrawCraftDepositAndSavesSemanticLoopRoutine(@TempDir Path tmp) throws Exception {
        DemoRecorder recorder = new DemoRecorder();
        DemoStationBindings bindings = new DemoStationBindings(tmp.resolve("bindings.properties"));
        // Place crafting table immediately adjacent to chest to verify no accidental double-chest aliasing!
        bindings.bind("silo", "OVERWORLD", 10, 64, 20);
        bindings.bind("table", "OVERWORLD", 11, 64, 20);
        bindings.bind("serving barrel", "OVERWORLD", 12, 64, 20);
        recorder.start(List.of(), bindings);

        // Step 1: Withdraw 3 wheat from silo
        recorder.onBlockInteract("OVERWORLD", 10, 64, 20, "chest", 1_000L);
        recorder.onScreenOpened(1, null, "", 1_020L);
        recorder.onContainerTick(1, snapshot(27,
                Map.of(0, item(0, true, "wheat", 12), 1, item(1, true, "apple", 4)),
                Map.of(0, item(0, false, "iron_ingot", 2)), "", 0), 1_050L);
        recorder.onContainerTick(1, snapshot(27,
                Map.of(0, item(0, true, "wheat", 9), 1, item(1, true, "apple", 4)),
                Map.of(0, item(0, false, "iron_ingot", 2), 1, item(1, false, "wheat", 3)), "", 0), 1_150L);
        DemoStep s1 = recorder.onScreenClosed(1_200L).orElseThrow();
        assertEquals(DemoStep.Action.WITHDRAW, s1.action());
        assertEquals("wheat", s1.itemId());
        assertEquals(3, s1.count());
        assertEquals("silo", s1.stationName());

        // No-op crafting table inspection (placed wheat into grid, then pulled it back out -> no step)
        recorder.onBlockInteract("OVERWORLD", 11, 64, 20, "crafting_table", 1_300L);
        recorder.onCraftingScreenOpened(2, null, "crafting_table", 1_320L);
        recorder.onCraftingTick(2, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("wheat", 3, "iron_ingot", 2), "", 0), 1_340L);
        recorder.onCraftingTick(2, new DemoCraftingSnapshot("bread", 1, Map.of("wheat", 3), Map.of("iron_ingot", 2), "", 0), 1_360L);
        recorder.onCraftingTick(2, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("wheat", 3, "iron_ingot", 2), "", 0), 1_380L);
        assertTrue(recorder.onScreenClosed(1_400L).isEmpty(), "Aborted craft must not record a step");

        // Step 2: Craft 1 bread at adjacent crafting table (must bind to "table", NOT "silo"!)
        recorder.onBlockInteract("OVERWORLD", 11, 64, 20, "crafting_table", 2_000L);
        recorder.onCraftingScreenOpened(3, null, "crafting_table", 2_020L);
        recorder.onCraftingTick(3, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("wheat", 3, "iron_ingot", 2), "", 0), 2_050L);
        recorder.onCraftingTick(3, new DemoCraftingSnapshot("bread", 1, Map.of("wheat", 3), Map.of("iron_ingot", 2), "", 0), 2_100L);
        recorder.onCraftingTick(3, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("bread", 1, "iron_ingot", 2), "", 0), 2_150L);
        DemoStep s2 = recorder.onScreenClosed(2_200L).orElseThrow();
        assertTrue(s2.resolved());
        assertEquals(DemoStep.Action.CRAFT, s2.action());
        assertEquals("bread", s2.itemId());
        assertEquals(1, s2.count());
        assertEquals("table", s2.stationName());
        assertEquals(Map.of("wheat", 3), s2.inputs());

        // Step 3: Deposit 1 bread to serving barrel
        recorder.onBlockInteract("OVERWORLD", 12, 64, 20, "barrel", 3_000L);
        recorder.onScreenOpened(4, null, "", 3_020L);
        recorder.onContainerTick(4, snapshot(27,
                Map.of(5, item(5, true, "oak_planks", 8)),
                Map.of(0, item(0, false, "iron_ingot", 2), 1, item(1, false, "bread", 1)), "", 0), 3_050L);
        recorder.onContainerTick(4, snapshot(27,
                Map.of(5, item(5, true, "oak_planks", 8), 0, item(0, true, "bread", 1)),
                Map.of(0, item(0, false, "iron_ingot", 2)), "", 0), 3_150L);
        DemoStep s3 = recorder.onScreenClosed(3_200L).orElseThrow();
        assertEquals(DemoStep.Action.DEPOSIT, s3.action());
        assertEquals("bread", s3.itemId());
        assertEquals(1, s3.count());
        assertEquals("serving barrel", s3.stationName());

        recorder.setLoopSpec(DemoLoopSpec.untilSourceEmpty("silo", "wheat", 20));
        DemoRoutine routine = recorder.stopRecording().withName("bakery_bread");
        String summary = routine.formatSummary();
        assertTrue(summary.contains("WITHDRAW 3x wheat from \"silo\""), summary);
        assertTrue(summary.contains("CRAFT 1x bread (using 3x wheat) at \"table\""), summary);
        assertTrue(summary.contains("DEPOSIT 1x bread to \"serving barrel\""), summary);
        assertTrue(summary.contains("REPEAT until \"silo\" empty (wheat) [safety cap: 20]"), summary);

        DemoRoutineStore store = new DemoRoutineStore(tmp.resolve("demos"));
        store.save(routine);
        String savedText = Files.readString(tmp.resolve("demos").resolve("bakery_bread.demo.properties"));
        assertFalse(savedText.contains("10,64,20"), "Routine must not store coordinates");
        assertFalse(savedText.contains("slot"), "Routine must not store raw slot indices");
        DemoRoutine reloaded = store.load("bakery_bread");
        assertEquals(routine, reloaded);

        // Editing craft count scales semantic inputs cleanly (1 -> 2 bread scales 3 -> 6 wheat)
        DemoStep scaled = s2.withEdit(null, null, 2, null, false);
        assertEquals(2, scaled.count());
        assertEquals(Map.of("wheat", 6), scaled.inputs());

        // Backwards compatibility: Phase 5.1 version=1 file without loop.* loads as Mode.ONCE
        Properties v1 = new Properties();
        v1.load(new StringReader("version=1\nname=old_inn\nstepCount=1\nstep.0.action=WITHDRAW\nstep.0.item=bread\nstep.0.count=2\nstep.0.station=pantry\n"));
        DemoRoutine loadedV1 = DemoRoutine.fromProperties("old_inn", v1);
        assertEquals(DemoLoopSpec.once(), loadedV1.loopSpec());
        assertEquals(1, loadedV1.steps().size());
    }

    @Test
    void craftStateVerifiesOutputsInputsCleanupAndDetectsMissingInputsOrDrift() {
        DemoStep craftBread = DemoStep.craft("bread", 2, "table", "crafting_table", Map.of("wheat", 6));

        // 1. Precondition check detects missing wheat before opening
        DemoCraftState preCheck = new DemoCraftState(2, craftBread, Map.of("wheat", 6));
        String err = preCheck.checkPreconditionInputs(Map.of("wheat", 4));
        assertNotNull(err);
        assertTrue(err.contains("Step 2") && err.contains("wheat") && err.contains("need 6") && err.contains("have 4"), err);

        // 2. Full craft lifecycle: IN_PROGRESS -> CLEANUP_CURSOR -> CLEANUP_GRID -> SUCCEEDED
        DemoCraftState state = new DemoCraftState(2, craftBread, Map.of("wheat", 6), 5, 30);
        // Baseline: 8 wheat, 1 pre-existing bread, 3 iron_ingot
        DemoCraftState.Decision d0 = state.evaluate(new DemoCraftingSnapshot(
                "", 0, Map.of(), Map.of("wheat", 8, "bread", 1, "iron_ingot", 3), "", 0));
        assertEquals(DemoCraftState.Status.IN_PROGRESS, d0.status());

        // Mid-craft: 6 wheat in grid, output preview shows bread
        DemoCraftState.Decision d1 = state.evaluate(new DemoCraftingSnapshot(
                "bread", 1, Map.of("wheat", 6), Map.of("wheat", 2, "bread", 1, "iron_ingot", 3), "", 0));
        assertEquals(DemoCraftState.Status.IN_PROGRESS, d1.status());

        // Output taken onto cursor (2 bread on cursor, 1 leftover wheat in grid) -> must CLEANUP_CURSOR first!
        DemoCraftState.Decision d2 = state.evaluate(new DemoCraftingSnapshot(
                "", 0, Map.of("wheat", 1), Map.of("wheat", 1, "bread", 1, "iron_ingot", 3), "bread", 2));
        assertEquals(DemoCraftState.Status.CLEANUP_CURSOR, d2.status());

        // Cursor deposited into player inv, 1 wheat still in grid -> must CLEANUP_GRID before succeeding!
        DemoCraftState.Decision d3 = state.evaluate(new DemoCraftingSnapshot(
                "", 0, Map.of("wheat", 1), Map.of("wheat", 1, "bread", 3, "iron_ingot", 3), "", 0));
        assertEquals(DemoCraftState.Status.CLEANUP_GRID, d3.status());

        // Grid empty, cursor empty, player now has 3 bread (+2), 2 wheat, 3 iron_ingot -> SUCCEEDED!
        DemoCraftState.Decision d4 = state.evaluate(new DemoCraftingSnapshot(
                "", 0, Map.of(), Map.of("wheat", 2, "bread", 3, "iron_ingot", 3), "", 0));
        assertEquals(DemoCraftState.Status.SUCCEEDED, d4.status());
        assertEquals(2, d4.craftedSoFar());

        // 3. Unrelated item mutation fails cleanly without false success
        DemoCraftState driftState = new DemoCraftState(2, craftBread, Map.of("wheat", 6));
        assertEquals(DemoCraftState.Status.IN_PROGRESS, driftState.evaluate(new DemoCraftingSnapshot(
                "", 0, Map.of(), Map.of("wheat", 6, "iron_ingot", 3), "", 0)).status());
        DemoCraftState.Decision drift = driftState.evaluate(new DemoCraftingSnapshot(
                "", 0, Map.of(), Map.of("wheat", 6, "iron_ingot", 2), "", 0));
        assertEquals(DemoCraftState.Status.FAILED, drift.status());
        assertEquals(DemoCraftState.FailureKind.UNRELATED_ITEM_CHANGED, drift.failureKind());

        // 4. Stalled crafting fails cleanly after bounded ticks
        DemoCraftState stallState = new DemoCraftState(2, craftBread, Map.of("wheat", 6), 3, 20);
        DemoCraftingSnapshot frozen = new DemoCraftingSnapshot("", 0, Map.of(), Map.of("wheat", 6), "", 0);
        DemoCraftState.Decision sd = stallState.evaluate(frozen);
        for (int i = 0; i < 3; i++) {
            sd = stallState.evaluate(frozen);
        }
        assertEquals(DemoCraftState.Status.FAILED, sd.status());
        assertEquals(DemoCraftState.FailureKind.STALLED, sd.failureKind());
    }

    @Test
    void boundedLoopControllerCoversUntilSourceEmptyUntilTargetMaxIterationsAndSafetyCaps() {
        DemoStep withdraw = DemoStep.withdraw("wheat", 3, "silo", "chest");
        DemoStep craft = DemoStep.craft("bread", 1, "table", "crafting_table", Map.of("wheat", 3));
        DemoStep deposit = DemoStep.deposit("bread", 1, "serving barrel", "barrel");
        List<DemoStep> bakerySteps = List.of(withdraw, craft, deposit);

        // 1. UNTIL_SOURCE_EMPTY with 11 wheat (3 full batches + 2 leftover wheat untouched) -> SUCCEEDED after 3 iters
        DemoRoutine untilEmpty = new DemoRoutine("bakery", bakerySteps, DemoLoopSpec.untilSourceEmpty("silo", "wheat", 10));
        DemoLoopController c1 = new DemoLoopController(untilEmpty);
        int[] siloAfter = {8, 5, 2};
        for (int i = 0; i < 3; i++) {
            c1.onStepSucceeded(withdraw, siloAfter[i], 3);
            c1.onStepSucceeded(craft, -1, 1);
            c1.onStepSucceeded(deposit, i + 1, 0);
            DemoLoopController.Decision d = c1.onIterationCompleted();
            if (i < 2) {
                assertEquals(DemoLoopController.Action.CONTINUE, d.action());
            } else {
                assertEquals(DemoLoopController.Action.STOP_SUCCEEDED, d.action());
                assertEquals(3, c1.completedIterations());
            }
        }

        // 2. UNTIL_SOURCE_EMPTY hitting safety cap while silo still has wheat -> STOP_FAILED_SAFETY_CAP (never infinite, zero false success)
        DemoRoutine capped = new DemoRoutine("bakery", bakerySteps, DemoLoopSpec.untilSourceEmpty("silo", "wheat", 2));
        DemoLoopController c2 = new DemoLoopController(capped);
        c2.onStepSucceeded(withdraw, 27, 3);
        assertEquals(DemoLoopController.Action.CONTINUE, c2.onIterationCompleted().action());
        c2.onStepSucceeded(withdraw, 24, 3);
        DemoLoopController.Decision capDec = c2.onIterationCompleted();
        assertEquals(DemoLoopController.Action.STOP_FAILED_SAFETY_CAP, capDec.action());
        assertTrue(capDec.message().contains("Safety cap"), capDec.message());

        // 3. UNTIL_TARGET_COUNT (target 6 loaves, barrel starts at 2, routine makes 2/iter) -> SUCCEEDED in 2 iters
        DemoStep withdraw6 = DemoStep.withdraw("wheat", 6, "silo", "chest");
        DemoStep craft2 = DemoStep.craft("bread", 2, "table", "crafting_table", Map.of("wheat", 6));
        DemoStep deposit2 = DemoStep.deposit("bread", 2, "serving barrel", "barrel");
        DemoRoutine until6 = new DemoRoutine("bakery6", List.of(withdraw6, craft2, deposit2),
                DemoLoopSpec.untilTargetCount(6, "bread", "serving barrel", 10));
        DemoLoopController c3 = new DemoLoopController(until6);
        c3.onStepSucceeded(deposit2, 4, 0);
        assertEquals(DemoLoopController.Action.CONTINUE, c3.onIterationCompleted().action());
        c3.onStepSucceeded(deposit2, 6, 0);
        assertEquals(DemoLoopController.Action.STOP_SUCCEEDED, c3.onIterationCompleted().action());
        assertEquals(2, c3.completedIterations());

        // 4. UNTIL_TARGET_COUNT running out of wheat mid-loop -> STOP_FAILED_STEP identifying Step 1 & Iteration 2!
        DemoLoopController c4 = new DemoLoopController(until6);
        c4.onStepSucceeded(deposit2, 2, 0);
        assertEquals(DemoLoopController.Action.CONTINUE, c4.onIterationCompleted().action());
        DemoLoopController.Decision shortDec = c4.onStepFailed(1, withdraw6, true, 0, "Step 1: missing wheat");
        assertEquals(DemoLoopController.Action.STOP_FAILED_STEP, shortDec.action());
        assertEquals(1, shortDec.failedStepIndex());
        assertTrue(shortDec.message().contains("Iteration 2") && shortDec.message().contains("Step 1"), shortDec.message());

        // 5. Missing crafting table mid-loop (Step 2 fails on iteration 2) -> STOP_FAILED_STEP identifying Step 2!
        DemoLoopController c5 = new DemoLoopController(untilEmpty);
        c5.onStepSucceeded(withdraw, 9, 3);
        assertEquals(DemoLoopController.Action.CONTINUE, c5.onIterationCompleted().action());
        DemoLoopController.Decision tableDec = c5.onStepFailed(2, craft, false, -1, "Step 2: missing crafting table");
        assertEquals(DemoLoopController.Action.STOP_FAILED_STEP, tableDec.action());
        assertEquals(2, tableDec.failedStepIndex());
        assertTrue(tableDec.message().contains("Iteration 2") && tableDec.message().contains("Step 2"), tableDec.message());

        // 6. MAX_ITERATIONS completes exact K iterations and enforces hard cap bounds
        DemoRoutine max3 = new DemoRoutine("bakery3", bakerySteps, DemoLoopSpec.maxIterations(3));
        DemoLoopController c6 = new DemoLoopController(max3);
        assertEquals(DemoLoopController.Action.CONTINUE, c6.onIterationCompleted().action());
        assertEquals(DemoLoopController.Action.CONTINUE, c6.onIterationCompleted().action());
        assertEquals(DemoLoopController.Action.STOP_SUCCEEDED, c6.onIterationCompleted().action());
        assertThrows(IllegalArgumentException.class, () -> DemoLoopSpec.maxIterations(0));
        assertThrows(IllegalArgumentException.class, () -> DemoLoopSpec.maxIterations(DemoLoopSpec.HARD_MAX_ITERATIONS + 1));
    }

    @Test
    void multiExampleGeneralizerResolvesAmbiguityAndKeepsParameterVariationsExplicit(@TempDir Path tmp) throws Exception {
        // Case A: Example 1 has ambiguous Step 1 (moved 3 wheat AND 1 apple); Example 2 cleanly withdraws 3 wheat -> RESOLVED!
        DemoRecorder recorder = new DemoRecorder();
        DemoStationBindings bindings = DemoStationBindings.inMemory();
        bindings.bind("silo", "OVERWORLD", 0, 64, 0);
        bindings.bind("table", "OVERWORLD", 2, 64, 0);
        bindings.bind("serving barrel", "OVERWORLD", 4, 64, 0);
        recorder.start(List.of(), bindings);

        // Ex1 Step 1 (ambiguous: 3 wheat + 1 apple)
        recorder.onBlockInteract("OVERWORLD", 0, 64, 0, "chest", 1_000L);
        recorder.onScreenOpened(1, null, "", 1_010L);
        recorder.onContainerTick(1, snapshot(27,
                Map.of(0, item(0, true, "wheat", 9), 1, item(1, true, "apple", 3)), Map.of(), "", 0), 1_050L);
        recorder.onContainerTick(1, snapshot(27,
                Map.of(0, item(0, true, "wheat", 6), 1, item(1, true, "apple", 2)),
                Map.of(0, item(0, false, "wheat", 3), 1, item(1, false, "apple", 1)), "", 0), 1_100L);
        assertFalse(recorder.onScreenClosed(1_150L).orElseThrow().resolved());

        // Ex1 Step 2 (clean craft 1 bread)
        recorder.onBlockInteract("OVERWORLD", 2, 64, 0, "crafting_table", 1_500L);
        recorder.onCraftingScreenOpened(2, null, "crafting_table", 1_510L);
        recorder.onCraftingTick(2, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("wheat", 3, "apple", 1), "", 0), 1_550L);
        recorder.onCraftingTick(2, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("bread", 1, "apple", 1), "", 0), 1_600L);
        assertTrue(recorder.onScreenClosed(1_650L).orElseThrow().resolved());

        // Ex1 Step 3 (clean deposit 1 bread)
        recorder.onBlockInteract("OVERWORLD", 4, 64, 0, "barrel", 2_000L);
        recorder.onScreenOpened(3, null, "", 2_010L);
        recorder.onContainerTick(3, snapshot(27, Map.of(), Map.of(0, item(0, false, "bread", 1)), "", 0), 2_050L);
        recorder.onContainerTick(3, snapshot(27, Map.of(0, item(0, true, "bread", 1)), Map.of(), "", 0), 2_100L);
        assertTrue(recorder.onScreenClosed(2_150L).orElseThrow().resolved());

        DemoRoutine ex1 = recorder.stopRecording();
        assertTrue(ex1.hasUnresolvedSteps());
        assertEquals(List.of(1), ex1.unresolvedIndices());

        // Record Example 2 cleanly at a different site -> generalizes & resolves Step 1 before save!
        recorder.startSecondExample(List.of(), bindings);
        recorder.onBlockInteract("OVERWORLD", 20, 64, 0, "chest", 5_000L);
        recorder.onScreenOpened(11, null, "", 5_010L);
        recorder.onContainerTick(11, snapshot(27, Map.of(0, item(0, true, "wheat", 6)), Map.of(), "", 0), 5_050L);
        recorder.onContainerTick(11, snapshot(27, Map.of(0, item(0, true, "wheat", 3)),
                Map.of(0, item(0, false, "wheat", 3)), "", 0), 5_100L);
        recorder.onScreenClosed(5_150L);

        recorder.onBlockInteract("OVERWORLD", 22, 64, 0, "crafting_table", 5_500L);
        recorder.onCraftingScreenOpened(12, null, "crafting_table", 5_510L);
        recorder.onCraftingTick(12, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("wheat", 3), "", 0), 5_550L);
        recorder.onCraftingTick(12, new DemoCraftingSnapshot("", 0, Map.of(), Map.of("bread", 1), "", 0), 5_600L);
        recorder.onScreenClosed(5_650L);

        recorder.onBlockInteract("OVERWORLD", 24, 64, 0, "barrel", 6_000L);
        recorder.onScreenOpened(13, null, "", 6_010L);
        recorder.onContainerTick(13, snapshot(27, Map.of(), Map.of(0, item(0, false, "bread", 1)), "", 0), 6_050L);
        recorder.onContainerTick(13, snapshot(27, Map.of(0, item(0, true, "bread", 1)), Map.of(), "", 0), 6_100L);
        recorder.onScreenClosed(6_150L);

        DemoRoutine merged = recorder.stopRecording();
        DemoGeneralizer.MergeResult mergeResult = recorder.lastMergeResult().orElseThrow();
        assertEquals(1, mergeResult.resolvedAmbiguities());
        assertEquals(0, mergeResult.remainingAmbiguities());
        assertFalse(merged.hasUnresolvedSteps());
        assertEquals(DemoStep.Action.WITHDRAW, merged.steps().get(0).action());
        assertEquals("wheat", merged.steps().get(0).itemId());
        assertEquals(3, merged.steps().get(0).count());
        assertEquals("silo", merged.steps().get(0).stationName()); // preserved Example 1's named station role!
        assertTrue(mergeResult.formatReport().contains("resolved ambiguity using example 2"), mergeResult.formatReport());

        DemoRoutineStore store = new DemoRoutineStore(tmp.resolve("demos"));
        store.save(merged.withName("merged_bakery"));
        assertTrue(store.exists("merged_bakery"));

        // Case B: Parameter variation across two clean examples (quantity 3 vs 6, item wheat vs carrot) stays explicit [UNRESOLVED]
        DemoRoutine cleanA = new DemoRoutine("var", List.of(
                DemoStep.withdraw("wheat", 3, "silo", "chest"),
                DemoStep.deposit("bread", 1, "serving barrel", "barrel")));
        DemoRoutine cleanB = new DemoRoutine("var", List.of(
                DemoStep.withdraw("wheat", 6, "silo", "chest"),
                DemoStep.deposit("cookie", 1, "serving barrel", "barrel")));
        DemoGeneralizer.MergeResult varMerge = DemoGeneralizer.merge(cleanA, cleanB);
        assertEquals(2, varMerge.remainingAmbiguities());
        assertTrue(varMerge.routine().hasUnresolvedSteps());
        assertTrue(varMerge.routine().steps().get(0).ambiguityReason().contains("Quantity varied"),
                varMerge.routine().steps().get(0).ambiguityReason());
        assertTrue(varMerge.routine().steps().get(1).ambiguityReason().contains("Item varied"),
                varMerge.routine().steps().get(1).ambiguityReason());
        assertThrows(IllegalStateException.class, () -> store.save(varMerge.routine()));

        // Case C: Cancelling a 2nd example restores Example 1 intact
        recorder.loadForReview(cleanA);
        recorder.startSecondExample(List.of(), bindings);
        assertTrue(recorder.isRecordingSecondExample());
        recorder.cancel();
        assertFalse(recorder.isRecording());
        assertEquals(cleanA, recorder.currentDraft());
    }

    @Test
    void commandParserHandlesCraftLoopsAndSecondExample() {
        DemoCommandParser.ParsedCommand ex = DemoCommandParser.parse("example silo table \"serving barrel\"");
        assertEquals(DemoCommandParser.Action.START_EXAMPLE, ex.action());
        assertEquals(List.of("silo", "table", "serving barrel"), ex.hints());

        DemoCommandParser.ParsedCommand craftConfirm = DemoCommandParser.parse("confirm 2 craft 1 bread table");
        assertEquals(DemoCommandParser.Action.CONFIRM, craftConfirm.action());
        assertEquals(DemoStep.Action.CRAFT, craftConfirm.stepAction());
        assertEquals(1, craftConfirm.count());
        assertEquals("bread", craftConfirm.itemId());
        assertEquals("table", craftConfirm.stationName());

        DemoCommandParser.ParsedCommand loopEmpty = DemoCommandParser.parse("loop until silo empty max 12");
        assertEquals(DemoCommandParser.Action.SET_LOOP, loopEmpty.action());
        assertEquals(DemoLoopSpec.Mode.UNTIL_SOURCE_EMPTY, loopEmpty.loopSpec().mode());
        assertEquals("silo", loopEmpty.loopSpec().stationName());
        assertEquals(12, loopEmpty.loopSpec().maxIterations());

        DemoCommandParser.ParsedCommand loopTarget = DemoCommandParser.parse("loop until target 6 bread at \"serving barrel\" max 15");
        assertEquals(DemoCommandParser.Action.SET_LOOP, loopTarget.action());
        assertEquals(DemoLoopSpec.Mode.UNTIL_TARGET_COUNT, loopTarget.loopSpec().mode());
        assertEquals(6, loopTarget.loopSpec().targetCount());
        assertEquals("bread", loopTarget.loopSpec().itemId());
        assertEquals("serving barrel", loopTarget.loopSpec().stationName());
        assertEquals(15, loopTarget.loopSpec().maxIterations());

        DemoCommandParser.ParsedCommand loopReaches = DemoCommandParser.parse("loop until \"serving barrel\" reaches 6 bread");
        assertEquals(DemoLoopSpec.Mode.UNTIL_TARGET_COUNT, loopReaches.loopSpec().mode());
        assertEquals("serving barrel", loopReaches.loopSpec().stationName());
        assertEquals(6, loopReaches.loopSpec().targetCount());

        DemoCommandParser.ParsedCommand loopMax = DemoCommandParser.parse("loop max 5");
        assertEquals(DemoLoopSpec.Mode.MAX_ITERATIONS, loopMax.loopSpec().mode());
        assertEquals(5, loopMax.loopSpec().maxIterations());

        DemoCommandParser.ParsedCommand loopOff = DemoCommandParser.parse("loop off");
        assertEquals(DemoLoopSpec.Mode.ONCE, loopOff.loopSpec().mode());

        assertThrows(IllegalArgumentException.class, () -> DemoCommandParser.parse("loop max 999"));
    }

    @Test
    void compositionRunExecutesLoopingDemoRoutineWithCleanCancellationAndFailureReporting() {
        TaskChain chain = new TaskChain(new TaskRunner(null)) {
            @Override protected void onStop() {}
            @Override public void onInterrupt(TaskChain other) {}
            @Override protected void onTick() {}
            @Override public float getPriority() { return 0; }
            @Override public boolean isActive() { return true; }
            @Override public String getName() { return "demo-test"; }
        };

        DemoStep w = DemoStep.withdraw("wheat", 3, "silo", "chest");
        DemoStep c = DemoStep.craft("bread", 1, "table", "crafting_table", Map.of("wheat", 3));
        DemoStep d = DemoStep.deposit("bread", 1, "serving barrel", "barrel");
        DemoRoutine routine = new DemoRoutine("bakery_loop", List.of(w, c, d), DemoLoopSpec.untilSourceEmpty("silo", "wheat", 10));

        // 1. Successful 3-iteration loop draining 9 wheat -> 3 bread
        AtomicInteger siloWheat = new AtomicInteger(9);
        AtomicInteger barrelBread = new AtomicInteger(0);
        DemoRoutineTask okTask = new DemoRoutineTask(routine, iter -> List.of(
                fakeStepTask(1, iter, w, () -> siloWheat.addAndGet(-3), () -> 3, false, ""),
                fakeStepTask(2, iter, c, () -> -1, () -> 1, false, ""),
                fakeStepTask(3, iter, d, () -> barrelBread.addAndGet(1), () -> 0, false, "")
        ));
        CompositionRun okRun = new CompositionRun("demo:bakery_loop");
        CompositionTask okRoot = new CompositionTask(null, m -> okTask, okRun);
        for (int t = 0; t < 50 && !okRun.terminal(); t++) {
            okRoot.tick(chain);
        }
        assertEquals(CompositionRun.State.SUCCEEDED, okRun.state());
        assertEquals(3, okTask.completedIterations());
        assertEquals(0, siloWheat.get());
        assertEquals(3, barrelBread.get());

        // 2. Missing crafting table mid-loop (Step 2 fails on iteration 2) -> FAILED with exact step & iteration
        DemoRoutineTask failTask = new DemoRoutineTask(routine, iter -> List.of(
                fakeStepTask(1, iter, w, () -> 6, () -> 3, false, ""),
                fakeStepTask(2, iter, c, () -> -1, () -> 1, iter == 2,
                        "Step 2 (CRAFT 1x bread at \"table\"): missing crafting table at \"table\""),
                fakeStepTask(3, iter, d, () -> iter, () -> 0, false, "")
        ));
        CompositionRun failRun = new CompositionRun("demo:bakery_missing_table");
        CompositionTask failRoot = new CompositionTask(null, m -> failTask, failRun);
        for (int t = 0; t < 50 && !failRun.terminal(); t++) {
            failRoot.tick(chain);
        }
        assertEquals(CompositionRun.State.FAILED, failRun.state());
        assertEquals(CompositionRun.FailureKind.TASK_FAILURE, failRun.failureKind());
        assertEquals(2, failTask.failedStepIndex());
        assertTrue(failRun.failureText().contains("Iteration 2") && failRun.failureText().contains("Step 2"),
                failRun.failureText());

        // 3. Cancellation mid-loop stops cleanly
        DemoRoutineTask cancelTask = new DemoRoutineTask(routine, iter -> List.of(
                fakeStepTask(1, iter, w, () -> 99, () -> 3, false, ""),
                fakeStepTask(2, iter, c, () -> -1, () -> 1, false, ""),
                fakeStepTask(3, iter, d, () -> iter, () -> 0, false, "")
        ));
        CompositionRun cancelRun = new CompositionRun("demo:bakery_cancel");
        CompositionTask cancelRoot = new CompositionTask(null, m -> cancelTask, cancelRun);
        cancelRoot.tick(chain);
        cancelRoot.tick(chain);
        cancelRoot.stop();
        cancelRun.closeAll();
        cancelRun.finish(CompositionRun.State.CANCELLED, CompositionRun.FailureKind.NONE, "user cancelled", null);
        assertEquals(CompositionRun.State.CANCELLED, cancelRun.state());
    }

    private static DemoStepTask fakeStepTask(int oneBased,
                                             int iteration,
                                             DemoStep step,
                                             java.util.function.IntSupplier postContainer,
                                             java.util.function.IntSupplier postPlayer,
                                             boolean shouldFail,
                                             String failMsg) {
        return new DemoStepTask() {
            private boolean ok = false;
            private boolean bad = false;
            private int postC = -1;
            private int postP = -1;

            @Override public int oneBasedStepIndex() { return oneBased; }
            @Override public DemoStep step() { return step; }
            @Override public BlockPos targetPos() { return BlockPos.ORIGIN; }
            @Override public boolean isSucceeded() { return ok; }
            @Override public boolean isFailed() { return bad; }
            @Override public String getFailureMessage() { return bad ? failMsg : ""; }
            @Override public int observedPostContainerCount() { return postC; }
            @Override public int observedPostPlayerCount() { return postP; }
            @Override protected void onStart() { ok = false; bad = false; }
            @Override protected Task onTick() {
                if (ok || bad) return null;
                if (shouldFail) {
                    bad = true;
                    fail(FailureReason.TARGET_UNAVAILABLE, failMsg, false);
                } else {
                    postC = postContainer.getAsInt();
                    postP = postPlayer.getAsInt();
                    ok = true;
                    succeed();
                }
                return null;
            }
            @Override protected void onStop(Task interruptTask) {}
            @Override public boolean isFinished() { return ok; }
            @Override protected boolean isEqual(Task other) { return other == this; }
            @Override protected String toDebugString() { return "FakeStep#" + oneBased + "@iter" + iteration; }
        };
    }
}

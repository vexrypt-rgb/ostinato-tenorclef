package adris.altoclef.tasks.road;

import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;
import adris.altoclef.tasks.replenish.ContainerSlotSnapshot.SlotEntry;
import adris.altoclef.tasks.replenish.ContainerTransferPlanner;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure unit tests for TenorClef's {@link RoadSupplyPlanner} multi-material chest restocking,
 * split-stack vanilla click simulation, argument parsing, and exact shortfall reporting.
 */
public class RoadSupplyPlannerTest {

    @Test
    public void extractsSupplyFlagWhilePreservingMultiWaypointArgs() {
        RoadSupplyPlanner.ParsedRoadArgs parsed = RoadSupplyPlanner.extractSupplyArg(
                "hall hilltop village protect=farm@10,-4:20,4 budget=48 supply=depot");
        assertTrue(parsed.hasSupplyChest());
        assertEquals("depot", parsed.supplyChestRef());
        assertEquals("hall hilltop village protect=farm@10,-4:20,4 budget=48", parsed.roadSpecArgs());

        RoadSupplyPlanner.ParsedRoadArgs noSupply = RoadSupplyPlanner.extractSupplyArg("hall village budget=48");
        assertFalse(noSupply.hasSupplyChest());
        assertEquals("hall village budget=48", noSupply.roadSpecArgs());
    }

    @Test
    public void withdrawsMultipleRoadMaterialsAcrossSplitStacksWithEmptyCursor() {
        List<SlotEntry> slots = new ArrayList<>();
        // 27 chest slots: cobblestone (64), cobblestone_stairs (10 + 16), cobblestone_slab (12)
        slots.add(new SlotEntry(0, true, "cobblestone", 64, 64));
        slots.add(new SlotEntry(1, true, "cobblestone_stairs", 10, 64));
        slots.add(new SlotEntry(2, true, "cobblestone_stairs", 16, 64));
        slots.add(new SlotEntry(3, true, "cobblestone_slab", 12, 64));
        for (int i = 4; i < 27; i++) {
            slots.add(new SlotEntry(i, true, "", 0, 64));
        }
        // 36 player inventory slots: starts with partial stock (4 cobblestone, 2 stairs, 0 slabs)
        slots.add(new SlotEntry(27, false, "cobblestone", 4, 64));
        slots.add(new SlotEntry(28, false, "cobblestone_stairs", 2, 64));
        for (int i = 29; i < 63; i++) {
            slots.add(new SlotEntry(i, false, "", 0, 64));
        }

        ContainerSlotSnapshot snap = new ContainerSlotSnapshot(27, slots, "", 0, 64);

        // Remaining BOM needs: 14 cobblestone (missing 10), 16 stairs (missing 14), 6 slabs (missing 6)
        Map<String, Integer> remainingBom = Map.of(
                "cobblestone", 14,
                "cobblestone_stairs", 16,
                "cobblestone_slab", 6
        );
        RoadSupplyPlanner.ShortfallReport preAudit = RoadSupplyPlanner.auditShortfall(
                "depot", snap, remainingBom, Map.of("cobblestone", 4));
        assertFalse(preAudit.hasShortfall(), "Stocked supply chest must not report shortfall");

        Map<String, Integer> visitTarget = new LinkedHashMap<>();
        visitTarget.put("cobblestone", 10);
        visitTarget.put("cobblestone_stairs", 14);
        visitTarget.put("cobblestone_slab", 6);
        Map<String, Integer> initialPlayer = Map.of(
                "cobblestone", 4,
                "cobblestone_stairs", 2,
                "cobblestone_slab", 0
        );

        int clicks = 0;
        while (clicks < 60) {
            Map<String, Integer> rem = RoadSupplyPlanner.computeRemainingToWithdraw(snap, visitTarget, initialPlayer);
            ContainerTransferPlanner.ClickAction act = RoadSupplyPlanner.planNextRestockClick(snap, rem);
            if (act == null) break;
            snap = snap.simulate(act);
            clicks++;
        }

        assertTrue(snap.cursorEmpty(), "Cursor must end empty after restock");
        assertEquals(14, snap.countInPlayer("cobblestone"), "Player must hold exact 14 cobblestone");
        assertEquals(16, snap.countInPlayer("cobblestone_stairs"), "Player must hold exact 16 stairs");
        assertEquals(6, snap.countInPlayer("cobblestone_slab"), "Player must hold exact 6 slabs");
        assertEquals(54, snap.countInContainer("cobblestone"), "Supply chest retains exact surplus cobblestone");
        assertEquals(12, snap.countInContainer("cobblestone_stairs"), "Supply chest retains exact surplus stairs");
        assertEquals(6, snap.countInContainer("cobblestone_slab"), "Supply chest retains exact surplus slabs");
    }

    @Test
    public void reportsExactMaterialShortfallWhenSupplyChestUnderstocked() {
        List<SlotEntry> slots = new ArrayList<>();
        slots.add(new SlotEntry(0, true, "cobblestone", 20, 64));
        slots.add(new SlotEntry(1, true, "cobblestone_stairs", 4, 64));
        for (int i = 2; i < 27; i++) {
            slots.add(new SlotEntry(i, true, "", 0, 64));
        }
        slots.add(new SlotEntry(27, false, "cobblestone", 4, 64));
        slots.add(new SlotEntry(28, false, "cobblestone_stairs", 2, 64));
        for (int i = 29; i < 63; i++) {
            slots.add(new SlotEntry(i, false, "", 0, 64));
        }
        ContainerSlotSnapshot snap = new ContainerSlotSnapshot(27, slots, "", 0, 64);

        Map<String, Integer> remainingBom = new LinkedHashMap<>();
        remainingBom.put("cobblestone", 12);
        remainingBom.put("cobblestone_stairs", 16); // only 2 inv + 4 chest = 6 -> short 10!

        RoadSupplyPlanner.ShortfallReport report = RoadSupplyPlanner.auditShortfall(
                "depot", snap, remainingBom, Map.of("cobblestone_stairs", 4));
        assertTrue(report.hasShortfall());
        assertEquals(10, report.shortByItem().get("cobblestone_stairs"));
        assertFalse(report.shortByItem().containsKey("cobblestone"));
        assertTrue(report.summary().contains("cobblestone_stairs"));
        assertTrue(report.summary().contains("short 10"));
    }
}

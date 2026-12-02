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

package baritone.swarm.rts;

import baritone.swarm.rts.ContainerWithdrawPlanner.ClickAction;
import baritone.swarm.rts.ContainerWithdrawPlanner.ClickKind;
import baritone.swarm.rts.ContainerWithdrawPlanner.SlotView;
import baritone.swarm.rts.ContainerWithdrawPlanner.Snapshot;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Ostinato: pure unit + vanilla-click-simulation tests for {@link RegionSupplyPlan} and {@link ContainerWithdrawPlanner}.
 */
public class RegionSupplyAndWithdrawTest {

    /** Simulates a 27-slot single chest (slots 0..26) + 36-slot player inventory (slots 27..62) with vanilla click rules. */
    private static final class SimChest {
        final String[] item = new String[63];
        final int[] count = new int[63];
        final int[] maxStack = new int[63];
        String cursorItem = "";
        int cursorCount = 0;
        int cursorMax = 64;

        SimChest() {
            for (int i = 0; i < 63; i++) {
                item[i] = "";
                count[i] = 0;
                maxStack[i] = 64;
            }
        }

        void setSlot(int slot, String id, int n) {
            item[slot] = n > 0 ? id : "";
            count[slot] = Math.max(0, n);
            maxStack[slot] = 64;
        }

        Snapshot snapshot() {
            List<SlotView> views = new ArrayList<>(63);
            for (int i = 0; i < 63; i++) {
                views.add(new SlotView(i, i < 27, item[i], count[i], maxStack[i]));
            }
            return new Snapshot(views, cursorItem, cursorCount, cursorMax);
        }

        void apply(ClickAction act) {
            int s = act.windowSlot();
            if (act.kind() == ClickKind.QUICK_MOVE) {
                if (count[s] <= 0) return;
                boolean toPlayer = s < 27;
                int start = toPlayer ? 27 : 0;
                int end = toPlayer ? 63 : 27;
                String id = item[s];
                int rem = count[s];
                // Fill partial stacks first
                for (int i = start; i < end && rem > 0; i++) {
                    if (id.equals(item[i]) && count[i] < maxStack[i]) {
                        int move = Math.min(rem, maxStack[i] - count[i]);
                        count[i] += move;
                        rem -= move;
                    }
                }
                // Then empty slots
                for (int i = start; i < end && rem > 0; i++) {
                    if (count[i] == 0) {
                        int move = Math.min(rem, 64);
                        item[i] = id;
                        count[i] = move;
                        maxStack[i] = 64;
                        rem -= move;
                    }
                }
                count[s] = rem;
                if (rem == 0) item[s] = "";
                return;
            }
            // PICKUP
            if (act.button() == 0) { // left click
                if (cursorCount == 0) {
                    if (count[s] > 0) {
                        cursorItem = item[s];
                        cursorCount = count[s];
                        cursorMax = maxStack[s];
                        item[s] = "";
                        count[s] = 0;
                    }
                } else if (count[s] == 0) {
                    item[s] = cursorItem;
                    count[s] = cursorCount;
                    maxStack[s] = cursorMax;
                    cursorItem = "";
                    cursorCount = 0;
                } else if (item[s].equals(cursorItem)) {
                    int space = maxStack[s] - count[s];
                    int move = Math.min(space, cursorCount);
                    count[s] += move;
                    cursorCount -= move;
                    if (cursorCount == 0) cursorItem = "";
                } else {
                    String ti = item[s];
                    int tc = count[s];
                    int tm = maxStack[s];
                    item[s] = cursorItem;
                    count[s] = cursorCount;
                    maxStack[s] = cursorMax;
                    cursorItem = ti;
                    cursorCount = tc;
                    cursorMax = tm;
                }
            } else if (act.button() == 1) { // right click
                if (cursorCount == 0) {
                    if (count[s] > 0) {
                        int take = (count[s] + 1) / 2;
                        cursorItem = item[s];
                        cursorCount = take;
                        cursorMax = maxStack[s];
                        count[s] -= take;
                        if (count[s] == 0) item[s] = "";
                    }
                } else if (count[s] == 0) {
                    item[s] = cursorItem;
                    count[s] = 1;
                    maxStack[s] = cursorMax;
                    cursorCount--;
                    if (cursorCount == 0) cursorItem = "";
                } else if (item[s].equals(cursorItem) && count[s] < maxStack[s]) {
                    count[s]++;
                    cursorCount--;
                    if (cursorCount == 0) cursorItem = "";
                }
            }
        }
    }

    private int runWithdraw(SimChest sim, Map<String, Integer> bom) {
        int clicks = 0;
        while (clicks < 100) {
            Snapshot snap = sim.snapshot();
            Map<String, Integer> missing = RegionSupplyPlan.missingFromInventory(bom, snap.playerCounts());
            if (missing.isEmpty() && snap.cursorEmpty()) {
                return clicks;
            }
            ClickAction act = ContainerWithdrawPlanner.planNextMultiWithdraw(snap, missing);
            assertNotNull("planner returned null before completing withdrawal: missing=" + missing, act);
            sim.apply(act);
            clicks++;
        }
        fail("withdrawal did not finish within 100 clicks");
        return clicks;
    }

    @Test
    public void withdrawsExactSixFromFullStackLeaving58InChest() {
        SimChest sim = new SimChest();
        sim.setSlot(0, "stone_bricks", 64);
        Map<String, Integer> bom = Map.of("stone_bricks", 6);

        Snapshot before = sim.snapshot();
        assertTrue(RegionSupplyPlan.supplyShortfall(bom, before.playerCounts(), before.containerCounts()).isEmpty());

        int clicks = runWithdraw(sim, bom);
        assertTrue("should withdraw 6 from 64 efficiently (was " + clicks + " clicks)", clicks <= 10);
        Snapshot after = sim.snapshot();
        assertTrue(after.cursorEmpty());
        assertEquals(6, after.countInPlayer("stone_bricks"));
        assertEquals(58, after.countInContainer("stone_bricks"));
    }

    @Test
    public void withdrawsExactMultiMaterialBomFromSplitStacks() {
        SimChest sim = new SimChest();
        sim.setSlot(0, "stone_bricks", 4);
        sim.setSlot(1, "stone_bricks", 4);
        sim.setSlot(2, "stone_brick_stairs", 10);
        sim.setSlot(27, "stone_bricks", 1); // player already holds 1 brick

        Map<String, Integer> bom = Map.of("stone_bricks", 6, "stone_brick_stairs", 9);
        int clicks = runWithdraw(sim, bom);
        assertTrue("clicks=" + clicks, clicks <= 15);
        Snapshot after = sim.snapshot();
        assertTrue(after.cursorEmpty());
        assertEquals(6, after.countInPlayer("stone_bricks"));
        assertEquals(3, after.countInContainer("stone_bricks"));
        assertEquals(9, after.countInPlayer("stone_brick_stairs"));
        assertEquals(1, after.countInContainer("stone_brick_stairs"));
    }

    @Test
    public void passCase4ShortSupplyChestReportsExactDeficitWithZeroPartialClaims() {
        SimChest sim = new SimChest();
        sim.setSlot(0, "stone_bricks", 2);
        Map<String, Integer> bom = Map.of("stone_bricks", 6);

        Snapshot snap = sim.snapshot();
        RegionSupplyPlan.Shortfall sf = RegionSupplyPlan.supplyShortfall(bom, snap.playerCounts(), snap.containerCounts());
        assertFalse(sf.isEmpty());
        assertEquals(4, sf.totalMissing());
        assertEquals(Map.of("stone_bricks", 4), sf.deficit());
        assertEquals("stone_bricks 4 short (has 0, chest 2, needs 6)", sf.describe());
        // Atomic refusal means zero clicks performed -> chest still has 2, player still has 0.
        assertEquals(2, sim.snapshot().countInContainer("stone_bricks"));
        assertEquals(0, sim.snapshot().countInPlayer("stone_bricks"));
    }

    @Test
    public void fullInventoryRefusedBeforeAnyWithdrawal() {
        SimChest sim = new SimChest();
        sim.setSlot(0, "stone_bricks", 64);
        for (int i = 27; i < 63; i++) {
            sim.setSlot(i, "dirt", 64);
        }
        Snapshot snap = sim.snapshot();
        assertFalse(RegionSupplyPlan.hasRoomForAll(snap, Map.of("stone_bricks", 6), Map.of("stone_bricks", 64)));
    }
}

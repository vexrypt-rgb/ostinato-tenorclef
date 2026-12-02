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

import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Verifies that Region Upkeep v2 pure classes compile and run cleanly in {@code center-app} with zero Minecraft classes.
 */
public class RegionUpkeepV2PureTest {

    @Test
    public void standingPolicyCapAndShortfallCompileAndWorkWithoutMinecraft() {
        RegionBaseline b = new RegionBaseline("wall", "sp:center", "minecraft:overworld", new int[]{0, 64, 0, 5, 67, 0}, 1L);
        for (int x = 0; x <= 5; x++) {
            for (int y = 64; y <= 67; y++) {
                b.capture(new RegionBaseline.Entry(x, y, 0, "stone_bricks", Map.of(), RegionBaseline.Origin.SNAPSHOT));
            }
        }
        b.setPolicyMode(RegionBaseline.PolicyMode.RESTORE_MISSING_MASONRY);
        b.setMaxBlocksPerCycle(16);
        b.setSupplyChest(new int[]{0, 64, -2});
        b.setAutoUpkeep(true);

        RegionBaseline roundTripped = RegionBaseline.read(b.write());
        assertEquals(RegionBaseline.PolicyMode.RESTORE_MISSING_MASONRY, roundTripped.policyMode());
        assertEquals(16, roundTripped.maxBlocksPerCycle());

        // All 24 blocks missing -> trips cap 16
        RegionBaseline.Report capped = roundTripped.diff((x, y, z) -> BlueprintRepairSession.CellObservation.air(),
                id -> false, RegionBaseline.Selection.NONE);
        assertTrue(capped.capExceeded());
        assertEquals(0, capped.restore());
        assertEquals(24, capped.review());

        // Shortfall formatting works cleanly
        RegionSupplyPlan.Shortfall sf = RegionSupplyPlan.supplyShortfall(
                Map.of("stone_bricks", 6), Map.of(), Map.of("stone_bricks", 2));
        assertEquals("stone_bricks 4 short (has 0, chest 2, needs 6)", sf.describe());

        // Click planner works cleanly
        ContainerWithdrawPlanner.Snapshot snap = new ContainerWithdrawPlanner.Snapshot(
                List.of(
                        new ContainerWithdrawPlanner.SlotView(0, true, "stone_bricks", 64, 64),
                        new ContainerWithdrawPlanner.SlotView(27, false, "", 0, 64)
                ), "", 0, 64);
        assertNotNull(ContainerWithdrawPlanner.planNextMultiWithdraw(snap, Map.of("stone_bricks", 6)));
    }
}

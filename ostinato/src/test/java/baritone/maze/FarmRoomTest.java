package baritone.maze;

import baritone.api.maze.MazeFurnishJob;
import baritone.api.maze.MazeFurnishJob.Step;
import baritone.api.maze.MazeFurnishJob.StepKind;
import baritone.maze.BlockProbe.BlockKind;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Ostinato: the opt-in dry farm room must be fully furnishable without fluids, tilling, or crops. */
public class FarmRoomTest {

    private static RoomPlan farm() {
        ConnectedPlan.Room room = new ConnectedPlan.Room(0, 0, 20, 0, RoomVariant.FARM);
        return ConnectedPlan.layout(7L, room, 0, 0);
    }

    private static BlockProbe dug(RoomPlan plan) {
        return (x, y, z) -> {
            int rx = x - plan.originX, ry = y - plan.originY, rz = z - plan.originZ;
            if (!plan.inRelative(rx, ry, rz)) return BlockKind.SOLID;
            BlockRole role = plan.role(rx, ry, rz);
            return role == BlockRole.AIR || role == BlockRole.LIGHT ? BlockKind.AIR : BlockKind.SOLID;
        };
    }

    @Test
    public void farmVariantHasDryPlanterTilesAndSeedLoot() {
        RoomPlan plan = farm();
        assertEquals(MazeTheme.FARM, plan.theme);
        assertEquals(RoomVariant.FARM, plan.variant);
        assertEquals(9, plan.sizeX);
        assertEquals(7, plan.sizeY);
        assertEquals(9, plan.sizeZ);
        for (int x : new int[]{5, 7}) {
            for (int z : new int[]{5, 7}) {
                assertEquals("planter at " + x + "," + z, BlockRole.FEATURE, plan.role(x, 1, z));
            }
        }
        assertEquals("coarse_dirt", MazeFurnishPlanner.cladIds(MazeTheme.FARM, BlockRole.FLOOR).get(0));
        assertEquals("composter", MazeFurnishPlanner.cladIds(MazeTheme.FARM, BlockRole.FEATURE).get(0));
        assertFalse(LootPlanner.table(MazeTheme.FARM, LootPlanner.ContainerKind.BARREL).isEmpty());
        assertTrue(LootPlanner.table(MazeTheme.FARM, LootPlanner.ContainerKind.BARREL).contains("wheat_seeds")
                || LootPlanner.table(MazeTheme.FARM, LootPlanner.ContainerKind.BARREL).contains("bone_meal"));
    }

    @Test
    public void survivalJobUsesOnlySupportedStepsAndNoUnsupportedFarmBlocks() {
        RoomPlan plan = farm();
        String oldGate = System.getProperty("ostinato.mazetest.lootGate");
        System.setProperty("ostinato.mazetest.lootGate", "99");
        try {
            List<LootPlanner.LootPlacement> loot = LootPlanner.plan(plan, LootPlanner.PlacedLedger.EMPTY);
            assertFalse(loot.isEmpty());
            MazeFurnishJob job = MazeFurnishPlanner.plan(plan, loot, dug(plan), true);

            int composters = 0;
            for (Step step : job.steps) {
                assertTrue("unexpected step kind " + step.kind(),
                        step.kind() == StepKind.LIGHT || step.kind() == StepKind.CONTAINER || step.kind() == StepKind.FILL);
                for (String id : step.blockIds()) {
                    assertFalse("no water in a dry farm: " + id, id.equals("water"));
                    assertFalse("no tilling in a dry farm: " + id, id.equals("farmland"));
                }
                if (step.blockIds().contains("composter")) {
                    composters++;
                }
            }
            assertTrue("planter tiles need furnisher steps, got " + composters, composters >= 4);
            assertEquals(loot.size(), job.steps(StepKind.CONTAINER).size());
            assertEquals(loot.size(), job.steps(StepKind.FILL).size());
        } finally {
            if (oldGate == null) {
                System.clearProperty("ostinato.mazetest.lootGate");
            } else {
                System.setProperty("ostinato.mazetest.lootGate", oldGate);
            }
        }
    }
}

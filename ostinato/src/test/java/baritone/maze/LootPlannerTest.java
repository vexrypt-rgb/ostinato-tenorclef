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

package baritone.maze;

import baritone.maze.LootPlanner.ContainerKind;
import baritone.maze.LootPlanner.LootPlacement;
import baritone.maze.LootPlanner.LootStack;
import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LootPlannerTest {

    @Test
    public void lootIsSeedStableAndStaysOnTheThemeTable() {
        int rooms = 0;
        int containers = 0;
        boolean sawEmpty = false;
        boolean sawSome = false;
        for (int i = 0; i < 80; i++) {
            RoomPlan plan = MazePlanner.layout(i, i, 1, 0, 10, 0);
            List<LootPlacement> once = LootPlanner.plan(plan, LootPlanner.PlacedLedger.EMPTY);
            List<LootPlacement> twice = LootPlanner.plan(plan, LootPlanner.PlacedLedger.EMPTY);
            assertEquals(once, twice);
            rooms++;
            containers += once.size();
            if (once.isEmpty()) {
                sawEmpty = true;
            } else {
                sawSome = true;
            }
            for (LootPlacement placement : once) {
                assertEquals(BlockRole.AIR, plan.role(placement.x() - plan.originX, placement.y() - plan.originY, placement.z() - plan.originZ));
                List<String> table = LootPlanner.table(placement.theme(), placement.kind());
                assertFalse(placement.stacks().isEmpty());
                for (LootStack stack : placement.stacks()) {
                    assertTrue(placement.kind() + " " + stack.itemId(), table.contains(stack.itemId()));
                    assertTrue(stack.count() >= 1);
                }
            }
        }
        assertTrue(sawEmpty);
        assertTrue(sawSome);
        assertTrue("loot rate is too high: " + containers + " in " + rooms, containers < rooms);
    }

    @Test
    public void ledgerStopsARefill() {
        RoomPlan found = null;
        List<LootPlacement> first = List.of();
        for (int i = 0; i < 200 && first.isEmpty(); i++) {
            RoomPlan plan = MazePlanner.layout(1000L + i, 0, 0, 0, 16, 0);
            first = LootPlanner.plan(plan, LootPlanner.PlacedLedger.EMPTY);
            found = plan;
        }
        assertFalse(first.isEmpty());
        MazeMap map = new MazeMap(MazeSwarmBus.Nop.INSTANCE);
        for (LootPlacement placement : first) {
            assertTrue(map.recordLoot(placement));
            assertFalse(map.recordLoot(placement));
        }
        List<LootPlacement> again = LootPlanner.plan(found, map);
        for (LootPlacement placement : again) {
            assertFalse(map.contains(placement.x(), placement.y(), placement.z()));
        }
        for (LootPlacement placement : first) {
            assertTrue(map.contains(placement.x(), placement.y(), placement.z()));
            for (LootPlacement other : again) {
                assertFalse(placement.x() == other.x() && placement.y() == other.y() && placement.z() == other.z());
            }
        }
    }

    @Test
    public void everyRollStaysOnThemeTableWithinNaturalCapsAndHasNoDuplicates() {
        for (MazeTheme theme : MazeTheme.values()) {
            for (ContainerKind kind : ContainerKind.values()) {
                List<String> table = LootPlanner.table(theme, kind);
                assertFalse(table.isEmpty());
                for (long seed = 0; seed < 160; seed++) {
                    List<LootStack> stacks = LootPlanner.roll(theme, kind, seed, 3);
                    assertFalse(stacks.isEmpty());
                    Set<String> seen = new HashSet<>();
                    for (LootStack stack : stacks) {
                        assertTrue(theme + " " + kind + " " + stack.itemId(), table.contains(stack.itemId()));
                        assertTrue("duplicate stack in one container: " + stacks, seen.add(stack.itemId()));
                        assertTrue(stack.count() >= 1);
                        assertTrue(theme + " " + kind + " " + stack.itemId() + " x" + stack.count(),
                                stack.count() <= LootPlanner.stackCap(kind, stack.itemId()));
                        if (LootPlanner.stackCap(kind, stack.itemId()) == 1) {
                            assertEquals("rare finds stay single: " + stack.itemId(), 1, stack.count());
                        }
                    }
                }
            }
        }
    }

    @Test
    public void weightedTablesMakeEachValuableRarerThanJunk() {
        Map<String, Integer> counts = new HashMap<>();
        for (long seed = 0; seed < 500; seed++) {
            for (LootStack stack : LootPlanner.roll(MazeTheme.DEEP, ContainerKind.CHEST, seed, 0)) {
                counts.merge(stack.itemId(), stack.count(), Integer::sum);
            }
        }
        int books = counts.getOrDefault("book", 0);
        assertTrue("book=" + books, books > 0);
        for (String valuable : List.of("diamond", "emerald", "music_disc_13", "prize_pottery_sherd")) {
            int seen = counts.getOrDefault(valuable, 0);
            assertTrue(valuable + "=" + seen + " book=" + books, books > seen * 2);
        }
    }

    @Test
    public void potsCarryExactlyOneSmallFind() {
        for (MazeTheme theme : MazeTheme.values()) {
            for (long seed = 0; seed < 120; seed++) {
                List<LootStack> stacks = LootPlanner.roll(theme, ContainerKind.POT, seed, 1);
                assertEquals(1, stacks.size());
                assertEquals(1, stacks.get(0).count());
            }
        }
    }
}

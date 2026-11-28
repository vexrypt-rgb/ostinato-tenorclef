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

package baritone.spawn;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.*;

/** The dig rules on real 26.3 block states: natural terrain inside the selection only, everything else protected. */
public class SpawnDigPolicyTest {

    @BeforeClass
    public static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static final SpawnBox BOX = new SpawnBox(0, 0, 0, 10, 10, 10);

    @Test
    public void naturalTerrainIsDiggable() {
        for (BlockState s : new BlockState[]{Blocks.STONE.defaultBlockState(), Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.GRANITE.defaultBlockState(), Blocks.DIRT.defaultBlockState(), Blocks.GRASS_BLOCK.defaultBlockState(),
                Blocks.SAND.defaultBlockState(), Blocks.GRAVEL.defaultBlockState(), Blocks.CLAY.defaultBlockState()}) {
            assertTrue(s.toString(), SpawnDigPolicy.diggable(s));
            assertFalse(s.toString(), SpawnDigPolicy.avoidBreaking(BOX, 5, 5, 5, s));
        }
    }

    @Test
    public void anythingAPlayerBuiltOrPlacedIsProtected() {
        for (BlockState s : new BlockState[]{Blocks.BRICKS.defaultBlockState(), Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.GLASS.defaultBlockState(), Blocks.CHEST.defaultBlockState(), Blocks.CRAFTING_TABLE.defaultBlockState(),
                Blocks.FURNACE.defaultBlockState(), Blocks.OAK_DOOR.defaultBlockState(), Blocks.BARREL.defaultBlockState(),
                Blocks.LADDER.defaultBlockState(), Blocks.RAIL.defaultBlockState(), Blocks.TORCH.defaultBlockState(),
                Blocks.OBSIDIAN.defaultBlockState(), Blocks.SPAWNER.defaultBlockState(), Blocks.DIAMOND_ORE.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(), Blocks.STONE_BRICKS.defaultBlockState(), Blocks.REDSTONE_WIRE.defaultBlockState()}) {
            assertFalse(s.toString(), SpawnDigPolicy.diggable(s));
            assertTrue(s.toString(), SpawnDigPolicy.avoidBreaking(BOX, 5, 5, 5, s));
        }
    }

    @Test
    public void nothingOutsideTheSelectionIsEverBreakable() {
        BlockState stone = Blocks.STONE.defaultBlockState();
        assertFalse(SpawnDigPolicy.avoidBreaking(BOX, 0, 0, 0, stone));
        assertFalse(SpawnDigPolicy.avoidBreaking(BOX, 10, 10, 10, stone));
        assertTrue(SpawnDigPolicy.avoidBreaking(BOX, 11, 5, 5, stone));
        assertTrue(SpawnDigPolicy.avoidBreaking(BOX, 5, -1, 5, stone));
        assertTrue(SpawnDigPolicy.avoidBreaking(BOX, 5, 5, 11, stone));
    }

    @Test
    public void airIsNeverAvoidedBecauseThereIsNothingToBreak() {
        assertFalse(SpawnDigPolicy.avoidBreaking(BOX, 99, 99, 99, Blocks.AIR.defaultBlockState()));
        assertFalse(SpawnDigPolicy.avoidBreaking(BOX, 5, 5, 5, Blocks.AIR.defaultBlockState()));
    }
}

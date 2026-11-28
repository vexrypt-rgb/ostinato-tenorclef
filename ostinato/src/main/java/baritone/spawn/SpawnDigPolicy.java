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

import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What spawn-proofing may dig. Digging is on, but only through NATURAL terrain: stone-family blocks, dirt, sand, gravel
 * and clay. Anything a player could have built or placed (planks, bricks, glass, doors, chests, beds, rails, ladders,
 * torches, signs, redstone, portal frames, spawners, ores, obsidian...) counts as protected and is never broken, and
 * nothing outside the selection is ever broken. This sits on top of the engine's own rules (blocksToDisallowBreaking,
 * the AltoClef avoiders and the previous guard, which stay in force), it does not replace them.
 */
public final class SpawnDigPolicy {

    private SpawnDigPolicy() {
    }

    /** Explicit so the rule does not depend on tag data being loaded (it is not in a bare unit-test JVM). */
    private static final java.util.Set<net.minecraft.world.level.block.Block> NATURAL = java.util.Set.of(
            Blocks.STONE, Blocks.GRANITE, Blocks.DIORITE, Blocks.ANDESITE, Blocks.TUFF, Blocks.DEEPSLATE, Blocks.CALCITE,
            Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.PODZOL, Blocks.COARSE_DIRT, Blocks.ROOTED_DIRT, Blocks.MYCELIUM,
            Blocks.SAND, Blocks.RED_SAND, Blocks.GRAVEL, Blocks.CLAY);

    /** True for natural terrain this run may dig; false for air (nothing to dig) and for everything protected. */
    public static boolean diggable(BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        return NATURAL.contains(state.getBlock())
                || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(BlockTags.DIRT)
                || state.is(BlockTags.SAND);
    }

    /**
     * The break guard: true means "do not break here". Air is never avoided (nothing to break, and a torch cell is air).
     */
    public static boolean avoidBreaking(SpawnBox box, int x, int y, int z, BlockState state) {
        if (state == null || state.isAir()) {
            return false;
        }
        return !box.contains(x, y, z) || !diggable(state);
    }
}

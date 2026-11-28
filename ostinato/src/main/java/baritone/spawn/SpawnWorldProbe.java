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

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Client-visible cell reads for the spawn-proofing survey: loaded client chunks and the client light engine only,
 * never an integrated server world. The spawn geometry is NOT re-encoded; each flag is vanilla's own method called
 * on the client's blocks ({@code isValidSpawn}, {@code NaturalSpawner.isValidEmptySpawnBlock}, {@code noCollision}),
 * so a rule vanilla changes or a block that overrides it is picked up for free.
 */
public final class SpawnWorldProbe implements SpawnProbe {

    /** An ordinary hostile: the zombie stands for every {@code checkMonsterSpawnRules} mob that is not wider or taller. */
    private static final EntityType<?> ORDINARY = EntityTypes.ZOMBIE;
    /** The spider fits in one-block-high gaps a zombie does not, so a cell is spawn-capable when either fits. */
    private static final EntityType<?> LOW_AND_WIDE = EntityTypes.SPIDER;

    private final Level world;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

    public SpawnWorldProbe(Level world) {
        this.world = world;
    }

    @Override
    public SpawnCell get(int x, int y, int z) {
        if (world == null || y < world.getMinY() || y > world.getMaxY()) {
            return SpawnCell.UNLOADED;
        }
        pos.set(x, y, z);
        if (!world.isLoaded(pos)) {
            return SpawnCell.UNLOADED;
        }
        BlockState state = world.getBlockState(pos);
        FluidState fluid = state.getFluidState();
        VoxelShape collision = state.getCollisionShape(world, pos);
        boolean noFluid = fluid.isEmpty();

        boolean emptyForSpawn = NaturalSpawner.isValidEmptySpawnBlock(world, pos, state, fluid, ORDINARY);
        boolean spawnFloor = state.isValidSpawn(world, pos, ORDINARY);
        boolean passable = noFluid && !hazard(state) && (collision.isEmpty() || openable(state));
        boolean supportsWalk = noFluid && !collision.isEmpty();
        boolean torch = state.is(Blocks.TORCH) || state.is(Blocks.WALL_TORCH);
        boolean torchSlot = state.isAir() && Blocks.TORCH.defaultBlockState().canSurvive(world, pos);
        boolean mobFits = world.noCollision(ORDINARY.getSpawnAABB(x + 0.5, y, z + 0.5))
                || world.noCollision(LOW_AND_WIDE.getSpawnAABB(x + 0.5, y, z + 0.5));

        return new SpawnCell(true,
                readLight(LightLayer.BLOCK), readLight(LightLayer.SKY),
                state.getLightDampening(), state.getLightEmission(),
                emptyForSpawn, spawnFloor, mobFits, passable, supportsWalk, torchSlot, torch);
    }

    private int readLight(LightLayer layer) {
        try {
            return world.getBrightness(layer, pos);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static boolean hazard(BlockState state) {
        Block block = state.getBlock();
        return block == Blocks.MAGMA_BLOCK || block == Blocks.CACTUS || block == Blocks.SWEET_BERRY_BUSH
                || block == Blocks.POWDER_SNOW || block == Blocks.WITHER_ROSE
                || block instanceof FireBlock || block instanceof CampfireBlock;
    }

    /** A closed door or gate a player opens by hand: it is a doorway for the walk model, not a wall. */
    private static boolean openable(BlockState state) {
        return state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.FENCE_GATES) || state.is(BlockTags.WOODEN_TRAPDOORS);
    }
}

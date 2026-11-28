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

import baritone.api.schematic.AbstractSchematic;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Exact-cell schematic of floor torches. It describes ONLY the planned cells (everything else is "not in schematic"),
 * and refuses at construction any cell outside the selection, so the builder cannot be handed an out-of-bounds torch.
 */
public final class TorchSchematic extends AbstractSchematic {

    public final BlockPos origin;
    private final Set<Long> relative;
    private final BlockState torch = Blocks.TORCH.defaultBlockState();

    private TorchSchematic(BlockPos origin, int sx, int sy, int sz, Set<Long> relative) {
        super(sx, sy, sz);
        this.origin = origin;
        this.relative = relative;
    }

    public static TorchSchematic of(SpawnBox box, List<BlockPos> cells) {
        if (cells.isEmpty()) {
            throw new IllegalArgumentException("no torch cells");
        }
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (BlockPos p : cells) {
            if (!box.contains(p.getX(), p.getY(), p.getZ())) {
                throw new IllegalStateException("Refusing torch outside the selection at " + p.toShortString());
            }
            x0 = Math.min(x0, p.getX());
            y0 = Math.min(y0, p.getY());
            z0 = Math.min(z0, p.getZ());
            x1 = Math.max(x1, p.getX());
            y1 = Math.max(y1, p.getY());
            z1 = Math.max(z1, p.getZ());
        }
        Set<Long> rel = new HashSet<>();
        for (BlockPos p : cells) {
            rel.add(key(p.getX() - x0, p.getY() - y0, p.getZ() - z0));
        }
        return new TorchSchematic(new BlockPos(x0, y0, z0), x1 - x0 + 1, y1 - y0 + 1, z1 - z0 + 1, rel);
    }

    private static long key(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    @Override
    public boolean inSchematic(int x, int y, int z, BlockState current) {
        return relative.contains(key(x, y, z));
    }

    @Override
    public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
        return relative.contains(key(x, y, z)) ? torch : current;
    }
}

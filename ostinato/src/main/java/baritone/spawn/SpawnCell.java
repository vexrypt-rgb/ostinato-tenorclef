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

/**
 * One client-visible cell, reduced to the facts the ordinary hostile ground-spawn rules and the torch planner need.
 * Pure data (no Minecraft classes) so the survey, planner and baseline are deterministic and unit-testable; the
 * Minecraft-facing reads live in {@code SpawnWorldProbe}.
 *
 * @param loaded        the chunk is loaded on the client; every other field is meaningless when false
 * @param blockLight    client block light at this cell, or {@code -1} when it could not be read
 * @param skyLight      client sky light at this cell, or {@code -1} when it could not be read
 * @param opacity       light dampening (0 air, 15 opaque): light loses {@code max(1, opacity)} entering the cell
 * @param emission      light emitted by the block in this cell
 * @param emptyForSpawn vanilla {@code NaturalSpawner.isValidEmptySpawnBlock}: valid for the feet and head cell
 * @param spawnFloor    vanilla {@code BlockState.isValidSpawn} for an ordinary hostile: valid as the floor block
 * @param mobFits       an ordinary hostile's spawn box (zombie or spider) is collision free when its feet are here
 * @param passableBody  a player body can occupy this cell (no collision or an openable door, no fluid, no hazard)
 * @param supportsWalk  a player can stand on top of this block (collision, no fluid); includes slabs and glass
 * @param airTorchSlot  the cell is air and a floor torch would survive here
 * @param hasTorch      the cell already holds a torch or wall torch
 */
public record SpawnCell(boolean loaded, int blockLight, int skyLight, int opacity, int emission,
                        boolean emptyForSpawn, boolean spawnFloor, boolean mobFits,
                        boolean passableBody, boolean supportsWalk, boolean airTorchSlot, boolean hasTorch) {

    /** Outside the loaded world: nothing about it can be assumed. */
    public static final SpawnCell UNLOADED = new SpawnCell(false, -1, -1, 15, 0,
            false, false, false, false, false, false, false);

    /** Solid opaque block (stone): a spawn floor, walkable top, blocks light, never a body cell. */
    public static SpawnCell stone() {
        return new SpawnCell(true, 0, 0, 15, 0, false, true, false, false, true, false, false);
    }

    /** Open air with the given block light; floor torches survive here only when the floor below is solid. */
    public static SpawnCell air(int blockLight, boolean torchSlot) {
        return new SpawnCell(true, blockLight, 0, 0, 0, true, false, true, true, false, torchSlot, false);
    }

    public SpawnCell withBlockLight(int light) {
        return new SpawnCell(loaded, light, skyLight, opacity, emission, emptyForSpawn, spawnFloor, mobFits,
                passableBody, supportsWalk, airTorchSlot, hasTorch);
    }

    /** True when light can pass through this cell at all. */
    public boolean transmitsLight() {
        return loaded && opacity < 15;
    }
}

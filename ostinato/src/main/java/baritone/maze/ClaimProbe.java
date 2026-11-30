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

import java.util.Collection;
import java.util.List;

/**
 * Ostinato: server land-claim probe for maze cells. A source reports world block coordinates as FREE, CLAIMED, or
 * UNKNOWN. UNKNOWN is treated like CLAIMED so an incomplete claim listing can never make the bot dig through
 * someone else's plot. The default probe is OPEN, so a server with no claim source attached behaves exactly as before.
 * <p>
 * This is a pure read. It does not send packets, chat commands, or change client or server state. A transport or
 * harness supplies the areas; the maze planner only asks before it picks a cell and again before it writes the claim.
 */
public interface ClaimProbe {

    enum State {
        FREE,
        CLAIMED,
        UNKNOWN
    }

    State at(int blockX, int blockZ);

    default boolean blocked(int blockX, int blockZ) {
        return at(blockX, blockZ) != State.FREE;
    }

    /** Samples the corners and centre. Area-backed probes override this with exact rectangle intersection. */
    default boolean blockedBox(int minX, int minZ, int maxX, int maxZ) {
        int midX = minX + (maxX - minX) / 2;
        int midZ = minZ + (maxZ - minZ) / 2;
        for (int x : new int[]{minX, midX, maxX}) {
            for (int z : new int[]{minZ, midZ, maxZ}) {
                if (blocked(x, z)) {
                    return true;
                }
            }
        }
        return false;
    }

    ClaimProbe OPEN = (x, z) -> State.FREE;
    ClaimProbe UNKNOWN = (x, z) -> State.UNKNOWN;

    /** The existing maze map claim plus a server claim check, for {@link MazePlanner#placeOpen}. */
    static MazePlanner.CellClaims cellFilter(MazePlanner.CellClaims claims, ClaimProbe probe) {
        MazePlanner.CellClaims owned = claims == null ? (x, z) -> false : claims;
        ClaimProbe source = probe == null ? OPEN : probe;
        return (cellX, cellZ) -> owned.claimed(cellX, cellZ) || backroomsBlocked(source, cellX, cellZ);
    }

    static boolean backroomsBlocked(ClaimProbe probe, int cellX, int cellZ) {
        if (probe == null) {
            return false;
        }
        int x0 = MazeSeed.originX(cellX);
        int z0 = MazeSeed.originZ(cellZ);
        return probe.blockedBox(x0, z0, x0 + MazePlanner.SIZE_X - 1, z0 + MazePlanner.SIZE_Z - 1);
    }

    static boolean roomBlocked(ClaimProbe probe, RoomPlan plan) {
        if (probe == null || plan == null) {
            return false;
        }
        return probe.blockedBox(plan.originX, plan.originZ,
                plan.originX + plan.sizeX - 1, plan.originZ + plan.sizeZ - 1);
    }

    /** A named claim rectangle. Sources can use their native units through the factory helpers below. */
    record Area(int minX, int minZ, int maxX, int maxZ, String source) {
        public Area {
            if (minX > maxX) {
                int t = minX;
                minX = maxX;
                maxX = t;
            }
            if (minZ > maxZ) {
                int t = minZ;
                minZ = maxZ;
                maxZ = t;
            }
        }

        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        public boolean intersects(int x0, int z0, int x1, int z1) {
            return minX <= x1 && maxX >= x0 && minZ <= z1 && maxZ >= z0;
        }
    }

    static Area griefPrevention(int minX, int minZ, int maxX, int maxZ) {
        return new Area(minX, minZ, maxX, maxZ, "GriefPrevention");
    }

    static Area townyChunk(int chunkX, int chunkZ) {
        int x0 = chunkX << 4;
        int z0 = chunkZ << 4;
        return new Area(x0, z0, x0 + 15, z0 + 15, "Towny");
    }

    static Area plot(int minX, int minZ, int maxX, int maxZ) {
        return new Area(minX, minZ, maxX, maxZ, "PlotSquared");
    }

    /**
     * A point probe built from known rectangles. When {@code complete} is false, every cell that does not touch a
     * known claim is UNKNOWN and is skipped. Pass {@code true} only when the source says the list is exhaustive.
     */
    static ClaimProbe areas(Collection<Area> areas, boolean complete) {
        List<Area> known = areas == null ? List.of() : List.copyOf(areas);
        return new ClaimProbe() {
            @Override
            public State at(int blockX, int blockZ) {
                for (Area area : known) {
                    if (area.contains(blockX, blockZ)) {
                        return State.CLAIMED;
                    }
                }
                return complete ? State.FREE : State.UNKNOWN;
            }

            @Override
            public boolean blockedBox(int minX, int minZ, int maxX, int maxZ) {
                for (Area area : known) {
                    if (area.intersects(minX, minZ, maxX, maxZ)) {
                        return true;
                    }
                }
                return !complete;
            }
        };
    }
}

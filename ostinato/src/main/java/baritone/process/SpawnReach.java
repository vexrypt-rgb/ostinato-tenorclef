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

package baritone.process;

import baritone.Baritone;
import baritone.api.pathing.movement.ActionCosts;
import baritone.pathing.movement.CalculationContext;
import baritone.pathing.movement.Moves;
import baritone.spawn.SpawnBox;
import baritone.utils.pathing.MutableMoveResult;

import java.util.ArrayDeque;
import java.util.BitSet;

/**
 * Which cells of the selection the bot can actually get to: a flood fill over Ostinato's own movement set
 * ({@link Moves}), costed exactly as the pathfinder costs them, so swimming, ladders, vines, doors, climbs and falls
 * count with no second copy of the movement rules to drift. The context is the approach context (no digging, no
 * placing, no parkour), which is what the run is allowed to do. Only destinations inside the selection are followed; the
 * movement costing itself looks at the blocks next to a node, as it always does.
 */
public final class SpawnReach {

    /** Wall-clock cap on one flood; a truncated flood only under-claims reach. */
    public static final long TIME_CAP_MS = 4000;

    public final BitSet reachable;
    public final boolean truncated;
    public final int nodes;

    private SpawnReach(BitSet reachable, boolean truncated) {
        this.reachable = reachable;
        this.truncated = truncated;
        this.nodes = reachable.cardinality();
    }

    public static SpawnReach flood(Baritone baritone, SpawnBox box, int sx, int sy, int sz) {
        BitSet seen = new BitSet();
        int start = box.index(sx, sy, sz);
        if (start < 0) {
            return new SpawnReach(seen, false);
        }
        CalculationContext ctx = CalculationContext.forApproach(baritone);
        Moves[] moves = Moves.all();
        MutableMoveResult res = new MutableMoveResult();
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        seen.set(start);
        queue.add(new int[]{sx, sy, sz});
        long deadline = System.currentTimeMillis() + TIME_CAP_MS;
        boolean truncated = false;
        int expanded = 0;
        while (!queue.isEmpty()) {
            if ((++expanded & 63) == 0 && System.currentTimeMillis() > deadline) {
                truncated = true;
                break;
            }
            int[] c = queue.poll();
            for (Moves m : moves) {
                if (!m.counts(ctx)) {
                    continue;
                }
                res.reset();
                m.apply(ctx, c[0], c[1], c[2], res);
                if (res.cost >= ActionCosts.COST_INF) {
                    continue;
                }
                int ni = box.index(res.x, res.y, res.z);
                if (ni < 0 || seen.get(ni)) {
                    continue;
                }
                if (res.check != null && res.check.verify() >= ActionCosts.COST_INF) {
                    continue;
                }
                seen.set(ni);
                queue.add(new int[]{res.x, res.y, res.z});
            }
        }
        return new SpawnReach(seen, truncated);
    }
}

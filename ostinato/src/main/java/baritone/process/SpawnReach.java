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
import net.minecraft.core.BlockPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/**
 * Which cells of the selection the bot can actually get to: a flood fill over Ostinato's own movement set
 * ({@link Moves}), costed exactly as the pathfinder costs them, so walking, parkour, climbs, falls, ladders, vines, doors,
 * swimming and digging all count with no second copy of the movement rules to drift.
 * <p>
 * Two contexts are costed per move: one that cannot dig and one that can. A move the first allows costs 0 digs; a move
 * only the second allows costs 1 dig move, and the flood is a 0-1 breadth-first search, so each cell carries the fewest
 * dig moves needed to reach it and anything past {@link #MAX_DIG_MOVES} is out. The dig context sees the installed break
 * guard, so protected blocks and anything outside the selection cost infinity there; placing (scaffolds, bridges, water,
 * boats, ladder clutches) is off in both. The flood may travel through cells outside the selection (up to
 * {@link #MARGIN_XZ} / {@link #MARGIN_Y} around it) because travel is not scanning, but only cells inside the selection
 * are reported.
 */
public final class SpawnReach {

    /** Wall-clock cap on one flood; a truncated flood only under-claims reach. */
    public static final long TIME_CAP_MS = 4000;
    /** Most dig moves on the cheapest route to a cell (a tunnel step is one dig move). */
    public static final int MAX_DIG_MOVES = 8;
    public static final int MARGIN_XZ = 16;
    public static final int MARGIN_Y = 8;
    private static final int NODE_CAP = 400_000;

    /** Selection cells reachable within the dig budget (box indexes). */
    public final BitSet reachable;
    /** The subset of {@link #reachable} that needs at least one dig move. */
    public final BitSet digOnly;
    public final boolean truncated;

    private SpawnReach(BitSet reachable, BitSet digOnly, boolean truncated) {
        this.reachable = reachable;
        this.digOnly = digOnly;
        this.truncated = truncated;
    }

    public static SpawnReach flood(Baritone baritone, SpawnBox box, int sx, int sy, int sz) {
        return floodInternal(baritone, box, sx, sy, sz, false);
    }

    /**
     * Same reach flood as {@link #flood}, but allows starting anywhere within {@link #MARGIN_XZ} / {@link #MARGIN_Y}
     * of {@code box} (used by multi-bot sub-regions when a bot stands just across a sub-region seam). Still reports
     * ONLY cells strictly inside {@code box}.
     */
    public static SpawnReach floodFromNear(Baritone baritone, SpawnBox box, int sx, int sy, int sz) {
        return floodInternal(baritone, box, sx, sy, sz, true);
    }

    private static SpawnReach floodInternal(Baritone baritone, SpawnBox box, int sx, int sy, int sz, boolean allowNearStart) {
        BitSet reach = new BitSet();
        BitSet dig = new BitSet();
        if (allowNearStart ? !near(box, sx, sy, sz) : box.index(sx, sy, sz) < 0) {
            return new SpawnReach(reach, dig, false);
        }
        CalculationContext walkCtx = noPlacing(new CalculationContext(baritone, true));
        walkCtx.allowBreak = false;
        walkCtx.allowBreakAnyway = new ArrayList<>();
        walkCtx.allowDownward = false;
        CalculationContext digCtx = noPlacing(new CalculationContext(baritone, true));
        digCtx.allowBreak = true; // the run turns allowBreak on; the installed guard decides what is breakable
        Moves[] moves = Moves.all();
        MutableMoveResult res = new MutableMoveResult();

        Map<Long, Integer> best = new HashMap<>();
        ArrayDeque<long[]> deque = new ArrayDeque<>();
        long start = BlockPos.asLong(sx, sy, sz);
        best.put(start, 0);
        deque.add(new long[]{start, 0});
        long deadline = System.currentTimeMillis() + TIME_CAP_MS;
        boolean truncated = false;
        int expanded = 0;
        while (!deque.isEmpty()) {
            if ((++expanded & 63) == 0 && System.currentTimeMillis() > deadline || best.size() > NODE_CAP) {
                truncated = true;
                break;
            }
            long[] top = deque.pollFirst();
            long key = top[0];
            int digs = (int) top[1];
            if (best.getOrDefault(key, Integer.MAX_VALUE) < digs) {
                continue; // stale entry
            }
            int x = BlockPos.getX(key), y = BlockPos.getY(key), z = BlockPos.getZ(key);
            for (Moves m : moves) {
                if (!m.counts(digCtx)) {
                    continue;
                }
                int weight = 0;
                if (!usable(m, walkCtx, res, x, y, z)) {
                    if (digs >= MAX_DIG_MOVES || !usable(m, digCtx, res, x, y, z)) {
                        continue;
                    }
                    weight = 1;
                }
                // res now holds the destination of the accepted costing.
                if (!near(box, res.x, res.y, res.z)) {
                    continue;
                }
                long nk = BlockPos.asLong(res.x, res.y, res.z);
                int nd = digs + weight;
                if (best.getOrDefault(nk, Integer.MAX_VALUE) <= nd) {
                    continue;
                }
                best.put(nk, nd);
                if (weight == 0) {
                    deque.addFirst(new long[]{nk, nd});
                } else {
                    deque.addLast(new long[]{nk, nd});
                }
            }
        }
        for (Map.Entry<Long, Integer> e : best.entrySet()) {
            int i = box.index(BlockPos.getX(e.getKey()), BlockPos.getY(e.getKey()), BlockPos.getZ(e.getKey()));
            if (i >= 0) {
                reach.set(i);
                if (e.getValue() > 0) {
                    dig.set(i);
                }
            }
        }
        return new SpawnReach(reach, dig, truncated);
    }

    /** True when the move is feasible under {@code ctx}; leaves its destination in {@code res}. */
    private static boolean usable(Moves m, CalculationContext ctx, MutableMoveResult res, int x, int y, int z) {
        res.reset();
        m.apply(ctx, x, y, z, res);
        if (res.cost >= ActionCosts.COST_INF) {
            return false;
        }
        return res.check == null || res.check.verify() < ActionCosts.COST_INF;
    }

    private static boolean near(SpawnBox box, int x, int y, int z) {
        return x >= box.minX() - MARGIN_XZ && x <= box.maxX() + MARGIN_XZ
                && z >= box.minZ() - MARGIN_XZ && z <= box.maxZ() + MARGIN_XZ
                && y >= box.minY() - MARGIN_Y && y <= box.maxY() + MARGIN_Y;
    }

    /** Nothing that places a block: scaffolds, bridges, pillars, water buckets, boats, ladder clutches, mounts. */
    private static CalculationContext noPlacing(CalculationContext c) {
        c.hasThrowaway = false;
        c.hasWaterBucket = false;
        c.hasBoat = false;
        c.freeBoats = java.util.Collections.emptySet();
        c.freeMounts = java.util.Collections.emptySet();
        c.hasClutchItem = false;
        c.allowGodBridge = false;
        c.allowParkourPlace = false;
        return c;
    }
}

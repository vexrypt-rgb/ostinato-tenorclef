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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Chooses floor-torch cells inside the selection that, by the {@link LightModel}, give every reachable eligible dark
 * cell block light of at least 1. Greedy set cover with lazy gain re-evaluation, then a redundancy prune.
 * <p>
 * A torch cell must be a cell the bot can walk to (reachable and standable), be air, and have a floor a torch survives
 * on; so a torch is never planned outside the box, in a sealed pocket, or into a block.
 */
public final class TorchPlanner {

    public record Plan(int[] torches, int[] covered, int[] uncovered, int candidates, double plannerMs) {
    }

    private TorchPlanner() {
    }

    /** Box indexes where a torch could be placed: reachable, standable, air, torch-survivable, not already a torch. */
    public static int[] candidates(SpawnSurvey survey) {
        SpawnGrid grid = survey.grid;
        SpawnBox box = grid.box;
        List<Integer> out = new ArrayList<>();
        for (int i = survey.reachable.nextSetBit(0); i >= 0; i = survey.reachable.nextSetBit(i + 1)) {
            SpawnCell c = grid.get(box.xAt(i), box.yAt(i), box.zAt(i));
            if (c.airTorchSlot() && !c.hasTorch()) {
                out.add(i);
            }
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * @param maxTorches the most torches that may be planned (inventory stock); the rest of the cells stay uncovered
     */
    public static Plan plan(SpawnSurvey survey, int maxTorches) {
        long t0 = System.nanoTime();
        SpawnGrid grid = survey.grid;
        int[] cands = candidates(survey);
        int[] targets = survey.darkReachable;
        BitSet remaining = new BitSet();
        for (int t : targets) {
            remaining.set(t);
        }
        LightModel model = new LightModel(grid);
        int[] one = new int[1];

        // Lazy greedy: gains only ever shrink, so a popped candidate whose refreshed gain still beats the next one is best.
        PriorityQueue<long[]> heap = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Long.compare(b[0], a[0]) : Long.compare(a[1], b[1]));
        for (int c : cands) {
            one[0] = c;
            int gain = gain(model, one, remaining);
            if (gain > 0) {
                heap.add(new long[]{gain, c});
            }
        }
        List<Integer> chosen = new ArrayList<>();
        while (!remaining.isEmpty() && !heap.isEmpty() && chosen.size() < maxTorches) {
            long[] top = heap.poll();
            int c = (int) top[1];
            one[0] = c;
            int fresh = gain(model, one, remaining);
            if (fresh <= 0) {
                continue;
            }
            if (!heap.isEmpty() && fresh < heap.peek()[0]) {
                heap.add(new long[]{fresh, c});
                continue;
            }
            chosen.add(c);
            for (int lit : model.spread(one, 1)) {
                remaining.clear(lit);
            }
        }
        List<Integer> kept = prune(model, chosen, targets);
        if (kept.size() >= 2 && kept.size() <= 64 && remaining.isEmpty()) {
            kept = consolidate2to1(model, grid.box, kept, cands, targets);
        }
        BitSet coveredSet = new BitSet();
        int[] keptArr = kept.stream().mapToInt(Integer::intValue).toArray();
        for (int lit : model.spread(keptArr, keptArr.length)) {
            coveredSet.set(lit);
        }
        List<Integer> covered = new ArrayList<>();
        List<Integer> uncovered = new ArrayList<>();
        for (int t : targets) {
            (coveredSet.get(t) ? covered : uncovered).add(t);
        }
        return new Plan(keptArr, covered.stream().mapToInt(Integer::intValue).toArray(),
                uncovered.stream().mapToInt(Integer::intValue).toArray(), cands.length,
                (System.nanoTime() - t0) / 1e6);
    }

    private static int gain(LightModel model, int[] one, BitSet remaining) {
        int g = 0;
        for (int lit : model.spread(one, 1)) {
            if (remaining.get(lit)) {
                g++;
            }
        }
        return g;
    }

    /** Drops any torch whose targets are all still lit by the others. */
    private static List<Integer> prune(LightModel model, List<Integer> chosen, int[] targets) {
        BitSet isTarget = new BitSet();
        for (int t : targets) {
            isTarget.set(t);
        }
        int[][] lit = new int[chosen.size()][];
        int[] count = new int[(isTarget.length()) + 1];
        int[] one = new int[1];
        for (int k = 0; k < chosen.size(); k++) {
            one[0] = chosen.get(k);
            lit[k] = model.spread(one, 1);
            for (int c : lit[k]) {
                if (isTarget.get(c)) {
                    count[c]++;
                }
            }
        }
        boolean[] drop = new boolean[chosen.size()];
        for (int k = chosen.size() - 1; k >= 0; k--) {
            boolean redundant = true;
            for (int c : lit[k]) {
                if (isTarget.get(c) && count[c] < 2) {
                    redundant = false;
                    break;
                }
            }
            if (redundant) {
                drop[k] = true;
                for (int c : lit[k]) {
                    if (isTarget.get(c)) {
                        count[c]--;
                    }
                }
            }
        }
        List<Integer> kept = new ArrayList<>();
        for (int k = 0; k < chosen.size(); k++) {
            if (!drop[k]) {
                kept.add(chosen.get(k));
            }
        }
        return kept;
    }

    /**
     * Local 2-for-1 consolidation pass: if two nearby chosen torches have a combined uniquely-covered target set that
     * a single legal candidate torch can light by itself, replace the pair with that single torch and re-prune.
     * Strictly reduces torch count while preserving 100% coverage of {@code targets}.
     */
    private static List<Integer> consolidate2to1(LightModel model, SpawnBox box, List<Integer> chosen, int[] cands, int[] targets) {
        if (chosen.size() < 2 || targets.length == 0) {
            return chosen;
        }
        BitSet isTarget = new BitSet();
        int maxTarget = 0;
        for (int t : targets) {
            isTarget.set(t);
            if (t > maxTarget) {
                maxTarget = t;
            }
        }
        List<Integer> cur = new ArrayList<>(chosen);
        int[] one = new int[1];
        int maxPairSpan = SpawnRules.REACH * 2;
        boolean improved = true;
        int passCap = 16;
        while (improved && cur.size() >= 2 && passCap-- > 0) {
            improved = false;
            int m = cur.size();
            int[][] lit = new int[m][];
            int[] count = new int[maxTarget + 1];
            for (int k = 0; k < m; k++) {
                one[0] = cur.get(k);
                int[] raw = model.spread(one, 1);
                int n = 0;
                for (int c : raw) {
                    if (isTarget.get(c)) {
                        n++;
                    }
                }
                int[] only = new int[n];
                int p = 0;
                for (int c : raw) {
                    if (isTarget.get(c)) {
                        only[p++] = c;
                        count[c]++;
                    }
                }
                lit[k] = only;
            }
            outer:
            for (int a = 0; a < m; a++) {
                int ax = box.xAt(cur.get(a)), ay = box.yAt(cur.get(a)), az = box.zAt(cur.get(a));
                for (int b = a + 1; b < m; b++) {
                    int bx = box.xAt(cur.get(b)), by = box.yAt(cur.get(b)), bz = box.zAt(cur.get(b));
                    if (Math.abs(ax - bx) + Math.abs(ay - by) + Math.abs(az - bz) > maxPairSpan) {
                        continue;
                    }
                    // Temporarily remove a and b from count to find the exact cells that become uncovered.
                    for (int t : lit[a]) count[t]--;
                    for (int t : lit[b]) count[t]--;
                    List<Integer> needed = new ArrayList<>();
                    int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
                    int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
                    for (int t : lit[a]) {
                        if (count[t] == 0) {
                            needed.add(t);
                            count[t] = -1; // avoid duplicate if also in lit[b]
                            int tx = box.xAt(t), ty = box.yAt(t), tz = box.zAt(t);
                            if (tx < minX) minX = tx; if (tx > maxX) maxX = tx;
                            if (ty < minY) minY = ty; if (ty > maxY) maxY = ty;
                            if (tz < minZ) minZ = tz; if (tz > maxZ) maxZ = tz;
                        }
                    }
                    for (int t : lit[b]) {
                        if (count[t] == 0) {
                            needed.add(t);
                            count[t] = -1;
                            int tx = box.xAt(t), ty = box.yAt(t), tz = box.zAt(t);
                            if (tx < minX) minX = tx; if (tx > maxX) maxX = tx;
                            if (ty < minY) minY = ty; if (ty > maxY) maxY = ty;
                            if (tz < minZ) minZ = tz; if (tz > maxZ) maxZ = tz;
                        }
                    }
                    // Restore count array cleanly.
                    for (int t : needed) count[t] = 0;
                    for (int t : lit[a]) count[t]++;
                    for (int t : lit[b]) count[t]++;

                    if (needed.isEmpty()) {
                        cur.remove(b);
                        cur.remove(a);
                        cur = prune(model, cur, targets);
                        improved = true;
                        break outer;
                    }
                    if ((maxX - minX) > maxPairSpan || (maxY - minY) > maxPairSpan || (maxZ - minZ) > maxPairSpan) {
                        continue;
                    }
                    int replacement = -1;
                    BitSet needSet = new BitSet();
                    for (int t : needed) needSet.set(t);
                    int needCount = needed.size();
                    for (int cand : cands) {
                        int cx = box.xAt(cand), cy = box.yAt(cand), cz = box.zAt(cand);
                        // Fast Manhattan bound against extreme corners of needed cells.
                        if (Math.max(Math.abs(cx - minX), Math.abs(cx - maxX))
                                + Math.max(Math.abs(cy - minY), Math.abs(cy - maxY))
                                + Math.max(Math.abs(cz - minZ), Math.abs(cz - maxZ)) > SpawnRules.REACH * 2) {
                            continue;
                        }
                        if (cx < minX - SpawnRules.REACH || cx > maxX + SpawnRules.REACH
                                || cy < minY - SpawnRules.REACH || cy > maxY + SpawnRules.REACH
                                || cz < minZ - SpawnRules.REACH || cz > maxZ + SpawnRules.REACH) {
                            continue;
                        }
                        one[0] = cand;
                        int hit = 0;
                        for (int c : model.spread(one, 1)) {
                            if (needSet.get(c)) {
                                hit++;
                            }
                        }
                        if (hit == needCount) {
                            replacement = cand;
                            break;
                        }
                    }
                    if (replacement >= 0) {
                        cur.remove(b);
                        cur.remove(a);
                        cur.add(replacement);
                        cur = prune(model, cur, targets);
                        improved = true;
                        break outer;
                    }
                }
            }
        }
        return cur;
    }

    /** Test helper: the sorted torch cells as "x,y,z" strings. */
    public static String[] describe(SpawnBox box, int[] indexes) {
        String[] s = new String[indexes.length];
        for (int i = 0; i < s.length; i++) {
            s[i] = box.xAt(indexes[i]) + "," + box.yAt(indexes[i]) + "," + box.zAt(indexes[i]);
        }
        Arrays.sort(s);
        return s;
    }
}

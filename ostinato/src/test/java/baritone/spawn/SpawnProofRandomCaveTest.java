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

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;

import static org.junit.Assert.*;

/**
 * Larger, irregular, seeded caves (48x48, random opaque pillars and walls, so sealed pockets and shadows occur
 * naturally) judged against an independent whole-world light flood. Checks that the plan lights every reachable eligible
 * cell the way the reference light sees it, and reports torch counts against the fixed-grid baselines.
 */
public class SpawnProofRandomCaveTest {

    private static final int SIZE = 48;
    private static final int HEIGHT = 5;

    /** Stone and air only: row y=0 is floor, y=1..3 open space with random solid blobs, y=4 roof. */
    private static final class Cave {
        final boolean[] stone = new boolean[SIZE * HEIGHT * SIZE];

        Cave(long seed) {
            Random r = new Random(seed);
            for (int x = 0; x < SIZE; x++) {
                for (int z = 0; z < SIZE; z++) {
                    for (int y = 0; y < HEIGHT; y++) {
                        stone[i(x, y, z)] = y == 0 || y == HEIGHT - 1;
                    }
                }
            }
            int blobs = 70;
            for (int b = 0; b < blobs; b++) {
                int cx = r.nextInt(SIZE), cz = r.nextInt(SIZE), rad = 1 + r.nextInt(3);
                for (int x = cx - rad; x <= cx + rad; x++) {
                    for (int z = cz - rad; z <= cz + rad; z++) {
                        if (x >= 0 && x < SIZE && z >= 0 && z < SIZE && (x - cx) * (x - cx) + (z - cz) * (z - cz) <= rad * rad) {
                            for (int y = 1; y <= 3; y++) {
                                stone[i(x, y, z)] = true;
                            }
                        }
                    }
                }
            }
            for (int y = 1; y <= 3; y++) {
                stone[i(1, y, 1)] = false;
            }
        }

        static int i(int x, int y, int z) {
            return (y * SIZE + z) * SIZE + x;
        }

        boolean solid(int x, int y, int z) {
            return x < 0 || y < 0 || z < 0 || x >= SIZE || y >= HEIGHT || z >= SIZE || stone[i(x, y, z)];
        }

        SpawnProbe probe(Set<Integer> torches) {
            int[] light = new int[stone.length];
            ArrayDeque<Integer> q = new ArrayDeque<>();
            for (int t : torches) {
                light[t] = 14;
                q.add(t);
            }
            int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            while (!q.isEmpty()) {
                int c = q.poll();
                int x = c % SIZE, z = (c / SIZE) % SIZE, y = c / (SIZE * SIZE);
                for (int[] d : dirs) {
                    int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                    if (solid(nx, ny, nz)) {
                        continue;
                    }
                    int n = i(nx, ny, nz);
                    if (light[c] - 1 > light[n]) {
                        light[n] = light[c] - 1;
                        q.add(n);
                    }
                }
            }
            return (x, y, z) -> {
                if (x < 0 || y < -1 || z < 0 || x >= SIZE || y > HEIGHT || z >= SIZE) {
                    return SpawnCell.UNLOADED;
                }
                if (y == -1 || y == HEIGHT || solid(x, y, z)) {
                    return SpawnCell.stone();
                }
                int idx = i(x, y, z);
                boolean torch = torches.contains(idx);
                return new SpawnCell(true, light[idx], 0, 0, torch ? 14 : 0, true, false, true, true, false,
                        !solid(x, y - 1, z) ? false : !torch, torch);
            };
        }
    }

    @Test
    public void plansLightEveryReachableEligibleCellAndReportBaselines() {
        SpawnBox box = new SpawnBox(0, 0, 0, SIZE - 1, HEIGHT - 1, SIZE - 1);
        int plannerTotal = 0, bestGridTotal = 0, anchoredTotal = 0, seedsWithWork = 0;
        for (long seed = 1; seed <= 6; seed++) {
            Cave cave = new Cave(seed);
            Set<Integer> torches = new HashSet<>();
            SpawnSurvey first = SpawnSurvey.run(SpawnGrid.capture(box, cave.probe(torches)), 1, 1, 1);
            assertTrue("seed " + seed + " start must be standable", first.startOk);
            int initialDark = first.darkReachable.length;
            TorchPlanner.Plan plan = TorchPlanner.plan(first, 256);
            assertEquals("seed " + seed + " plan must cover everything it can reach", 0, plan.uncovered().length);
            for (int t : plan.torches()) {
                torches.add(Cave.i(box.xAt(t), box.yAt(t), box.zAt(t)));
            }
            SpawnSurvey after = SpawnSurvey.run(SpawnGrid.capture(box, cave.probe(torches)), 1, 1, 1);
            assertEquals("seed " + seed + ": reference light agrees nothing reachable is left dark", 0, after.darkReachable.length);
            assertEquals(initialDark, after.safe.length - first.safe.length);
            GridBaseline.Result base = GridBaseline.evaluate(first, plan.covered());
            if (initialDark > 0 && !base.skipped()) {
                seedsWithWork++;
                plannerTotal += plan.torches().length;
                bestGridTotal += base.torches();
                anchoredTotal += base.anchoredTorches();
            }
            System.out.println("[spawnproof-test] seed " + seed + " dark=" + initialDark + " planner=" + plan.torches().length
                    + " gridBest=" + base.torches() + "(p" + base.pitch() + ") gridAnchored=" + base.anchoredTorches()
                    + "(p" + base.anchoredPitch() + ") unreachableDark=" + first.darkUnreachable.length);
        }
        System.out.println("[spawnproof-test] TOTAL planner=" + plannerTotal + " gridBest=" + bestGridTotal + " gridAnchored=" + anchoredTotal);
        assertTrue(seedsWithWork >= 4);
        assertTrue("planner " + plannerTotal + " vs anchored grid " + anchoredTotal, plannerTotal <= anchoredTotal);
    }
}

package adris.altoclef.swarm.spawnproof;

import adris.altoclef.swarm.AssignmentExecutor;
import adris.altoclef.swarm.Capability;
import adris.altoclef.swarm.Objective;
import adris.altoclef.swarm.SwarmCoordinator;
import adris.altoclef.swarm.SwarmLedger;
import adris.altoclef.swarm.SwarmMessage;
import adris.altoclef.swarm.SwarmWorker;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Multi-bot Wave 2 acceptance & failover test suite running the REAL {@link SwarmCoordinator}, TWO REAL
 * {@link SwarmWorker}s, REAL {@link SpawnProofWorkerDriver}s, REAL {@link SpawnProofPartitioner} &
 * {@link SpawnProofBoard}, and serialized {@link SwarmMessage} wire traffic against a deterministic 3D
 * Multi-Room Base + Open-Sky Courtyard + Connected Cave world with:
 * <ul>
 *   <li>non-spawnable surfaces (bottom slabs, glass),</li>
 *   <li>light obstructions (room partition walls, courtyard fountain & garden wall, cave pillars),</li>
 *   <li>1 brick-walled sealed inaccessible pocket (9 cells),</li>
 *   <li>realistic walking, torch stock depletion, light-settle delay, and an independent whole-world light observer.</li>
 * </ul>
 */
class SpawnProofSwarmAcceptanceTest {

    private static final String DIM = "OVERWORLD";
    private static final String MC263_SCOPE = "ordinary darkness-based hostile ground spawns on Minecraft Java 26.3 "
            + "(Monster.checkMonsterSpawnRules + ON_GROUND, overworld block-light limit 0); "
            + "does NOT certify safety from spawners, slimes, husk/stray/parched surface spawns, drowned, phantoms, or other special-rule mobs";

    /** Exact same 44x5x25 Multi-Room Base + Open-Sky Courtyard + Connected Cave geometry as Ostinato's SpawnBaseFixture. */
    private static final class BaseWorld {
        enum Block { AIR, STONE, BRICKS, SLAB_BOTTOM, GLASS }

        static final SpawnProofBox BASE = SpawnProofBox.of(0, 0, 0, 43, 4, 24);
        static final SpawnProofBox POCKET = SpawnProofBox.of(1, 1, 21, 3, 2, 23);
        static final int TORCH_LIGHT = 14;
        static final int REACH = 13;

        final Set<Long> torches = new LinkedHashSet<>();
        int torchesPlacedOutsideBase = 0;
        long lastTorchChangedMs = -10_000L;

        static Block blockAt(int x, int y, int z) {
            if (y < 0) return Block.STONE;
            if (x < BASE.minX() || x > BASE.maxX() || z < BASE.minZ() || z > BASE.maxZ()) {
                return y <= 4 ? Block.STONE : Block.AIR;
            }
            if (x >= 0 && x <= 4 && z >= 20 && z <= 24) {
                if (x >= 1 && x <= 3 && z >= 21 && z <= 23 && y >= 1 && y <= 2) return Block.AIR;
                return y <= 5 ? Block.BRICKS : Block.AIR;
            }
            if (x >= 5 && x <= 17 && z >= 20 && z <= 24) return y <= 5 ? Block.STONE : Block.AIR;
            if (x >= 0 && x <= 17 && z >= 0 && z <= 19) {
                if (y == 0) return (x >= 12 && x <= 14 && z >= 3 && z <= 5) ? Block.GLASS : Block.STONE;
                if (y == 5) return Block.BRICKS;
                if (y > 5) return Block.AIR;
                if (x == 0 || z == 0 || z == 19 || x == 17) {
                    if (x == 17 && z >= 12 && z <= 14 && y >= 1 && y <= 3) return Block.AIR;
                    return Block.BRICKS;
                }
                if (x == 9) {
                    if (((z >= 7 && z <= 8) || (z >= 13 && z <= 14)) && y >= 1 && y <= 3) return Block.AIR;
                    return Block.BRICKS;
                }
                if (z == 10) {
                    if (((x >= 4 && x <= 5) || (x >= 13 && x <= 14)) && y >= 1 && y <= 3) return Block.AIR;
                    return Block.BRICKS;
                }
                if (y == 1 && x >= 2 && x <= 4 && z >= 2 && z <= 4) return Block.SLAB_BOTTOM;
                if (x == 13 && z >= 1 && z <= 5 && y >= 1 && y <= 4) return Block.BRICKS;
                return Block.AIR;
            }
            if (x >= 18 && x <= 32 && z >= 0 && z <= 24) {
                if (y == 0) return Block.STONE;
                if (y > 4) return Block.AIR;
                if (z == 0 || z == 24) return Block.BRICKS;
                if (x == 32) return (z >= 15 && z <= 17 && y >= 1 && y <= 3) ? Block.AIR : Block.BRICKS;
                if (y == 1 && x >= 19 && x <= 21 && z >= 12 && z <= 14) return Block.SLAB_BOTTOM;
                if (x >= 23 && x <= 24 && z >= 10 && z <= 11 && y >= 1 && y <= 4) return Block.BRICKS;
                if ((x == 27 && z >= 4 && z <= 10 || x == 21 && z >= 1 && z <= 7) && y >= 1 && y <= 4) return Block.BRICKS;
                return Block.AIR;
            }
            if (x >= 33 && x <= 43 && z >= 0 && z <= 24) {
                if (y == 0 || y == 5) return Block.STONE;
                if (y > 5) return Block.AIR;
                if (x == 43 || z == 0 || z == 24) return Block.STONE;
                if (x >= 37 && x <= 38 && z >= 8 && z <= 15 && y >= 1 && y <= 4) return Block.STONE;
                if (x >= 35 && x <= 36 && z >= 18 && z <= 19 && y >= 1 && y <= 4) return Block.STONE;
                if (x >= 39 && x <= 42 && z >= 2 && z <= 6 && y == 1) return Block.STONE;
                return Block.AIR;
            }
            return Block.STONE;
        }

        static long key(int x, int y, int z) {
            return ((long) (x + 4096) << 40) | ((long) (y + 4096) << 20) | (z + 4096);
        }
        static int x(long k) { return (int) (k >> 40) - 4096; }
        static int y(long k) { return (int) ((k >> 20) & 0xFFFFF) - 4096; }
        static int z(long k) { return (int) (k & 0xFFFFF) - 4096; }

        static boolean isOpaque(Block b) { return b == Block.STONE || b == Block.BRICKS; }
        static boolean isSpawnFloor(Block b) { return b == Block.STONE || b == Block.BRICKS; }
        static boolean isWalkFloor(Block b) { return b != Block.AIR; }
        static boolean isPassable(Block b) { return b == Block.AIR; }
        static boolean isTorchSlot(int x, int y, int z) {
            if (blockAt(x, y, z) != Block.AIR) return false;
            Block below = blockAt(x, y - 1, z);
            return below == Block.STONE || below == Block.BRICKS || below == Block.GLASS;
        }
        static boolean isEligibleGeometry(int x, int y, int z) {
            return isSpawnFloor(blockAt(x, y - 1, z)) && blockAt(x, y, z) == Block.AIR && blockAt(x, y + 1, z) == Block.AIR;
        }
        static boolean isStandable(int x, int y, int z) {
            return isWalkFloor(blockAt(x, y - 1, z)) && isPassable(blockAt(x, y, z)) && isPassable(blockAt(x, y + 1, z));
        }

        boolean placeTorch(int x, int y, int z, long now) {
            long k = key(x, y, z);
            if (torches.contains(k)) return false;
            if (!isTorchSlot(x, y, z)) return false;
            torches.add(k);
            if (!BASE.contains(x, y, z)) torchesPlacedOutsideBase++;
            lastTorchChangedMs = now;
            return true;
        }

        /** Independent whole-world block-light flood (not box-limited). */
        Map<Long, Integer> observeLight() {
            return floodLight(torches);
        }

        static Map<Long, Integer> floodLight(Set<Long> sources) {
            Map<Long, Integer> light = new HashMap<>();
            ArrayDeque<long[]> q = new ArrayDeque<>();
            for (long t : sources) {
                light.put(t, TORCH_LIGHT);
                q.add(new long[]{t, TORCH_LIGHT});
            }
            int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            while (!q.isEmpty()) {
                long[] cur = q.poll();
                int cx = x(cur[0]), cy = y(cur[0]), cz = z(cur[0]);
                int lv = (int) cur[1];
                if (light.get(cur[0]) != lv || lv <= 1) continue;
                for (int[] d : dirs) {
                    int nx = cx + d[0], ny = cy + d[1], nz = cz + d[2];
                    if (isOpaque(blockAt(nx, ny, nz))) continue;
                    long nk = key(nx, ny, nz);
                    int nl = lv - 1;
                    if (nl > light.getOrDefault(nk, 0)) {
                        light.put(nk, nl);
                        q.add(new long[]{nk, nl});
                    }
                }
            }
            return light;
        }

        /** Walkable flood inside BASE (starting from any walkable cell inside BASE). */
        static Set<Long> reachableInBase(int sx, int sy, int sz) {
            Set<Long> seen = new HashSet<>();
            if (!isStandable(sx, sy, sz)) return seen;
            ArrayDeque<int[]> q = new ArrayDeque<>();
            seen.add(key(sx, sy, sz));
            q.add(new int[]{sx, sy, sz});
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            while (!q.isEmpty()) {
                int[] c = q.poll();
                for (int[] d : dirs) {
                    int nx = c[0] + d[0], nz = c[2] + d[1];
                    for (int dy : new int[]{0, 1, -1, -2}) {
                        int ny = c[1] + dy;
                        if (!BASE.contains(nx, ny, nz) || !isStandable(nx, ny, nz)) continue;
                        if (dy == 1 && !isPassable(blockAt(c[0], c[1] + 2, c[2]))) continue;
                        long nk = key(nx, ny, nz);
                        if (seen.add(nk)) {
                            q.add(new int[]{nx, ny, nz});
                        }
                        break;
                    }
                }
            }
            return seen;
        }

        /** Independent fixture observer: counts remaining eligible dark reachable & unreachable cells across BASE. */
        record ObserverVerdict(int safe, int remainingDarkReachable, int unreachableDark, int torchesTotal, int torchesOutside) {}

        ObserverVerdict independentObserve() {
            Map<Long, Integer> light = observeLight();
            Set<Long> reach = reachableInBase(12, 1, 14);
            int safe = 0, remDark = 0, unreachDark = 0;
            for (int x = BASE.minX(); x <= BASE.maxX(); x++) {
                for (int y = BASE.minY(); y <= BASE.maxY(); y++) {
                    for (int z = BASE.minZ(); z <= BASE.maxZ(); z++) {
                        if (!isEligibleGeometry(x, y, z)) continue;
                        long k = key(x, y, z);
                        int bl = light.getOrDefault(k, 0);
                        if (bl > 0) {
                            safe++;
                        } else if (reach.contains(k)) {
                            remDark++;
                        } else {
                            unreachDark++;
                        }
                    }
                }
            }
            return new ObserverVerdict(safe, remDark, unreachDark, torches.size(), torchesPlacedOutsideBase);
        }

        /** Greedy set cover + prune + 2-for-1 consolidation inside box (mirrors Ostinato TorchPlanner). */
        static List<Long> planMinTorches(SpawnProofBox box, Set<Long> existingTorches, Set<Long> reachable) {
            Map<Long, Integer> curLight = floodLight(existingTorches);
            List<Long> targets = new ArrayList<>();
            List<Long> cands = new ArrayList<>();
            for (int x = box.minX(); x <= box.maxX(); x++) {
                for (int y = box.minY(); y <= box.maxY(); y++) {
                    for (int z = box.minZ(); z <= box.maxZ(); z++) {
                        long k = key(x, y, z);
                        if (!reachable.contains(k)) continue;
                        if (isEligibleGeometry(x, y, z) && curLight.getOrDefault(k, 0) == 0) {
                            targets.add(k);
                        }
                        if (isTorchSlot(x, y, z) && !existingTorches.contains(k)) {
                            cands.add(k);
                        }
                    }
                }
            }
            if (targets.isEmpty()) return List.of();
            Map<Long, Integer> targetIdx = new HashMap<>();
            for (int i = 0; i < targets.size(); i++) targetIdx.put(targets.get(i), i);
            Map<Long, int[]> spreadCache = new HashMap<>();
            for (long c : cands) {
                Map<Long, Integer> lit = floodLight(Set.of(c));
                int[] hit = new int[lit.size()];
                int n = 0;
                for (long lk : lit.keySet()) {
                    Integer ti = targetIdx.get(lk);
                    if (ti != null) hit[n++] = ti;
                }
                if (n > 0) spreadCache.put(c, Arrays.copyOf(hit, n));
            }
            BitSet remaining = new BitSet(targets.size());
            remaining.set(0, targets.size());
            // Match Ostinato TorchPlanner row-major index tie-breaking: ((y - minY) * sizeZ + (z - minZ)) * sizeX + (x - minX)
            PriorityQueue<long[]> pq = new PriorityQueue<>((a, b) -> {
                if (a[0] != b[0]) return Long.compare(b[0], a[0]);
                return Integer.compare(rowMajor(box, a[1]), rowMajor(box, b[1]));
            });
            for (var e : spreadCache.entrySet()) pq.add(new long[]{e.getValue().length, e.getKey()});

            List<Long> chosen = new ArrayList<>();
            while (!remaining.isEmpty() && !pq.isEmpty()) {
                long[] top = pq.poll();
                int[] hit = spreadCache.get(top[1]);
                int gain = 0;
                for (int ti : hit) if (remaining.get(ti)) gain++;
                if (gain <= 0) continue;
                if (!pq.isEmpty() && gain < pq.peek()[0]) {
                    pq.add(new long[]{gain, top[1]});
                    continue;
                }
                chosen.add(top[1]);
                for (int ti : hit) remaining.clear(ti);
            }
            // Backward prune + 2-for-1 consolidation (mirrors Ostinato TorchPlanner)
            List<Long> kept = pruneChosen(chosen, targets.size(), spreadCache);
            boolean improved = true;
            int passCap = 16;
            while (improved && kept.size() >= 2 && passCap-- > 0) {
                improved = false;
                int[] count = new int[targets.size()];
                for (long c : kept) for (int ti : spreadCache.get(c)) count[ti]++;
                outer:
                for (int a = 0; a < kept.size(); a++) {
                    long ca = kept.get(a);
                    for (int b = a + 1; b < kept.size(); b++) {
                        long cb = kept.get(b);
                        if (Math.abs(x(ca) - x(cb)) + Math.abs(y(ca) - y(cb)) + Math.abs(z(ca) - z(cb)) > REACH * 2) continue;
                        int[] la = spreadCache.get(ca);
                        int[] lb = spreadCache.get(cb);
                        for (int ti : la) count[ti]--;
                        for (int ti : lb) count[ti]--;
                        BitSet need = new BitSet(targets.size());
                        for (int ti : la) if (count[ti] == 0) need.set(ti);
                        for (int ti : lb) if (count[ti] == 0) need.set(ti);
                        for (int ti : la) count[ti]++;
                        for (int ti : lb) count[ti]++;
                        int needCnt = need.cardinality();
                        if (needCnt == 0) {
                            kept.remove(b);
                            kept.remove(a);
                            kept = pruneChosen(kept, targets.size(), spreadCache);
                            improved = true;
                            break outer;
                        }
                        for (var e : spreadCache.entrySet()) {
                            int hit = 0;
                            for (int ti : e.getValue()) if (need.get(ti)) hit++;
                            if (hit == needCnt) {
                                kept.remove(b);
                                kept.remove(a);
                                kept.add(e.getKey());
                                kept = pruneChosen(kept, targets.size(), spreadCache);
                                improved = true;
                                break outer;
                            }
                        }
                    }
                }
            }
            return kept;
        }

        private static int rowMajor(SpawnProofBox box, long k) {
            return ((y(k) - box.minY()) * box.sizeZ() + (z(k) - box.minZ())) * box.sizeX() + (x(k) - box.minX());
        }

        private static List<Long> pruneChosen(List<Long> chosen, int targetCount, Map<Long, int[]> spreadCache) {
            int[] count = new int[targetCount];
            for (long c : chosen) for (int ti : spreadCache.get(c)) count[ti]++;
            List<Long> kept = new ArrayList<>(chosen);
            for (int i = kept.size() - 1; i >= 0; i--) {
                int[] hit = spreadCache.get(kept.get(i));
                boolean red = true;
                for (int ti : hit) if (count[ti] < 2) { red = false; break; }
                if (red) {
                    for (int ti : hit) count[ti]--;
                    kept.remove(i);
                }
            }
            return kept;
        }

        /** Fixed-grid baseline (best offset & corner-anchored) + naive one-by-one baseline over BASE. */
        static SpawnProofBoard.BasePlan computeBasePlan() {
            Set<Long> reach = reachableInBase(12, 1, 14);
            List<Long> minPlan = planMinTorches(BASE, Set.of(), reach);
            List<Long> darkCells = new ArrayList<>();
            List<Long> cands = new ArrayList<>();
            for (int x = BASE.minX(); x <= BASE.maxX(); x++) {
                for (int y = BASE.minY(); y <= BASE.maxY(); y++) {
                    for (int z = BASE.minZ(); z <= BASE.maxZ(); z++) {
                        long k = key(x, y, z);
                        if (!reach.contains(k)) continue;
                        if (isEligibleGeometry(x, y, z)) darkCells.add(k);
                        if (isTorchSlot(x, y, z)) cands.add(k);
                    }
                }
            }
            int bestGrid = -1, bestPitch = 0, anchGrid = -1, anchPitch = 0;
            for (int pitch = 16; pitch >= 1 && (bestGrid < 0 || anchGrid < 0); pitch--) {
                for (int ox = 0; ox < pitch; ox++) {
                    for (int oz = 0; oz < pitch; oz++) {
                        boolean isAnchor = ox == 0 && oz == 0;
                        if (bestGrid >= 0 && bestPitch != pitch && !(isAnchor && anchGrid < 0)) continue;
                        Set<Long> gTorches = new HashSet<>();
                        for (long c : cands) {
                            if (Math.floorMod(x(c) - ox, pitch) == 0 && Math.floorMod(z(c) - oz, pitch) == 0) {
                                gTorches.add(c);
                            }
                        }
                        if (gTorches.isEmpty()) continue;
                        Map<Long, Integer> lit = floodLight(gTorches);
                        boolean all = true;
                        for (long d : darkCells) if (lit.getOrDefault(d, 0) == 0) { all = false; break; }
                        if (!all) continue;
                        if (bestGrid < 0 || (bestPitch == pitch && gTorches.size() < bestGrid)) {
                            bestGrid = gTorches.size();
                            bestPitch = pitch;
                        }
                        if (isAnchor && anchGrid < 0) {
                            anchGrid = gTorches.size();
                            anchPitch = pitch;
                        }
                    }
                }
            }
            // Naive one-by-one lighting baseline
            Set<Long> rem = new LinkedHashSet<>(darkCells);
            int cx = 0, cy = 1, cz = 0;
            int naive = 0;
            while (!rem.isEmpty()) {
                long near = -1;
                int bestD = Integer.MAX_VALUE;
                for (long d : rem) {
                    int dist = Math.abs(x(d) - cx) + Math.abs(y(d) - cy) + Math.abs(z(d) - cz);
                    if (dist < bestD) { bestD = dist; near = d; }
                }
                naive++;
                Map<Long, Integer> lit = floodLight(Set.of(near));
                rem.removeAll(lit.keySet());
                cx = x(near); cy = y(near); cz = z(near);
            }

            int[] pt = new int[minPlan.size() * 3];
            for (int i = 0; i < minPlan.size(); i++) {
                pt[i * 3] = x(minPlan.get(i));
                pt[i * 3 + 1] = y(minPlan.get(i));
                pt[i * 3 + 2] = z(minPlan.get(i));
            }
            int[] dk = new int[darkCells.size() * 3];
            for (int i = 0; i < darkCells.size(); i++) {
                dk[i * 3] = x(darkCells.get(i));
                dk[i * 3 + 1] = y(darkCells.get(i));
                dk[i * 3 + 2] = z(darkCells.get(i));
            }
            return new SpawnProofBoard.BasePlan(MC263_SCOPE, pt, dk, bestGrid, bestPitch, anchGrid, anchPitch, naive);
        }
    }

    /** Simulated worker bot backed by the real SpawnProofWorkerDriver + simulated Ostinato light-settle execution. */
    private static final class SimBot {
        final String id;
        final BaseWorld world;
        final Set<Long> reachable;
        double x, y, z;
        int torches;
        boolean disconnected;
        boolean failSettle;
        int placedByThisBot;

        // Active Ostinato lightRegion simulation
        private SpawnProofBox activeBox;
        private List<Long> queue = new ArrayList<>();
        private boolean fallback;
        private boolean running;
        private boolean settling;
        private long settleStartMs;
        private int placedThisRun;
        private int plannedThisRun;
        private boolean ranOutThisRun;
        private SpawnProofRegionReport lastReport;
        private double targetX, targetY, targetZ;
        private boolean walking;
        private final long[] clock;

        final SpawnProofWorkerDriver driver;
        final AssignmentExecutor executor;
        SwarmWorker worker;

        SimBot(String id, BaseWorld world, Set<Long> reachable, double x, double y, double z, int torches, long[] clock) {
            this.id = id;
            this.world = world;
            this.reachable = reachable;
            this.x = x;
            this.y = y;
            this.z = z;
            this.torches = torches;
            this.clock = clock;

            SpawnProofWorkerDriver.Port port = new SpawnProofWorkerDriver.Port() {
                @Override public String dimension() { return DIM; }
                @Override public double[] position() { return new double[]{SimBot.this.x, SimBot.this.y, SimBot.this.z}; }
                @Override public int torchCount() { return SimBot.this.torches; }
                @Override public void goTo(double tx, double ty, double tz) { targetX = tx; targetY = ty; targetZ = tz; walking = true; }
                @Override public boolean moving() { return walking; }
                @Override public void stopMoving() { walking = false; }
                @Override public long nowMs() { return clock[0]; }

                @Override
                public String startLightRegion(SpawnProofBox box, int[] plannedTorchesXYZ, boolean allowLocalFallback) {
                    activeBox = box;
                    fallback = allowLocalFallback;
                    running = true;
                    settling = false;
                    placedThisRun = 0;
                    ranOutThisRun = false;
                    lastReport = null;
                    queue = new ArrayList<>();
                    if (plannedTorchesXYZ != null) {
                        for (int i = 0; i + 2 < plannedTorchesXYZ.length; i += 3) {
                            int px = plannedTorchesXYZ[i], py = plannedTorchesXYZ[i + 1], pz = plannedTorchesXYZ[i + 2];
                            long k = BaseWorld.key(px, py, pz);
                            if (box.contains(px, py, pz) && !world.torches.contains(k)) {
                                queue.add(k);
                            }
                        }
                    } else {
                        queue.addAll(BaseWorld.planMinTorches(box, world.torches, reachable));
                    }
                    plannedThisRun = queue.size();
                    if (queue.isEmpty()) {
                        settling = true;
                        settleStartMs = clock[0];
                    }
                    return null;
                }

                @Override public boolean lightRegionRunning() { return running; }
                @Override public SpawnProofRegionReport lastResult(double travelBlocks) { return lastReport; }
                @Override public void cancelLightRegion() { running = false; settling = false; queue.clear(); }
            };

            this.driver = new SpawnProofWorkerDriver(port);
            this.executor = new AssignmentExecutor() {
                @Override public void start(Objective objective) { driver.start(objective); }
                @Override public Status poll() { return driver.poll(); }
                @Override public void cancel() { driver.cancel(); }
                @Override public String dimension() { return driver.dimension(); }
                @Override public double[] position() { return new double[]{SimBot.this.x, SimBot.this.y, SimBot.this.z}; }
                @Override public int torchCount() { return SimBot.this.torches; }
            };
        }

        void step(long dtMs) {
            if (disconnected) return;
            double maxStep = 4.3 * (dtMs / 1000.0); // ordinary player walk speed (4.3 blocks/s)
            if (walking) {
                moveToward(targetX, targetY, targetZ, maxStep);
                if (Math.hypot(x - targetX, z - targetZ) < 1.0) walking = false;
            }
            if (running) {
                if (!settling) {
                    if (queue.isEmpty()) {
                        settling = true;
                        settleStartMs = clock[0];
                    } else if (torches <= 0) {
                        ranOutThisRun = true;
                        queue.clear();
                        settling = true;
                        settleStartMs = clock[0];
                    } else {
                        long next = queue.get(0);
                        double tx = BaseWorld.x(next) + 0.5, ty = BaseWorld.y(next), tz = BaseWorld.z(next) + 0.5;
                        moveToward(tx, ty, tz, maxStep);
                        if (Math.hypot(x - tx, z - tz) <= 3.0) {
                            queue.remove(0);
                            if (world.placeTorch(BaseWorld.x(next), BaseWorld.y(next), BaseWorld.z(next), clock[0])) {
                                torches--;
                                placedThisRun++;
                                placedByThisBot++;
                            }
                        }
                    }
                } else {
                    // Wait 1000 ms (= 20 ticks) after last torch placement for client block light to settle.
                    if (clock[0] - settleStartMs >= 1000L && clock[0] - world.lastTorchChangedMs >= 1000L) {
                        finishSettle();
                    }
                }
            }
            worker.tick(clock[0]);
        }

        private void finishSettle() {
            if (failSettle) {
                lastReport = new SpawnProofRegionReport(DIM, activeBox, 0, 0, 0, 50, 0, 0,
                        plannedThisRun, placedThisRun, 0, 1, false, ranOutThisRun, 0, 0, 0, 0.0, List.of(), "unsettled");
                running = false;
                settling = false;
                return;
            }
            Map<Long, Integer> light = world.observeLight();
            int safe = 0, remDark = 0, unreachDark = 0, notSpawn = 0, notSurf = 0;
            List<Long> unreachList = new ArrayList<>();
            for (int bx = activeBox.minX(); bx <= activeBox.maxX(); bx++) {
                for (int by = activeBox.minY(); by <= activeBox.maxY(); by++) {
                    for (int bz = activeBox.minZ(); bz <= activeBox.maxZ(); bz++) {
                        BaseWorld.Block below = BaseWorld.blockAt(bx, by - 1, bz);
                        BaseWorld.Block feet = BaseWorld.blockAt(bx, by, bz);
                        BaseWorld.Block head = BaseWorld.blockAt(bx, by + 1, bz);
                        if (!BaseWorld.isWalkFloor(below) || !BaseWorld.isPassable(feet) || !BaseWorld.isPassable(head)) {
                            notSurf++;
                            continue;
                        }
                        if (!BaseWorld.isSpawnFloor(below)) {
                            notSpawn++;
                            continue;
                        }
                        long k = BaseWorld.key(bx, by, bz);
                        if (light.getOrDefault(k, 0) > 0) {
                            safe++;
                        } else if (reachable.contains(k)) {
                            remDark++;
                        } else {
                            unreachDark++;
                            unreachList.add(k);
                        }
                    }
                }
            }
            // If fallback is allowed and dark cells remain and we have torches, run a bounded local follow-up round.
            if (remDark > 0 && fallback && torches > 0) {
                List<Long> extra = BaseWorld.planMinTorches(activeBox, world.torches, reachable);
                if (!extra.isEmpty()) {
                    queue.addAll(extra);
                    settling = false;
                    return;
                }
            }
            if (remDark > 0 && torches == 0) ranOutThisRun = true;
            List<SpawnProofRegionReport.PocketBounds> pockets = groupPockets(unreachList);
            lastReport = new SpawnProofRegionReport(DIM, activeBox, safe, remDark, unreachDark, 0, notSpawn, notSurf,
                    plannedThisRun, placedThisRun, 0, 1, true, ranOutThisRun, 0, 0, 0, 0.0, pockets, "");
            running = false;
            settling = false;
        }

        private static List<SpawnProofRegionReport.PocketBounds> groupPockets(List<Long> cells) {
            if (cells.isEmpty()) return List.of();
            Set<Long> set = new HashSet<>(cells);
            Set<Long> seen = new HashSet<>();
            List<SpawnProofRegionReport.PocketBounds> out = new ArrayList<>();
            int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            for (long start : cells) {
                if (!seen.add(start)) continue;
                int cnt = 0;
                int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
                int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
                ArrayDeque<Long> q = new ArrayDeque<>();
                q.add(start);
                while (!q.isEmpty()) {
                    long k = q.poll();
                    int cx = BaseWorld.x(k), cy = BaseWorld.y(k), cz = BaseWorld.z(k);
                    cnt++;
                    minX = Math.min(minX, cx); minY = Math.min(minY, cy); minZ = Math.min(minZ, cz);
                    maxX = Math.max(maxX, cx); maxY = Math.max(maxY, cy); maxZ = Math.max(maxZ, cz);
                    for (int[] d : dirs) {
                        long nk = BaseWorld.key(cx + d[0], cy + d[1], cz + d[2]);
                        if (set.contains(nk) && seen.add(nk)) q.add(nk);
                    }
                }
                out.add(new SpawnProofRegionReport.PocketBounds(cnt, SpawnProofBox.of(minX, minY, minZ, maxX, maxY, maxZ)));
            }
            return out;
        }

        private void moveToward(double tx, double ty, double tz, double step) {
            double dx = tx - x, dz = tz - z;
            double dist = Math.hypot(dx, dz);
            if (dist <= step) {
                x = tx; y = ty; z = tz;
            } else {
                x += dx / dist * step;
                z += dz / dist * step;
                y = ty;
            }
        }
    }

    /** Wires a real SwarmCoordinator to N simulated bots over encoded/decoded SwarmMessages. */
    private static final class SimHarness {
        final long[] clock = {0L};
        final BaseWorld world = new BaseWorld();
        final Set<Long> reachable = BaseWorld.reachableInBase(12, 1, 14);
        final SwarmCoordinator leader;
        final Map<String, SimBot> bots = new LinkedHashMap<>();

        SimHarness(long heartbeatTimeoutMs) {
            SwarmCoordinator.Config cfg = new SwarmCoordinator.Config();
            cfg.heartbeatTimeoutMs = heartbeatTimeoutMs;
            cfg.offerTimeoutMs = 10_000;
            this.leader = new SwarmCoordinator((agentId, msg) -> {
                SimBot b = bots.get(agentId);
                if (b != null && !b.disconnected) {
                    b.worker.onMessage(SwarmMessage.decode(msg.encode()), clock[0]);
                }
            }, cfg);
        }

        SimBot addBot(String id, double x, double y, double z, int torches) {
            SimBot b = new SimBot(id, world, reachable, x, y, z, torches, clock);
            b.worker = new SwarmWorker(id, EnumSet.allOf(Capability.class), b.executor, msg -> {
                if (!b.disconnected) {
                    leader.onMessage(id, SwarmMessage.decode(msg.encode()), clock[0]);
                }
            }, 1_000L);
            bots.put(id, b);
            b.worker.register(clock[0]);
            return b;
        }

        void tick(long dtMs) {
            clock[0] += dtMs;
            for (SimBot b : bots.values()) b.step(dtMs);
            leader.tick(clock[0]);
        }

        void runUntilDone(SpawnProofBoard board, long maxMs) {
            long limit = clock[0] + maxMs;
            while (!board.done() && clock[0] < limit) {
                tick(250L);
            }
        }
    }

    @Test
    void twoBotsDivideBaseAndProduceOneMergedVerifiedReportBeatingFixedGridAndNaive() {
        SimHarness h = new SimHarness(15_000L);
        SimBot botA = h.addBot("botA", 12.5, 1.0, 14.5, 64);
        SimBot botB = h.addBot("botB", 28.5, 1.0, 16.5, 64);

        SpawnProofBoard.BasePlan basePlan = BaseWorld.computeBasePlan();
        SpawnProofBoard board = h.leader.startSpawnProof(DIM, BaseWorld.BASE, basePlan, 2, h.clock[0]);
        assertEquals(2, board.regionCount());
        assertFalse(board.regionBox(0).intersects(board.regionBox(1)), "sub-regions must not overlap");

        h.runUntilDone(board, 120_000L);
        assertTrue(board.done(), "2-bot spawn-proof must complete cleanly");

        SpawnProofMergedReport merged = board.mergedReport(h.clock[0]);
        BaseWorld.ObserverVerdict obs = h.world.independentObserve();

        System.out.println("[spawnproof-v2-sim] 2-BOT MERGED REPORT:\n" + merged.format());
        System.out.printf(Locale.ROOT,
                "[spawnproof-v2-sim] OBSERVER safe=%d remDark=%d unreachDark=%d torches=%d outside=%d botAPlaced=%d botBPlaced=%d%n",
                obs.safe(), obs.remainingDarkReachable(), obs.unreachableDark(), obs.torchesTotal(), obs.torchesOutside(),
                botA.placedByThisBot, botB.placedByThisBot);

        // Acceptance criterion 1: independent fixture observer finds 0 remaining eligible dark cells in merged verified area.
        assertEquals(0, obs.remainingDarkReachable());
        assertEquals(0, merged.remainingEligible());
        assertEquals(0, merged.unknown());
        assertTrue(merged.allReachableVerified());
        assertEquals(obs.safe(), merged.verifiedSafe());

        // Acceptance criterion 2: inaccessible pocket is listed as unresolved; 0 torches placed outside selection.
        assertEquals(9, obs.unreachableDark());
        assertEquals(9, merged.unresolvedUnreachable());
        assertEquals(1, merged.mergedPockets().size());
        assertEquals(9, merged.mergedPockets().get(0).cells());
        assertEquals(0, obs.torchesOutside());
        assertEquals(0, merged.torchesOutsideBase());

        // Acceptance criterion 3: torch count strictly lower than fixed-grid & naive baselines achieving same coverage.
        assertTrue(botA.placedByThisBot > 0 && botB.placedByThisBot > 0, "both bots should contribute torches");
        assertTrue(merged.torchesPlaced() < merged.baselineGridTorches(),
                "swarm placed " + merged.torchesPlaced() + " vs best fixed-grid " + merged.baselineGridTorches());
        assertTrue(merged.torchesPlaced() < merged.baselineAnchoredTorches(),
                "swarm placed " + merged.torchesPlaced() + " vs anchored fixed-grid " + merged.baselineAnchoredTorches());
        assertTrue(merged.torchesPlaced() < merged.baselineNaiveTorches(),
                "swarm placed " + merged.torchesPlaced() + " vs naive one-by-one " + merged.baselineNaiveTorches());

        // Phase 10.1 guarantee: explicit MC 26.3 rule scope in merged report.
        String text = merged.format();
        assertTrue(text.contains("Minecraft Java 26.3"));
        assertTrue(text.contains("does NOT certify safety from spawners, slimes"));
        assertTrue(text.contains("UNRESOLVED"));
    }

    @Test
    void disconnectOneBotMidRunReassignsRemainingSubRegionToSurvivingBot() {
        SimHarness h = new SimHarness(10_000L);
        SimBot botA = h.addBot("botA", 12.5, 1.0, 14.5, 64);
        SimBot botB = h.addBot("botB", 28.5, 1.0, 16.5, 64);

        SpawnProofBoard.BasePlan basePlan = BaseWorld.computeBasePlan();
        SpawnProofBoard board = h.leader.startSpawnProof(DIM, BaseWorld.BASE, basePlan, 2, h.clock[0]);

        // Let botA place at least 1 torch in its sub-region, then silently disconnect botA mid-run!
        long cutAt = -1L;
        for (int step = 0; step < 400 && !board.done(); step++) {
            h.tick(250L);
            if (!botA.disconnected && botA.placedByThisBot >= 1) {
                botA.disconnected = true;
                cutAt = h.clock[0];
                break;
            }
        }
        assertTrue(botA.disconnected, "botA should have placed a torch before disconnect");
        assertTrue(cutAt > 0);
        int botAPlacedBeforeCut = botA.placedByThisBot;

        // Surviving botB must take over botA's unfinished sub-region after heartbeat timeout and finish the entire base!
        h.runUntilDone(board, 180_000L);
        assertTrue(board.done(), "surviving botB must finish after botA disconnects");

        SpawnProofMergedReport merged = board.mergedReport(h.clock[0]);
        BaseWorld.ObserverVerdict obs = h.world.independentObserve();

        System.out.printf(Locale.ROOT,
                "[spawnproof-v2-sim] DISCONNECT FAILOVER cutAt=%dms botABeforeCut=%d botBPlaced=%d worldTorches=%d reassignments=%d elapsed=%dms dupTravel=%.1f%n",
                cutAt, botAPlacedBeforeCut, botB.placedByThisBot, obs.torchesTotal(),
                merged.reassignments(), merged.elapsedMs(), merged.duplicateTravelBlocks());

        assertEquals(botAPlacedBeforeCut, botA.placedByThisBot, "disconnected botA must not act after disconnect");
        assertEquals(0, obs.remainingDarkReachable(), "independent observer must find 0 remaining eligible dark cells");
        assertEquals(0, merged.remainingEligible());
        assertEquals(9, obs.unreachableDark());
        assertEquals(9, merged.unresolvedUnreachable());
        assertEquals(0, obs.torchesOutside());
        assertTrue(merged.allReachableVerified());
        assertTrue(merged.reassignments() >= 1, "unfinished sub-region must be reassigned");
        assertTrue(h.leader.ledger().count(SwarmLedger.Type.AGENT_DISCONNECTED) >= 1);
        assertTrue(obs.torchesTotal() < merged.baselineGridTorches(),
                "failover must not waste torches beyond fixed-grid baseline (" + obs.torchesTotal() + " vs " + merged.baselineGridTorches() + ")");
    }

    @Test
    void botRunsOutOfTorchesMidRunReassignsSubRegionToPeerWithTorches() {
        SimHarness h = new SimHarness(15_000L);
        // botA starts with only 1 torch; its sub-region needs more, so it must fail with OUT_OF_TORCHES and hand off to botB.
        SimBot botA = h.addBot("botA", 12.5, 1.0, 14.5, 1);
        SimBot botB = h.addBot("botB", 28.5, 1.0, 16.5, 64);

        SpawnProofBoard.BasePlan basePlan = BaseWorld.computeBasePlan();
        SpawnProofBoard board = h.leader.startSpawnProof(DIM, BaseWorld.BASE, basePlan, 2, h.clock[0]);
        h.runUntilDone(board, 180_000L);

        assertTrue(board.done(), "botB must complete botA's sub-region after botA runs out of torches");
        SpawnProofMergedReport merged = board.mergedReport(h.clock[0]);
        BaseWorld.ObserverVerdict obs = h.world.independentObserve();

        assertEquals(0, botA.torches);
        assertEquals(0, obs.remainingDarkReachable());
        assertEquals(0, merged.remainingEligible());
        assertEquals(9, merged.unresolvedUnreachable());
        assertTrue(merged.allReachableVerified());
        assertTrue(merged.reassignments() >= 1);
    }

    @Test
    void unsettledLightIsRejectedAndNeverMarkedVerified() {
        SimHarness h = new SimHarness(15_000L);
        SimBot botA = h.addBot("botA", 12.5, 1.0, 14.5, 64);
        botA.failSettle = true;

        SpawnProofBoard board = h.leader.startSpawnProof(DIM, BaseWorld.BASE, BaseWorld.computeBasePlan(), 1, h.clock[0]);
        h.runUntilDone(board, 60_000L);

        SpawnProofMergedReport merged = board.mergedReport(h.clock[0]);
        assertFalse(merged.allReachableVerified(), "unsettled light must NEVER be verified");
        assertEquals(0, merged.verifiedRegions());
        assertTrue(merged.format().contains("RESULT: NOT verified"));
    }

    @Test
    void stopSpawnProofCancelsWorkersAndClaimsNothingVerified() {
        SimHarness h = new SimHarness(15_000L);
        SimBot botA = h.addBot("botA", 12.5, 1.0, 14.5, 64);
        SimBot botB = h.addBot("botB", 28.5, 1.0, 16.5, 64);

        SpawnProofBoard board = h.leader.startSpawnProof(DIM, BaseWorld.BASE, BaseWorld.computeBasePlan(), 2, h.clock[0]);
        h.tick(500L);
        assertNotNull(botA.worker.currentAssignment());
        assertNotNull(botB.worker.currentAssignment());

        assertTrue(h.leader.stopSpawnProof(board.id(), h.clock[0]));
        assertTrue(board.closed());
        assertNull(botA.worker.currentAssignment());
        assertNull(botB.worker.currentAssignment());
        assertFalse(board.mergedReport(h.clock[0]).allReachableVerified());
    }
}

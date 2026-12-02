package adris.altoclef.swarm.spawnproof;

import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic spatial partitioner that cuts a base selection into strictly non-overlapping, jointly exhaustive
 * 3D sub-regions for multi-bot spawn-proofing.
 * <p>
 * Balances workload across sub-regions (using base-wide planned torches when available, falling back to dark cells
 * or horizontal footprint) while preferring split planes that minimize cross-seam torch spillover. Every base-wide
 * planned torch is assigned to the unique sub-region containing its coordinates.
 */
public final class SpawnProofPartitioner {

    /** Minimum horizontal width/depth (blocks) of a split sub-region unless the base itself is smaller. */
    public static final int MIN_SIDE = 4;
    /** Torch reach radius (light 14 -> 1 across 13 open air steps) used to detect cross-seam light spillover. */
    public static final int TORCH_REACH = 13;
    public static final int MAX_PARTS = 16;

    public record Partition(List<SpawnProofBox> boxes, List<int[]> plannedTorchesPerRegion, int crossSeamTorches) {
    }

    private SpawnProofPartitioner() {
    }

    /**
     * Partitions {@code base} into up to {@code desiredParts} non-overlapping sub-regions covering every cell of
     * {@code base}. Any planned torches outside {@code base} are ignored.
     */
    public static Partition partition(SpawnProofBox base, int desiredParts, int[] plannedTorchesXYZ, int[] darkCellsXYZ) {
        if (base == null) throw new IllegalArgumentException("base box required");
        int parts = Math.max(1, Math.min(MAX_PARTS, desiredParts));
        int[] torches = filterInside(base, plannedTorchesXYZ);
        int[] dark = filterInside(base, darkCellsXYZ);

        List<SpawnProofBox> boxes = new ArrayList<>();
        splitRecursive(base, parts, torches, dark, boxes);

        // Assign each base-wide planned torch to its unique owning sub-region.
        List<List<Integer>> perRegion = new ArrayList<>(boxes.size());
        for (int i = 0; i < boxes.size(); i++) perRegion.add(new ArrayList<>());
        int crossSeam = 0;
        for (int i = 0; i + 2 < torches.length; i += 3) {
            int tx = torches[i], ty = torches[i + 1], tz = torches[i + 2];
            int owner = -1;
            for (int r = 0; r < boxes.size(); r++) {
                if (boxes.get(r).contains(tx, ty, tz)) {
                    owner = r;
                    break;
                }
            }
            if (owner >= 0) {
                List<Integer> list = perRegion.get(owner);
                list.add(tx);
                list.add(ty);
                list.add(tz);
                // Check if this torch can shine across a sub-region seam into another sub-region.
                if (boxes.size() > 1 && shinesAcrossSeam(boxes.get(owner), boxes, owner, tx, ty, tz)) {
                    crossSeam++;
                }
            }
        }
        List<int[]> arrays = new ArrayList<>(boxes.size());
        for (List<Integer> list : perRegion) {
            int[] arr = new int[list.size()];
            for (int i = 0; i < arr.length; i++) arr[i] = list.get(i);
            arrays.add(arr);
        }
        return new Partition(List.copyOf(boxes), List.copyOf(arrays), crossSeam);
    }

    private static boolean shinesAcrossSeam(SpawnProofBox own, List<SpawnProofBox> all, int ownerIdx, int tx, int ty, int tz) {
        for (int r = 0; r < all.size(); r++) {
            if (r == ownerIdx) continue;
            if (all.get(r).distanceTo(tx + 0.5, ty + 0.5, tz + 0.5) <= TORCH_REACH) {
                return true;
            }
        }
        return false;
    }

    private static void splitRecursive(SpawnProofBox box, int parts, int[] torches, int[] dark, List<SpawnProofBox> out) {
        if (parts <= 1) {
            out.add(box);
            return;
        }
        boolean canX = box.sizeX() >= MIN_SIDE * 2;
        boolean canZ = box.sizeZ() >= MIN_SIDE * 2;
        if (!canX && !canZ) {
            out.add(box);
            return;
        }
        int leftParts = parts / 2;
        int rightParts = parts - leftParts;
        double targetFrac = (double) leftParts / parts;

        int[] localTorches = filterInside(box, torches);
        int[] localDark = filterInside(box, dark);
        int totalTorches = localTorches.length / 3;
        int totalDark = localDark.length / 3;

        boolean bestIsX = true;
        int bestSplit = box.minX() + box.sizeX() / 2 - 1;
        double bestScore = Double.POSITIVE_INFINITY;

        if (canX) {
            for (int s = box.minX() + MIN_SIDE - 1; s <= box.maxX() - MIN_SIDE; s++) {
                double sc = splitScore(box, true, s, targetFrac, localTorches, totalTorches, localDark, totalDark);
                if (sc < bestScore) {
                    bestScore = sc;
                    bestIsX = true;
                    bestSplit = s;
                }
            }
        }
        if (canZ) {
            for (int s = box.minZ() + MIN_SIDE - 1; s <= box.maxZ() - MIN_SIDE; s++) {
                double sc = splitScore(box, false, s, targetFrac, localTorches, totalTorches, localDark, totalDark);
                if (sc < bestScore) {
                    bestScore = sc;
                    bestIsX = false;
                    bestSplit = s;
                }
            }
        }

        SpawnProofBox left;
        SpawnProofBox right;
        if (bestIsX) {
            left = new SpawnProofBox(box.minX(), box.minY(), box.minZ(), bestSplit, box.maxY(), box.maxZ());
            right = new SpawnProofBox(bestSplit + 1, box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        } else {
            left = new SpawnProofBox(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), bestSplit);
            right = new SpawnProofBox(box.minX(), box.minY(), bestSplit + 1, box.maxX(), box.maxY(), box.maxZ());
        }
        splitRecursive(left, leftParts, localTorches, localDark, out);
        splitRecursive(right, rightParts, localTorches, localDark, out);
    }

    private static double splitScore(SpawnProofBox box, boolean alongX, int splitCoord, double targetFrac,
                                     int[] torches, int totalTorches, int[] dark, int totalDark) {
        double leftFrac;
        if (totalTorches >= 2) {
            int left = 0;
            for (int i = 0; i + 2 < torches.length; i += 3) {
                int c = alongX ? torches[i] : torches[i + 2];
                if (c <= splitCoord) left++;
            }
            leftFrac = (double) left / totalTorches;
        } else if (totalDark >= 2) {
            int left = 0;
            for (int i = 0; i + 2 < dark.length; i += 3) {
                int c = alongX ? dark[i] : dark[i + 2];
                if (c <= splitCoord) left++;
            }
            leftFrac = (double) left / totalDark;
        } else {
            int span = alongX ? box.sizeX() : box.sizeZ();
            int start = alongX ? box.minX() : box.minZ();
            leftFrac = (double) (splitCoord - start + 1) / span;
        }
        double imbalance = Math.abs(leftFrac - targetFrac);

        // Mildly prefer splitting the longer horizontal axis for compact, low-perimeter sub-regions.
        double aspectPenalty = 0.0;
        if (alongX && box.sizeZ() > box.sizeX()) {
            aspectPenalty = 0.08 * (double) (box.sizeZ() - box.sizeX()) / Math.max(1, box.sizeZ());
        } else if (!alongX && box.sizeX() > box.sizeZ()) {
            aspectPenalty = 0.08 * (double) (box.sizeX() - box.sizeZ()) / Math.max(1, box.sizeX());
        }

        // Mildly prefer split planes with fewer planned torches right near the seam.
        double seamPenalty = 0.0;
        if (totalTorches > 0) {
            int near = 0;
            for (int i = 0; i + 2 < torches.length; i += 3) {
                int c = alongX ? torches[i] : torches[i + 2];
                int d = c <= splitCoord ? (splitCoord - c + 1) : (c - splitCoord);
                if (d <= TORCH_REACH) near++;
            }
            seamPenalty = 0.12 * ((double) near / totalTorches);
        }

        // Also keep geometric balance as a tie-breaker so neither half is unnecessarily sliver-thin.
        int span = alongX ? box.sizeX() : box.sizeZ();
        int start = alongX ? box.minX() : box.minZ();
        double geomImbalance = Math.abs(((double) (splitCoord - start + 1) / span) - targetFrac);

        return imbalance * 2.0 + seamPenalty + aspectPenalty + geomImbalance * 0.25;
    }

    private static int[] filterInside(SpawnProofBox box, int[] xyz) {
        if (xyz == null || xyz.length < 3) return new int[0];
        int count = 0;
        for (int i = 0; i + 2 < xyz.length; i += 3) {
            if (box.contains(xyz[i], xyz[i + 1], xyz[i + 2])) count++;
        }
        if (count == 0) return new int[0];
        int[] out = new int[count * 3];
        int p = 0;
        for (int i = 0; i + 2 < xyz.length; i += 3) {
            if (box.contains(xyz[i], xyz[i + 1], xyz[i + 2])) {
                out[p++] = xyz[i];
                out[p++] = xyz[i + 1];
                out[p++] = xyz[i + 2];
            }
        }
        return out;
    }
}

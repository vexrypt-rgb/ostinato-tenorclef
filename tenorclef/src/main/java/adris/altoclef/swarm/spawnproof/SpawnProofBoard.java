package adris.altoclef.swarm.spawnproof;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Leader-side state for one multi-bot spawn-proofing job (parallels Phase 9.1's {@code SurveyBoard}).
 * Tracks non-overlapping sub-region leases, partial progress across bot disconnects / out-of-torches failover,
 * cross-seam re-verification, duplicate travel, and produces one merged verification report.
 * <p>
 * Not thread-safe on its own; {@code SwarmCoordinator} serialises every call.
 */
public final class SpawnProofBoard {

    public enum RegionState { OPEN, LEASED, AWAITING_PEER, VERIFIED, INCOMPLETE }

    /** Base-wide pre-survey plan & baseline metrics captured before partitioning. */
    public record BasePlan(
            String ruleScope,
            int[] plannedTorchesXYZ,
            int[] darkReachableXYZ,
            int baselineGridTorches,
            int baselineGridPitch,
            int baselineAnchoredTorches,
            int baselineAnchoredPitch,
            int baselineNaiveTorches
    ) {
        public static BasePlan empty(String ruleScope) {
            return new BasePlan(ruleScope, null, null, -1, 0, -1, 0, -1);
        }
    }

    private static final class Region {
        final int id;
        final SpawnProofBox box;
        final int[] plannedTorchesXYZ;
        RegionState state = RegionState.OPEN;
        String holder;
        String lastHolder;
        long claimedAtMs;
        long lastProgressMs;
        boolean hasPos;
        double lx, lz;
        int attempts;
        int reassignments;
        boolean needsFollowUp;
        boolean offeredFallback;
        int cumulativeTorchesPlaced;
        int cumulativeDugBlocks;
        int cumulativeProtectedAttempts;
        int cumulativeOutsideBox;
        SpawnProofRegionReport latestReport;
        final List<String> failures = new ArrayList<>();
        String reason = "";

        Region(int id, SpawnProofBox box, int[] plannedTorchesXYZ) {
            this.id = id;
            this.box = box;
            this.plannedTorchesXYZ = plannedTorchesXYZ == null ? null : Arrays.copyOf(plannedTorchesXYZ, plannedTorchesXYZ.length);
        }
    }

    private final String id;
    private final String dimension;
    private final SpawnProofBox baseBox;
    private final String ruleScope;
    private final Region[] regions;
    private final int basePlannedTorches;
    private final int baselineGridTorches;
    private final int baselineGridPitch;
    private final int baselineAnchoredTorches;
    private final int baselineAnchoredPitch;
    private final int baselineNaiveTorches;
    private final boolean crossSeamPresent;
    private final long startedMs;
    private long completedMs = -1L;
    private boolean closed;

    private final Set<String> botsParticipated = new LinkedHashSet<>();
    private final Map<String, double[]> lastAgentPos = new LinkedHashMap<>();
    private double totalTravelBlocks;
    private double duplicateTravelBlocks;
    private int totalReassignments;

    public SpawnProofBoard(String id, String dimension, SpawnProofBox baseBox, int desiredParts, BasePlan basePlan, long now) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("id required");
        if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("dimension required");
        if (baseBox == null) throw new IllegalArgumentException("baseBox required");
        this.id = id;
        this.dimension = dimension;
        this.baseBox = baseBox;
        BasePlan bp = basePlan == null ? BasePlan.empty("") : basePlan;
        this.ruleScope = bp.ruleScope() == null ? "" : bp.ruleScope();
        this.baselineGridTorches = bp.baselineGridTorches();
        this.baselineGridPitch = bp.baselineGridPitch();
        this.baselineAnchoredTorches = bp.baselineAnchoredTorches();
        this.baselineAnchoredPitch = bp.baselineAnchoredPitch();
        this.baselineNaiveTorches = bp.baselineNaiveTorches();
        this.startedMs = now;

        SpawnProofPartitioner.Partition part = SpawnProofPartitioner.partition(
                baseBox, desiredParts, bp.plannedTorchesXYZ(), bp.darkReachableXYZ());
        boolean hasBasePlan = bp.plannedTorchesXYZ() != null;
        int planSum = 0;
        this.regions = new Region[part.boxes().size()];
        for (int i = 0; i < regions.length; i++) {
            int[] pt = hasBasePlan ? part.plannedTorchesPerRegion().get(i) : null;
            if (pt != null) planSum += pt.length / 3;
            this.regions[i] = new Region(i, part.boxes().get(i), pt);
        }
        this.basePlannedTorches = hasBasePlan ? planSum : 0;
        this.crossSeamPresent = part.crossSeamTorches() > 0 && regions.length > 1;
    }

    public String id() { return id; }
    public String dimension() { return dimension; }
    public SpawnProofBox baseBox() { return baseBox; }
    public String ruleScope() { return ruleScope; }
    public int regionCount() { return regions.length; }
    public long startedMs() { return startedMs; }
    public boolean closed() { return closed; }
    public void close(long now) {
        closed = true;
        if (completedMs < 0) completedMs = now;
    }
    public boolean hasCrossSeam() { return crossSeamPresent; }

    public SpawnProofBox regionBox(int r) { return regions[r].box; }
    public RegionState state(int r) { return regions[r].state; }
    public String holder(int r) { return regions[r].holder; }
    public int attempts(int r) { return regions[r].attempts; }
    public List<String> failures(int r) { return List.copyOf(regions[r].failures); }
    public boolean needsFollowUp(int r) { return regions[r].needsFollowUp; }
    public boolean offeredFallback(int r) { return regions[r].offeredFallback; }
    public void setOfferedFallback(int r, boolean fallback) { regions[r].offeredFallback = fallback; }

    public void recordPartialReport(int r, SpawnProofRegionReport partial) {
        if (partial != null) {
            accumulateReport(regions[r], partial);
        }
    }

    /**
     * Builds the task payload for region {@code r} as it should be offered right now.
     * In Phase 1 across a cross-seam partition, {@code allowLocalFallback} is false while other regions have not yet
     * placed their planned boundary torches, avoiding redundant torches along the seam. Once peers finish placing
     * (or on follow-up / single-region runs), {@code allowLocalFallback} is true.
     */
    public SpawnProofTask taskFor(int r) {
        Region g = regions[r];
        if (g.needsFollowUp) {
            return new SpawnProofTask(id, r, dimension, baseBox, g.box, new int[0], true, true);
        }
        boolean allowFallback = !crossSeamPresent || !anyOtherOpenOrLeased(r);
        return new SpawnProofTask(id, r, dimension, baseBox, g.box, g.plannedTorchesXYZ, allowFallback, false);
    }

    private boolean anyOtherOpenOrLeased(int except) {
        for (int i = 0; i < regions.length; i++) {
            if (i == except) continue;
            if (regions[i].state == RegionState.OPEN || regions[i].state == RegionState.LEASED) return true;
        }
        return false;
    }

    /** True when all regions are in a terminal state (VERIFIED or INCOMPLETE). */
    public boolean done() {
        for (Region g : regions) {
            if (g.state != RegionState.VERIFIED && g.state != RegionState.INCOMPLETE) return false;
        }
        return true;
    }

    /** True when no region is currently OPEN or LEASED (every region has finished Phase 1 placement). */
    public boolean allPhase1Placed() {
        for (Region g : regions) {
            if (g.state == RegionState.OPEN || g.state == RegionState.LEASED) return false;
        }
        return true;
    }

    /** Releases any {@code AWAITING_PEER} regions back to {@code OPEN} for follow-up settled re-verification. */
    public List<Integer> releaseAwaitingPeer() {
        List<Integer> out = new ArrayList<>();
        if (!allPhase1Placed()) return out;
        for (Region g : regions) {
            if (g.state == RegionState.AWAITING_PEER) {
                g.state = RegionState.OPEN;
                g.needsFollowUp = true;
                g.holder = null;
                out.add(g.id);
            }
        }
        return out;
    }

    // ---- leases ----

    public boolean claim(int r, String agent, long now) {
        Region g = regions[r];
        if (g.state != RegionState.OPEN) return false;
        if (g.lastHolder != null && !g.lastHolder.equals(agent) && !g.needsFollowUp) {
            g.reassignments++;
            totalReassignments++;
        }
        g.state = RegionState.LEASED;
        g.holder = agent;
        g.lastHolder = agent;
        g.claimedAtMs = now;
        g.lastProgressMs = now;
        g.hasPos = false;
        g.attempts++;
        botsParticipated.add(agent);
        return true;
    }

    public void release(int r) {
        Region g = regions[r];
        g.holder = null;
        if (g.state == RegionState.LEASED) {
            g.state = RegionState.OPEN;
        }
    }

    /**
     * Records a heartbeat position from an agent holding region {@code r}: updates lease liveness on movement and
     * tracks total travel vs duplicate travel (walking inside a different sub-region that is already held/verified).
     */
    public void touch(int r, String agent, double x, double y, double z, long now) {
        Region g = regions[r];
        if (!agent.equals(g.holder)) return;
        if (g.hasPos && Math.hypot(x - g.lx, z - g.lz) >= 1.5) {
            g.lastProgressMs = now;
        }
        g.lx = x;
        g.lz = z;
        g.hasPos = true;
        recordTravel(agent, r, x, z);
    }

    private void recordTravel(String agent, int leasedRegion, double x, double z) {
        double[] prev = lastAgentPos.put(agent, new double[]{x, z});
        if (prev == null) return;
        double leg = Math.hypot(x - prev[0], z - prev[1]);
        if (leg <= 0.0 || leg > 128.0) return; // ignore teleports
        totalTravelBlocks += leg;
        // Travel spent inside ANOTHER bot's non-leased sub-region (e.g. crossing an already-verified or peer-owned
        // region) counts as duplicate travel; walking within one's own leased sub-region is productive travel.
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        SpawnProofBox own = regions[leasedRegion].box;
        boolean inOwnXZ = bx >= own.minX() && bx <= own.maxX() && bz >= own.minZ() && bz <= own.maxZ();
        if (!inOwnXZ && bx >= baseBox.minX() && bx <= baseBox.maxX() && bz >= baseBox.minZ() && bz <= baseBox.maxZ()) {
            duplicateTravelBlocks += leg;
        }
    }

    /** Held regions whose holder has neither moved nor completed within {@code leaseStallMs}. */
    public List<Integer> stale(long now, long leaseStallMs) {
        List<Integer> out = new ArrayList<>();
        for (Region g : regions) {
            if (g.state == RegionState.LEASED && g.holder != null && now - g.lastProgressMs > leaseStallMs) {
                out.add(g.id);
            }
        }
        return out;
    }

    public double distanceToRegion(int r, double x, double y, double z) {
        return regions[r].box.distanceTo(x, y, z);
    }

    // ---- results & failover ----

    public void recordVerified(int r, String agent, SpawnProofRegionReport report, long now) {
        Region g = regions[r];
        botsParticipated.add(agent);
        g.holder = null;
        g.lastHolder = agent;
        g.state = RegionState.VERIFIED;
        g.needsFollowUp = false;
        g.reason = "";
        accumulateReport(g, report);
        if (done() && completedMs < 0) {
            completedMs = now;
        }
    }

    public void recordAwaitingPeer(int r, String agent, SpawnProofRegionReport report, long now) {
        Region g = regions[r];
        botsParticipated.add(agent);
        g.holder = null;
        g.lastHolder = agent;
        g.state = RegionState.AWAITING_PEER;
        g.reason = "awaiting peer boundary light (" + report.remainingEligible() + " dark cell(s))";
        accumulateReport(g, report);
    }

    public void recordFailure(int r, String agent, String reason, SpawnProofRegionReport partial) {
        Region g = regions[r];
        if (agent != null && !agent.isEmpty()) botsParticipated.add(agent);
        g.failures.add((agent == null ? "-" : agent) + ": " + reason);
        g.reason = reason;
        if (partial != null) {
            accumulateReport(g, partial);
        }
    }

    public void markIncomplete(int r, String reason, long now) {
        Region g = regions[r];
        g.holder = null;
        g.state = RegionState.INCOMPLETE;
        g.reason = reason;
        if (done() && completedMs < 0) {
            completedMs = now;
        }
    }

    private void accumulateReport(Region g, SpawnProofRegionReport report) {
        if (report == null) return;
        g.latestReport = report;
        g.cumulativeTorchesPlaced += Math.max(0, report.torchesPlaced());
        g.cumulativeDugBlocks += Math.max(0, report.dugBlocks());
        g.cumulativeProtectedAttempts += Math.max(0, report.protectedBreakAttempts());
        g.cumulativeOutsideBox += Math.max(0, report.torchesOutsideBox());
        if (totalTravelBlocks == 0.0 && report.travelBlocks() > 0.0) {
            totalTravelBlocks += report.travelBlocks();
        }
    }

    public void addWorkerTravel(double totalDelta, double dupDelta) {
        if (totalDelta > 0) totalTravelBlocks += totalDelta;
        if (dupDelta > 0) duplicateTravelBlocks += dupDelta;
    }

    // ---- merged report & status ----

    public SpawnProofMergedReport mergedReport(long now) {
        int verifiedRegs = 0;
        int safe = 0, rem = 0, unres = 0, unk = 0, ns = 0, nsurf = 0;
        int placed = 0, outside = 0, dug = 0, digDark = 0, pbrk = 0;
        List<SpawnProofRegionReport.PocketBounds> rawPockets = new ArrayList<>();
        List<SpawnProofMergedReport.RegionSummary> regSummaries = new ArrayList<>(regions.length);

        for (Region g : regions) {
            if (g.state == RegionState.VERIFIED) verifiedRegs++;
            SpawnProofRegionReport rep = g.latestReport;
            int rSafe = rep == null ? 0 : rep.verifiedSafe();
            int rRem = rep == null ? 0 : rep.remainingEligible();
            int rUnres = rep == null ? 0 : rep.unresolvedUnreachable();
            int rUnk = rep == null ? 0 : rep.unknown();
            int rNs = rep == null ? 0 : rep.notSpawnable();
            int rNsurf = rep == null ? 0 : rep.notSurface();
            int rDigDark = rep == null ? 0 : rep.digOnlyDarkCells();
            boolean rSettled = rep != null && rep.settled();

            safe += rSafe;
            rem += rRem;
            unres += rUnres;
            unk += rUnk;
            ns += rNs;
            nsurf += rNsurf;
            placed += g.cumulativeTorchesPlaced;
            outside += g.cumulativeOutsideBox;
            dug += g.cumulativeDugBlocks;
            digDark += rDigDark;
            pbrk += g.cumulativeProtectedAttempts;
            if (rep != null && rep.pockets() != null) {
                rawPockets.addAll(rep.pockets());
            }
            regSummaries.add(new SpawnProofMergedReport.RegionSummary(
                    g.id, g.box, g.state.name(),
                    g.holder != null ? g.holder : g.lastHolder,
                    g.attempts, rSafe, rRem, rUnres, rUnk,
                    g.cumulativeTorchesPlaced, rSettled, g.reason));
        }

        List<SpawnProofRegionReport.PocketBounds> mergedPockets = mergeTouchingPockets(rawPockets);
        long elapsed = (completedMs >= 0 ? completedMs : now) - startedMs;
        int planned = basePlannedTorches > 0 ? basePlannedTorches : placed;

        return new SpawnProofMergedReport(
                id, dimension, baseBox, ruleScope, closed, done(),
                verifiedRegs, regions.length,
                safe, rem, unres, unk, ns, nsurf,
                planned, placed, outside,
                baselineGridTorches, baselineGridPitch,
                baselineAnchoredTorches, baselineAnchoredPitch,
                baselineNaiveTorches,
                dug, digDark, pbrk,
                botsParticipated.size(), totalReassignments,
                totalTravelBlocks, duplicateTravelBlocks,
                Math.max(0L, elapsed),
                mergedPockets, regSummaries
        );
    }

    /** Merges unreachable pockets that touch across a sub-region seam into single connected pockets. */
    private static List<SpawnProofRegionReport.PocketBounds> mergeTouchingPockets(List<SpawnProofRegionReport.PocketBounds> raw) {
        if (raw.isEmpty()) return List.of();
        List<SpawnProofRegionReport.PocketBounds> cur = new ArrayList<>(raw);
        boolean merged = true;
        while (merged) {
            merged = false;
            outer:
            for (int i = 0; i < cur.size(); i++) {
                for (int j = i + 1; j < cur.size(); j++) {
                    if (cur.get(i).bounds().touchesOrOverlaps(cur.get(j).bounds())) {
                        SpawnProofRegionReport.PocketBounds a = cur.get(i);
                        SpawnProofRegionReport.PocketBounds b = cur.get(j);
                        cur.set(i, new SpawnProofRegionReport.PocketBounds(
                                a.cells() + b.cells(), a.bounds().union(b.bounds())));
                        cur.remove(j);
                        merged = true;
                        break outer;
                    }
                }
            }
        }
        cur.sort(Comparator.comparingInt(SpawnProofRegionReport.PocketBounds::cells).reversed());
        return List.copyOf(cur);
    }

    public List<String> statusLines(long now) {
        SpawnProofMergedReport r = mergedReport(now);
        List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT,
                "spawnproof %s %s (%s): %d/%d regions verified, safe=%d rem=%d unres=%d unk=%d torches=%d%s",
                id, baseBox.describe(), dimension, r.verifiedRegions(), r.totalRegions(),
                r.verifiedSafe(), r.remainingEligible(), r.unresolvedUnreachable(), r.unknown(),
                r.torchesPlaced(),
                closed ? " [stopped]" : done() ? " [complete]" : ""));
        for (SpawnProofMergedReport.RegionSummary rs : r.regions()) {
            out.add(String.format(Locale.ROOT,
                    "  region %d %s %s holder=%s tries=%d safe=%d rem=%d unres=%d torches=%d%s",
                    rs.regionId(), rs.box().describe(), rs.state(),
                    rs.holder() == null ? "-" : rs.holder(),
                    rs.attempts(), rs.verifiedSafe(), rs.remainingEligible(), rs.unresolvedUnreachable(),
                    rs.torchesPlaced(),
                    rs.reason() == null || rs.reason().isEmpty() ? "" : " (" + rs.reason() + ")"));
        }
        return out;
    }
}

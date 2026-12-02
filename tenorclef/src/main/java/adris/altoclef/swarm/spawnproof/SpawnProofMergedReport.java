package adris.altoclef.swarm.spawnproof;

import java.util.List;
import java.util.Locale;

/**
 * One merged verification report across all non-overlapping sub-regions of a multi-bot spawn-proof job.
 * Preserves every Phase 10.1 guarantee: explicit verified MC 26.3 rule scope, disjoint verified/remaining/unresolved/
 * unknown counts, merged unreachable pockets, zero out-of-selection placements check, baseline torch comparison
 * (fixed-grid and naive one-by-one), plus multi-bot coordination cost (duplicate travel, reassignments, elapsed time).
 */
public record SpawnProofMergedReport(
        String jobId,
        String dimension,
        SpawnProofBox baseBox,
        String ruleScope,
        boolean closed,
        boolean complete,
        int verifiedRegions,
        int totalRegions,
        int verifiedSafe,
        int remainingEligible,
        int unresolvedUnreachable,
        int unknown,
        int notSpawnable,
        int notSurface,
        int basePlannedTorches,
        int torchesPlaced,
        int torchesOutsideBase,
        int baselineGridTorches,
        int baselineGridPitch,
        int baselineAnchoredTorches,
        int baselineAnchoredPitch,
        int baselineNaiveTorches,
        int dugBlocks,
        int digOnlyDarkCells,
        int protectedBreakAttempts,
        int botsParticipated,
        int reassignments,
        double totalTravelBlocks,
        double duplicateTravelBlocks,
        long elapsedMs,
        List<SpawnProofRegionReport.PocketBounds> mergedPockets,
        List<RegionSummary> regions
) {
    public record RegionSummary(
            int regionId,
            SpawnProofBox box,
            String state,
            String holder,
            int attempts,
            int verifiedSafe,
            int remainingEligible,
            int unresolvedUnreachable,
            int unknown,
            int torchesPlaced,
            boolean settled,
            String reason
    ) {
    }

    /** True only when every sub-region is settled & verified with 0 remaining dark, 0 unknown, 0 outside placements. */
    public boolean allReachableVerified() {
        return complete && !closed
                && verifiedRegions == totalRegions
                && remainingEligible == 0
                && unknown == 0
                && torchesOutsideBase == 0
                && protectedBreakAttempts == 0;
    }

    /** True only when nothing eligible is left dark anywhere (not even unreachable pockets). */
    public boolean fullyVerified() {
        return allReachableVerified() && unresolvedUnreachable == 0;
    }

    public String format() {
        StringBuilder sb = new StringBuilder();
        sb.append("Merged swarm spawn-proof report [").append(jobId).append("] for base ")
                .append(baseBox.describe()).append(" (").append(dimension).append(")\n");
        sb.append("Scope: ").append(ruleScope == null || ruleScope.isEmpty() ? "(unspecified)" : ruleScope).append('\n');
        sb.append(String.format(Locale.ROOT,
                "REGIONS: %d/%d verified%s (bots=%d, reassignments=%d, elapsed=%.1fs)\n",
                verifiedRegions, totalRegions,
                closed ? " [stopped]" : complete ? " [complete]" : " [in-progress]",
                botsParticipated, reassignments, elapsedMs / 1000.0));
        sb.append(String.format(Locale.ROOT,
                "VERIFIED SAFE: %d cells (block light > 0 read from client after light settled)\n",
                verifiedSafe));
        sb.append(String.format(Locale.ROOT,
                "REMAINING ELIGIBLE DARK: %d reachable cells still at block light 0\n",
                remainingEligible));
        sb.append(String.format(Locale.ROOT,
                "UNRESOLVED (unreachable pockets, NOT lit or verified): %d eligible dark cells in %d pocket(s)",
                unresolvedUnreachable, mergedPockets.size()));
        for (SpawnProofRegionReport.PocketBounds p : mergedPockets) {
            sb.append(String.format(Locale.ROOT, "\n  pocket %d cells %s", p.cells(), p.bounds().describe()));
        }
        sb.append('\n');
        sb.append(String.format(Locale.ROOT, "UNKNOWN: %d cells\n", unknown));
        sb.append(String.format(Locale.ROOT,
                "NOT CERTIFIED (vanilla never spawns ordinary hostiles on these surfaces): %d non-spawnable; %d not-surface\n",
                notSpawnable, notSurface));
        sb.append(String.format(Locale.ROOT,
                "TORCHES: base-wide plan %d, placed %d (%d outside selection)\n",
                basePlannedTorches, torchesPlaced, torchesOutsideBase));
        if (baselineGridTorches >= 0 || baselineNaiveTorches >= 0) {
            sb.append("BASELINE (model, same coverage): ");
            boolean any = false;
            if (baselineGridTorches >= 0) {
                sb.append(String.format(Locale.ROOT, "fixed-grid best=%d (pitch %d)", baselineGridTorches, baselineGridPitch));
                any = true;
            }
            if (baselineAnchoredTorches >= 0) {
                if (any) sb.append(", ");
                sb.append(String.format(Locale.ROOT, "fixed-grid anchored=%d (pitch %d)", baselineAnchoredTorches, baselineAnchoredPitch));
                any = true;
            }
            if (baselineNaiveTorches >= 0) {
                if (any) sb.append(", ");
                sb.append(String.format(Locale.ROOT, "naive one-by-one=%d", baselineNaiveTorches));
                any = true;
            }
            if (any) sb.append("; ");
            sb.append(String.format(Locale.ROOT, "swarm placed=%d\n", torchesPlaced));
        }
        sb.append(String.format(Locale.ROOT,
                "COST: total travel %.1f blocks, duplicate travel %.1f blocks, time %.1fs, dug=%d (dig-only-dark=%d, protected-attempts=%d)\n",
                totalTravelBlocks, duplicateTravelBlocks, elapsedMs / 1000.0,
                dugBlocks, digOnlyDarkCells, protectedBreakAttempts));
        for (RegionSummary r : regions) {
            sb.append(String.format(Locale.ROOT,
                    "  region %d %s %s holder=%s tries=%d safe=%d rem=%d unres=%d unk=%d torches=%d settled=%s%s\n",
                    r.regionId(), r.box().describe(), r.state(),
                    r.holder() == null || r.holder().isEmpty() ? "-" : r.holder(),
                    r.attempts(), r.verifiedSafe(), r.remainingEligible(), r.unresolvedUnreachable(),
                    r.unknown(), r.torchesPlaced(), r.settled(),
                    r.reason() == null || r.reason().isEmpty() ? "" : " (" + r.reason() + ")"));
        }
        if (fullyVerified()) {
            sb.append("RESULT: every eligible cell in the base selection was verified safe for this scope");
        } else if (allReachableVerified()) {
            sb.append(String.format(Locale.ROOT,
                    "RESULT: every reachable eligible cell in the base selection was verified safe for this scope; %d cell(s) in %d unreachable pocket(s) were NOT lit or verified",
                    unresolvedUnreachable, mergedPockets.size()));
        } else {
            sb.append("RESULT: NOT verified; see REGIONS, REMAINING, UNRESOLVED and UNKNOWN above");
        }
        return sb.toString();
    }
}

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

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The structured answer to "tell me exactly what you could verify". Four groups that never overlap:
 * verified safe, remaining eligible dark (reachable, still dark), unresolved (unreachable dark pockets) and unknown
 * (unloaded or unreadable or unsettled light). Surfaces vanilla would never spawn on are counted apart and certified
 * as nothing. The scope line is part of the report so a caller cannot quote the numbers without it.
 */
public final class SpawnProofReport {

    public static final int SAMPLE = 6;

    public final SpawnBox box;
    public final int verifiedSafe;
    public final int remainingEligible;
    public final int unresolvedUnreachable;
    public final int unknown;
    public final int notSpawnable;
    public final int notSurface;
    public final List<SpawnSurvey.Pocket> pockets;
    public final List<String> remainingSamples;
    public final Map<SpawnRules.Reason, Integer> unknownReasons;
    public final Map<SpawnRules.Reason, Integer> nonSpawnable;
    public final int torchesPlannedFirst;
    public final int torchesPlaced;
    public final int torchesOutsideBox;
    public final int rounds;
    public final boolean settled;
    public final GridBaseline.Result baseline;
    public final String note;
    public final int dugBlocks;
    public final int digOnlyDarkCells;
    public final int protectedBreakAttempts;

    public SpawnProofReport(SpawnSurvey s, int torchesPlannedFirst, int torchesPlaced, int torchesOutsideBox, int rounds,
                            boolean settled, GridBaseline.Result baseline, String note) {
        this(s, torchesPlannedFirst, torchesPlaced, torchesOutsideBox, rounds, settled, baseline, note, 0, 0, 0);
    }

    public SpawnProofReport(SpawnSurvey s, int torchesPlannedFirst, int torchesPlaced, int torchesOutsideBox, int rounds,
                            boolean settled, GridBaseline.Result baseline, String note,
                            int dugBlocks, int digOnlyDarkCells, int protectedBreakAttempts) {
        this.dugBlocks = dugBlocks;
        this.digOnlyDarkCells = digOnlyDarkCells;
        this.protectedBreakAttempts = protectedBreakAttempts;
        this.box = s.grid.box;
        this.verifiedSafe = s.safe.length;
        this.remainingEligible = s.darkReachable.length;
        this.unresolvedUnreachable = s.darkUnreachable.length;
        this.unknown = s.unknown.length;
        int ns = 0;
        for (int v : s.nonSpawnable.values()) {
            ns += v;
        }
        this.notSpawnable = ns;
        this.notSurface = s.notSurface;
        this.pockets = s.pockets(s.darkUnreachable);
        this.remainingSamples = sample(s, s.darkReachable);
        this.unknownReasons = s.unknownReasons;
        this.nonSpawnable = s.nonSpawnable;
        this.torchesPlannedFirst = torchesPlannedFirst;
        this.torchesPlaced = torchesPlaced;
        this.torchesOutsideBox = torchesOutsideBox;
        this.rounds = rounds;
        this.settled = settled;
        this.baseline = baseline;
        this.note = note == null ? "" : note;
    }

    private static List<String> sample(SpawnSurvey s, int[] idx) {
        SpawnBox b = s.grid.box;
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (int k = 0; k < idx.length && k < SAMPLE; k++) {
            out.add(b.xAt(idx[k]) + "," + b.yAt(idx[k]) + "," + b.zAt(idx[k]));
        }
        return out;
    }

    /** True only when nothing eligible is left dark, reachable or not, and nothing is unknown. */
    public boolean fullyVerified() {
        return remainingEligible == 0 && unresolvedUnreachable == 0 && unknown == 0;
    }

    public String format() {
        StringBuilder sb = new StringBuilder();
        sb.append("Spawn-proof report for selection ").append(box.describe()).append('\n');
        sb.append("Scope: ").append(SpawnRules.SCOPE).append('\n');
        sb.append(String.format(Locale.ROOT, "VERIFIED SAFE: %d cells (block light > %d read from the client after the light engine settled)%n",
                verifiedSafe, SpawnRules.MONSTER_BLOCK_LIGHT_LIMIT));
        sb.append(String.format(Locale.ROOT, "REMAINING ELIGIBLE DARK: %d reachable cells still at block light %d",
                remainingEligible, SpawnRules.MONSTER_BLOCK_LIGHT_LIMIT));
        if (!remainingSamples.isEmpty()) {
            sb.append(" e.g. ").append(String.join(" ", remainingSamples));
        }
        sb.append('\n');
        sb.append(String.format(Locale.ROOT, "UNRESOLVED (unreachable, could not be lit or checked from inside): %d eligible dark cells in %d pocket(s)",
                unresolvedUnreachable, pockets.size()));
        for (SpawnSurvey.Pocket p : pockets) {
            sb.append(String.format(Locale.ROOT, "%n  pocket %d cells %s", p.cells(), p.bounds().describe()));
        }
        sb.append('\n');
        sb.append(String.format(Locale.ROOT, "UNKNOWN: %d cells %s%n", unknown, unknownReasons));
        sb.append(String.format(Locale.ROOT, "NOT CERTIFIED (vanilla never spawns an ordinary hostile on these surfaces): %d %s; %d cells are not standing surfaces%n",
                notSpawnable, nonSpawnable, notSurface));
        sb.append(String.format(Locale.ROOT, "TORCHES: planned %d, placed %d (%d outside the selection); rounds %d; %s%n",
                torchesPlannedFirst, torchesPlaced, torchesOutsideBox, rounds,
                rounds == 0 ? "light read as-is (read-only survey, no settle wait)" : "light settled " + settled));
        sb.append(String.format(Locale.ROOT,
                "DIGGING: %d block(s) dug (natural terrain inside the selection only); %d eligible dark cell(s) were reachable only by digging; %d protected-break attempt(s)%n",
                dugBlocks, digOnlyDarkCells, protectedBreakAttempts));
        if (baseline != null) {
            if (baseline.skipped()) {
                sb.append("BASELINE: fixed grid not evaluated (").append(baseline.note()).append(")");
                if (baseline.naiveTorches() >= 0) {
                    sb.append("; naive one-by-one needs ").append(baseline.naiveTorches()).append(" torch(es)");
                }
                sb.append('\n');
            } else {
                sb.append(String.format(Locale.ROOT,
                        "BASELINE (model, not placed): to light the same cells a fixed grid needs %d torch(es) at its best offset (pitch %d)"
                                + ", %s anchored at the selection corner%s; this run placed %d%n",
                        baseline.torches(), baseline.pitch(),
                        baseline.anchoredTorches() < 0 ? "no grid" : baseline.anchoredTorches() + " torch(es) (pitch " + baseline.anchoredPitch() + ")",
                        baseline.naiveTorches() < 0 ? "" : ", and naive one-by-one lighting needs " + baseline.naiveTorches() + " torch(es)",
                        torchesPlaced));
            }
        }
        if (fullyVerified()) {
            sb.append("RESULT: every eligible cell in the selection was verified safe for this scope");
        } else if (remainingEligible == 0 && unknown == 0) {
            sb.append(String.format(Locale.ROOT,
                    "RESULT: every reachable eligible cell was verified safe for this scope; %d cell(s) in %d unreachable pocket(s) were NOT lit or verified",
                    unresolvedUnreachable, pockets.size()));
        } else {
            sb.append("RESULT: NOT verified; see REMAINING, UNRESOLVED and UNKNOWN above");
        }
        if (!note.isEmpty()) {
            sb.append('\n').append("Note: ").append(note);
        }
        return sb.toString();
    }
}

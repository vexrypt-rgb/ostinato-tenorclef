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

package baritone.road;

import baritone.road.ConstraintFailure.Detail;
import baritone.road.ConstraintFailure.Kind;
import baritone.road.RoadAlignment.DeckColumn;
import baritone.road.RoadProbe.CellKind;
import baritone.road.RoadProbe.SurfaceKind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Terrain-aware 2-block-wide road &amp; multi-waypoint network planner.
 * <p>
 * Supports:
 * <ul>
 *     <li>Phase 7.1 strictly-level full-block alignments ({@code allowSlopes=false}).</li>
 *     <li>Wave 2 graded alignments using properly oriented bottom stairs (1:1 slope) and bottom half-slabs (1:2 slope)
 *         with continuous 2-block width and no-head-bonk vertical clearance.</li>
 *     <li>Multi-segment networks connecting 3+ named waypoints via shared trunks and flat 2x2 junction pads whenever
 *         cheaper than independent duplicate paths.</li>
 *     <li>Strict protected-plot exclusion, total placed-block budget enforcement, 3D builder access validation,
 *         and exact constraint-relaxation infeasibility diagnosis before any world edits.</li>
 * </ul>
 */
public final class RoadPlanner {

    private static final int[][] CARDINAL = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[] OPPOSITE = {1, 0, 3, 2};

    // Sub-state encoding per (ax, az, y): 21 states total
    private static final int SUB_FLAT = 0;
    private static final int SUB_STAIR_UP_BASE = 1;    // 1..4  (dir 0..3)
    private static final int SUB_SLAB_UP_BASE = 5;     // 5..8  (dir 0..3)
    private static final int SUB_STAIR_DOWN_BASE = 9;  // 9..12 (dir 0..3)
    private static final int SUB_SLAB_DOWN_BASE = 13;  // 13..16 (dir 0..3)
    private static final int SUB_LANDING1_BASE = 17;   // 17..20 (dir 0..3)
    private static final int NUM_SUB_STATES = 21;

    private RoadPlanner() {}

    public record PlanResult(
            RoadSpec spec,
            CorridorSurvey survey,
            boolean feasible,
            RoadAlignment chosen,
            List<RoadAlignment> candidates,
            List<Detail> failures,
            long plannerTimeNanos
    ) {
        public double plannerTimeMs() {
            return plannerTimeNanos / 1_000_000.0;
        }

        public boolean hasFailure(Kind kind) {
            for (Detail d : failures) {
                if (d.kind() == kind) return true;
            }
            return false;
        }

        /** Human-readable preview + itemized Bill of Materials (or exact infeasibility report). */
        public String formatPreview() {
            StringBuilder sb = new StringBuilder();
            if (spec.isNetwork()) {
                sb.append("Road Network [");
                for (int i = 0; i < spec.waypoints().size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(spec.waypoints().get(i).describe());
                }
                sb.append(String.format(Locale.ROOT,
                        "] | width=%d y=%d..%d headroom=%d budget=%d | surveyed=%d cols (%d stream, %d protected) in %.2f ms",
                        spec.width(), spec.minWaypointDeckY(), spec.maxWaypointDeckY(),
                        spec.headroom(), spec.maxPlacedBlocks(),
                        survey == null ? 0 : survey.surveyedColumns,
                        survey == null ? 0 : survey.streamColumns,
                        survey == null ? 0 : survey.protectedColumns,
                        plannerTimeMs()));
            } else {
                sb.append(String.format(Locale.ROOT,
                        "Road %s (%d,%d,%d) -> %s (%d,%d,%d) | width=%d deckY=%d%s headroom=%d budget=%d | surveyed=%d cols (%d stream, %d protected) in %.2f ms",
                        spec.startLabel(), spec.startX(), spec.startY(), spec.startZ(),
                        spec.endLabel(), spec.endX(), spec.endY(), spec.endZ(),
                        spec.width(), spec.deckY(),
                        spec.isLevelEndpoints() ? "" : ".." + (spec.endY() - 1),
                        spec.headroom(), spec.maxPlacedBlocks(),
                        survey == null ? 0 : survey.surveyedColumns,
                        survey == null ? 0 : survey.streamColumns,
                        survey == null ? 0 : survey.protectedColumns,
                        plannerTimeMs()));
            }
            if (!spec.protectedZones().isEmpty()) {
                sb.append("\n  Protected zones: ");
                for (int i = 0; i < spec.protectedZones().size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(spec.protectedZones().get(i).describe());
                }
            }
            if (feasible && chosen != null) {
                int[] box = chosen.boundingBox();
                sb.append("\n  STATUS: FEASIBLE (").append(candidates.size()).append(" candidate(s) evaluated)");
                sb.append("\n  Chosen alignment: ").append(chosen.oneLineSummary(spec.maxPlacedBlocks()));
                sb.append(String.format(Locale.ROOT,
                        "\n  Footprint: %d columns, box=(%d,%d,%d..%d,%d,%d), protectedEdits=0",
                        chosen.footprintColumns().size(), box[0], box[1], box[2], box[3], box[4], box[5]));
                if (chosen.segmentCount() > 1) {
                    sb.append(String.format(Locale.ROOT,
                            "\n  Network topology: %d segments, %d shared junction(s)",
                            chosen.segmentCount(), chosen.junctionCount()));
                    if (!chosen.junctionAnchors().isEmpty()) {
                        sb.append(" at ");
                        for (int i = 0; i < chosen.junctionAnchors().size(); i++) {
                            if (i > 0) sb.append(", ");
                            long j = chosen.junctionAnchors().get(i);
                            sb.append('(').append(ProtectedZone.x(j)).append(',')
                                    .append(ProtectedZone.y(j)).append(',')
                                    .append(ProtectedZone.z(j)).append(')');
                        }
                    }
                }
                Map<String, Integer> bom = chosen.billOfMaterials(spec);
                StringBuilder bomText = new StringBuilder();
                if (bom.isEmpty()) {
                    bomText.append("0 x ").append(spec.deckBlockId());
                } else {
                    int idx = 0;
                    for (Map.Entry<String, Integer> e : bom.entrySet()) {
                        if (idx++ > 0) bomText.append(", ");
                        bomText.append(e.getValue()).append(" x ").append(e.getKey());
                    }
                }
                sb.append(String.format(Locale.ROOT,
                        "\n  Bill of Materials: %s (total %d / budget %d, remaining %d), clear=%d blocks, builderStages=%d",
                        bomText, chosen.placedBlockCount(), spec.maxPlacedBlocks(),
                        spec.maxPlacedBlocks() - chosen.placedBlockCount(),
                        chosen.clearedBlockCount(), chosen.accessPlan().stages().size()));
            } else {
                sb.append("\n  STATUS: INFEASIBLE (zero world edits performed)");
                for (Detail d : failures) {
                    sb.append("\n  BLOCKER ").append(d.kind()).append(": ").append(d.message());
                }
            }
            if (!candidates.isEmpty()) {
                sb.append("\n  Candidates compared:");
                int show = Math.min(5, candidates.size());
                for (int i = 0; i < show; i++) {
                    sb.append("\n    ").append(i + 1).append(". ").append(candidates.get(i).oneLineSummary(spec.maxPlacedBlocks()));
                }
            }
            return sb.toString();
        }
    }

    private record SearchWeights(
            String name,
            double placeWeight,
            double clearWeight,
            double stepWeight,
            double turnWeight,
            double lateralBias,
            double stairBonus,
            double slabBonus
    ) {}

    private static final List<SearchWeights> STRATEGIES = List.of(
            new SearchWeights("min-material", 1000.0, 2.0, 1.0, 0.5, 0.0, 0.0, 0.2),
            new SearchWeights("balanced", 24.0, 6.0, 1.5, 1.0, 0.0, 0.0, 0.3),
            new SearchWeights("min-edits", 20.0, 20.0, 1.0, 0.8, 0.0, 0.0, 0.2),
            new SearchWeights("direct-short", 2.0, 2.0, 5.0, 1.5, 0.0, 0.0, 0.2),
            new SearchWeights("detour-left", 120.0, 4.0, 1.0, 0.5, 0.35, 0.0, 0.2),
            new SearchWeights("detour-right", 120.0, 4.0, 1.0, 0.5, -0.35, 0.0, 0.2)
    );

    private static final List<SearchWeights> NETWORK_TRUNK_STRATEGIES = List.of(
            new SearchWeights("net-min-mat", 120.0, 2.5, 1.0, 0.6, 0.0, 0.0, 0.25),
            new SearchWeights("net-balanced", 28.0, 6.0, 1.5, 1.0, 0.0, 0.0, 0.25)
    );

    public static PlanResult plan(RoadSpec spec, RoadProbe probe) {
        long t0 = System.nanoTime();

        // Phase 7.1 strictly-level fast path (preserves exact Phase 7.1 behavior & ELEVATION_MISMATCH diagnosis).
        if (!spec.allowSlopes() && !spec.isNetwork()) {
            return planLevelTwoEndpoint(spec, probe, t0);
        }

        // Reject elevation mismatch if slopes explicitly disabled on a multi-waypoint network.
        if (!spec.allowSlopes() && !spec.isLevelEndpoints()) {
            Detail d = new Detail(Kind.ELEVATION_MISMATCH,
                    String.format(Locale.ROOT, "Waypoints span deckY=%d..%d with slopes disabled; enable slopes or match elevations",
                            spec.minWaypointDeckY(), spec.maxWaypointDeckY()),
                    spec.maxWaypointDeckY() - spec.minWaypointDeckY(), 0);
            return new PlanResult(spec, null, false, null, List.of(), List.of(d), System.nanoTime() - t0);
        }

        // Bounded 3D corridor survey covering all waypoints and elevation envelope.
        CorridorSurvey survey = CorridorSurvey.survey(spec, probe);

        Map<String, RoadAlignment> uniqueByFootprint = new LinkedHashMap<>();
        if (spec.isNetwork()) {
            generateNetworkCandidates(spec, survey, uniqueByFootprint);
        } else {
            generateGradedPairCandidates(spec, survey, uniqueByFootprint);
        }

        List<RoadAlignment> candidates = new ArrayList<>(uniqueByFootprint.values());
        candidates.sort(RoadPlanner::compareAlignments);

        RoadAlignment chosen = null;
        for (RoadAlignment c : candidates) {
            if (c.feasible()) {
                chosen = c;
                break;
            }
        }

        if (chosen != null) {
            return new PlanResult(spec, survey, true, chosen, candidates, List.of(), System.nanoTime() - t0);
        }

        List<Detail> failures = diagnoseGradedInfeasibility(spec, survey, candidates);
        return new PlanResult(spec, survey, false, null, candidates, failures, System.nanoTime() - t0);
    }

    // =========================================================================
    // Wave 2: 3D Graded Road & Multi-Waypoint Network Planning
    // =========================================================================

    /** Mutable partial network used while growing shared-trunk segments. */
    private static final class PartialNetwork {
        final LinkedHashMap<Long, DeckColumn> columns = new LinkedHashMap<>();
        final LinkedHashSet<Long> flatAnchors = new LinkedHashSet<>(); // packed (ax, y, az)
        final List<Long> allAnchorSteps = new ArrayList<>();
        final List<Long> junctions = new ArrayList<>();
        int segments = 0;
        int totalSteps = 0;
        int totalTurns = 0;

        void absorbSegment(List<GradedStep> steps, int width, int headroom, boolean recordJunction) {
            if (steps.isEmpty()) return;
            segments++;
            totalSteps += Math.max(0, steps.size() - 1);
            totalTurns += countGradedTurns(steps);

            if (recordJunction) {
                GradedStep end = steps.get(steps.size() - 1);
                long jKey = ProtectedZone.key(end.ax, end.y, end.az);
                if (!junctions.contains(jKey)) {
                    junctions.add(jKey);
                }
            }

            // First anchor is always FLAT width x width at steps[0].y
            GradedStep first = steps.get(0);
            allAnchorSteps.add(ProtectedZone.colKey(first.ax, first.az));
            flatAnchors.add(ProtectedZone.key(first.ax, first.y, first.az));
            for (int dx = 0; dx < width; dx++) {
                for (int dz = 0; dz < width; dz++) {
                    putColumn(first.ax + dx, first.y, first.az + dz, SurfaceKind.FULL, headroom);
                }
            }

            for (int i = 1; i < steps.size(); i++) {
                GradedStep prev = steps.get(i - 1);
                GradedStep cur = steps.get(i);
                allAnchorSteps.add(ProtectedZone.colKey(cur.ax, cur.az));
                if (cur.sub == SUB_FLAT) {
                    flatAnchors.add(ProtectedZone.key(cur.ax, cur.y, cur.az));
                }

                int d = stepDir(prev.ax, prev.az, cur.ax, cur.az);
                if (d < 0) continue;
                int leadDeckY = leadingDeckY(cur);
                SurfaceKind leadSurf = leadingSurface(cur);

                // Leading edge of width columns entered by this step
                for (int k = 0; k < width; k++) {
                    int cx = leadColX(prev.ax, d, width, k);
                    int cz = leadColZ(prev.az, d, width, k);
                    putColumn(cx, leadDeckY, cz, leadSurf, headroom);
                }
            }
            recomputeTransitionHeadroom(headroom);
        }

        private void putColumn(int x, int deckY, int z, SurfaceKind surf, int baseHeadroom) {
            long ck = ProtectedZone.colKey(x, z);
            DeckColumn existing = columns.get(ck);
            if (existing == null) {
                columns.put(ck, new DeckColumn(x, deckY, z, surf, baseHeadroom));
            }
            // Existing columns stay locked (matching FULL deckY when reusing a trunk).
        }

        private void recomputeTransitionHeadroom(int baseHeadroom) {
            Map<Long, DeckColumn> updated = new LinkedHashMap<>(columns.size() * 2);
            for (Map.Entry<Long, DeckColumn> e : columns.entrySet()) {
                DeckColumn c = e.getValue();
                int req = baseHeadroom;
                for (int[] d : CARDINAL) {
                    DeckColumn nb = columns.get(ProtectedZone.colKey(c.x() + d[0], c.z() + d[1]));
                    if (nb != null && nb.deckY() > c.deckY()) {
                        int need = (nb.deckY() - c.deckY()) + baseHeadroom;
                        if (need > req) req = need;
                    }
                }
                updated.put(e.getKey(), new DeckColumn(c.x(), c.deckY(), c.z(), c.surfaceKind(), req));
            }
            columns.clear();
            columns.putAll(updated);
        }

        boolean isLockedConflict(int cx, int cz, int deckY, SurfaceKind wantSurf) {
            DeckColumn existing = columns.get(ProtectedZone.colKey(cx, cz));
            if (existing != null) {
                // Only allow reusing an existing FLAT FULL column at the exact same elevation.
                return existing.deckY() != deckY || existing.surfaceKind() != SurfaceKind.FULL || wantSurf != SurfaceKind.FULL;
            }
            // Prevent placing a stair cardinally adjacent to an existing stair of a different facing at the same Y.
            if (wantSurf.isStair()) {
                for (int[] d : CARDINAL) {
                    DeckColumn nb = columns.get(ProtectedZone.colKey(cx + d[0], cz + d[1]));
                    if (nb != null && nb.deckY() == deckY && nb.surfaceKind().isStair() && nb.surfaceKind() != wantSurf) {
                        return true;
                    }
                }
            }
            return false;
        }

        boolean alreadyHasFull(int cx, int cz, int deckY) {
            DeckColumn existing = columns.get(ProtectedZone.colKey(cx, cz));
            return existing != null && existing.deckY() == deckY && existing.surfaceKind() == SurfaceKind.FULL;
        }
    }

    private record GradedStep(int ax, int az, int y, int sub) {}

    private static void generateGradedPairCandidates(
            RoadSpec spec,
            CorridorSurvey survey,
            Map<String, RoadAlignment> uniqueByFootprint) {
        RoadSpec.Waypoint w0 = spec.waypoints().get(0);
        RoadSpec.Waypoint w1 = spec.waypoints().get(1);
        List<Long> starts = validGradedEndpointAnchors(spec, survey, w0, null, false, false, false);
        List<Long> goals = validGradedEndpointAnchors(spec, survey, w1, null, false, false, false);
        if (starts.isEmpty() || goals.isEmpty()) {
            return;
        }
        for (SearchWeights sw : STRATEGIES) {
            List<GradedStep> steps = searchGradedAnchors(spec, survey, starts, goals, w0.x(), w0.z(), w1.x(), w1.z(),
                    sw, null, false, false, false);
            if (steps == null) continue;
            PartialNetwork net = new PartialNetwork();
            net.absorbSegment(steps, spec.width(), spec.headroom(), false);
            RoadAlignment cand = evaluateGradedCandidate(spec, survey, sw.name(), net, true);
            recordUnique(uniqueByFootprint, cand);
        }
    }

    private static void generateNetworkCandidates(
            RoadSpec spec,
            CorridorSurvey survey,
            Map<String, RoadAlignment> uniqueByFootprint) {
        List<RoadSpec.Waypoint> wps = spec.waypoints();
        int n = wps.size();

        // Build candidate initial trunk pairs: for 3 waypoints try all 3 unordered pairs; for 4+ try nearest pairs.
        List<int[]> seedPairs = new ArrayList<>();
        if (n <= 4) {
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    seedPairs.add(new int[]{i, j});
                }
            }
        } else {
            for (int i = 1; i < n; i++) {
                seedPairs.add(new int[]{0, i});
            }
        }

        for (int[] pair : seedPairs) {
            RoadSpec.Waypoint a = wps.get(pair[0]);
            RoadSpec.Waypoint b = wps.get(pair[1]);
            List<Long> startsA = validGradedEndpointAnchors(spec, survey, a, null, false, false, false);
            List<Long> goalsB = validGradedEndpointAnchors(spec, survey, b, null, false, false, false);
            if (startsA.isEmpty() || goalsB.isEmpty()) continue;

            for (SearchWeights trunkW : NETWORK_TRUNK_STRATEGIES) {
                List<GradedStep> trunkSteps = searchGradedAnchors(spec, survey, startsA, goalsB,
                        a.x(), a.z(), b.x(), b.z(), trunkW, null, false, false, false);
                if (trunkSteps == null) continue;

                PartialNetwork net = new PartialNetwork();
                net.absorbSegment(trunkSteps, spec.width(), spec.headroom(), false);

                // Greedily attach each remaining waypoint to the cheapest FLAT junction anchor on the growing network!
                List<Integer> remaining = new ArrayList<>();
                for (int k = 0; k < n; k++) {
                    if (k != pair[0] && k != pair[1]) remaining.add(k);
                }
                boolean allConnected = true;
                while (!remaining.isEmpty()) {
                    // Pick remaining waypoint closest to any existing flat anchor to minimize detour/order sensitivity.
                    int bestIdxInList = 0;
                    int bestDist = Integer.MAX_VALUE;
                    for (int r = 0; r < remaining.size(); r++) {
                        RoadSpec.Waypoint wp = wps.get(remaining.get(r));
                        int d = minDistToAnchors(wp, net.flatAnchors);
                        if (d < bestDist) {
                            bestDist = d;
                            bestIdxInList = r;
                        }
                    }
                    int wpIdx = remaining.remove(bestIdxInList);
                    RoadSpec.Waypoint branchWp = wps.get(wpIdx);

                    // Already covered by the existing trunk?
                    if (isWaypointCoveredByFlatAnchor(branchWp, net.flatAnchors, spec.width())) {
                        continue;
                    }

                    List<Long> branchStarts = validGradedEndpointAnchors(spec, survey, branchWp, net, false, false, false);
                    List<Long> trunkGoals = new ArrayList<>(net.flatAnchors);
                    if (branchStarts.isEmpty() || trunkGoals.isEmpty()) {
                        allConnected = false;
                        break;
                    }
                    SearchWeights branchW = NETWORK_TRUNK_STRATEGIES.get(0); // min-material branch to optimal junction
                    List<GradedStep> branchSteps = searchGradedAnchors(spec, survey, branchStarts, trunkGoals,
                            branchWp.x(), branchWp.z(), a.x(), a.z(), branchW, net, false, false, false);
                    if (branchSteps == null) {
                        allConnected = false;
                        break;
                    }
                    // Determine if this branch connected at an interior shared junction (not merely an endpoint pad).
                    GradedStep junctionEnd = branchSteps.get(branchSteps.size() - 1);
                    boolean isSharedJunction = !isEndpointAnchor(wps, junctionEnd.ax, junctionEnd.y, junctionEnd.az, spec.width());
                    net.absorbSegment(branchSteps, spec.width(), spec.headroom(), isSharedJunction);
                }

                if (allConnected) {
                    String stratLabel = trunkW.name() + "(" + a.label() + "-" + b.label() + ")";
                    RoadAlignment cand = evaluateGradedCandidate(spec, survey, stratLabel, net, true);
                    recordUnique(uniqueByFootprint, cand);
                }
            }
        }
    }

    private static boolean isWaypointCoveredByFlatAnchor(RoadSpec.Waypoint wp, Set<Long> flatAnchors, int width) {
        for (int ox = 0; ox < width; ox++) {
            for (int oz = 0; oz < width; oz++) {
                if (flatAnchors.contains(ProtectedZone.key(wp.x() - ox, wp.deckY(), wp.z() - oz))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isEndpointAnchor(List<RoadSpec.Waypoint> wps, int ax, int y, int az, int width) {
        for (RoadSpec.Waypoint wp : wps) {
            if (wp.deckY() == y && wp.x() >= ax && wp.x() < ax + width && wp.z() >= az && wp.z() < az + width) {
                return true;
            }
        }
        return false;
    }

    private static int minDistToAnchors(RoadSpec.Waypoint wp, Set<Long> anchors) {
        int best = Integer.MAX_VALUE;
        for (long a : anchors) {
            int d = Math.abs(wp.x() - ProtectedZone.x(a))
                    + Math.abs(wp.z() - ProtectedZone.z(a))
                    + Math.abs(wp.deckY() - ProtectedZone.y(a)) * 2;
            if (d < best) best = d;
        }
        return best;
    }

    private static void recordUnique(Map<String, RoadAlignment> uniqueByFootprint, RoadAlignment cand) {
        String key = gradedFootprintSignature(cand.deckColumns());
        RoadAlignment existing = uniqueByFootprint.get(key);
        if (existing == null || compareAlignments(cand, existing) < 0) {
            uniqueByFootprint.put(key, cand);
        }
    }

    /** Evaluates exact 3D footprint, itemized BOM (full, stairs, slabs), clearings, violations, and 3D builder access. */
    private static RoadAlignment evaluateGradedCandidate(
            RoadSpec spec,
            CorridorSurvey survey,
            String strategyName,
            PartialNetwork net,
            boolean checkBuilderAccess) {
        List<DeckColumn> cols = new ArrayList<>(net.columns.values());
        List<Long> footprintCols = new ArrayList<>(cols.size());
        List<Long> placements = new ArrayList<>();
        List<Long> clearCells = new ArrayList<>();
        Set<Long> placedKeys = new HashSet<>();
        Set<Long> clearKeys = new HashSet<>();

        int fullPlaced = 0;
        int stairsPlaced = 0;
        int slabsPlaced = 0;
        int streamCols = 0;
        int protectedHits = 0;
        int clearanceHits = 0;
        int unloadedHits = 0;
        int impassableHits = 0;
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;

        for (DeckColumn dc : cols) {
            int cx = dc.x();
            int dy = dc.deckY();
            int cz = dc.z();
            SurfaceKind want = dc.surfaceKind();
            if (dy < minY) minY = dy;
            if (dy > maxY) maxY = dy;
            footprintCols.add(dc.colKey());

            int yLo = dy - (want == SurfaceKind.FULL ? 0 : 1);
            int yHi = dy + dc.requiredHeadroom();
            if (spec.isProtectedColumn(cx, cz, yLo, yHi)) {
                protectedHits++;
            }

            CellKind deckCell = survey.cellAt(cx, dy, cz);
            SurfaceKind curSurf = survey.surfaceAt(cx, dy, cz);
            CellKind belowCell = survey.cellAt(cx, dy - 1, cz);

            if (deckCell == CellKind.UNKNOWN || belowCell == CellKind.UNKNOWN) {
                unloadedHits++;
            }
            if (deckCell == CellKind.HAZARD || (want != SurfaceKind.FULL && belowCell == CellKind.HAZARD)) {
                impassableHits++;
            }
            if (deckCell == CellKind.FLUID || (deckCell.isPassableHeadroom() && belowCell == CellKind.FLUID)) {
                streamCols++;
            }

            // Support full block beneath stairs/slabs if not already solid full.
            if (want != SurfaceKind.FULL && !belowCell.isWalkableFullDeck()) {
                long sk = ProtectedZone.key(cx, dy - 1, cz);
                if (belowCell == CellKind.SOLID_NON_FULL_CLEARABLE && clearKeys.add(sk)) {
                    clearCells.add(sk);
                }
                if (placedKeys.add(sk)) {
                    placements.add(sk);
                    fullPlaced++;
                }
            }

            long dk = ProtectedZone.key(cx, dy, cz);
            if (want == SurfaceKind.FULL) {
                if (!deckCell.isWalkableFullDeck()) {
                    if (deckCell == CellKind.SOLID_NON_FULL_CLEARABLE && clearKeys.add(dk)) {
                        clearCells.add(dk);
                    }
                    if (placedKeys.add(dk)) {
                        placements.add(dk);
                        fullPlaced++;
                    }
                }
            } else {
                if (curSurf != want) {
                    if (deckCell.isClearableObstacle() && clearKeys.add(dk)) {
                        clearCells.add(dk);
                    }
                    if (placedKeys.add(dk)) {
                        placements.add(dk);
                        if (want.isStair()) stairsPlaced++;
                        else if (want.isSlab()) slabsPlaced++;
                        else fullPlaced++;
                    }
                }
            }

            for (int h = 1; h <= dc.requiredHeadroom(); h++) {
                CellKind above = survey.cellAt(cx, dy + h, cz);
                if (above == CellKind.UNKNOWN) {
                    unloadedHits++;
                } else if (above.isPassableHeadroom()) {
                    // ok
                } else if (above.isClearableObstacle()) {
                    long hk = ProtectedZone.key(cx, dy + h, cz);
                    if (clearKeys.add(hk)) {
                        clearCells.add(hk);
                    }
                } else {
                    clearanceHits++;
                }
            }
        }

        if (minY == Integer.MAX_VALUE) {
            minY = spec.deckY();
            maxY = spec.deckY();
        }
        int totalPlaced = fullPlaced + stairsPlaced + slabsPlaced;

        List<Detail> violations = new ArrayList<>();
        if (unloadedHits > 0) {
            violations.add(new Detail(Kind.UNLOADED_TERRAIN,
                    unloadedHits + " footprint cell(s) are unloaded", unloadedHits, 0));
        }
        if (protectedHits > 0) {
            violations.add(new Detail(Kind.PROTECTED_ZONE,
                    protectedHits + " footprint column(s) intersect a protected plot", protectedHits, 0));
        }
        if (clearanceHits > 0) {
            violations.add(new Detail(Kind.CLEARANCE_BLOCKED,
                    clearanceHits + " footprint headroom cell(s) are blocked by unbreakable/fluid obstacles", clearanceHits, 0));
        }
        if (impassableHits > 0) {
            violations.add(new Detail(Kind.TERRAIN_IMPASSABLE,
                    impassableHits + " footprint cell(s) hit impassable hazards", impassableHits, 0));
        }
        if (totalPlaced > spec.maxPlacedBlocks()) {
            violations.add(new Detail(Kind.BUDGET_EXCEEDED,
                    String.format(Locale.ROOT, "Alignment requires %d placed blocks (full=%d, stairs=%d, slabs=%d), exceeding budget of %d",
                            totalPlaced, fullPlaced, stairsPlaced, slabsPlaced, spec.maxPlacedBlocks()),
                    totalPlaced, spec.maxPlacedBlocks()));
        }

        BuilderAccessPlan accessPlan = null;
        if (checkBuilderAccess && violations.isEmpty()) {
            accessPlan = BuilderAccessPlan.planGraded(spec, survey, cols);
            if (!accessPlan.feasible()) {
                violations.add(new Detail(Kind.BUILDER_ACCESS_BLOCKED, accessPlan.refusalReason()));
            }
        }

        boolean feasible = violations.isEmpty();
        double score = totalPlaced * 100.0 + clearCells.size() * 6.0 + net.totalSteps * 1.0 + net.totalTurns * 0.5;
        return new RoadAlignment(
                strategyName, spec.deckY(), minY, maxY, spec.width(), spec.headroom(),
                net.allAnchorSteps, footprintCols, cols, placements, clearCells,
                totalPlaced, fullPlaced, stairsPlaced, slabsPlaced, clearCells.size(),
                streamCols, net.totalSteps, net.totalTurns, net.segments, net.junctions,
                feasible, violations, accessPlan, score);
    }

    private static List<Long> validGradedEndpointAnchors(
            RoadSpec spec,
            CorridorSurvey survey,
            RoadSpec.Waypoint wp,
            PartialNetwork existing,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        int w = spec.width();
        int dy = wp.deckY();
        List<Long> out = new ArrayList<>();
        for (int ox = 0; ox < w; ox++) {
            for (int oz = 0; oz < w; oz++) {
                int ax = wp.x() - ox;
                int az = wp.z() - oz;
                boolean ok = true;
                for (int dx = 0; dx < w && ok; dx++) {
                    for (int dz = 0; dz < w && ok; dz++) {
                        int cx = ax + dx;
                        int cz = az + dz;
                        if (existing != null && existing.isLockedConflict(cx, cz, dy, SurfaceKind.FULL)) {
                            ok = false;
                            break;
                        }
                        if (survey.evaluateColumnAt(spec, cx, dy, cz, SurfaceKind.FULL, spec.headroom(),
                                ignoreProtected, ignoreClearance, ignoreUnloaded) < 0) {
                            ok = false;
                        }
                    }
                }
                if (ok) {
                    out.add(ProtectedZone.key(ax, dy, az));
                }
            }
        }
        return out;
    }

    /**
     * 3D graded A* over {@code (ax, az, y, subState)} anchors supporting flat turns, 1:1 stair runs,
     * 1:2 slab ramps, and zero-cost reuse of existing {@code FLAT} trunk columns.
     */
    private static List<GradedStep> searchGradedAnchors(
            RoadSpec spec,
            CorridorSurvey survey,
            List<Long> startAnchors3d,
            List<Long> goalAnchors3d,
            int originX, int originZ,
            int refEndX, int refEndZ,
            SearchWeights weights,
            PartialNetwork existing,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        int w = spec.width();
        int aMinX = survey.minX;
        int aMaxX = survey.maxX - (w - 1);
        int aMinZ = survey.minZ;
        int aMaxZ = survey.maxZ - (w - 1);
        int minDY = survey.minDeckY;
        int maxDY = survey.maxDeckY;
        if (aMaxX < aMinX || aMaxZ < aMinZ || maxDY < minDY) {
            return null;
        }
        int aSizeZ = aMaxZ - aMinZ + 1;
        int aSizeY = maxDY - minDY + 1;

        Set<Long> goalSet = new HashSet<>(goalAnchors3d.size() * 2);
        int[] gx = new int[goalAnchors3d.size()];
        int[] gy = new int[goalAnchors3d.size()];
        int[] gz = new int[goalAnchors3d.size()];
        for (int i = 0; i < goalAnchors3d.size(); i++) {
            long gk = goalAnchors3d.get(i);
            goalSet.add(gk);
            gx[i] = ProtectedZone.x(gk);
            gy[i] = ProtectedZone.y(gk);
            gz[i] = ProtectedZone.z(gk);
        }

        double axisDx = refEndX - originX;
        double axisDz = refEndZ - originZ;
        double axisLen = Math.hypot(axisDx, axisDz);
        double perpX = axisLen > 1e-6 ? -axisDz / axisLen : 0.0;
        double perpZ = axisLen > 1e-6 ? axisDx / axisLen : 0.0;

        boolean allowStairs = spec.allowStairs();
        boolean allowSlabs = spec.allowSlabs();
        int headroom = spec.headroom();

        Map<Long, Double> bestG = new HashMap<>(4096);
        Map<Long, Long> parent = new HashMap<>(4096);
        Map<Long, Byte> enterDir = new HashMap<>(4096);
        PriorityQueue<GradedSearchNode> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));

        for (long sa : startAnchors3d) {
            int sx = ProtectedZone.x(sa);
            int sy = ProtectedZone.y(sa);
            int sz = ProtectedZone.z(sa);
            if (sx < aMinX || sx > aMaxX || sz < aMinZ || sz > aMaxZ || sy < minDY || sy > maxDY) continue;

            int initPlace = 0;
            int initClear = 0;
            boolean ok = true;
            for (int dx = 0; dx < w && ok; dx++) {
                for (int dz = 0; dz < w && ok; dz++) {
                    int cx = sx + dx, cz = sz + dz;
                    if (existing != null && existing.alreadyHasFull(cx, cz, sy)) continue;
                    int eval = survey.evaluateColumnAt(spec, cx, sy, cz, SurfaceKind.FULL, headroom,
                            ignoreProtected, ignoreClearance, ignoreUnloaded);
                    if (eval < 0) {
                        ok = false;
                    } else {
                        initPlace += (eval >>> 8);
                        initClear += (eval & 0xFF);
                    }
                }
            }
            if (!ok) continue;
            long stateKey = packState(sx - aMinX, sz - aMinZ, sy - minDY, SUB_FLAT, aSizeZ, aSizeY);
            double g0 = initPlace * weights.placeWeight() + initClear * weights.clearWeight();
            double h0 = gradedHeuristic(sx, sy, sz, gx, gy, gz, weights.stepWeight());
            bestG.put(stateKey, g0);
            open.add(new GradedSearchNode(stateKey, sx, sy, sz, SUB_FLAT, g0, g0 + h0));
        }

        long goalStateKey = -1L;
        int expansions = 0;
        final int maxExpansions = 180_000;

        while (!open.isEmpty() && ++expansions <= maxExpansions) {
            GradedSearchNode cur = open.poll();
            Double knownG = bestG.get(cur.stateKey);
            if (knownG == null || cur.g > knownG + 1e-9) {
                continue;
            }
            if (cur.sub == SUB_FLAT && goalSet.contains(ProtectedZone.key(cur.ax, cur.y, cur.az))) {
                goalStateKey = cur.stateKey;
                break;
            }
            byte prevDir = enterDir.getOrDefault(cur.stateKey, (byte) -1);

            if (cur.sub == SUB_FLAT) {
                // Can move in all 4 cardinal directions: flat, stair up/down, or slab up/down.
                for (int d = 0; d < 4; d++) {
                    int nx = cur.ax + CARDINAL[d][0];
                    int nz = cur.az + CARDINAL[d][1];
                    if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) continue;

                    // 1. Flat step at cur.y
                    tryExpand(spec, survey, existing, cur, nx, nz, cur.y, SUB_FLAT, d,
                            cur.y, SurfaceKind.FULL, headroom, false,
                            aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                            originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                            ignoreProtected, ignoreClearance, ignoreUnloaded,
                            bestG, parent, enterDir, open);

                    // 2. Ascend +1 via stair or slab (requires extra +1 headroom on trailing columns at cur.y)
                    if (cur.y + 1 <= maxDY && (allowStairs || allowSlabs)) {
                        int trailExtraClear = trailingExtraHeadroomClear(spec, survey, cur.ax, cur.az, cur.y, d, w, headroom,
                                ignoreProtected, ignoreClearance, ignoreUnloaded);
                        if (trailExtraClear >= 0) {
                            if (allowStairs) {
                                SurfaceKind upStair = SurfaceKind.stairFacing(CARDINAL[d][0], CARDINAL[d][1]);
                                tryExpand(spec, survey, existing, cur, nx, nz, cur.y + 1, SUB_STAIR_UP_BASE + d, d,
                                        cur.y + 1, upStair, headroom, false,
                                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                                        bestG, parent, enterDir, open, trailExtraClear, weights.stairBonus());
                            }
                            if (allowSlabs) {
                                tryExpand(spec, survey, existing, cur, nx, nz, cur.y + 1, SUB_SLAB_UP_BASE + d, d,
                                        cur.y + 1, SurfaceKind.SLAB_BOTTOM, headroom, false,
                                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                                        bestG, parent, enterDir, open, trailExtraClear, weights.slabBonus());
                            }
                        }
                    }

                    // 3. Descend -1 via stair or slab (placed at cur.y, facing opposite(d))
                    if (cur.y - 1 >= minDY && (allowStairs || allowSlabs)) {
                        if (allowStairs) {
                            int opp = OPPOSITE[d];
                            SurfaceKind downStair = SurfaceKind.stairFacing(CARDINAL[opp][0], CARDINAL[opp][1]);
                            tryExpand(spec, survey, existing, cur, nx, nz, cur.y - 1, SUB_STAIR_DOWN_BASE + d, d,
                                    cur.y, downStair, headroom, false,
                                    aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                                    originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                                    ignoreProtected, ignoreClearance, ignoreUnloaded,
                                    bestG, parent, enterDir, open, 0, weights.stairBonus());
                        }
                        if (allowSlabs) {
                            tryExpand(spec, survey, existing, cur, nx, nz, cur.y - 1, SUB_SLAB_DOWN_BASE + d, d,
                                    cur.y, SurfaceKind.SLAB_BOTTOM, headroom, false,
                                    aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                                    originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                                    ignoreProtected, ignoreClearance, ignoreUnloaded,
                                    bestG, parent, enterDir, open, 0, weights.slabBonus());
                        }
                    }
                }
            } else if (cur.sub >= SUB_STAIR_UP_BASE && cur.sub < SUB_STAIR_UP_BASE + 4) {
                int d = cur.sub - SUB_STAIR_UP_BASE;
                int nx = cur.ax + CARDINAL[d][0];
                int nz = cur.az + CARDINAL[d][1];
                if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) continue;

                // Option A: continue 1:1 staircase in same direction d
                if (allowStairs && cur.y + 1 <= maxDY) {
                    int trailExtraClear = trailingExtraHeadroomClear(spec, survey, cur.ax, cur.az, cur.y, d, w, headroom,
                            ignoreProtected, ignoreClearance, ignoreUnloaded);
                    if (trailExtraClear >= 0) {
                        SurfaceKind upStair = SurfaceKind.stairFacing(CARDINAL[d][0], CARDINAL[d][1]);
                        tryExpand(spec, survey, existing, cur, nx, nz, cur.y + 1, SUB_STAIR_UP_BASE + d, d,
                                cur.y + 1, upStair, headroom, false,
                                aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                                originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                                ignoreProtected, ignoreClearance, ignoreUnloaded,
                                bestG, parent, enterDir, open, trailExtraClear, weights.stairBonus());
                    }
                }
                // Option B: level out onto FULL at cur.y
                int nextSub = w <= 1 ? SUB_FLAT : (SUB_LANDING1_BASE + d);
                tryExpand(spec, survey, existing, cur, nx, nz, cur.y, nextSub, d,
                        cur.y, SurfaceKind.FULL, headroom, false,
                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                        bestG, parent, enterDir, open);
            } else if (cur.sub >= SUB_SLAB_UP_BASE && cur.sub < SUB_SLAB_UP_BASE + 4) {
                int d = cur.sub - SUB_SLAB_UP_BASE;
                int nx = cur.ax + CARDINAL[d][0];
                int nz = cur.az + CARDINAL[d][1];
                if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) continue;
                int nextSub = w <= 1 ? SUB_FLAT : (SUB_LANDING1_BASE + d);
                tryExpand(spec, survey, existing, cur, nx, nz, cur.y, nextSub, d,
                        cur.y, SurfaceKind.FULL, headroom, false,
                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                        bestG, parent, enterDir, open);
            } else if (cur.sub >= SUB_STAIR_DOWN_BASE && cur.sub < SUB_STAIR_DOWN_BASE + 4) {
                int d = cur.sub - SUB_STAIR_DOWN_BASE;
                int nx = cur.ax + CARDINAL[d][0];
                int nz = cur.az + CARDINAL[d][1];
                if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) continue;

                // Option A: continue 1:1 descending staircase (place stair at cur.y, move to cur.y - 1)
                if (allowStairs && cur.y - 1 >= minDY) {
                    int opp = OPPOSITE[d];
                    SurfaceKind downStair = SurfaceKind.stairFacing(CARDINAL[opp][0], CARDINAL[opp][1]);
                    // Leading stair at cur.y also needs +1 headroom for reverse ascent to cur.y + 1.
                    tryExpand(spec, survey, existing, cur, nx, nz, cur.y - 1, SUB_STAIR_DOWN_BASE + d, d,
                            cur.y, downStair, headroom + 1, false,
                            aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                            originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                            ignoreProtected, ignoreClearance, ignoreUnloaded,
                            bestG, parent, enterDir, open, 0, weights.stairBonus());
                }
                // Option B: level out onto FULL at cur.y (needs +1 headroom for reverse ascent to stair at cur.y + 1)
                int nextSub = w <= 1 ? SUB_FLAT : (SUB_LANDING1_BASE + d);
                tryExpand(spec, survey, existing, cur, nx, nz, cur.y, nextSub, d,
                        cur.y, SurfaceKind.FULL, headroom + 1, false,
                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                        bestG, parent, enterDir, open);
            } else if (cur.sub >= SUB_SLAB_DOWN_BASE && cur.sub < SUB_SLAB_DOWN_BASE + 4) {
                int d = cur.sub - SUB_SLAB_DOWN_BASE;
                int nx = cur.ax + CARDINAL[d][0];
                int nz = cur.az + CARDINAL[d][1];
                if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) continue;
                int nextSub = w <= 1 ? SUB_FLAT : (SUB_LANDING1_BASE + d);
                tryExpand(spec, survey, existing, cur, nx, nz, cur.y, nextSub, d,
                        cur.y, SurfaceKind.FULL, headroom + 1, false,
                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                        bestG, parent, enterDir, open);
            } else if (cur.sub >= SUB_LANDING1_BASE && cur.sub < SUB_LANDING1_BASE + 4) {
                int d = cur.sub - SUB_LANDING1_BASE;
                int nx = cur.ax + CARDINAL[d][0];
                int nz = cur.az + CARDINAL[d][1];
                if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) continue;

                // Option A: finish 2x2 flat landing -> FLAT
                tryExpand(spec, survey, existing, cur, nx, nz, cur.y, SUB_FLAT, d,
                        cur.y, SurfaceKind.FULL, headroom, false,
                        aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                        originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                        ignoreProtected, ignoreClearance, ignoreUnloaded,
                        bestG, parent, enterDir, open);

                // Option B: chain continuous 1:2 slab ascent (FULL -> SLAB -> FULL -> SLAB)
                if (allowSlabs && cur.y + 1 <= maxDY) {
                    int trailExtraClear = trailingExtraHeadroomClear(spec, survey, cur.ax, cur.az, cur.y, d, w, headroom,
                            ignoreProtected, ignoreClearance, ignoreUnloaded);
                    if (trailExtraClear >= 0) {
                        tryExpand(spec, survey, existing, cur, nx, nz, cur.y + 1, SUB_SLAB_UP_BASE + d, d,
                                cur.y + 1, SurfaceKind.SLAB_BOTTOM, headroom, false,
                                aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                                originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                                ignoreProtected, ignoreClearance, ignoreUnloaded,
                                bestG, parent, enterDir, open, trailExtraClear, weights.slabBonus());
                    }
                }
                // Option C: chain continuous 1:2 slab descent
                if (allowSlabs && cur.y - 1 >= minDY) {
                    tryExpand(spec, survey, existing, cur, nx, nz, cur.y - 1, SUB_SLAB_DOWN_BASE + d, d,
                            cur.y, SurfaceKind.SLAB_BOTTOM, headroom, false,
                            aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                            originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                            ignoreProtected, ignoreClearance, ignoreUnloaded,
                            bestG, parent, enterDir, open, 0, weights.slabBonus());
                }
            }
        }

        if (goalStateKey < 0L) {
            return null;
        }

        List<GradedStep> path = new ArrayList<>();
        for (Long sk = goalStateKey; sk != null; sk = parent.get(sk)) {
            path.add(unpackState(sk, aMinX, aMinZ, minDY, aSizeZ, aSizeY));
        }
        Collections.reverse(path);
        return path;
    }

    private static void tryExpand(
            RoadSpec spec, CorridorSurvey survey, PartialNetwork existing,
            GradedSearchNode cur, int nx, int nz, int ny, int nextSub, int d,
            int leadDeckY, SurfaceKind leadSurf, int clearHeadroom, boolean unused,
            int aMinX, int aMinZ, int minDY, int aSizeZ, int aSizeY,
            int originX, int originZ, double perpX, double perpZ,
            int[] gx, int[] gy, int[] gz, byte prevDir, SearchWeights weights,
            boolean ignoreProtected, boolean ignoreClearance, boolean ignoreUnloaded,
            Map<Long, Double> bestG, Map<Long, Long> parent, Map<Long, Byte> enterDir,
            PriorityQueue<GradedSearchNode> open) {
        tryExpand(spec, survey, existing, cur, nx, nz, ny, nextSub, d,
                leadDeckY, leadSurf, clearHeadroom, unused,
                aMinX, aMinZ, minDY, aSizeZ, aSizeY,
                originX, originZ, perpX, perpZ, gx, gy, gz, prevDir, weights,
                ignoreProtected, ignoreClearance, ignoreUnloaded,
                bestG, parent, enterDir, open, 0, 0.0);
    }

    private static void tryExpand(
            RoadSpec spec, CorridorSurvey survey, PartialNetwork existing,
            GradedSearchNode cur, int nx, int nz, int ny, int nextSub, int d,
            int leadDeckY, SurfaceKind leadSurf, int clearHeadroom, boolean unused,
            int aMinX, int aMinZ, int minDY, int aSizeZ, int aSizeY,
            int originX, int originZ, double perpX, double perpZ,
            int[] gx, int[] gy, int[] gz, byte prevDir, SearchWeights weights,
            boolean ignoreProtected, boolean ignoreClearance, boolean ignoreUnloaded,
            Map<Long, Double> bestG, Map<Long, Long> parent, Map<Long, Byte> enterDir,
            PriorityQueue<GradedSearchNode> open,
            int extraTrailClears,
            double slopePreferencePenalty) {
        int w = spec.width();
        int addPlace = 0;
        int addClear = extraTrailClears;

        for (int k = 0; k < w; k++) {
            int cx = leadColX(cur.ax, d, w, k);
            int cz = leadColZ(cur.az, d, w, k);
            if (existing != null) {
                if (existing.isLockedConflict(cx, cz, leadDeckY, leadSurf)) {
                    return;
                }
                if (existing.alreadyHasFull(cx, cz, leadDeckY)) {
                    continue; // free reuse of existing flat trunk column!
                }
            }
            int eval = survey.evaluateColumnAt(spec, cx, leadDeckY, cz, leadSurf, clearHeadroom,
                    ignoreProtected, ignoreClearance, ignoreUnloaded);
            if (eval < 0) {
                return;
            }
            addPlace += (eval >>> 8);
            addClear += (eval & 0xFF);
        }

        double stepCost = weights.stepWeight()
                + addPlace * weights.placeWeight()
                + addClear * weights.clearWeight()
                + slopePreferencePenalty
                + (prevDir >= 0 && prevDir != d ? weights.turnWeight() : 0.0);

        if (weights.lateralBias() != 0.0) {
            double signedOffset = (nx - originX) * perpX + (nz - originZ) * perpZ;
            if (weights.lateralBias() > 0 && signedOffset < 0) {
                stepCost += (-signedOffset) * weights.lateralBias();
            } else if (weights.lateralBias() < 0 && signedOffset > 0) {
                stepCost += signedOffset * (-weights.lateralBias());
            }
        }

        long nStateKey = packState(nx - aMinX, nz - aMinZ, ny - minDY, nextSub, aSizeZ, aSizeY);
        double ng = cur.g + stepCost;
        Double oldG = bestG.get(nStateKey);
        if (oldG == null || ng + 1e-9 < oldG) {
            bestG.put(nStateKey, ng);
            parent.put(nStateKey, cur.stateKey);
            enterDir.put(nStateKey, (byte) d);
            double nf = ng + gradedHeuristic(nx, ny, nz, gx, gy, gz, weights.stepWeight());
            open.add(new GradedSearchNode(nStateKey, nx, ny, nz, nextSub, ng, nf));
        }
    }

    /**
     * Checks that the trailing {@code w} columns immediately behind the ascending step have clearable/passable
     * headroom at {@code y + headroom + 1} (prevents player head-bonking while stepping up onto a stair or slab).
     * Returns number of extra clearable blocks needed, or {@code -1} if blocked/protected.
     */
    private static int trailingExtraHeadroomClear(
            RoadSpec spec, CorridorSurvey survey,
            int ax, int az, int y, int dir, int w, int headroom,
            boolean ignoreProtected, boolean ignoreClearance, boolean ignoreUnloaded) {
        int checkY = y + headroom + 1;
        if (checkY > survey.maxY) return -1;
        int extraClears = 0;
        for (int k = 0; k < w; k++) {
            int tx = trailEdgeX(ax, dir, w, k);
            int tz = trailEdgeZ(az, dir, w, k);
            if (!ignoreProtected && spec.isProtected(tx, checkY, tz)) {
                return -1;
            }
            CellKind ck = survey.cellAt(tx, checkY, tz);
            if (ck == CellKind.UNKNOWN) {
                if (!ignoreUnloaded) return -1;
            } else if (ck.isPassableHeadroom()) {
                // clear
            } else if (ck.isClearableObstacle()) {
                extraClears++;
            } else {
                if (!ignoreClearance) return -1;
            }
        }
        return extraClears;
    }

    private static int leadColX(int ax, int d, int w, int k) {
        return switch (d) {
            case 0 -> ax + w;     // +X
            case 1 -> ax - 1;     // -X
            default -> ax + k;    // +Z or -Z
        };
    }

    private static int leadColZ(int az, int d, int w, int k) {
        return switch (d) {
            case 2 -> az + w;     // +Z
            case 3 -> az - 1;     // -Z
            default -> az + k;    // +X or -X
        };
    }

    /** The leading edge of the CURRENT anchor (which sits immediately behind the next step's leading edge). */
    private static int trailEdgeX(int ax, int d, int w, int k) {
        return switch (d) {
            case 0 -> ax + w - 1; // +X
            case 1 -> ax;         // -X
            default -> ax + k;
        };
    }

    private static int trailEdgeZ(int az, int d, int w, int k) {
        return switch (d) {
            case 2 -> az + w - 1; // +Z
            case 3 -> az;         // -Z
            default -> az + k;
        };
    }

    private static int stepDir(int ax0, int az0, int ax1, int az1) {
        int dx = ax1 - ax0;
        int dz = az1 - az0;
        if (dx == 1 && dz == 0) return 0;
        if (dx == -1 && dz == 0) return 1;
        if (dx == 0 && dz == 1) return 2;
        if (dx == 0 && dz == -1) return 3;
        return -1;
    }

    private static int leadingDeckY(GradedStep step) {
        if (step.sub >= SUB_STAIR_DOWN_BASE && step.sub < SUB_SLAB_DOWN_BASE + 4) {
            return step.y + 1;
        }
        return step.y;
    }

    private static SurfaceKind leadingSurface(GradedStep step) {
        if (step.sub >= SUB_STAIR_UP_BASE && step.sub < SUB_STAIR_UP_BASE + 4) {
            int d = step.sub - SUB_STAIR_UP_BASE;
            return SurfaceKind.stairFacing(CARDINAL[d][0], CARDINAL[d][1]);
        }
        if (step.sub >= SUB_SLAB_UP_BASE && step.sub < SUB_SLAB_UP_BASE + 4) {
            return SurfaceKind.SLAB_BOTTOM;
        }
        if (step.sub >= SUB_STAIR_DOWN_BASE && step.sub < SUB_STAIR_DOWN_BASE + 4) {
            int opp = OPPOSITE[step.sub - SUB_STAIR_DOWN_BASE];
            return SurfaceKind.stairFacing(CARDINAL[opp][0], CARDINAL[opp][1]);
        }
        if (step.sub >= SUB_SLAB_DOWN_BASE && step.sub < SUB_SLAB_DOWN_BASE + 4) {
            return SurfaceKind.SLAB_BOTTOM;
        }
        return SurfaceKind.FULL;
    }

    private static long packState(int ox, int oz, int oy, int sub, int sizeZ, int sizeY) {
        return (((long) ox * sizeZ + oz) * sizeY + oy) * NUM_SUB_STATES + sub;
    }

    private static GradedStep unpackState(long key, int aMinX, int aMinZ, int minDY, int sizeZ, int sizeY) {
        int sub = (int) (key % NUM_SUB_STATES);
        long rem = key / NUM_SUB_STATES;
        int oy = (int) (rem % sizeY);
        rem /= sizeY;
        int oz = (int) (rem % sizeZ);
        int ox = (int) (rem / sizeZ);
        return new GradedStep(aMinX + ox, aMinZ + oz, minDY + oy, sub);
    }

    private static double gradedHeuristic(int x, int y, int z, int[] gx, int[] gy, int[] gz, double stepWeight) {
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < gx.length; i++) {
            int hd = Math.abs(x - gx[i]) + Math.abs(z - gz[i]);
            int vd = Math.abs(y - gy[i]);
            // Admissible: climbing/descending vd blocks takes at least vd horizontal steps.
            int d = Math.max(hd, vd);
            if (d < best) best = d;
        }
        return best * stepWeight;
    }

    private static int countGradedTurns(List<GradedStep> steps) {
        if (steps.size() < 3) return 0;
        int turns = 0;
        int prevDx = steps.get(1).ax - steps.get(0).ax;
        int prevDz = steps.get(1).az - steps.get(0).az;
        for (int i = 2; i < steps.size(); i++) {
            int dx = steps.get(i).ax - steps.get(i - 1).ax;
            int dz = steps.get(i).az - steps.get(i - 1).az;
            if (dx != prevDx || dz != prevDz) {
                turns++;
                prevDx = dx;
                prevDz = dz;
            }
        }
        return turns;
    }

    private static String gradedFootprintSignature(List<DeckColumn> cols) {
        long[] sig = new long[cols.size()];
        for (int i = 0; i < cols.size(); i++) {
            DeckColumn c = cols.get(i);
            sig[i] = (ProtectedZone.key(c.x(), c.deckY(), c.z()) << 3) | (c.surfaceKind().ordinal() & 7L);
        }
        Arrays.sort(sig);
        return Arrays.toString(sig);
    }

    private static List<Detail> diagnoseGradedInfeasibility(
            RoadSpec spec,
            CorridorSurvey survey,
            List<RoadAlignment> constrainedCandidates) {
        List<Detail> details = new ArrayList<>();
        Set<Kind> seen = new HashSet<>();

        RoadAlignment minPlacedCandidate = null;
        RoadAlignment accessBlockedCandidate = null;
        for (RoadAlignment c : constrainedCandidates) {
            boolean onlyBudget = !c.violations().isEmpty()
                    && c.violations().stream().allMatch(v -> v.kind() == Kind.BUDGET_EXCEEDED);
            if (onlyBudget && (minPlacedCandidate == null || c.placedBlockCount() < minPlacedCandidate.placedBlockCount())) {
                minPlacedCandidate = c;
            }
            boolean onlyAccess = !c.violations().isEmpty()
                    && c.violations().stream().allMatch(v -> v.kind() == Kind.BUILDER_ACCESS_BLOCKED);
            if (onlyAccess && accessBlockedCandidate == null) {
                accessBlockedCandidate = c;
            }
        }

        if (accessBlockedCandidate != null) {
            for (Detail v : accessBlockedCandidate.violations()) {
                if (seen.add(v.kind())) details.add(v);
            }
            return details;
        }

        if (minPlacedCandidate != null) {
            details.add(new Detail(Kind.BUDGET_EXCEEDED,
                    String.format(Locale.ROOT,
                            "Minimum feasible graded alignment respecting protected zones requires %d placed blocks (full=%d, stairs=%d, slabs=%d), exceeding budget of %d",
                            minPlacedCandidate.placedBlockCount(),
                            minPlacedCandidate.fullBlocksPlaced(),
                            minPlacedCandidate.stairsPlaced(),
                            minPlacedCandidate.slabsPlaced(),
                            spec.maxPlacedBlocks()),
                    minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks()));
            seen.add(Kind.BUDGET_EXCEEDED);

            if (!spec.protectedZones().isEmpty()) {
                RoadAlignment noProt = findMinMaterialGradedRelaxed(spec, survey, true, false, false);
                if (noProt != null && noProt.placedBlockCount() <= spec.maxPlacedBlocks()) {
                    details.add(new Detail(Kind.PROTECTED_ZONE,
                            String.format(Locale.ROOT,
                                    "Protected plot blocks shorter %d-block network (detour requires %d > %d)",
                                    noProt.placedBlockCount(), minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks()),
                            minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks()));
                    seen.add(Kind.PROTECTED_ZONE);
                }
            }
            return details;
        }

        if (!spec.protectedZones().isEmpty()) {
            RoadAlignment noProt = findMinMaterialGradedRelaxed(spec, survey, true, false, false);
            if (noProt != null) {
                details.add(new Detail(Kind.PROTECTED_ZONE,
                        String.format(Locale.ROOT, "Protected plot blocks all 2-wide graded alignments (unblocked requires %d placed blocks)",
                                noProt.placedBlockCount()),
                        noProt.placedBlockCount(), spec.maxPlacedBlocks()));
                seen.add(Kind.PROTECTED_ZONE);
                if (noProt.placedBlockCount() > spec.maxPlacedBlocks() && seen.add(Kind.BUDGET_EXCEEDED)) {
                    details.add(new Detail(Kind.BUDGET_EXCEEDED,
                            String.format(Locale.ROOT, "Even without protected plots, minimum network needs %d placed blocks > budget %d",
                                    noProt.placedBlockCount(), spec.maxPlacedBlocks()),
                            noProt.placedBlockCount(), spec.maxPlacedBlocks()));
                }
            }
        }

        RoadAlignment noClear = findMinMaterialGradedRelaxed(spec, survey, false, true, false);
        if (noClear != null && seen.add(Kind.CLEARANCE_BLOCKED)) {
            details.add(new Detail(Kind.CLEARANCE_BLOCKED,
                    "Headroom clearance (" + spec.headroom() + " blocks) is blocked by unbreakable or fluid obstructions across the corridor"));
        }

        if (survey.unloadedColumns > 0) {
            RoadAlignment noUnloaded = findMinMaterialGradedRelaxed(spec, survey, false, false, true);
            if (noUnloaded != null && seen.add(Kind.UNLOADED_TERRAIN)) {
                details.add(new Detail(Kind.UNLOADED_TERRAIN,
                        survey.unloadedColumns + " unloaded corridor column(s) prevent complete survey",
                        survey.unloadedColumns, 0));
            }
        }

        if (details.isEmpty()) {
            details.add(new Detail(Kind.TERRAIN_IMPASSABLE,
                    "No 2-wide graded no-jump alignment connects all waypoints within corridor margin " + spec.corridorMargin()));
        }
        return details;
    }

    private static RoadAlignment findMinMaterialGradedRelaxed(
            RoadSpec spec, CorridorSurvey survey,
            boolean ignoreProtected, boolean ignoreClearance, boolean ignoreUnloaded) {
        List<RoadSpec.Waypoint> wps = spec.waypoints();
        PartialNetwork net = new PartialNetwork();
        List<Long> s0 = validGradedEndpointAnchors(spec, survey, wps.get(0), null, ignoreProtected, ignoreClearance, ignoreUnloaded);
        List<Long> g1 = validGradedEndpointAnchors(spec, survey, wps.get(1), null, ignoreProtected, ignoreClearance, ignoreUnloaded);
        if (s0.isEmpty() || g1.isEmpty()) return null;
        List<GradedStep> first = searchGradedAnchors(spec, survey, s0, g1,
                wps.get(0).x(), wps.get(0).z(), wps.get(1).x(), wps.get(1).z(),
                STRATEGIES.get(0), null, ignoreProtected, ignoreClearance, ignoreUnloaded);
        if (first == null) return null;
        net.absorbSegment(first, spec.width(), spec.headroom(), false);

        for (int i = 2; i < wps.size(); i++) {
            RoadSpec.Waypoint wp = wps.get(i);
            if (isWaypointCoveredByFlatAnchor(wp, net.flatAnchors, spec.width())) continue;
            List<Long> bs = validGradedEndpointAnchors(spec, survey, wp, net, ignoreProtected, ignoreClearance, ignoreUnloaded);
            if (bs.isEmpty()) return null;
            List<GradedStep> br = searchGradedAnchors(spec, survey, bs, new ArrayList<>(net.flatAnchors),
                    wp.x(), wp.z(), wps.get(0).x(), wps.get(0).z(),
                    STRATEGIES.get(0), net, ignoreProtected, ignoreClearance, ignoreUnloaded);
            if (br == null) return null;
            net.absorbSegment(br, spec.width(), spec.headroom(), true);
        }
        return evaluateGradedCandidate(spec, survey, "diag", net, false);
    }

    private record GradedSearchNode(long stateKey, int ax, int y, int az, int sub, double g, double f) {}

    // =========================================================================
    // Phase 7.1 Strictly-Level Fast Path (Preserved 100% intact)
    // =========================================================================

    private static PlanResult planLevelTwoEndpoint(RoadSpec spec, RoadProbe probe, long t0) {
        if (!spec.isLevelEndpoints()) {
            Detail d = new Detail(Kind.ELEVATION_MISMATCH,
                    String.format(Locale.ROOT, "Start Y=%d and end Y=%d differ by %d blocks; level no-jump deck requires matching endpoint elevation",
                            spec.startY(), spec.endY(), Math.abs(spec.endY() - spec.startY())),
                    Math.abs(spec.endY() - spec.startY()), 0);
            return new PlanResult(spec, null, false, null, List.of(), List.of(d), System.nanoTime() - t0);
        }

        CorridorSurvey survey = CorridorSurvey.survey(spec, probe);

        List<Long> startAnchors = validEndpointAnchors(spec, survey, spec.startX(), spec.startZ(), false, false, false);
        List<Long> endAnchors = validEndpointAnchors(spec, survey, spec.endX(), spec.endZ(), false, false, false);

        Map<String, RoadAlignment> uniqueByFootprint = new LinkedHashMap<>();
        if (!startAnchors.isEmpty() && !endAnchors.isEmpty()) {
            for (SearchWeights w : STRATEGIES) {
                List<Long> anchorPath = searchAnchors(spec, survey, startAnchors, endAnchors, w, false, false, false);
                if (anchorPath == null) {
                    continue;
                }
                RoadAlignment candidate = evaluateCandidate(spec, survey, w.name(), anchorPath, true);
                String fpKey = footprintSignature(candidate.footprintColumns());
                RoadAlignment existing = uniqueByFootprint.get(fpKey);
                if (existing == null || compareAlignments(candidate, existing) < 0) {
                    uniqueByFootprint.put(fpKey, candidate);
                }
            }
        }

        List<RoadAlignment> candidates = new ArrayList<>(uniqueByFootprint.values());
        candidates.sort(RoadPlanner::compareAlignments);

        RoadAlignment chosen = null;
        for (RoadAlignment c : candidates) {
            if (c.feasible()) {
                chosen = c;
                break;
            }
        }

        if (chosen != null) {
            return new PlanResult(spec, survey, true, chosen, candidates, List.of(), System.nanoTime() - t0);
        }

        List<Detail> failures = diagnoseInfeasibility(spec, survey, candidates);
        return new PlanResult(spec, survey, false, null, candidates, failures, System.nanoTime() - t0);
    }

    static RoadAlignment evaluateCandidate(
            RoadSpec spec,
            CorridorSurvey survey,
            String strategyName,
            List<Long> anchorPath,
            boolean checkBuilderAccess) {
        int w = spec.width();
        int deckY = survey.deckY;
        int headroom = survey.headroom;

        LinkedHashSet<Long> footprint = new LinkedHashSet<>();
        for (long anchor : anchorPath) {
            int ax = ProtectedZone.colX(anchor);
            int az = ProtectedZone.colZ(anchor);
            for (int dx = 0; dx < w; dx++) {
                for (int dz = 0; dz < w; dz++) {
                    footprint.add(ProtectedZone.colKey(ax + dx, az + dz));
                }
            }
        }

        List<Long> footprintList = new ArrayList<>(footprint);
        List<Long> placements = new ArrayList<>();
        List<Long> clearCells = new ArrayList<>();
        int streamCols = 0;
        int protectedHits = 0;
        int clearanceHits = 0;
        int unloadedHits = 0;
        int impassableHits = 0;

        for (long col : footprintList) {
            int cx = ProtectedZone.colX(col);
            int cz = ProtectedZone.colZ(col);
            if (survey.isProtected(cx, cz)) protectedHits++;
            if (survey.isUnloaded(cx, cz)) unloadedHits++;
            if (survey.isClearanceBlocked(cx, cz)) clearanceHits++;
            if (survey.isDeckImpassable(cx, cz)) impassableHits++;
            if (survey.isStream(cx, cz)) streamCols++;
            if (!survey.hasSolidDeck(cx, cz)) {
                placements.add(ProtectedZone.key(cx, deckY, cz));
            }
            int mask = survey.clearMask(cx, cz);
            for (int dy = 0; dy <= headroom; dy++) {
                if ((mask & (1 << dy)) != 0) {
                    clearCells.add(ProtectedZone.key(cx, deckY + dy, cz));
                }
            }
        }

        int turns = countTurns(anchorPath);
        int steps = Math.max(0, anchorPath.size() - 1);

        List<Detail> violations = new ArrayList<>();
        if (unloadedHits > 0) {
            violations.add(new Detail(Kind.UNLOADED_TERRAIN,
                    unloadedHits + " footprint column(s) are unloaded", unloadedHits, 0));
        }
        if (protectedHits > 0) {
            violations.add(new Detail(Kind.PROTECTED_ZONE,
                    protectedHits + " footprint column(s) intersect a protected plot", protectedHits, 0));
        }
        if (clearanceHits > 0) {
            violations.add(new Detail(Kind.CLEARANCE_BLOCKED,
                    clearanceHits + " footprint column(s) have unbreakable/impassable headroom obstructions", clearanceHits, 0));
        }
        if (impassableHits > 0) {
            violations.add(new Detail(Kind.TERRAIN_IMPASSABLE,
                    impassableHits + " footprint column(s) have impassable hazard deck cells", impassableHits, 0));
        }
        if (placements.size() > spec.maxPlacedBlocks()) {
            violations.add(new Detail(Kind.BUDGET_EXCEEDED,
                    String.format(Locale.ROOT, "Alignment requires %d placed blocks, exceeding budget of %d",
                            placements.size(), spec.maxPlacedBlocks()),
                    placements.size(), spec.maxPlacedBlocks()));
        }

        BuilderAccessPlan accessPlan = null;
        if (checkBuilderAccess && violations.isEmpty()) {
            accessPlan = BuilderAccessPlan.plan(spec, survey, footprintList);
            if (!accessPlan.feasible()) {
                violations.add(new Detail(Kind.BUILDER_ACCESS_BLOCKED, accessPlan.refusalReason()));
            }
        }

        boolean feasible = violations.isEmpty();
        double score = placements.size() * 100.0 + clearCells.size() * 6.0 + steps * 1.0 + turns * 0.5;
        return RoadAlignment.level(
                strategyName, deckY, w, headroom,
                anchorPath, footprintList, placements, clearCells,
                placements.size(), clearCells.size(), streamCols, steps, turns,
                feasible, violations, accessPlan, score);
    }

    private static List<Detail> diagnoseInfeasibility(
            RoadSpec spec,
            CorridorSurvey survey,
            List<RoadAlignment> constrainedCandidates) {
        List<Detail> details = new ArrayList<>();
        Set<Kind> seen = new HashSet<>();

        RoadAlignment minPlacedCandidate = null;
        RoadAlignment accessBlockedCandidate = null;
        for (RoadAlignment c : constrainedCandidates) {
            boolean onlyBudget = !c.violations().isEmpty()
                    && c.violations().stream().allMatch(v -> v.kind() == Kind.BUDGET_EXCEEDED);
            if (onlyBudget && (minPlacedCandidate == null || c.placedBlockCount() < minPlacedCandidate.placedBlockCount())) {
                minPlacedCandidate = c;
            }
            boolean onlyAccess = !c.violations().isEmpty()
                    && c.violations().stream().allMatch(v -> v.kind() == Kind.BUILDER_ACCESS_BLOCKED);
            if (onlyAccess && accessBlockedCandidate == null) {
                accessBlockedCandidate = c;
            }
        }

        if (accessBlockedCandidate != null) {
            for (Detail v : accessBlockedCandidate.violations()) {
                if (seen.add(v.kind())) details.add(v);
            }
            return details;
        }

        if (minPlacedCandidate != null) {
            Detail budgetDetail = new Detail(Kind.BUDGET_EXCEEDED,
                    String.format(Locale.ROOT, "Minimum feasible crossing respecting protected zones requires %d placed blocks, exceeding budget of %d",
                            minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks()),
                    minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks());
            details.add(budgetDetail);
            seen.add(Kind.BUDGET_EXCEEDED);

            if (!spec.protectedZones().isEmpty()) {
                RoadAlignment noProt = findMinMaterialRelaxed(spec, survey, true, false, false);
                if (noProt != null && noProt.placedBlockCount() <= spec.maxPlacedBlocks()) {
                    details.add(new Detail(Kind.PROTECTED_ZONE,
                            String.format(Locale.ROOT, "Protected plot blocks shorter %d-block crossing (detour requires %d > %d)",
                                    noProt.placedBlockCount(), minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks()),
                            minPlacedCandidate.placedBlockCount(), spec.maxPlacedBlocks()));
                    seen.add(Kind.PROTECTED_ZONE);
                }
            }
            return details;
        }

        if (!spec.protectedZones().isEmpty()) {
            RoadAlignment noProt = findMinMaterialRelaxed(spec, survey, true, false, false);
            if (noProt != null) {
                details.add(new Detail(Kind.PROTECTED_ZONE,
                        String.format(Locale.ROOT, "Protected plot blocks all 2-wide level alignments within the corridor (unblocked path needs %d placed blocks)",
                                noProt.placedBlockCount()),
                        noProt.placedBlockCount(), spec.maxPlacedBlocks()));
                seen.add(Kind.PROTECTED_ZONE);
                if (noProt.placedBlockCount() > spec.maxPlacedBlocks() && seen.add(Kind.BUDGET_EXCEEDED)) {
                    details.add(new Detail(Kind.BUDGET_EXCEEDED,
                            String.format(Locale.ROOT, "Even without protected plots, minimum crossing needs %d placed blocks > budget %d",
                                    noProt.placedBlockCount(), spec.maxPlacedBlocks()),
                            noProt.placedBlockCount(), spec.maxPlacedBlocks()));
                }
            }
        }

        RoadAlignment noClear = findMinMaterialRelaxed(spec, survey, false, true, false);
        if (noClear != null && seen.add(Kind.CLEARANCE_BLOCKED)) {
            details.add(new Detail(Kind.CLEARANCE_BLOCKED,
                    "Headroom clearance (" + spec.headroom() + " blocks above deckY=" + survey.deckY
                            + ") is blocked by unbreakable or fluid obstructions across the corridor"));
        }

        if (survey.unloadedColumns > 0) {
            RoadAlignment noUnloaded = findMinMaterialRelaxed(spec, survey, false, false, true);
            if (noUnloaded != null && seen.add(Kind.UNLOADED_TERRAIN)) {
                details.add(new Detail(Kind.UNLOADED_TERRAIN,
                        survey.unloadedColumns + " unloaded corridor column(s) prevent complete survey between endpoints",
                        survey.unloadedColumns, 0));
            }
        }

        if (details.isEmpty()) {
            RoadAlignment both = findMinMaterialRelaxed(spec, survey, true, true, false);
            if (both != null) {
                if (!spec.protectedZones().isEmpty() && seen.add(Kind.PROTECTED_ZONE)) {
                    details.add(new Detail(Kind.PROTECTED_ZONE, "Protected plot combined with overhead obstacles blocks all corridor alignments"));
                }
                if (seen.add(Kind.CLEARANCE_BLOCKED)) {
                    details.add(new Detail(Kind.CLEARANCE_BLOCKED, "Overhead clearance obstructions combined with protected plot block all corridor alignments"));
                }
            } else {
                details.add(new Detail(Kind.TERRAIN_IMPASSABLE,
                        "No 2-wide level alignment connects " + spec.startLabel() + " and " + spec.endLabel()
                                + " within bounded corridor margin " + spec.corridorMargin()));
            }
        }

        return details;
    }

    private static RoadAlignment findMinMaterialRelaxed(
            RoadSpec spec,
            CorridorSurvey survey,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        List<Long> starts = validEndpointAnchors(spec, survey, spec.startX(), spec.startZ(),
                ignoreProtected, ignoreClearance, ignoreUnloaded);
        List<Long> ends = validEndpointAnchors(spec, survey, spec.endX(), spec.endZ(),
                ignoreProtected, ignoreClearance, ignoreUnloaded);
        if (starts.isEmpty() || ends.isEmpty()) {
            return null;
        }
        List<Long> path = searchAnchors(spec, survey, starts, ends, STRATEGIES.get(0),
                ignoreProtected, ignoreClearance, ignoreUnloaded);
        if (path == null) {
            return null;
        }
        return evaluateCandidate(spec, survey, "diag", path, false);
    }

    private static List<Long> validEndpointAnchors(
            RoadSpec spec,
            CorridorSurvey survey,
            int px, int pz,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        int w = spec.width();
        List<Long> out = new ArrayList<>();
        for (int ox = 0; ox < w; ox++) {
            for (int oz = 0; oz < w; oz++) {
                int ax = px - ox;
                int az = pz - oz;
                if (isAnchorUsable(survey, ax, az, w, ignoreProtected, ignoreClearance, ignoreUnloaded)) {
                    out.add(ProtectedZone.colKey(ax, az));
                }
            }
        }
        return out;
    }

    private static boolean isAnchorUsable(
            CorridorSurvey survey,
            int ax, int az, int w,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        for (int dx = 0; dx < w; dx++) {
            for (int dz = 0; dz < w; dz++) {
                if (!survey.isColumnUsable(ax + dx, az + dz, ignoreProtected, ignoreClearance, ignoreUnloaded)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static List<Long> searchAnchors(
            RoadSpec spec,
            CorridorSurvey survey,
            List<Long> startAnchors,
            List<Long> endAnchors,
            SearchWeights weights,
            boolean ignoreProtected,
            boolean ignoreClearance,
            boolean ignoreUnloaded) {
        int w = spec.width();
        int aMinX = survey.minX;
        int aMaxX = survey.maxX - (w - 1);
        int aMinZ = survey.minZ;
        int aMaxZ = survey.maxZ - (w - 1);
        if (aMaxX < aMinX || aMaxZ < aMinZ) {
            return null;
        }
        int aSizeX = aMaxX - aMinX + 1;
        int aSizeZ = aMaxZ - aMinZ + 1;
        int totalNodes = aSizeX * aSizeZ;

        boolean[] usable = new boolean[totalNodes];
        for (int ax = aMinX; ax <= aMaxX; ax++) {
            int ox = ax - aMinX;
            for (int az = aMinZ; az <= aMaxZ; az++) {
                usable[ox * aSizeZ + (az - aMinZ)] = isAnchorUsable(survey, ax, az, w,
                        ignoreProtected, ignoreClearance, ignoreUnloaded);
            }
        }

        boolean[] isGoal = new boolean[totalNodes];
        int[] endXs = new int[endAnchors.size()];
        int[] endZs = new int[endAnchors.size()];
        for (int i = 0; i < endAnchors.size(); i++) {
            int ex = ProtectedZone.colX(endAnchors.get(i));
            int ez = ProtectedZone.colZ(endAnchors.get(i));
            endXs[i] = ex;
            endZs[i] = ez;
            int idx = (ex - aMinX) * aSizeZ + (ez - aMinZ);
            if (idx >= 0 && idx < totalNodes) {
                isGoal[idx] = true;
            }
        }

        double axisDx = spec.endX() - spec.startX();
        double axisDz = spec.endZ() - spec.startZ();
        double axisLen = Math.hypot(axisDx, axisDz);
        double perpX = axisLen > 1e-6 ? -axisDz / axisLen : 0.0;
        double perpZ = axisLen > 1e-6 ? axisDx / axisLen : 0.0;

        double[] bestG = new double[totalNodes];
        Arrays.fill(bestG, Double.POSITIVE_INFINITY);
        int[] parent = new int[totalNodes];
        Arrays.fill(parent, -1);
        byte[] enterDir = new byte[totalNodes];
        Arrays.fill(enterDir, (byte) -1);

        PriorityQueue<SearchNode> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));

        for (long sa : startAnchors) {
            int sx = ProtectedZone.colX(sa);
            int sz = ProtectedZone.colZ(sa);
            int idx = (sx - aMinX) * aSizeZ + (sz - aMinZ);
            if (idx < 0 || idx >= totalNodes || !usable[idx]) continue;

            double initPlace = 0, initClear = 0;
            for (int dx = 0; dx < w; dx++) {
                for (int dz = 0; dz < w; dz++) {
                    initPlace += survey.placedCost(sx + dx, sz + dz);
                    initClear += survey.clearCost(sx + dx, sz + dz);
                }
            }
            double g0 = initPlace * weights.placeWeight() + initClear * weights.clearWeight();
            bestG[idx] = g0;
            double h0 = heuristic(sx, sz, endXs, endZs, weights.stepWeight());
            open.add(new SearchNode(idx, g0, g0 + h0));
        }

        int goalNode = -1;
        while (!open.isEmpty()) {
            SearchNode cur = open.poll();
            if (cur.g > bestG[cur.idx] + 1e-9) {
                continue;
            }
            if (isGoal[cur.idx]) {
                goalNode = cur.idx;
                break;
            }
            int cx = aMinX + (cur.idx / aSizeZ);
            int cz = aMinZ + (cur.idx % aSizeZ);
            byte prevDir = enterDir[cur.idx];

            for (int d = 0; d < 4; d++) {
                int nx = cx + CARDINAL[d][0];
                int nz = cz + CARDINAL[d][1];
                if (nx < aMinX || nx > aMaxX || nz < aMinZ || nz > aMaxZ) {
                    continue;
                }
                int nIdx = (nx - aMinX) * aSizeZ + (nz - aMinZ);
                if (!usable[nIdx]) {
                    continue;
                }

                int addPlace = 0;
                int addClear = 0;
                if (d == 0) {
                    int colX = cx + w;
                    for (int k = 0; k < w; k++) {
                        addPlace += survey.placedCost(colX, cz + k);
                        addClear += survey.clearCost(colX, cz + k);
                    }
                } else if (d == 1) {
                    int colX = cx - 1;
                    for (int k = 0; k < w; k++) {
                        addPlace += survey.placedCost(colX, cz + k);
                        addClear += survey.clearCost(colX, cz + k);
                    }
                } else if (d == 2) {
                    int colZ = cz + w;
                    for (int k = 0; k < w; k++) {
                        addPlace += survey.placedCost(cx + k, colZ);
                        addClear += survey.clearCost(cx + k, colZ);
                    }
                } else {
                    int colZ = cz - 1;
                    for (int k = 0; k < w; k++) {
                        addPlace += survey.placedCost(cx + k, colZ);
                        addClear += survey.clearCost(cx + k, colZ);
                    }
                }

                double stepCost = weights.stepWeight()
                        + addPlace * weights.placeWeight()
                        + addClear * weights.clearWeight()
                        + (prevDir >= 0 && prevDir != d ? weights.turnWeight() : 0.0);

                if (weights.lateralBias() != 0.0) {
                    double signedOffset = (nx - spec.startX()) * perpX + (nz - spec.startZ()) * perpZ;
                    if (weights.lateralBias() > 0 && signedOffset < 0) {
                        stepCost += (-signedOffset) * weights.lateralBias();
                    } else if (weights.lateralBias() < 0 && signedOffset > 0) {
                        stepCost += signedOffset * (-weights.lateralBias());
                    }
                }

                double ng = cur.g + stepCost;
                if (ng + 1e-9 < bestG[nIdx]) {
                    bestG[nIdx] = ng;
                    parent[nIdx] = cur.idx;
                    enterDir[nIdx] = (byte) d;
                    double nf = ng + heuristic(nx, nz, endXs, endZs, weights.stepWeight());
                    open.add(new SearchNode(nIdx, ng, nf));
                }
            }
        }

        if (goalNode < 0) {
            return null;
        }

        List<Long> path = new ArrayList<>();
        for (int cur = goalNode; cur >= 0; cur = parent[cur]) {
            int ax = aMinX + (cur / aSizeZ);
            int az = aMinZ + (cur % aSizeZ);
            path.add(ProtectedZone.colKey(ax, az));
        }
        Collections.reverse(path);
        return path;
    }

    private static double heuristic(int x, int z, int[] endXs, int[] endZs, double stepWeight) {
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < endXs.length; i++) {
            int d = Math.abs(x - endXs[i]) + Math.abs(z - endZs[i]);
            if (d < best) best = d;
        }
        return best * stepWeight;
    }

    private static int countTurns(List<Long> anchorPath) {
        if (anchorPath.size() < 3) return 0;
        int turns = 0;
        int prevDx = ProtectedZone.colX(anchorPath.get(1)) - ProtectedZone.colX(anchorPath.get(0));
        int prevDz = ProtectedZone.colZ(anchorPath.get(1)) - ProtectedZone.colZ(anchorPath.get(0));
        for (int i = 2; i < anchorPath.size(); i++) {
            int dx = ProtectedZone.colX(anchorPath.get(i)) - ProtectedZone.colX(anchorPath.get(i - 1));
            int dz = ProtectedZone.colZ(anchorPath.get(i)) - ProtectedZone.colZ(anchorPath.get(i - 1));
            if (dx != prevDx || dz != prevDz) {
                turns++;
                prevDx = dx;
                prevDz = dz;
            }
        }
        return turns;
    }

    private static String footprintSignature(List<Long> footprintColumns) {
        long[] sorted = new long[footprintColumns.size()];
        for (int i = 0; i < footprintColumns.size(); i++) {
            sorted[i] = footprintColumns.get(i);
        }
        Arrays.sort(sorted);
        return Arrays.toString(sorted);
    }

    private static int compareAlignments(RoadAlignment a, RoadAlignment b) {
        if (a.feasible() != b.feasible()) {
            return a.feasible() ? -1 : 1;
        }
        int c = Double.compare(a.score(), b.score());
        if (c != 0) return c;
        c = Integer.compare(a.placedBlockCount(), b.placedBlockCount());
        if (c != 0) return c;
        return Integer.compare(a.lengthSteps(), b.lengthSteps());
    }

    private record SearchNode(int idx, double g, double f) {}
}

package adris.altoclef.compose;

import adris.altoclef.compose.DemoStep.ObservedCandidate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java multi-example generalizer that merges two demonstrations of the same routine into a
 * single editable {@link DemoRoutine}.
 * <p>
 * Rules:
 * <ul>
 *     <li>Identical semantic steps merge cleanly (preserving named station roles from Example 1).</li>
 *     <li>An {@link DemoStep.Action#UNRESOLVED} step from one example is resolved when the other example
 *     unambiguously confirms a compatible candidate (or when two ambiguous steps share a unique common candidate).</li>
 *     <li>Genuine parameter variations (item type, quantity, or action differences between two clean
 *     demonstrations) are kept explicitly {@code [UNRESOLVED]} with both observed candidates visible
 *     until the player edits/confirms them.</li>
 * </ul>
 */
public final class DemoGeneralizer {

    public record MergeResult(DemoRoutine routine,
                              List<String> notes,
                              int resolvedAmbiguities,
                              int remainingAmbiguities) {
        public MergeResult {
            routine = Objects.requireNonNull(routine, "routine");
            notes = Collections.unmodifiableList(new ArrayList<>(Objects.requireNonNull(notes, "notes")));
        }

        public String formatReport() {
            StringBuilder sb = new StringBuilder();
            sb.append("Merged 2 demonstrations (resolved ").append(resolvedAmbiguities)
                    .append(resolvedAmbiguities == 1 ? " ambiguity" : " ambiguities")
                    .append(", ").append(remainingAmbiguities).append(" remaining):");
            for (String note : notes) {
                sb.append("\n  - ").append(note);
            }
            sb.append('\n').append(routine.formatSummary());
            return sb.toString();
        }
    }

    private DemoGeneralizer() {
    }

    public static MergeResult merge(DemoRoutine example1, DemoRoutine example2) {
        Objects.requireNonNull(example1, "example1");
        Objects.requireNonNull(example2, "example2");

        List<DemoStep> s1List = example1.steps();
        List<DemoStep> s2List = example2.steps();
        int n1 = s1List.size();
        int n2 = s2List.size();
        int maxLen = Math.max(n1, n2);

        List<DemoStep> mergedSteps = new ArrayList<>(maxLen);
        List<String> notes = new ArrayList<>();
        int resolvedAmbiguities = 0;

        if (n1 != n2) {
            notes.add("Step count differed (example 1 had " + n1 + ", example 2 had " + n2
                    + "); extra steps marked [UNRESOLVED]");
        }

        for (int i = 0; i < maxLen; i++) {
            int oneBased = i + 1;
            if (i >= n1) {
                DemoStep only2 = s2List.get(i);
                DemoStep flagged = DemoStep.unresolvedCandidate(
                        only2.action(), only2.itemId(), only2.count(),
                        only2.stationName(), only2.observedBlockType(), only2.inputs(),
                        "Present only in example 2 (example 1 had " + n1 + " steps); confirm or remove",
                        only2.resolved() ? List.of(toCandidate(only2)) : only2.candidates());
                mergedSteps.add(flagged);
                notes.add("Step " + oneBased + ": only present in example 2 -> [UNRESOLVED]");
                continue;
            }
            if (i >= n2) {
                DemoStep only1 = s1List.get(i);
                DemoStep flagged = DemoStep.unresolvedCandidate(
                        only1.action(), only1.itemId(), only1.count(),
                        only1.stationName(), only1.observedBlockType(), only1.inputs(),
                        "Present only in example 1 (example 2 had " + n2 + " steps); confirm or remove",
                        only1.resolved() ? List.of(toCandidate(only1)) : only1.candidates());
                mergedSteps.add(flagged);
                notes.add("Step " + oneBased + ": only present in example 1 -> [UNRESOLVED]");
                continue;
            }

            DemoStep a = s1List.get(i);
            DemoStep b = s2List.get(i);
            StepMerge sm = mergePair(oneBased, a, b);
            mergedSteps.add(sm.step);
            notes.add(sm.note);
            if (sm.resolvedAnAmbiguity) {
                resolvedAmbiguities++;
            }
        }

        DemoLoopSpec loop = example1.loopSpec().isLooping() ? example1.loopSpec() : example2.loopSpec();
        DemoRoutine merged = new DemoRoutine(example1.name(), mergedSteps, loop);
        int remaining = merged.unresolvedIndices().size();
        return new MergeResult(merged, notes, resolvedAmbiguities, remaining);
    }

    private record StepMerge(DemoStep step, String note, boolean resolvedAnAmbiguity) {
    }

    private static StepMerge mergePair(int oneBased, DemoStep a, DemoStep b) {
        String preferredStation = pickStationName(a, b);
        String preferredBlock = !a.observedBlockType().isEmpty() ? a.observedBlockType() : b.observedBlockType();

        // Case 1: Both resolved
        if (a.resolved() && b.resolved()) {
            if (a.action() != b.action()) {
                List<ObservedCandidate> cands = List.of(toCandidate(a), toCandidate(b));
                DemoStep u = DemoStep.unresolvedCandidate(a.action(), a.itemId(), a.count(),
                        preferredStation, preferredBlock, a.inputs(),
                        "Action varied across examples (example 1: " + a.action() + ", example 2: " + b.action()
                                + "); confirm intended step", cands);
                return new StepMerge(u, "Step " + oneBased + ": action differed (" + a.action() + " vs " + b.action() + ") -> [UNRESOLVED]", false);
            }
            if (!a.itemId().equals(b.itemId())) {
                List<ObservedCandidate> cands = List.of(toCandidate(a), toCandidate(b));
                DemoStep u = DemoStep.unresolvedCandidate(a.action(), a.itemId(), a.count(),
                        preferredStation, preferredBlock, a.inputs(),
                        "Item varied across examples (example 1: " + a.count() + "x " + a.itemId()
                                + ", example 2: " + b.count() + "x " + b.itemId()
                                + "); confirm desired item", cands);
                return new StepMerge(u, "Step " + oneBased + ": item differed (" + a.itemId() + " vs " + b.itemId() + ") -> [UNRESOLVED]", false);
            }
            if (a.count() != b.count()) {
                List<ObservedCandidate> cands = List.of(toCandidate(a), toCandidate(b));
                DemoStep u = DemoStep.unresolvedCandidate(a.action(), a.itemId(), a.count(),
                        preferredStation, preferredBlock, a.inputs(),
                        "Quantity varied across examples (example 1: " + a.count() + "x " + a.itemId()
                                + ", example 2: " + b.count() + "x " + b.itemId()
                                + "); confirm desired count", cands);
                return new StepMerge(u, "Step " + oneBased + ": quantity differed (" + a.count() + " vs " + b.count() + ") -> [UNRESOLVED]", false);
            }
            Map<String, Integer> inputs = !a.inputs().isEmpty() ? a.inputs() : b.inputs();
            DemoStep merged = DemoStep.resolved(a.action(), a.itemId(), a.count(), preferredStation, preferredBlock, inputs);
            String stationNote = a.stationKey().equals(b.stationKey())
                    ? ""
                    : " (aligned station role to \"" + preferredStation + "\")";
            return new StepMerge(merged, "Step " + oneBased + ": matched " + merged.describeShort() + stationNote, false);
        }

        // Case 2: Example 1 unresolved, Example 2 resolved -> disambiguate if compatible
        if (!a.resolved() && b.resolved()) {
            return disambiguateWithResolved(oneBased, a, b, preferredStation, preferredBlock, "example 2");
        }

        // Case 3: Example 1 resolved, Example 2 unresolved -> keep resolved if compatible
        if (a.resolved() && !b.resolved()) {
            return disambiguateWithResolved(oneBased, b, a, preferredStation, preferredBlock, "example 1");
        }

        // Case 4: Both unresolved -> intersect observed candidates!
        List<ObservedCandidate> common = intersectCandidates(a.candidates(), b.candidates());
        if (common.size() == 1 && !preferredStation.isEmpty()) {
            ObservedCandidate winner = common.get(0);
            DemoStep resolved = DemoStep.resolved(winner.action(), winner.itemId(), winner.count(),
                    preferredStation, preferredBlock, winner.inputs());
            return new StepMerge(resolved,
                    "Step " + oneBased + ": disambiguated by common candidate across both examples -> " + resolved.describeShort(),
                    true);
        }
        List<ObservedCandidate> combined = !common.isEmpty() ? common : unionCandidates(a.candidates(), b.candidates());
        String reason = "Still ambiguous across both examples (ex1: " + a.ambiguityReason()
                + "; ex2: " + b.ambiguityReason() + "); confirm explicitly";
        DemoStep stillUnresolved = DemoStep.unresolvedWithCandidates(preferredStation, preferredBlock, reason, combined);
        return new StepMerge(stillUnresolved, "Step " + oneBased + ": still [UNRESOLVED] after both examples", false);
    }

    private static StepMerge disambiguateWithResolved(int oneBased,
                                                      DemoStep unresolved,
                                                      DemoStep resolved,
                                                      String preferredStation,
                                                      String preferredBlock,
                                                      String resolverLabel) {
        List<ObservedCandidate> cands = unresolved.candidates();
        boolean compatible;
        if (!cands.isEmpty()) {
            // Exact match (action, item, count) OR same (action, item) when the unresolved example had a
            // cursor/quantity ambiguity that the clean example resolves.
            compatible = cands.stream().anyMatch(c ->
                    c.action() == resolved.action() && c.itemId().equals(resolved.itemId()) && c.count() == resolved.count())
                    || (unresolved.ambiguityReason().toLowerCase().contains("cursor")
                    && cands.stream().anyMatch(c -> c.action() == resolved.action() && c.itemId().equals(resolved.itemId())));
        } else {
            compatible = (unresolved.action() == DemoStep.Action.UNRESOLVED || unresolved.action() == resolved.action())
                    && (unresolved.itemId().isEmpty() || unresolved.itemId().equals(resolved.itemId()));
        }

        if (compatible && !preferredStation.isEmpty()) {
            DemoStep out = DemoStep.resolved(resolved.action(), resolved.itemId(), resolved.count(),
                    preferredStation, preferredBlock, resolved.inputs());
            return new StepMerge(out,
                    "Step " + oneBased + ": resolved ambiguity using " + resolverLabel + " -> " + out.describeShort(),
                    true);
        }

        List<ObservedCandidate> mergedCands = unionCandidates(cands, List.of(toCandidate(resolved)));
        String reason = "Unresolved step conflicted with " + resolverLabel + " (" + resolved.describeShort()
                + "); confirm intended step";
        DemoStep still = DemoStep.unresolvedCandidate(resolved.action(), resolved.itemId(), resolved.count(),
                preferredStation, preferredBlock, resolved.inputs(), reason, mergedCands);
        return new StepMerge(still, "Step " + oneBased + ": conflict with " + resolverLabel + " -> [UNRESOLVED]", false);
    }

    private static ObservedCandidate toCandidate(DemoStep step) {
        return new ObservedCandidate(step.action(), step.itemId(), step.count(), step.inputs());
    }

    private static String pickStationName(DemoStep a, DemoStep b) {
        if (!a.stationName().isEmpty()) {
            return a.stationName();
        }
        return b.stationName();
    }

    private static List<ObservedCandidate> intersectCandidates(List<ObservedCandidate> a, List<ObservedCandidate> b) {
        if (a.isEmpty() || b.isEmpty()) {
            return List.of();
        }
        List<ObservedCandidate> out = new ArrayList<>();
        for (ObservedCandidate ca : a) {
            for (ObservedCandidate cb : b) {
                if (ca.action() == cb.action() && ca.itemId().equals(cb.itemId()) && ca.count() == cb.count()) {
                    Map<String, Integer> inputs = !ca.inputs().isEmpty() ? ca.inputs() : cb.inputs();
                    ObservedCandidate merged = new ObservedCandidate(ca.action(), ca.itemId(), ca.count(), inputs);
                    if (!out.contains(merged)) {
                        out.add(merged);
                    }
                }
            }
        }
        return out;
    }

    private static List<ObservedCandidate> unionCandidates(List<ObservedCandidate> a, List<ObservedCandidate> b) {
        Map<String, ObservedCandidate> byKey = new LinkedHashMap<>();
        for (ObservedCandidate c : a) {
            byKey.putIfAbsent(c.action() + ":" + c.itemId() + ":" + c.count(), c);
        }
        for (ObservedCandidate c : b) {
            byKey.putIfAbsent(c.action() + ":" + c.itemId() + ":" + c.count(), c);
        }
        return new ArrayList<>(byKey.values());
    }
}

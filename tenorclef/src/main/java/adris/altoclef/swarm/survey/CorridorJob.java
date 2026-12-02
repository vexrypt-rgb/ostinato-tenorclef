package adris.altoclef.swarm.survey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Tracks a construction corridor / blueprint's scouting and verified-chunk unlock state against a live
 * {@link SurveyBoard}. Never duplicates chunk truth: every verified/claimed/unknown/unreachable count
 * is derived directly from client-visible observations merged into the linked {@link SurveyBoard}.
 */
public final class CorridorJob {

    public record Status(
            int total,
            int verified,
            int claimed,
            int unknown,
            int unreachable,
            int unlockedPrefix,
            List<Long> verifiedChunks,
            List<Long> unreachableChunks,
            Map<Long, String> unreachableReasons) {

        public boolean settled() { return claimed == 0 && unknown == 0; }
        public boolean fullyVerified() { return verified == total; }
        public boolean hasUnreachable() { return unreachable > 0; }
    }

    private final String id;
    private final String surveyId;
    private final CorridorFootprint footprint;
    private final SurveyBoard board;
    private final long startedMs;
    private final String buildSpec;
    private String builderAssignmentId;
    private int lastPublishedVerified = -1;
    private int lastPublishedUnreachable = -1;
    private boolean settledLogged;

    public CorridorJob(String id, CorridorFootprint footprint, SurveyBoard board, String buildSpec, long startedMs) {
        this.id = id;
        this.surveyId = board.id();
        this.footprint = footprint;
        this.board = board;
        this.buildSpec = buildSpec == null ? "" : buildSpec;
        this.startedMs = startedMs;
    }

    public String id() { return id; }
    public String surveyId() { return surveyId; }
    public CorridorFootprint footprint() { return footprint; }
    public SurveyBoard board() { return board; }
    public long startedMs() { return startedMs; }
    public String buildSpec() { return buildSpec; }
    public String builderAssignmentId() { return builderAssignmentId; }
    public void setBuilderAssignmentId(String assignmentId) { this.builderAssignmentId = assignmentId; }

    /** Computes the exact verified/claimed/unknown/unreachable state of every corridor chunk from the merged board. */
    public Status status() {
        List<Long> chunks = footprint.orderedChunks();
        int verified = 0, claimed = 0, unknown = 0, unreachable = 0;
        int prefix = 0;
        boolean prefixOpen = true;
        List<Long> verList = new ArrayList<>();
        List<Long> unreachList = new ArrayList<>();
        Map<Long, String> reasons = new LinkedHashMap<>();
        SurveyGrid grid = board.grid();

        for (long packed : chunks) {
            int cx = SurveyGrid.unpackX(packed), cz = SurveyGrid.unpackZ(packed);
            SurveyBoard.ChunkState st = board.chunkState(cx, cz);
            switch (st) {
                case OBSERVED -> {
                    verified++;
                    verList.add(packed);
                    if (prefixOpen) prefix++;
                }
                case CLAIMED -> {
                    claimed++;
                    prefixOpen = false;
                }
                case UNKNOWN -> {
                    unknown++;
                    prefixOpen = false;
                }
                case UNREACHABLE -> {
                    unreachable++;
                    unreachList.add(packed);
                    int r = grid.regionOf(cx, cz);
                    String why = r >= 0 ? board.reason(r) : "UNREACHABLE";
                    reasons.put(packed, why == null || why.isEmpty() ? "UNREACHABLE" : why);
                    prefixOpen = false;
                }
            }
        }
        return new Status(
                chunks.size(), verified, claimed, unknown, unreachable, prefix,
                Collections.unmodifiableList(verList),
                Collections.unmodifiableList(unreachList),
                Collections.unmodifiableMap(reasons)
        );
    }

    /** True if verified or unreachable counts changed since the last published builder unlock update. */
    public boolean hasNewUnlockState(Status s) {
        return s.verified() != lastPublishedVerified || s.unreachable() != lastPublishedUnreachable;
    }

    public void markPublished(Status s) {
        lastPublishedVerified = s.verified();
        lastPublishedUnreachable = s.unreachable();
    }

    public boolean markSettledLogged() {
        if (settledLogged) return false;
        settledLogged = true;
        return true;
    }

    /** Encodes verified indices (0..N-1) as compact comma-separated index ranges (e.g. "0-4,7"). */
    public String encodeVerifiedIndices(Status s) {
        return encodeIndices(s.verifiedChunks());
    }

    /** Encodes unreachable indices (0..N-1) as compact comma-separated index ranges. */
    public String encodeUnreachableIndices(Status s) {
        return encodeIndices(s.unreachableChunks());
    }

    private String encodeIndices(List<Long> subset) {
        if (subset.isEmpty()) return "";
        List<Long> all = footprint.orderedChunks();
        List<Integer> idxs = new ArrayList<>(subset.size());
        for (int i = 0; i < all.size(); i++) {
            if (subset.contains(all.get(i))) idxs.add(i);
        }
        StringBuilder b = new StringBuilder();
        int i = 0;
        while (i < idxs.size()) {
            int start = idxs.get(i), end = start;
            while (i + 1 < idxs.size() && idxs.get(i + 1) == end + 1) {
                i++;
                end = idxs.get(i);
            }
            if (b.length() > 0) b.append(',');
            if (start == end) b.append(start);
            else b.append(start).append('-').append(end);
            i++;
        }
        return b.toString();
    }

    /** Summarizes unique unreachable pocket reasons for compact wire delivery and player output. */
    public String summarizeUnreachableReasons(Status s) {
        if (s.unreachableReasons().isEmpty()) return "";
        StringBuilder b = new StringBuilder();
        int shown = 0;
        for (Map.Entry<Long, String> e : s.unreachableReasons().entrySet()) {
            if (shown++ >= 4) {
                b.append("; +").append(s.unreachableReasons().size() - 4).append(" more");
                break;
            }
            if (b.length() > 0) b.append("; ");
            int cx = SurveyGrid.unpackX(e.getKey()), cz = SurveyGrid.unpackZ(e.getKey());
            b.append("chunk(").append(cx).append(',').append(cz).append(")=").append(e.getValue());
        }
        return b.toString();
    }

    public List<String> describe() {
        Status s = status();
        List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT,
                "corridor %s (%s, survey %s): verified %d/%d (prefix %d) claimed %d unknown %d unreachable %d%s",
                id, footprint.label(), surveyId, s.verified(), s.total(), s.unlockedPrefix(),
                s.claimed(), s.unknown(), s.unreachable(),
                s.fullyVerified() ? " [unlocked]" : s.settled() ? " [settled-partial]" : ""));
        if (builderAssignmentId != null) {
            out.add("  builder assignment: " + builderAssignmentId);
        }
        if (s.hasUnreachable()) {
            for (Map.Entry<Long, String> e : s.unreachableReasons().entrySet()) {
                int cx = SurveyGrid.unpackX(e.getKey()), cz = SurveyGrid.unpackZ(e.getKey());
                out.add("  unreachable pocket chunk " + cx + "," + cz + ": " + e.getValue());
            }
        }
        return out;
    }
}

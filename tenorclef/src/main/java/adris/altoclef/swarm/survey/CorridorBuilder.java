package adris.altoclef.swarm.survey;

import adris.altoclef.swarm.AssignmentExecutor;
import adris.altoclef.swarm.Objective;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The builder's side of construction-integrated scouting, with no Minecraft types.
 * Never builds or walks blindly into an unverified chunk: it waits cleanly until the leader publishes
 * verified chunk observations from scouts ({@code upd} / {@code unlock}), builds each verified chunk
 * progressively along the corridor footprint, and reports any scout-confirmed unreachable pockets
 * cleanly without stalling.
 */
public final class CorridorBuilder implements AssignmentExecutor {

    public interface Port {
        String dimension();
        double[] position();
        /** Begins building/staging the verified corridor chunk {@code (cx, cz)}. */
        void startBuildChunk(int cx, int cz);
        /** True while the last {@link #startBuildChunk} operation is still running. */
        boolean building();
        /** True once {@code (cx, cz)} has been built cleanly. */
        boolean isChunkBuilt(int cx, int cz);
        void stopBuilding();
        long nowMs();
    }

    private final Port port;

    private CorridorBuildTask task;
    private final Set<Integer> verifiedIndices = new LinkedHashSet<>();
    private final Set<Integer> unreachableIndices = new LinkedHashSet<>();
    private final Set<Integer> builtIndices = new LinkedHashSet<>();
    private String unreachableSummary = "";
    private Integer activeIndex;
    private boolean waitingForScout;
    private long waitStartMs = -1;
    private long totalWaitMs;
    private int blindStalls;
    private int chunksUnlockedBeforeComplete;

    public CorridorBuilder(Port port) {
        this.port = port;
    }

    public boolean isWaitingForScout() { return waitingForScout; }
    public long totalWaitForScoutMs() { return totalWaitMs; }
    public int blindStalls() { return blindStalls; }
    public Set<Integer> builtIndices() { return Collections.unmodifiableSet(builtIndices); }
    public Set<Integer> verifiedIndices() { return Collections.unmodifiableSet(verifiedIndices); }
    public Set<Integer> unreachableIndices() { return Collections.unmodifiableSet(unreachableIndices); }
    public String unreachableSummary() { return unreachableSummary; }

    @Override
    public void start(Objective objective) {
        task = objective.corridor();
        verifiedIndices.clear();
        unreachableIndices.clear();
        builtIndices.clear();
        unreachableSummary = "";
        activeIndex = null;
        waitingForScout = false;
        waitStartMs = -1;
        totalWaitMs = 0;
        blindStalls = 0;
        chunksUnlockedBeforeComplete = 0;
    }

    @Override
    public Status poll() {
        if (task == null) return Status.idle();
        long now = port.nowMs();
        if (!task.footprint().dimension().equals(port.dimension())) {
            return finish(Status.failed("WRONG_DIMENSION: in " + port.dimension() + ", corridor is " + task.footprint().dimension(), evidence()));
        }

        List<Long> chunks = task.footprint().orderedChunks();
        int total = chunks.size();

        // 1. Track an in-progress verified chunk build.
        if (activeIndex != null) {
            long packed = chunks.get(activeIndex);
            int cx = SurveyGrid.unpackX(packed), cz = SurveyGrid.unpackZ(packed);
            if (!port.building()) {
                if (port.isChunkBuilt(cx, cz)) {
                    builtIndices.add(activeIndex);
                    activeIndex = null;
                } else {
                    return finish(Status.failed("BUILD_FAILED_AT_CHUNK:" + cx + "," + cz, evidence()));
                }
            } else {
                return Status.running(progressPct(total));
            }
        }

        // 2. Check whether every corridor chunk is now either built or confirmed unreachable by scouts.
        int settled = builtIndices.size() + unreachableIndices.size();
        if (settled >= total) {
            endWait(now);
            return finish(Status.succeeded(evidence()));
        }

        // 3. Pick the next unbuilt, non-unreachable chunk in progression order.
        // If an earlier chunk is still unknown/claimed, wait cleanly for scouts rather than stalling on unknown terrain.
        int nextIdx = -1;
        for (int i = 0; i < total; i++) {
            if (builtIndices.contains(i) || unreachableIndices.contains(i)) continue;
            nextIdx = i;
            break;
        }
        if (nextIdx < 0) {
            endWait(now);
            return finish(Status.succeeded(evidence()));
        }

        if (verifiedIndices.contains(nextIdx)) {
            endWait(now);
            long packed = chunks.get(nextIdx);
            int cx = SurveyGrid.unpackX(packed), cz = SurveyGrid.unpackZ(packed);
            activeIndex = nextIdx;
            port.startBuildChunk(cx, cz);
            return Status.running(progressPct(total));
        }

        // Next frontier chunk is still unknown/claimed: wait cleanly for scouts to verify it.
        if (!waitingForScout) {
            waitingForScout = true;
            waitStartMs = now;
        }
        return Status.running(progressPct(total));
    }

    private void endWait(long now) {
        if (waitingForScout && waitStartMs >= 0) {
            totalWaitMs += Math.max(0L, now - waitStartMs);
        }
        waitingForScout = false;
        waitStartMs = -1;
    }

    private int progressPct(int total) {
        if (total <= 0) return 99;
        return Math.min(99, (builtIndices.size() + unreachableIndices.size()) * 100 / total);
    }

    private Status finish(Status s) {
        port.stopBuilding();
        return s;
    }

    private Map<String, String> evidence() {
        Map<String, String> m = new LinkedHashMap<>();
        int total = task == null ? 0 : task.footprint().size();
        m.put("built", String.valueOf(builtIndices.size()));
        m.put("total", String.valueOf(total));
        m.put("verified", String.valueOf(verifiedIndices.size()));
        m.put("unreachable", String.valueOf(unreachableIndices.size()));
        m.put("blindStalls", String.valueOf(blindStalls));
        m.put("waitMs", String.valueOf(totalWaitMs));
        if (!unreachableSummary.isEmpty()) m.put("reasons", unreachableSummary);
        return m;
    }

    @Override
    public void update(Map<String, String> fields) {
        if (task == null || fields == null) return;
        int total = task.footprint().size();
        String obs = fields.get("obs");
        if (obs != null && !obs.isEmpty()) {
            for (int idx : decodeIndices(obs, total)) {
                if (verifiedIndices.add(idx)) chunksUnlockedBeforeComplete++;
                unreachableIndices.remove(idx);
            }
        }
        String unreach = fields.get("unreach");
        if (unreach != null && !unreach.isEmpty()) {
            for (int idx : decodeIndices(unreach, total)) {
                if (!verifiedIndices.contains(idx)) unreachableIndices.add(idx);
            }
        }
        String why = fields.get("reasons");
        if (why != null && !why.isEmpty()) {
            unreachableSummary = why;
        }
    }

    static List<Integer> decodeIndices(String raw, int limit) {
        List<Integer> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String part : raw.split(",")) {
            int dash = part.indexOf('-');
            try {
                if (dash < 0) {
                    int v = Integer.parseInt(part);
                    if (v >= 0 && v < limit) out.add(v);
                } else {
                    int a = Integer.parseInt(part.substring(0, dash));
                    int b = Integer.parseInt(part.substring(dash + 1));
                    for (int v = Math.max(0, a); v <= Math.min(limit - 1, b); v++) out.add(v);
                }
            } catch (NumberFormatException ignored) {
                // ignore malformed entry
            }
        }
        return out;
    }

    @Override
    public String dimension() { return port.dimension(); }

    @Override
    public double[] position() { return port.position(); }

    @Override
    public void cancel() {
        port.stopBuilding();
        task = null;
        activeIndex = null;
        waitingForScout = false;
    }
}

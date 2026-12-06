package adris.altoclef.compose;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java snapshot of a client-visible 3x3 crafting table screen (result slot 0, grid slots 1..9,
 * player inventory slots 10..45, and cursor stack).
 * <p>
 * Used both for recording crafting demonstrations in {@link DemoRecorder} and for verifying live
 * crafting replay in {@link DemoCraftState}.
 */
public final class DemoCraftingSnapshot {

    private final String outputItemId;
    private final int outputCount;
    private final Map<String, Integer> gridCounts;
    private final Map<String, Integer> playerCounts;
    private final String cursorItemId;
    private final int cursorCount;

    public DemoCraftingSnapshot(String outputItemId,
                                int outputCount,
                                Map<String, Integer> gridCounts,
                                Map<String, Integer> playerCounts,
                                String cursorItemId,
                                int cursorCount) {
        this.outputItemId = DemoStep.normalizeItemId(outputItemId);
        this.outputCount = this.outputItemId.isEmpty() ? 0 : Math.max(0, outputCount);
        this.gridCounts = DemoStep.normalizeInputs(gridCounts);
        this.playerCounts = DemoStep.normalizeInputs(playerCounts);
        this.cursorItemId = DemoStep.normalizeItemId(cursorItemId);
        this.cursorCount = this.cursorItemId.isEmpty() ? 0 : Math.max(0, cursorCount);
    }

    public String outputItemId() {
        return outputItemId;
    }

    public int outputCount() {
        return outputCount;
    }

    public boolean outputEmpty() {
        return outputItemId.isEmpty() || outputCount <= 0;
    }

    public Map<String, Integer> gridCounts() {
        return gridCounts;
    }

    public boolean gridEmpty() {
        return gridCounts.isEmpty();
    }

    public Map<String, Integer> playerCounts() {
        return playerCounts;
    }

    public String cursorItemId() {
        return cursorItemId;
    }

    public int cursorCount() {
        return cursorCount;
    }

    public boolean cursorEmpty() {
        return cursorItemId.isEmpty() || cursorCount <= 0;
    }

    public boolean cursorMatches(String itemId) {
        String norm = DemoStep.normalizeItemId(itemId);
        return !norm.isEmpty() && norm.equals(cursorItemId) && cursorCount > 0;
    }

    public int countInPlayer(String itemId) {
        String norm = DemoStep.normalizeItemId(itemId);
        return norm.isEmpty() ? 0 : playerCounts.getOrDefault(norm, 0);
    }

    public int countInGrid(String itemId) {
        String norm = DemoStep.normalizeItemId(itemId);
        return norm.isEmpty() ? 0 : gridCounts.getOrDefault(norm, 0);
    }

    /**
     * Total physically owned items across player inventory, crafting grid, and cursor (deliberately
     * excluding the virtual crafting result preview slot 0).
     */
    public Map<String, Integer> totalOwnedCounts() {
        Map<String, Integer> out = new LinkedHashMap<>(playerCounts);
        for (Map.Entry<String, Integer> e : gridCounts.entrySet()) {
            out.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        if (!cursorEmpty()) {
            out.merge(cursorItemId, cursorCount, Integer::sum);
        }
        return Collections.unmodifiableMap(out);
    }

    public int countTotalOwned(String itemId) {
        String norm = DemoStep.normalizeItemId(itemId);
        if (norm.isEmpty()) return 0;
        int total = playerCounts.getOrDefault(norm, 0) + gridCounts.getOrDefault(norm, 0);
        if (norm.equals(cursorItemId)) {
            total += cursorCount;
        }
        return total;
    }
}

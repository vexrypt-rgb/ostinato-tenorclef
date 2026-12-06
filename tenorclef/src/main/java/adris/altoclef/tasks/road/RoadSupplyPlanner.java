package adris.altoclef.tasks.road;

import adris.altoclef.tasks.replenish.ContainerSlotSnapshot;
import adris.altoclef.tasks.replenish.ContainerTransferPlanner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java supply restock planner and argument extractor for TenorClef's {@code @road} driver.
 * Reuses Phase 3's {@link ContainerSlotSnapshot} and {@link ContainerTransferPlanner} to withdraw multiple road
 * materials (full blocks, stairs, slabs) in a single supply-chest visit and report exact per-item shortfalls before
 * stranding a build.
 */
public final class RoadSupplyPlanner {

    public record ParsedRoadArgs(String roadSpecArgs, String supplyChestRef) {
        public boolean hasSupplyChest() {
            return supplyChestRef != null && !supplyChestRef.isBlank();
        }
    }

    public record ShortfallReport(boolean hasShortfall, Map<String, Integer> shortByItem, String summary) {
        public static ShortfallReport none() {
            return new ShortfallReport(false, Map.of(), "");
        }
    }

    private RoadSupplyPlanner() {
    }

    /**
     * Extracts {@code supply=<chest>} (or {@code chest=<chest>}) from raw {@code @road} arguments while preserving
     * every road planning argument verbatim for Ostinato's {@code IRoadProcess}.
     */
    public static ParsedRoadArgs extractSupplyArg(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return new ParsedRoadArgs("", "");
        }
        String[] parts = rawArgs.trim().split("\\s+");
        List<String> kept = new ArrayList<>(parts.length);
        String supplyRef = "";
        for (String p : parts) {
            if (p.isEmpty()) continue;
            String low = p.toLowerCase(Locale.ROOT);
            if (low.startsWith("supply=")) {
                supplyRef = p.substring("supply=".length()).trim();
            } else if (low.startsWith("chest=")) {
                supplyRef = p.substring("chest=".length()).trim();
            } else {
                kept.add(p);
            }
        }
        return new ParsedRoadArgs(String.join(" ", kept), supplyRef);
    }

    /** Parses {@code x,y,z} coordinate syntax, or returns null if the token is a named chest / waypoint. */
    public static int[] tryParseCoords3(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String[] parts = token.split(",");
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[]{
                    Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim())
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Plans the next single vanilla container click to withdraw needed road materials from an open supply chest
     * using Phase 3's {@link ContainerTransferPlanner}.
     *
     * @param snap                  live snapshot of the open supply chest screen
     * @param remainingNeededByItem normalized item id -> how many MORE items must land in player inventory this visit
     * @return next ordinary click to execute, or {@code null} when no more needed items can be withdrawn
     */
    public static ContainerTransferPlanner.ClickAction planNextRestockClick(
            ContainerSlotSnapshot snap,
            Map<String, Integer> remainingNeededByItem) {
        if (snap == null) {
            return null;
        }
        // 1. Always resolve any item currently held on the cursor first.
        if (!snap.cursorEmpty()) {
            String cid = snap.cursorItemId();
            int need = remainingNeededByItem == null ? 0 : Math.max(0, remainingNeededByItem.getOrDefault(cid, 0));
            if (need > 0) {
                return ContainerTransferPlanner.planNextWithdrawClick(snap, cid, snap.cursorMaxStack(), need, 0);
            }
            return ContainerTransferPlanner.planCursorCleanupClick(snap, true);
        }

        if (remainingNeededByItem == null || remainingNeededByItem.isEmpty()) {
            return null;
        }

        // 2. Pick the first needed material currently present in the chest with free player inventory space.
        for (Map.Entry<String, Integer> e : remainingNeededByItem.entrySet()) {
            String itemId = ContainerSlotSnapshot.normalizeOrEmpty(e.getKey());
            int need = e.getValue() == null ? 0 : e.getValue();
            if (itemId.isEmpty() || need <= 0) continue;
            int inChest = snap.countInContainer(itemId);
            if (inChest <= 0) continue;
            int freeCap = snap.freeCapacityInPlayer(itemId, 64);
            if (freeCap <= 0) continue;
            ContainerTransferPlanner.ClickAction click =
                    ContainerTransferPlanner.planNextWithdrawClick(snap, itemId, 64, need, 0);
            if (click != null) {
                return click;
            }
        }
        return null;
    }

    /**
     * Computes remaining withdrawal amounts for the current chest visit given the initial player counts at screen-open
     * time and the target missing counts to fetch.
     */
    public static Map<String, Integer> computeRemainingToWithdraw(
            ContainerSlotSnapshot snap,
            Map<String, Integer> visitTargetByItem,
            Map<String, Integer> visitInitialPlayerByItem) {
        Map<String, Integer> rem = new LinkedHashMap<>();
        if (visitTargetByItem == null || visitTargetByItem.isEmpty()) {
            return rem;
        }
        for (Map.Entry<String, Integer> e : visitTargetByItem.entrySet()) {
            String id = ContainerSlotSnapshot.normalizeOrEmpty(e.getKey());
            int target = e.getValue() == null ? 0 : Math.max(0, e.getValue());
            if (id.isEmpty() || target == 0) continue;
            int initial = visitInitialPlayerByItem == null ? 0 : visitInitialPlayerByItem.getOrDefault(id, 0);
            int now = snap.countInPlayer(id);
            int gained = Math.max(0, now - initial);
            int left = Math.max(0, target - gained);
            if (left > 0) {
                rem.put(id, left);
            }
        }
        return rem;
    }

    /**
     * Audits an open supply chest (at the end of withdrawals, or before starting) to detect exact material shortfalls
     * before stranding the build.
     * <p>
     * A shortfall exists when either:
     * <ul>
     *     <li>An item needed for the immediate next stage is still short after withdrawing everything available, OR</li>
     *     <li>The chest has run dry on an item still needed for remaining stages (chest count = 0 and player has space
     *         or total chest + inventory cannot cover the remaining bill of materials).</li>
     * </ul>
     */
    public static ShortfallReport auditShortfall(
            String chestName,
            ContainerSlotSnapshot snap,
            Map<String, Integer> remainingBillOfMaterials,
            Map<String, Integer> nextStageBillOfMaterials) {
        if (snap == null || remainingBillOfMaterials == null || remainingBillOfMaterials.isEmpty()) {
            return ShortfallReport.none();
        }
        Map<String, Integer> shortByItem = new LinkedHashMap<>();
        List<String> parts = new ArrayList<>();

        for (Map.Entry<String, Integer> e : remainingBillOfMaterials.entrySet()) {
            String id = ContainerSlotSnapshot.normalizeOrEmpty(e.getKey());
            int totalNeed = e.getValue() == null ? 0 : Math.max(0, e.getValue());
            if (id.isEmpty() || totalNeed == 0) continue;
            int inPlayer = snap.countInPlayer(id);
            int inChest = snap.countInContainer(id);
            int totalAvail = inPlayer + inChest;
            int stageNeed = nextStageBillOfMaterials == null ? 0 : Math.max(0, nextStageBillOfMaterials.getOrDefault(id, 0));

            if (totalAvail < totalNeed) {
                int shortAmt = totalNeed - totalAvail;
                shortByItem.put(id, shortAmt);
                parts.add(String.format(Locale.ROOT, "%s (have %d inv + %d chest, need %d, short %d)",
                        id, inPlayer, inChest, totalNeed, shortAmt));
            } else if (inPlayer < stageNeed && inChest == 0) {
                int shortAmt = stageNeed - inPlayer;
                shortByItem.put(id, shortAmt);
                parts.add(String.format(Locale.ROOT, "%s (have %d inv, chest empty, stage needs %d, short %d)",
                        id, inPlayer, stageNeed, shortAmt));
            }
        }

        if (shortByItem.isEmpty()) {
            return ShortfallReport.none();
        }
        String label = (chestName == null || chestName.isBlank()) ? "supply" : chestName;
        return new ShortfallReport(
                true,
                Collections.unmodifiableMap(shortByItem),
                "Supply chest '" + label + "' insufficient: " + String.join("; ", parts));
    }
}

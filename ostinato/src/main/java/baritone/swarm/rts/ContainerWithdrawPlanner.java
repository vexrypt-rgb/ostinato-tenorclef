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

package baritone.swarm.rts;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ostinato: pure-Java vanilla container click planner for exact-count material withdrawal from an open supply chest.
 * Mirrors Phase 3's exact-count split-stack discipline (ordinary {@code PICKUP} left/right and {@code QUICK_MOVE}
 * clicks recomputed fresh from the live container screen, always clearing the cursor before finishing).
 * Compiles into both the mod jar and {@code center-app} (no Minecraft imports).
 */
public final class ContainerWithdrawPlanner {

    public enum ClickKind {
        PICKUP,
        QUICK_MOVE
    }

    public record ClickAction(int windowSlot, int button, ClickKind kind, String reason) {
        public static ClickAction leftPickup(int slot, String reason) {
            return new ClickAction(slot, 0, ClickKind.PICKUP, reason);
        }

        public static ClickAction rightPickup(int slot, String reason) {
            return new ClickAction(slot, 1, ClickKind.PICKUP, reason);
        }

        public static ClickAction quickMove(int slot, String reason) {
            return new ClickAction(slot, 0, ClickKind.QUICK_MOVE, reason);
        }
    }

    public record SlotView(int windowSlot, boolean container, String itemId, int count, int maxStack) {
        public SlotView {
            itemId = RegionSupplyPlan.normalizeId(itemId);
            count = Math.max(0, count);
            maxStack = Math.max(1, maxStack);
            if (itemId.isEmpty() || count == 0) {
                itemId = "";
                count = 0;
            }
        }

        public boolean isEmpty() {
            return count <= 0 || itemId.isEmpty();
        }

        public boolean matches(String normalizedId) {
            return !isEmpty() && itemId.equals(normalizedId);
        }
    }

    public record Snapshot(List<SlotView> slots, String cursorItemId, int cursorCount, int cursorMaxStack) {
        public Snapshot {
            slots = slots == null ? List.of() : List.copyOf(slots);
            cursorItemId = RegionSupplyPlan.normalizeId(cursorItemId);
            cursorCount = Math.max(0, cursorCount);
            cursorMaxStack = Math.max(1, cursorMaxStack);
            if (cursorItemId.isEmpty() || cursorCount == 0) {
                cursorItemId = "";
                cursorCount = 0;
            }
        }

        public boolean cursorEmpty() {
            return cursorCount <= 0 || cursorItemId.isEmpty();
        }

        public boolean cursorMatches(String normalizedId) {
            return !cursorEmpty() && cursorItemId.equals(normalizedId);
        }

        public int countInContainer(String rawItemId) {
            String id = RegionSupplyPlan.normalizeId(rawItemId);
            int sum = 0;
            for (SlotView s : slots) {
                if (s.container() && s.matches(id)) {
                    sum += s.count();
                }
            }
            return sum;
        }

        public int countInPlayer(String rawItemId) {
            String id = RegionSupplyPlan.normalizeId(rawItemId);
            int sum = 0;
            for (SlotView s : slots) {
                if (!s.container() && s.matches(id)) {
                    sum += s.count();
                }
            }
            return sum;
        }

        public Map<String, Integer> containerCounts() {
            Map<String, Integer> out = new TreeMap<>();
            for (SlotView s : slots) {
                if (s.container() && !s.isEmpty()) {
                    out.merge(s.itemId(), s.count(), Integer::sum);
                }
            }
            return out;
        }

        public Map<String, Integer> playerCounts() {
            Map<String, Integer> out = new TreeMap<>();
            for (SlotView s : slots) {
                if (!s.container() && !s.isEmpty()) {
                    out.merge(s.itemId(), s.count(), Integer::sum);
                }
            }
            return out;
        }

        public int emptyPlayerSlots() {
            int n = 0;
            for (SlotView s : slots) {
                if (!s.container() && s.isEmpty()) {
                    n++;
                }
            }
            return n;
        }

        public int partialHeadroomInPlayer(String rawItemId, int maxStack) {
            String id = RegionSupplyPlan.normalizeId(rawItemId);
            int cap = Math.max(1, maxStack);
            int free = 0;
            for (SlotView s : slots) {
                if (!s.container() && s.matches(id)) {
                    free += Math.max(0, Math.min(cap, s.maxStack()) - s.count());
                }
            }
            return free;
        }

        public int freeCapacityInPlayer(String rawItemId, int maxStack) {
            String id = RegionSupplyPlan.normalizeId(rawItemId);
            int cap = Math.max(1, maxStack);
            int free = 0;
            for (SlotView s : slots) {
                if (s.container()) {
                    continue;
                }
                if (s.isEmpty()) {
                    free += cap;
                } else if (s.matches(id)) {
                    free += Math.max(0, Math.min(cap, s.maxStack()) - s.count());
                }
            }
            return free;
        }

        public int maxStackFor(String rawItemId) {
            String id = RegionSupplyPlan.normalizeId(rawItemId);
            if (cursorMatches(id)) {
                return cursorMaxStack;
            }
            for (SlotView s : slots) {
                if (s.matches(id)) {
                    return s.maxStack();
                }
            }
            return 64;
        }
    }

    private ContainerWithdrawPlanner() {
    }

    /**
     * Plans the next ordinary click to withdraw exact remaining quantities of multiple items from the open supply chest.
     * Returns {@code null} when every needed item has been withdrawn and the cursor is empty (or no further progress
     * is possible).
     */
    public static ClickAction planNextMultiWithdraw(Snapshot snap, Map<String, Integer> remainingNeededByItem) {
        if (snap == null) {
            return null;
        }
        if (!snap.cursorEmpty()) {
            String cid = snap.cursorItemId();
            int need = remainingNeededByItem == null ? 0 : Math.max(0, remainingNeededByItem.getOrDefault(cid, 0));
            if (need > 0) {
                return planNextWithdraw(snap, cid, snap.cursorMaxStack(), need);
            }
            return planCursorCleanup(snap, true);
        }
        if (remainingNeededByItem == null || remainingNeededByItem.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, Integer> e : new TreeMap<>(remainingNeededByItem).entrySet()) {
            String id = RegionSupplyPlan.normalizeId(e.getKey());
            int need = e.getValue() == null ? 0 : e.getValue();
            if (id.isEmpty() || need <= 0) {
                continue;
            }
            int inChest = snap.countInContainer(id);
            if (inChest <= 0) {
                continue;
            }
            int maxStack = snap.maxStackFor(id);
            if (snap.freeCapacityInPlayer(id, maxStack) <= 0) {
                continue;
            }
            ClickAction click = planNextWithdraw(snap, id, maxStack, need);
            if (click != null) {
                return click;
            }
        }
        return null;
    }

    /**
     * Plans the next ordinary vanilla click to withdraw up to {@code remainingToWithdraw} of {@code rawItemId}
     * from the container side into the player side without over-taking.
     */
    public static ClickAction planNextWithdraw(Snapshot snap, String rawItemId, int maxStackSize, int remainingToWithdraw) {
        if (snap == null) {
            return null;
        }
        String itemId = RegionSupplyPlan.normalizeId(rawItemId);
        int maxStack = Math.max(1, maxStackSize);
        int need = Math.max(0, remainingToWithdraw);

        // 1. Always resolve cursor items first.
        if (!snap.cursorEmpty()) {
            if (!snap.cursorMatches(itemId)) {
                return planCursorCleanup(snap, false);
            }
            int playerFree = snap.freeCapacityInPlayer(itemId, maxStack);
            int keepForPlayer = Math.min(snap.cursorCount(), Math.min(need, playerFree));
            int returnToChest = snap.cursorCount() - keepForPlayer;

            if (returnToChest <= 0) {
                return placeCursorInSide(snap, false, itemId, maxStack, "place-withdrawn-cursor");
            }
            if (keepForPlayer <= 0) {
                return placeCursorInSide(snap, true, itemId, maxStack, "return-excess-cursor");
            }
            if (keepForPlayer <= returnToChest) {
                int playerSlot = findPlacementSlot(snap, false, itemId, maxStack);
                if (playerSlot >= 0) {
                    return ClickAction.rightPickup(playerSlot, "drop-1-to-player");
                }
                return placeCursorInSide(snap, true, itemId, maxStack, "return-cursor-player-full");
            } else {
                int chestSlot = findPlacementSlot(snap, true, itemId, maxStack);
                if (chestSlot >= 0) {
                    return ClickAction.rightPickup(chestSlot, "return-1-to-chest");
                }
                return placeCursorInSide(snap, false, itemId, maxStack, "place-cursor-chest-full");
            }
        }

        // 2. Cursor empty: check live cap.
        int chestNow = snap.countInContainer(itemId);
        int playerFree = snap.freeCapacityInPlayer(itemId, maxStack);
        int safeCap = Math.min(need, Math.min(playerFree, chestNow));
        if (safeCap <= 0) {
            return null;
        }

        // 3. Prefer the largest whole chest stack that fits within safeCap (1 click).
        SlotView bestWhole = null;
        for (SlotView s : snap.slots()) {
            if (!s.container() || !s.matches(itemId)) {
                continue;
            }
            if (s.count() <= safeCap && (bestWhole == null || s.count() > bestWhole.count())) {
                bestWhole = s;
            }
        }
        if (bestWhole != null) {
            return ClickAction.quickMove(bestWhole.windowSlot(), "quick-move-" + bestWhole.count());
        }

        // 4. Every matching chest stack exceeds safeCap: right-click the smallest stack to pick up ceil(n/2).
        SlotView smallestOver = null;
        for (SlotView s : snap.slots()) {
            if (!s.container() || !s.matches(itemId)) {
                continue;
            }
            if (smallestOver == null || s.count() < smallestOver.count()) {
                smallestOver = s;
            }
        }
        if (smallestOver == null) {
            return null;
        }
        int half = (smallestOver.count() + 1) / 2;
        // If safeCap is close to the full stack, left-click pickup + return the few excess items takes fewer clicks.
        if (smallestOver.count() - safeCap < Math.abs(half - safeCap)) {
            return ClickAction.leftPickup(smallestOver.windowSlot(), "pickup-full-to-trim-" + smallestOver.count());
        }
        return ClickAction.rightPickup(smallestOver.windowSlot(), "split-stack-" + smallestOver.count());
    }

    /** Places any held cursor stack cleanly back into the preferred side (or fallback side). */
    public static ClickAction planCursorCleanup(Snapshot snap, boolean preferContainer) {
        if (snap == null || snap.cursorEmpty()) {
            return null;
        }
        ClickAction primary = placeCursorInSide(snap, preferContainer, snap.cursorItemId(), snap.cursorMaxStack(),
                preferContainer ? "cleanup-cursor-to-chest" : "cleanup-cursor-to-player");
        if (primary != null) {
            return primary;
        }
        return placeCursorInSide(snap, !preferContainer, snap.cursorItemId(), snap.cursorMaxStack(),
                preferContainer ? "cleanup-cursor-fallback-player" : "cleanup-cursor-fallback-chest");
    }

    private static ClickAction placeCursorInSide(Snapshot snap, boolean containerSide, String itemId, int maxStack, String reason) {
        int slot = findPlacementSlot(snap, containerSide, itemId, maxStack);
        return slot >= 0 ? ClickAction.leftPickup(slot, reason) : null;
    }

    private static int findPlacementSlot(Snapshot snap, boolean containerSide, String itemId, int maxStack) {
        int empty = -1;
        for (SlotView s : snap.slots()) {
            if (s.container() != containerSide) {
                continue;
            }
            if (s.matches(itemId) && s.count() < Math.min(maxStack, s.maxStack())) {
                return s.windowSlot();
            }
            if (empty < 0 && s.isEmpty()) {
                empty = s.windowSlot();
            }
        }
        return empty;
    }
}

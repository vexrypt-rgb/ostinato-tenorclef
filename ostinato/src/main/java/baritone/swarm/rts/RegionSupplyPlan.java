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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ostinato: pure-Java Bill of Materials and shortfall calculator for region upkeep repairs.
 * Compiles into both the mod jar and {@code center-app} (no Minecraft imports).
 */
public final class RegionSupplyPlan {

    public record Shortfall(Map<String, Integer> deficit,
                            Map<String, Integer> required,
                            Map<String, Integer> inInventory,
                            Map<String, Integer> inChest,
                            boolean checkedChest) {
        public Shortfall {
            deficit = Collections.unmodifiableMap(new TreeMap<>(deficit == null ? Map.of() : deficit));
            required = Collections.unmodifiableMap(new TreeMap<>(required == null ? Map.of() : required));
            inInventory = Collections.unmodifiableMap(new TreeMap<>(inInventory == null ? Map.of() : inInventory));
            inChest = Collections.unmodifiableMap(new TreeMap<>(inChest == null ? Map.of() : inChest));
        }

        public boolean isEmpty() {
            return deficit.isEmpty();
        }

        public int totalMissing() {
            int sum = 0;
            for (int v : deficit.values()) {
                sum += v;
            }
            return sum;
        }

        /** Human-readable exact deficit, e.g. {@code stone_bricks 4 short (has 0, chest 2, needs 6)}. */
        public String describe() {
            if (deficit.isEmpty()) {
                return "";
            }
            List<String> parts = new ArrayList<>(deficit.size());
            for (Map.Entry<String, Integer> e : deficit.entrySet()) {
                String id = e.getKey();
                int shortBy = e.getValue();
                int inv = inInventory.getOrDefault(id, 0);
                int req = required.getOrDefault(id, shortBy);
                if (checkedChest) {
                    int chest = inChest.getOrDefault(id, 0);
                    parts.add(id + " " + shortBy + " short (has " + inv + ", chest " + chest + ", needs " + req + ")");
                } else {
                    parts.add(id + " " + shortBy + " short (has " + inv + ", needs " + req + ")");
                }
            }
            return String.join(", ", parts);
        }
    }

    private RegionSupplyPlan() {
    }

    /** Exact bill of materials for every cell in {@code bp}, keyed by normalized block id (sorted). */
    public static Map<String, Integer> billOfMaterials(Blueprint bp) {
        Map<String, Integer> bom = new TreeMap<>();
        if (bp == null) {
            return Collections.unmodifiableMap(bom);
        }
        for (Blueprint.Cell c : bp.cells()) {
            String id = normalizeId(c.block());
            if (!id.isEmpty() && !"air".equals(id)) {
                bom.merge(id, 1, Integer::sum);
            }
        }
        return Collections.unmodifiableMap(bom);
    }

    /** Formats a bill of materials as {@code stone_bricks x6, cobblestone x2}. */
    public static String formatBom(Map<String, Integer> bom) {
        if (bom == null || bom.isEmpty()) {
            return "none";
        }
        List<String> parts = new ArrayList<>(bom.size());
        for (Map.Entry<String, Integer> e : new TreeMap<>(bom).entrySet()) {
            if (e.getValue() != null && e.getValue() > 0) {
                parts.add(normalizeId(e.getKey()) + " x" + e.getValue());
            }
        }
        return parts.isEmpty() ? "none" : String.join(", ", parts);
    }

    /** Exact per-item counts still missing from player inventory to cover {@code bom}. */
    public static Map<String, Integer> missingFromInventory(Map<String, Integer> bom, Map<String, Integer> inventory) {
        Map<String, Integer> missing = new TreeMap<>();
        if (bom == null || bom.isEmpty()) {
            return Collections.unmodifiableMap(missing);
        }
        Map<String, Integer> inv = normalizeCounts(inventory);
        for (Map.Entry<String, Integer> e : bom.entrySet()) {
            String id = normalizeId(e.getKey());
            int req = e.getValue() == null ? 0 : e.getValue();
            if (id.isEmpty() || req <= 0) {
                continue;
            }
            int have = inv.getOrDefault(id, 0);
            if (have < req) {
                missing.put(id, req - have);
            }
        }
        return Collections.unmodifiableMap(missing);
    }

    /** Shortfall against player inventory alone (when no supply chest is configured). */
    public static Shortfall inventoryShortfall(Map<String, Integer> bom, Map<String, Integer> inventory) {
        Map<String, Integer> req = normalizeCounts(bom);
        Map<String, Integer> inv = normalizeCounts(inventory);
        Map<String, Integer> def = missingFromInventory(req, inv);
        return new Shortfall(def, req, inv, Map.of(), false);
    }

    /**
     * Exact shortfall against player inventory plus live supply chest contents.
     * Call this BEFORE withdrawing any item so a short supply chest never causes partial broken withdrawals.
     */
    public static Shortfall supplyShortfall(Map<String, Integer> bom,
                                            Map<String, Integer> inventory,
                                            Map<String, Integer> chestContents) {
        Map<String, Integer> req = normalizeCounts(bom);
        Map<String, Integer> inv = normalizeCounts(inventory);
        Map<String, Integer> chest = normalizeCounts(chestContents);
        Map<String, Integer> def = new TreeMap<>();
        for (Map.Entry<String, Integer> e : req.entrySet()) {
            String id = e.getKey();
            int need = e.getValue();
            int have = inv.getOrDefault(id, 0) + chest.getOrDefault(id, 0);
            if (have < need) {
                def.put(id, need - have);
            }
        }
        return new Shortfall(def, req, inv, chest, true);
    }

    /**
     * Checks whether the player inventory in {@code snap} has enough combined free space (existing partial stacks +
     * empty slots) to hold every item in {@code neededToWithdraw} simultaneously without overfilling.
     */
    public static boolean hasRoomForAll(ContainerWithdrawPlanner.Snapshot snap,
                                        Map<String, Integer> neededToWithdraw,
                                        Map<String, Integer> maxStackByItem) {
        if (snap == null || neededToWithdraw == null || neededToWithdraw.isEmpty()) {
            return true;
        }
        int emptyPlayerSlots = snap.emptyPlayerSlots();
        int slotsNeeded = 0;
        for (Map.Entry<String, Integer> e : neededToWithdraw.entrySet()) {
            String id = normalizeId(e.getKey());
            int need = e.getValue() == null ? 0 : e.getValue();
            if (id.isEmpty() || need <= 0) {
                continue;
            }
            int maxStack = Math.max(1, maxStackByItem == null ? 64 : maxStackByItem.getOrDefault(id, 64));
            int partialHeadroom = snap.partialHeadroomInPlayer(id, maxStack);
            int remaining = Math.max(0, need - partialHeadroom);
            if (remaining > 0) {
                slotsNeeded += (remaining + maxStack - 1) / maxStack;
            }
        }
        return slotsNeeded <= emptyPlayerSlots;
    }

    public static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        int bracket = s.indexOf('[');
        if (bracket >= 0) {
            s = s.substring(0, bracket);
        }
        return s;
    }

    private static Map<String, Integer> normalizeCounts(Map<String, Integer> raw) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        for (Map.Entry<String, Integer> e : raw.entrySet()) {
            String id = normalizeId(e.getKey());
            int v = e.getValue() == null ? 0 : e.getValue();
            if (!id.isEmpty() && v > 0) {
                out.merge(id, v, Integer::sum);
            }
        }
        return out;
    }
}

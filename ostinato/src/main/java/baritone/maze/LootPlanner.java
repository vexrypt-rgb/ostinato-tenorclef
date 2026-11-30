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

package baritone.maze;

import java.util.ArrayList;
import java.util.List;

/**
 * Seed-stable container plans. Chests are mixed, barrels are bulk junk or food, pots are a sherd and a tiny valuable.
 * Rates stay low. A position already in the ledger is skipped and never refilled.
 * <p>
 * Ostinato: loot reads like a natural find, not a bot stash. Entries are weighted so junk and food are common,
 * valuables are rare, and a rare item never rolls a stack. A container never rolls the same item twice.
 * <p>
 * Item ids are names a later inserter would put in the container. This class does not touch inventories.
 * Deep "lore books" are plain {@code book} items; written books with pages are not generated yet.
 */
public final class LootPlanner {

    public enum ContainerKind {
        CHEST, BARREL, POT;

        public static ContainerKind byId(String id) {
            if (id == null) {
                return null;
            }
            for (ContainerKind kind : values()) {
                if (kind.name().equalsIgnoreCase(id)) {
                    return kind;
                }
            }
            return null;
        }
    }

    public record LootStack(String itemId, int count) {}

    /** Ostinato: one natural find option. Weight is relative; cap is the largest count a find may roll. */
    private record Entry(String itemId, int weight, int cap) {}

    public record LootPlacement(int x, int y, int z, ContainerKind kind, MazeTheme theme, List<LootStack> stacks) {
        public String payload() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < stacks.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(stacks.get(i).itemId).append('*').append(stacks.get(i).count);
            }
            return sb.toString();
        }
    }

    public interface PlacedLedger {
        boolean contains(int x, int y, int z);

        PlacedLedger EMPTY = (x, y, z) -> false;
    }

    private LootPlanner() {}

    public static List<LootPlacement> plan(RoomPlan plan, PlacedLedger ledger) {
        PlacedLedger book = ledger == null ? PlacedLedger.EMPTY : ledger;
        int gate = (int) Long.remainderUnsigned(MazeSeed.mix(plan.roomSeed, 99, plan.theme.ordinal()), 100); // Ostinato: harness knob -Dostinato.mazetest.lootGate=0..99 forces the container roll for proof runs
        gate = Integer.getInteger("ostinato.mazetest.lootGate", gate);
        ContainerKind[] kinds = kindsFor(plan.theme, gate);
        List<LootPlacement> out = new ArrayList<>();
        for (int i = 0; i < kinds.length; i++) {
            int[] spot = candidate(plan, i);
            if (spot == null) {
                break;
            }
            int wx = plan.originX + spot[0];
            int wy = plan.originY + spot[1];
            int wz = plan.originZ + spot[2];
            if (book.contains(wx, wy, wz)) {
                continue;
            }
            out.add(new LootPlacement(wx, wy, wz, kinds[i], plan.theme, roll(plan.theme, kinds[i], plan.roomSeed, i)));
        }
        return List.copyOf(out);
    }

    /** Item ids legal for this theme and container. Tests use this to check a roll did not leave the table. */
    public static List<String> table(MazeTheme theme, ContainerKind kind) {
        List<String> out = new ArrayList<>();
        for (Entry entry : entries(theme, kind)) {
            out.add(entry.itemId());
        }
        return List.copyOf(out);
    }

    private static int[] candidate(RoomPlan plan, int nth) {
        // Ostinato: 2026-11-02. The variant's spots (the fixed four for a backrooms or CLASSIC room).
        List<int[]> spots = plan.lootSpots();
        int start = (int) Long.remainderUnsigned(plan.roomSeed, spots.size());
        int found = 0;
        for (int i = 0; i < spots.size(); i++) {
            int[] spot = spots.get((start + i) % spots.size());
            if (plan.role(spot[0], spot[1], spot[2]) != BlockRole.AIR) {
                continue;
            }
            if (found == nth) {
                return spot;
            }
            found++;
        }
        return null;
    }

    private static ContainerKind[] kindsFor(MazeTheme theme, int gate) {
        return switch (theme) {
            case YELLOW_OFFICE -> gate < 55 ? new ContainerKind[0]
                    : gate < 85 ? new ContainerKind[]{ContainerKind.BARREL}
                    : gate < 95 ? new ContainerKind[]{ContainerKind.BARREL, ContainerKind.POT}
                    : new ContainerKind[]{ContainerKind.CHEST};
            case PIPES -> gate < 50 ? new ContainerKind[0]
                    : gate < 80 ? new ContainerKind[]{ContainerKind.CHEST}
                    : gate < 93 ? new ContainerKind[]{ContainerKind.BARREL}
                    : new ContainerKind[]{ContainerKind.POT};
            case HUB -> gate < 45 ? new ContainerKind[0]
                    : gate < 80 ? new ContainerKind[]{ContainerKind.CHEST}
                    : gate < 93 ? new ContainerKind[]{ContainerKind.BARREL}
                    : new ContainerKind[]{ContainerKind.CHEST, ContainerKind.POT};
            case DEEP -> gate < 75 ? new ContainerKind[0]
                    : gate < 92 ? new ContainerKind[]{ContainerKind.CHEST}
                    : new ContainerKind[]{ContainerKind.POT};
            // Ostinato: 2026-11-02, connected-mode themes. Low rates, like the four above.
            case MONO_YELLOW -> gate < 65 ? new ContainerKind[0]
                    : gate < 92 ? new ContainerKind[]{ContainerKind.BARREL}
                    : new ContainerKind[]{ContainerKind.POT};
            case POOLROOMS -> gate < 60 ? new ContainerKind[0]
                    : gate < 85 ? new ContainerKind[]{ContainerKind.BARREL}
                    : gate < 95 ? new ContainerKind[]{ContainerKind.CHEST}
                    : new ContainerKind[]{ContainerKind.POT};
            case MAINTENANCE -> gate < 45 ? new ContainerKind[0]
                    : gate < 80 ? new ContainerKind[]{ContainerKind.CHEST}
                    : new ContainerKind[]{ContainerKind.BARREL};
            case WAREHOUSE -> gate < 30 ? new ContainerKind[0]
                    : gate < 70 ? new ContainerKind[]{ContainerKind.BARREL}
                    : gate < 90 ? new ContainerKind[]{ContainerKind.BARREL, ContainerKind.CHEST}
                    : new ContainerKind[]{ContainerKind.BARREL, ContainerKind.BARREL, ContainerKind.POT};
            case LOBBY -> gate < 70 ? new ContainerKind[0]
                    : gate < 92 ? new ContainerKind[]{ContainerKind.CHEST}
                    : new ContainerKind[]{ContainerKind.POT};
            // Ostinato: farm rooms hold seed stock, not valuables. Low rates like the other themes.
            case FARM -> gate < 55 ? new ContainerKind[0]
                    : gate < 90 ? new ContainerKind[]{ContainerKind.BARREL}
                    : new ContainerKind[]{ContainerKind.BARREL, ContainerKind.POT};
        };
    }

    // Ostinato: 2026-11-25. Weighted natural finds. Junk and food carry the tables; valuables are a few
    // percent at most. Counts are capped per item so a chest never looks like a supplied bot stash.
    static List<LootStack> roll(MazeTheme theme, ContainerKind kind, long roomSeed, int index) {
        List<Entry> pool = new ArrayList<>(List.of(entries(theme, kind)));
        int stacks = 1 + (int) Long.remainderUnsigned(MazeSeed.mix(roomSeed, index, kind.ordinal() + 10), maxStacks(kind));
        List<LootStack> out = new ArrayList<>(stacks);
        for (int i = 0; i < stacks && !pool.isEmpty(); i++) {
            Entry chosen = pick(pool, MazeSeed.mix(roomSeed, index * 41 + i, kind.ordinal() + 71));
            pool.remove(chosen); // Ostinato: no duplicate stacks in one container
            int cap = stackCap(kind, chosen.itemId());
            int count = cap <= 1 ? 1
                    : 1 + (int) Long.remainderUnsigned(MazeSeed.mix(roomSeed, index * 67 + i, kind.ordinal() + 41), cap);
            out.add(new LootStack(chosen.itemId(), count));
        }
        return List.copyOf(out);
    }

    /** Largest count this planner may put in one stack. Tests use this to check caps without guessing item ids. */
    static int stackCap(ContainerKind kind, String itemId) {
        if (kind == ContainerKind.POT) {
            return 1;
        }
        int cap = 1;
        for (MazeTheme theme : MazeTheme.values()) {
            for (Entry entry : entries(theme, kind)) {
                if (entry.itemId().equals(itemId)) {
                    cap = Math.max(cap, entry.cap());
                }
            }
        }
        return cap;
    }

    private static Entry pick(List<Entry> pool, long seedMix) {
        int total = 0;
        for (Entry entry : pool) {
            total += entry.weight();
        }
        int ticket = (int) Long.remainderUnsigned(seedMix, total);
        for (Entry entry : pool) {
            if (ticket < entry.weight()) {
                return entry;
            }
            ticket -= entry.weight();
        }
        return pool.get(pool.size() - 1);
    }

    private static int maxStacks(ContainerKind kind) {
        return switch (kind) {
            case CHEST -> 3;
            case BARREL -> 4;
            case POT -> 1;
        };
    }

    private static Entry e(String itemId, int weight, int cap) {
        return new Entry(itemId, weight, cap);
    }

    private static Entry[] entries(MazeTheme theme, ContainerKind kind) {
        return switch (theme) {
            case YELLOW_OFFICE -> switch (kind) {
                case CHEST -> new Entry[]{e("paper", 50, 8), e("book", 25, 2), e("cookie", 25, 3), e("emerald", 4, 1), e("string", 30, 6)};
                case BARREL -> new Entry[]{e("bread", 50, 3), e("rotten_flesh", 40, 8), e("string", 35, 6), e("stick", 30, 8), e("bowl", 20, 4), e("paper", 30, 8), e("wheat_seeds", 25, 4)};
                case POT -> new Entry[]{e("brick", 45, 2), e("angler_pottery_sherd", 35, 1), e("gold_nugget", 20, 4)};
            };
            case PIPES -> switch (kind) {
                case CHEST -> new Entry[]{e("redstone", 45, 5), e("repeater", 25, 3), e("redstone_torch", 25, 4), e("iron_nugget", 20, 5), e("comparator", 12, 2)};
                case BARREL -> new Entry[]{e("rail", 45, 8), e("cobblestone", 40, 8), e("coal", 45, 8), e("redstone", 30, 5), e("string", 20, 6)};
                case POT -> new Entry[]{e("miner_pottery_sherd", 45, 1), e("iron_nugget", 35, 5), e("redstone", 20, 5)};
            };
            case HUB -> switch (kind) {
                case CHEST -> new Entry[]{e("book", 45, 2), e("map", 15, 1), e("emerald", 4, 1), e("name_tag", 8, 1), e("paper", 35, 8)};
                case BARREL -> new Entry[]{e("bread", 40, 3), e("paper", 40, 8), e("book", 30, 2), e("cookie", 25, 3)};
                case POT -> new Entry[]{e("prize_pottery_sherd", 45, 1), e("emerald", 5, 1), e("book", 30, 2)};
            };
            case DEEP -> switch (kind) {
                case CHEST -> new Entry[]{e("diamond", 3, 1), e("book", 50, 2), e("music_disc_13", 3, 1), e("prize_pottery_sherd", 4, 1), e("emerald", 3, 1)};
                case BARREL -> new Entry[]{e("bread", 45, 3), e("coal", 40, 8), e("paper", 30, 8)};
                case POT -> new Entry[]{e("angler_pottery_sherd", 45, 1), e("diamond", 3, 1), e("gold_nugget", 25, 4)};
            };
            // Ostinato: 2026-11-02. Natural finds per theme: office junk, damp pool things, tools and parts, stock, lost-and-found.
            case MONO_YELLOW -> switch (kind) {
                case CHEST -> new Entry[]{e("paper", 55, 8), e("string", 35, 6), e("cookie", 30, 3), e("book", 25, 2)};
                case BARREL -> new Entry[]{e("paper", 45, 8), e("stick", 35, 8), e("bread", 45, 3), e("string", 35, 6), e("rotten_flesh", 25, 8)};
                case POT -> new Entry[]{e("arms_up_pottery_sherd", 45, 1), e("gold_nugget", 25, 4), e("paper", 30, 8)};
            };
            case POOLROOMS -> switch (kind) {
                case CHEST -> new Entry[]{e("prismarine_shard", 25, 4), e("nautilus_shell", 5, 1), e("kelp", 50, 8), e("clay_ball", 35, 4), e("glass_bottle", 20, 3)};
                case BARREL -> new Entry[]{e("kelp", 55, 8), e("clay_ball", 40, 4), e("glass_bottle", 30, 3), e("sponge", 10, 2), e("cod", 30, 3)};
                case POT -> new Entry[]{e("angler_pottery_sherd", 45, 1), e("heart_of_the_sea", 2, 1), e("prismarine_crystals", 5, 1)};
            };
            case MAINTENANCE -> switch (kind) {
                case CHEST -> new Entry[]{e("redstone", 40, 5), e("iron_nugget", 30, 5), e("copper_ingot", 25, 4), e("lever", 25, 3), e("tripwire_hook", 15, 3), e("chain", 20, 4)};
                case BARREL -> new Entry[]{e("coal", 45, 8), e("copper_ingot", 35, 4), e("iron_nugget", 30, 5), e("rail", 35, 8), e("torch", 35, 8), e("bucket", 8, 1)};
                case POT -> new Entry[]{e("miner_pottery_sherd", 45, 1), e("iron_ingot", 18, 2), e("redstone", 30, 5)};
            };
            case WAREHOUSE -> switch (kind) {
                case CHEST -> new Entry[]{e("iron_ingot", 30, 3), e("leather", 35, 5), e("name_tag", 6, 1), e("lead", 15, 2), e("saddle", 3, 1)};
                case BARREL -> new Entry[]{e("wheat", 55, 8), e("potato", 50, 8), e("carrot", 50, 8), e("bread", 45, 3), e("sugar_cane", 25, 8), e("wheat_seeds", 30, 4), e("string", 20, 6), e("leather", 15, 5)};
                case POT -> new Entry[]{e("howl_pottery_sherd", 45, 1), e("gold_nugget", 25, 4), e("emerald", 4, 1)};
            };
            case LOBBY -> switch (kind) {
                case CHEST -> new Entry[]{e("book", 45, 2), e("map", 18, 1), e("compass", 10, 1), e("clock", 10, 1), e("paper", 45, 8), e("emerald", 4, 1)};
                case BARREL -> new Entry[]{e("paper", 55, 8), e("book", 35, 2), e("cookie", 30, 3)};
                case POT -> new Entry[]{e("friend_pottery_sherd", 45, 1), e("emerald", 5, 1), e("clock", 15, 1)};
            };
            // Ostinato: 2026-11-25. Farm finds are seed stock and bulk produce, not a hidden treasure stash.
            case FARM -> switch (kind) {
                case CHEST -> new Entry[]{e("wheat_seeds", 45, 8), e("potato", 35, 8), e("carrot", 35, 8), e("bread", 30, 3), e("bone_meal", 25, 4)};
                case BARREL -> new Entry[]{e("wheat", 55, 8), e("potato", 50, 8), e("carrot", 50, 8), e("bread", 45, 3), e("sugar_cane", 25, 8), e("bone_meal", 25, 4), e("string", 20, 6)};
                case POT -> new Entry[]{e("sheaf_pottery_sherd", 45, 1), e("wheat_seeds", 30, 8), e("gold_nugget", 10, 4)};
            };
        };
    }
}

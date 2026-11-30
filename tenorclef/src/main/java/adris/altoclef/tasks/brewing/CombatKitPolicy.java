package adris.altoclef.tasks.brewing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Decides, from what the player holds, which kit potions need brewing and how many. Pure counts in, orders out.
 * <p>
 * An entry triggers only when the held count is strictly below its threshold; it is then brewed back up to its target
 * and no further, so the batch is exactly the missing potions. An entry at or above its threshold is left alone even
 * when it is under target.
 */
public final class CombatKitPolicy {

    public record EntryStatus(CombatPotionKit.Entry entry, int held) {
        public boolean triggered() {
            return held < entry.triggerBelow();
        }

        /** Potions to brew for this entry: nothing unless triggered, then up to the target. */
        public int missing() {
            return triggered() ? entry.target() - held : 0;
        }
    }

    public record Report(List<EntryStatus> statuses) {
        public boolean needsBrewing() {
            return statuses.stream().anyMatch(EntryStatus::triggered);
        }

        public int totalMissing() {
            return statuses.stream().mapToInt(EntryStatus::missing).sum();
        }

        /**
         * Absolute orders ("end up holding target") for the triggered entries, so a crash or restart halfway
         * through never brews on top of what is already in the inventory.
         */
        public List<BrewOrder> orders() {
            List<BrewOrder> out = new ArrayList<>();
            for (EntryStatus s : statuses) {
                if (s.triggered()) {
                    out.add(new BrewOrder(s.entry().spec(), s.entry().target(), true));
                }
            }
            return out;
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            for (EntryStatus s : statuses) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(s.entry().spec().displayName()).append(' ').append(s.held()).append('/').append(s.entry().target())
                        .append(s.triggered() ? " (below " + s.entry().triggerBelow() + ": brew " + s.missing() + ")" : " ok");
            }
            return sb.length() == 0 ? "(kit is empty)" : sb.toString();
        }
    }

    private CombatKitPolicy() {
    }

    public static Report evaluate(CombatPotionKit kit, Map<PotionState, Integer> held) {
        List<EntryStatus> out = new ArrayList<>();
        for (CombatPotionKit.Entry e : kit.entries()) {
            out.add(new EntryStatus(e, Math.max(0, held.getOrDefault(e.spec().state(), 0))));
        }
        return new Report(List.copyOf(out));
    }

    /** Whether every triggered entry is back at its target (checked after a brew against a fresh inventory count). */
    public static boolean restocked(CombatPotionKit kit, Report before, Map<PotionState, Integer> heldNow) {
        for (EntryStatus s : before.statuses()) {
            if (s.triggered() && heldNow.getOrDefault(s.entry().spec().state(), 0) < s.entry().target()) {
                return false;
            }
        }
        return true;
    }
}

package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The potions a player wants to carry into a fight and how many of each: restock when fewer than {@code triggerBelow}
 * are held, back up to {@code target}. Ostinato's combat process throws splash and lingering potions from anywhere in
 * the inventory, so holding them is all "stocked" means; TenorClef owns the decision to brew more.
 */
public final class CombatPotionKit {

    public record Entry(PotionSpec spec, int triggerBelow, int target) {
        public Entry {
            Objects.requireNonNull(spec, "spec");
            if (triggerBelow < 1 || target < triggerBelow || target > BrewOrder.MAX_COUNT) {
                throw new BrewValidationException(Code.BAD_COUNT, "A kit entry needs 1 <= below <= target <= "
                        + BrewOrder.MAX_COUNT + " (below=" + triggerBelow + ", target=" + target + ")");
            }
            // Fails here, when it is configured, if no brewing recipe can ever make this potion.
            BrewJob.of(List.of(BrewOrder.of(spec, 1)));
        }

        public String describe() {
            return spec.displayName() + " below=" + triggerBelow + " target=" + target;
        }

        /** Drinkable potions are legal to stock but the combat process only throws splash and lingering ones. */
        public boolean isThrowable() {
            return spec.state().isThrown();
        }
    }

    private final List<Entry> entries;

    public CombatPotionKit(List<Entry> entries) {
        List<Entry> copy = new ArrayList<>();
        for (Entry e : entries) {
            copy.removeIf(x -> x.spec().equals(e.spec()));
            copy.add(e);
        }
        this.entries = Collections.unmodifiableList(copy);
    }

    public static CombatPotionKit empty() {
        return new CombatPotionKit(List.of());
    }

    public List<Entry> entries() {
        return entries;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /** A copy with {@code entry} added, replacing any entry for the same potion. */
    public CombatPotionKit with(Entry entry) {
        List<Entry> next = new ArrayList<>(entries);
        next.add(entry);
        return new CombatPotionKit(next);
    }

    public CombatPotionKit without(PotionSpec spec) {
        List<Entry> next = new ArrayList<>(entries);
        next.removeIf(e -> e.spec().equals(spec));
        return new CombatPotionKit(next);
    }

    public String describe() {
        if (entries.isEmpty()) return "(empty)";
        StringBuilder sb = new StringBuilder();
        for (Entry e : entries) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.describe());
        }
        return sb.toString();
    }
}

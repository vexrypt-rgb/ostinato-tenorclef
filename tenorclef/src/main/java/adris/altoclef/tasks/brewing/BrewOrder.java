package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;

import java.util.Objects;

/**
 * "Have {@code count} more of this potion". When {@code absolute} the count is instead the total the player must
 * hold at the end (what a combat kit asks for), so a restart never brews on top of what is already in the inventory.
 */
public record BrewOrder(PotionSpec spec, int count, boolean absolute) {

    public static final int MAX_COUNT = 27;

    public BrewOrder {
        Objects.requireNonNull(spec, "spec");
        if (count < 1 || count > MAX_COUNT) {
            throw new BrewValidationException(Code.BAD_COUNT,
                    "Potion count must be 1.." + MAX_COUNT + " (potions do not stack), got " + count);
        }
    }

    public static BrewOrder of(PotionSpec spec, int count) {
        return new BrewOrder(spec, count, false);
    }

    public PotionState target() {
        return spec.state();
    }

    public String describe() {
        return count + (absolute ? " total " : "x ") + spec.displayName();
    }
}

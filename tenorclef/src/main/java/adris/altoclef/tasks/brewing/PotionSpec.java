package adris.altoclef.tasks.brewing;

import java.util.Objects;

/** A potion a player asks for: one exact bottle form and potion type (for example {@code splash:strong_healing}). */
public record PotionSpec(PotionState state) {

    public PotionSpec {
        Objects.requireNonNull(state, "state");
    }

    public String displayName() {
        return PotionCatalog.displayName(state);
    }

    public String key() {
        return state.key();
    }

    public PotionCatalog.Info info() {
        return PotionCatalog.info(state.potionId()).orElse(null);
    }

    public static PotionSpec ofKey(String key) {
        return new PotionSpec(PotionState.parseKey(key));
    }

    @Override
    public String toString() {
        return displayName();
    }
}

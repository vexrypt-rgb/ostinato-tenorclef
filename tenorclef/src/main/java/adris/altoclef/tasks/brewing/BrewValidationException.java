package adris.altoclef.tasks.brewing;

/**
 * A brewing request that can never be satisfied under the MC 26.3 rules. Thrown before any ingredient is touched.
 */
public final class BrewValidationException extends IllegalArgumentException {

    public enum Code {
        UNKNOWN_POTION,
        CONTRADICTORY_TIER,
        EXTENDED_AND_STRONG,
        NO_SUCH_TIER,
        BAD_DURATION,
        BAD_LEVEL,
        CONFLICTING_FORMS,
        NOT_BREWABLE,
        NOT_A_PRODUCT,
        EMPTY_REQUEST,
        BAD_COUNT
    }

    private final Code code;

    public BrewValidationException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}

package baritone.api.competition;

/**
 * Real-time Capture-the-Egg state for the single Dragon Egg in the world.
 * Its 10% weighted score counts ONLY when {@link Status#SECURED} in a team's Home Vault / Pedestal.
 */
public record DragonEggState(
        Status status,
        String holderBot,
        FactionId securedByFaction,
        char dimension,
        int x, int y, int z,
        long updatedAtMs) {

    public enum Status {
        END_ISLAND,
        CARRIED,
        DROPPED,
        SECURED
    }

    public static DragonEggState initial() {
        return new DragonEggState(Status.END_ISLAND, "", null, 'e', 0, 65, 0, System.currentTimeMillis());
    }

    public String displayLabel() {
        return switch (status) {
            case END_ISLAND -> "End Island (0, 65, 0)";
            case CARRIED -> "Carried by " + holderBot + " [" + dimLabel(dimension) + "]";
            case DROPPED -> "Dropped @ " + x + "," + y + "," + z + " [" + dimLabel(dimension) + "]";
            case SECURED -> "Secured in " + (securedByFaction != null ? securedByFaction.displayName() : "?") + " Vault";
        };
    }

    private static String dimLabel(char dim) {
        return switch (dim) {
            case 'n' -> "NET";
            case 'e' -> "END";
            default -> "OW";
        };
    }
}

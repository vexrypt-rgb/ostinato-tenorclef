package baritone.training.race;

// Ostinato: credit a live interaction only from observed world or screen state, never from issuing a click.

public final class InteractObserver {

    private InteractObserver() {}

    public static String step(String family, String action) {
        String fam = family == null ? "" : family.trim().toLowerCase();
        String act = action == null ? "" : action.trim().toLowerCase();
        return fam + "." + act;
    }

    /**
     * A use counts when the world actually changed, or the matching container opened, or the player began
     * sleeping. A click by itself is not enough.
     */
    public static boolean used(String family, boolean stateChanged, boolean matchingScreenOpen, boolean sleeping) {
        return switch (family == null ? "" : family) {
            case "door", "button", "lever" -> stateChanged;
            case "chest", "furnace", "crafting" -> matchingScreenOpen;
            case "bed" -> sleeping;
            default -> false;
        };
    }

    public static boolean broken(boolean wasFamily, boolean nowAir) {
        return wasFamily && nowAir;
    }

    public static boolean placed(boolean wasAir, boolean nowFamily) {
        return wasAir && nowFamily;
    }

    /**
     * Live order for one family: use the seeded block, break it, then place it back. A bed puts use last
     * so the player is not asleep when the other two steps still need walking and clicking.
     */
    public static String[] actions(String family) {
        if ("bed".equals(family)) {
            return new String[] {"break", "place", "use"};
        }
        return new String[] {"use", "break", "place"};
    }
}

package baritone.api.rts;

/** Ostinato: registry where a client mod (TenorClef) registers its {@link IRanchRoleRunner}. */
public final class RanchRoleRunners {

    private static volatile IRanchRoleRunner runner;

    private RanchRoleRunners() {}

    public static void register(IRanchRoleRunner value) {
        runner = value;
    }

    public static IRanchRoleRunner get() {
        return runner;
    }
}

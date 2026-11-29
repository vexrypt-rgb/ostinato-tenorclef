package adris.altoclef.tasks.trading;

/**
 * One break-and-replace lectern cycle that makes an unlocked novice librarian lose its profession and
 * rebind, regenerating its offers. A pure state machine: the task feeds it what it can see (is the lectern
 * block there, how many lectern items the player holds, the villager's profession) and executes the
 * returned {@link Command}. Every phase is time-bounded, and every failure after the lectern was broken
 * routes through {@link Phase#RESTORING} so the workstation is put back wherever the world allows.
 * Pure Java (no Minecraft runtime dependency).
 */
public final class LecternRerollCycle {

    public enum Phase {
        BREAKING,
        PICKING_UP,
        WAIT_UNEMPLOYED,
        PLACING,
        WAIT_REBIND,
        /** Failure path: put the lectern back, then report FAIL. */
        RESTORING,
        COMPLETE,
        FAILED
    }

    public enum Command {
        BREAK,
        PICKUP,
        WAIT,
        PLACE,
        /** The player stands inside the empty lectern spot; walk to a free neighbouring block first. */
        STEP_AWAY,
        DONE,
        FAIL
    }

    public record Timeouts(long breakTicks, long pickupTicks, long unemployedTicks, long placeTicks, long rebindTicks) {
        public static final Timeouts DEFAULT = new Timeouts(1200L, 400L, 600L, 900L, 2400L);
    }

    /**
     * What the client can currently observe. {@code profession} is null when the villager is not visible;
     * {@code spotOccupied} is true while a villager stands inside the (empty) lectern block space, which makes
     * placing impossible until it walks away.
     */
    public record Observation(boolean lecternPresent, int lecternItems, String profession, boolean spotOccupied,
                              boolean playerInSpot) {
        public Observation(boolean lecternPresent, int lecternItems, String profession) {
            this(lecternPresent, lecternItems, profession, false, false);
        }

        public Observation(boolean lecternPresent, int lecternItems, String profession, boolean spotOccupied) {
            this(lecternPresent, lecternItems, profession, spotOccupied, false);
        }

        boolean villagerVisible() {
            return profession != null;
        }

        boolean isLibrarian() {
            return MerchantRecord.PROFESSION_LIBRARIAN.equals(profession);
        }

        boolean isUnemployed() {
            return "minecraft:none".equals(profession) || "minecraft:nitwit".equals(profession);
        }
    }

    public record Decision(Command command, String detail, boolean workstationPresent) {
    }

    private final Timeouts timeouts;
    private Phase phase = Phase.BREAKING;
    private static final long NO_ITEM_GRACE_TICKS = 60L;

    private long phaseStartTick = -1L;
    private long noItemSinceTick = -1L;
    private String failure = "";
    private boolean lecternEverBroken;

    public LecternRerollCycle() {
        this(Timeouts.DEFAULT);
    }

    public LecternRerollCycle(Timeouts timeouts) {
        this.timeouts = timeouts;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isTerminal() {
        return phase == Phase.COMPLETE || phase == Phase.FAILED;
    }

    public boolean isComplete() {
        return phase == Phase.COMPLETE;
    }

    public String failure() {
        return failure;
    }

    /** True once the lectern has left the world in this cycle; false means nothing was ever disturbed. */
    public boolean lecternWasBroken() {
        return lecternEverBroken;
    }

    /** After an interruption, give the current phase a fresh time budget. */
    public void onResume(long tick) {
        phaseStartTick = tick;
    }

    public Decision step(Observation obs, long tick) {
        if (phaseStartTick < 0) {
            phaseStartTick = tick;
        }
        long inPhase = tick - phaseStartTick;
        if (!obs.lecternPresent() && !isTerminal()) {
            lecternEverBroken = true;
        }

        switch (phase) {
            case BREAKING -> {
                if (!obs.lecternPresent()) {
                    enter(Phase.PICKING_UP, tick);
                    return step(obs, tick);
                }
                if (inPhase > timeouts.breakTicks()) {
                    return failed("could not break the lectern within " + timeouts.breakTicks() + " ticks", obs);
                }
                return new Decision(Command.BREAK, "breaking lectern", true);
            }
            case PICKING_UP -> {
                if (obs.lecternPresent()) {
                    // Someone (or the villager's world) replaced it; nothing is missing.
                    enter(Phase.WAIT_UNEMPLOYED, tick);
                    return step(obs, tick);
                }
                if (obs.lecternItems() > 0) {
                    enter(Phase.WAIT_UNEMPLOYED, tick);
                    return step(obs, tick);
                }
                if (inPhase > timeouts.pickupTicks()) {
                    return failed("lectern item was not recovered within " + timeouts.pickupTicks()
                            + " ticks; workstation is missing and the lectern is not in the inventory", obs);
                }
                return new Decision(Command.PICKUP, "picking up the dropped lectern", false);
            }
            case WAIT_UNEMPLOYED -> {
                if (!obs.villagerVisible()) {
                    return restoring("villager is no longer visible after the lectern was removed", tick, obs);
                }
                if (obs.isUnemployed()) {
                    enter(Phase.PLACING, tick);
                    return step(obs, tick);
                }
                if (inPhase > timeouts.unemployedTicks()) {
                    return restoring("villager kept profession " + obs.profession() + " for " + timeouts.unemployedTicks()
                            + " ticks after the lectern was removed", tick, obs);
                }
                return new Decision(Command.WAIT, "waiting for the villager to lose its profession", false);
            }
            case PLACING, RESTORING -> {
                if (obs.lecternPresent()) {
                    if (phase == Phase.RESTORING) {
                        phase = Phase.FAILED;
                        return new Decision(Command.FAIL, failure, true);
                    }
                    enter(Phase.WAIT_REBIND, tick);
                    return step(obs, tick);
                }
                if (obs.lecternItems() <= 0) {
                    // A placement the server rejects leaves the client's stack at 0 until the inventory resyncs.
                    if (noItemSinceTick < 0) {
                        noItemSinceTick = tick;
                    }
                    if (tick - noItemSinceTick <= NO_ITEM_GRACE_TICKS) {
                        return new Decision(Command.WAIT, "waiting for the lectern item to reappear in the inventory", false);
                    }
                    phase = Phase.FAILED;
                    failure = failure.isEmpty() ? "no lectern item available to place back" : failure + "; no lectern item to place back";
                    return new Decision(Command.FAIL, failure, false);
                }
                noItemSinceTick = -1L;
                if (inPhase > timeouts.placeTicks()) {
                    phase = Phase.FAILED;
                    failure = (failure.isEmpty() ? "" : failure + "; ") + "could not place the lectern back within "
                            + timeouts.placeTicks() + " ticks (it stays in the inventory)";
                    return new Decision(Command.FAIL, failure, false);
                }
                if (obs.playerInSpot()) {
                    return new Decision(Command.STEP_AWAY, "stepping out of the lectern spot", false);
                }
                if (obs.spotOccupied()) {
                    return new Decision(Command.WAIT, "waiting for a villager to leave the lectern spot", false);
                }
                return new Decision(Command.PLACE, phase == Phase.RESTORING ? "restoring lectern" : "placing lectern", false);
            }
            case WAIT_REBIND -> {
                if (!obs.lecternPresent()) {
                    return restoring("lectern disappeared while waiting for the villager to rebind", tick, obs);
                }
                if (obs.isLibrarian()) {
                    phase = Phase.COMPLETE;
                    return new Decision(Command.DONE, "villager rebound as librarian", true);
                }
                if (obs.villagerVisible() && !obs.isUnemployed()) {
                    phase = Phase.FAILED;
                    failure = "villager took unexpected profession " + obs.profession() + " (lectern is back in place)";
                    return new Decision(Command.FAIL, failure, true);
                }
                if (!obs.villagerVisible() || inPhase > timeouts.rebindTicks()) {
                    phase = Phase.FAILED;
                    failure = "villager did not rebind within " + timeouts.rebindTicks()
                            + " ticks (lectern is back in place)";
                    return new Decision(Command.FAIL, failure, true);
                }
                return new Decision(Command.WAIT, "waiting for the villager to claim the lectern", true);
            }
            case COMPLETE -> {
                return new Decision(Command.DONE, "villager rebound as librarian", true);
            }
            default -> {
                return new Decision(Command.FAIL, failure, obs.lecternPresent());
            }
        }
    }

    private Decision restoring(String reason, long tick, Observation obs) {
        failure = reason;
        enter(Phase.RESTORING, tick);
        return step(obs, tick);
    }

    private Decision failed(String reason, Observation obs) {
        phase = Phase.FAILED;
        failure = reason;
        return new Decision(Command.FAIL, failure, obs.lecternPresent());
    }

    private void enter(Phase next, long tick) {
        phase = next;
        phaseStartTick = tick;
    }
}

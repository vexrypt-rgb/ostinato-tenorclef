package baritone.api.rts;

/**
 * Ostinato: client-side recurring ranch role runner (implemented and registered by TenorClef).
 * <p>
 * Ostinato's {@code RoleBehavior} owns the bounded RTS visit schedule (and optional drop deposit),
 * while the registered runner owns all husbandry/ranch policy (species, pen counts, transport,
 * breeding, culling, safety freezes, and metrics). No Minecraft types appear in this API.
 */
public interface IRanchRoleRunner {

    /**
     * Called when {@code Role.RANCHER} is assigned via {@code #role rancher ...} or Command Center.
     *
     * @param orderLine       canonical role order line (e.g. {@code role rancher interval=60})
     * @param visitIntervalMs bounded interval between scheduled ranch visit cycles in milliseconds
     * @return short human-readable status message
     */
    String onAssigned(String orderLine, long visitIntervalMs);

    /** Called when {@code Role.RANCHER} is stopped or replaced by another role. */
    void onStopped();

    /**
     * Invoked by Ostinato's {@code RoleBehavior} only when the next bounded visit cycle is due.
     *
     * @return true if a ranch visit started, false if no visit was started (e.g. no pens or already active)
     */
    boolean startScheduledVisit();

    /** True while a scheduled ranch visit is currently executing. */
    boolean isVisitActive();

    /**
     * Number of active assigned ranch pens. When zero, {@code RoleBehavior} performs no background
     * ranch scheduling work (proportional to active pens).
     */
    int activePenCount();

    /** Short one-line summary for {@code #role status} and swarm feeds. */
    String describe();
}

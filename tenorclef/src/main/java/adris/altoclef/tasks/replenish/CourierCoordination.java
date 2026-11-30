package adris.altoclef.tasks.replenish;

/**
 * One courier's handle on a {@link CourierClaimLedger} for one replenishment route
 * ({@code item / source chest / destination chest}). Keeps the route keys and courier id out of the session logic and
 * throttles heartbeats so a file-backed ledger is not rewritten every tick.
 */
public final class CourierCoordination {

    private static final long HEARTBEAT_EVERY_MS = 1_000L;

    private final CourierClaimLedger ledger;
    private final String courierId;
    private final String itemId;
    private final String srcKey;
    private final String dstKey;
    private long lastHeartbeatMs = Long.MIN_VALUE / 2;
    private int expiredBaseline = -1;

    private static volatile CourierClaimLedger shared;

    /**
     * Ledger shared by every courier on this machine. Defaults to {@code ~/.tenorclef/courier-claims.txt}; override with
     * {@code -Dtenorclef.courier.ledger=<file>} (several client processes must point at the same file).
     */
    public static CourierClaimLedger sharedLedger() {
        CourierClaimLedger l = shared;
        if (l == null) {
            synchronized (CourierCoordination.class) {
                l = shared;
                if (l == null) {
                    String override = System.getProperty("tenorclef.courier.ledger");
                    java.nio.file.Path file = override != null && !override.isBlank()
                            ? java.nio.file.Paths.get(override)
                            : java.nio.file.Paths.get(System.getProperty("user.home", "."), ".tenorclef", "courier-claims.txt");
                    l = new CourierClaimLedger(new CourierClaimLedger.FileStore(file));
                    shared = l;
                }
            }
        }
        return l;
    }

    public CourierCoordination(CourierClaimLedger ledger, String courierId, String itemId, String srcKey, String dstKey) {
        this.ledger = ledger;
        this.courierId = courierId;
        this.itemId = itemId;
        this.srcKey = srcKey;
        this.dstKey = dstKey;
    }

    public String courierId() {
        return courierId;
    }

    public String srcKey() {
        return srcKey;
    }

    public String dstKey() {
        return dstKey;
    }

    public CourierClaimLedger ledger() {
        return ledger;
    }

    public CourierClaimLedger.Grant claim(int verifiedDeficit, long now) {
        return ledger.claim(courierId, itemId, srcKey, dstKey, verifiedDeficit, now);
    }

    public int destAllowance(String claimId, int freshDeficit, long now) {
        return ledger.destAllowance(claimId, freshDeficit, now);
    }

    public int reserveSource(String claimId, int freshSurplus, long now) {
        return ledger.reserveSource(claimId, freshSurplus, now);
    }

    public int inFlightToDestination(long now) {
        return ledger.inFlightToDestination(itemId, dstKey, now);
    }

    public long earliestPeerExpiry(long now) {
        long earliest = Long.MAX_VALUE;
        for (CourierClaimLedger.Claim c : ledger.liveClaims(now)) {
            if (c.itemId().equals(itemId) && c.dstKey().equals(dstKey) && c.destQty() > 0
                    && !c.courier().equals(courierId)) {
                earliest = Math.min(earliest, ledger.expiryOf(c));
            }
        }
        return earliest;
    }

    /** Heartbeats at most once per second. Returns the number of stale claims purged since the previous call. */
    public int heartbeat(long now) {
        if (now - lastHeartbeatMs < HEARTBEAT_EVERY_MS) {
            return 0;
        }
        lastHeartbeatMs = now;
        ledger.heartbeat(courierId, now);
        int expired = ledger.stats(now).expiredClaims();
        int delta = expiredBaseline < 0 ? 0 : Math.max(0, expired - expiredBaseline);
        expiredBaseline = expired;
        return delta;
    }

    public void markSourceDry(long now) {
        ledger.markSourceDry(itemId, srcKey, courierId, now);
    }

    public void clearSourceDry() {
        ledger.clearSourceDry(itemId, srcKey);
    }

    /** A peer (not this courier) recently saw the source at its reserve. */
    public boolean sourceKnownDry(long now) {
        return ledger.isSourceDryByPeer(itemId, srcKey, courierId, now);
    }

    public boolean tryLockChest(String chestKey, long now) {
        return ledger.tryLockChest(chestKey, courierId, now);
    }

    public void unlockChest(String chestKey) {
        ledger.unlockChest(chestKey, courierId);
    }

    public void releaseAll() {
        ledger.releaseAll(courierId);
    }
}

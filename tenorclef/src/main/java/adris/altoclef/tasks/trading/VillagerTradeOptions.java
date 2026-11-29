package adris.altoclef.tasks.trading;

import java.util.Objects;

/**
 * Opt-in policy knobs for a villager acquisition order beyond Phase 1.1 (survey radius, restock patience,
 * librarian reroll limit). {@link #DEFAULT} reproduces Phase 1.1 behaviour: no waiting, no rerolling.
 * Pure Java (no Minecraft runtime dependency).
 */
public final class VillagerTradeOptions {

    public static final int DEFAULT_SEARCH_RADIUS = 32;
    public static final int MAX_SEARCH_RADIUS = 96;
    public static final int MAX_REROLLS = 200;
    /** One Minecraft day; villagers restock at most twice per day, so longer patience is pointless. */
    public static final long MAX_RESTOCK_WAIT_TICKS = 24_000L;

    public static final VillagerTradeOptions DEFAULT = new VillagerTradeOptions(DEFAULT_SEARCH_RADIUS, 0L, 0);

    private final int searchRadius;
    private final long restockWaitTicks;
    private final int maxRerolls;

    public VillagerTradeOptions(int searchRadius, long restockWaitTicks, int maxRerolls) {
        if (searchRadius < 1 || searchRadius > MAX_SEARCH_RADIUS) {
            throw new IllegalArgumentException("search radius must be in [1," + MAX_SEARCH_RADIUS + "], got " + searchRadius);
        }
        if (restockWaitTicks < 0 || restockWaitTicks > MAX_RESTOCK_WAIT_TICKS) {
            throw new IllegalArgumentException("restock wait must be in [0," + (MAX_RESTOCK_WAIT_TICKS / 20) + "] seconds, got "
                    + (restockWaitTicks / 20.0));
        }
        if (maxRerolls < 0 || maxRerolls > MAX_REROLLS) {
            throw new IllegalArgumentException("reroll limit must be in [0," + MAX_REROLLS + "], got " + maxRerolls);
        }
        this.searchRadius = searchRadius;
        this.restockWaitTicks = restockWaitTicks;
        this.maxRerolls = maxRerolls;
    }

    public int searchRadius() {
        return searchRadius;
    }

    /** Total patience for a sold-out best merchant; 0 disables waiting. */
    public long restockWaitTicks() {
        return restockWaitTicks;
    }

    public boolean allowsRestockWait() {
        return restockWaitTicks > 0;
    }

    /** Maximum lectern break/replace cycles; 0 means rerolling is not opted into. */
    public int maxRerolls() {
        return maxRerolls;
    }

    public boolean allowsReroll() {
        return maxRerolls > 0;
    }

    public boolean isDefault() {
        return equals(DEFAULT);
    }

    public VillagerTradeOptions withSearchRadius(int radius) {
        return new VillagerTradeOptions(radius, restockWaitTicks, maxRerolls);
    }

    public VillagerTradeOptions withRestockWaitSeconds(double seconds) {
        return new VillagerTradeOptions(searchRadius, Math.round(seconds * 20.0), maxRerolls);
    }

    public VillagerTradeOptions withMaxRerolls(int rerolls) {
        return new VillagerTradeOptions(searchRadius, restockWaitTicks, rerolls);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof VillagerTradeOptions that)) return false;
        return searchRadius == that.searchRadius
                && restockWaitTicks == that.restockWaitTicks
                && maxRerolls == that.maxRerolls;
    }

    @Override
    public int hashCode() {
        return Objects.hash(searchRadius, restockWaitTicks, maxRerolls);
    }

    @Override
    public String toString() {
        return "search=" + searchRadius + " wait=" + (restockWaitTicks / 20) + "s reroll=" + maxRerolls;
    }
}

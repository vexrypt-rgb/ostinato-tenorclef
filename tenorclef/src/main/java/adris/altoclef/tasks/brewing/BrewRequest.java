package adris.altoclef.tasks.brewing;

import java.util.List;
import java.util.Objects;

/**
 * Pure-Java immutable brewing request parsed from the normal player command entry point: a validated {@link BrewJob}
 * plus where the stand is and how far to look for supply containers.
 */
public final class BrewRequest {

    public static final int DEFAULT_BATCH_COUNT = 3;
    public static final int DEFAULT_SUPPLY_RADIUS = 8;

    private final BrewJob job;
    private final boolean hasExplicitStandPos;
    private final int standX;
    private final int standY;
    private final int standZ;
    private final int supplySearchRadius;
    private final boolean acquire;

    public BrewRequest(BrewJob job,
                       boolean hasExplicitStandPos,
                       int standX,
                       int standY,
                       int standZ,
                       int supplySearchRadius) {
        this(job, hasExplicitStandPos, standX, standY, standZ, supplySearchRadius, false);
    }

    /**
     * @param acquire when the stand, the inventory and nearby containers cannot cover the job, go and get the rest
     *                (catalogue gathering and crafting, glass bottles filled at water) instead of stopping
     */
    public BrewRequest(BrewJob job,
                       boolean hasExplicitStandPos,
                       int standX,
                       int standY,
                       int standZ,
                       int supplySearchRadius,
                       boolean acquire) {
        this.job = Objects.requireNonNull(job, "job");
        this.acquire = acquire;
        if (supplySearchRadius < 1 || supplySearchRadius > 32) {
            throw new IllegalArgumentException("supplySearchRadius must be between 1 and 32, got " + supplySearchRadius);
        }
        this.hasExplicitStandPos = hasExplicitStandPos;
        this.standX = standX;
        this.standY = standY;
        this.standZ = standZ;
        this.supplySearchRadius = supplySearchRadius;
    }

    public static BrewRequest of(List<BrewOrder> orders) {
        return new BrewRequest(BrewJob.of(orders), false, 0, 0, 0, DEFAULT_SUPPLY_RADIUS);
    }

    /** One order for {@code count} of the potion named by {@code potionName}, e.g. {@code of("splash healing II", 3)}. */
    public static BrewRequest of(String potionName, int count) {
        return of(List.of(BrewOrder.of(PotionSpecParser.parse(potionName), count)));
    }

    public BrewJob job() {
        return job;
    }

    public List<BrewOrder> orders() {
        return job.orders();
    }

    /** Total potions requested across all orders. */
    public int totalCount() {
        int n = 0;
        for (BrewOrder o : job.orders()) n += o.count();
        return n;
    }

    public boolean hasExplicitStandPos() {
        return hasExplicitStandPos;
    }

    public int standX() {
        return standX;
    }

    public int standY() {
        return standY;
    }

    public int standZ() {
        return standZ;
    }

    public int supplySearchRadius() {
        return supplySearchRadius;
    }

    public boolean acquire() {
        return acquire;
    }

    public BrewRequest withStand(int x, int y, int z) {
        return new BrewRequest(job, true, x, y, z, supplySearchRadius, acquire);
    }

    public BrewRequest withAcquire(boolean acquire) {
        return new BrewRequest(job, hasExplicitStandPos, standX, standY, standZ, supplySearchRadius, acquire);
    }

    public String describe() {
        StringBuilder sb = new StringBuilder(job.describe());
        if (hasExplicitStandPos) {
            sb.append(" at (").append(standX).append(", ").append(standY).append(", ").append(standZ).append(')');
        }
        if (acquire) {
            sb.append(" [acquire missing supplies]");
        }
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof BrewRequest that)) return false;
        return hasExplicitStandPos == that.hasExplicitStandPos
                && standX == that.standX
                && standY == that.standY
                && standZ == that.standZ
                && supplySearchRadius == that.supplySearchRadius
                && acquire == that.acquire
                && Objects.equals(job.orders(), that.job.orders());
    }

    @Override
    public int hashCode() {
        return Objects.hash(job.orders(), hasExplicitStandPos, standX, standY, standZ, supplySearchRadius, acquire);
    }

    @Override
    public String toString() {
        return describe();
    }
}

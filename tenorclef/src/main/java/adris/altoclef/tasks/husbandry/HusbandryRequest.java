package adris.altoclef.tasks.husbandry;

import java.util.Objects;

/**
 * Immutable request describing an animal husbandry goal for a designated fenced pen.
 * <p>
 * Supports all standard farm species ({@link AnimalSpecies}: cows, sheep, pigs, chickens)
 * across four modes:
 * <ul>
 *     <li>{@link Mode#GROW}: Phase 6.1 pen-growth mode (breed up to {@link #targetCount()} without overshoot).</li>
 *     <li>{@link Mode#MAINTAIN}: breed up to target, transport initial stock if requested, and cull excess unmarked adults down to {@link #minFloor()}.</li>
 *     <li>{@link Mode#CULL}: cull excess unmarked adults down to {@link #cullCap()} / {@link #minFloor()} without touching babies or named animals.</li>
 *     <li>{@link Mode#TRANSPORT}: lead or tempt outside animals into the pen, verify enclosure, and close gates safely.</li>
 * </ul>
 */
public final class HusbandryRequest {

    public static final String SPECIES_COW = AnimalSpecies.COW.id();
    /** Minimum breeding stock floor: culling must never drop a pen below 2 adult animals. */
    public static final int MIN_BREEDING_STOCK = 2;

    public enum Mode {
        GROW,
        MAINTAIN,
        CULL,
        TRANSPORT
    }

    public enum TransportMode {
        NONE,
        LEAD_ONLY,
        TEMPT_ONLY,
        LEAD_OR_TEMPT
    }

    private final AnimalSpecies animalSpecies;
    private final Mode mode;
    private final int targetCount;
    private final int cullCap;
    private final int minFloor;
    private final boolean cullEnabled;
    private final int transportCount;
    private final TransportMode transportMode;
    private final boolean recurringVisit;
    private final boolean hasExplicitSeedPos;
    private final int seedX;
    private final int seedY;
    private final int seedZ;
    private final boolean hasExplicitBox;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;

    private HusbandryRequest(AnimalSpecies animalSpecies,
                             Mode mode,
                             int targetCount,
                             int cullCap,
                             int minFloor,
                             boolean cullEnabled,
                             int transportCount,
                             TransportMode transportMode,
                             boolean recurringVisit,
                             boolean hasExplicitSeedPos,
                             int seedX,
                             int seedY,
                             int seedZ,
                             boolean hasExplicitBox,
                             int minX,
                             int minY,
                             int minZ,
                             int maxX,
                             int maxY,
                             int maxZ) {
        this.animalSpecies = Objects.requireNonNull(animalSpecies, "animalSpecies");
        this.mode = Objects.requireNonNull(mode, "mode");
        if (targetCount < 1) {
            throw new IllegalArgumentException("targetCount must be >= 1, got " + targetCount);
        }
        if (cullEnabled && minFloor < MIN_BREEDING_STOCK) {
            throw new IllegalArgumentException(
                    "cull floor must be >= " + MIN_BREEDING_STOCK + " (minimum breeding stock), got " + minFloor);
        }
        if (cullEnabled && cullCap < minFloor) {
            throw new IllegalArgumentException(
                    "cull cap (" + cullCap + ") must be >= floor (" + minFloor + ")");
        }
        if (transportCount < 0) {
            throw new IllegalArgumentException("transportCount must be >= 0, got " + transportCount);
        }
        this.targetCount = targetCount;
        this.cullCap = cullCap;
        this.minFloor = minFloor;
        this.cullEnabled = cullEnabled;
        this.transportCount = transportCount;
        this.transportMode = transportMode == null ? TransportMode.NONE : transportMode;
        this.recurringVisit = recurringVisit;
        this.hasExplicitSeedPos = hasExplicitSeedPos;
        this.seedX = seedX;
        this.seedY = seedY;
        this.seedZ = seedZ;
        this.hasExplicitBox = hasExplicitBox;
        this.minX = Math.min(minX, maxX);
        this.minY = Math.min(minY, maxY);
        this.minZ = Math.min(minZ, maxZ);
        this.maxX = Math.max(minX, maxX);
        this.maxY = Math.max(minY, maxY);
        this.maxZ = Math.max(minZ, maxZ);
    }

    public static String normalizeSpecies(String raw) {
        AnimalSpecies parsed = AnimalSpecies.parse(raw);
        if (parsed != null) {
            return parsed.id();
        }
        return raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public static HusbandryRequest grow(AnimalSpecies species, int targetCount) {
        return new HusbandryRequest(species, Mode.GROW, targetCount,
                Math.max(MIN_BREEDING_STOCK, targetCount), Math.max(MIN_BREEDING_STOCK, targetCount), false,
                0, TransportMode.NONE, false,
                false, 0, 0, 0,
                false, 0, 0, 0, 0, 0, 0);
    }

    public static HusbandryRequest maintain(AnimalSpecies species, int cap, int floor,
                                            int transportCount, TransportMode transportMode) {
        int safeFloor = Math.max(MIN_BREEDING_STOCK, floor);
        int safeCap = Math.max(safeFloor, cap);
        TransportMode tm = transportCount > 0
                ? (transportMode == null || transportMode == TransportMode.NONE ? TransportMode.LEAD_ONLY : transportMode)
                : TransportMode.NONE;
        return new HusbandryRequest(species, Mode.MAINTAIN, safeCap,
                safeCap, safeFloor, true,
                transportCount, tm, false,
                false, 0, 0, 0,
                false, 0, 0, 0, 0, 0, 0);
    }

    public static HusbandryRequest cull(AnimalSpecies species, int cap, int floor) {
        int safeFloor = Math.max(MIN_BREEDING_STOCK, floor);
        int safeCap = Math.max(safeFloor, cap);
        return new HusbandryRequest(species, Mode.CULL, safeCap,
                safeCap, safeFloor, true,
                0, TransportMode.NONE, false,
                false, 0, 0, 0,
                false, 0, 0, 0, 0, 0, 0);
    }

    public static HusbandryRequest transport(AnimalSpecies species, int count, TransportMode transportMode) {
        if (count < 1) {
            throw new IllegalArgumentException("transport count must be >= 1, got " + count);
        }
        TransportMode tm = (transportMode == null || transportMode == TransportMode.NONE)
                ? TransportMode.LEAD_ONLY : transportMode;
        return new HusbandryRequest(species, Mode.TRANSPORT, count,
                Math.max(MIN_BREEDING_STOCK, count), Math.max(MIN_BREEDING_STOCK, count), false,
                count, tm, false,
                false, 0, 0, 0,
                false, 0, 0, 0, 0, 0, 0);
    }

    // ---- Phase 6.1 backward-compatible factory methods ----

    public static HusbandryRequest growCows(int targetCount) {
        return grow(AnimalSpecies.COW, targetCount);
    }

    public static HusbandryRequest growCowsAt(int targetCount, int seedX, int seedY, int seedZ) {
        return grow(AnimalSpecies.COW, targetCount).withSeedPos(seedX, seedY, seedZ);
    }

    public static HusbandryRequest growCowsInBox(int targetCount,
                                                 int minX, int minY, int minZ,
                                                 int maxX, int maxY, int maxZ) {
        return grow(AnimalSpecies.COW, targetCount).withBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    public HusbandryRequest withSeedPos(int sx, int sy, int sz) {
        return new HusbandryRequest(animalSpecies, mode, targetCount, cullCap, minFloor, cullEnabled,
                transportCount, transportMode, recurringVisit,
                true, sx, sy, sz,
                false, 0, 0, 0, 0, 0, 0);
    }

    public HusbandryRequest withBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        return new HusbandryRequest(animalSpecies, mode, targetCount, cullCap, minFloor, cullEnabled,
                transportCount, transportMode, recurringVisit,
                false, 0, 0, 0,
                true, x0, y0, z0, x1, y1, z1);
    }

    public HusbandryRequest asRecurringVisit() {
        return new HusbandryRequest(animalSpecies, mode, targetCount, cullCap, minFloor, cullEnabled,
                transportCount, transportMode, true,
                hasExplicitSeedPos, seedX, seedY, seedZ,
                hasExplicitBox, minX, minY, minZ, maxX, maxY, maxZ);
    }

    public AnimalSpecies animalSpecies() {
        return animalSpecies;
    }

    public String species() {
        return animalSpecies.id();
    }

    public Mode mode() {
        return mode;
    }

    public int targetCount() {
        return targetCount;
    }

    public int cullCap() {
        return cullCap;
    }

    public int minFloor() {
        return minFloor;
    }

    public boolean cullEnabled() {
        return cullEnabled;
    }

    public int transportCount() {
        return transportCount;
    }

    public TransportMode transportMode() {
        return transportMode;
    }

    public boolean recurringVisit() {
        return recurringVisit;
    }

    public boolean hasExplicitSeedPos() {
        return hasExplicitSeedPos;
    }

    public int seedX() {
        return seedX;
    }

    public int seedY() {
        return seedY;
    }

    public int seedZ() {
        return seedZ;
    }

    public boolean hasExplicitBox() {
        return hasExplicitBox;
    }

    public int minX() {
        return minX;
    }

    public int minY() {
        return minY;
    }

    public int minZ() {
        return minZ;
    }

    public int maxX() {
        return maxX;
    }

    public int maxY() {
        return maxY;
    }

    public int maxZ() {
        return maxZ;
    }

    public String describe() {
        String base = switch (mode) {
            case GROW -> "grow " + animalSpecies.plural() + " to " + targetCount;
            case MAINTAIN -> "maintain " + animalSpecies.plural() + " at " + cullCap
                    + (minFloor != cullCap ? " (floor " + minFloor + ")" : "")
                    + (transportCount > 0 ? " + lead " + transportCount : "");
            case CULL -> "cull " + animalSpecies.plural() + " to " + minFloor
                    + (cullCap != minFloor ? " (cap " + cullCap + ")" : "");
            case TRANSPORT -> (transportMode == TransportMode.TEMPT_ONLY ? "tempt " : "lead ")
                    + transportCount + " " + animalSpecies.plural() + " into pen";
        };
        if (hasExplicitBox) {
            return base + " in box[" + minX + "," + minY + "," + minZ + ".." + maxX + "," + maxY + "," + maxZ + "]";
        }
        if (hasExplicitSeedPos) {
            return base + " at (" + seedX + "," + seedY + "," + seedZ + ")";
        }
        return base;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof HusbandryRequest that)) return false;
        return animalSpecies == that.animalSpecies
                && mode == that.mode
                && targetCount == that.targetCount
                && cullCap == that.cullCap
                && minFloor == that.minFloor
                && cullEnabled == that.cullEnabled
                && transportCount == that.transportCount
                && transportMode == that.transportMode
                && recurringVisit == that.recurringVisit
                && hasExplicitSeedPos == that.hasExplicitSeedPos
                && seedX == that.seedX && seedY == that.seedY && seedZ == that.seedZ
                && hasExplicitBox == that.hasExplicitBox
                && minX == that.minX && minY == that.minY && minZ == that.minZ
                && maxX == that.maxX && maxY == that.maxY && maxZ == that.maxZ;
    }

    @Override
    public int hashCode() {
        return Objects.hash(animalSpecies, mode, targetCount, cullCap, minFloor, cullEnabled,
                transportCount, transportMode, recurringVisit,
                hasExplicitSeedPos, seedX, seedY, seedZ,
                hasExplicitBox, minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public String toString() {
        return describe();
    }
}

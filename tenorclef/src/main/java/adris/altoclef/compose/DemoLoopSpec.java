package adris.altoclef.compose;

import java.util.Locale;
import java.util.Objects;
import java.util.Properties;

/**
 * Simple, explicit, bounded stop condition for a {@link DemoRoutine}.
 * <p>
 * Intentionally NOT an unbounded programming language: only fixed, inspectable loop modes
 * with a mandatory safety cap ({@code 1..HARD_MAX_ITERATIONS}) so routines can never spin forever.
 */
public final class DemoLoopSpec {

    public enum Mode {
        ONCE,
        MAX_ITERATIONS,
        UNTIL_SOURCE_EMPTY,
        UNTIL_TARGET_COUNT
    }

    public static final int DEFAULT_SAFETY_CAP = 32;
    public static final int HARD_MAX_ITERATIONS = 100;

    private static final DemoLoopSpec ONCE_INSTANCE = new DemoLoopSpec(Mode.ONCE, 1, "", "", 0);

    private final Mode mode;
    private final int maxIterations;
    private final String stationName;
    private final String stationKey;
    private final String itemId;
    private final int targetCount;

    private DemoLoopSpec(Mode mode, int maxIterations, String stationName, String itemId, int targetCount) {
        this.mode = Objects.requireNonNull(mode, "mode");
        if (mode == Mode.ONCE) {
            this.maxIterations = 1;
            this.stationName = "";
            this.stationKey = "";
            this.itemId = "";
            this.targetCount = 0;
            return;
        }
        if (maxIterations < 1 || maxIterations > HARD_MAX_ITERATIONS) {
            throw new IllegalArgumentException(
                    "Loop safety cap must be between 1 and " + HARD_MAX_ITERATIONS + ", got " + maxIterations);
        }
        this.maxIterations = maxIterations;
        this.stationName = DemoStep.normalizeStationDisplay(stationName);
        this.stationKey = this.stationName.isEmpty() ? "" : DemoStep.normalizeStationKey(this.stationName);
        this.itemId = DemoStep.normalizeItemId(itemId);
        if (mode == Mode.UNTIL_TARGET_COUNT) {
            if (targetCount <= 0) {
                throw new IllegalArgumentException("Loop target count must be > 0, got " + targetCount);
            }
            this.targetCount = targetCount;
        } else {
            this.targetCount = 0;
        }
    }

    public static DemoLoopSpec once() {
        return ONCE_INSTANCE;
    }

    public static DemoLoopSpec maxIterations(int maxIterations) {
        return new DemoLoopSpec(Mode.MAX_ITERATIONS, maxIterations, "", "", 0);
    }

    public static DemoLoopSpec untilSourceEmpty(String stationName, String itemId, int safetyCap) {
        return new DemoLoopSpec(Mode.UNTIL_SOURCE_EMPTY, safetyCap, stationName, itemId, 0);
    }

    public static DemoLoopSpec untilSourceEmpty(String stationName, String itemId) {
        return untilSourceEmpty(stationName, itemId, DEFAULT_SAFETY_CAP);
    }

    public static DemoLoopSpec untilTargetCount(int targetCount, String itemId, String stationName, int safetyCap) {
        return new DemoLoopSpec(Mode.UNTIL_TARGET_COUNT, safetyCap, stationName, itemId, targetCount);
    }

    public static DemoLoopSpec untilTargetCount(int targetCount, String itemId, String stationName) {
        return untilTargetCount(targetCount, itemId, stationName, DEFAULT_SAFETY_CAP);
    }

    public Mode mode() {
        return mode;
    }

    public boolean isLooping() {
        return mode != Mode.ONCE;
    }

    public int maxIterations() {
        return maxIterations;
    }

    /** Optional explicit station role; empty means infer from routine steps. */
    public String stationName() {
        return stationName;
    }

    public String stationKey() {
        return stationKey;
    }

    /** Optional explicit item id; empty means infer from routine steps. */
    public String itemId() {
        return itemId;
    }

    public int targetCount() {
        return targetCount;
    }

    public String describe() {
        return switch (mode) {
            case ONCE -> "ONCE (1 pass)";
            case MAX_ITERATIONS -> "REPEAT at most " + maxIterations
                    + (maxIterations == 1 ? " iteration" : " iterations");
            case UNTIL_SOURCE_EMPTY -> {
                String where = stationName.isEmpty() ? "source station" : "\"" + stationName + "\"";
                String what = itemId.isEmpty() ? "" : " (" + itemId + ")";
                yield "REPEAT until " + where + " empty" + what + " [safety cap: " + maxIterations + "]";
            }
            case UNTIL_TARGET_COUNT -> {
                String where = stationName.isEmpty() ? "destination" : "\"" + stationName + "\"";
                String what = itemId.isEmpty() ? "target item" : itemId;
                yield "REPEAT until " + where + " reaches " + targetCount + "x " + what
                        + " [safety cap: " + maxIterations + "]";
            }
        };
    }

    public void writeToProperties(Properties props) {
        props.setProperty("loop.mode", mode.name());
        if (mode != Mode.ONCE) {
            props.setProperty("loop.maxIterations", Integer.toString(maxIterations));
            if (!stationName.isEmpty()) {
                props.setProperty("loop.station", stationName);
            }
            if (!itemId.isEmpty()) {
                props.setProperty("loop.item", itemId);
            }
            if (mode == Mode.UNTIL_TARGET_COUNT) {
                props.setProperty("loop.targetCount", Integer.toString(targetCount));
            }
        }
    }

    public static DemoLoopSpec fromProperties(Properties props) {
        String rawMode = props.getProperty("loop.mode", "ONCE").trim().toUpperCase(Locale.ROOT);
        Mode mode = rawMode.isEmpty() ? Mode.ONCE : Mode.valueOf(rawMode);
        if (mode == Mode.ONCE) {
            return once();
        }
        int maxIter = Integer.parseInt(props.getProperty("loop.maxIterations",
                Integer.toString(DEFAULT_SAFETY_CAP)).trim());
        String station = props.getProperty("loop.station", "");
        String item = props.getProperty("loop.item", "");
        int target = Integer.parseInt(props.getProperty("loop.targetCount", "0").trim());
        return new DemoLoopSpec(mode, maxIter, station, item, target);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DemoLoopSpec that)) return false;
        return maxIterations == that.maxIterations
                && targetCount == that.targetCount
                && mode == that.mode
                && stationName.equals(that.stationName)
                && stationKey.equals(that.stationKey)
                && itemId.equals(that.itemId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(mode, maxIterations, stationName, stationKey, itemId, targetCount);
    }

    @Override
    public String toString() {
        return describe();
    }
}

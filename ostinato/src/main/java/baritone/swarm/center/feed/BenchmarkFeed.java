package baritone.swarm.center.feed;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Ostinato: the fleet's machine benchmark as {@code /center/snapshot} reports it ({@code "benchmark"}, or the body of
 * {@code GET /benchmark}): the ladder of bot counts tried, each step's readings and verdict, and the answer.
 */
public record BenchmarkFeed(boolean present, boolean running, String phase, int bots, int from, int to, List<Step> steps,
                            int recommendedBots, int recommendedFights, int suggestedXmxGb, String summary, int cores,
                            int tickThreads, double fleetXmxGb) {

    public static final BenchmarkFeed EMPTY = new BenchmarkFeed(false, false, "", 0, 0, 0, List.of(), 0, 0, 0, "", 0, 0, 0);

    /** One finished step. NaN: not read. */
    public record Step(int bots, int fights, double fightsSeen, double cpu, double serverP95Ms, double lateTicks,
                       double tickWorkMs, double heap, boolean pass, List<String> reasons) {

        /** The step as one line: bots, fights, the readings, and why it failed. */
        public String line() {
            StringBuilder sb = new StringBuilder();
            sb.append(pass ? "PASS " : "FAIL ").append(bots).append(" bots, ").append(fights).append(" fights:");
            if (!Double.isNaN(cpu)) sb.append(String.format(Locale.ROOT, " CPU %.0f%%", 100 * cpu));
            if (!Double.isNaN(serverP95Ms)) sb.append(String.format(Locale.ROOT, ", server P95 %.1f ms", serverP95Ms));
            if (!Double.isNaN(lateTicks)) sb.append(String.format(Locale.ROOT, ", late ticks %.1f%%", 100 * lateTicks));
            if (!Double.isNaN(heap)) sb.append(String.format(Locale.ROOT, ", heap %.0f%%", 100 * heap));
            if (!reasons.isEmpty()) sb.append(" (").append(String.join("; ", reasons)).append(')');
            return sb.toString();
        }
    }

    public static BenchmarkFeed fromObject(Map<String, Object> o) {
        if (o == null || o.isEmpty() || !o.containsKey("phase")) return EMPTY;
        List<Step> steps = new ArrayList<>();
        for (Map<String, Object> s : Json.objs(o, "steps")) {
            steps.add(new Step(Json.i32(s, "bots", 0), Json.i32(s, "fights", 0), Json.dbl(s, "fightsSeen", Double.NaN),
                    Json.dbl(s, "cpu", Double.NaN), Json.dbl(s, "serverP95Ms", Double.NaN), Json.dbl(s, "lateTicks", Double.NaN),
                    Json.dbl(s, "tickWorkMs", Double.NaN), Json.dbl(s, "heap", Double.NaN), Json.bool(s, "pass", false),
                    List.copyOf(Json.strs(s, "reasons"))));
        }
        Map<String, Object> m = Json.obj(o, "machine");
        return new BenchmarkFeed(true, Json.bool(o, "running", false), Json.str(o, "phase", ""), Json.i32(o, "bots", 0),
                Json.i32(o, "from", 0), Json.i32(o, "to", 0), List.copyOf(steps), Json.i32(o, "recommendedBots", 0),
                Json.i32(o, "recommendedFights", 0), Json.i32(o, "suggestedXmxGb", 0), Json.str(o, "summary", ""),
                m == null ? 0 : Json.i32(m, "cores", 0), m == null ? 0 : Json.i32(m, "tickThreads", 0),
                m == null ? 0 : Json.dbl(m, "fleetXmxGb", 0));
    }

    /** The headline: what it is doing, or its answer. */
    public String headline() {
        if (!present) return "Not run: press Benchmark";
        if (running) return "Running: " + phase + " at " + bots + " bots (" + steps.size() + " steps done)";
        return summary.isEmpty() ? "Stopped" : summary;
    }

    /** The machine it ran on. */
    public String machineLine() {
        if (!present || cores == 0) return "";
        return String.format(Locale.ROOT, "Machine: %d cores; fleet: %d tick threads, %.1f GB heap", cores, tickThreads, fleetXmxGb);
    }
}

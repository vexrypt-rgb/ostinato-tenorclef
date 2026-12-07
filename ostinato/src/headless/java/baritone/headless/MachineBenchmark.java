/*
 * Ostinato: the machine benchmark for training capacity. New file.
 */
package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * How many bots, and so how many 1v1 fights at once, this machine can train with. It climbs a ladder of bot counts; at
 * each step it puts the fleet under real fight load (a {@link Load}), waits for it to warm up, then samples the machine
 * ({@link Probe}) for a while and judges the step against {@link Limits}: host CPU, the Minecraft server's tick time
 * (P95), the fleet's late ticks (its 50 ms tick loop running over), and the fleet's heap after collection. The first
 * failing step ends the climb (a heavier step only fails harder); with {@code refine}, the gap between the last pass and
 * the first fail is then halved until it is small. The answer is the largest passing step.
 *
 * <p>Pure logic: no clock, threads or I/O of its own; {@link #step(long)} is called every second or so.
 */
public final class MachineBenchmark {

    /** One step fails if any measure is over its limit. NaN: that measure is not judged (it could not be read). */
    public record Limits(double cpu, double serverP95Ms, double lateTicks, double heap) {
        public static final Limits DEFAULT = new Limits(0.85, 40.0, 0.05, 0.80);
    }

    /**
     * The ladder: {@code from}, {@code from + stepBy}, ... up to {@code to} (each even: a 1v1 needs two bots), with
     * {@code warmupMs} of fighting before {@code sampleMs} of sampling, and at most {@code scaleTimeoutMs} for the
     * bots to join and the fights to start.
     */
    public record Config(int from, int to, int stepBy, long warmupMs, long sampleMs, long scaleTimeoutMs, long sampleEveryMs,
                         boolean refine, Limits limits) {
        public Config {
            if (from < 2 || to < from || stepBy < 2) throw new IllegalArgumentException("need 2 <= from <= to and stepBy >= 2");
            if (warmupMs < 0 || sampleMs <= 0 || scaleTimeoutMs <= 0 || sampleEveryMs <= 0)
                throw new IllegalArgumentException("warmupMs >= 0, sampleMs, scaleTimeoutMs and sampleEveryMs > 0");
            from = even(from);
            to = Math.max(from, to - (to % 2));
        }
    }

    /**
     * One reading. Counters ({@code ticks}, {@code overruns}, {@code tickWorkTotalMs}) are cumulative; the step uses
     * their change over its window. {@code heapUsed} is the fleet's heap in use now (the window's lowest reading is
     * taken as the live set).
     */
    public record Sample(double cpu, double serverAvgMs, double serverP95Ms, long ticks, long overruns, double tickWorkTotalMs,
                         long heapUsed, long heapMax, int ready, int fighting) {
    }

    /** Reads the machine. */
    public interface Probe {
        Sample sample();
    }

    /** Puts the fleet under fight load: {@code bots} bots in {@code fights} 1v1 fights at once. */
    public interface Load {
        void start(int bots, int fights);

        /** Called on every benchmark step while a step's load is coming up (to start the fights once the bots are in). */
        default void tick() {
        }

        /** Ends the fights (at once) so the next step can start. */
        void stop();

        /** Stopped and cleaned up after {@link #stop()}. */
        boolean idle();

        /** Bots ready to fight now. */
        int ready();

        /** Fights running now. */
        int fighting();
    }

    public enum Phase { STARTING, WARMUP, SAMPLING, STOPPING, DONE }

    /** A finished step. */
    public record Result(int bots, int fights, double fightsSeen, double cpu, double serverAvgMs, double serverP95Ms,
                         double lateTicks, double tickWorkMs, double heap, long heapFloorBytes, long heapMaxBytes,
                         boolean pass, List<String> reasons) {
    }

    private final Config config;
    private final Probe probe;
    private final Load load;
    private final List<Result> results = new ArrayList<>();
    private final List<Sample> window = new ArrayList<>();
    private Phase phase = Phase.STARTING;
    private int bots;
    private long phaseAtMs, lastSampleMs;
    private boolean started, stopRequested, stopNow;
    private String outcome = "";

    public MachineBenchmark(Config config, Probe probe, Load load, long nowMs) {
        this.config = config;
        this.probe = probe;
        this.load = load;
        this.bots = config.from();
        this.phaseAtMs = nowMs;
    }

    static int even(int n) {
        return n + (n % 2);
    }

    public synchronized Phase phase() {
        return phase;
    }

    public synchronized boolean done() {
        return phase == Phase.DONE;
    }

    public synchronized List<Result> results() {
        return List.copyOf(results);
    }

    /** Ends the benchmark after the current step is torn down; what was measured so far still gives an answer. */
    public synchronized void stop() {
        stopRequested = true;
        stopNow = true;
    }

    public synchronized void step(long nowMs) {
        switch (phase) {
            case STARTING -> {
                if (stopNow) {
                    load.stop();
                    enter(Phase.STOPPING, nowMs);
                    return;
                }
                if (!started) {
                    load.start(bots, bots / 2);
                    started = true;
                    phaseAtMs = nowMs;
                }
                load.tick();
                // the step's load is up when its bots are in and (nearly) every fight is running
                boolean up = load.ready() >= bots && load.fighting() >= Math.max(1, (int) Math.floor(0.9 * (bots / 2)));
                if (up) {
                    enter(Phase.WARMUP, nowMs);
                } else if (nowMs - phaseAtMs > config.scaleTimeoutMs()) {
                    results.add(new Result(bots, bots / 2, load.fighting(), Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                            Double.NaN, Double.NaN, 0, 0, false,
                            List.of("load never came up: " + load.ready() + " of " + bots + " bots ready, "
                                    + load.fighting() + " of " + bots / 2 + " fights running after "
                                    + config.scaleTimeoutMs() / 1000 + " s")));
                    load.stop();
                    enter(Phase.STOPPING, nowMs);
                }
            }
            case WARMUP -> {
                if (stopNow) {
                    load.stop();
                    enter(Phase.STOPPING, nowMs);
                } else if (nowMs - phaseAtMs >= config.warmupMs()) {
                    window.clear();
                    window.add(probe.sample());
                    lastSampleMs = nowMs;
                    enter(Phase.SAMPLING, nowMs);
                }
            }
            case SAMPLING -> {
                if (stopNow) {
                    load.stop();
                    enter(Phase.STOPPING, nowMs);
                    return;
                }
                if (nowMs - lastSampleMs >= config.sampleEveryMs()) {
                    window.add(probe.sample());
                    lastSampleMs = nowMs;
                }
                if (nowMs - phaseAtMs >= config.sampleMs() && window.size() >= 2) {
                    results.add(judge(bots, window, config.limits()));
                    load.stop();
                    enter(Phase.STOPPING, nowMs);
                }
            }
            case STOPPING -> {
                if (!load.idle()) return;
                Integer next = stopRequested ? null : next();
                if (next == null) {
                    outcome = summary();
                    enter(Phase.DONE, nowMs);
                } else {
                    bots = next;
                    started = false;
                    enter(Phase.STARTING, nowMs);
                }
            }
            case DONE -> {
            }
        }
    }

    private void enter(Phase p, long nowMs) {
        phase = p;
        phaseAtMs = nowMs;
    }

    /** The next bot count to try, or null when the answer is known. */
    Integer next() {
        Result last = results.get(results.size() - 1);
        Integer pass = best(), fail = null;
        for (Result r : results) if (!r.pass() && (fail == null || r.bots() < fail)) fail = r.bots();
        if (last.pass() && fail == null) {
            int n = last.bots() + config.stepBy();
            if (last.bots() >= config.to()) return null;
            return Math.min(even(n), config.to());
        }
        // the first fail ends the climb; refine halves the gap between the best pass and the lowest fail
        if (!config.refine() || fail == null) return null;
        int lo = pass == null ? 0 : pass;
        if (fail - lo <= 4) return null;
        int mid = even((lo + fail) / 2);
        if (mid <= lo) mid = lo + 2;
        if (mid >= fail) return null;
        for (Result r : results) if (r.bots() == mid) return null;
        if (mid < 2) return null;
        return mid;
    }

    /** The largest passing step's bots, or null. */
    synchronized Integer best() {
        Integer b = null;
        for (Result r : results) if (r.pass() && (b == null || r.bots() > b)) b = r.bots();
        return b;
    }

    static Result judge(int bots, List<Sample> w, Limits lim) {
        Sample first = w.get(0), last = w.get(w.size() - 1);
        double cpu = mean(w, s -> s.cpu()), avg = mean(w, s -> s.serverAvgMs()), p95 = mean(w, s -> s.serverP95Ms());
        double fights = mean(w, s -> s.fighting());
        long dt = last.ticks() - first.ticks();
        double late = dt > 0 ? (double) (last.overruns() - first.overruns()) / dt : Double.NaN;
        double work = dt > 0 ? (last.tickWorkTotalMs() - first.tickWorkTotalMs()) / dt : Double.NaN;
        long floor = Long.MAX_VALUE, max = 0;
        for (Sample s : w) {
            floor = Math.min(floor, s.heapUsed());
            max = Math.max(max, s.heapMax());
        }
        double heap = max > 0 ? (double) floor / max : Double.NaN;
        List<String> why = new ArrayList<>();
        over(why, "host CPU", cpu, lim.cpu(), true);
        over(why, "server tick P95", p95, lim.serverP95Ms(), false);
        over(why, "fleet late ticks", late, lim.lateTicks(), true);
        over(why, "fleet heap after GC", heap, lim.heap(), true);
        // a step whose fights fell away (bots dropped, the arena stalled) did not carry its load
        if (fights < 0.8 * (bots / 2)) {
            why.add(String.format(Locale.ROOT, "only %.1f of %d fights running on average", fights, bots / 2));
        }
        return new Result(bots, bots / 2, fights, cpu, avg, p95, late, work, heap, floor == Long.MAX_VALUE ? 0 : floor, max,
                why.isEmpty(), List.copyOf(why));
    }

    private static void over(List<String> why, String what, double v, double limit, boolean share) {
        if (Double.isNaN(v) || Double.isNaN(limit) || v <= limit) return;
        why.add(share ? String.format(Locale.ROOT, "%s %.0f%% over %.0f%%", what, 100 * v, 100 * limit)
                : String.format(Locale.ROOT, "%s %.1f ms over %.1f ms", what, v, limit));
    }

    private static double mean(List<Sample> w, java.util.function.ToDoubleFunction<Sample> f) {
        double sum = 0;
        int n = 0;
        for (Sample s : w) {
            double v = f.applyAsDouble(s);
            if (Double.isNaN(v) || v < 0) continue;
            sum += v;
            n++;
        }
        return n == 0 ? Double.NaN : sum / n;
    }

    /** The answer in words. */
    synchronized String summary() {
        Integer b = best();
        if (results.isEmpty()) return "stopped before any step finished";
        if (b == null) {
            Result r = results.get(0);
            for (Result x : results) if (x.bots() < r.bots()) r = x;
            return "even " + r.bots() + " bots failed: " + String.join("; ", r.reasons());
        }
        Result at = null;
        for (Result r : results) if (r.pass() && r.bots() == b) at = r;
        String s = "recommended: " + b + " bots, " + b / 2 + " fights at once";
        Result fail = null;
        for (Result r : results) if (!r.pass() && (fail == null || r.bots() < fail.bots())) fail = r;
        if (fail != null) s += "; " + fail.bots() + " bots failed: " + String.join("; ", fail.reasons());
        else if (b >= config.to()) s += " (the top of the ladder: the machine may take more)";
        if (at != null && at.heapFloorBytes() > 0) {
            s += String.format(Locale.ROOT, "; fleet heap live set %.1f GB", at.heapFloorBytes() / 1e9);
        }
        return s;
    }

    /** A fleet heap (-Xmx) for {@code bots}: the measured live set per bot, times the bots, with half again for GC. */
    synchronized long suggestedHeapBytes(int forBots) {
        Integer b = best();
        if (b == null) return 0;
        for (Result r : results) {
            if (r.pass() && r.bots() == b && r.heapFloorBytes() > 0) {
                double perBot = (double) r.heapFloorBytes() / r.bots();
                long bytes = (long) Math.ceil(perBot * forBots * 1.5);
                long gb = 1L << 30;
                return Math.max(gb, ((bytes + gb - 1) / gb) * gb);
            }
        }
        return 0;
    }

    public synchronized JsonObject statusJson() {
        JsonObject o = new JsonObject();
        o.addProperty("phase", phase.name().toLowerCase(Locale.ROOT));
        o.addProperty("running", phase != Phase.DONE);
        o.addProperty("bots", bots);
        o.addProperty("from", config.from());
        o.addProperty("to", config.to());
        o.addProperty("stepBy", config.stepBy());
        o.addProperty("warmupMs", config.warmupMs());
        o.addProperty("sampleMs", config.sampleMs());
        JsonObject lim = new JsonObject();
        lim.addProperty("cpu", config.limits().cpu());
        lim.addProperty("serverP95Ms", config.limits().serverP95Ms());
        lim.addProperty("lateTicks", config.limits().lateTicks());
        lim.addProperty("heap", config.limits().heap());
        o.add("limits", lim);
        o.addProperty("ready", load.ready());
        o.addProperty("fighting", load.fighting());
        JsonArray steps = new JsonArray();
        for (Result r : results) {
            JsonObject s = new JsonObject();
            s.addProperty("bots", r.bots());
            s.addProperty("fights", r.fights());
            num(s, "fightsSeen", r.fightsSeen());
            num(s, "cpu", r.cpu());
            num(s, "serverAvgMs", r.serverAvgMs());
            num(s, "serverP95Ms", r.serverP95Ms());
            num(s, "lateTicks", r.lateTicks());
            num(s, "tickWorkMs", r.tickWorkMs());
            num(s, "heap", r.heap());
            s.addProperty("heapFloorBytes", r.heapFloorBytes());
            s.addProperty("pass", r.pass());
            JsonArray why = new JsonArray();
            for (String w : r.reasons()) why.add(w);
            s.add("reasons", why);
            steps.add(s);
        }
        o.add("steps", steps);
        Integer b = best();
        if (b != null) {
            o.addProperty("recommendedBots", b);
            o.addProperty("recommendedFights", b / 2);
            long heap = suggestedHeapBytes(b);
            if (heap > 0) o.addProperty("suggestedXmxGb", heap >> 30);
        }
        if (phase == Phase.DONE) o.addProperty("summary", outcome);
        return o;
    }

    private static void num(JsonObject o, String k, double v) {
        if (!Double.isNaN(v)) o.addProperty(k, Math.round(v * 1000) / 1000.0);
    }
}

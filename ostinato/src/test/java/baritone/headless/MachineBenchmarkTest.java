package baritone.headless;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The machine benchmark's ladder, verdicts and answer, on a fake machine whose load is a function of the bot count. */
public class MachineBenchmarkTest {

    /** A fleet that comes up at once; the machine's readings are a function of the bots running. */
    static final class FakeMachine implements MachineBenchmark.Load, MachineBenchmark.Probe {
        int bots, fights, starts;
        boolean running, neverComesUp;
        long ticks, overruns;
        double work;
        final List<Integer> tried = new ArrayList<>();
        java.util.function.IntToDoubleFunction cpu = b -> b / 100.0;
        java.util.function.IntToDoubleFunction p95 = b -> 10.0;
        java.util.function.IntToDoubleFunction lateShare = b -> 0.0;
        long heapPerBot = 20L << 20, heapMax = 4L << 30;

        @Override
        public void start(int bots, int fights) {
            this.bots = bots;
            this.fights = fights;
            this.running = true;
            starts++;
            tried.add(bots);
        }

        @Override
        public void stop() {
            running = false;
        }

        @Override
        public boolean idle() {
            return !running;
        }

        @Override
        public int ready() {
            return neverComesUp ? bots / 2 : bots;
        }

        @Override
        public int fighting() {
            return running && !neverComesUp ? fights : 0;
        }

        @Override
        public MachineBenchmark.Sample sample() {
            // 100 loop ticks between readings, a share of them late; heap: a live set per bot plus some garbage
            ticks += 100;
            overruns += Math.round(100 * lateShare.applyAsDouble(bots));
            work += 100 * 12.5;
            long garbage = (ticks / 100 % 3) * (64L << 20);
            return new MachineBenchmark.Sample(cpu.applyAsDouble(bots), 8.0, p95.applyAsDouble(bots), ticks, overruns, work,
                    bots * heapPerBot + garbage, heapMax, ready(), fighting());
        }
    }

    private static MachineBenchmark.Config config(int from, int to, int by, boolean refine) {
        return new MachineBenchmark.Config(from, to, by, 10_000, 30_000, 60_000, 5_000, refine, MachineBenchmark.Limits.DEFAULT);
    }

    /** Steps the benchmark a second at a time until it is done (or a bound, so a bug cannot hang the test). */
    private static long run(MachineBenchmark b) {
        long t = 0;
        while (!b.done() && t < 10_000_000) {
            t += 1000;
            b.step(t);
        }
        assertTrue("the benchmark finishes", b.done());
        return t;
    }

    @Test
    public void parsesTheServersTickQuery() {
        // as Paper 26.3 answers over RCON (two lines run together, as RCON joins them)
        double[] v = BenchmarkRunner.parseTickQuery("The game is running normallyTarget tick rate: 20.0 per second.\n"
                + "Average time per tick: 20.6ms (Target: 50.0ms)Percentiles: P50: 18.7ms P95: 29.7ms P99: 45.9ms. Sample: 100");
        assertEquals(20.6, v[0], 1e-9);
        assertEquals(29.7, v[1], 1e-9);
        double[] none = BenchmarkRunner.parseTickQuery("RCON ERROR Connection refused");
        assertTrue(Double.isNaN(none[0]) && Double.isNaN(none[1]));
    }

    @Test
    public void climbsUntilAStepFailsThenNarrowsTheGap() {
        FakeMachine m = new FakeMachine();
        MachineBenchmark b = new MachineBenchmark(config(10, 100, 10, true), m, m, 0);
        run(b);
        // CPU is bots/100 against 85%: 10..80 pass, 90 fails; then 86 fails, 84 passes, and a gap of 2 is close enough
        assertEquals(List.of(10, 20, 30, 40, 50, 60, 70, 80, 90, 86, 84), m.tried);
        assertEquals(Integer.valueOf(84), b.best());
        JsonObject st = b.statusJson();
        assertEquals(84, st.get("recommendedBots").getAsInt());
        assertEquals(42, st.get("recommendedFights").getAsInt());
        assertTrue(st.get("summary").getAsString(),
                st.get("summary").getAsString().startsWith("recommended: 84 bots, 42 fights at once; 86 bots failed: host CPU 86% over 85%"));
        assertFalse("the last step's fights were ended", m.running);
    }

    @Test
    public void withoutRefineTheFirstFailEndsIt() {
        FakeMachine m = new FakeMachine();
        MachineBenchmark b = new MachineBenchmark(config(10, 100, 20, false), m, m, 0);
        run(b);
        assertEquals(List.of(10, 30, 50, 70, 90), m.tried);
        assertEquals(Integer.valueOf(70), b.best());
    }

    @Test
    public void theTopOfTheLadderPassingSaysTheMachineMayTakeMore() {
        FakeMachine m = new FakeMachine();
        MachineBenchmark b = new MachineBenchmark(config(4, 20, 8, true), m, m, 0);
        run(b);
        assertEquals(List.of(4, 12, 20), m.tried);
        assertTrue(b.statusJson().get("summary").getAsString().contains("the top of the ladder"));
    }

    @Test
    public void eachLimitFailsAStepOnItsOwn() {
        FakeMachine server = new FakeMachine();
        server.cpu = b -> 0.1;
        server.p95 = b -> b >= 30 ? 45.0 : 20.0;
        MachineBenchmark b1 = new MachineBenchmark(config(10, 50, 10, false), server, server, 0);
        run(b1);
        assertEquals(Integer.valueOf(20), b1.best());
        assertTrue(b1.results().get(2).reasons().get(0).startsWith("server tick P95 45.0 ms over 40.0 ms"));

        FakeMachine late = new FakeMachine();
        late.cpu = b -> 0.1;
        late.lateShare = b -> b >= 40 ? 0.08 : 0.01;
        MachineBenchmark b2 = new MachineBenchmark(config(10, 50, 10, false), late, late, 0);
        run(b2);
        assertEquals(Integer.valueOf(30), b2.best());
        assertEquals("fleet late ticks 8% over 5%", b2.results().get(3).reasons().get(0));

        FakeMachine heap = new FakeMachine();
        heap.cpu = b -> 0.1;
        heap.heapMax = 1L << 30;
        heap.heapPerBot = 20L << 20; // 50 bots: about 1 GB of a 1 GB heap
        MachineBenchmark b3 = new MachineBenchmark(config(10, 50, 10, false), heap, heap, 0);
        run(b3);
        assertEquals(Integer.valueOf(40), b3.best());
        assertTrue(b3.results().get(4).reasons().get(0).startsWith("fleet heap after GC"));
    }

    @Test
    public void aStepWhoseFightsNeverStartFailsAndSaysWhy() {
        FakeMachine m = new FakeMachine();
        m.neverComesUp = true;
        MachineBenchmark b = new MachineBenchmark(config(10, 100, 10, true), m, m, 0);
        run(b);
        // with refine, a failing first step is followed by smaller ones, down to a gap of 4 from nothing
        assertEquals(List.of(10, 6, 4), m.tried);
        assertNull(b.best());
        String why = b.results().get(0).reasons().get(0);
        assertTrue(why, why.startsWith("load never came up: 5 of 10 bots ready, 0 of 5 fights running after 60 s"));
        assertTrue(b.statusJson().get("summary").getAsString().startsWith("even 4 bots failed: load never came up: 2 of 4"));
        assertFalse(b.statusJson().has("recommendedBots"));
    }

    @Test
    public void stoppingKeepsTheAnswerSoFar() {
        FakeMachine m = new FakeMachine();
        MachineBenchmark b = new MachineBenchmark(config(10, 100, 10, true), m, m, 0);
        long t = 0;
        while (b.results().size() < 3) b.step(t += 1000);
        b.stop();
        while (!b.done()) b.step(t += 1000);
        assertEquals(Integer.valueOf(30), b.best());
        assertEquals(List.of(10, 20, 30), m.tried);
        assertFalse(m.running);
    }

    @Test
    public void theWindowUsesCounterChangesAndTheHeapFloor() {
        List<MachineBenchmark.Sample> w = List.of(
                new MachineBenchmark.Sample(0.50, 20, 30, 1000, 10, 15_000, 900L << 20, 2L << 30, 40, 20),
                new MachineBenchmark.Sample(0.60, 22, 34, 1100, 13, 16_400, 700L << 20, 2L << 30, 40, 20),
                new MachineBenchmark.Sample(0.70, 24, 38, 1200, 16, 17_800, 800L << 20, 2L << 30, 40, 19));
        MachineBenchmark.Result r = MachineBenchmark.judge(40, w, MachineBenchmark.Limits.DEFAULT);
        assertEquals(0.60, r.cpu(), 1e-9);
        assertEquals(34.0, r.serverP95Ms(), 1e-9);
        assertEquals(6 / 200.0, r.lateTicks(), 1e-9);
        assertEquals(2800 / 200.0, r.tickWorkMs(), 1e-9);
        assertEquals(700L << 20, r.heapFloorBytes());
        assertTrue(String.valueOf(r.reasons()), r.pass());
        // an unreadable measure (no RCON: NaN) is left out, not failed
        List<MachineBenchmark.Sample> noServer = List.of(
                new MachineBenchmark.Sample(0.5, Double.NaN, Double.NaN, 0, 0, 0, 1, 10, 4, 2),
                new MachineBenchmark.Sample(0.5, Double.NaN, Double.NaN, 100, 0, 100, 1, 10, 4, 2));
        assertTrue(MachineBenchmark.judge(4, noServer, MachineBenchmark.Limits.DEFAULT).pass());
    }

    @Test
    public void suggestsAFleetHeapFromTheLiveSetPerBot() {
        FakeMachine m = new FakeMachine();
        m.heapPerBot = 30L << 20;
        MachineBenchmark b = new MachineBenchmark(config(10, 100, 10, false), m, m, 0);
        run(b);
        assertEquals(Integer.valueOf(80), b.best());
        // 80 bots x 30 MB = 2.34 GB live, x1.5 = 3.5 GB, rounded up to 4 GB
        assertEquals(4L << 30, b.suggestedHeapBytes(80));
        assertEquals(4, b.statusJson().get("suggestedXmxGb").getAsInt());
    }

    @Test
    public void theRconPasswordComesFromThePropertyThenTheEnvironment() {
        // a launcher hands the password over in OSTINATO_RCON_PASSWORD, so it is on no command line
        assertEquals("prop", RconAdmin.defaultPassword("prop", "env"));
        assertEquals("env", RconAdmin.defaultPassword(null, "env"));
        assertEquals("env", RconAdmin.defaultPassword("", "env"));
        assertEquals("", RconAdmin.defaultPassword(null, null));
        assertEquals("OSTINATO_RCON_PASSWORD", RconAdmin.PASSWORD_ENV);
    }

    @Test
    public void aStepsPlanSeatsEveryFightOnItsOwnKitCells() {
        JsonObject base = new JsonObject();
        base.addProperty("dir", "headless-bot-logs/pvp/benchmark/bench-x");
        JsonObject plan = BenchmarkRunner.stepPlan(base, "ranked", 6, 50, 25, "bench-x-50");
        assertEquals(6, plan.get("concurrent").getAsInt());
        assertEquals(5, plan.get("maxPads").getAsInt()); // 6 cells x 5 pads >= 25 fights
        assertEquals(50, plan.get("bots").getAsInt());
        assertFalse(plan.get("scale").getAsBoolean());
        assertEquals("bench-x-50", plan.get("runId").getAsString());
        JsonObject stage = plan.getAsJsonArray("stages").get(0).getAsJsonObject();
        assertEquals("fight", stage.get("mode").getAsString());
        assertEquals("1v1", stage.getAsJsonArray("formats").get(0).getAsString());
        // the plan is one the academy takes: a 1v1 fight cell per ranked kit
        assertEquals(6, CombatAcademy.plan(plan).size());
    }
}

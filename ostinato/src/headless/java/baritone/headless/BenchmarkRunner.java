/*
 * Ostinato: runs a MachineBenchmark for the fleet's control port. New file.
 */
package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The fleet side of {@link MachineBenchmark}: each step is a combat academy of 1v1 fight cells (the training kits) on
 * its own pads, the probe reads the host CPU, the server's {@code tick query} over RCON, the fleet's tick loop and its
 * heap. When it is done the fleet goes back to the bot count it had.
 */
final class BenchmarkRunner {

    private static final Pattern AVG = Pattern.compile("Average time per tick:\\s*([0-9.]+)\\s*ms");
    private static final Pattern P95 = Pattern.compile("P95:\\s*([0-9.]+)\\s*ms");

    private final MachineBenchmark bench;
    private final FightLoad load;
    private final RconAdmin rcon;
    private final ScheduledExecutorService exec;
    private final HeadlessFleetController fleet;
    private final int botsBefore;
    private final JsonObject machine;

    private BenchmarkRunner(MachineBenchmark bench, FightLoad load, RconAdmin rcon, HeadlessFleetController fleet,
                            int botsBefore, JsonObject machine) {
        this.bench = bench;
        this.load = load;
        this.rcon = rcon;
        this.fleet = fleet;
        this.botsBefore = botsBefore;
        this.machine = machine;
        this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "headless-benchmark");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleAtFixedRate(this::tick, 0, 1000, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        try {
            bench.step(System.currentTimeMillis());
            if (bench.done()) {
                rcon.close();
                if (botsBefore > 0) fleet.scaleToAsync(botsBefore, 150, null);
                exec.shutdown();
            }
        } catch (RuntimeException e) {
            System.err.println("[benchmark] step failed: " + e);
            e.printStackTrace(System.err);
        }
    }

    boolean alive() {
        return !exec.isShutdown();
    }

    void stop() {
        bench.stop();
    }

    JsonObject statusJson() {
        JsonObject o = bench.statusJson();
        o.add("machine", machine);
        o.addProperty("botsBefore", botsBefore);
        return o;
    }

    /**
     * From {@code POST /benchmark/start}: {"from": 10, "to": 100, "stepBy": 10, "warmupMs": 30000, "sampleMs": 60000,
     * "scaleTimeoutMs": 180000, "refine": true, "kits": "ranked", "limits": {"cpu": 0.85, "serverP95Ms": 40,
     * "lateTicks": 0.05, "heap": 0.8}, "origin": [-3000, -60, -3000], "dir": "headless-bot-logs/pvp/benchmark",
     * "rcon": {...} (default: the fleet's -Dostinato.rcon.*)}. A limit of null is not judged.
     */
    static BenchmarkRunner start(JsonObject req, HeadlessFleetController fleet) {
        if (!fleet.arenaHost().realTime()) {
            throw new IllegalArgumentException("the machine benchmark measures a real-time server's tick budget; "
                    + "this fleet runs the arena in lockstep (--server inprocess), which has none");
        }
        int from = CombatAcademy.num(req, "from", 10), to = Math.min(100, CombatAcademy.num(req, "to", 100));
        JsonObject l = req.has("limits") ? req.getAsJsonObject("limits") : new JsonObject();
        MachineBenchmark.Limits d = MachineBenchmark.Limits.DEFAULT;
        MachineBenchmark.Limits limits = new MachineBenchmark.Limits(lim(l, "cpu", d.cpu()), lim(l, "serverP95Ms", d.serverP95Ms()),
                lim(l, "lateTicks", d.lateTicks()), lim(l, "heap", d.heap()));
        MachineBenchmark.Config config = new MachineBenchmark.Config(from, to, CombatAcademy.num(req, "stepBy", 10),
                CombatAcademy.lng(req, "warmupMs", 30_000), CombatAcademy.lng(req, "sampleMs", 60_000),
                CombatAcademy.lng(req, "scaleTimeoutMs", 180_000), CombatAcademy.lng(req, "sampleEveryMs", 5_000),
                !req.has("refine") || req.get("refine").getAsBoolean(), limits);
        RconAdmin rcon = RconAdmin.fromRequest(req.has("rcon") ? req.getAsJsonObject("rcon") : null);
        String kits = CombatAcademy.str(req, "kits", "ranked");
        int kitCount = KitCatalogue.expand(kits).size();
        if (kitCount == 0) throw new IllegalArgumentException("kits: no kit matches " + kits);
        String runId = "bench-" + CombatAcademy.newRunId().replaceFirst("^academy-", "");
        JsonObject base = new JsonObject();
        base.addProperty("dir", CombatAcademy.str(req, "dir", "headless-bot-logs/pvp/benchmark") + "/" + runId);
        JsonArray origin = new JsonArray();
        if (req.has("origin")) origin = req.getAsJsonArray("origin");
        else for (int v : new int[]{-3000, -60, -3000}) origin.add(v);
        base.add("origin", origin);
        if (req.has("rcon")) base.add("rcon", req.get("rcon"));
        FightLoad load = new FightLoad(fleet, base, kits, kitCount);
        JsonObject machine = new JsonObject();
        machine.addProperty("cores", Runtime.getRuntime().availableProcessors());
        JsonObject sch = fleet.healthJson().getAsJsonObject("scheduler");
        if (sch.has("tickThreads")) machine.addProperty("tickThreads", sch.get("tickThreads").getAsInt());
        machine.addProperty("fleetXmxGb", Math.round(Runtime.getRuntime().maxMemory() / (double) (1L << 30) * 10) / 10.0);
        machine.addProperty("kits", kits);
        machine.addProperty("runId", runId);
        MachineBenchmark bench = new MachineBenchmark(config, () -> sample(fleet, rcon, load), load, System.currentTimeMillis());
        return new BenchmarkRunner(bench, load, rcon, fleet, fleet.botCount(), machine);
    }

    private static double lim(JsonObject l, String k, double d) {
        if (!l.has(k)) return d;
        JsonElement e = l.get(k);
        return e.isJsonNull() ? Double.NaN : e.getAsDouble();
    }

    static MachineBenchmark.Sample sample(HeadlessFleetController fleet, RconAdmin rcon, FightLoad load) {
        double cpu = Double.NaN;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            double c = os.getCpuLoad();
            if (c >= 0) cpu = c;
        }
        double[] server = parseTickQuery(rcon.run(List.of("tick query")).get(0));
        JsonObject sch = fleet.healthJson().getAsJsonObject("scheduler");
        Runtime rt = Runtime.getRuntime();
        return new MachineBenchmark.Sample(cpu, server[0], server[1], sch.get("ticks").getAsLong(), sch.get("overruns").getAsLong(),
                sch.get("tickWorkTotalMs").getAsDouble(), rt.totalMemory() - rt.freeMemory(), rt.maxMemory(), load.ready(), load.fighting());
    }

    /** The average and the P95 tick time (ms) from a {@code tick query} reply; NaN for what it does not say. */
    static double[] parseTickQuery(String reply) {
        double[] out = {Double.NaN, Double.NaN};
        if (reply == null) return out;
        Matcher a = AVG.matcher(reply), p = P95.matcher(reply);
        if (a.find()) out[0] = Double.parseDouble(a.group(1));
        if (p.find()) out[1] = Double.parseDouble(p.group(1));
        return out;
    }

    /** The plan of one step: 1v1 fight cells, one per kit, side by side, with enough pads for every fight. */
    static JsonObject stepPlan(JsonObject base, String kits, int kitCount, int bots, int fights, String runId) {
        JsonObject plan = base.deepCopy();
        plan.addProperty("dir", base.get("dir").getAsString());
        plan.addProperty("runId", runId);
        plan.addProperty("concurrent", kitCount);
        plan.addProperty("maxPads", Math.max(1, (fights + kitCount - 1) / kitCount));
        plan.addProperty("bots", bots);
        plan.addProperty("scale", false);
        JsonObject stage = new JsonObject();
        stage.addProperty("mode", "fight");
        JsonArray formats = new JsonArray();
        formats.add("1v1");
        stage.add("formats", formats);
        stage.addProperty("kits", kits);
        stage.addProperty("matches", 100_000);
        stage.addProperty("timeoutMs", 600_000);
        JsonArray stages = new JsonArray();
        stages.add(stage);
        plan.add("stages", stages);
        return plan;
    }

    /** Each step's load: the fleet scaled to the step, then an academy of fight cells. */
    static final class FightLoad implements MachineBenchmark.Load {
        private final HeadlessFleetController fleet;
        private final JsonObject base;
        private final String kits;
        private final int kitCount;
        private volatile AcademyRunner academy;
        private volatile int want, fights;
        private volatile boolean stopped = true;

        FightLoad(HeadlessFleetController fleet, JsonObject base, String kits, int kitCount) {
            this.fleet = fleet;
            this.base = base;
            this.kits = kits;
            this.kitCount = kitCount;
        }

        @Override
        public void start(int bots, int fights) {
            this.want = bots;
            this.fights = fights;
            this.stopped = false;
            fleet.scaleToAsync(bots, 200, null);
        }

        @Override
        public void stop() {
            stopped = true;
            AcademyRunner a = academy;
            if (a != null) a.stop(true);
        }

        @Override
        public boolean idle() {
            AcademyRunner a = academy;
            if (a == null || !a.alive()) {
                academy = null;
                return true;
            }
            return false;
        }

        /** The fights start once the step's bots are in: an academy started early would seat fewer. */
        @Override
        public void tick() {
            if (!stopped && academy == null && fleet.botCount() == want && ready() >= want) {
                academy = AcademyRunner.start(stepPlan(base, kits, kitCount, want, fights,
                        base.get("dir").getAsString().replaceAll(".*/", "") + "-" + want), fleet);
            }
        }

        @Override
        public int ready() {
            int n = 0;
            for (HeadlessFleetController.ManagedBot b : fleet.listBots()) if (ArenaSeat.of(fleet, b).ready()) n++;
            return n;
        }

        @Override
        public int fighting() {
            AcademyRunner a = academy;
            if (a == null) return 0;
            int n = 0;
            for (JsonElement e : a.statusJson().getAsJsonArray("active")) {
                JsonObject c = e.getAsJsonObject();
                if (c.has("active")) n += c.get("active").getAsInt();
            }
            return n;
        }
    }
}

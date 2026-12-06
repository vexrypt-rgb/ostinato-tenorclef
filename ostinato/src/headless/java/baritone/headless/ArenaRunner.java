/*
 * Ostinato: runs a HeadlessArena on its own thread for the fleet's control port. New file.
 */
package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One arena per fleet at a time: steps it every {@link #STEP_MS} ms, closes its admin when it has stopped and emptied. */
final class ArenaRunner {

    static final long STEP_MS = 250;

    private final HeadlessArena arena;
    private final ArenaAdmin admin;
    private final ScheduledExecutorService exec;
    private final baritone.process.FleetSpsa tuning;
    private long lastSave = System.currentTimeMillis();

    private ArenaRunner(HeadlessArena arena, ArenaAdmin admin, baritone.process.FleetSpsa tuning) {
        this.arena = arena;
        this.admin = admin;
        this.tuning = tuning;
        this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "headless-arena");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleAtFixedRate(this::tick, 0, STEP_MS, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        try {
            long now = System.currentTimeMillis();
            arena.step(now);
            if (tuning != null && now - lastSave > 60_000) {
                lastSave = now;
                tuning.save(); // what the fleet has learned, every minute as well as at each verdict
            }
            if (!running() && arena.idle()) {
                if (tuning != null) tuning.save();
                List<String> release = arena.releaseCommands();
                if (!release.isEmpty()) admin.run(release);
                admin.close();
                exec.shutdown();
            }
        } catch (RuntimeException e) {
            System.err.println("[HeadlessArena] step failed: " + e);
            e.printStackTrace(System.err);
        }
    }

    boolean running() {
        return arena.statusJson().get("running").getAsBoolean();
    }

    boolean alive() {
        return !exec.isShutdown();
    }

    void stop(boolean abort) {
        arena.stop(abort, System.currentTimeMillis());
    }

    JsonObject statusJson() {
        JsonObject o = arena.statusJson();
        o.addProperty("thread", alive() ? "running" : "stopped");
        return o;
    }

    /**
     * From {@code POST /arena/start}: {"format":"1v1|2v2|2v2v2|KxS|ffaN|uneven:1v2", "pads":N, "origin":[x,y,z], "padSpacing":128,
     * "radius":3, "settleMs":1500, "timeoutMs":120000, "maxMatches":0, "wallRadius":16 (0: no walls), "results":"path.jsonl", "kit":[...] or "kit":"sword.netherite@diamond" (KitCatalogue), "matchup":["sword","axe"],
     * "bots":[names...], "rcon":{"host":"127.0.0.1","port":25575,"password":"..."}}.
     */
    static ArenaRunner start(JsonObject req, HeadlessFleetController fleet) {
        HeadlessArena.Format format = HeadlessArena.Format.parse(str(req, "format", "1v1"));
        int pads = num(req, "pads", 1);
        int[] origin = {1000, -60, 1000};
        if (req.has("origin")) {
            JsonArray o = req.getAsJsonArray("origin");
            for (int i = 0; i < 3; i++) origin[i] = o.get(i).getAsInt();
        }
        List<String> kit = HeadlessArena.Config.defaultKit();
        List<HeadlessArena.SideKit> sideKits = new ArrayList<>();
        if (req.has("kit") && req.get("kit").isJsonPrimitive()) {
            // Ostinato: a kit by name from the catalogue ("sword.netherite@diamond", "mace", "uhc"), checked every match
            KitCatalogue.Kit k = KitCatalogue.kit(req.get("kit").getAsString());
            kit = k.commands();
            sideKits.add(k.sideKit());
        } else if (req.has("kit")) {
            kit = new ArrayList<>();
            for (JsonElement e : req.getAsJsonArray("kit")) kit.add(e.getAsString());
        }
        // Ostinato: "matchup": ["sword", "axe"]: one catalogue kit per side, rotating a side each match
        if (req.has("matchup")) {
            sideKits.clear();
            for (JsonElement e : req.getAsJsonArray("matchup")) sideKits.add(KitCatalogue.kit(e.getAsString()).sideKit());
        }
        Path results = Path.of(str(req, "results", "headless-bot-logs/pvp/arena/results.jsonl"));
        HeadlessArena.Config config = new HeadlessArena.Config(format, pads, origin[0], origin[1], origin[2],
                num(req, "padSpacing", 128), req.has("radius") ? req.get("radius").getAsDouble() : 3.0,
                num(req, "settleMs", 1500), num(req, "timeoutMs", 120_000), kit, results, num(req, "maxMatches", 0),
                num(req, "wallRadius", 16), sideKits);
        JsonObject rcon = req.has("rcon") ? req.getAsJsonObject("rcon") : new JsonObject();
        ArenaAdmin admin = new RconAdmin(str(rcon, "host", "127.0.0.1"), num(rcon, "port", 25575), str(rcon, "password", ""));
        Set<String> only = new HashSet<>();
        if (req.has("bots")) for (JsonElement e : req.getAsJsonArray("bots")) only.add(e.getAsString());
        HeadlessArena arena = new HeadlessArena(config, admin, () -> {
            List<ArenaSeat> out = new ArrayList<>();
            for (HeadlessFleetController.ManagedBot b : fleet.listBots()) {
                if (only.isEmpty() || only.contains(b.id()) || only.contains(b.bot().username())) out.add(ArenaSeat.of(fleet, b));
            }
            return out;
        });
        // Ostinato: the arena's world rules, once: no drops on death (the kit is re-given every match; dropped kits piled up
        // to 646 items in 3 minutes on 5 pads and the server's tick time doubled). "worldRules": [] keeps the world as it is.
        List<String> rules = new ArrayList<>(List.of("gamerule keep_inventory true", "kill @e[type=item]"));
        if (req.has("worldRules")) {
            rules.clear();
            for (JsonElement e : req.getAsJsonArray("worldRules")) rules.add(e.getAsString());
        }
        if (!rules.isEmpty()) admin.run(rules);
        // Ostinato: "dataset": true writes every fight of these bots as a training record (pvpDataset)
        if (req.has("dataset") && req.get("dataset").getAsBoolean()) {
            for (HeadlessFleetController.ManagedBot b : fleet.listBots()) {
                if (only.isEmpty() || only.contains(b.id()) || only.contains(b.bot().username())) b.context().settings().pvpDataset.value = true;
            }
        }
        // Ostinato: "model": "path/gate.bin" evaluates a combat model, one side of every duel with it, one without
        if (req.has("model")) {
            try {
                baritone.process.CombatGateModel gate = baritone.process.CombatGateModel.load(Path.of(req.get("model").getAsString()));
                if (req.has("modelThreshold")) gate = gate.withThreshold(req.get("modelThreshold").getAsFloat());
                arena.setEvalModel(gate);
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("model: " + e.getMessage());
            }
        }
        // Ostinato: "tune": {"dir": "...", "seed": 1, "maxOpen": 16, "deltaH2H": 0.16}: the fleet's shared spsa learner
        // (FleetSpsa); every bot in the arena tunes with it, duels are head-to-head pairs, autotune.txt and
        // autotune-history.jsonl go to dir.
        if (req.has("tune")) {
            JsonObject t = req.getAsJsonObject("tune");
            baritone.process.FleetSpsa fs = new baritone.process.FleetSpsa(Path.of(str(t, "dir", "headless-bot-logs/pvp/phase3/tune")),
                    t.has("seed") ? t.get("seed").getAsLong() : System.nanoTime(), num(t, "maxOpen", 16),
                    t.has("deltaH2H") ? t.get("deltaH2H").getAsDouble() : 0.16, line -> System.out.println("[FleetSpsa] " + line));
            // "load": an autotune.txt to start from (a validation run puts an earlier run's trusted setting to fresh fights);
            // "validate": true fights trusted against the baselines instead of tuning (FleetSpsa.validate)
            if (t.has("load")) {
                try {
                    System.out.println("[FleetSpsa] loaded " + fs.load(java.nio.file.Files.readAllLines(Path.of(t.get("load").getAsString()))) + " contexts");
                } catch (java.io.IOException e) {
                    throw new IllegalArgumentException("tune.load: " + e.getMessage());
                }
            }
            if (t.has("validate") && t.get("validate").getAsBoolean()) fs.validate(true);
            for (HeadlessFleetController.ManagedBot b : fleet.listBots()) {
                if (only.isEmpty() || only.contains(b.id()) || only.contains(b.bot().username())) b.bot().setFleetTuning(fs);
            }
            arena.setTuning(fs);
            return new ArenaRunner(arena, admin, fs);
        }
        return new ArenaRunner(arena, admin, null);
    }

    private static String str(JsonObject o, String k, String d) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : d;
    }

    private static int num(JsonObject o, String k, int d) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : d;
    }
}

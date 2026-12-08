/*
 * Ostinato: runs a CombatAcademy on its own thread for the fleet's control port. New file.
 */
package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One academy per fleet at a time: steps it every {@link ArenaRunner#STEP_MS} ms, closes its admin when it is done. */
final class AcademyRunner {

    private final CombatAcademy academy;
    private final ArenaAdmin admin;
    private final ScheduledExecutorService exec;

    private AcademyRunner(CombatAcademy academy, ArenaAdmin admin) {
        this.academy = academy;
        this.admin = admin;
        this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "headless-academy");
            t.setDaemon(true);
            return t;
        });
        exec.scheduleAtFixedRate(this::tick, 0, ArenaRunner.STEP_MS, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        try {
            academy.step(System.currentTimeMillis());
            if (academy.done()) {
                admin.close();
                exec.shutdown();
            }
        } catch (RuntimeException e) {
            System.err.println("[CombatAcademy] step failed: " + e);
            e.printStackTrace(System.err);
        }
    }

    boolean alive() {
        return !exec.isShutdown();
    }

    void stop(boolean abort) {
        academy.stop(abort, System.currentTimeMillis());
    }

    JsonObject statusJson() {
        JsonObject o = academy.statusJson();
        o.addProperty("thread", alive() ? "running" : "stopped");
        return o;
    }

    /**
     * From {@code POST /academy/start}: the plan ({@link CombatAcademy#plan}) and {"dir": "headless-bot-logs/pvp/academy",
     * "runId": "...", "origin": [x,y,z], "padSpacing": 128, "wallRadius": 16, "radius": 3, "settleMs": 1500,
     * "maxPads": 16, "concurrent": 8 (cells at once, each on its own row of pads; 1: one at a time),
     * "bots": 0, "scale": true, "scalePrefix": "Academy", "padReset": "grass_block" (null: none),
     * "datasetRoot": "...", "python": "python3", "trainScript": "tools/train/train_gate.py",
     * "rcon": {"host","port","password"} (default: -Dostinato.rcon.host, .port, .password), "worldRules": [...],
     * "fill": {"mode": "dataset", "kits": "sword,axe", "timeoutMs": 120000, "matchesPerPad": 2} (see CombatAcademy.Fill)}.
     */
    /**
     * Cells at once when the plan does not say: enough rows of pads that a fleet's bots are rarely idle. A launcher sets
     * its own with {@code -Dostinato.academy.concurrent} (the training shortcut's "fights at once").
     */
    static final int DEFAULT_CONCURRENT = 8;

    static int defaultConcurrent() {
        return Math.max(1, Integer.getInteger("ostinato.academy.concurrent", DEFAULT_CONCURRENT));
    }

    static AcademyRunner start(JsonObject req, HeadlessFleetController fleet) {
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(req);
        String difficulty = difficulty(req); // a bad difficulty is refused before anything runs
        if (req.has("fill") && !req.get("fill").isJsonNull()) CombatAcademy.fill(req.getAsJsonObject("fill")); // a bad fill is refused up front
        String runId = CombatAcademy.str(req, "runId", CombatAcademy.newRunId()).replaceAll("[^A-Za-z0-9_.-]", "_");
        Path runDir = Path.of(CombatAcademy.str(req, "dir", "headless-bot-logs/pvp/academy")).resolve(runId);
        int[] origin = {1000, -60, 1000};
        if (req.has("origin")) {
            JsonArray o = req.getAsJsonArray("origin");
            for (int i = 0; i < 3; i++) origin[i] = o.get(i).getAsInt();
        }
        String logdir = System.getProperty("ostinato.pvp.logdir");
        String root = CombatAcademy.str(req, "datasetRoot", logdir);
        CombatAcademy.Settings settings = new CombatAcademy.Settings(runDir, runId, origin[0], origin[1], origin[2],
                CombatAcademy.num(req, "padSpacing", 128), CombatAcademy.num(req, "wallRadius", 16),
                req.has("radius") ? req.get("radius").getAsDouble() : 3.0, CombatAcademy.lng(req, "settleMs", 1500),
                CombatAcademy.num(req, "maxPads", 16), CombatAcademy.num(req, "bots", 0),
                !req.has("scale") || req.get("scale").getAsBoolean(),
                req.has("padReset") && req.get("padReset").isJsonNull() ? null : CombatAcademy.str(req, "padReset", "grass_block"),
                root == null ? null : Path.of(root), CombatAcademy.num(req, "concurrent", defaultConcurrent()));
        JsonObject rcon = req.has("rcon") ? req.getAsJsonObject("rcon") : new JsonObject();
        // the fleet's own RCON defaults (-Dostinato.rcon.host/port/password at launch), so the Command Center's Start needs no secret
        ArenaAdmin admin = RconAdmin.fromRequest(rcon);
        List<String> rules = new ArrayList<>(List.of("gamerule keep_inventory true", "kill @e[type=item]"));
        if (req.has("worldRules")) {
            rules.clear();
            for (JsonElement e : req.getAsJsonArray("worldRules")) rules.add(e.getAsString());
        }
        if (!rules.isEmpty()) admin.run(rules);
        if (difficulty != null) {
            // server-wide: every arena of this run fights on it
            List<String> reply = admin.run(List.of("difficulty " + difficulty));
            if (!reply.isEmpty() && HeadlessArena.adminError(reply.get(0))) {
                throw new IllegalStateException("difficulty " + difficulty + ": " + reply.get(0));
            }
        }
        try {
            Files.createDirectories(runDir);
            Files.writeString(runDir.resolve("plan.json"), req.toString() + "\n", StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("dir: " + e.getMessage());
        }
        String python = CombatAcademy.str(req, "python", "python3");
        String script = CombatAcademy.str(req, "trainScript", "tools/train/train_gate.py");
        CombatAcademy.Trainer trainer = (tag, out, args, log) -> {
            List<String> cmd = new ArrayList<>(List.of(python, script, "--data", settings.datasetRoot().toString(), "--out",
                    out.toString(), "--tag", tag));
            cmd.addAll(args);
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            int code = p.waitFor();
            if (code != 0 || !Files.isRegularFile(out)) throw new IllegalStateException("trainer exit " + code + " (see " + log + ")");
            return out;
        };
        CombatAcademy academy = new CombatAcademy(settings, cells, admin,
                CombatAcademy.Fleet.of(fleet, CombatAcademy.str(req, "scalePrefix", "Academy")), trainer, path -> {
                    try {
                        return baritone.process.CombatGateModel.load(path);
                    } catch (java.io.IOException e) {
                        throw new IllegalArgumentException(e.getMessage());
                    }
                }, System.currentTimeMillis());
        academy.setKitContexts(req.has("kitContexts") && req.get("kitContexts").getAsBoolean());
        if (req.has("difficultyContexts") && req.get("difficultyContexts").getAsBoolean()) academy.setDifficultyTag(difficulty);
        if (req.has("sideTraits") && req.get("sideTraits").isJsonArray()) {
            List<java.util.Set<String>> traits = new ArrayList<>();
            for (var side : req.getAsJsonArray("sideTraits")) {
                java.util.Set<String> one = new java.util.TreeSet<>();
                for (var t : side.getAsJsonArray()) one.add(t.getAsString());
                traits.add(one);
            }
            academy.setSideTraits(traits);
        }
        if (req.has("mobs") && req.get("mobs").isJsonArray()) {
            List<String> mobs = new ArrayList<>();
            for (var m : req.getAsJsonArray("mobs")) mobs.add(m.getAsString());
            academy.setMobs(mobs);
        }
        if (req.has("fill") && !req.get("fill").isJsonNull()) academy.setFill(CombatAcademy.fill(req.getAsJsonObject("fill")));
        return new AcademyRunner(academy, admin);
    }

    /**
     * Ostinato: the plan's {@code "difficulty"} (easy, normal or hard; set on the server when the run starts), or null to
     * leave the server as it is. Peaceful is refused: players there regenerate without food and the fights would teach
     * nothing. {@code "difficultyContexts": true} needs one, since it tunes explosive kits under it.
     */
    static String difficulty(JsonObject req) {
        String d = req.has("difficulty") && !req.get("difficulty").isJsonNull() ? req.get("difficulty").getAsString().trim().toLowerCase(java.util.Locale.ROOT) : null;
        if (d != null && !List.of("easy", "normal", "hard").contains(d)) {
            throw new IllegalArgumentException("difficulty must be easy, normal or hard, not " + req.get("difficulty"));
        }
        if (d == null && req.has("difficultyContexts") && req.get("difficultyContexts").getAsBoolean()) {
            throw new IllegalArgumentException("difficultyContexts needs a difficulty");
        }
        return d;
    }
}

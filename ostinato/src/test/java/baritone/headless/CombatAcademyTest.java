package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: the combat academy over fake fighters. The fake admin plays the server: {@code clear} empties a fighter's
 * inventory and {@code item replace} fills a slot, so the arena's kit check sees what a real client would; a referee
 * decides every fight that has started.
 */
public class CombatAcademyTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    static final class Seat implements ArenaSeat {
        final String name;
        boolean ready = true;
        int deaths;
        final Map<String, String> slots = new HashMap<>();
        final List<String> lines = new CopyOnWriteArrayList<>();
        final List<String> tags = new ArrayList<>();
        Object model, learner;

        Seat(String name) {
            this.name = name;
        }

        public String name() { return name; }
        public boolean ready() { return ready; }
        public int deaths() { return deaths; }
        public void command(String line) { lines.add(line); }
        public void model(Object m) { model = m; }
        public void dataset(String tag) { tags.add(String.valueOf(tag)); }
        public void tuning(Object l) { learner = l; }

        public Set<String> items() {
            Set<String> out = new TreeSet<>();
            for (String item : slots.values()) {
                int b = item.indexOf('[');
                out.add(b < 0 ? item : item.substring(0, b));
            }
            return out;
        }
    }

    /** A server: kits land in the seats' slots; {@code refuse} items are refused as an unknown item. */
    static final class Server implements ArenaAdmin {
        final Map<String, Seat> seats = new HashMap<>();
        final List<String> ran = new ArrayList<>();
        final Set<String> refuse = new TreeSet<>();
        final Set<String> lose = new TreeSet<>(); // given, but never reaches the client

        public List<String> run(List<String> commands) {
            List<String> out = new ArrayList<>();
            for (String c : commands) {
                ran.add(c);
                String[] w = c.split(" ");
                String reply = "ok";
                if (w[0].equals("clear") && seats.containsKey(w[1])) {
                    seats.get(w[1]).slots.clear();
                } else if (c.startsWith("item replace entity ")) {
                    Seat s = seats.get(w[3]);
                    String item = w[6];
                    String id = item.contains("[") ? item.substring(0, item.indexOf('[')) : item;
                    if (refuse.contains(id)) reply = "Unknown item 'minecraft:" + id + "'";
                    else if (s != null && !lose.contains(id)) s.slots.put(w[4], item);
                }
                out.add(reply);
            }
            return out;
        }
    }

    static final class Fleet implements CombatAcademy.Fleet {
        final List<Seat> seats = new ArrayList<>();
        final Server server;
        final List<Integer> asked = new ArrayList<>();

        Fleet(Server server, int n) {
            this.server = server;
            grow(n);
        }

        void grow(int n) {
            while (seats.size() < n) {
                Seat s = new Seat("A" + (seats.size() + 1));
                seats.add(s);
                server.seats.put(s.name, s);
            }
        }

        public List<ArenaSeat> seats() { return new ArrayList<>(seats); }
        public int size() { return seats.size(); }
        public void scaleTo(int bots) {
            asked.add(bots);
            grow(bots);
        }
    }

    private CombatAcademy.Settings settings(Path dir, boolean scale) {
        return new CombatAcademy.Settings(dir.resolve("run1"), "run1", 1000, -60, 1000, 128, 16, 3.0, 1500, 4, 0, scale,
                "grass_block", dir.resolve("fights"));
    }

    /** Steps the academy until it is done (or {@code maxMs}); {@code winner} picks the side that wins each fight. */
    private static long run(CombatAcademy a, Fleet fleet, long fromMs, long maxMs, Function<JsonObject, Integer> winner) {
        long now = fromMs;
        while (!a.done() && now - fromMs < maxMs) {
            a.step(now);
            now += 250;
            referee(a, fleet, winner);
        }
        return now;
    }

    private static void referee(CombatAcademy a, Fleet fleet, Function<JsonObject, Integer> winner) {
        JsonObject arena = a.arenaStatusForTest();
        if (arena == null) return;
        for (JsonElement e : arena.getAsJsonArray("active")) {
            JsonObject m = e.getAsJsonObject();
            if (!m.get("phase").getAsString().equals("FIGHT")) continue;
            int w = winner.apply(m);
            JsonArray sides = m.getAsJsonArray("sides");
            for (int t = 0; t < sides.size(); t++) {
                if (t == w) continue;
                for (JsonElement n : sides.get(t).getAsJsonArray()) {
                    Seat s = fleet.server.seats.get(n.getAsString());
                    if (s.lines.isEmpty() || !s.lines.get(s.lines.size() - 1).equals("pvp stop")) s.deaths++;
                }
            }
        }
    }

    @Test
    public void aPlanExpandsStagesIntoCells() {
        JsonObject req = JsonParser.parseString("""
                {"stages":[
                  {"mode":"kitcheck","kits":"sword.*,mace"},
                  {"mode":"dataset","formats":["1v1","2v2v2"],"kits":["sword","axe"],"matches":5},
                  {"mode":"train","args":["--epochs","3"]},
                  {"mode":"eval","formats":["ffa4"],"kits":"spear","model":"@trained"},
                  {"mode":"fight","formats":["uneven:1v2"],"matchups":[["sword","axe"]]}]}""").getAsJsonObject();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(req);
        assertEquals(1 + 4 + 1 + 1 + 1, cells.size());
        assertEquals(CombatAcademy.Mode.KITCHECK, cells.get(0).mode());
        assertEquals("one kit check cell for all eight kits", 8, cells.get(0).kits().size());
        assertEquals("each kit on both sides once", 8, cells.get(0).matches());
        assertEquals("c001-dataset-1v1-sword.diamond_iron", cells.get(1).id());
        assertEquals("2v2v2", cells.get(3).format().name());
        assertEquals(5, cells.get(3).matches());
        assertEquals(CombatAcademy.Mode.TRAIN, cells.get(5).mode());
        assertEquals(List.of("--epochs", "3"), cells.get(5).trainArgs());
        assertEquals("@trained", cells.get(6).model());
        assertEquals("sword.diamond@iron vs axe.diamond@iron", cells.get(7).kitLabel());
        assertEquals("uneven:1v2", cells.get(7).format().name());
        assertThrows("tuning is for duels", IllegalArgumentException.class,
                () -> CombatAcademy.plan(JsonParser.parseString("{\"mode\":\"tune\",\"format\":\"2v2\"}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class,
                () -> CombatAcademy.plan(JsonParser.parseString("{\"mode\":\"study\"}").getAsJsonObject()));
    }

    @Test
    public void pveStagesTuneAndFightAgainstMobs() {
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"stages\":[{\"mode\":\"tune\",\"format\":\"pve\",\"kits\":[\"sword\"],\"matches\":40},"
                        + "{\"mode\":\"fight\",\"format\":\"pve\",\"kits\":[\"axe\"],\"matches\":10}]}").getAsJsonObject());
        assertEquals(2, cells.size());
        assertEquals(CombatAcademy.Mode.TUNE, cells.get(0).mode());
        assertTrue(cells.get(0).format().mob());
        assertEquals("pve", cells.get(1).format().name());
    }

    /** Three teams of two on a fleet of four: the fleet is scaled to six, the cell runs its matches and is summarised. */
    @Test
    public void aTeamCellScalesTheFleetRunsItsMatchesAndWritesTheMatrix() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 4);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"fight\",\"formats\":[\"2v2v2\"],\"kits\":\"axe.netherite@diamond\",\"matches\":3}").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(settings(dir, true), cells, server, fleet, null, p -> null, 0);
        run(a, fleet, 0, 600_000, m -> 2);
        assertTrue(a.done());
        assertEquals("scaled once to the cell's six players", List.of(6), fleet.asked);
        JsonObject cell = a.statusJson().getAsJsonArray("cells").get(0).getAsJsonObject();
        assertEquals("done", cell.get("state").getAsString());
        assertEquals(3, cell.get("matches").getAsInt());
        assertEquals(3, cell.get("decided").getAsInt());
        assertEquals("side 2 won all three", 3, cell.getAsJsonArray("sideWins").get(2).getAsInt());
        assertEquals("every fighter of every match checked", 18, cell.get("kitChecked").getAsInt());
        assertEquals(0, cell.get("kitFailed").getAsInt());
        assertTrue(cell.getAsJsonObject("kits").getAsJsonObject("axe.netherite@diamond").get("ok").getAsBoolean());
        assertTrue("the kit was handed out", server.ran.contains("item replace entity A1 hotbar.0 with netherite_axe"));
        assertTrue("the pad is reset before a match", server.ran.stream().anyMatch(c -> c.startsWith("fill 985 -63 985 1015 -61 1015 grass_block")));
        assertTrue("the force-loads are released after the cell", server.ran.contains("forceload remove 983 983 1017 1017"));
        Path run = dir.resolve("run1");
        assertEquals(3, Files.readAllLines(run.resolve("cells").resolve(cells.get(0).id()).resolve("results.jsonl")).size());
        assertEquals(1, Files.readAllLines(run.resolve("matrix.jsonl")).size());
        String report = Files.readString(run.resolve("report.md"));
        assertTrue(report, report.contains("## Kit by format"));
        assertTrue(report, report.contains("| axe.netherite@diamond |"));
    }

    /** The kit check: a refused item and an item that never reaches the client both fail their kit, and only theirs. */
    @Test
    public void theKitCheckFailsAKitTheServerRefusesOrTheClientNeverGets() throws Exception {
        Server server = new Server();
        server.refuse.add("mace");
        server.lose.add("trident");
        Fleet fleet = new Fleet(server, 4);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"kitcheck\",\"kits\":\"sword.iron,mace,trident,bow\"}").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, null, p -> null, 0);
        run(a, fleet, 0, 600_000, m -> -1);
        JsonObject kits = a.statusJson().getAsJsonArray("cells").get(0).getAsJsonObject().getAsJsonObject("kits");
        assertTrue(kits.getAsJsonObject("sword.iron@iron").get("ok").getAsBoolean());
        assertTrue(kits.getAsJsonObject("bow@iron").get("ok").getAsBoolean());
        assertFalse(kits.getAsJsonObject("mace@iron").get("ok").getAsBoolean());
        assertTrue("refused by the server", kits.getAsJsonObject("mace@iron").get("adminErrors").getAsInt() > 0);
        assertFalse(kits.getAsJsonObject("trident@iron").get("ok").getAsBoolean());
        assertTrue("given but not held", kits.getAsJsonObject("trident@iron").get("kitMissing").getAsInt() > 0);
        assertEquals(0, kits.getAsJsonObject("trident@iron").get("adminErrors").getAsInt());
        String report = Files.readString(dir.resolve("run1").resolve("report.md"));
        assertTrue(report, report.contains("2 of 4 kits passed"));
        assertTrue(report, report.contains("| mace@iron |"));
        for (JsonElement k : kits.getAsJsonObject().entrySet().stream().map(e -> e.getValue()).toList()) {
            assertEquals("every kit on two sides", 2, k.getAsJsonObject().get("played").getAsInt());
        }
    }

    /** Dataset, train, eval: fights recorded under run/cell, the trainer given the run's tag, the trained model evaluated. */
    @Test
    public void datasetThenTrainThenEvalTheTrainedModel() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 4);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString("""
                {"stages":[{"mode":"dataset","format":"1v1","kits":"sword","matches":2},
                           {"mode":"train","args":["--epochs","1"]},
                           {"mode":"eval","format":"1v1","kits":"sword","matches":4,"model":"@trained"}]}""").getAsJsonObject());
        List<String> trained = new ArrayList<>();
        CombatAcademy.Trainer trainer = (tag, out, args, log) -> {
            trained.add(tag + " " + args);
            Files.writeString(out, "model");
            return out;
        };
        Object model = new Object();
        List<Path> loaded = new ArrayList<>();
        // the trainer runs inside the step that starts the train cell: the fake clock below never waits for a thread
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, trainer, p -> {
            loaded.add(p);
            return model;
        }, 0, Runnable::run);
        // during the dataset cell every bot records under run1/<cell>
        long now = 0;
        while (a.statusJson().get("cellIndex").getAsInt() == 0) {
            a.step(now);
            now += 250;
            referee(a, fleet, m -> 0);
        }
        for (Seat s : fleet.seats) {
            assertEquals(s.name, List.of("run1/" + cells.get(0).id(), "null"), s.tags);
        }
        // the model the eval cell uses is the one the train cell made; the model side always wins here
        run(a, fleet, now, 600_000, m -> {
            for (int t = 0; t < m.getAsJsonArray("sides").size(); t++) {
                Seat s = fleet.server.seats.get(m.getAsJsonArray("sides").get(t).getAsJsonArray().get(0).getAsString());
                if (s.model == model) return t;
            }
            return 0;
        });
        assertEquals(List.of("run1 [--epochs, 1]"), trained);
        assertEquals(List.of(dir.resolve("run1").resolve("cells").resolve(cells.get(1).id()).resolve("gate.bin")), loaded);
        JsonObject eval = a.statusJson().getAsJsonArray("cells").get(2).getAsJsonObject();
        assertEquals(4, eval.getAsJsonObject("modelEval").get("modelWins").getAsInt());
        assertEquals(0.5, eval.getAsJsonObject("modelEval").get("fairShare").getAsDouble(), 1e-9);
        assertTrue(Files.readString(dir.resolve("run1").resolve("report.md")).contains("## Model evaluation"));
        for (Seat s : fleet.seats) assertNull("models are taken back", s.model);
    }

    /** A matchup: each kit's wins per side played, whichever side it sat on. */
    @Test
    public void aMatchupCountsEachKitsWinsWhicheverSideItHad() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 2);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"fight\",\"format\":\"1v1\",\"matchups\":[[\"mace\",\"shield\"]],\"matches\":4}").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, null, p -> null, 0);
        // the mace always wins: find its side by what the fighter holds
        run(a, fleet, 0, 600_000, m -> {
            JsonArray sides = m.getAsJsonArray("sides");
            for (int t = 0; t < sides.size(); t++) {
                if (fleet.server.seats.get(sides.get(t).getAsJsonArray().get(0).getAsString()).items().contains("mace")) return t;
            }
            return -1;
        });
        JsonObject kits = a.statusJson().getAsJsonArray("cells").get(0).getAsJsonObject().getAsJsonObject("kits");
        assertEquals(4, kits.getAsJsonObject("mace@iron").get("wins").getAsInt());
        assertEquals(4, kits.getAsJsonObject("mace@iron").get("played").getAsInt());
        assertEquals(0, kits.getAsJsonObject("shield.diamond@iron").get("wins").getAsInt());
        JsonArray sideWins = a.statusJson().getAsJsonArray("cells").get(0).getAsJsonObject().getAsJsonArray("sideWins");
        assertEquals("the kits rotate seats: the mace won from both", 2, sideWins.get(0).getAsInt());
        assertTrue(Files.readString(dir.resolve("run1").resolve("report.md")).contains("mace@iron: 4/4"));
    }

    /** Too few bots and no scaling: the cell waits, then is skipped with the reason; stop skips the rest. */
    @Test
    public void aCellWithoutEnoughBotsIsSkippedAndStopSkipsTheRest() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 2);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"fight\",\"formats\":[\"2v2\",\"1v1\",\"1v1\"],\"kits\":\"sword\",\"matches\":1}").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        a.step(CombatAcademy.WAIT_FOR_BOTS_MS + 1);
        JsonObject c0 = a.statusJson().getAsJsonArray("cells").get(0).getAsJsonObject();
        assertEquals("skipped", c0.get("state").getAsString());
        assertEquals("needs 4 ready bots, had 2", c0.get("error").getAsString());
        assertTrue(fleet.asked.isEmpty());
        a.step(CombatAcademy.WAIT_FOR_BOTS_MS + 250); // the 1v1 cell starts
        assertEquals("running", a.statusJson().getAsJsonObject("current").get("state").getAsString());
        a.stop(true, CombatAcademy.WAIT_FOR_BOTS_MS + 500);
        long now = run(a, fleet, CombatAcademy.WAIT_FOR_BOTS_MS + 750, 60_000, m -> 0);
        assertTrue(a.done());
        JsonArray all = a.statusJson().getAsJsonArray("cells");
        assertEquals("skipped", all.get(2).getAsJsonObject().get("state").getAsString());
        assertFalse(a.statusJson().get("running").getAsBoolean());
        assertTrue(Files.isRegularFile(dir.resolve("run1").resolve("report.md")));
        assertNotNull(now);
    }

    /** Tuning: the cell's learner is lent to every bot for the cell and saved into the cell's directory. */
    @Test
    public void aTuneCellLendsItsLearnerForTheCellOnly() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 2);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"tune\",\"format\":\"1v1\",\"kits\":\"sword\",\"matches\":2}").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        assertTrue(fleet.seats.get(0).learner instanceof baritone.process.FleetSpsa);
        assertTrue("one learner for the fleet", fleet.seats.get(0).learner == fleet.seats.get(1).learner);
        run(a, fleet, 250, 600_000, m -> 0);
        assertNull(fleet.seats.get(0).learner);
        assertTrue(Files.isDirectory(dir.resolve("run1").resolve("cells").resolve(cells.get(0).id()).resolve("tune")));
    }

    /**
     * Training and tuning at once: a shared tune cell records its fights as training data and tunes the run's one
     * learner (saved to {@code <run>/tune/}); a validate cell fights a copy of it against the baselines, so the run's
     * learner never stops tuning; a later start of the run picks the learner up where it was left.
     */
    @Test
    public void aSharedTuneCellRecordsAndTunesTheRunLearnerWhichAValidationCopies() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 2);
        Path dir = tmp.getRoot().toPath();
        String plan = """
                {"stages":[{"mode":"tune","format":"1v1","kits":"sword","matches":2,"dataset":true,"shared":true},
                           {"mode":"tune","format":"1v1","kits":"sword","matches":2,"validate":true}]}""";
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(plan).getAsJsonObject());
        assertTrue(cells.get(0).record() && cells.get(0).shared() && !cells.get(0).validate());
        assertTrue(cells.get(1).validate() && !cells.get(1).record());
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        Object shared = fleet.seats.get(0).learner;
        assertTrue(shared instanceof baritone.process.FleetSpsa);
        assertEquals(shared, fleet.seats.get(1).learner);
        long now = 250;
        while (a.statusJson().get("cellIndex").getAsInt() == 0) {
            a.step(now);
            now += 250;
            referee(a, fleet, m -> 0);
        }
        for (Seat s : fleet.seats) assertEquals(s.name, List.of("run1/" + cells.get(0).id(), "null"), s.tags);
        Path saved = dir.resolve("run1").resolve("tune").resolve("autotune.txt");
        assertTrue("the run's learner is saved under the run", Files.isRegularFile(saved));
        a.step(now);
        Object copy = fleet.seats.get(0).learner;
        assertTrue(copy instanceof baritone.process.FleetSpsa && copy != shared);
        assertTrue(((baritone.process.FleetSpsa) copy).validating());
        assertFalse("the run's learner keeps tuning", ((baritone.process.FleetSpsa) shared).validating());
        assertEquals(((baritone.process.FleetSpsa) shared).lines(), ((baritone.process.FleetSpsa) copy).lines());
        run(a, fleet, now, 600_000, m -> 0);
        assertEquals("a validation records nothing", 2, fleet.seats.get(0).tags.size());

        // the same run started again: its learner is read back from <run>/tune/
        Fleet again = new Fleet(new Server(), 2);
        CombatAcademy b = new CombatAcademy(settings(dir, false), CombatAcademy.plan(JsonParser.parseString(plan).getAsJsonObject()),
                again.server, again, null, p -> null, 0);
        b.step(0);
        assertEquals(Files.readAllLines(saved), ((baritone.process.FleetSpsa) again.seats.get(0).learner).lines());
        b.stop(true, 0);

        assertThrows(IllegalArgumentException.class, () -> CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"fight\",\"kits\":\"sword\",\"shared\":true}").getAsJsonObject()));
        assertThrows(IllegalArgumentException.class, () -> CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"tune\",\"kits\":\"sword\",\"validate\":true,\"dataset\":true}").getAsJsonObject()));
    }

    /** Side by side, a validation waits for the shared tune cells before it; other cells do not. */
    @Test
    public void aValidationWaitsForTheTuningItCopies() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 8);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString("""
                {"stages":[{"mode":"tune","format":"1v1","kits":"sword","matches":2,"dataset":true,"shared":true},
                           {"mode":"tune","format":"1v1","kits":"sword","matches":2,"validate":true},
                           {"mode":"fight","format":"1v1","kits":"axe","matches":2}]}""").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(concurrent(dir, 8), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        JsonArray cs = a.statusJson().getAsJsonArray("cells");
        assertEquals("running", cs.get(0).getAsJsonObject().get("state").getAsString());
        assertEquals("the validation waits", "pending", cs.get(1).getAsJsonObject().get("state").getAsString());
        assertEquals("the plain fight does not", "running", cs.get(2).getAsJsonObject().get("state").getAsString());
        long now = 250;
        boolean sawValidation = false;
        while (!a.done() && now < 600_000) {
            a.step(now);
            now += 250;
            referee(a, fleet, m -> 0);
            JsonArray c = a.statusJson().getAsJsonArray("cells");
            if (!c.get(1).getAsJsonObject().get("state").getAsString().equals("pending")) {
                sawValidation = true;
                assertEquals("done", c.get(0).getAsJsonObject().get("state").getAsString());
            }
        }
        assertTrue(sawValidation);
        assertTrue(a.done());
    }

    private CombatAcademy.Settings concurrent(Path dir, int cells) {
        return new CombatAcademy.Settings(dir.resolve("run1"), "run1", 1000, -60, 1000, 128, 16, 3.0, 1500, 4, 0, false,
                "grass_block", dir.resolve("fights"), cells);
    }

    /** No fighter is in two matches at once, across every running cell's arena. */
    private static void assertNoSeatTwice(CombatAcademy a) {
        JsonObject arena = a.arenaStatusForTest();
        if (arena == null) return;
        Set<String> seen = new TreeSet<>();
        for (JsonElement e : arena.getAsJsonArray("active")) {
            for (JsonElement side : e.getAsJsonObject().getAsJsonArray("sides")) {
                for (JsonElement n : side.getAsJsonArray()) assertTrue("in two matches: " + n, seen.add(n.getAsString()));
            }
        }
    }

    /**
     * A 1v1, a 2v3 and a 4v4v5 on twenty bots: all three fight at once, each on its own row of pads (z 1000, 1128, 1256)
     * with its own bots, and every cell runs its matches to the end.
     */
    @Test
    public void mixedFormatsFightSideBySideOnTheirOwnPadsAndBots() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 20);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString(
                "{\"mode\":\"fight\",\"formats\":[\"1v1\",\"uneven:2v3\",\"uneven:4v4v5\"],\"kits\":\"sword\",\"matches\":2}").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(concurrent(dir, 8), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        JsonArray active = a.statusJson().getAsJsonArray("active");
        assertEquals("three cells at once", 3, active.size());
        Set<Integer> lanes = new TreeSet<>();
        int bots = 0;
        for (JsonElement e : active) {
            lanes.add(e.getAsJsonObject().get("lane").getAsInt());
            bots += e.getAsJsonObject().get("bots").getAsInt();
        }
        assertEquals(Set.of(0, 1, 2), lanes);
        assertEquals("1v1, 2v3 and 4v4v5: 2 + 5 + 13 bots", 20, bots);
        for (int z : new int[]{1000, 1128, 1256}) {
            assertTrue("a pad row at z " + z, server.ran.stream().anyMatch(c -> c.startsWith("forceload add 983 " + (z - 17) + " ")));
        }
        long now = 250;
        while (!a.done() && now < 600_000) {
            a.step(now);
            now += 250;
            assertNoSeatTwice(a);
            referee(a, fleet, m -> 0);
        }
        assertTrue(a.done());
        for (JsonElement e : a.statusJson().getAsJsonArray("cells")) {
            JsonObject c = e.getAsJsonObject();
            assertEquals(c.get("cell").getAsString(), "done", c.get("state").getAsString());
            assertEquals(c.get("cell").getAsString(), 2, c.get("decided").getAsInt());
        }
        assertEquals(3, Files.readAllLines(dir.resolve("run1").resolve("matrix.jsonl")).size());
    }

    /**
     * Seventeen bots: the 4v4v5 (13) is seated first, and the 2v3 (5) does not fit in the four left: it holds its place,
     * so neither 1v1 takes the bots it is waiting for (a stream of small cells cannot starve it); it is not skipped while
     * it waits on busy bots, and it runs once they come free.
     */
    @Test
    public void largeFormatsAreSeatedFirstAndACellThatDoesNotFitHoldsItsPlace() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 17);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString("""
                {"stages":[{"mode":"fight","formats":["1v1","uneven:2v3","uneven:4v4v5"],"kits":"sword","matches":1,"timeoutMs":400000},
                           {"mode":"fight","formats":["1v1"],"kits":"axe","matches":1}]}""").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(concurrent(dir, 8), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        JsonArray cs = a.statusJson().getAsJsonArray("cells");
        assertEquals("the 4v4v5 first", "running", cs.get(2).getAsJsonObject().get("state").getAsString());
        assertEquals("the 2v3 does not fit", "waiting", cs.get(1).getAsJsonObject().get("state").getAsString());
        assertEquals("the 1v1 does not take the 2v3's bots", "waiting", cs.get(0).getAsJsonObject().get("state").getAsString());
        assertEquals("the later 1v1 does not take its bots", "waiting", cs.get(3).getAsJsonObject().get("state").getAsString());
        // hold every fight open past the skip window: the 2v3 is waiting on busy bots, not on a short fleet
        long now = 250;
        for (; now < CombatAcademy.WAIT_FOR_BOTS_MS + 5_000; now += 250) a.step(now);
        assertEquals("waiting", a.statusJson().getAsJsonArray("cells").get(1).getAsJsonObject().get("state").getAsString());
        while (!a.done() && now < 2_000_000) {
            a.step(now);
            now += 250;
            assertNoSeatTwice(a);
            referee(a, fleet, m -> 0);
        }
        assertTrue(a.done());
        for (JsonElement e : a.statusJson().getAsJsonArray("cells")) {
            assertEquals(e.toString(), "done", e.getAsJsonObject().get("state").getAsString());
        }
    }

    /**
     * Side by side, the AI cycle keeps its order: the train cell starts only when every cell before it is over, and the
     * eval of the trained model only after training; a later plain cell does not wait for either.
     */
    @Test
    public void trainingWaitsForEveryEarlierCellAndTheEvalForTraining() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 8);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString("""
                {"stages":[{"mode":"dataset","formats":["1v1","2v2"],"kits":"sword","matches":2},
                           {"mode":"train"},
                           {"mode":"eval","format":"1v1","kits":"sword","matches":2,"model":"@trained"},
                           {"mode":"fight","format":"1v1","kits":"axe","matches":2}]}""").getAsJsonObject());
        CombatAcademy.Trainer trainer = (tag, out, args, log) -> {
            Files.writeString(out, "model");
            return out;
        };
        // training is held in this queue until the test has seen the cell training, then run on the test's thread:
        // no real thread to wait for while the fake clock runs
        List<Runnable> heldTraining = new ArrayList<>();
        CombatAcademy a = new CombatAcademy(concurrent(dir, 8), cells, server, fleet, trainer, p -> new Object(), 0, heldTraining::add);
        a.step(0);
        JsonArray cs = a.statusJson().getAsJsonArray("cells");
        assertEquals("running", cs.get(0).getAsJsonObject().get("state").getAsString());
        assertEquals("running", cs.get(1).getAsJsonObject().get("state").getAsString());
        assertEquals("train waits for the dataset cells", "pending", cs.get(2).getAsJsonObject().get("state").getAsString());
        assertEquals("eval waits for training", "pending", cs.get(3).getAsJsonObject().get("state").getAsString());
        assertEquals("the plain fight does not wait", "running", cs.get(4).getAsJsonObject().get("state").getAsString());
        long now = 250;
        boolean sawTraining = false;
        while (!a.done() && now < 600_000) {
            a.step(now);
            now += 250;
            referee(a, fleet, m -> 0);
            JsonArray c = a.statusJson().getAsJsonArray("cells");
            String train = c.get(2).getAsJsonObject().get("state").getAsString();
            if (train.equals("training")) {
                sawTraining = true;
                assertEquals("done", c.get(0).getAsJsonObject().get("state").getAsString());
                assertEquals("done", c.get(1).getAsJsonObject().get("state").getAsString());
                assertEquals("pending", c.get(3).getAsJsonObject().get("state").getAsString());
                List<Runnable> release = new ArrayList<>(heldTraining);
                heldTraining.clear();
                assertEquals("the train cell handed its trainer over once", 1, release.size());
                release.forEach(Runnable::run);
            }
        }
        assertTrue(sawTraining);
        assertTrue(a.done());
        JsonObject eval = a.statusJson().getAsJsonArray("cells").get(3).getAsJsonObject();
        assertEquals("done", eval.get("state").getAsString());
        assertEquals(2, eval.getAsJsonObject("modelEval").get("modelWins").getAsInt() + eval.getAsJsonObject("modelEval").get("modelLosses").getAsInt());
    }

    private static JsonObject cell(CombatAcademy a, String idPrefix) {
        for (JsonElement e : a.statusJson().getAsJsonArray("cells")) {
            if (e.getAsJsonObject().get("cell").getAsString().startsWith(idPrefix)) return e.getAsJsonObject();
        }
        return null;
    }

    /**
     * A cell seated beside others keeps few pads; when bots come free it takes more for the matches it has left (live,
     * train-1v1-7: a ranked mace cell played its last 10-minute fights two at a time while 60 bots stood idle), and once
     * it has started its last match it hands back the bots that are not fighting.
     */
    @Test
    public void aRunningCellGrowsOntoFreeBotsAndHandsThemBackWhenItHasStartedItsLast() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 4);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString("""
                {"stages":[{"mode":"fight","format":"1v1","kits":"sword","matches":6,"timeoutMs":400000},
                           {"mode":"fight","format":"1v1","kits":"axe","matches":1}]}""").getAsJsonObject());
        CombatAcademy a = new CombatAcademy(concurrent(dir, 8), cells, server, fleet, null, p -> null, 0);
        a.step(0);
        JsonObject sword = a.statusJson().getAsJsonArray("active").get(0).getAsJsonObject();
        assertEquals("seated beside the axe cell: one pad", 1, sword.get("pads").getAsInt());
        fleet.grow(12);
        long now = 250;
        for (; now < 10_000; now += 250) {
            a.step(now);
            assertNoSeatTwice(a);
        }
        sword = a.statusJson().getAsJsonArray("active").get(0).getAsJsonObject();
        assertEquals("up to maxPads (4) for the 5 matches it had left", 4, sword.get("pads").getAsInt());
        assertEquals(8, sword.get("bots").getAsInt());
        assertEquals("a match on every pad", 4, sword.get("active").getAsInt());
        int fewest = 8;
        while (!a.done() && now < 3_000_000) {
            a.step(now);
            now += 250;
            assertNoSeatTwice(a);
            referee(a, fleet, m -> 0);
            JsonObject c = cell(a, "c000");
            if ("running".equals(c.get("state").getAsString()) && c.has("bots")) fewest = Math.min(fewest, c.get("bots").getAsInt());
        }
        assertTrue(a.done());
        assertTrue("its last matches running, the idle bots went back: " + fewest, fewest < 8);
        assertEquals(6, cell(a, "c000").get("decided").getAsInt());
        assertEquals("done", cell(a, "c001").get("state").getAsString());
    }

    /**
     * Fill: idle bots fight short recorded batches outside the plan. They do not count as plan cells, no train waits for
     * them, they give way at once when a plan cell is waiting for bots, and they end with the plan.
     */
    @Test
    public void idleBotsFightFillBatchesThatNeverHoldThePlanUp() throws Exception {
        Server server = new Server();
        Fleet fleet = new Fleet(server, 10);
        Path dir = tmp.getRoot().toPath();
        List<CombatAcademy.Cell> cells = CombatAcademy.plan(JsonParser.parseString("""
                {"stages":[{"mode":"dataset","format":"1v1","kits":"sword","matches":2},
                           {"mode":"train"},
                           {"mode":"eval","format":"1v1","kits":"sword","matches":8,"model":"@trained"}]}""").getAsJsonObject());
        CombatAcademy.Trainer trainer = (tag, out, args, log) -> {
            Files.writeString(out, "model");
            return out;
        };
        List<Runnable> heldTraining = new ArrayList<>();
        CombatAcademy a = new CombatAcademy(concurrent(dir, 8), cells, server, fleet, trainer, p -> new Object(), 0, heldTraining::add);
        a.setFill(CombatAcademy.fill(JsonParser.parseString("{\"kits\":\"axe,mace\",\"matchesPerPad\":2}").getAsJsonObject()));
        a.step(0);
        a.step(250);
        JsonObject f0 = cell(a, "f000");
        assertNotNull("the six bots the dataset cell does not use fill", f0);
        assertTrue(f0.get("filler").getAsBoolean());
        assertEquals("dataset", f0.get("mode").getAsString());
        assertTrue(f0.get("kit").getAsString(), f0.get("kit").getAsString().startsWith("axe"));
        assertEquals("plan cells only", 3, a.statusJson().get("cellsTotal").getAsInt());
        assertTrue("fill fights are training data under the run's tag",
                fleet.seats.stream().anyMatch(s -> s.tags.stream().anyMatch(t -> t.startsWith("run1/f000-dataset-1v1-axe"))));
        long now = 500;
        boolean trainedBesideFill = false;
        while (!a.done() && now < 3_000_000) {
            a.step(now);
            now += 250;
            assertNoSeatTwice(a);
            referee(a, fleet, m -> 0);
            JsonObject train = cell(a, "c001"), eval = cell(a, "c002");
            boolean fillRunning = false;
            for (JsonElement e : a.statusJson().getAsJsonArray("active")) {
                if (e.getAsJsonObject().has("filler") && "running".equals(e.getAsJsonObject().get("state").getAsString())) fillRunning = true;
            }
            if ("training".equals(train.get("state").getAsString())) {
                if (fillRunning) trainedBesideFill = true;
                if (now > 60_000) {
                    heldTraining.forEach(Runnable::run);
                    heldTraining.clear();
                }
            }
            if ("waiting".equals(eval.get("state").getAsString())) {
                assertFalse("a waiting plan cell stops the fill", fillRunning);
            }
        }
        assertTrue(a.done());
        assertTrue("fill fights ran while the model trained", trainedBesideFill);
        JsonObject st = a.statusJson();
        assertEquals(3, st.get("cellsDone").getAsInt());
        assertEquals(0, st.get("cellsFailed").getAsInt());
        assertTrue(st.get("fillCells").getAsInt() >= 2);
        assertTrue(st.get("fillMatches").getAsInt() > 0);
        assertEquals(8, cell(a, "c002").get("matches").getAsInt());
        for (JsonElement e : st.getAsJsonArray("cells")) {
            String state = e.getAsJsonObject().get("state").getAsString();
            assertTrue(e.toString(), state.equals("done") || state.equals("skipped"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> CombatAcademy.fill(JsonParser.parseString("{\"mode\":\"tune\"}").getAsJsonObject()));
    }
}

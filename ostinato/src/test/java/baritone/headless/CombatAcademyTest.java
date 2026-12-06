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
        assertTrue("the force-loads are released after the cell", server.ran.contains("forceload remove 984 984 1016 1016"));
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
        CombatAcademy a = new CombatAcademy(settings(dir, false), cells, server, fleet, trainer, p -> {
            loaded.add(p);
            return model;
        }, 0);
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
}

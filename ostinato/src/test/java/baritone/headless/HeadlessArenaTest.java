package baritone.headless;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Ostinato: the fleet arena with a recording admin and scripted fighters. */
public class HeadlessArenaTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    static final class FakeSeat implements ArenaSeat {
        final String name;
        boolean ready = true;
        int deaths;
        final List<String> lines = new CopyOnWriteArrayList<>();

        FakeSeat(String name) {
            this.name = name;
        }

        public String name() { return name; }
        public boolean ready() { return ready; }
        public int deaths() { return deaths; }
        public void command(String line) { lines.add(line); }
        Object model;
        public void model(Object m) { model = m; }
        String kit = "unset";
        public void kit(String k) { kit = k; }
        java.util.Set<String> traits;
        public void traits(java.util.Set<String> t) { traits = t; }
        String last() { return lines.isEmpty() ? null : lines.get(lines.size() - 1); }
    }

    static final class FakeAdmin implements ArenaAdmin {
        final List<String> ran = new ArrayList<>();
        public List<String> run(List<String> commands) {
            ran.addAll(commands);
            return commands.stream().map(c -> "ok").toList();
        }
    }

    private HeadlessArena arena(String format, int pads, long timeoutMs, Path results, FakeAdmin admin, List<FakeSeat> seats) {
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse(format), pads, 1000, -60, 1000, 128, 3.0,
                1500, timeoutMs, HeadlessArena.Config.defaultKit(), results, 0);
        return new HeadlessArena(c, admin, () -> new ArrayList<>(seats));
    }

    private static List<FakeSeat> seats(int n) {
        List<FakeSeat> s = new ArrayList<>();
        for (int i = 1; i <= n; i++) s.add(new FakeSeat("B" + i));
        return s;
    }

    @Test
    public void duelsFillThePadsFightAfterSettlingAndRecordTheWinner() throws Exception {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(4);
        Path results = tmp.getRoot().toPath().resolve("r.jsonl");
        HeadlessArena a = arena("1v1", 2, 120_000, results, admin, s);
        a.step(0);
        assertEquals("two pads, two duels", 2, a.statusJson().getAsJsonArray("active").size());
        assertTrue(admin.ran.contains("item replace entity B1 hotbar.0 with diamond_sword"));
        assertTrue("pad 0 fighters face each other 6 apart",
                admin.ran.stream().anyMatch(c -> c.startsWith("tp B1 1000.500 -60 997.500")));
        assertTrue(admin.ran.stream().anyMatch(c -> c.startsWith("tp B2 1000.500 -60 1003.500")));
        assertTrue("pad 1 is 128 blocks along x", admin.ran.stream().anyMatch(c -> c.startsWith("tp B3 1128.500")));
        assertTrue("no fight orders before the settle time", s.get(0).lines.isEmpty());
        a.step(1500);
        assertEquals("pvp B2", s.get(0).last());
        assertEquals("pvp B1", s.get(1).last());
        assertEquals("pvp B4", s.get(2).last());

        s.get(1).deaths++; // B2 dies
        a.step(1750);
        assertEquals("pvp stop", s.get(0).last());
        JsonObject st = a.statusJson();
        assertEquals(1, st.get("finished").getAsInt());
        assertEquals(1, st.getAsJsonObject("record").getAsJsonObject("B1").get("wins").getAsInt());
        assertEquals(1, st.getAsJsonObject("record").getAsJsonObject("B2").get("losses").getAsInt());
        List<String> lines = Files.readAllLines(results);
        assertEquals(1, lines.size());
        JsonObject r = JsonParser.parseString(lines.get(0)).getAsJsonObject();
        assertEquals("decided", r.get("result").getAsString());
        assertEquals(0, r.get("winner").getAsInt());
        assertEquals("B2", r.getAsJsonArray("eliminated").get(0).getAsString());
        assertEquals(250, r.get("fightMs").getAsLong());
        // the freed pad takes the next two from the queue: B1 and B2 again (B3, B4 are busy)
        assertEquals(2, st.getAsJsonArray("active").size());
    }

    /** Pairings rotate: with a third fighter waiting, the last two opponents are not paired again at once. */
    @Test
    public void duelsAvoidAnImmediateRematch() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(3);
        HeadlessArena a = arena("1v1", 1, 120_000, null, admin, s);
        a.step(0);
        a.step(1500);
        assertEquals("pvp B2", s.get(0).last());
        s.get(1).deaths++;
        a.step(1750); // B1 beat B2; the queue is B3, B1, B2
        a.step(3250);
        assertEquals("B3 meets B1", "pvp B1", s.get(2).last());
        s.get(2).deaths++;
        a.step(3500); // queue B2, B3, B1: B2's last opponent was B1, so B2 meets B3
        a.step(5000);
        assertEquals("pvp B3", s.get(1).last());
    }

    @Test
    public void teamsGetScoreboardTeamsAndFightEveryone() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(4);
        HeadlessArena a = arena("2v2", 1, 120_000, null, admin, s);
        a.step(0);
        assertTrue(admin.ran.contains("team add a1t0"));
        assertTrue(admin.ran.contains("team modify a1t0 friendlyFire false"));
        assertTrue(admin.ran.contains("team join a1t0 B1"));
        assertTrue(admin.ran.contains("team join a1t0 B2"));
        assertTrue(admin.ran.contains("team join a1t1 B3"));
        a.step(1500);
        for (FakeSeat x : s) assertEquals("pvp", x.last());
        s.get(0).deaths++;
        a.step(1750);
        assertEquals("one down is not the end of a 2v2", 0, a.statusJson().get("finished").getAsInt());
        assertEquals("the fallen fighter stops at once", "pvp stop", s.get(0).last());
        s.get(1).deaths++;
        a.step(2000);
        JsonObject st = a.statusJson();
        assertEquals(1, st.get("finished").getAsInt());
        assertEquals(1, st.getAsJsonObject("record").getAsJsonObject("B3").get("wins").getAsInt());
        assertTrue("teams removed", admin.ran.contains("team remove a1t1"));
    }

    @Test
    public void ffaPlacesEveryoneRoundThePadAndEndsWithOneLeft() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(3);
        HeadlessArena a = arena("ffa3", 1, 120_000, null, admin, s);
        a.step(0);
        assertFalse("no teams in a free-for-all", admin.ran.stream().anyMatch(c -> c.startsWith("team ")));
        a.step(1500);
        s.get(0).deaths++;
        a.step(1750);
        assertEquals(0, a.statusJson().get("finished").getAsInt());
        s.get(2).deaths++;
        a.step(2000);
        assertEquals(1, a.statusJson().getAsJsonObject("record").getAsJsonObject("B2").get("wins").getAsInt());
    }

    @Test
    public void aTimeoutIsADrawAndDeathsBeforeTheFightDoNotCount() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(2);
        HeadlessArena a = arena("1v1", 1, 10_000, null, admin, s);
        a.step(0);
        s.get(0).deaths++; // died during setup (fell, or the last match's respawn): not this match's loss
        a.step(1500);
        a.step(1750);
        assertEquals(0, a.statusJson().get("finished").getAsInt());
        a.step(11_500);
        JsonObject st = a.statusJson();
        assertEquals(1, st.get("timeouts").getAsInt());
        assertEquals(1, st.getAsJsonObject("record").getAsJsonObject("B1").get("draws").getAsInt());
    }

    @Test
    public void notReadyBotsWaitAndStopEndsIntake() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(3);
        s.get(0).ready = false;
        HeadlessArena a = arena("1v1", 2, 120_000, null, admin, s);
        a.step(0);
        assertEquals("only B2 and B3 are ready: one duel", 1, a.statusJson().getAsJsonArray("active").size());
        assertTrue(admin.ran.stream().noneMatch(c -> c.contains("B1")));
        a.stop(false, 100);
        s.get(0).ready = true;
        a.step(200);
        assertEquals("no new match after stop", 1, a.statusJson().get("started").getAsInt());
        a.stop(true, 300);
        assertTrue(a.idle());
    }

    /** Walls: chunks force-loaded first, the four barrier sides filled next step, and no match before the walls are up. */
    @Test
    public void padsAreWalledBeforeTheFirstMatch() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(2);
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("1v1"), 1, 1000, -60, 1000, 128, 3.0,
                1500, 120_000, HeadlessArena.Config.defaultKit(), null, 0, 16);
        HeadlessArena a = new HeadlessArena(c, admin, () -> new ArrayList<>(s));
        a.step(0);
        assertEquals(List.of("forceload add 983 983 1017 1017"), admin.ran);
        assertEquals("no match until the walls stand", 0, a.statusJson().get("started").getAsInt());
        a.step(250);
        // 64 high: over any wind-charge hop; two thick, inner face 16 out: a pearl into it cannot be walked out the far side
        assertTrue(admin.ran.contains("fill 983 -60 983 1017 3 984 barrier"));
        assertTrue(admin.ran.contains("fill 983 -60 1016 1017 3 1017 barrier"));
        assertTrue(admin.ran.contains("fill 983 -60 983 984 3 1017 barrier"));
        assertTrue(admin.ran.contains("fill 1016 -60 983 1017 3 1017 barrier"));
        assertEquals(1, a.statusJson().get("started").getAsInt());
        int before = admin.ran.size();
        s.get(0).deaths++;
        a.step(1750);
        a.step(2000);
        assertTrue("built once", admin.ran.subList(before, admin.ran.size()).stream().noneMatch(x -> x.startsWith("fill")));
        a.stop(true, 2250);
        assertEquals("the force-loads go when the arena stops", List.of("forceload remove 983 983 1017 1017"), a.releaseCommands());
        assertTrue(a.releaseCommands().isEmpty());
    }

    /** Tuning: a duel's two fighters lease the two arms of one head-to-head pair, and the pairing ends with the match. */
    @Test
    public void tunedDuelsAreHeadToHeadPairs() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(2);
        HeadlessArena a = arena("1v1", 1, 120_000, null, admin, s);
        baritone.process.FleetSpsa learner = new baritone.process.FleetSpsa(null, 1, 8, 0.16, x -> {});
        a.setTuning(learner);
        a.step(0);
        a.step(1500);
        String ctx = "sword/player@0";
        baritone.process.FleetSpsa.Ticket t1 = learner.lease("B1", ctx), t2 = learner.lease("B2", ctx);
        assertEquals("one pair, both arms", -t1.arm(), t2.arm());
        assertTrue(t1.counted() && t2.counted());
        s.get(1).deaths++;
        a.step(1750);
        baritone.process.FleetSpsa.Ticket t3 = learner.lease("B1", ctx);
        assertTrue("after the match B1 is no longer paired: a solo arm", t3.counted());
        assertTrue(a.statusJson().has("tuning"));
    }

    @Test
    public void padsTooCloseAreRefused() {
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("1v1"), 2, 0, -60, 0, 32, 3.0,
                1500, 120_000, HeadlessArena.Config.defaultKit(), null, 0);
        assertThrows(IllegalArgumentException.class, () -> new HeadlessArena(c, new FakeAdmin(), List::of));
        assertThrows(IllegalArgumentException.class, () -> HeadlessArena.Format.parse("2v3"));
        assertEquals(4, HeadlessArena.Format.parse("ffa4").teams());
        assertEquals(8, HeadlessArena.Format.parse("4v4").players());
    }

    /** Ostinato: K teams of S, written either way, and uneven sides only by name. */
    @Test
    public void formatsCoverTeamCountsTeamSizesAndUnevenSides() {
        HeadlessArena.Format three = HeadlessArena.Format.parse("2v2v2");
        assertEquals("2v2v2", three.name());
        assertEquals(3, three.teams());
        assertEquals(6, three.players());
        assertTrue(three.teamPlay());
        assertFalse(three.duel());
        assertEquals("3x4 is three teams of four", "4v4v4", HeadlessArena.Format.parse("3x4").name());
        assertEquals(12, HeadlessArena.Format.parse("3x4").players());
        assertEquals("5x1 is a free-for-all of five", "ffa5", HeadlessArena.Format.parse("5x1").name());
        assertEquals("1v1", HeadlessArena.Format.parse("2x1").name());
        assertTrue(HeadlessArena.Format.parse("1v1").duel());
        HeadlessArena.Format odds = HeadlessArena.Format.parse("uneven:1v2");
        assertEquals("uneven:1v2", odds.name());
        assertEquals(List.of(1, 2), odds.sides());
        assertFalse(odds.even());
        assertEquals("an even uneven: is just even", "2v2", HeadlessArena.Format.parse("uneven:2v2").name());
        assertThrows(IllegalArgumentException.class, () -> HeadlessArena.Format.parse("1v2"));
        assertThrows(IllegalArgumentException.class, () -> HeadlessArena.Format.parse("9v9"));
        assertThrows(IllegalArgumentException.class, () -> HeadlessArena.Format.parse("5x8"));
        assertThrows(IllegalArgumentException.class, () -> HeadlessArena.Format.parse("1"));
        assertThrows(IllegalArgumentException.class, () -> HeadlessArena.Format.parse("axb"));
        // the sides stand far enough apart however many there are: 3 blocks between neighbouring sides' nearest fighters
        for (String f : List.of("1v1", "2v2", "4v4", "2v2v2", "4x4", "8x2", "ffa16")) {
            HeadlessArena.Format x = HeadlessArena.Format.parse(f);
            double r = x.spawnRadius(3.0), chord = 2 * r * Math.sin(Math.PI / x.teams());
            assertTrue(f + " gap " + chord, chord - (x.size() - 1) * 1.5 >= 3 - 1e-9);
        }
        assertEquals("the duel keeps its 3-block radius", 3.0, HeadlessArena.Format.parse("1v1").spawnRadius(3.0), 0);
    }

    /** Ostinato: three teams of two: a team each, all fight everyone, and the last team standing wins. */
    @Test
    public void threeTeamsFightUntilOneTeamIsLeft() throws Exception {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(6);
        Path results = tmp.getRoot().toPath().resolve("r.jsonl");
        HeadlessArena a = arena("2v2v2", 1, 120_000, results, admin, s);
        a.step(0);
        assertTrue(admin.ran.contains("team join a1t0 B1"));
        assertTrue(admin.ran.contains("team join a1t1 B3"));
        assertTrue(admin.ran.contains("team join a1t2 B6"));
        a.step(1500);
        for (FakeSeat x : s) assertEquals("pvp", x.last());
        s.get(0).deaths++;
        s.get(1).deaths++; // team 0 out
        a.step(1750);
        assertEquals("two teams still stand", 0, a.statusJson().get("finished").getAsInt());
        s.get(4).deaths++;
        s.get(5).deaths++; // team 2 out
        a.step(2000);
        JsonObject r = JsonParser.parseString(Files.readAllLines(results).get(0)).getAsJsonObject();
        assertEquals("2v2v2", r.get("format").getAsString());
        assertEquals(1, r.get("winner").getAsInt());
        assertEquals(3, r.getAsJsonArray("sides").size());
        assertEquals(1, a.statusJson().getAsJsonObject("record").getAsJsonObject("B4").get("wins").getAsInt());
        assertTrue(admin.ran.contains("team remove a1t2"));
    }

    /** Ostinato: one against two: the lone fighter gets a team too, and the sides are cut by their own sizes. */
    @Test
    public void unevenSidesAreSeatedBySize() {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(3);
        HeadlessArena a = arena("uneven:1v2", 1, 120_000, null, admin, s);
        a.step(0);
        assertTrue(admin.ran.contains("team join a1t0 B1"));
        assertTrue(admin.ran.contains("team join a1t1 B2"));
        assertTrue(admin.ran.contains("team join a1t1 B3"));
        a.step(1500);
        assertEquals("not a duel: everyone fights everyone", "pvp", s.get(0).last());
    }

    /** Ostinato: a matchup: each side its own kit, rotating one side per match, named in the results. */
    @Test
    public void sideKitsRotateAndAreNamedInTheResults() throws Exception {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(2);
        Path results = tmp.getRoot().toPath().resolve("r.jsonl");
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("1v1"), 1, 1000, -60, 1000, 128, 3.0,
                1500, 120_000, List.of(), results, 0, 0, List.of(
                new HeadlessArena.SideKit("axe", List.of("give {p} diamond_axe")),
                new HeadlessArena.SideKit("sword", List.of("give {p} diamond_sword"))));
        HeadlessArena a = new HeadlessArena(c, admin, () -> new ArrayList<>(s));
        a.step(0);
        assertTrue("match 1: side 0 gets kit (0+1)%2", admin.ran.contains("give B1 diamond_sword"));
        assertTrue(admin.ran.contains("give B2 diamond_axe"));
        a.step(1500);
        s.get(1).deaths++;
        a.step(1750); // match 2 starts: B1 and B2 again
        assertTrue(admin.ran.contains("give B1 diamond_axe"));
        JsonObject r = JsonParser.parseString(Files.readAllLines(results).get(0)).getAsJsonObject();
        assertEquals("sword", r.getAsJsonArray("kits").get(0).getAsString());
        assertEquals("axe", r.getAsJsonArray("kits").get(1).getAsString());
        assertEquals(0, r.get("winner").getAsInt());
    }

    /** Ostinato: with kit contexts on, each fighter is told its side's kit as the match starts; off, it is told none. */
    @Test
    public void kitContextsNameEachFightersKitAndOffNamesNone() throws Exception {
        for (boolean on : new boolean[]{true, false}) {
            FakeAdmin admin = new FakeAdmin();
            List<FakeSeat> s = seats(2);
            HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("1v1"), 1, 1000, -60, 1000, 128, 3.0,
                    1500, 120_000, List.of(), tmp.getRoot().toPath().resolve("k" + on + ".jsonl"), 0, 0, List.of(
                    new HeadlessArena.SideKit("ranked:pot", List.of("give {p} diamond_sword")),
                    new HeadlessArena.SideKit("sword.diamond@iron", List.of("give {p} diamond_sword"))));
            HeadlessArena a = new HeadlessArena(c, admin, () -> new ArrayList<>(s));
            a.setKitContexts(on);
            a.step(0);
            a.step(1500);
            assertEquals("pvp B2", s.get(0).lines.get(s.get(0).lines.size() - 1));
            if (on) {
                assertEquals("match 1: side 0 has kit (0+1)%2", "sword.diamond@iron", s.get(0).kit);
                assertEquals("ranked:pot", s.get(1).kit);
            } else {
                assertNull(s.get(0).kit);
                assertNull(s.get(1).kit);
            }
        }
    }

    /**
     * Ostinato: with difficulty contexts, an explosive kit (crystals or anchors) tunes under the difficulty, alone or after
     * its kit's name; every other kit is labelled as before.
     */
    @Test
    public void explosiveKitsTuneUnderTheDifficulty() {
        HeadlessArena.SideKit crystal = new HeadlessArena.SideKit("ranked:crystal.lt", List.of(), java.util.Set.of("end_crystal", "obsidian"));
        HeadlessArena.SideKit anchor = new HeadlessArena.SideKit("anchors", List.of(), java.util.Set.of("minecraft:respawn_anchor"));
        HeadlessArena.SideKit pot = new HeadlessArena.SideKit("ranked:pot", List.of(), java.util.Set.of("diamond_sword", "splash_potion"));
        assertEquals("ranked:crystal.lt.hard", HeadlessArena.contextLabel(true, crystal, "hard"));
        assertEquals("hard", HeadlessArena.contextLabel(false, crystal, "hard"));
        assertEquals("anchors.easy", HeadlessArena.contextLabel(true, anchor, "easy"));
        assertEquals("ranked:pot", HeadlessArena.contextLabel(true, pot, "hard"));
        assertNull(HeadlessArena.contextLabel(false, pot, "hard"));
        assertEquals("ranked:crystal.lt", HeadlessArena.contextLabel(true, crystal, null));
        assertNull("off, as before", HeadlessArena.contextLabel(false, crystal, null));
    }

    @Test
    public void theArenaGivesAnExplosiveKitItsDifficulty() throws Exception {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(2);
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("1v1"), 1, 1000, -60, 1000, 128, 3.0,
                1500, 120_000, List.of(), tmp.getRoot().toPath().resolve("d.jsonl"), 0, 0, List.of(
                new HeadlessArena.SideKit("ranked:crystal.lt", List.of("give {p} end_crystal"), java.util.Set.of("end_crystal")),
                new HeadlessArena.SideKit("sword.diamond@iron", List.of("give {p} diamond_sword"), java.util.Set.of("diamond_sword"))));
        HeadlessArena a = new HeadlessArena(c, admin, () -> new ArrayList<>(s));
        a.setDifficultyTag("hard");
        a.step(0);
        a.step(1500);
        assertNull("match 1: side 0 has the sword kit", s.get(0).kit);
        assertEquals("hard", s.get(1).kit);
    }

    /** Ostinato: a plan's difficulty: easy, normal or hard; peaceful and nonsense are refused; contexts need one. */
    @Test
    public void thePlansDifficultyIsCheckedUpFront() {
        com.google.gson.JsonObject req = new com.google.gson.JsonObject();
        assertNull(AcademyRunner.difficulty(req));
        req.addProperty("difficulty", " Hard ");
        assertEquals("hard", AcademyRunner.difficulty(req));
        for (String bad : new String[]{"peaceful", "insane"}) {
            req.addProperty("difficulty", bad);
            try {
                AcademyRunner.difficulty(req);
                org.junit.Assert.fail(bad);
            } catch (IllegalArgumentException expected) {
            }
        }
        com.google.gson.JsonObject ctx = new com.google.gson.JsonObject();
        ctx.addProperty("difficultyContexts", true);
        try {
            AcademyRunner.difficulty(ctx);
            org.junit.Assert.fail("contexts without a difficulty");
        } catch (IllegalArgumentException expected) {
        }
    }

    /**
     * Ostinato: an A/B's side traits. Each side gets one entry, rotating with the match number as kits do, and the match
     * line says which side had which; without the plan key every fighter is given no traits.
     */
    @Test
    public void sideTraitsRotateByMatchAndAreRecorded() throws Exception {
        for (boolean on : new boolean[]{true, false}) {
            FakeAdmin admin = new FakeAdmin();
            List<FakeSeat> s = seats(2);
            Path results = tmp.getRoot().toPath().resolve("t" + on + ".jsonl");
            HeadlessArena a = arena("1v1", 1, 120_000, results, admin, s);
            if (on) a.setSideTraits(List.of(java.util.Set.of("aircrit"), java.util.Set.of()));
            a.step(0);
            a.step(1500);
            if (on) {
                assertEquals("match 1: side 0 gets entry (0+1)%2", java.util.Set.of(), s.get(0).traits);
                assertEquals(java.util.Set.of("aircrit"), s.get(1).traits);
            } else {
                assertEquals(java.util.Set.of(), s.get(0).traits);
                assertEquals(java.util.Set.of(), s.get(1).traits);
            }
            a.step(1500 + 120_000); // the time limit ends it
            String line = java.nio.file.Files.readAllLines(results).get(0);
            assertEquals(line, on, line.contains("\"traits\":[\"\",\"aircrit\"]"));
            assertEquals(line, on, line.contains("\"traits\""));
        }
    }

    /** Ostinato: model evaluation in team play: the whole of one side gets the model, the rest none; fair share 1/3. */
    @Test
    public void modelEvalGivesOneWholeSideTheModelAndJudgesItAgainstItsFairShare() throws Exception {
        FakeAdmin admin = new FakeAdmin();
        List<FakeSeat> s = seats(6);
        Path results = tmp.getRoot().toPath().resolve("r.jsonl");
        HeadlessArena a = arena("2v2v2", 1, 120_000, results, admin, s);
        Object model = new Object();
        a.setEvalModel(model);
        a.step(0);
        a.step(1500);
        int withModel = -1;
        for (int t = 0; t < 3; t++) {
            boolean b0 = s.get(2 * t).model == model, b1 = s.get(2 * t + 1).model == model;
            assertEquals("a side is all model or all heuristic", b0, b1);
            if (b0) {
                assertEquals("only one side", -1, withModel);
                withModel = t;
            }
        }
        assertTrue(withModel >= 0);
        // the model side wins: the other two sides die
        for (int t = 0; t < 3; t++) if (t != withModel) { s.get(2 * t).deaths++; s.get(2 * t + 1).deaths++; }
        a.step(1750);
        JsonObject e = a.statusJson().getAsJsonObject("modelEval");
        assertEquals(1, e.get("modelWins").getAsInt());
        assertEquals(1.0 / 3, e.get("fairShare").getAsDouble(), 1e-9);
        assertEquals(3.0, e.get("lift").getAsDouble(), 1e-9);
        assertFalse("no head-to-head test for three sides", e.has("llr"));
        assertEquals(withModel, JsonParser.parseString(Files.readAllLines(results).get(0)).getAsJsonObject().get("modelSide").getAsInt());
        for (FakeSeat x : s) assertEquals("the model is taken back when the match ends", null, x.model);
    }

    /** Ostinato: the sides of a big format must fit inside the walls. */
    @Test
    public void aFormatTooWideForTheWallsIsRefused() {
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("8x4"), 1, 0, -60, 0, 128, 3.0,
                1500, 120_000, HeadlessArena.Config.defaultKit(), null, 0, 8);
        assertThrows(IllegalArgumentException.class, () -> new HeadlessArena(c, new FakeAdmin(), List::of));
    }

    /** Ostinato: the kit check's reading of server replies, on Paper 26.3's own words (academy live run, negative control). */
    @Test
    public void adminRepliesThatMeanAFailedCommandAreErrors() {
        for (String bad : List.of("Unknown item 'minecraft:elytra_sword'\n...ar.8 with elytra_sword<--[HERE]",
                "minecraft:ender_pearl can only stack up to 16",
                "Can't find element 'minecraft:hotbar.9' in registry 'minecraft:slot_source'",
                "No entity was found")) {
            assertTrue(bad, HeadlessArena.adminError(bad));
        }
        for (String ok : List.of("Replaced 1 slot(s) on G1 with [Splash Potion of Healing]", "Teleported G1 to 1000.5, -60.0, 997.5",
                "Added 1 entity to team a1t0", "Successfully filled 124 block(s)", "No blocks were filled", "ok")) {
            assertFalse(ok, HeadlessArena.adminError(ok));
        }
    }

    /** A server whose mobs are alive until killed off by name. */
    static final class MobAdmin implements ArenaAdmin {
        final List<String> ran = new ArrayList<>();
        final java.util.Set<String> dead = new java.util.HashSet<>();

        public List<String> run(List<String> commands) {
            ran.addAll(commands);
            List<String> out = new ArrayList<>();
            for (String c : commands) {
                if (c.startsWith("execute if entity @e[name=")) {
                    String name = c.substring("execute if entity @e[name=".length(), c.length() - 1);
                    out.add(dead.contains(name) ? "Test failed" : "Test passed. Count: 1");
                } else {
                    out.add(c.startsWith("summon ") ? "Summoned new " + c : "ok");
                }
            }
            return out;
        }

        String mobName() {
            for (String c : ran) {
                int i = c.indexOf("CustomName:\"");
                if (c.startsWith("summon ") && i >= 0) return c.substring(i + 12, c.indexOf('"', i + 12));
            }
            return null;
        }
    }

    private static JsonObject lastResult(Path results) throws Exception {
        List<String> lines = Files.readAllLines(results);
        return JsonParser.parseString(lines.get(lines.size() - 1)).getAsJsonObject();
    }

    @Test
    public void pveSummonsANamedMobOppositeTheBotAndTheBotFightsIt() throws Exception {
        MobAdmin admin = new MobAdmin();
        List<FakeSeat> s = seats(1);
        Path results = tmp.getRoot().toPath().resolve("r.jsonl");
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("pve"), 1, 1000, -60, 1000, 128, 3.0,
                1500, 120_000, HeadlessArena.Config.defaultKit(), results, 0);
        HeadlessArena a = new HeadlessArena(c, admin, () -> new ArrayList<>(s));
        a.setMobs(List.of("zombie", "wolf"));
        a.step(0);
        assertTrue("the bot on one side", admin.ran.stream().anyMatch(x -> x.startsWith("tp B1 1000.500 -60 997.500")));
        String name = admin.mobName();
        assertEquals("m1x1000z1000", name);
        assertTrue("the mob on the other, kept and helmeted against the noon sun", admin.ran.stream().anyMatch(x ->
                x.startsWith("summon minecraft:zombie 1000.500 -60 1003.500 {CustomName:\"m1x1000z1000\",PersistenceRequired:1b")
                        && x.contains("leather_helmet")));
        a.step(1500);
        assertEquals("pvp mob " + name, s.get(0).last());
        a.step(1800);
        assertTrue("still fighting while the mob lives", a.statusJson().getAsJsonArray("active").size() == 1);
        admin.dead.add(name);
        a.step(2100);
        JsonObject r = lastResult(results);
        assertEquals("decided", r.get("result").getAsString());
        assertEquals("the bot won", 0, r.get("winner").getAsInt());
        assertEquals("zombie", r.get("mob").getAsString());
        assertFalse("a dead mob is not killed again", admin.ran.contains("kill @e[name=" + name + "]"));
        assertEquals("pvp stop", s.get(0).last());

        // the next match takes the next mob; a wolf does not burn
        a.step(2200);
        String wolf = "m2x1000z1000";
        assertTrue(admin.ran.stream().anyMatch(x -> x.startsWith("summon minecraft:wolf ") && x.contains(wolf) && !x.contains("helmet")));
        a.step(3700);
        assertEquals("pvp mob " + wolf, s.get(0).last());
        s.get(0).deaths++; // the wolf wins
        a.step(3800);
        r = lastResult(results);
        assertEquals("the mob won", 1, r.get("winner").getAsInt());
        assertTrue("the winner is cleared off the pad", admin.ran.contains("kill @e[name=" + wolf + "]"));
    }

    @Test
    public void pveTimesOutAndClearsTheMob() throws Exception {
        MobAdmin admin = new MobAdmin();
        List<FakeSeat> s = seats(1);
        Path results = tmp.getRoot().toPath().resolve("r.jsonl");
        HeadlessArena.Config c = new HeadlessArena.Config(HeadlessArena.Format.parse("pve"), 1, 1000, -60, 1000, 128, 3.0,
                1500, 10_000, HeadlessArena.Config.defaultKit(), results, 0);
        HeadlessArena a = new HeadlessArena(c, admin, () -> new ArrayList<>(s));
        a.step(0);
        a.step(1500);
        a.step(11_600);
        JsonObject r = lastResult(results);
        assertEquals("timeout", r.get("result").getAsString());
        assertEquals(-1, r.get("winner").getAsInt());
        assertTrue(admin.ran.contains("kill @e[name=m1x1000z1000]"));
    }

    @Test
    public void pveFormatAndHelpers() {
        HeadlessArena.Format f = HeadlessArena.Format.parse("PVE");
        assertTrue(f.mob());
        assertEquals(1, f.players());
        assertFalse("not a duel: no head-to-head pairing", f.duel());
        assertFalse(HeadlessArena.Format.parse("1v1").mob());
        assertThrows(IllegalArgumentException.class, () -> new HeadlessArena.Format("x", List.of(1)));
        assertTrue(HeadlessArena.mobGone("Test failed"));
        assertFalse(HeadlessArena.mobGone("Test passed. Count: 1"));
        assertFalse("no answer is not a death", HeadlessArena.mobGone(null));
        assertEquals("summon minecraft:iron_golem 1.500 64 -2.250 {CustomName:\"g\",PersistenceRequired:1b}",
                HeadlessArena.summon("iron_golem", "g", 1.5, 64, -2.25));
        assertTrue(HeadlessArena.summon("skeleton", "s", 0, 0, 0).contains("leather_helmet"));
        assertTrue(HeadlessArena.DEFAULT_MOBS.contains("wolf"));
        assertTrue(HeadlessArena.DEFAULT_MOBS.contains("zombie"));
        assertFalse("an enderman teleports off the pad", HeadlessArena.DEFAULT_MOBS.contains("enderman"));
    }
}

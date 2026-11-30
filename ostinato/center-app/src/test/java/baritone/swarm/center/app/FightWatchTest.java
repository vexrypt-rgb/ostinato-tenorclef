package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Ostinato: the Fights tab reads the combat-matrix scoreboard and does not invent flags. */
public class FightWatchTest {

    private static final String STATE = """
            {
             "fights": 13,
             "wins": 13,
             "losses": 0,
             "partials": 0,
             "stalls": 1,
             "grim": {},
             "flags": {
              "grim": {},
              "ncp": {},
              "spartan": {
               "gravity-simulation": 102,
               "kill-aura": 22,
               "criticals": 7
              },
              "lac": {}
             },
             "goal": 20000,
             "kit": "sharp5-prot4",
             "group": 1,
             "max_group": 3,
             "disabled": [],
             "attempts": 16
            }
            """;

    private static final String LOG = """
            11:21:50 READY training ok autotune spsa foes=3
            11:21:53 FIGHT n=1 wins=1 losses=0 partials=0 stalls=0 grim={} kit=iron group=1
            11:22:50 KICK HBotAc kit=iron-spear group=1
            11:22:03 FLAG HBotAc ac=spartan check=kill-aura n=1 fight=4 kit=gold group=1
            11:24:00 KICK foe FoeAc kit=sharp5-prot4 group=1
            """;

    @Test public void snapshotReadsScoreFlagsAndKicksSinceReady() throws Exception {
        Path dir = Files.createTempDirectory("fights");
        Files.writeString(dir.resolve("state.json"), STATE);
        Files.writeString(dir.resolve("matrix.log"), "10:00:00 KICK HBotAc old\n" + LOG);
        FightSnapshot s = FightSnapshot.read(dir, System.currentTimeMillis());
        assertEquals(FightSnapshot.Freshness.LIVE, s.freshness());
        assertFalse(s.parseFailed());
        assertEquals(13, s.fights());
        assertEquals(13, s.wins());
        assertEquals(0, s.losses());
        assertEquals(0, s.partials());
        assertEquals(1, s.stalls());
        assertEquals(20000, s.goal());
        assertEquals(1, s.group());
        assertEquals("sharp5-prot4", s.kit());
        assertTrue(s.flags("grim").isEmpty());
        assertTrue(s.flags("ncp").isEmpty());
        assertTrue(s.flags("lac").isEmpty());
        assertEquals(102, (int) s.flags("spartan").get("gravity-simulation"));
        assertEquals(22, (int) s.flags("spartan").get("kill-aura"));
        assertEquals(7, (int) s.flags("spartan").get("criticals"));
        assertEquals(1, s.hbotKicks());
        assertEquals(1, s.foeKicks());
        assertEquals("Training on · autotune SPSA", s.modeLine());
        assertTrue(s.recent().get(s.recent().size() - 1).contains("KICK foe"));
    }

    @Test public void missingFileWaitsAndAHalfWriteDoesNotThrow() throws Exception {
        Path dir = Files.createTempDirectory("fights-miss");
        FightSnapshot missing = FightSnapshot.read(dir, System.currentTimeMillis());
        assertEquals(FightSnapshot.Freshness.MISSING, missing.freshness());
        assertEquals(0, missing.fights());
        Files.writeString(dir.resolve("state.json"), "{ \"fights\": ");
        FightSnapshot torn = FightSnapshot.read(dir, System.currentTimeMillis());
        assertTrue(torn.parseFailed());
        assertEquals(FightSnapshot.Freshness.STALE, FightSnapshot.freshness(FightSnapshot.QUIET_MS));
        assertEquals(FightSnapshot.Freshness.QUIET, FightSnapshot.freshness(FightSnapshot.LIVE_MS));
    }

    @Test public void headerToggleShowsTheScoreboard() throws Exception {
        Path dir = Files.createTempDirectory("fights-ui");
        Files.writeString(dir.resolve("state.json"), STATE);
        Files.writeString(dir.resolve("matrix.log"), LOG);
        String previous = System.getProperty("ostinato.combatMatrix");
        System.setProperty("ostinato.combatMatrix", dir.toString());
        try {
            assertEquals(CenterLayout.FIGHTS, CenterLayout.parse("fights"));
            assertEquals("Fights", CenterLayout.FIGHTS.label());
            UiHarness ui = new UiHarness(new java.util.concurrent.atomic.AtomicLong(1_000_000),
                    baritone.swarm.center.app.fake.FakeSwarm.threeBots(() -> 1_000_000),
                    CenterTheme.DEFAULT_DARK, CenterLayout.WALL);
            ui.refresh();
            ui.click("header.layout.fights");
            assertEquals(CenterLayout.FIGHTS, ui.shell.shown());
            assertEquals("layout-fights", ui.sent().get(0).formId());
            assertEquals("13", ui.text("fights:fights"));
            assertEquals("20000", ui.text("fights:goal"));
            assertEquals("13", ui.text("fights:wins"));
            assertEquals("0", ui.text("fights:losses"));
            assertEquals("sharp5-prot4", ui.text("fights:kit"));
            assertEquals("1v1", ui.text("fights:group"));
            assertEquals("1", ui.text("fights:kicks"));
            assertEquals("1", ui.text("fights:foe-kicks"));
            assertEquals("clear", ui.text("fights:flag:grim"));
            assertEquals("clear", ui.text("fights:flag:ncp"));
            assertEquals("clear", ui.text("fights:flag:lac"));
            assertTrue(ui.text("fights:flag:spartan").contains("kill-aura 22"));
            assertTrue(ui.text("fights:fresh").startsWith("live"));
            assertTrue(ui.text("fights:mode").contains("autotune SPSA"));
            ui.screenshot("fights-dark");
        } finally {
            if (previous == null) {
                System.clearProperty("ostinato.combatMatrix");
            } else {
                System.setProperty("ostinato.combatMatrix", previous);
            }
        }
    }
}

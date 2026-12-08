package baritone.headless;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** Ostinato: the pvp command in the headless command grammar, including the client's "#pvp" spelling. */
public class HeadlessPvpCommandTest {

    @Test
    public void pvpTakesAPlayerNothingHostilesOrStop() {
        assertEquals(new HeadlessCommands.Parsed(HeadlessCommands.Kind.PVP, 0, 0, 0, "Foe", null), HeadlessCommands.parse("pvp Foe"));
        assertEquals("@players", HeadlessCommands.parse("pvp").text());
        assertEquals("@hostiles", HeadlessCommands.parse("pvp hostiles").text());
        assertEquals("@stop", HeadlessCommands.parse("pvp STOP").text());
        assertEquals("usage: pvp [name | hostiles | mob <name> | stop]", HeadlessCommands.parse("pvp a b").error());
    }

    @Test
    public void theClientsHashSpellingWorksAndOtherHashLinesAreStillComments() {
        assertEquals(new HeadlessCommands.Parsed(HeadlessCommands.Kind.PVP, 0, 0, 0, "Foe", null), HeadlessCommands.parse("#pvp Foe"));
        assertEquals("@players", HeadlessCommands.parse("  #PVP  ").text());
        assertNull("a comment is still a comment", HeadlessCommands.parse("# pvp Foe"));
        assertNull(HeadlessCommands.parse("#pvpfoe"));
        assertNull(HeadlessCommands.parse("#goto 1 2 3"));
    }

    @Test
    public void pvpMobTakesTheMobsName() {
        assertEquals("@mob:m3x1000z1000", HeadlessCommands.parse("pvp mob m3x1000z1000").text());
        assertEquals("@mob:Zed", HeadlessCommands.parse("#pvp MOB Zed").text());
        assertEquals("a player called mob", "mob", HeadlessCommands.parse("pvp mob").text());
    }
}

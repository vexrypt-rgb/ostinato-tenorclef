package adris.altoclef.swarm.survey;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SurveyCommandSpecTest {
    static SurveyCommandSpec.Request parse(String s) { return SurveyCommandSpec.parse(s.split("\\s+")); }

    @Test
    void bareSurveyUsesTheMarkedSelection() {
        SurveyCommandSpec.Request r = parse("survey");
        assertEquals(SurveyCommandSpec.Action.START, r.action());
        assertNull(r.corners());
    }

    @Test
    void cornersInAnyOrderAreAccepted() {
        SurveyCommandSpec.Request r = parse("survey 100 -50 -20 300");
        assertArrayEquals(new int[]{100, -50, -20, 300}, r.corners());
        SurveyArea a = SurveyArea.fromBlocks("OVERWORLD", r.corners()[0], r.corners()[1], r.corners()[2], r.corners()[3]);
        assertEquals(-20 >> 4, a.minCx());
        assertEquals(100 >> 4, a.maxCx());
        assertEquals(-50 >> 4, a.minCz());
        assertEquals(300 >> 4, a.maxCz());
    }

    @Test
    void statusAndStopTakeAnOptionalId() {
        assertEquals(SurveyCommandSpec.Action.STATUS, parse("survey status").action());
        assertEquals("sv2", parse("survey stop sv2").surveyId());
        assertNull(parse("survey stop").surveyId());
    }

    @Test
    void badInputIsRefusedWithUsage() {
        assertThrows(IllegalArgumentException.class, () -> parse("survey 1 2 3"));
        assertThrows(IllegalArgumentException.class, () -> parse("survey a b c d"));
        assertThrows(IllegalArgumentException.class, () -> parse("survey status a b"));
        assertThrows(IllegalArgumentException.class, () -> parse("survey mode random"));
        assertThrows(IllegalArgumentException.class, () -> parse("survey corridor 1 2 3"));
        assertThrows(IllegalArgumentException.class, () -> SurveyCommandSpec.parse(new String[]{"acquire"}));
    }

    @Test
    void corridorAndModeCommandsParseCleanly() {
        SurveyCommandSpec.Request sel = parse("survey corridor");
        assertEquals(SurveyCommandSpec.Action.CORRIDOR, sel.action());
        assertNull(sel.corners());
        assertEquals(8, sel.halfWidth());

        SurveyCommandSpec.Request line = parse("survey corridor 0 16 200 16 12");
        assertEquals(SurveyCommandSpec.Action.CORRIDOR, line.action());
        assertArrayEquals(new int[]{0, 16, 200, 16}, line.corners());
        assertEquals(12, line.halfWidth());

        SurveyCommandSpec.Request bid = parse("survey mode bidding");
        assertEquals(SurveyCommandSpec.Action.MODE, bid.action());
        assertEquals("bidding", bid.mode());

        SurveyCommandSpec.Request central = parse("survey mode central");
        assertEquals(SurveyCommandSpec.Action.MODE, central.action());
        assertEquals("central", central.mode());
    }
}

package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * Unit tests for {@link BrewRequestParser}: the @brew grammar and its upfront rejection of impossible requests.
 */
public class BrewRequestParserTest {

    private static List<String> words(String s) {
        return List.of(s.split(" "));
    }

    private static BrewRequest request(String s) {
        return BrewRequestParser.parseTokens(words(s)).request();
    }

    @Test
    void parsesOrdinaryHealingCommandsAndDefaults() {
        BrewRequestParser.ParsedCommand basic = BrewRequestParser.parseTokens(List.of("healing", "3"));
        Assertions.assertEquals(BrewRequestParser.Action.START, basic.action());
        Assertions.assertEquals("potion:healing", basic.request().orders().get(0).spec().key());
        Assertions.assertEquals(3, basic.request().orders().get(0).count());
        Assertions.assertFalse(basic.request().hasExplicitStandPos());

        BrewRequestParser.ParsedCommand withCoords = BrewRequestParser.parseTokens(
                List.of("potion{healing}", "3", "at", "10", "64", "-20", "radius=6"));
        Assertions.assertEquals(3, withCoords.request().totalCount());
        Assertions.assertTrue(withCoords.request().hasExplicitStandPos());
        Assertions.assertEquals(10, withCoords.request().standX());
        Assertions.assertEquals(64, withCoords.request().standY());
        Assertions.assertEquals(-20, withCoords.request().standZ());
        Assertions.assertEquals(6, withCoords.request().supplySearchRadius());

        BrewRequestParser.ParsedCommand natural = BrewRequestParser.parseTokens(List.of("ordinary", "healing"));
        Assertions.assertEquals(3, natural.request().totalCount(), "default batch is three");
        Assertions.assertEquals("potion:healing", natural.request().orders().get(0).spec().key());

        Assertions.assertEquals(BrewRequestParser.Action.STATUS, BrewRequestParser.parseTokens(List.of("status")).action());
        Assertions.assertEquals(BrewRequestParser.Action.STOP, BrewRequestParser.parseTokens(List.of("stop")).action());
    }

    @Test
    void parsesModifiedAndFormVariantsThatPhase41Refused() {
        Assertions.assertEquals("splash:healing", request("splash_healing 3").orders().get(0).spec().key());
        Assertions.assertEquals("lingering:healing", request("lingering_healing 3").orders().get(0).spec().key());
        Assertions.assertEquals("potion:strong_healing", request("strong_healing 3").orders().get(0).spec().key());
        Assertions.assertEquals("potion:swiftness", request("swiftness 3").orders().get(0).spec().key());
    }

    @Test
    void parsesTwoOrdersInOneRun() {
        BrewRequest r = request("splash healing II 3 + extended fire_resistance 3");
        Assertions.assertEquals(2, r.orders().size());
        Assertions.assertEquals("splash:strong_healing", r.orders().get(0).spec().key());
        Assertions.assertEquals("potion:long_fire_resistance", r.orders().get(1).spec().key());
        Assertions.assertEquals(6, r.totalCount());

        BrewRequest spoken = request("Splash Potion of Healing II x3 and Fire Resistance 8:00 3 at 1 2 3");
        Assertions.assertEquals(List.of("splash:strong_healing", "potion:long_fire_resistance"),
                spoken.orders().stream().map(o -> o.spec().key()).toList());
        Assertions.assertEquals(List.of(3, 3), spoken.orders().stream().map(BrewOrder::count).toList());
        Assertions.assertTrue(spoken.hasExplicitStandPos());
    }

    @Test
    void aBareNumberIsAlwaysACountNeverATier() {
        BrewRequest r = request("healing 2");
        Assertions.assertEquals("potion:healing", r.orders().get(0).spec().key());
        Assertions.assertEquals(2, r.orders().get(0).count());
    }

    @Test
    void acquireIsAnOptInFlagAndIsKeptOnTheRequest() {
        Assertions.assertFalse(request("healing 3").acquire(), "off by default: nothing is gathered unless asked");
        BrewRequest r = request("splash healing II 3 acquire at 1 2 3 radius=5");
        Assertions.assertTrue(r.acquire());
        Assertions.assertEquals(5, r.supplySearchRadius());
        Assertions.assertEquals(3, r.totalCount());
        Assertions.assertTrue(request("healing gather").acquire());
        Assertions.assertNotEquals(request("healing 3"), request("healing 3 acquire"));
        Assertions.assertTrue(r.withAcquire(false).equals(r.withAcquire(false)) && !r.withAcquire(false).acquire());
    }

    @Test
    void totalMeansEndUpHoldingNotMakeMore() {
        BrewOrder o = request("splash healing II total=6").orders().get(0);
        Assertions.assertTrue(o.absolute());
        Assertions.assertEquals(6, o.count());
        Assertions.assertFalse(request("splash healing II 6").orders().get(0).absolute());
    }

    @Test
    void rejectsInvalidRequestsBeforeAnythingCouldStart() {
        for (String bad : List.of(
                "extended strong healing 3",
                "strong extended swiftness 3",
                "extended healing 3",
                "strong fire resistance 3",
                "splash luck 3",
                "water 3",
                "healing 0",
                "healing 3 5",
                "splash healing II 3 + extended strong swiftness 3",
                "splash healing II 3 + splash healing II 3",
                "fnord 3",
                "3")) {
            Assertions.assertThrows(IllegalArgumentException.class, () -> request(bad), bad);
        }
    }

    @Test
    void rejectionNamesTheRuleThatWasBroken() {
        BrewValidationException e = Assertions.assertThrows(BrewValidationException.class, () -> request("extended strong healing 3"));
        Assertions.assertEquals(BrewValidationException.Code.EXTENDED_AND_STRONG, e.code());
        Assertions.assertTrue(e.getMessage().contains("redstone") && e.getMessage().contains("glowstone"), e.getMessage());
    }
}

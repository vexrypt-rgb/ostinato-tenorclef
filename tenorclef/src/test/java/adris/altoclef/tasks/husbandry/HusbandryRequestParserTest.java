package adris.altoclef.tasks.husbandry;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HusbandryRequestParserTest {

    @Test
    void parsesStandardGrowFormsAcrossAllFarmSpecies() {
        var p1 = HusbandryRequestParser.parseTokens(List.of("cows", "6"));
        assertEquals(HusbandryRequestParser.Action.START, p1.action());
        assertEquals("cow", p1.request().species());
        assertEquals(AnimalSpecies.COW, p1.request().animalSpecies());
        assertEquals(HusbandryRequest.Mode.GROW, p1.request().mode());
        assertEquals(6, p1.request().targetCount());
        assertFalse(p1.request().hasExplicitSeedPos());
        assertFalse(p1.request().hasExplicitBox());

        var p2 = HusbandryRequestParser.parseTokens(List.of("cow", "to", "6"));
        assertEquals(p1.request(), p2.request());

        var p3 = HusbandryRequestParser.parseTokens(List.of("6"));
        assertEquals(p1.request(), p3.request());

        var sheep = HusbandryRequestParser.parseTokens(List.of("sheep", "6"));
        assertEquals(AnimalSpecies.SHEEP, sheep.request().animalSpecies());
        assertEquals(6, sheep.request().targetCount());

        var pigs = HusbandryRequestParser.parseTokens(List.of("pigs", "4"));
        assertEquals(AnimalSpecies.PIG, pigs.request().animalSpecies());
        assertEquals(4, pigs.request().targetCount());

        var chickens = HusbandryRequestParser.parseTokens(List.of("chickens", "8"));
        assertEquals(AnimalSpecies.CHICKEN, chickens.request().animalSpecies());
        assertEquals(8, chickens.request().targetCount());
    }

    @Test
    void parsesMaintainCullLeadAndTemptModes() {
        var maintain = HusbandryRequestParser.parseTokens(
                List.of("maintain", "sheep", "6", "floor", "4", "lead", "2", "at", "10", "64", "20"));
        assertEquals(HusbandryRequest.Mode.MAINTAIN, maintain.request().mode());
        assertEquals(AnimalSpecies.SHEEP, maintain.request().animalSpecies());
        assertEquals(6, maintain.request().cullCap());
        assertEquals(4, maintain.request().minFloor());
        assertTrue(maintain.request().cullEnabled());
        assertEquals(2, maintain.request().transportCount());
        assertEquals(HusbandryRequest.TransportMode.LEAD_ONLY, maintain.request().transportMode());
        assertTrue(maintain.request().hasExplicitSeedPos());

        var cull = HusbandryRequestParser.parseTokens(List.of("cull", "cows", "6"));
        assertEquals(HusbandryRequest.Mode.CULL, cull.request().mode());
        assertEquals(6, cull.request().cullCap());
        assertEquals(6, cull.request().minFloor());
        assertTrue(cull.request().cullEnabled());

        var lead = HusbandryRequestParser.parseTokens(List.of("lead", "sheep", "2"));
        assertEquals(HusbandryRequest.Mode.TRANSPORT, lead.request().mode());
        assertEquals(AnimalSpecies.SHEEP, lead.request().animalSpecies());
        assertEquals(2, lead.request().transportCount());
        assertEquals(HusbandryRequest.TransportMode.LEAD_ONLY, lead.request().transportMode());

        var tempt = HusbandryRequestParser.parseTokens(List.of("tempt", "pigs", "2"));
        assertEquals(HusbandryRequest.Mode.TRANSPORT, tempt.request().mode());
        assertEquals(AnimalSpecies.PIG, tempt.request().animalSpecies());
        assertEquals(HusbandryRequest.TransportMode.TEMPT_ONLY, tempt.request().transportMode());
    }

    @Test
    void parsesExplicitSeedAndBox() {
        var atCmd = HusbandryRequestParser.parseTokens(List.of("cows", "6", "at", "10", "64", "-20"));
        assertTrue(atCmd.request().hasExplicitSeedPos());
        assertEquals(10, atCmd.request().seedX());
        assertEquals(64, atCmd.request().seedY());
        assertEquals(-20, atCmd.request().seedZ());

        var boxCmd = HusbandryRequestParser.parseTokens(List.of("cows", "6", "box", "5", "64", "8", "1", "64", "2"));
        assertTrue(boxCmd.request().hasExplicitBox());
        assertEquals(1, boxCmd.request().minX());
        assertEquals(5, boxCmd.request().maxX());
        assertEquals(2, boxCmd.request().minZ());
        assertEquals(8, boxCmd.request().maxZ());
    }

    @Test
    void parsesStatusAndStop() {
        assertEquals(HusbandryRequestParser.Action.STATUS,
                HusbandryRequestParser.parseTokens(List.of("status")).action());
        assertEquals(HusbandryRequestParser.Action.STOP,
                HusbandryRequestParser.parseTokens(List.of("stop")).action());
        assertEquals(HusbandryRequestParser.Action.STOP,
                HusbandryRequestParser.parseTokens(List.of("cancel")).action());
    }

    @Test
    void rejectsUnsupportedSpeciesInvalidCountsAndUnsafeFloors() {
        assertThrows(IllegalArgumentException.class,
                () -> HusbandryRequestParser.parseTokens(List.of("wolves", "6")));
        assertThrows(IllegalArgumentException.class,
                () -> HusbandryRequestParser.parseTokens(List.of("cows", "0")));
        assertThrows(IllegalArgumentException.class,
                () -> HusbandryRequestParser.parseTokens(List.of("cows", "-2")));
        assertThrows(IllegalArgumentException.class,
                () -> HusbandryRequestParser.parseTokens(List.of("cull", "cows", "6", "floor", "1")));
        assertThrows(IllegalArgumentException.class,
                () -> HusbandryRequestParser.parseTokens(List.of("cull", "cows", "1")));
        assertThrows(IllegalArgumentException.class,
                () -> HusbandryRequestParser.parseTokens(List.of()));
    }

    @Test
    void parsesRanchCommandsAndRejectsBadInputs() {
        var addSheep = RanchCommandParser.parseTokens(
                List.of("add", "sheep", "6", "lead", "2", "at", "10", "64", "20"));
        assertEquals(RanchCommandParser.Action.ADD_PEN, addSheep.action());
        assertEquals(AnimalSpecies.SHEEP, addSheep.penSpec().species());
        assertEquals(6, addSheep.penSpec().cullCap());
        assertEquals(2, addSheep.penSpec().leadCount());
        assertTrue(addSheep.penSpec().cullEnabled());

        var start = RanchCommandParser.parseTokens(List.of("start", "interval", "30", "chest", "1", "64", "2"));
        assertEquals(RanchCommandParser.Action.START, start.action());
        assertEquals(30, start.startSpec().intervalSec());
        assertTrue(start.startSpec().hasChest());
        assertEquals(1, start.startSpec().chestX());

        assertEquals(RanchCommandParser.Action.CYCLE, RanchCommandParser.parseTokens(List.of("cycle")).action());
        assertEquals(RanchCommandParser.Action.STATUS, RanchCommandParser.parseTokens(List.of("status")).action());
        assertEquals(RanchCommandParser.Action.STOP, RanchCommandParser.parseTokens(List.of("stop")).action());
        assertEquals(RanchCommandParser.Action.CLEAR, RanchCommandParser.parseTokens(List.of("clear")).action());

        assertThrows(IllegalArgumentException.class,
                () -> RanchCommandParser.parseTokens(List.of("start", "interval", "2")));
        assertThrows(IllegalArgumentException.class,
                () -> RanchCommandParser.parseTokens(List.of("add", "sheep", "6", "floor", "1")));
        assertThrows(IllegalArgumentException.class,
                () -> RanchCommandParser.parseTokens(List.of("unknown")));
    }
}

package adris.altoclef.competition;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DiplomacyAndLockoutTest {

    @Test
    void allThreeFactionsStartFriendlyAndLockoutAdvancementsExclusively() {
        List<String> manifest = List.of("oak_log", "cobblestone", "iron_ingot", "copper_ingot", "birch_log", "diamond", "dragon_egg");
        FactionCompetitionCoordinator coord = new FactionCompetitionCoordinator(manifest, 154, 64, 42L, (x, z, fb) -> 64);
        long now = 10_000L;

        // All 3 factions start friendly — zero PvP unlocked initially
        assertFalse(coord.diplomacy().canAttack("Crimson_1", "crimson", "Cobalt_1", "cobalt", false, now));
        assertFalse(coord.diplomacy().canAttack("Crimson_1", "crimson", "Guild_1", "guild", false, now));
        assertFalse(coord.diplomacy().canAttack("Cobalt_1", "cobalt", "Guild_1", "guild", false, now));
        assertEquals(2, coord.diplomacy().nonHostileTeamsFor("crimson", now).size());

        // First faction claims vanilla advancement lockout; second faction is locked out
        coord.updateBotState("Guild_4", "guild", 'o', 20, 64, 20, 20, 0, 1,
                Map.of("oak_log", 2), Map.of("story/mine_stone", "TASK|Stone Age", "story/enter_the_nether", "GOAL|We Need to Go Deeper"),
                false, false, false, "exploring", now);
        coord.updateBotState("Crimson_1", "crimson", 'o', -100, 64, 0, 20, 0, 1,
                Map.of("birch_log", 2), Map.of("story/mine_stone", "TASK|Stone Age", "end/kill_dragon", "CHALLENGE|Free the End"),
                false, false, false, "speedrun", now + 1000L);

        assertEquals(17, coord.lockouts().bonusPointsFor("guild")); // +5 Task +12 Goal
        assertEquals(25, coord.lockouts().bonusPointsFor("crimson")); // story/mine_stone locked out; only +25 Challenge!
        assertEquals(0, coord.lockouts().bonusPointsFor("cobalt"));
        assertEquals(18, coord.weightedScore("guild")); // 1 item + 17 lockout
        assertEquals(26, coord.weightedScore("crimson")); // 1 item + 25 lockout
    }

    @Test
    void barteringCurrencyAndThirdPartyMediationWorkCleanly() {
        DiplomacyAndTradeEngine eng = new DiplomacyAndTradeEngine(77L);
        List<String> manifest = List.of("oak_log", "birch_log", "copper_ingot", "iron_ingot", "gold_ingot", "emerald", "diamond");
        TeamChecklistBoard crBoard = new TeamChecklistBoard("crimson", manifest, 10);
        TeamChecklistBoard cbBoard = new TeamChecklistBoard("cobalt", manifest, 10);
        crBoard.markCollected("oak_log", "Crimson_1", 1000L);
        cbBoard.markCollected("birch_log", "Cobalt_1", 1000L);

        // Currency valuation check
        assertEquals(1, DiplomacyAndTradeEngine.currencyValueG("copper_ingot"));
        assertEquals(3, DiplomacyAndTradeEngine.currencyValueG("iron_ingot"));
        assertEquals(6, DiplomacyAndTradeEngine.currencyValueG("gold_ingot"));
        assertEquals(10, DiplomacyAndTradeEngine.currencyValueG("emerald"));
        assertEquals(25, DiplomacyAndTradeEngine.currencyValueG("diamond"));

        // Direct unique barter between friendly bots
        DiplomacyAndTradeEngine.TradeSession ts = eng.tryStartTrade(
                "Crimson_1", "crimson", 0, 64, 0, Map.of("oak_log", 2), crBoard,
                "Cobalt_1", "cobalt", 10, 64, 0, Map.of("birch_log", 2), cbBoard, 2000L);
        assertNotNull(ts);
        int relBefore = eng.factionRelation("crimson", "cobalt");
        eng.markTradeDrop(ts, "Crimson_1", 3000L);
        eng.markTradeDrop(ts, "Cobalt_1", 3500L);
        assertEquals(DiplomacyAndTradeEngine.TradeState.COMPLETED, ts.state);
        assertEquals(1, eng.completedTrades());
        assertTrue(eng.factionRelation("crimson", "cobalt") > relBefore);

        // Escalate Crimson vs Cobalt into War while Guild stays Friendly -> Third-Party Mediation fires!
        eng.setFactionRelation("crimson", "cobalt", -65);
        assertTrue(eng.canAttack("Crimson_1", "crimson", "Cobalt_1", "cobalt", false, 5000L));
        DiplomacyAndTradeEngine.MediationSession med = eng.evaluateThirdPartyMediation(
                Map.of("crimson", List.of("Crimson_1"), "cobalt", List.of("Cobalt_1"), "guild", List.of("Guild_1")),
                Map.of("crimson", 40, "cobalt", 38, "guild", 30),
                false, 0, 64, 0, 6000L);
        assertNotNull(med);
        assertEquals("guild", med.mediatorFaction);
        if (med.accepted) {
            assertTrue(eng.isTruceActive("crimson", "cobalt", 7000L));
            assertFalse(eng.canAttack("Crimson_1", "crimson", "Cobalt_1", "cobalt", false, 7000L));
        }
    }
}

package adris.altoclef.competition;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

public class FactionCompetitionTest {

    @Test
    public void independentStrategistsDivergeAndPivotOnEvents() {
        List<String> manifest = List.of("oak_log", "cobblestone", "iron_ingot", "diamond",
                "blaze_rod", "ender_eye", "end_stone", "elytra", "dragon_egg", "purpur_block");
        FactionCompetitionCoordinator coord = new FactionCompetitionCoordinator(
                manifest, 100, 64, 424242L, (x, z, fb) -> 64);

        // Register 8 Crimson + 8 Cobalt + 6 Guild bots
        for (int i = 1; i <= 8; i++) {
            coord.registerOrGetBot("Crimson_" + i, "crimson");
            coord.registerOrGetBot("Cobalt_" + i, "cobalt");
        }
        for (int i = 1; i <= 6; i++) {
            coord.registerOrGetBot("Guild_" + i, "guild");
        }

        // Temperaments must be distinct archetypes
        assertNotEquals(
                coord.strategistFor("crimson").temperament().archetype(),
                coord.strategistFor("cobalt").temperament().archetype());

        long t = 10_000L;
        // Crimson_1 picks up Dragon Egg in The End -> Cobalt must pivot to COUNTER_MANHUNT!
        coord.updateBotState("Crimson_1", "crimson", 'e', 2, 65, 2, 20, 0, 3,
                Set.of("dragon_egg", "end_stone"), true, true, false, "Carrying Egg", t);
        assertEquals(FactionCompetitionCoordinator.EggStatus.CARRIED, coord.eggStatus());
        assertEquals("Crimson_1", coord.eggHolderBot());
        assertEquals(TeamStrategist.Posture.COUNTER_MANHUNT, coord.strategistFor("cobalt").currentPosture());
        // Carrying Egg does NOT yet award the 100-pt bonus!
        assertEquals(1, coord.weightedScore("crimson")); // only end_stone counts so far

        // Cobalt_2 kills Crimson_1 in transit -> Egg drops and Cobalt gets a PvP kill!
        coord.updateBotState("Cobalt_2", "cobalt", 'e', 4, 65, 2, 20, 0, 3,
                Set.of("diamond_sword"), false, true, true, "PvP", t + 1000);
        coord.updateBotState("Crimson_1", "crimson", 'e', 2, 65, 2, 0, 1, 3,
                Set.of(), true, true, false, "dead", t + 1500);
        assertEquals(FactionCompetitionCoordinator.EggStatus.DROPPED, coord.eggStatus());

        // Cobalt_2 picks up the dropped Egg and brings it to Cobalt's Home Pedestal (+100, 64, 0)!
        coord.updateBotState("Cobalt_2", "cobalt", 'o', 100, 65, 0, 20, 0, 3,
                Set.of("dragon_egg", "elytra"), true, true, false, "Securing Egg", t + 5000);
        assertEquals(FactionCompetitionCoordinator.EggStatus.SECURED, coord.eggStatus());
        assertEquals("cobalt", coord.eggSecuredFaction());
        // Score = 1 (elytra) + 100 (Dragon Egg secured in Vault) = 101
        assertEquals(101, coord.weightedScore("cobalt"));
        assertTrue(coord.milestonesFor("cobalt").eggCaptured);
        assertTrue(coord.milestonesFor("cobalt").elytraLooted);

        // Guild planner has 6 distinct Medieval Citadel structures with Deepslate/Stone/Spruce/Copper/Lanterns
        assertEquals(6, coord.guildPlanner().structures().size());
        assertTrue(ArchitectsGuildPlanner.isInsideSanctuary(0, 0));
        assertFalse(ArchitectsGuildPlanner.isInsideSanctuary(-100, 0));
        assertFalse(ArchitectsGuildPlanner.isInsideSanctuary(100, 0));

        // JSON telemetry contains both teams, Dragon Egg, strategy, and guild
        String json = coord.toCompetitionTelemetryJson();
        assertTrue(json.contains("\"dragonEggWeight\":100"));
        assertTrue(json.contains("\"securedBy\":\"cobalt\""));
        assertTrue(json.contains("\"Citadel Clocktower\""));
    }

    @Test
    public void checklistLeasesPreventDuplicatesAndApplyBackoff() {
        TeamChecklistBoard board = new TeamChecklistBoard("crimson",
                List.of("oak_log", "cobblestone", "iron_ingot", "dragon_egg"), 120);
        long now = 1000L;
        String c1 = board.claimNext("Crimson_1", null, now);
        String c2 = board.claimNext("Crimson_2", null, now);
        assertEquals("oak_log", c1);
        assertEquals("cobblestone", c2);

        // Release oak_log with backoff -> next claim skips oak_log and grabs iron_ingot (never dragon_egg)
        board.releaseWithBackoff("oak_log", "Crimson_1", now + 100);
        String c3 = board.claimNext("Crimson_1", null, now + 200);
        assertEquals("iron_ingot", c3);
        assertNull(board.claimNext("Crimson_3", null, now + 200));
    }
}

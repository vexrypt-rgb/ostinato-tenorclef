package baritone.training.race;

import baritone.api.competition.SurvivalManifest;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class SurvivalObtainableCatalogTest {

    @Test
    public void registryManifestCoversAllDimensionsAndExcludesUnobtainables() {
        SurvivalManifest manifest = SurvivalObtainableCatalog.fromRegistry();
        assertTrue("MC 26.3 survival manifest should have > 1000 items, got " + manifest.totalItems(),
                manifest.totalItems() > 1000);

        // Every required End item must be present
        for (String endItem : SurvivalManifest.REQUIRED_END_ITEMS) {
            assertTrue("Missing required End item: " + endItem, manifest.contains(endItem));
            assertEquals("Expected THE_END domain for " + endItem,
                    SurvivalManifest.Domain.THE_END, manifest.domainOf(endItem));
        }
        // All 16 dyed shulker boxes
        for (String color : List.of("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
                "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black")) {
            assertTrue("Missing dyed shulker box: " + color, manifest.contains(color + "_shulker_box"));
        }
        // Every required Nether item must be present
        for (String netherItem : SurvivalManifest.REQUIRED_NETHER_ITEMS) {
            assertTrue("Missing required Nether item: " + netherItem, manifest.contains(netherItem));
        }
        // Every required Silk/Shears item must be present
        for (String silkItem : SurvivalManifest.REQUIRED_SILK_SHEARS_ITEMS) {
            assertTrue("Missing required Silk/Shears item: " + silkItem, manifest.contains(silkItem));
        }

        // Creative / unobtainable IDs must be strictly excluded
        for (String unobtainable : List.of("bedrock", "barrier", "command_block", "chain_command_block",
                "repeating_command_block", "spawner", "trial_spawner", "vault", "debug_stick",
                "structure_block", "jigsaw", "light", "end_portal_frame", "reinforced_deepslate",
                "zombie_spawn_egg", "creeper_spawn_egg", "infested_stone")) {
            assertFalse("Unobtainable leaked into manifest: " + unobtainable, manifest.contains(unobtainable));
        }
    }

    @Test
    public void dragonEggWeightIsTenPercentAndRequiresVaultCapture() {
        SurvivalManifest manifest = SurvivalObtainableCatalog.fromRegistry();
        int expectedWeight = (int) Math.round(manifest.totalItems() * 0.10);
        assertEquals(expectedWeight, manifest.dragonEggWeight());
        assertEquals(expectedWeight, manifest.itemWeight(SurvivalManifest.DRAGON_EGG_ID));
        assertEquals(1, manifest.itemWeight("diamond"));

        // Carrying dragon_egg in collected set WITHOUT securing it in the vault gives 0 Dragon Egg bonus
        Set<String> items = Set.of("oak_log", "diamond", "elytra", "dragon_egg");
        assertEquals(3, manifest.computeScore(items, false));
        // Securing it in the team vault awards the full 10% weight!
        assertEquals(3 + expectedWeight, manifest.computeScore(items, true));
    }
}

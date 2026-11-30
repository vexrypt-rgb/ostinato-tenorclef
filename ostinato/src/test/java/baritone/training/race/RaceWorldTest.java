package baritone.training.race;

// Ostinato: the fixed-seed race layouts credit their steps without a client or a registry scan.

import baritone.training.RaceWorldScript;
import baritone.training.TrainingWorld;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RaceWorldTest {

    @Test
    public void seedNamesResolveToLayouts() {
        assertEquals("collect-yard", TrainingWorld.circuitForSeed("71006"));
        assertEquals("enchant-race", TrainingWorld.circuitForSeed("71007"));
        assertEquals("netherite-race", TrainingWorld.circuitForSeed("71008"));
        assertEquals("interact-race", TrainingWorld.circuitForSeed("71009"));
    }

    @Test
    public void enchantLayoutCreditsAllFiveSteps() {
        RaceWorldScript.Outcome out = RaceWorldScript.run(RaceWorldScript.ENCHANT);
        assertEquals("steps " + out.steps, 5, out.size());
        assertEquals(0, out.failures);
        assertTrue(out.steps.contains("enchant.enchanting_table"));
        assertTrue(out.steps.contains("enchant.bookshelves"));
        assertTrue(out.steps.contains("enchant.lapis"));
        assertTrue(out.steps.contains("enchant.levels"));
        assertTrue(out.steps.contains("enchant.enchant"));
    }

    @Test
    public void netheriteLayoutCreditsAllFiveSteps() {
        RaceWorldScript.Outcome out = RaceWorldScript.run(RaceWorldScript.NETHERITE);
        assertEquals("steps " + out.steps, 5, out.size());
        assertEquals(0, out.failures);
        assertTrue(out.steps.contains("netherite.ancient_debris"));
        assertTrue(out.steps.contains("netherite.netherite_scrap"));
        assertTrue(out.steps.contains("netherite.netherite_ingot"));
        assertTrue(out.steps.contains("netherite.netherite_upgrade_smithing_template"));
        assertTrue(out.steps.contains("netherite.upgrade"));
    }

    @Test
    public void interactionLayoutCreditsPlaceBreakUseForEveryFamily() {
        RaceWorldScript.Outcome out = RaceWorldScript.run(RaceWorldScript.INTERACT);
        assertEquals("steps " + out.steps, 21, out.size());
        assertEquals(0, out.failures);
        for (String family : RaceStages.INTERACT_FAMILIES) {
            for (String action : RaceStages.INTERACT_ACTIONS) {
                assertTrue(family + "." + action, out.steps.contains("interact." + family + "." + action));
            }
        }
    }

    @Test
    public void checklistStagesAcceptTheLayoutSteps() {
        RaceProgress progress = RaceProgress.start(CollectableCatalog.of(java.util.List.of(), java.util.List.of()));
        RaceWorldScript.Outcome out = RaceWorldScript.run(RaceWorldScript.NETHERITE);
        out.steps.forEach(token -> {
            int dot = token.indexOf('.');
            progress.complete(token.substring(0, dot), token.substring(dot + 1));
        });
        assertEquals(5, progress.score().stage(RaceStages.NETHERITE).collected);
    }
}

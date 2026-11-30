package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static adris.altoclef.tasks.brewing.BrewHarness.bottle;
import static adris.altoclef.tasks.brewing.BrewHarness.item;
import static adris.altoclef.tasks.brewing.BrewHarness.state;

/** Every finished cycle is read back from the stand: the timer ending never counts as success. */
public class StageVerifierTest {

    private static final BrewingGraph G = BrewingGraph.vanilla();

    private static BrewingStandSnapshot stand(List<BrewItemSnapshot> bottles, BrewItemSnapshot ingredient, int brewTicks) {
        return BrewHarness.stand(bottles, ingredient, null, 19, brewTicks, List.of());
    }

    private static List<BrewItemSnapshot> three(String key) {
        return List.of(bottle(state(key)), bottle(state(key)), bottle(state(key)));
    }

    @Test
    void verifiesEveryBottleBecamePreciselyTheRecipeOutput() {
        StageVerifier v = new StageVerifier(G);
        BrewingStandSnapshot loading = stand(three("potion:healing"), BrewItemSnapshot.EMPTY, 0);
        v.begin(loading, "minecraft:glowstone_dust");
        Assertions.assertInstanceOf(StageVerifier.Pending.class, v.check(loading), "reagent not seen in the slot yet");

        BrewingStandSnapshot brewing = stand(three("potion:healing"), item("minecraft:glowstone_dust", 1), 200);
        Assertions.assertInstanceOf(StageVerifier.Pending.class, v.check(brewing));
        Assertions.assertEquals(StageVerifier.Phase.BREWING, v.phase());

        BrewingStandSnapshot done = stand(three("potion:strong_healing"), BrewItemSnapshot.EMPTY, 0);
        StageVerifier.Result r = v.check(done);
        StageVerifier.Verified ok = Assertions.assertInstanceOf(StageVerifier.Verified.class, r);
        Assertions.assertEquals(3, ok.bottles());
        Assertions.assertEquals(StageVerifier.Phase.IDLE, v.phase());
    }

    @Test
    void anUnsyncedClickIsNeverMistakenForAFinishedBrew() {
        StageVerifier v = new StageVerifier(G);
        BrewingStandSnapshot before = stand(three("potion:healing"), BrewItemSnapshot.EMPTY, 0);
        v.begin(before, "minecraft:glowstone_dust");
        // The screen still shows the pre-click stand: empty slot, not brewing. That is not "done".
        for (int i = 0; i < 5; i++) {
            Assertions.assertInstanceOf(StageVerifier.Pending.class, v.check(before));
        }
        Assertions.assertEquals(StageVerifier.Phase.LOADING, v.phase());
    }

    @Test
    void aWrongFormOrPotionAfterTheTimerIsAMismatchNamingTheComponents() {
        StageVerifier v = new StageVerifier(G);
        BrewingStandSnapshot start = stand(three("potion:healing"), BrewItemSnapshot.EMPTY, 0);
        v.begin(start, "minecraft:gunpowder");
        v.check(stand(three("potion:healing"), item("minecraft:gunpowder", 1), 100));
        // Timer elapsed, reagent consumed, but the bottles are still drinkable: the stage did not happen.
        StageVerifier.Result r = v.check(stand(three("potion:healing"), BrewItemSnapshot.EMPTY, 0));
        StageVerifier.Mismatch m = Assertions.assertInstanceOf(StageVerifier.Mismatch.class, r);
        Assertions.assertTrue(m.detail().contains("splash_potion[minecraft:healing]"), m.detail());
        Assertions.assertTrue(m.detail().contains("found minecraft:potion[minecraft:healing]"), m.detail());
    }

    @Test
    void bottlesWithoutARecipeForTheReagentMustStayUnchanged() {
        StageVerifier v = new StageVerifier(G);
        // water + awkward in the stand; wart turns only the water.
        List<BrewItemSnapshot> mixed = List.of(bottle(state("potion:water")), bottle(state("potion:awkward")));
        v.begin(stand(mixed, BrewItemSnapshot.EMPTY, 0), "minecraft:nether_wart");
        v.check(stand(mixed, item("minecraft:nether_wart", 1), 100));
        StageVerifier.Result ok = v.check(stand(List.of(bottle(state("potion:awkward")), bottle(state("potion:awkward"))), BrewItemSnapshot.EMPTY, 0));
        Assertions.assertInstanceOf(StageVerifier.Verified.class, ok);
    }

    @Test
    void dragonsBreathFinishesWhenTheGlassBottleRemainderAppears() {
        StageVerifier v = new StageVerifier(G);
        BrewingStandSnapshot start = stand(three("splash:long_swiftness"), BrewItemSnapshot.EMPTY, 0);
        v.begin(start, "minecraft:dragon_breath");
        v.check(stand(three("splash:long_swiftness"), item("minecraft:dragon_breath", 1), 100));
        Assertions.assertInstanceOf(StageVerifier.Pending.class,
                v.check(stand(three("splash:long_swiftness"), item("minecraft:dragon_breath", 1), 5)));
        // Done: the reagent is gone, its glass bottle sits in the slot, and every bottle is now lingering.
        StageVerifier.Result r = v.check(stand(three("lingering:long_swiftness"), item("minecraft:glass_bottle", 1), 0));
        Assertions.assertInstanceOf(StageVerifier.Verified.class, r, String.valueOf(r));
    }

    @Test
    void aTakenBottleIsAMismatchToo() {
        StageVerifier v = new StageVerifier(G);
        BrewingStandSnapshot start = stand(three("potion:awkward"), BrewItemSnapshot.EMPTY, 0);
        v.begin(start, "minecraft:glistering_melon_slice");
        v.check(stand(three("potion:awkward"), item("minecraft:glistering_melon_slice", 1), 100));
        StageVerifier.Result r = v.check(stand(List.of(bottle(state("potion:healing")), bottle(state("potion:healing"))), BrewItemSnapshot.EMPTY, 0));
        Assertions.assertInstanceOf(StageVerifier.Mismatch.class, r);
    }
}

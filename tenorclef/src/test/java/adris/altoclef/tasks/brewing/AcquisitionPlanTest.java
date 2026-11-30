package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

/** What gets acquired, in what order, and that it is always counted from what is held. */
public class AcquisitionPlanTest {

    private static SupplyNeeds needs(int water, Map<String, Integer> reagents, int blaze) {
        return new SupplyNeeds(water, reagents, blaze, 0);
    }

    @Test
    void fuelThenReagentsThenWater() {
        SupplyNeeds n = needs(3, Map.of("minecraft:glistering_melon_slice", 1, "minecraft:glowstone_dust", 2), 1);
        List<AcquisitionPlan.Step> steps = AcquisitionPlan.plan(n,
                id -> Map.of("minecraft:blaze_powder", 4, "minecraft:glowstone_dust", 1).getOrDefault(id, 0), 0);
        Assertions.assertEquals(List.of(
                new AcquisitionPlan.Step(AcquisitionPlan.Kind.ITEM, "minecraft:blaze_powder", 5, 1),
                new AcquisitionPlan.Step(AcquisitionPlan.Kind.ITEM, "minecraft:glistering_melon_slice", 1, 1),
                new AcquisitionPlan.Step(AcquisitionPlan.Kind.ITEM, "minecraft:glowstone_dust", 3, 2),
                new AcquisitionPlan.Step(AcquisitionPlan.Kind.ITEM, "minecraft:glass_bottle", 3, 3),
                new AcquisitionPlan.Step(AcquisitionPlan.Kind.FILL_WATER, "minecraft:glass_bottle", 3, 3)), steps);
    }

    @Test
    void glassBottlesAreOnlyFetchedBeyondWhatIsAlreadyHeld() {
        SupplyNeeds n = needs(3, Map.of(), 0);
        List<AcquisitionPlan.Step> held1 = AcquisitionPlan.plan(n, id -> id.equals("minecraft:glass_bottle") ? 1 : 0, 0);
        Assertions.assertEquals(2, held1.size());
        Assertions.assertEquals(new AcquisitionPlan.Step(AcquisitionPlan.Kind.ITEM, "minecraft:glass_bottle", 3, 2), held1.get(0));
        Assertions.assertEquals(AcquisitionPlan.Kind.FILL_WATER, held1.get(1).kind());

        List<AcquisitionPlan.Step> enough = AcquisitionPlan.plan(n, id -> id.equals("minecraft:glass_bottle") ? 5 : 0, 0);
        Assertions.assertEquals(1, enough.size());
        Assertions.assertEquals(AcquisitionPlan.Kind.FILL_WATER, enough.get(0).kind());
    }

    @Test
    void waterTargetIsCountedFromTheWaterAlreadyHeld() {
        List<AcquisitionPlan.Step> steps = AcquisitionPlan.plan(needs(2, Map.of(), 0), id -> 9, 1);
        Assertions.assertEquals(new AcquisitionPlan.Step(AcquisitionPlan.Kind.FILL_WATER, "minecraft:glass_bottle", 3, 2), steps.get(0));
    }

    @Test
    void nothingMissingMeansNothingToDo() {
        Assertions.assertTrue(AcquisitionPlan.plan(SupplyNeeds.NONE, id -> 0, 0).isEmpty());
    }
}

package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static adris.altoclef.tasks.brewing.BrewHarness.bottle;
import static adris.altoclef.tasks.brewing.BrewHarness.item;
import static adris.altoclef.tasks.brewing.BrewHarness.state;

/**
 * Potions that already exist are brewed on, not replaced: any held bottle can have its strength, duration, effect or form
 * changed by the reagent that has a recipe for it, with no water bottle and no earlier stage paid for again.
 */
public class ConvertExistingPotionsTest {

    private record Conversion(String name, String held, int count, String order, Map<String, Integer> expectedLoads) {
    }

    private static BrewJob job(String potion, int count) {
        return BrewJob.of(List.of(BrewOrder.of(PotionSpecParser.parse(potion), count)));
    }

    private static BrewHarness harness(BrewJob job, String held, int count, Object... reagents) {
        List<BrewItemSnapshot> inv = new ArrayList<>();
        for (int i = 0; i < count; i++) inv.add(bottle(state(held)));
        for (int i = 0; i < reagents.length; i += 2) inv.add(item((String) reagents[i], (Integer) reagents[i + 1]));
        inv.add(item("minecraft:blaze_powder", 1));
        int[] targets = {job.orders().get(0).count()};
        return new BrewHarness(job, targets, BrewHarness.emptyStand(inv, 0));
    }

    @Test
    void anyHeldPotionIsBrewedOnWithOnlyTheReagentsItsNextStagesNeed() {
        String G = "minecraft:glowstone_dust", GP = "minecraft:gunpowder", R = "minecraft:redstone",
                F = "minecraft:fermented_spider_eye", D = "minecraft:dragon_breath";
        List<Conversion> all = List.of(
                new Conversion("strengthen and splash a drinkable Healing", "potion:healing", 3, "splash healing II", Map.of(G, 1, GP, 1)),
                new Conversion("extend a 3:00 Fire Resistance to 8:00", "potion:fire_resistance", 3, "extended fire_resistance", Map.of(R, 1)),
                new Conversion("strengthen a Poison", "potion:poison", 3, "strong poison", Map.of(G, 1)),
                new Conversion("turn Swiftness into Slowness", "potion:swiftness", 3, "slowness", Map.of(F, 1)),
                new Conversion("corrupt Healing into Harming", "potion:healing", 3, "harming", Map.of(F, 1)),
                new Conversion("corrupt strong Healing into strong Harming", "potion:strong_healing", 3, "strong harming", Map.of(F, 1)),
                new Conversion("splash a Regeneration", "potion:regeneration", 3, "splash regeneration", Map.of(GP, 1)),
                new Conversion("make a splash Regeneration lingering", "splash:regeneration", 3, "lingering regeneration", Map.of(D, 1)),
                new Conversion("drinkable Swiftness all the way to lingering Slowness", "potion:swiftness", 3, "lingering slowness", Map.of(F, 1, GP, 1, D, 1)),
                new Conversion("strengthen a splash Healing in place", "splash:healing", 3, "splash healing II", Map.of(G, 1)),
                new Conversion("extend a lingering Night Vision", "lingering:night_vision", 3, "lingering extended night_vision", Map.of(R, 1)));
        for (Conversion c : all) {
            BrewJob job = job(c.order, c.count);
            BrewHarness h = harness(job, c.held, c.count,
                    "minecraft:glowstone_dust", 2, "minecraft:gunpowder", 2, "minecraft:redstone", 2,
                    "minecraft:fermented_spider_eye", 2, "minecraft:dragon_breath", 2);
            BrewingPolicy.StandDecision end = h.run(200);
            Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, end.kind(), c.name + ": " + end.detail());
            Assertions.assertEquals(c.count, h.countState(job.target(0)), c.name);
            Assertions.assertEquals(c.expectedLoads, h.reagentLoads, c.name + ": only the missing stages are paid for");
            Assertions.assertEquals(0, h.countState(PotionState.WATER), c.name + ": no water bottle involved");
            if (!state(c.held).equals(job.target(0))) {
                Assertions.assertEquals(0, h.countState(state(c.held)), c.name + ": every held bottle was converted");
            }
        }
    }

    @Test
    void upgradingNeedsNoWaterBottlesAndNoNetherWart() {
        BrewJob job = job("splash healing II", 3);
        BrewingStandSnapshot s = BrewHarness.emptyStand(new ArrayList<>(List.of(
                bottle(state("potion:healing")), bottle(state("potion:healing")), bottle(state("potion:healing")),
                item("minecraft:glowstone_dust", 1), item("minecraft:gunpowder", 1), item("minecraft:blaze_powder", 1))), 0);
        SupplyNeeds needs = BrewingPolicy.computeSupplyNeeds(job, new int[]{3}, s, s.playerSupplies(job, false));
        Assertions.assertTrue(needs.isSatisfied(), needs.describeMissing());
        Assertions.assertEquals(2, needs.fuelChargesNeeded());
    }

    @Test
    void aHeldPotionThatCannotBecomeTheTargetIsLeftAloneAndWaterIsRequestedInstead() {
        // Strength cannot turn into Healing, and a splash potion can never go back to drinkable.
        for (String held : List.of("potion:strength", "splash:healing")) {
            BrewJob job = job("healing", 3);
            List<BrewItemSnapshot> inv = new ArrayList<>(List.of(bottle(state(held)), bottle(state(held)), bottle(state(held))));
            inv.add(item("minecraft:nether_wart", 1));
            inv.add(item("minecraft:glistering_melon_slice", 1));
            inv.add(item("minecraft:blaze_powder", 1));
            BrewingStandSnapshot s = BrewHarness.emptyStand(inv, 0);
            BrewingPolicy.StandDecision d = BrewingPolicy.planNextStandAction(job, new int[]{3}, s, false);
            Assertions.assertEquals(BrewingPolicy.DecisionKind.NEED_SUPPLIES, d.kind(), held);
            Assertions.assertEquals(3, d.supplyNeeds().waterBottles(), held);
            Assertions.assertNull(d.click(), "the unrelated potions are never touched: " + held);
        }
    }

    @Test
    void heldPotionsAndWaterBottlesMergeIntoOneBatch() {
        BrewJob job = job("splash healing II", 3);
        List<BrewItemSnapshot> inv = new ArrayList<>(List.of(
                bottle(state("potion:healing")), bottle(state("potion:healing")), PotionState.WATER.toSnapshot()));
        inv.addAll(List.of(item("minecraft:nether_wart", 1), item("minecraft:glistering_melon_slice", 1),
                item("minecraft:glowstone_dust", 2), item("minecraft:gunpowder", 2), item("minecraft:blaze_powder", 1)));
        BrewHarness h = new BrewHarness(job, new int[]{3}, BrewHarness.emptyStand(inv, 0));
        BrewingPolicy.StandDecision d = h.run(200);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, d.kind(), d.detail());
        Assertions.assertEquals(3, h.countState(state("splash:strong_healing")));
        // 1 water bottle takes wart+melon; the merged batch of 3 shares one glowstone and one gunpowder.
        Assertions.assertEquals(Map.of("minecraft:nether_wart", 1, "minecraft:glistering_melon_slice", 1,
                "minecraft:glowstone_dust", 1, "minecraft:gunpowder", 1), h.reagentLoads);
    }
}

package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static adris.altoclef.tasks.brewing.BrewHarness.bottle;
import static adris.altoclef.tasks.brewing.BrewHarness.emptySlots;
import static adris.altoclef.tasks.brewing.BrewHarness.item;
import static adris.altoclef.tasks.brewing.BrewHarness.state;

/**
 * Acceptance-level pure-Java simulation of the recipe-graph brewing engine:
 * <ol>
 *     <li>The Phase 4.1 case (3 ordinary Potions of Healing) still brews with the same exact consumption</li>
 *     <li>A multi-stage modified job (3x Splash Healing II and 3x Extended Fire Resistance) with exact consumption</li>
 *     <li>Resuming from any intermediate stage, in the stand or the inventory, without paying for a stage twice</li>
 *     <li>Missing modifier ingredient and occupied stand: nothing is touched and the exact blocker is named</li>
 * </ol>
 */
public class BrewingEngineTest {

    private static final String WART = "minecraft:nether_wart";
    private static final String MELON = "minecraft:glistering_melon_slice";
    private static final String GLOWSTONE = "minecraft:glowstone_dust";
    private static final String GUNPOWDER = "minecraft:gunpowder";
    private static final String MAGMA = "minecraft:magma_cream";
    private static final String REDSTONE = "minecraft:redstone";
    private static final String BLAZE = "minecraft:blaze_powder";

    private static BrewItemSnapshot water() {
        return PotionState.WATER.toSnapshot();
    }

    private static BrewJob job(String... specsAndCounts) {
        List<BrewOrder> orders = new ArrayList<>();
        for (int i = 0; i < specsAndCounts.length; i += 2) {
            orders.add(BrewOrder.of(PotionSpecParser.parse(specsAndCounts[i]), Integer.parseInt(specsAndCounts[i + 1])));
        }
        return BrewJob.of(orders);
    }

    private static int[] targets(BrewJob job) {
        int[] t = new int[job.size()];
        for (int i = 0; i < t.length; i++) t[i] = job.orders().get(i).count();
        return t;
    }

    private record Stocked(SupplyContainerSnapshot chest, BrewingStandSnapshot stand, SupplyNeeds needs) {
    }

    /** Withdraws exactly what the job needs from a 27-slot chest, using the same click planner the task uses. */
    private static Stocked stockFromChest(BrewJob job, int[] targets, List<BrewItemSnapshot> chestStacks, List<BrewItemSnapshot> playerInventory) {
        List<BrewItemSnapshot> all = emptySlots(27 + 36);
        for (int i = 0; i < chestStacks.size(); i++) all.set(i, chestStacks.get(i));
        for (int i = 0; i < playerInventory.size(); i++) all.set(27 + i, playerInventory.get(i));
        SupplyContainerSnapshot chest = new SupplyContainerSnapshot(27, all, BrewItemSnapshot.EMPTY);
        BrewingStandSnapshot standView = BrewHarness.emptyStand(playerInventory, 0);
        int origin = -1;
        SupplyNeeds needs = BrewingPolicy.computeSupplyNeeds(job, targets, standView, chest.countPlayerSupplies(job, false));
        for (int step = 0; step < 200; step++) {
            needs = BrewingPolicy.computeSupplyNeeds(job, targets, standView, chest.countPlayerSupplies(job, false));
            SupplyContainerSnapshot.WithdrawalDecision wd = chest.planNextWithdrawal(needs, origin);
            if (wd.status() == SupplyContainerSnapshot.WithdrawalStatus.DONE
                    || wd.status() == SupplyContainerSnapshot.WithdrawalStatus.NOTHING_TO_TAKE) {
                break;
            }
            Assertions.assertEquals(SupplyContainerSnapshot.WithdrawalStatus.CLICK, wd.status(), wd.detail());
            origin = wd.originChestSlot();
            chest = chest.simulateClick(wd.click());
        }
        Assertions.assertTrue(chest.cursorEmpty(), "cursor must be clear after withdrawing");
        List<BrewItemSnapshot> playerSlots = new ArrayList<>(chest.slots().subList(27, 27 + 36));
        return new Stocked(chest, BrewHarness.emptyStand(playerSlots, 0), needs);
    }

    private static List<BrewItemSnapshot> stock(Object... idsAndCounts) {
        List<BrewItemSnapshot> out = new ArrayList<>();
        for (int i = 0; i < idsAndCounts.length; i += 2) {
            String id = (String) idsAndCounts[i];
            int n = (Integer) idsAndCounts[i + 1];
            if (PotionState.isPotionForm(id.split("\\|")[0])) {
                for (int k = 0; k < n; k++) out.add(bottle(state(id.contains("|") ? id.split("\\|")[1] : "potion:water")));
            } else {
                out.add(item(id, n));
            }
        }
        return out;
    }

    private static int chestCount(SupplyContainerSnapshot chest, String itemId) {
        int c = 0;
        for (int i = 0; i < chest.containerSlotCount(); i++) c += chest.slots().get(i).isItem(itemId) ? chest.slots().get(i).count() : 0;
        return c;
    }

    // ───────────────────────────── pass cases ─────────────────────────────

    /** Phase 4.1 regression: 3 plain Potions of Healing, same exact consumption as before the graph rewrite. */
    @Test
    void ordinaryHealingStillBrewsWithPhase41Consumption() {
        BrewJob job = job("healing", "3");
        List<BrewItemSnapshot> chestStacks = new ArrayList<>();
        for (int i = 0; i < 3; i++) chestStacks.add(water());
        chestStacks.add(item(WART, 4));
        chestStacks.add(item(MELON, 4));
        chestStacks.add(item(BLAZE, 2));
        chestStacks.add(bottle("minecraft:splash_potion", "minecraft:healing"));       // decoys
        chestStacks.add(bottle("minecraft:potion", "minecraft:strong_healing"));
        chestStacks.add(item("minecraft:diamond", 5));

        Stocked s = stockFromChest(job, targets(job), chestStacks, List.of());
        Assertions.assertEquals(3, chestCount(s.chest, WART), "withdrew exactly 1 wart of 4");
        Assertions.assertEquals(3, chestCount(s.chest, MELON), "withdrew exactly 1 melon of 4");
        Assertions.assertEquals(1, chestCount(s.chest, BLAZE), "withdrew exactly 1 blaze of 2");
        Assertions.assertEquals(item("minecraft:diamond", 5), s.chest.slots().get(8));
        Assertions.assertEquals(bottle("minecraft:splash_potion", "minecraft:healing"), s.chest.slots().get(6));

        BrewHarness h = new BrewHarness(job, targets(job), s.stand);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(80).kind());
        Assertions.assertEquals(3, h.countState(state("potion:healing")));
        Assertions.assertEquals(0, h.countState(PotionState.WATER));
        Assertions.assertEquals(0, h.countState(state("potion:awkward")));
        Assertions.assertEquals(18, h.stand.fuelCharges());
        Assertions.assertEquals(1, h.fuelLoads);
        Assertions.assertEquals(1, h.loads(WART));
        Assertions.assertEquals(1, h.loads(MELON));
        Assertions.assertEquals(2, h.cycles);
    }

    /** Pass case 1: 3x Splash Healing II and 3x Extended Fire Resistance, exact type, form, tier and consumption. */
    @Test
    void multiStageModifiedJobMakesSplashHealingIIAndExtendedFireResistance() {
        BrewJob job = job("splash healing II", "3", "extended fire_resistance", "3");
        List<BrewItemSnapshot> chestStacks = new ArrayList<>(stock("minecraft:potion|potion:water", 6));
        chestStacks.addAll(stock(WART, 4, MELON, 4, GLOWSTONE, 4, GUNPOWDER, 4, MAGMA, 4, REDSTONE, 4, BLAZE, 2));
        chestStacks.add(bottle("minecraft:potion", "minecraft:strong_healing"));     // decoys must stay in the chest
        chestStacks.add(bottle("minecraft:splash_potion", "minecraft:healing"));
        chestStacks.add(item("minecraft:fermented_spider_eye", 3));
        chestStacks.add(item("minecraft:diamond", 5));

        Stocked s = stockFromChest(job, targets(job), chestStacks, List.of());
        Assertions.assertTrue(s.needs.isSatisfied(), "stand + inventory cover the whole job: " + s.needs.describeMissing());
        Assertions.assertEquals(2, chestCount(s.chest, WART), "2 wart withdrawn (one per order), 2 left");
        Assertions.assertEquals(3, chestCount(s.chest, MELON));
        Assertions.assertEquals(3, chestCount(s.chest, GLOWSTONE));
        Assertions.assertEquals(3, chestCount(s.chest, GUNPOWDER));
        Assertions.assertEquals(3, chestCount(s.chest, MAGMA));
        Assertions.assertEquals(3, chestCount(s.chest, REDSTONE));
        Assertions.assertEquals(1, chestCount(s.chest, BLAZE));
        Assertions.assertEquals(3, chestCount(s.chest, "minecraft:fermented_spider_eye"), "unneeded reagent untouched");
        Assertions.assertEquals(5, chestCount(s.chest, "minecraft:diamond"));

        BrewHarness h = new BrewHarness(job, targets(job), s.stand);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(200).kind());

        Assertions.assertEquals(3, h.countState(state("splash:strong_healing")), "exact form + type");
        Assertions.assertEquals(3, h.countState(state("potion:long_fire_resistance")), "exact form + type");
        // Nothing else potion-like is left over in the inventory.
        Assertions.assertEquals(0, h.countState(state("potion:healing")));
        Assertions.assertEquals(0, h.countState(state("potion:awkward")));
        Assertions.assertEquals(0, h.countState(PotionState.WATER));
        Assertions.assertEquals(0, h.countState(state("splash:healing")));
        Assertions.assertEquals(7, h.cycles, "wart,melon,glowstone,gunpowder + wart,magma,redstone");
        Assertions.assertEquals(13, h.stand.fuelCharges(), "20 charges from 1 blaze powder minus 7 cycles");
        Assertions.assertEquals(2, h.loads(WART));
        Assertions.assertEquals(1, h.loads(MELON));
        Assertions.assertEquals(1, h.loads(GLOWSTONE));
        Assertions.assertEquals(1, h.loads(GUNPOWDER));
        Assertions.assertEquals(1, h.loads(MAGMA));
        Assertions.assertEquals(1, h.loads(REDSTONE));
        Assertions.assertEquals(7, h.reagentLoads.values().stream().mapToInt(Integer::intValue).sum());
        Assertions.assertEquals(1, h.fuelLoads);
        Assertions.assertTrue(h.stand.cursorEmpty());
        Assertions.assertEquals(0, h.stand.standBottleStates().size(), "stand emptied of bottles");
    }

    @Test
    void lingeringJobUsesDragonBreathAfterGunpowder() {
        BrewJob job = job("lingering extended swiftness", "3");
        List<BrewItemSnapshot> inv = new ArrayList<>(stock("minecraft:potion|potion:water", 3));
        inv.addAll(stock(WART, 1, "minecraft:sugar", 1, REDSTONE, 1, GUNPOWDER, 1, "minecraft:dragon_breath", 1, BLAZE, 1));
        BrewHarness h = new BrewHarness(job, targets(job), BrewHarness.emptyStand(inv, 0));
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(200).kind());
        Assertions.assertEquals(3, h.countState(state("lingering:long_swiftness")));
        Assertions.assertEquals(5, h.cycles);
        Assertions.assertEquals(1, h.loads("minecraft:dragon_breath"));
        Assertions.assertEquals(1, h.count("minecraft:glass_bottle"),
                "the stand leaves a glass bottle in the ingredient slot after dragon's breath; it is collected, not left to block the stand");
        Assertions.assertTrue(h.stand.ingredientSlot().isEmpty());
    }

    @Test
    void aGlassBottleLeftByDragonsBreathIsCollectedBeforeAnythingElseIsLoaded() {
        BrewJob job = job("lingering extended swiftness", "3");
        List<BrewItemSnapshot> inv = new ArrayList<>(stock(BLAZE, 1));
        BrewingStandSnapshot stand = BrewHarness.stand(
                List.of(bottle(state("lingering:long_swiftness")), bottle(state("lingering:long_swiftness")), bottle(state("lingering:long_swiftness"))),
                item("minecraft:glass_bottle", 1), null, 12, 0, inv);
        BrewingPolicy.StandDecision d = BrewingPolicy.planNextStandAction(job, targets(job), stand, false);
        Assertions.assertEquals(BrewingPolicy.ClickRole.EXTRACT_REMAINDER, d.clickRole());
        Assertions.assertEquals(BrewingStandSnapshot.INGREDIENT_WINDOW_SLOT, d.click().windowSlot());
        Assertions.assertEquals(BrewingStandSnapshot.ClickKind.QUICK_MOVE, d.click().kind());

        // The same glass bottle in a job that never uses dragon's breath is somebody else's item: not touched.
        BrewJob plain = job("healing", "3");
        BrewingStandSnapshot foreign = BrewHarness.stand(List.of(water()), item("minecraft:glass_bottle", 1), null, 12, 0, inv);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.CONFLICT,
                BrewingPolicy.planNextStandAction(plain, targets(plain), foreign, false).kind());
    }

    // ───────────────────────────── resume ─────────────────────────────

    private static List<BrewItemSnapshot> fullReagentKit() {
        return new ArrayList<>(stock(WART, 2, MELON, 2, GLOWSTONE, 2, GUNPOWDER, 2, BLAZE, 2));
    }

    /** Pass case 2: interrupt after stage 2 (before glowstone/gunpowder) and resume, no earlier ingredient re-consumed. */
    @Test
    void interruptAfterStageTwoResumesWithoutReconsumingEarlierIngredients() {
        BrewJob job = job("splash healing II", "3");
        List<BrewItemSnapshot> inv = new ArrayList<>(stock("minecraft:potion|potion:water", 3));
        inv.addAll(stock(WART, 1, MELON, 1, GLOWSTONE, 1, GUNPOWDER, 1, BLAZE, 1));

        BrewHarness first = new BrewHarness(job, targets(job), BrewHarness.emptyStand(inv, 0));
        // Run until the stand shows 3 healing potions: wart and melon cycles verified, glowstone/gunpowder not yet loaded.
        for (int i = 0; i < 100 && !(first.stand.countStandState(state("potion:healing")) == 3 && first.stand.ingredientSlot().isEmpty()); i++) {
            BrewingPolicy.StandDecision d = BrewingPolicy.planNextStandAction(job, first.targets, first.stand, true);
            if (d.kind() == BrewingPolicy.DecisionKind.WAIT_BREWING) {
                first.stand = first.stand.simulateCompleteOneBrewCycle(job.graph());
            } else if (d.kind() == BrewingPolicy.DecisionKind.WAIT_FUEL_CHARGE) {
                first.stand = first.stand.simulateServerTick();
            } else {
                if (!first.stand.cursorEmpty() && d.clickRole() == BrewingPolicy.ClickRole.LOAD_REAGENT) {
                    first.reagentLoads.merge(first.stand.cursor().itemId(), 1, Integer::sum);
                }
                first.stand = first.stand.simulateClick(d.click());
            }
        }
        Assertions.assertEquals(3, first.stand.countStandState(state("potion:healing")));
        Assertions.assertEquals(1, first.loads(WART));
        Assertions.assertEquals(1, first.loads(MELON));
        Assertions.assertEquals(0, first.loads(GLOWSTONE));

        // New session, same stand: nothing remembered, everything read from the stand.
        BrewHarness resumed = new BrewHarness(job, targets(job), first.stand);
        resumed.claimed = false;
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, resumed.run(100).kind());
        Assertions.assertEquals(3, resumed.countState(state("splash:strong_healing")));
        Assertions.assertEquals(0, resumed.loads(WART), "wart must never be loaded again");
        Assertions.assertEquals(0, resumed.loads(MELON), "melon must never be loaded again");
        Assertions.assertEquals(1, resumed.loads(GLOWSTONE));
        Assertions.assertEquals(1, resumed.loads(GUNPOWDER));
        Assertions.assertEquals(0, resumed.fuelLoads, "19 charges remain: no second blaze powder");
        Assertions.assertEquals(2, resumed.cycles);
        Assertions.assertEquals(0, resumed.count(WART));
        Assertions.assertEquals(0, resumed.count(MELON));
    }

    @Test
    void resumesFromEveryStageOfTheChainPayingOnlyForWhatRemains() {
        // chain: water -wart-> awkward -melon-> healing -glowstone-> strong_healing -gunpowder-> splash strong_healing
        String[][] startsAndLoads = {
                {"potion:water", "4"},
                {"potion:awkward", "3"},
                {"potion:healing", "2"},
                {"potion:strong_healing", "1"},
                {"splash:healing", "1"},          // alternate branch: glowstone applied to the splash bottle
                {"splash:strong_healing", "0"},   // already finished: just extracted
        };
        for (String[] row : startsAndLoads) {
            BrewJob job = job("splash healing II", "3");
            PotionState start = state(row[0]);
            List<BrewItemSnapshot> bottles = List.of(bottle(start), bottle(start), bottle(start));
            BrewingStandSnapshot stand = BrewHarness.stand(bottles, null, null, 20, 0, fullReagentKit());
            BrewHarness h = new BrewHarness(job, targets(job), stand);
            Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(120).kind(), row[0]);
            Assertions.assertEquals(3, h.countState(state("splash:strong_healing")), row[0]);
            int total = h.reagentLoads.values().stream().mapToInt(Integer::intValue).sum();
            Assertions.assertEquals(Integer.parseInt(row[1]), total, "reagent loads when resuming from " + row[0] + ": " + h.reagentLoads);
            Assertions.assertEquals(Integer.parseInt(row[1]), h.cycles, row[0]);
        }
    }

    @Test
    void bottlesAlreadyInTheInventoryAtALaterStageAreNotBrewedAgain() {
        BrewJob job = job("splash healing II", "3");
        List<BrewItemSnapshot> inv = new ArrayList<>(stock("minecraft:potion|potion:healing", 3));
        inv.addAll(fullReagentKit());
        BrewHarness h = new BrewHarness(job, targets(job), BrewHarness.emptyStand(inv, 0));
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(120).kind());
        Assertions.assertEquals(0, h.loads(WART));
        Assertions.assertEquals(0, h.loads(MELON));
        Assertions.assertEquals(1, h.loads(GLOWSTONE));
        Assertions.assertEquals(1, h.loads(GUNPOWDER));
        Assertions.assertEquals(2, h.count(WART), "wart never touched");
    }

    @Test
    void cursorHoldingTheNextReagentWhenInterruptedIsPlacedNotDuplicated() {
        BrewJob job = job("splash healing II", "3");
        List<BrewItemSnapshot> slots = BrewHarness.emptySlots(BrewingStandSnapshot.TOTAL_WINDOW_SLOTS);
        for (int i = 0; i < 3; i++) slots.set(i, bottle(state("potion:healing")));
        slots.set(BrewingStandSnapshot.PLAYER_WINDOW_START, item(GUNPOWDER, 1));
        slots.set(BrewingStandSnapshot.PLAYER_WINDOW_START + 1, item(BLAZE, 1));
        BrewingStandSnapshot stand = new BrewingStandSnapshot(slots, item(GLOWSTONE, 1), 19, 0);
        BrewHarness h = new BrewHarness(job, targets(job), stand);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(80).kind());
        Assertions.assertEquals(1, h.loads(GLOWSTONE), "the carried glowstone is the one loaded");
        Assertions.assertEquals(0, h.count(GLOWSTONE), "no glowstone left over");
    }

    @Test
    void absoluteOrdersBrewOnlyTheMissingPotions() {
        BrewJob job = BrewJob.of(List.of(new BrewOrder(PotionSpecParser.parse("splash healing II"), 3, true)));
        List<BrewItemSnapshot> inv = new ArrayList<>(stock("minecraft:splash_potion|splash:strong_healing", 1));
        inv.addAll(stock("minecraft:potion|potion:water", 2));
        inv.addAll(stock(WART, 1, MELON, 1, GLOWSTONE, 1, GUNPOWDER, 1, BLAZE, 1));
        BrewHarness h = new BrewHarness(job, new int[]{3}, BrewHarness.emptyStand(inv, 0));
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(120).kind());
        Assertions.assertEquals(3, h.countState(state("splash:strong_healing")), "ends holding exactly the target");
        Assertions.assertEquals(0, h.countState(PotionState.WATER), "only the 2 missing potions were brewed");
    }

    // ───────────────────────────── supply accounting ─────────────────────────────

    /**
     * The batch rule is shared by the live policy and the up-front supply count, so what the count asks for is exactly
     * what the brew loads: give the inventory those counts and nothing more and the job completes with all of them used.
     */
    @Test
    void upfrontSupplyCountMatchesWhatTheBrewActuallyLoads() {
        record Case(String name, BrewJob job, List<BrewItemSnapshot> bottles, List<BrewItemSnapshot> standBottles) {
        }
        List<Case> cases = List.of(
                new Case("5 splash II from water", job("splash healing II", "5"), stock("minecraft:potion|potion:water", 5), List.of()),
                new Case("7 extended fire resistance (3+3+1)", job("extended fire_resistance", "7"), stock("minecraft:potion|potion:water", 7), List.of()),
                new Case("2 water + 1 awkward merge", job("extended fire_resistance", "3"),
                        concat(stock("minecraft:potion|potion:water", 2), stock("minecraft:potion|potion:awkward", 1)), List.of()),
                new Case("stand holds 1 awkward, inventory 2 water", job("extended fire_resistance", "3"),
                        stock("minecraft:potion|potion:water", 2), List.of(bottle(state("potion:awkward")))),
                new Case("two orders share the water", job("splash healing II", "3", "extended fire_resistance", "3"),
                        stock("minecraft:potion|potion:water", 6), List.of()),
                new Case("mixed stages in the inventory", job("splash healing II", "4"),
                        concat(stock("minecraft:potion|potion:water", 1), stock("minecraft:potion|potion:healing", 2),
                                stock("minecraft:potion|potion:strong_healing", 1)), List.of()));

        for (Case c : cases) {
            int[] t = targets(c.job);
            List<BrewItemSnapshot> invBottles = new ArrayList<>(c.bottles);
            BrewingStandSnapshot noReagents = BrewHarness.stand(c.standBottles, null, null, 0, 0, invBottles);
            SupplyNeeds needs = BrewingPolicy.computeSupplyNeeds(c.job, t, noReagents, noReagents.playerSupplies(c.job, false));
            Assertions.assertEquals(0, needs.waterBottles(), c.name + ": water is stocked");
            Assertions.assertFalse(needs.reagents().isEmpty(), c.name);

            List<BrewItemSnapshot> inv = new ArrayList<>(invBottles);
            for (Map.Entry<String, Integer> e : needs.reagents().entrySet()) inv.add(item(e.getKey(), e.getValue()));
            inv.add(item(BLAZE, Math.max(1, needs.blazePowder())));

            BrewHarness h = new BrewHarness(c.job, t, BrewHarness.stand(c.standBottles, null, null, 0, 0, inv));
            BrewingPolicy.StandDecision end = h.run(400);
            Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, end.kind(), c.name + ": " + end.detail());
            Assertions.assertEquals(needs.reagents(), h.reagentLoads, c.name + ": loads equal the predicted counts");
            Assertions.assertEquals(needs.fuelChargesNeeded(), h.cycles, c.name + ": one fuel charge per cycle");
            for (int i = 0; i < c.job.size(); i++) {
                Assertions.assertEquals(t[i], h.countState(c.job.target(i)), c.name + ": order " + i);
            }
        }
    }

    @SafeVarargs
    private static List<BrewItemSnapshot> concat(List<BrewItemSnapshot>... parts) {
        List<BrewItemSnapshot> out = new ArrayList<>();
        for (List<BrewItemSnapshot> p : parts) out.addAll(p);
        return out;
    }

    @Test
    void fuelNeedIsOneChargePerCycleAndRoundsUpToBlazePowder() {
        BrewJob job = job("splash healing II", "27");           // 9 batches x 4 cycles = 36 cycles
        BrewingStandSnapshot none = BrewHarness.emptyStand(stock("minecraft:potion|potion:water", 27), 0);
        SupplyNeeds needs = BrewingPolicy.computeSupplyNeeds(job, targets(job), none, none.playerSupplies(job, false));
        Assertions.assertEquals(36, needs.fuelChargesNeeded());
        Assertions.assertEquals(2, needs.blazePowder());
        Assertions.assertEquals(9, needs.reagent(WART));
        Assertions.assertEquals(9, needs.reagent(GUNPOWDER));

        BrewingStandSnapshot twenty = BrewHarness.emptyStand(stock("minecraft:potion|potion:water", 27), 20);
        Assertions.assertEquals(1, BrewingPolicy.computeSupplyNeeds(job, targets(job), twenty, twenty.playerSupplies(job, false)).blazePowder());
        BrewingStandSnapshot plenty = BrewHarness.emptyStand(stock("minecraft:potion|potion:water", 27), 36);
        Assertions.assertEquals(0, BrewingPolicy.computeSupplyNeeds(job, targets(job), plenty, plenty.playerSupplies(job, false)).blazePowder());
    }

    // ───────────────────────────── failure cases ─────────────────────────────

    /** Failure case 2a: a missing modifier ingredient is reported exactly, before any click or load. */
    @Test
    void missingModifierIngredientIsReportedExactlyAndNothingIsTouched() {
        BrewJob job = job("splash healing II", "3");
        List<BrewItemSnapshot> inv = new ArrayList<>(stock("minecraft:potion|potion:water", 3));
        inv.addAll(stock(WART, 1, MELON, 1, GUNPOWDER, 1, BLAZE, 1));         // no glowstone anywhere
        BrewingStandSnapshot stand = BrewHarness.emptyStand(inv, 0);

        BrewingPolicy.StandDecision d = BrewingPolicy.planNextStandAction(job, targets(job), stand, false);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.NEED_SUPPLIES, d.kind());
        Assertions.assertNull(d.click(), "no click is made while a supply is missing");
        Assertions.assertEquals(Map.of(GLOWSTONE, 1), d.supplyNeeds().reagents());
        Assertions.assertEquals("glowstone_dust x1", d.supplyNeeds().describeMissing());

        // A chest that also lacks glowstone cannot make up the deficit.
        SupplyCounts chest = SupplyCounts.count(job, stock(WART, 4, MELON, 4, GUNPOWDER, 4, BLAZE, 2, "minecraft:redstone", 9));
        SupplyNeeds deficit = d.supplyNeeds().minus(chest);
        Assertions.assertFalse(deficit.isSatisfied());
        Assertions.assertEquals("glowstone_dust x1", deficit.describeMissing());

        BrewHarness h = new BrewHarness(job, targets(job), stand);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.NEED_SUPPLIES, h.run(5).kind());
        Assertions.assertEquals(0, h.clicks, "nothing loaded: the wart is not spent on a job that cannot finish");
        Assertions.assertEquals(stand.stateSignature(), h.stand.stateSignature());
    }

    @Test
    void missingFuelIsDistinguishedFromMissingReagents() {
        BrewJob job = job("healing", "3");
        List<BrewItemSnapshot> inv = new ArrayList<>(stock("minecraft:potion|potion:water", 3));
        inv.addAll(stock(WART, 1, MELON, 1));
        BrewingPolicy.StandDecision d = BrewingPolicy.planNextStandAction(job, targets(job), BrewHarness.emptyStand(inv, 0), false);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.NEED_SUPPLIES, d.kind());
        Assertions.assertTrue(d.supplyNeeds().needsFuel());
        Assertions.assertEquals("blaze_powder x1", d.supplyNeeds().describeMissing());
    }

    /** Failure case 2b: an occupied or foreign stand is never touched and the exact blocker is named. */
    @Test
    void occupiedStandDetectsConflictAndLeavesContentsUntouched() {
        BrewJob job = job("splash healing II", "3");
        List<BrewItemSnapshot> kit = fullReagentKit();

        // A: another player's Swiftness potion, a Splash Healing (not on this chain) and redstone.
        BrewingStandSnapshot a = BrewHarness.stand(
                List.of(bottle("minecraft:potion", "minecraft:swiftness"), bottle("minecraft:splash_potion", "minecraft:healing")),
                item(REDSTONE, 1), null, 10, 0, kit);
        Optional<String> conflictA = BrewingPolicy.inspectStandForConflict(job, a);
        Assertions.assertTrue(conflictA.isPresent());
        Assertions.assertTrue(conflictA.get().contains("bottle slot 0") && conflictA.get().contains("swiftness"), conflictA.get());
        BrewingPolicy.StandDecision decA = BrewingPolicy.planNextStandAction(job, targets(job), a, false);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.CONFLICT, decA.kind());
        Assertions.assertNull(decA.click());

        // B: a potion of a different tier chain (Extended Fire Resistance) in a Healing job.
        BrewingStandSnapshot b = BrewHarness.stand(List.of(bottle("minecraft:potion", "minecraft:long_fire_resistance")), null, null, 5, 0, kit);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.CONFLICT, BrewingPolicy.planNextStandAction(job, targets(job), b, false).kind());

        // C: a reagent that has a recipe for no bottle in the stand (wart on awkward potions).
        BrewingStandSnapshot c = BrewHarness.stand(List.of(bottle(state("potion:awkward"))), item(WART, 1), null, 10, 0, kit);
        Optional<String> conflictC = BrewingPolicy.inspectStandForConflict(job, c);
        Assertions.assertTrue(conflictC.orElseThrow().contains("no bottle in the stand brews with it"), conflictC.get());

        // C2: melon on a water bottle is a real 26.3 recipe (Mundane Potion): a dead end for this job, so it is refused.
        BrewingStandSnapshot c2 = BrewHarness.stand(List.of(water()), item(MELON, 1), null, 10, 0, kit);
        Optional<String> conflictC2 = BrewingPolicy.inspectStandForConflict(job, c2);
        Assertions.assertTrue(conflictC2.orElseThrow().contains("from Water Bottle to Mundane Potion"), conflictC2.get());

        // D: a reagent that would turn a bottle into a dead end (glowstone on water makes thick potion).
        BrewingStandSnapshot d = BrewHarness.stand(List.of(water(), bottle(state("potion:healing"))), item(GLOWSTONE, 1), null, 10, 0, kit);
        Optional<String> conflictD = BrewingPolicy.inspectStandForConflict(job, d);
        Assertions.assertTrue(conflictD.orElseThrow().contains("not a step toward"), conflictD.get());

        // E: unexpected item in the fuel slot and in a bottle slot.
        BrewingStandSnapshot e = BrewHarness.stand(List.of(), null, item("minecraft:coal", 1), 0, 0, kit);
        Assertions.assertTrue(BrewingPolicy.inspectStandForConflict(job, e).orElseThrow().contains("fuel slot 4"));
        BrewingStandSnapshot f = BrewHarness.stand(List.of(item("minecraft:glass_bottle", 1)), null, null, 0, 0, kit);
        Assertions.assertTrue(BrewingPolicy.inspectStandForConflict(job, f).orElseThrow().contains("bottle slot 0"));

        // F: custom-effect potions are never mistaken for a vanilla one.
        BrewingStandSnapshot g = BrewHarness.stand(List.of(BrewItemSnapshot.ofPotion("minecraft:potion", "minecraft:water", true)), null, null, 0, 0, kit);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.CONFLICT, BrewingPolicy.planNextStandAction(job, targets(job), g, false).kind());

        // G: nothing to do on a conflict: running the loop issues zero clicks and leaves the stand identical.
        BrewHarness h = new BrewHarness(job, targets(job), a);
        h.claimed = false;
        Assertions.assertEquals(BrewingPolicy.DecisionKind.CONFLICT, h.run(5).kind());
        Assertions.assertEquals(0, h.clicks);
        Assertions.assertEquals(a.stateSignature(), h.stand.stateSignature());
    }

    @Test
    void anotherPlayersLiveBatchIsNotTouchedButOursIsWaitedOn() {
        BrewJob job = job("healing", "3");
        BrewingStandSnapshot brewing = BrewHarness.stand(List.of(water(), water(), water()), item(WART, 1), null, 10, 250, fullReagentKit());
        Assertions.assertEquals(BrewingPolicy.DecisionKind.CONFLICT, BrewingPolicy.planNextStandAction(job, targets(job), brewing, false).kind());
        Assertions.assertEquals(BrewingPolicy.DecisionKind.WAIT_BREWING, BrewingPolicy.planNextStandAction(job, targets(job), brewing, true).kind());
    }

    @Test
    void aReagentAlreadyInTheIngredientSlotCountsAsSuppliedAndIsNotLoadedTwice() {
        BrewJob job = job("healing", "3");
        // Stage 1 is loading: wart in slot 3 (already counted), no wart left in the inventory, no more needed.
        BrewingStandSnapshot s = BrewHarness.stand(List.of(water(), water(), water()), item(WART, 1), null, 10, 0,
                new ArrayList<>(stock(MELON, 1)));
        SupplyNeeds needs = BrewingPolicy.computeSupplyNeeds(job, targets(job), s, s.playerSupplies(job, false));
        Assertions.assertTrue(needs.isSatisfied(), needs.describeMissing());
        BrewHarness h = new BrewHarness(job, targets(job), s);
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(60).kind());
        Assertions.assertEquals(0, h.loads(WART), "the wart in the slot is brewed, not duplicated");
        Assertions.assertEquals(1, h.loads(MELON));
    }
}

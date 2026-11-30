package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Drives {@link BrewingPolicy} against the vanilla-accurate stand simulator, the way {@link BrewPotionTask} drives it
 * against a real screen, and records what was loaded.
 */
final class BrewHarness {

    final BrewJob job;
    final int[] targets;
    BrewingStandSnapshot stand;
    final Map<String, Integer> reagentLoads = new TreeMap<>();
    int fuelLoads = 0;
    int cycles = 0;
    int clicks = 0;
    boolean claimed = true;
    final List<String> log = new ArrayList<>();
    BrewingPolicy.StandDecision last;

    BrewHarness(BrewJob job, int[] targets, BrewingStandSnapshot stand) {
        this.job = job;
        this.targets = targets;
        this.stand = stand;
    }

    static List<BrewItemSnapshot> emptySlots(int count) {
        List<BrewItemSnapshot> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) list.add(BrewItemSnapshot.EMPTY);
        return list;
    }

    static BrewItemSnapshot item(String id, int n) {
        return BrewItemSnapshot.ofItem(id, n);
    }

    static BrewItemSnapshot bottle(String form, String potion) {
        return BrewItemSnapshot.ofPotion(form, potion);
    }

    static BrewItemSnapshot bottle(PotionState s) {
        return s.toSnapshot();
    }

    static PotionState state(String key) {
        return PotionState.parseKey(key);
    }

    /** A stand with the given bottle slots (0..2), ingredient, fuel slot, charges and a player inventory filled left to right. */
    static BrewingStandSnapshot stand(List<BrewItemSnapshot> bottles, BrewItemSnapshot ingredient, BrewItemSnapshot fuelSlot,
                                      int fuelCharges, int brewTicks, List<BrewItemSnapshot> inventory) {
        List<BrewItemSnapshot> slots = emptySlots(BrewingStandSnapshot.TOTAL_WINDOW_SLOTS);
        for (int i = 0; i < bottles.size(); i++) slots.set(i, bottles.get(i));
        if (ingredient != null) slots.set(BrewingStandSnapshot.INGREDIENT_WINDOW_SLOT, ingredient);
        if (fuelSlot != null) slots.set(BrewingStandSnapshot.FUEL_WINDOW_SLOT, fuelSlot);
        for (int i = 0; i < inventory.size(); i++) slots.set(BrewingStandSnapshot.PLAYER_WINDOW_START + i, inventory.get(i));
        return new BrewingStandSnapshot(slots, BrewItemSnapshot.EMPTY, fuelCharges, brewTicks);
    }

    static BrewingStandSnapshot emptyStand(List<BrewItemSnapshot> inventory, int fuelCharges) {
        return stand(List.of(), null, null, fuelCharges, 0, inventory);
    }

    int count(String itemId) {
        return stand.countPlayerItem(itemId, true);
    }

    int countState(PotionState s) {
        return stand.countPlayerState(s, true);
    }

    /** Runs until COMPLETE or a non-click decision that is not a wait; returns the terminal decision. */
    BrewingPolicy.StandDecision run(int maxSteps) {
        for (int step = 0; step < maxSteps; step++) {
            BrewingPolicy.StandDecision d = BrewingPolicy.planNextStandAction(job, targets, stand, claimed);
            last = d;
            log.add(d.kind() + (d.click() != null ? " " + d.click().reason() : "") + " " + d.detail());
            switch (d.kind()) {
                case WAIT_BREWING -> {
                    if (stand.ingredientSlot().isEmpty()) {
                        Assertions.fail("policy waits for a brew with nothing loaded: " + d.detail());
                    }
                    stand = stand.simulateCompleteOneBrewCycle(job.graph());
                    cycles++;
                }
                case WAIT_FUEL_CHARGE -> stand = stand.simulateServerTick();
                case CLICK -> {
                    if (!stand.cursorEmpty() && d.click().windowSlot() == BrewingStandSnapshot.FUEL_WINDOW_SLOT
                            && d.clickRole() == BrewingPolicy.ClickRole.LOAD_FUEL) {
                        fuelLoads++;
                    }
                    if (!stand.cursorEmpty() && d.clickRole() == BrewingPolicy.ClickRole.LOAD_REAGENT
                            && d.click().windowSlot() == BrewingStandSnapshot.INGREDIENT_WINDOW_SLOT) {
                        reagentLoads.merge(stand.cursor().itemId(), 1, Integer::sum);
                    }
                    stand = stand.simulateClick(d.click());
                    clicks++;
                }
                default -> {
                    return d;
                }
            }
        }
        Assertions.fail("did not finish in " + maxSteps + " steps; last=" + last + "\n" + String.join("\n", log.subList(Math.max(0, log.size() - 12), log.size())));
        return null;
    }

    int loads(String itemId) {
        return reagentLoads.getOrDefault(itemId, 0);
    }
}

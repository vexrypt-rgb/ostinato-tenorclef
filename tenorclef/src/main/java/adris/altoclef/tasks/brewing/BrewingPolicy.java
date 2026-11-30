package adris.altoclef.tasks.brewing;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Pure-Java brewing policy engine over the 26.3 recipe graph.
 * <p>
 * Responsibilities:
 * <ol>
 *     <li>Detect unexpected items, off-plan potions or another player's batch in the brewing stand and refuse to touch it.</li>
 *     <li>Compute exact remaining supply needs from observed stand + player inventory contents, counting a bottle that
 *         already reached any stage of its chain as done (so a resumed job never pays for a stage twice).</li>
 *     <li>Plan the next single vanilla slot click or wait decision strictly from observed live components
 *         (item form and potion type of every bottle) — never relying on timers or click success alone.</li>
 * </ol>
 * A job is an ordered list of orders; the first order whose potions are not yet all in the inventory is the active
 * one. Progress is read from what is held, so resuming needs no remembered state.
 */
public final class BrewingPolicy {

    public enum DecisionKind {
        CONFLICT,
        COMPLETE,
        CLICK,
        WAIT_BREWING,
        WAIT_FUEL_CHARGE,
        NEED_SUPPLIES,
        INVENTORY_FULL
    }

    public enum ClickRole {
        NONE,
        DEPOSIT_CURSOR,
        EXTRACT_OUTPUT,
        /** Take the empty container a used reagent left in the ingredient slot (dragon's breath leaves a glass bottle). */
        EXTRACT_REMAINDER,
        LOAD_BOTTLE,
        LOAD_FUEL,
        LOAD_REAGENT
    }

    /**
     * @param reagent for {@link ClickRole#LOAD_REAGENT}: the item id being loaded; otherwise {@code null}
     */
    public record StandDecision(DecisionKind kind,
                                ClickRole clickRole,
                                BrewingStandSnapshot.ClickAction click,
                                SupplyNeeds supplyNeeds,
                                String detail,
                                String reagent) {
        public static StandDecision conflict(String detail) {
            return new StandDecision(DecisionKind.CONFLICT, ClickRole.NONE, null, SupplyNeeds.NONE, detail, null);
        }

        public static StandDecision complete(String detail) {
            return new StandDecision(DecisionKind.COMPLETE, ClickRole.NONE, null, SupplyNeeds.NONE, detail, null);
        }

        public static StandDecision click(ClickRole role, BrewingStandSnapshot.ClickAction action, String detail) {
            return new StandDecision(DecisionKind.CLICK, role, action, SupplyNeeds.NONE, detail, null);
        }

        public static StandDecision loadReagent(BrewingStandSnapshot.ClickAction action, String reagent, String detail) {
            return new StandDecision(DecisionKind.CLICK, ClickRole.LOAD_REAGENT, action, SupplyNeeds.NONE, detail, reagent);
        }

        public static StandDecision waitBrewing(String detail) {
            return new StandDecision(DecisionKind.WAIT_BREWING, ClickRole.NONE, null, SupplyNeeds.NONE, detail, null);
        }

        public static StandDecision waitFuelCharge(String detail) {
            return new StandDecision(DecisionKind.WAIT_FUEL_CHARGE, ClickRole.NONE, null, SupplyNeeds.NONE, detail, null);
        }

        public static StandDecision needSupplies(SupplyNeeds needs, String detail) {
            return new StandDecision(DecisionKind.NEED_SUPPLIES, ClickRole.NONE, null, needs, detail, null);
        }

        public static StandDecision inventoryFull(String detail) {
            return new StandDecision(DecisionKind.INVENTORY_FULL, ClickRole.NONE, null, SupplyNeeds.NONE, detail, null);
        }
    }

    private BrewingPolicy() {
    }

    // ───────────────────────────── conflict detection ─────────────────────────────

    /**
     * Checks whether the brewing stand currently holds any unexpected item or incompatible batch.
     * If non-empty, callers MUST leave all stand slots untouched and report the conflict.
     */
    public static Optional<String> inspectStandForConflict(BrewJob job, BrewingStandSnapshot stand) {
        BrewItemSnapshot fuel = stand.fuelSlot();
        if (!fuel.isEmpty() && !BrewingRules.isFuel(fuel)) {
            return Optional.of("fuel slot 4 occupied by unexpected item " + fuel.describe());
        }

        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            BrewItemSnapshot bottle = stand.bottle(i);
            if (bottle.isEmpty()) continue;
            PotionState state = PotionState.of(bottle);
            if (state == null) {
                return Optional.of("bottle slot " + i + " occupied by unexpected item " + bottle.describe());
            }
            if (!job.usableByAny(state)) {
                return Optional.of("bottle slot " + i + " holds " + PotionCatalog.displayName(state) + " (" + bottle.describe()
                        + "), which none of the requested potions (" + job.describe() + ") can use");
            }
        }

        BrewItemSnapshot ing = stand.ingredientSlot();
        if (BrewingRules.isReagentRemainder(job.reagentItems(), ing)) {
            // The glass bottle a used dragon's breath leaves behind: nothing is brewing with it, it is simply collected.
            if (stand.isBrewing()) {
                return Optional.of("brewing stand is brewing with a leftover " + ing.describe() + " in the ingredient slot");
            }
        } else if (!ing.isEmpty()) {
            if (!job.reagentItems().contains(ing.itemId())) {
                return Optional.of("ingredient slot 3 occupied by unexpected item " + ing.describe());
            }
            boolean appliesToAny = false;
            for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
                PotionState st = stand.bottleState(i);
                if (st != null && job.graph().apply(st, ing.itemId()).isPresent()) {
                    appliesToAny = true;
                }
            }
            if (!appliesToAny) {
                return Optional.of("ingredient slot 3 occupied by " + ing.describe()
                        + " but no bottle in the stand brews with it (" + describeBottles(stand) + ")");
            }
            String unsafe = unsafeAlteration(job, stand, ing.itemId(), -1);
            if (unsafe != null) {
                return Optional.of("ingredient slot 3 occupied by " + ing.describe() + " would " + unsafe);
            }
        } else if (stand.isBrewing()) {
            return Optional.of("brewing stand is actively brewing an unidentified batch (brewTicks=" + stand.brewTicks() + ")");
        }

        return Optional.empty();
    }

    /**
     * Describes the first stand bottle the reagent would turn into something no order wants (or, when {@code active >= 0},
     * would change a finished potion); {@code null} when the load is safe.
     */
    static String unsafeAlteration(BrewJob job, BrewingStandSnapshot stand, String reagent, int active) {
        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            PotionState st = stand.bottleState(i);
            if (st == null) continue;
            Optional<PotionState> to = job.graph().apply(st, reagent);
            if (to.isEmpty()) continue;
            boolean progress = false;
            for (int j = 0; j < job.size(); j++) {
                int before = job.distance(j, st);
                int after = job.distance(j, to.get());
                if (after >= 0 && before > after) {
                    progress = true;
                }
            }
            boolean touchesFinished = active >= 0 && job.distance(active, st) == 0;
            if (!progress || touchesFinished) {
                return "change bottle slot " + i + " from " + PotionCatalog.displayName(st) + " to "
                        + PotionCatalog.displayName(to.get()) + ", which is not a step toward " + job.describe();
            }
        }
        return null;
    }

    private static String describeBottles(BrewingStandSnapshot stand) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            if (i > 0) sb.append(", ");
            sb.append(i).append('=').append(stand.bottle(i).describe());
        }
        return sb.toString();
    }

    // ───────────────────────────── supply accounting ─────────────────────────────

    /** Index of the first order whose potions are not all in the inventory yet, or {@code -1} when every order is done. */
    public static int activeOrder(BrewJob job, int[] targetTotals, BrewingStandSnapshot stand) {
        for (int i = 0; i < job.size(); i++) {
            if (stand.countPlayerState(job.target(i), false) < targetTotals[i]) return i;
        }
        return -1;
    }

    /**
     * Computes exact missing supplies beyond what is currently observed in the brewing stand and the player's
     * inventory (cursor excluded). Bottles already in any stage of an order's chain count as progress, so a stage
     * that is already done needs no reagent.
     */
    public static SupplyNeeds computeSupplyNeeds(BrewJob job,
                                                 int[] targetTotals,
                                                 BrewingStandSnapshot stand,
                                                 SupplyCounts playerInv) {
        Map<PotionState, Integer> standPool = new HashMap<>();
        for (Map.Entry<PotionState, Integer> e : stand.standBottleStates().entrySet()) {
            if (job.usableByAny(e.getKey())) standPool.put(e.getKey(), e.getValue());
        }
        Map<PotionState, Integer> invPool = new HashMap<>(playerInv.bottles());

        Map<String, Integer> reagentCycles = new HashMap<>();
        int cycles = 0;
        int freshWater = 0;
        for (int i = 0; i < job.size(); i++) {
            PotionState t = job.target(i);
            int have = standPool.getOrDefault(t, 0) + invPool.getOrDefault(t, 0);
            int claimed = Math.min(have, targetTotals[i]);
            int fromStand = Math.min(claimed, standPool.getOrDefault(t, 0));
            removeFrom(standPool, t, fromStand);
            removeFrom(invPool, t, claimed - fromStand);
            int need = Math.max(0, targetTotals[i] - have);
            if (need > 0) {
                BatchPlanner.Simulation sim = BatchPlanner.simulate(job, i, standPool, invPool, need);
                sim.reagentCycles().forEach((k, v) -> reagentCycles.merge(k, v, Integer::sum));
                cycles += sim.cycles();
                freshWater += sim.freshWater();
            }
        }

        Map<String, Integer> missing = new HashMap<>();
        BrewItemSnapshot slot3 = stand.ingredientSlot();
        for (Map.Entry<String, Integer> e : reagentCycles.entrySet()) {
            int available = playerInv.item(e.getKey()) + (slot3.isItem(e.getKey()) ? slot3.count() : 0);
            missing.put(e.getKey(), e.getValue() - available);
        }

        // An actively ticking brew already consumed its fuel charge.
        int fuelChargesNeeded = Math.max(0, cycles - (stand.isBrewing() ? 1 : 0));
        int standFuelCharges = stand.fuelCharges()
                + (BrewingRules.isFuel(stand.fuelSlot()) ? stand.fuelSlot().count() * BrewingRules.FUEL_USES_PER_BLAZE_POWDER : 0);
        int deficit = Math.max(0, fuelChargesNeeded - standFuelCharges);
        int blazeNeeded = deficit == 0 ? 0 : BrewingRules.ceilDiv(deficit, BrewingRules.FUEL_USES_PER_BLAZE_POWDER);
        int missingBlaze = Math.max(0, blazeNeeded - playerInv.blazePowder());

        return new SupplyNeeds(freshWater, missing, missingBlaze, fuelChargesNeeded);
    }

    private static void removeFrom(Map<PotionState, Integer> pool, PotionState s, int n) {
        if (n <= 0) return;
        pool.merge(s, -n, Integer::sum);
        if (pool.get(s) <= 0) pool.remove(s);
    }

    // ───────────────────────────── next action ─────────────────────────────

    /**
     * Plans the next single action on an open Brewing Stand screen strictly from live observed state.
     *
     * @param targetTotals for each order, how many of its potion the inventory must hold when it is done
     */
    public static StandDecision planNextStandAction(BrewJob job,
                                                    int[] targetTotals,
                                                    BrewingStandSnapshot stand,
                                                    boolean standClaimed) {
        // Step 0: Conflict check FIRST — never touch an occupied/foreign stand!
        Optional<String> conflict = inspectStandForConflict(job, stand);
        if (conflict.isPresent()) {
            return StandDecision.conflict(conflict.get());
        }
        if (!standClaimed && stand.isBrewing()) {
            return StandDecision.conflict("another batch is already brewing in this stand (brewTicks="
                    + stand.brewTicks() + ", ingredient=" + stand.ingredientSlot().describe() + ")");
        }

        int active = activeOrder(job, targetTotals, stand);
        SupplyCounts invNoCursor = stand.playerSupplies(job, false);

        // Step 1: Handle any item currently held on cursor safely.
        if (!stand.cursorEmpty()) {
            return planCursor(job, targetTotals, stand, active, invNoCursor);
        }

        // Step 2: Goal already verified in player inventory with empty cursor!
        if (active < 0) {
            return StandDecision.complete("verified " + describeProgress(job, targetTotals, stand));
        }
        PotionState activeTarget = job.target(active);
        String activeName = job.orders().get(active).spec().displayName();

        // Step 3: If stand is actively brewing our valid stage, wait for actual observed transformation.
        if (stand.isBrewing()) {
            return StandDecision.waitBrewing("brewing in progress (ticks=" + stand.brewTicks()
                    + ", ingredient=" + stand.ingredientSlot().describe() + ")");
        }

        // Step 3b: Collect the empty container a used reagent left in the ingredient slot before loading the next one.
        if (BrewingRules.isReagentRemainder(job.reagentItems(), stand.ingredientSlot())) {
            if (stand.findPlayerDepositSlot(stand.ingredientSlot()) < 0) {
                return StandDecision.inventoryFull("no room to collect " + stand.ingredientSlot().describe() + " from the ingredient slot");
            }
            return StandDecision.click(ClickRole.EXTRACT_REMAINDER,
                    BrewingStandSnapshot.ClickAction.quickMove(BrewingStandSnapshot.INGREDIENT_WINDOW_SLOT,
                            "collect leftover " + BrewingRules.shortName(stand.ingredientSlot().itemId()) + " from the ingredient slot"),
                    "collecting leftover " + BrewingRules.shortName(stand.ingredientSlot().itemId()) + " from the ingredient slot");
        }

        // Step 4: Extract any verified exact finished potions of the active order from the bottle slots.
        for (int i = 0; i < BrewingStandSnapshot.BOTTLE_COUNT; i++) {
            if (activeTarget.matches(stand.bottle(i))) {
                if (stand.countEmptyPlayerSlots() <= 0) {
                    return StandDecision.inventoryFull("no empty inventory slot to extract " + activeName);
                }
                return StandDecision.click(ClickRole.EXTRACT_OUTPUT,
                        BrewingStandSnapshot.ClickAction.quickMove(i, "extract verified " + activeName + " from slot " + i),
                        "extracting verified " + activeName + " from slot " + i);
            }
        }

        // Step 5: Exact remaining supply needs for the whole job.
        SupplyNeeds needs = computeSupplyNeeds(job, targetTotals, stand, invNoCursor);

        // Step 6: A reagent is ALREADY loaded in slot 3: make sure the stand has fuel and wait for brewing.
        if (!stand.ingredientSlot().isEmpty()) {
            if (stand.fuelCharges() <= 0) {
                if (BrewingRules.isFuel(stand.fuelSlot())) {
                    return StandDecision.waitFuelCharge("waiting for fuel slot blaze powder to charge stand");
                }
                if (invNoCursor.blazePowder() > 0) {
                    int fuelInvSlot = stand.findPlayerSlotMatching(BrewingRules::isFuel);
                    return StandDecision.click(ClickRole.LOAD_FUEL,
                            BrewingStandSnapshot.ClickAction.leftClick(fuelInvSlot, "pick up blaze powder for fuel"),
                            "picking up blaze powder to fuel stand");
                }
                return StandDecision.needSupplies(needs, "need blaze powder fuel for loaded ingredient");
            }
            return StandDecision.waitBrewing("ingredient " + stand.ingredientSlot().describe()
                    + " loaded; waiting for brew start/completion");
        }

        // Step 7: Before loading any fuel or ingredient, ensure we have ALL supplies for the whole job (and fuel!).
        // Missing anything fails cleanly without stranding bottles or ingredients in the stand.
        if (!needs.isSatisfied()) {
            return StandDecision.needSupplies(needs, "missing supplies: " + needs.describeMissing());
        }

        // Step 8: All required supplies are in stand + player inventory. Work out this cycle's batch.
        BatchPlanner.Batch batch = planBatch(job, targetTotals, stand, active, invNoCursor, BrewItemSnapshot.EMPTY);
        if (batch.edge() == null) {
            return StandDecision.conflict("no brewing recipe path from " + batch.lead() + " to " + activeTarget);
        }
        int firstEmpty = stand.firstEmptyBottleSlot();
        if (batch.standCount() == 0 && batch.fromInventory() == 0) {
            if (stand.countStandEmptyBottles() == 0) {
                return StandDecision.conflict("all three bottle slots hold potions that " + activeName
                        + " cannot use right now (" + describeBottles(stand) + ")");
            }
            return StandDecision.needSupplies(needs, "stand empty and no loadable bottles in inventory");
        }

        // 8a. Load bottles FIRST so every bottle of the batch brews together in 1 cycle.
        if (batch.fromInventory() > 0 && firstEmpty >= 0) {
            int slotIdx = stand.findPlayerSlotMatching(batch.lead()::matches);
            if (slotIdx >= 0) {
                return StandDecision.click(ClickRole.LOAD_BOTTLE,
                        BrewingStandSnapshot.ClickAction.leftClick(slotIdx, "pick up " + PotionCatalog.displayName(batch.lead())),
                        "picking up " + PotionCatalog.displayName(batch.lead()) + " to load into stand");
            }
        }

        // 8b. Ensure stand has observed fuel charges >= 1 before placing any ingredient.
        if (stand.fuelCharges() <= 0) {
            if (BrewingRules.isFuel(stand.fuelSlot())) {
                return StandDecision.waitFuelCharge("waiting for blaze powder to convert into stand fuel charges");
            }
            int fuelInvSlot = stand.findPlayerSlotMatching(BrewingRules::isFuel);
            if (fuelInvSlot < 0) {
                return StandDecision.needSupplies(needs, "missing blaze powder fuel");
            }
            return StandDecision.click(ClickRole.LOAD_FUEL,
                    BrewingStandSnapshot.ClickAction.leftClick(fuelInvSlot, "pick up blaze powder for stand fuel"),
                    "picking up blaze powder to charge stand");
        }

        // 8c. Load the reagent for this cycle ONLY after observing the bottles and charged fuel.
        String reagent = batch.edge().reagent();
        String unsafe = unsafeAlteration(job, stand, reagent, active);
        if (unsafe != null) {
            return StandDecision.conflict("loading " + BrewingRules.shortName(reagent) + " would " + unsafe);
        }
        int reagentSlot = stand.findPlayerSlotMatching(s -> s.isItem(reagent));
        if (reagentSlot < 0) {
            return StandDecision.needSupplies(needs, "missing " + BrewingRules.shortName(reagent));
        }
        return StandDecision.loadReagent(
                BrewingStandSnapshot.ClickAction.leftClick(reagentSlot, "pick up " + BrewingRules.shortName(reagent) + " for " + batch.edge()),
                reagent,
                "picking up " + BrewingRules.shortName(reagent) + " (" + PotionCatalog.displayName(batch.lead()) + " -> "
                        + PotionCatalog.displayName(batch.edge().to()) + ", " + batch.size() + " bottle(s))");
    }

    private static StandDecision planCursor(BrewJob job,
                                            int[] targetTotals,
                                            BrewingStandSnapshot stand,
                                            int active,
                                            SupplyCounts invNoCursor) {
        BrewItemSnapshot cur = stand.cursor();
        // Place 1 fuel if stand has 0 fuel & empty fuel slot and we picked up blaze powder.
        if (BrewingRules.isFuel(cur) && stand.fuelCharges() <= 0 && stand.fuelSlot().isEmpty()) {
            BrewingStandSnapshot.ClickAction act = cur.count() > 1
                    ? BrewingStandSnapshot.ClickAction.rightClick(BrewingStandSnapshot.FUEL_WINDOW_SLOT, "place 1 blaze powder fuel")
                    : BrewingStandSnapshot.ClickAction.leftClick(BrewingStandSnapshot.FUEL_WINDOW_SLOT, "place blaze powder fuel");
            return StandDecision.click(ClickRole.LOAD_FUEL, act, "placing 1 blaze powder into fuel slot");
        }

        if (active >= 0 && !stand.isBrewing() && stand.ingredientSlot().isEmpty()) {
            BatchPlanner.Batch batch = planBatch(job, targetTotals, stand, active, invNoCursor, cur);
            PotionState curState = PotionState.of(cur);
            int emptyBottleIdx = stand.firstEmptyBottleSlot();
            // Place 1 bottle if the cursor holds the bottle this batch still needs.
            if (curState != null && curState.equals(batch.lead()) && emptyBottleIdx >= 0
                    && batch.standCount() + batch.fromInventory() > stand.countStandState(curState)) {
                return StandDecision.click(ClickRole.LOAD_BOTTLE,
                        BrewingStandSnapshot.ClickAction.leftClick(emptyBottleIdx, "place " + PotionCatalog.displayName(curState) + " into bottle slot " + emptyBottleIdx),
                        "loading " + PotionCatalog.displayName(curState) + " into slot " + emptyBottleIdx);
            }
            // Place 1 reagent ONLY when the batch is complete, fuel is charged and the load is safe.
            if (curState == null && batch.edge() != null && cur.isItem(batch.edge().reagent())
                    && stand.fuelCharges() >= 1
                    && batch.standCount() > 0
                    && batch.fromInventory() == 0
                    && unsafeAlteration(job, stand, batch.edge().reagent(), active) == null) {
                String name = BrewingRules.shortName(cur.itemId());
                BrewingStandSnapshot.ClickAction act = cur.count() > 1
                        ? BrewingStandSnapshot.ClickAction.rightClick(BrewingStandSnapshot.INGREDIENT_WINDOW_SLOT, "place 1 " + name)
                        : BrewingStandSnapshot.ClickAction.leftClick(BrewingStandSnapshot.INGREDIENT_WINDOW_SLOT, "place " + name);
                return StandDecision.loadReagent(act, cur.itemId(), "loading 1 " + name + " into ingredient slot");
            }
        }

        // Otherwise return cursor stack to player inventory (e.g. leftover stack after placing 1 item).
        int depositSlot = stand.findPlayerDepositSlot(cur);
        if (depositSlot < 0) {
            return StandDecision.inventoryFull("player inventory full while clearing cursor " + cur.describe());
        }
        return StandDecision.click(ClickRole.DEPOSIT_CURSOR,
                BrewingStandSnapshot.ClickAction.leftClick(depositSlot, "return cursor " + cur.describe() + " to inventory"),
                "returning cursor stack " + cur.describe() + " to inventory");
    }

    /** The batch rule applied to the live stand and inventory (plus {@code extra}, e.g. the cursor stack). */
    private static BatchPlanner.Batch planBatch(BrewJob job,
                                                int[] targetTotals,
                                                BrewingStandSnapshot stand,
                                                int active,
                                                SupplyCounts invNoCursor,
                                                BrewItemSnapshot extra) {
        Map<PotionState, Integer> inv = new HashMap<>(invNoCursor.bottles());
        PotionState extraState = PotionState.of(extra);
        if (extraState != null && job.usableByAny(extraState)) {
            inv.merge(extraState, extra.count(), Integer::sum);
        }
        int remaining = targetTotals[active] - stand.countPlayerState(job.target(active), false);
        return BatchPlanner.plan(job, active,
                BatchPlanner.inProgress(job, active, stand.standBottleStates()),
                BatchPlanner.inProgress(job, active, inv),
                stand.countStandEmptyBottles(),
                remaining);
    }

    private static String describeProgress(BrewJob job, int[] targetTotals, BrewingStandSnapshot stand) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < job.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(stand.countPlayerState(job.target(i), false)).append('/').append(targetTotals[i])
                    .append(' ').append(job.orders().get(i).spec().displayName());
        }
        return sb.toString();
    }
}

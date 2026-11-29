package adris.altoclef.tasks.trading;

import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.util.ItemComponentSpec;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Acceptance-level unit tests for Wave 2 villager acquisition: multi-merchant selection, restock waiting,
 * opt-in librarian rerolling and the lectern safety rules. Mirrors the live fixtures A/B/C and failure cases.
 */
public class MultiMerchantPlannerTest {

    private static final long INTERVAL = 120L;

    private static VillagerTradeRequest request(int cap, VillagerTradeOptions options) {
        return new VillagerTradeRequest("minecraft:enchanted_book", ItemComponentSpec.ofEnchantment("minecraft:mending"),
                1, cap, null, options);
    }

    private static TradeOfferSnapshot book(int index, int cost, String enchant, int uses, int maxUses) {
        return new TradeOfferSnapshot(index, "minecraft:emerald", cost, true, "minecraft:book", 1, true,
                "minecraft:enchanted_book", 1, Map.of(enchant, enchant.endsWith("mending") ? 1 : 3),
                uses, maxUses, uses >= maxUses);
    }

    private static TradeInventorySnapshot inv() {
        return new TradeInventorySnapshot(0, 0, 40, Map.of("minecraft:emerald", 40, "minecraft:book", 3), true, false);
    }

    private static VillagerTradePlanner planner(VillagerTradeRequest r,
                                                Function<MerchantRecord, LecternSafetyPolicy.Verdict> resolver) {
        return new VillagerTradePlanner(r, resolver);
    }

    private static void librarian(VillagerTradePlanner p, String id, double dist, int xp, int level,
                                  boolean workstation, long tick, TradeOfferSnapshot... offers) {
        p.observe(id, "lib-" + id, dist, "minecraft:librarian", level);
        p.recordInspection(id, List.of(offers), xp, level, workstation, tick);
    }

    // ------------------------------------------------------------------ Fixture A

    @Test
    void fixtureAChoosesCheapestWithinBudgetAmongThreeLibrarians() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        p.observe("a", "lib-a", 3, "minecraft:librarian", 1);
        p.observe("b", "lib-b", 5, "minecraft:librarian", 1);
        p.observe("c", "lib-c", 7, "minecraft:librarian", 1);

        // Survey is nearest-first until everyone has been inspected.
        VillagerTradePlanner.Step s = p.next(inv(), 0, 10);
        Assertions.assertEquals(VillagerTradePlanner.StepType.INSPECT, s.type());
        Assertions.assertEquals("a", s.merchantId());
        p.recordInspection("a", List.of(book(0, 30, "minecraft:mending", 0, 12)), 0, 1, true, 11);
        Assertions.assertEquals("b", p.next(inv(), 0, 12).merchantId());
        p.recordInspection("b", List.of(book(0, 20, "minecraft:mending", 0, 12)), 0, 1, true, 13);
        Assertions.assertEquals("c", p.next(inv(), 0, 14).merchantId());
        p.recordInspection("c", List.of(book(0, 9, "minecraft:unbreaking", 0, 12), book(1, 12, "minecraft:mending", 0, 12)),
                0, 1, true, 15);

        s = p.next(inv(), 0, 16);
        Assertions.assertEquals(VillagerTradePlanner.StepType.TRADE, s.type());
        Assertions.assertEquals("c", s.merchantId());
        Assertions.assertEquals(12, s.offer().emeraldCost());
        Assertions.assertEquals(1, s.offer().offerIndex());
    }

    @Test
    void lookAlikeCheaperBookIsNeverChosen() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "a", 3, 0, 1, true, 1, book(0, 5, "minecraft:unbreaking", 0, 12));
        librarian(p, "b", 4, 0, 1, true, 1, book(0, 22, "minecraft:mending", 0, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 5);
        Assertions.assertEquals("b", s.merchantId());
    }

    @Test
    void budgetCountsEmeraldsAlreadySpentThisOrder() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "a", 3, 0, 1, true, 1, book(0, 12, "minecraft:mending", 0, 12));
        // 24 cap, 14 already spent -> 12 no longer fits.
        VillagerTradePlanner.Step s = p.next(inv(), 14, 5);
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, s.type());
        Assertions.assertEquals(VillagerTradeOutcome.Status.OVER_BUDGET, s.failStatus());
    }

    @Test
    void tieBreaksTowardInStockThenNearestThenId() {
        VillagerTradePlanner p = planner(request(24, new VillagerTradeOptions(32, 1200, 0)), null);
        librarian(p, "near-soldout", 2, 0, 1, true, 1, book(0, 12, "minecraft:mending", 12, 12));
        librarian(p, "far", 9, 0, 1, true, 1, book(0, 12, "minecraft:mending", 0, 12));
        librarian(p, "mid", 5, 0, 1, true, 1, book(0, 12, "minecraft:mending", 0, 12));
        Assertions.assertEquals("mid", p.next(inv(), 0, 5).merchantId());
    }

    // ------------------------------------------------------------------ Fixture B

    @Test
    void fixtureBWaitsWithoutBusyPollingThenBuysOnceAfterRestock() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 1200, 0); // 60 s patience
        VillagerTradePlanner p = planner(request(24, opts), null);
        librarian(p, "best", 3, 0, 1, true, 100, book(0, 12, "minecraft:mending", 12, 12));
        librarian(p, "pricey", 5, 0, 1, true, 100, book(0, 20, "minecraft:mending", 0, 12));

        VillagerTradePlanner.Step s = p.next(inv(), 0, 100);
        Assertions.assertEquals(VillagerTradePlanner.StepType.WAIT_RESTOCK, s.type());
        Assertions.assertEquals("best", s.merchantId());
        Assertions.assertEquals(100 + INTERVAL, s.wakeTick());

        // Between wakeups the planner keeps answering "sleep until X" and never asks for an inspection.
        int wakeCalls = 0;
        for (long t = 101; t < 100 + INTERVAL; t++) {
            VillagerTradePlanner.Step again = p.next(inv(), 0, t);
            Assertions.assertEquals(VillagerTradePlanner.StepType.WAIT_RESTOCK, again.type(), "tick " + t);
            Assertions.assertEquals(100 + INTERVAL, again.wakeTick());
            wakeCalls++;
        }
        Assertions.assertEquals(INTERVAL - 1, wakeCalls);
        Assertions.assertEquals(1, p.merchant("best").inspections(), "no recheck before the wake tick");

        // Wake: recheck. Still sold out -> keep waiting with a new wake tick.
        s = p.next(inv(), 0, 100 + INTERVAL);
        Assertions.assertEquals(VillagerTradePlanner.StepType.INSPECT, s.type());
        p.recordInspection("best", List.of(book(0, 12, "minecraft:mending", 12, 12)), 0, 1, true, 100 + INTERVAL);
        s = p.next(inv(), 0, 100 + INTERVAL);
        Assertions.assertEquals(VillagerTradePlanner.StepType.WAIT_RESTOCK, s.type());
        Assertions.assertEquals(100 + 2 * INTERVAL, s.wakeTick());

        // Next wake: restocked -> exactly one TRADE for the 12-emerald offer.
        s = p.next(inv(), 0, 100 + 2 * INTERVAL);
        Assertions.assertEquals(VillagerTradePlanner.StepType.INSPECT, s.type());
        p.recordInspection("best", List.of(book(0, 12, "minecraft:mending", 0, 12)), 0, 1, true, 100 + 2 * INTERVAL);
        s = p.next(inv(), 0, 100 + 2 * INTERVAL);
        Assertions.assertEquals(VillagerTradePlanner.StepType.TRADE, s.type());
        Assertions.assertEquals("best", s.merchantId());
        Assertions.assertEquals(12, s.offer().emeraldCost());
        Assertions.assertEquals(2, p.restockRechecks());
    }

    @Test
    void restockPatienceExpiresAndFallsBackToNextEligibleMerchant() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 400, 0); // 20 s
        VillagerTradePlanner p = planner(request(24, opts), null);
        librarian(p, "best", 3, 0, 1, true, 0, book(0, 12, "minecraft:mending", 12, 12));
        librarian(p, "pricey", 5, 0, 1, true, 0, book(0, 20, "minecraft:mending", 0, 12));

        Assertions.assertEquals(VillagerTradePlanner.StepType.WAIT_RESTOCK, p.next(inv(), 0, 0).type());
        long t = 0;
        VillagerTradePlanner.Step s;
        do {
            t = p.next(inv(), 0, t).wakeTick();
            s = p.next(inv(), 0, t);
            if (s.type() == VillagerTradePlanner.StepType.INSPECT) {
                p.recordInspection("best", List.of(book(0, 12, "minecraft:mending", 12, 12)), 0, 1, true, t);
                s = p.next(inv(), 0, t);
            }
        } while (s.type() == VillagerTradePlanner.StepType.WAIT_RESTOCK && t < 2000);

        Assertions.assertEquals(VillagerTradePlanner.StepType.TRADE, s.type());
        Assertions.assertEquals("pricey", s.merchantId());
        Assertions.assertTrue(t <= 400 + INTERVAL, "expired near the patience window, was " + t);
        Assertions.assertTrue(p.merchant("best").isRestockExpired());
    }

    @Test
    void restockTimeoutIsReportedWhenNoOneElseCanSell() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 200, 0);
        VillagerTradePlanner p = planner(request(24, opts), null);
        librarian(p, "only", 3, 0, 1, true, 0, book(0, 12, "minecraft:mending", 12, 12));
        long t = 0;
        VillagerTradePlanner.Step s = p.next(inv(), 0, t);
        int guard = 0;
        while (s.type() != VillagerTradePlanner.StepType.FAIL && guard++ < 50) {
            if (s.type() == VillagerTradePlanner.StepType.WAIT_RESTOCK) {
                t = s.wakeTick();
            } else if (s.type() == VillagerTradePlanner.StepType.INSPECT) {
                p.recordInspection("only", List.of(book(0, 12, "minecraft:mending", 12, 12)), 0, 1, true, t);
            } else {
                Assertions.fail("unexpected " + s);
            }
            s = p.next(inv(), 0, t);
        }
        Assertions.assertEquals(VillagerTradeOutcome.Status.RESTOCK_TIMEOUT, s.failStatus());
        Assertions.assertEquals(FailureReason.TIMEOUT, s.failReason());
    }

    @Test
    void soldOutWithoutWorkstationFallsBackImmediatelyEvenWithPatience() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 1200, 0);
        VillagerTradePlanner p = planner(request(24, opts), null);
        librarian(p, "stuck", 2, 0, 1, false, 0, book(0, 10, "minecraft:mending", 12, 12));
        librarian(p, "ok", 5, 0, 1, true, 0, book(0, 20, "minecraft:mending", 0, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 0);
        Assertions.assertEquals(VillagerTradePlanner.StepType.TRADE, s.type());
        Assertions.assertEquals("ok", s.merchantId());
    }

    @Test
    void phase11SoldOutWithDefaultOptionsFailsImmediately() {
        VillagerTradePlanner p = planner(request(20, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "only", 3, 0, 1, true, 0, book(0, 14, "minecraft:mending", 12, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 0);
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, s.type());
        Assertions.assertEquals(VillagerTradeOutcome.Status.SOLD_OUT, s.failStatus());
    }

    // ------------------------------------------------------------------ Fixture C

    private static Function<MerchantRecord, LecternSafetyPolicy.Verdict> alwaysSafe() {
        return m -> LecternSafetyPolicy.Verdict.safe(new LecternSafetyPolicy.Lectern(1, 64, 1, false));
    }

    @Test
    void fixtureCRerollsUntilTargetAppearsThenBuys() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 0, 5);
        VillagerTradePlanner p = planner(request(24, opts), alwaysSafe());
        librarian(p, "novice", 3, 0, 1, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));

        int rerolls = 0;
        long t = 1;
        VillagerTradePlanner.Step s = p.next(inv(), 0, t);
        while (s.type() == VillagerTradePlanner.StepType.REROLL) {
            Assertions.assertEquals("novice", s.merchantId());
            p.recordRerollStarted("novice");
            p.recordRerollFinished("novice");
            rerolls++;
            s = p.next(inv(), 0, ++t);
            Assertions.assertEquals(VillagerTradePlanner.StepType.INSPECT, s.type());
            boolean hit = rerolls == 3;
            p.recordInspection("novice", List.of(hit ? book(0, 16, "minecraft:mending", 0, 12)
                    : book(0, 9, "minecraft:sharpness", 0, 12)), 0, 1, true, t);
            s = p.next(inv(), 0, t);
        }
        Assertions.assertEquals(VillagerTradePlanner.StepType.TRADE, s.type());
        Assertions.assertEquals(3, rerolls);
        Assertions.assertEquals(3, p.rerollsStarted());
    }

    @Test
    void rerollStopsCleanlyAtLimit() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 0, 2);
        VillagerTradePlanner p = planner(request(24, opts), alwaysSafe());
        librarian(p, "novice", 3, 0, 1, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));
        long t = 1;
        VillagerTradePlanner.Step s = p.next(inv(), 0, t);
        int rerolls = 0;
        while (s.type() == VillagerTradePlanner.StepType.REROLL) {
            p.recordRerollStarted("novice");
            p.recordRerollFinished("novice");
            rerolls++;
            p.next(inv(), 0, ++t);
            p.recordInspection("novice", List.of(book(0, 9, "minecraft:sharpness", 0, 12)), 0, 1, true, t);
            s = p.next(inv(), 0, t);
        }
        Assertions.assertEquals(2, rerolls);
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, s.type());
        Assertions.assertEquals(VillagerTradeOutcome.Status.REROLL_EXHAUSTED, s.failStatus());
    }

    @Test
    void rerollIsNeverStartedUnlessOptedIn() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), alwaysSafe());
        librarian(p, "novice", 3, 0, 1, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, s.type());
        Assertions.assertEquals(VillagerTradeOutcome.Status.OFFER_UNAVAILABLE, s.failStatus());
    }

    @Test
    void lockedLibrariansAreNeverRerolledAndSpendNothing() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 0, 5);
        int[] resolverCalls = {0};
        VillagerTradePlanner p = planner(request(24, opts), m -> {
            resolverCalls[0]++;
            return LecternSafetyPolicy.Verdict.safe(new LecternSafetyPolicy.Lectern(0, 0, 0, false));
        });
        librarian(p, "traded", 3, 7, 1, true, 0, book(0, 40, "minecraft:mending", 0, 12));
        librarian(p, "leveled", 5, 0, 2, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, s.type());
        Assertions.assertEquals(VillagerTradeOutcome.Status.REROLL_REFUSED, s.failStatus());
        Assertions.assertEquals(0, resolverCalls[0], "locked villagers must not even reach the lectern resolver");
        Assertions.assertTrue(s.detail().contains("locked"), s.detail());
        Assertions.assertEquals(0, p.rerollsStarted());
    }

    @Test
    void unsafeLecternRefusesReroll() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 0, 5);
        VillagerTradePlanner p = planner(request(24, opts),
                m -> LecternSafetyPolicy.Verdict.unsafe("villager lib-x (locked) is 1.2 blocks from the lectern"));
        librarian(p, "novice", 3, 0, 1, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals(VillagerTradeOutcome.Status.REROLL_REFUSED, s.failStatus());
        Assertions.assertTrue(s.detail().contains("locked"));
    }

    @Test
    void missingInputsNeverTriggersAReroll() {
        VillagerTradeOptions opts = new VillagerTradeOptions(32, 0, 5);
        VillagerTradePlanner p = planner(request(24, opts), alwaysSafe());
        TradeInventorySnapshot noBooks = new TradeInventorySnapshot(0, 0, 40, Map.of("minecraft:emerald", 40), true, false);
        librarian(p, "novice", 3, 0, 1, true, 0, book(0, 12, "minecraft:mending", 0, 12));
        VillagerTradePlanner.Step s = p.next(noBooks, 0, 1);
        Assertions.assertEquals(VillagerTradeOutcome.Status.MISSING_INPUTS, s.failStatus());
    }

    // ------------------------------------------------------------------ failure cases

    @Test
    void allOverBudgetReportsOverBudgetWithoutSpending() {
        VillagerTradePlanner p = planner(request(20, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "a", 3, 0, 1, true, 0, book(0, 30, "minecraft:mending", 0, 12));
        librarian(p, "b", 4, 5, 2, true, 0, book(0, 28, "minecraft:mending", 0, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, s.type());
        Assertions.assertEquals(VillagerTradeOutcome.Status.OVER_BUDGET, s.failStatus());
        Assertions.assertEquals(28, s.cheapestSeen());
        Assertions.assertTrue(s.detail().contains("lib-a") && s.detail().contains("lib-b"), s.detail());
    }

    @Test
    void mixedFailuresReportEveryMerchantsReason() {
        VillagerTradePlanner p = planner(request(20, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "a", 3, 0, 1, true, 0, book(0, 30, "minecraft:mending", 0, 12));
        librarian(p, "b", 4, 0, 1, true, 0, book(0, 5, "minecraft:unbreaking", 0, 12));
        librarian(p, "c", 6, 0, 1, true, 0, book(0, 10, "minecraft:mending", 12, 12));
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals(VillagerTradeOutcome.Status.NO_ELIGIBLE_MERCHANT, s.failStatus());
        Assertions.assertTrue(s.detail().contains("over budget"));
        Assertions.assertTrue(s.detail().contains("no offer"));
        Assertions.assertTrue(s.detail().contains("sold out"));
    }

    @Test
    void noVillagersReportsUnavailable() {
        VillagerTradePlanner p = planner(request(20, VillagerTradeOptions.DEFAULT), null);
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals(VillagerTradeOutcome.Status.VILLAGER_UNAVAILABLE, s.failStatus());
    }

    @Test
    void unemployedVillagersAreSkippedAndUnreachableOnesNeverTraded() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        p.observe("idle", "idle", 1, "minecraft:none", 1);
        p.observe("far", "far", 2, "minecraft:librarian", 1);
        VillagerTradePlanner.Step s = p.next(inv(), 0, 1);
        Assertions.assertEquals("far", s.merchantId());
        p.markUnreachable("far", "no path");
        s = p.next(inv(), 0, 2);
        Assertions.assertEquals(VillagerTradeOutcome.Status.VILLAGER_UNAVAILABLE, s.failStatus());
    }

    @Test
    void repeatedTradeAbortsBlockAMerchantInsteadOfLooping() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "flaky", 3, 0, 1, true, 0, book(0, 12, "minecraft:mending", 0, 12));
        for (int i = 0; i < VillagerTradePlanner.MAX_TRADE_ATTEMPTS_PER_MERCHANT; i++) {
            VillagerTradePlanner.Step s = p.next(inv(), 0, i + 1);
            Assertions.assertEquals(VillagerTradePlanner.StepType.TRADE, s.type());
            p.recordTradeAttempt("flaky");
            p.recordTradeAborted("flaky");
            p.recordInspection("flaky", List.of(book(0, 12, "minecraft:mending", 0, 12)), 0, 1, true, i + 1);
        }
        Assertions.assertEquals(VillagerTradePlanner.StepType.FAIL, p.next(inv(), 0, 10).type());
    }

    @Test
    void surveyIsBoundedByMerchantCap() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        for (int i = 0; i < 40; i++) {
            p.observe("m" + i, "m" + i, i, "minecraft:librarian", 1);
        }
        Assertions.assertEquals(VillagerTradePlanner.MAX_SURVEY_MERCHANTS, p.merchants().size());
    }

    // ------------------------------------------------------------------ lectern safety

    private static MerchantRecord inspectedNovice(String id) {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        librarian(p, id, 1, 0, 1, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));
        return p.merchant(id);
    }

    private static LecternSafetyPolicy.Point at(double x, double y, double z) {
        return new LecternSafetyPolicy.Point(x, y, z);
    }

    @Test
    void lecternInOwnCellNextToNeighboursIsSafe() {
        MerchantRecord v = inspectedNovice("v");
        // Villager at x=0.5 beside lectern at x=1; neighbour cell two blocks over has its own lectern at x=4.
        LecternSafetyPolicy.Verdict verdict = LecternSafetyPolicy.evaluate(v, at(0.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(1, 64, 0, false), new LecternSafetyPolicy.Lectern(4, 64, 0, false)),
                List.of(new LecternSafetyPolicy.Neighbor("n", "lib-n", at(3.5, 64, 0.5), true)));
        Assertions.assertTrue(verdict.safe(), verdict.reason());
        Assertions.assertEquals(1, verdict.x());
    }

    @Test
    void neighbourEquallyCloseToTheLecternMakesItUnsafe() {
        MerchantRecord v = inspectedNovice("v");
        LecternSafetyPolicy.Verdict verdict = LecternSafetyPolicy.evaluate(v, at(0.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(1, 64, 0, false)),
                List.of(new LecternSafetyPolicy.Neighbor("n", "lib-n", at(1.5, 64, 1.5), true)));
        Assertions.assertFalse(verdict.safe());
        Assertions.assertTrue(verdict.reason().contains("lib-n"));
    }

    @Test
    void villagerIdlingAFewBlocksFromItsOwnLecternIsStillRecognised() {
        MerchantRecord v = inspectedNovice("v");
        LecternSafetyPolicy.Verdict verdict = LecternSafetyPolicy.evaluate(v, at(5.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(1, 64, 0, false)),
                List.of(new LecternSafetyPolicy.Neighbor("n", "lib-n", at(-9.5, 64, 0.5), true)));
        Assertions.assertTrue(verdict.safe(), verdict.reason());
        // The same distance is refused when a locked neighbour is just as close to that lectern.
        Assertions.assertFalse(LecternSafetyPolicy.evaluate(v, at(5.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(1, 64, 0, false)),
                List.of(new LecternSafetyPolicy.Neighbor("n", "lib-n", at(-2.5, 64, 0.5), true))).safe());
    }

    @Test
    void ambiguousLecternsAreRefused() {
        MerchantRecord v = inspectedNovice("v");
        LecternSafetyPolicy.Verdict verdict = LecternSafetyPolicy.evaluate(v, at(0.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(1, 64, 0, false), new LecternSafetyPolicy.Lectern(-1, 64, 0, false)),
                List.of());
        Assertions.assertFalse(verdict.safe());
        Assertions.assertTrue(verdict.reason().contains("ambiguous"));
    }

    @Test
    void lecternHoldingABookOrTooFarIsRefused() {
        MerchantRecord v = inspectedNovice("v");
        Assertions.assertFalse(LecternSafetyPolicy.evaluate(v, at(0.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(1, 64, 0, true)), List.of()).safe());
        Assertions.assertFalse(LecternSafetyPolicy.evaluate(v, at(0.5, 64, 0.5),
                List.of(new LecternSafetyPolicy.Lectern(9, 64, 0, false)), List.of()).safe());
        Assertions.assertFalse(LecternSafetyPolicy.evaluate(v, at(0.5, 64, 0.5), List.of(), List.of()).safe());
    }

    @Test
    void lockedOrUnknownVillagersAreRefusedBeforeAnyGeometry() {
        VillagerTradePlanner p = planner(request(24, VillagerTradeOptions.DEFAULT), null);
        librarian(p, "traded", 1, 3, 1, true, 0, book(0, 9, "minecraft:unbreaking", 0, 12));
        p.observe("fresh", "fresh", 2, "minecraft:librarian", 1);
        LecternSafetyPolicy.Lectern l = new LecternSafetyPolicy.Lectern(1, 64, 0, false);
        Assertions.assertFalse(LecternSafetyPolicy.evaluate(p.merchant("traded"), at(0.5, 64, 0.5), List.of(l), List.of()).safe());
        Assertions.assertFalse(LecternSafetyPolicy.evaluate(p.merchant("fresh"), at(0.5, 64, 0.5), List.of(l), List.of()).safe());
    }

    // ------------------------------------------------------------------ reroll cycle

    private static LecternRerollCycle.Observation obs(boolean lectern, int items, String profession) {
        return new LecternRerollCycle.Observation(lectern, items, profession);
    }

    @Test
    void rerollCycleHappyPath() {
        LecternRerollCycle c = new LecternRerollCycle();
        Assertions.assertEquals(LecternRerollCycle.Command.BREAK, c.step(obs(true, 0, "minecraft:librarian"), 0).command());
        Assertions.assertEquals(LecternRerollCycle.Command.PICKUP, c.step(obs(false, 0, "minecraft:librarian"), 20).command());
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(false, 1, "minecraft:librarian"), 30).command());
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, c.step(obs(false, 1, "minecraft:none"), 60).command());
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(true, 0, "minecraft:none"), 80).command());
        LecternRerollCycle.Decision done = c.step(obs(true, 0, "minecraft:librarian"), 200);
        Assertions.assertEquals(LecternRerollCycle.Command.DONE, done.command());
        Assertions.assertTrue(c.isComplete());
        Assertions.assertTrue(done.workstationPresent());
    }

    @Test
    void professionThatNeverResetRestoresTheLecternAndFails() {
        LecternRerollCycle c = new LecternRerollCycle(new LecternRerollCycle.Timeouts(100, 100, 100, 100, 100));
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(false, 1, "minecraft:librarian"), 50).command());
        // Unemployed timeout -> restoring: place the lectern back.
        LecternRerollCycle.Decision d = c.step(obs(false, 1, "minecraft:librarian"), 200);
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, d.command());
        Assertions.assertEquals(LecternRerollCycle.Phase.RESTORING, c.phase());
        d = c.step(obs(true, 0, "minecraft:librarian"), 210);
        Assertions.assertEquals(LecternRerollCycle.Command.FAIL, d.command());
        Assertions.assertTrue(d.workstationPresent(), "failure leaves the workstation in place");
        Assertions.assertTrue(c.failure().contains("kept profession"));
    }

    @Test
    void placingWaitsWhileAVillagerStandsInTheLecternSpot() {
        LecternRerollCycle c = new LecternRerollCycle();
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, c.step(obs(false, 1, "minecraft:none"), 40).command());
        LecternRerollCycle.Decision blocked = c.step(new LecternRerollCycle.Observation(false, 1, "minecraft:none", true), 50);
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, blocked.command());
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, c.step(obs(false, 1, "minecraft:none"), 60).command());
    }

    @Test
    void placingStepsAwayWhenThePlayerStandsInTheLecternSpot() {
        LecternRerollCycle c = new LecternRerollCycle();
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        LecternRerollCycle.Decision d = c.step(new LecternRerollCycle.Observation(false, 1, "minecraft:none", false, true), 40);
        Assertions.assertEquals(LecternRerollCycle.Command.STEP_AWAY, d.command());
        // Player out of the way and a villager inside the spot: wait, then place.
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT,
                c.step(new LecternRerollCycle.Observation(false, 1, "minecraft:none", true, false), 50).command());
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, c.step(obs(false, 1, "minecraft:none"), 60).command());
    }

    @Test
    void vanishedVillagerStillRestoresTheWorkstation() {
        LecternRerollCycle c = new LecternRerollCycle();
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        LecternRerollCycle.Decision d = c.step(obs(false, 1, null), 20);
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, d.command());
        Assertions.assertEquals(LecternRerollCycle.Command.FAIL, c.step(obs(true, 0, null), 30).command());
    }

    @Test
    void transientZeroLecternCountDuringPlacementIsRidden() {
        LecternRerollCycle c = new LecternRerollCycle();
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, c.step(obs(false, 1, "minecraft:none"), 20).command());
        // The server rejected a predicted placement: the stack reads 0 for a few ticks, then resyncs.
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(false, 0, "minecraft:none"), 30).command());
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(false, 0, "minecraft:none"), 50).command());
        Assertions.assertEquals(LecternRerollCycle.Command.PLACE, c.step(obs(false, 1, "minecraft:none"), 60).command());
        Assertions.assertEquals(LecternRerollCycle.Phase.PLACING, c.phase());
    }

    @Test
    void persistentlyMissingLecternItemStillFailsAfterTheGrace() {
        LecternRerollCycle c = new LecternRerollCycle();
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        c.step(obs(false, 1, "minecraft:none"), 20);
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(false, 0, "minecraft:none"), 30).command());
        Assertions.assertEquals(LecternRerollCycle.Command.FAIL, c.step(obs(false, 0, "minecraft:none"), 100).command());
    }

    @Test
    void lostLecternItemIsReportedNotHidden() {
        LecternRerollCycle c = new LecternRerollCycle(new LecternRerollCycle.Timeouts(100, 50, 100, 100, 100));
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        Assertions.assertEquals(LecternRerollCycle.Command.PICKUP, c.step(obs(false, 0, "minecraft:librarian"), 10).command());
        LecternRerollCycle.Decision d = c.step(obs(false, 0, "minecraft:librarian"), 100);
        Assertions.assertEquals(LecternRerollCycle.Command.FAIL, d.command());
        Assertions.assertFalse(d.workstationPresent());
        Assertions.assertTrue(c.lecternWasBroken());
    }

    @Test
    void resumeGivesTheCurrentPhaseAFreshBudget() {
        LecternRerollCycle c = new LecternRerollCycle(new LecternRerollCycle.Timeouts(100, 100, 100, 100, 100));
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        c.step(obs(false, 1, "minecraft:librarian"), 10);
        c.step(obs(false, 1, "minecraft:librarian"), 20);
        // Long interruption, then resume: the unemployed wait must not time out instantly.
        c.onResume(5000);
        Assertions.assertEquals(LecternRerollCycle.Command.WAIT, c.step(obs(false, 1, "minecraft:librarian"), 5001).command());
    }

    @Test
    void breakTimeoutLeavesWorkstationUntouched() {
        LecternRerollCycle c = new LecternRerollCycle(new LecternRerollCycle.Timeouts(50, 100, 100, 100, 100));
        c.step(obs(true, 0, "minecraft:librarian"), 0);
        LecternRerollCycle.Decision d = c.step(obs(true, 0, "minecraft:librarian"), 60);
        Assertions.assertEquals(LecternRerollCycle.Command.FAIL, d.command());
        Assertions.assertTrue(d.workstationPresent());
        Assertions.assertFalse(c.lecternWasBroken());
    }

    // ------------------------------------------------------------------ parser

    @Test
    void parserReadsSearchWaitRerollModifiers() {
        TradeRequestParser.ParsedGetTarget t = TradeRequestParser.parseExpression(
                "enchanted_book{mending} 1 max_emeralds=24 search=20 wait=90 reroll=12");
        Assertions.assertEquals(24, t.maxEmeralds());
        Assertions.assertEquals(20, t.options().searchRadius());
        Assertions.assertEquals(1800L, t.options().restockWaitTicks());
        Assertions.assertEquals(12, t.options().maxRerolls());
        VillagerTradeRequest r = t.toTradeRequest();
        Assertions.assertTrue(r.options().allowsReroll() && r.options().allowsRestockWait());
    }

    @Test
    void parserDefaultsKeepPhase11Behaviour() {
        VillagerTradeRequest r = TradeRequestParser.parseExpression("enchanted_book{mending} 1 max_emeralds=20").toTradeRequest();
        Assertions.assertTrue(r.options().isDefault());
        Assertions.assertFalse(r.options().allowsReroll());
        Assertions.assertFalse(r.options().allowsRestockWait());
    }

    @Test
    void parserRejectsOutOfRangeOptions() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> TradeRequestParser.parseExpression("enchanted_book{mending} reroll=500"));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> TradeRequestParser.parseExpression("enchanted_book{mending} wait=-3"));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> TradeRequestParser.parseExpression("enchanted_book{mending} search=0"));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> TradeRequestParser.parseExpression("enchanted_book{mending} wait=999999"));
    }

    @Test
    void requestEqualityIncludesOptions() {
        VillagerTradeRequest a = request(24, VillagerTradeOptions.DEFAULT);
        VillagerTradeRequest b = request(24, new VillagerTradeOptions(32, 0, 3));
        Assertions.assertNotEquals(a, b);
        Assertions.assertEquals(a, request(24, VillagerTradeOptions.DEFAULT));
    }
}

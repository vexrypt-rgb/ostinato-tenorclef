package adris.altoclef.tasks.replenish;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Two couriers sharing one {@link CourierClaimLedger} against a simulated home chest and work-site chests:
 * concurrent demand, source shortage with crafting, missing crafting inputs, and courier failover.
 */
class MultiCourierReplenishmentTest {

    private static final String SRC_KEY = "c:o:0,64,0";
    private static final CraftShortfallPlanner.Recipe TORCH =
            new CraftShortfallPlanner.Recipe("torch", 4, Map.of("coal", 1, "stick", 1));

    private static final class World {
        int home;
        final Map<String, Integer> sites = new HashMap<>();
        final Map<String, Integer> supplies = new HashMap<>();
        long now = 10_000L;
        int minHome;
        int withdrawn;
        int deposited;
        int returned;
        int crafted;
        final CourierClaimLedger ledger = new CourierClaimLedger(new CourierClaimLedger.MemoryStore(), 15_000L, 90_000L);
        final List<Courier> couriers = new ArrayList<>();

        World(int home) {
            this.home = home;
            this.minHome = home;
        }

        Courier courier(String id, String site, int craftCap) {
            ReplenishmentRule rule = new ReplenishmentRule("torch", "home", site, 32, 64, 16, 64, 1_000L, craftCap);
            CourierCoordination coord = new CourierCoordination(ledger, id, "torch", SRC_KEY, "c:o:" + site);
            Courier c = new Courier(id, site, new ReplenishmentSession(rule, null, coord));
            c.session.reconcileOnStartOrResume(0, now);
            couriers.add(c);
            return c;
        }

        void step(Courier c) {
            ReplenishmentSession s = c.session;
            s.tickScheduler(now, c.inv);
            switch (s.phase()) {
                case CHECK_DEST, DELIVER_DEST -> {
                    int init = sites.get(c.site);
                    ReplenishmentSession.ScreenPlan plan = s.onDestinationOpened(init, 27 * 64 - init, c.inv, now);
                    int moved = 0;
                    if (plan.kind() == ReplenishmentSession.ScreenActionKind.DEPOSIT) {
                        moved = Math.min(plan.exactAmount(), c.inv);
                        c.inv -= moved;
                        sites.merge(c.site, moved, Integer::sum);
                        deposited += moved;
                    }
                    s.onDestinationVisitFinished(init, sites.get(c.site), moved, 27 * 64 - sites.get(c.site), c.inv, now);
                }
                case WITHDRAW_SOURCE, RETURN_SURPLUS -> {
                    boolean isReturn = s.phase() == ReplenishmentSession.Phase.RETURN_SURPLUS;
                    int init = home;
                    ReplenishmentSession.ScreenPlan plan = s.onSourceOpened(home, 27 * 64 - home, 36 * 64 - c.inv, c.inv, now);
                    int moved = 0;
                    if (plan.kind() == ReplenishmentSession.ScreenActionKind.WITHDRAW) {
                        moved = Math.min(plan.exactAmount(), home);
                        home -= moved;
                        c.inv += moved;
                        withdrawn += moved;
                        minHome = Math.min(minHome, home);
                    } else if (plan.kind() == ReplenishmentSession.ScreenActionKind.DEPOSIT) {
                        moved = Math.min(plan.exactAmount(), c.inv);
                        c.inv -= moved;
                        home += moved;
                        returned += moved;
                    }
                    s.onSourceVisitFinished(init, home, moved, isReturn, 36 * 64 - c.inv, c.inv, now);
                }
                case ACQUIRE_SHORTFALL -> {
                    CraftShortfallPlanner.Plan plan = CraftShortfallPlanner.plan(TORCH, s.acquireRequest(), supplies);
                    s.onAcquisitionPlanned(plan.produced(), plan.describeMissing(), c.inv, now);
                    if (s.phase() == ReplenishmentSession.Phase.ACQUIRE_SHORTFALL) {
                        supplies.merge("coal", -plan.crafts(), Integer::sum);
                        supplies.merge("stick", -plan.crafts(), Integer::sum);
                        c.inv += plan.produced();
                        crafted += plan.produced();
                        s.onAcquisitionFinished(plan.produced(), c.inv, now);
                    }
                }
                default -> {
                }
            }
        }

        /** Round-robin until every active courier is idle/backing off (or a bound is hit). */
        void settle(Courier... who) {
            for (int round = 0; round < 400; round++) {
                boolean allQuiet = true;
                for (Courier c : who) {
                    step(c);
                    var ph = c.session.phase();
                    allQuiet &= ph == ReplenishmentSession.Phase.IDLE_MONITORING
                            || ph == ReplenishmentSession.Phase.BACKOFF || c.session.isTerminal();
                }
                now += 200L;
                if (allQuiet) {
                    return;
                }
            }
            fail("did not settle");
        }

        int totalCarried() {
            return couriers.stream().mapToInt(c -> c.inv).sum();
        }
    }

    private static final class Courier {
        final String id;
        final String site;
        final ReplenishmentSession session;
        int inv;

        Courier(String id, String site, ReplenishmentSession session) {
            this.id = id;
            this.site = site;
            this.session = session;
        }
    }

    @Test
    void twoCouriersTwoWorksitesBothReachTargetWithoutBreachingReserve() {
        World w = new World(300);
        w.sites.put("quarry_a", 10);
        w.sites.put("quarry_b", 20);
        Courier a = w.courier("alice", "quarry_a", 0);
        Courier b = w.courier("bob", "quarry_b", 0);
        w.settle(a, b);
        assertEquals(64, w.sites.get("quarry_a"));
        assertEquals(64, w.sites.get("quarry_b"));
        assertEquals(300 - 54 - 44, w.home);
        assertTrue(w.minHome >= 16, "home never dipped below the reserve, saw " + w.minHome);
        assertEquals(w.withdrawn, w.deposited, "everything withdrawn was delivered exactly once");
        assertEquals(0, w.totalCarried());
    }

    @Test
    void twoCouriersOneHeavilyConsumedQuarryDeliverTheDeficitOnce() {
        World w = new World(300);
        w.sites.put("quarry", 0);
        Courier a = w.courier("alice", "quarry", 0);
        Courier b = w.courier("bob", "quarry", 0);
        w.settle(a, b);
        assertEquals(64, w.sites.get("quarry"), "no over-delivery");
        assertEquals(64, w.withdrawn);
        assertEquals(64, w.deposited);
        assertEquals(236, w.home);
        assertEquals(0, w.totalCarried());
        int peerCovered = a.session.metrics().snapshot().peerCovered() + b.session.metrics().snapshot().peerCovered();
        assertTrue(peerCovered >= 1, "the second courier recognised the first one's reservation");
    }

    @Test
    void consumptionWhileCouriersAreOutIsPickedUpWithoutDoubleFetch() {
        World w = new World(500);
        w.sites.put("quarry", 0);
        Courier a = w.courier("alice", "quarry", 0);
        Courier b = w.courier("bob", "quarry", 0);
        for (int cycle = 0; cycle < 5; cycle++) {
            w.sites.put("quarry", Math.min(w.sites.get("quarry"), 20));
            w.settle(a, b);
            assertEquals(64, w.sites.get("quarry"), "cycle " + cycle);
            w.now += 5_000L;
        }
        assertTrue(w.minHome >= 16);
        assertEquals(w.withdrawn, w.deposited + w.returned + w.totalCarried());
    }

    @Test
    void sourceShortageWithoutCraftingStaysAtReserveAndReports() {
        World w = new World(40);
        w.sites.put("quarry_a", 0);
        w.sites.put("quarry_b", 0);
        Courier a = w.courier("alice", "quarry_a", 0);
        Courier b = w.courier("bob", "quarry_b", 0);
        w.settle(a, b);
        assertEquals(16, w.home, "exactly the surplus 24 left home");
        assertEquals(24, w.sites.get("quarry_a") + w.sites.get("quarry_b"));
        assertTrue(w.minHome >= 16);
        assertEquals(0, w.crafted);
    }

    @Test
    void shortageCraftsExactlyTheShortfallAndDelivers() {
        World w = new World(30); // surplus 14
        w.sites.put("quarry", 10); // deficit 54
        w.supplies.put("coal", 20);
        w.supplies.put("stick", 20);
        Courier a = w.courier("alice", "quarry", 64);
        w.settle(a);
        assertEquals(64, w.sites.get("quarry"));
        assertEquals(16, w.home, "reserve untouched");
        assertEquals(40, w.crafted, "54 needed - 14 from home");
        assertEquals(10, 20 - w.supplies.get("coal"), "10 crafts of 4");
        assertEquals(1, a.session.metrics().snapshot().craftOperations());
        assertEquals(40, a.session.metrics().snapshot().itemsCrafted());
        assertEquals(40, a.session.acquiredTotal());
    }

    @Test
    void craftRoundingSurplusGoesBackHomeNotToWaste() {
        World w = new World(29); // surplus 13
        w.sites.put("quarry", 10); // deficit 54 -> shortfall 41 -> 11 crafts = 44
        w.supplies.put("coal", 20);
        w.supplies.put("stick", 20);
        Courier a = w.courier("alice", "quarry", 64);
        w.settle(a);
        assertEquals(64, w.sites.get("quarry"));
        assertEquals(44, w.crafted);
        assertEquals(16 + 3, w.home, "3 crafted extras were returned, reserve respected");
        assertEquals(0, w.totalCarried());
    }

    @Test
    void missingCraftInputsAreReportedExactlyAndTheCourierBacksOff() {
        World w = new World(16); // exactly at reserve
        w.sites.put("quarry", 10);
        w.supplies.put("coal", 1);
        Courier a = w.courier("alice", "quarry", 64);
        w.settle(a);
        assertEquals(ReplenishmentSession.Phase.BACKOFF, a.session.phase());
        assertTrue(a.session.lastReport().contains("missing 13 coal, 14 stick"), a.session.lastReport());
        assertEquals(16, w.home);
        assertEquals(10, w.sites.get("quarry"));
        assertEquals(0, w.crafted);
        assertEquals(1, a.session.metrics().snapshot().acquisitionShortages());

        // Backs off instead of hammering the chests.
        int visits = a.session.metrics().snapshot().sourceVisits();
        int opens = a.session.metrics().snapshot().totalChestOpens();
        for (int i = 0; i < 20; i++) { // 4 s of game time, backoff is 5 s
            w.step(a);
            w.now += 200L;
        }
        assertEquals(visits, a.session.metrics().snapshot().sourceVisits());
        assertEquals(opens, a.session.metrics().snapshot().totalChestOpens());
        assertTrue(w.minHome >= 16);
    }

    @Test
    void partialInputsCraftWhatTheyCanDeliverAndReportTheRest() {
        World w = new World(16);
        w.sites.put("quarry", 10);
        w.supplies.put("coal", 3);
        w.supplies.put("stick", 5);
        Courier a = w.courier("alice", "quarry", 64);
        w.settle(a);
        assertEquals(22, w.sites.get("quarry"), "12 crafted torches delivered");
        assertEquals(ReplenishmentSession.Phase.BACKOFF, a.session.phase());
        assertTrue(a.session.lastReport().contains("remaining deficit=42") || a.session.lastReport().contains("partial refill"),
                a.session.lastReport());
        assertEquals(16, w.home);
    }

    @Test
    void craftBudgetCapsHowMuchTheCourierMakes() {
        World w = new World(16);
        w.sites.put("quarry", 0);
        w.supplies.put("coal", 99);
        w.supplies.put("stick", 99);
        Courier a = w.courier("alice", "quarry", 8);
        w.settle(a);
        assertEquals(8, w.crafted);
        assertEquals(8, w.sites.get("quarry"));
        assertEquals(8, a.session.acquiredTotal());
        // Budget spent: the next shortage does not craft any more.
        w.now += 20_000L;
        w.sites.put("quarry", 0);
        w.settle(a);
        assertEquals(8, w.crafted, "cap is a lifetime budget for the rule");
        assertEquals(16, w.home);
    }

    @Test
    void courierDisconnectsMidTransitAndThePeerFinishesTheVerifiedDeficit() {
        World w = new World(300);
        w.sites.put("quarry", 10);
        Courier a = w.courier("alice", "quarry", 0);
        Courier b = w.courier("bob", "quarry", 0);

        // alice claims and withdraws, then vanishes with the torches in her inventory.
        w.step(a); // CHECK_DEST -> claims 54
        w.step(a); // WITHDRAW_SOURCE
        assertEquals(54, a.inv);
        assertEquals(ReplenishmentSession.Phase.DELIVER_DEST, a.session.phase());
        assertEquals(246, w.home);

        // While alice is alive, bob must not fetch the same deficit.
        for (int i = 0; i < 10; i++) {
            w.step(b);
            w.now += 200L;
        }
        assertEquals(246, w.home, "bob stood down while alice's reservation was live");
        assertEquals(10, w.sites.get("quarry"));

        // alice disconnects: nobody steps her again. Her claim stops being renewed and expires.
        w.now += 20_000L;
        w.settle(b);
        assertEquals(64, w.sites.get("quarry"), "bob covered the verified deficit");
        assertEquals(246 - 54, w.home);
        assertTrue(w.minHome >= 16);
        assertTrue(w.ledger.stats(w.now).expiredClaims() >= 1);
        assertTrue(b.session.metrics().snapshot().peerCovered() >= 1);
        assertTrue(b.session.metrics().snapshot().staleClaimsExpired() >= 1, b.session.metrics().summary());
    }

    @Test
    void cancellingACourierReleasesItsReservationImmediately() {
        World w = new World(300);
        w.sites.put("quarry", 0);
        Courier a = w.courier("alice", "quarry", 0);
        Courier b = w.courier("bob", "quarry", 0);
        w.step(a); // claims 64
        w.step(b);
        assertEquals(ReplenishmentSession.Phase.IDLE_MONITORING, b.session.phase());
        a.session.cancel(w.now);
        w.now += 1_500L;
        w.settle(b);
        assertEquals(64, w.sites.get("quarry"));
    }

    @Test
    void restartedCourierResumesCarriedDeliveryAgainstAFreshClaim() {
        World w = new World(300);
        w.sites.put("quarry", 10);
        ReplenishmentJournal.MemoryStore journal = new ReplenishmentJournal.MemoryStore();
        ReplenishmentRule rule = new ReplenishmentRule("torch", "home", "quarry", 32, 64, 16, 64, 1_000L, 0);
        CourierCoordination coord = new CourierCoordination(w.ledger, "alice", "torch", SRC_KEY, "c:o:quarry");
        ReplenishmentSession first = new ReplenishmentSession(rule, journal, coord);
        Courier a = new Courier("alice", "quarry", first);
        w.couriers.add(a);
        first.reconcileOnStartOrResume(0, w.now);
        w.step(a);
        w.step(a); // withdrew 54
        assertEquals(54, a.inv);

        // Client restart: new session object from the journal, same inventory.
        CourierCoordination coord2 = new CourierCoordination(w.ledger, "alice", "torch", SRC_KEY, "c:o:quarry");
        ReplenishmentSession second = new ReplenishmentSession(rule, journal, coord2);
        Courier a2 = new Courier("alice", "quarry", second);
        a2.inv = a.inv;
        second.reconcileOnStartOrResume(a2.inv, w.now);
        w.settle(a2);
        assertEquals(64, w.sites.get("quarry"));
        assertEquals(0, a2.inv);
        assertEquals(246, w.home, "no second withdrawal");
    }

    @Test
    void peerSkipsTheFutileWalkHomeWhenAnotherCourierJustFoundItDry() {
        World w = new World(16); // exactly at reserve, no crafting inputs anywhere
        w.sites.put("quarry", 10);
        Courier a = w.courier("alice", "quarry", 64);
        Courier b = w.courier("bob", "quarry", 64);
        w.settle(a);
        assertEquals(1, a.session.metrics().snapshot().sourceVisits(), "alice had to look");
        w.now += 600L;
        w.settle(b);
        ReplenishmentMetrics.Snapshot m = b.session.metrics().snapshot();
        assertEquals(0, m.sourceVisits(), "bob did not walk to the home chest");
        assertEquals(0, m.emptyTrips());
        assertEquals(1, m.sourceTripsSkipped());
        assertEquals(ReplenishmentSession.Phase.BACKOFF, b.session.phase());
        assertTrue(b.session.lastReport().contains("missing 14 coal, 14 stick"), b.session.lastReport());
        assertEquals(16, w.home);
    }

    @Test
    void peerThatCanCraftGoesStraightToCraftingAndNeverOpensTheDryHomeChestToWithdraw() {
        World w = new World(16);
        w.sites.put("quarry", 10);
        Courier a = w.courier("alice", "quarry", 0); // cannot craft: finds home dry and reports
        Courier b = w.courier("bob", "quarry", 64);
        w.settle(a);
        w.supplies.put("coal", 20);
        w.supplies.put("stick", 20);
        w.now += 600L;
        w.settle(b);
        assertEquals(0, b.session.metrics().snapshot().sourceVisits(), "no withdrawal visit was made");
        assertEquals(1, b.session.metrics().snapshot().sourceTripsSkipped());
        assertEquals(64, w.sites.get("quarry"));
        assertTrue(w.minHome >= 16);
        assertEquals(0, w.totalCarried());
    }

    @Test
    void peerWithoutCraftingStandsDownInsteadOfWalkingToADryChest() {
        World w = new World(16);
        w.sites.put("quarry_a", 0);
        w.sites.put("quarry_b", 0);
        Courier a = w.courier("alice", "quarry_a", 0);
        Courier b = w.courier("bob", "quarry_b", 0);
        w.settle(a);
        w.now += 600L;
        w.settle(b);
        assertEquals(0, b.session.metrics().snapshot().sourceVisits());
        assertEquals(1, b.session.metrics().snapshot().sourceTripsSkipped());
        assertTrue(b.session.lastReport().contains("not walking there"), b.session.lastReport());
        assertEquals(16, w.home);
    }

    @Test
    void aStaleDryObservationIsNotTrusted() {
        World w = new World(16);
        w.sites.put("quarry", 10);
        Courier a = w.courier("alice", "quarry", 0);
        Courier b = w.courier("bob", "quarry", 0);
        w.settle(a);
        w.home = 200; // a human restocks the home chest
        w.now += CourierClaimLedger.SOURCE_DRY_TTL_MS + 1_000L;
        w.settle(b);
        assertEquals(1, b.session.metrics().snapshot().sourceVisits(), "observation expired, bob checks for himself");
        assertEquals(64, w.sites.get("quarry"));
    }

    @Test
    void anyCourierThatSeesSurplusClearsTheObservationForEveryone() {
        World w = new World(16);
        w.sites.put("quarry_a", 10);
        w.sites.put("quarry_b", 10);
        Courier a = w.courier("alice", "quarry_a", 0);
        w.settle(a); // marks dry
        w.home = 200;
        Courier c = w.courier("carol", "quarry_b", 0);
        // carol must not trust the mark blindly: it is fresh, so she skips; alice's recheck after backoff sees stock.
        w.now += 6_000L;
        w.settle(a);
        assertEquals(64, w.sites.get("quarry_a"));
        assertFalse(w.ledger.isSourceDry("torch", SRC_KEY, w.now), "alice saw surplus and cleared it");
        w.settle(c);
        assertEquals(64, w.sites.get("quarry_b"));
    }
}

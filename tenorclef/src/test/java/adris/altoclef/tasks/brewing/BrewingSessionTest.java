package adris.altoclef.tasks.brewing;

import adris.altoclef.tasksystem.FailureReason;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

/** The session ledger: baselines, produced/requested counts for relative and absolute orders, outcomes. */
public class BrewingSessionTest {

    private static BrewOrder order(String potion, int count, boolean absolute) {
        return new BrewOrder(PotionSpecParser.parse(potion), count, absolute);
    }

    private static BrewingSession session(BrewOrder... orders) {
        return new BrewingSession(BrewRequest.of(List.of(orders)));
    }

    @Test
    void relativeOrdersCountFromWhatWasHeldAtStart() {
        BrewingSession s = session(order("splash healing II", 3, false));
        s.initBaselineIfNeeded(new int[]{2});
        Assertions.assertArrayEquals(new int[]{5}, s.targetTotals());
        Assertions.assertEquals(3, s.requestedTotal());
        Assertions.assertEquals(0, s.producedSoFar(new int[]{2}));
        Assertions.assertEquals(2, s.producedSoFar(new int[]{4}));
        Assertions.assertEquals(3, s.producedSoFar(new int[]{9}), "never reports more than was asked for");
    }

    @Test
    void absoluteOrdersRequestAndReportOnlyTheMissingPotions() {
        BrewingSession s = session(order("splash healing II", 3, true));
        s.initBaselineIfNeeded(new int[]{1});
        Assertions.assertArrayEquals(new int[]{3}, s.targetTotals(), "the target is the total to hold");
        Assertions.assertEquals(2, s.requestedTotal(), "only 2 are missing");
        Assertions.assertEquals(0, s.producedSoFar(new int[]{1}));
        Assertions.assertEquals(1, s.producedSoFar(new int[]{2}));
        Assertions.assertEquals(2, s.producedSoFar(new int[]{3}));
        s.markSuccess(2, "done");
        Assertions.assertEquals(2, s.outcome().requestedCount());
        Assertions.assertEquals(2, s.outcome().producedCount());
    }

    @Test
    void absoluteOrderAlreadySatisfiedAtStartRequestsNothing() {
        BrewingSession s = session(order("splash healing II", 3, true));
        s.initBaselineIfNeeded(new int[]{5});
        Assertions.assertEquals(0, s.requestedTotal());
        Assertions.assertEquals(0, s.producedSoFar(new int[]{5}));
    }

    @Test
    void theBaselineIsFixedAtTheFirstObservationAndSurvivesResume() {
        BrewingSession s = session(order("splash healing II", 3, false), order("extended fire_resistance", 3, true));
        s.initBaselineIfNeeded(new int[]{2, 1});
        s.initBaselineIfNeeded(new int[]{5, 3});   // a resumed task observes more potions: must not move the goal
        Assertions.assertArrayEquals(new int[]{5, 3}, s.targetTotals());
        Assertions.assertEquals(3 + 2, s.requestedTotal());
        Assertions.assertEquals(3 + 2, s.producedSoFar(new int[]{5, 3}));
    }

    @Test
    void failuresCarryTheirStatusReasonAndLiveCounters() {
        BrewingSession s = session(order("splash healing II", 3, false));
        s.initBaselineIfNeeded(new int[]{0});
        s.recordReagentLoad("minecraft:nether_wart");
        s.recordReagentLoad("minecraft:nether_wart");
        s.recordFuelLoad();
        s.recordStageVerified();
        s.markMissingSupplies(0, "missing brewing supplies: glowstone_dust x1");
        BrewingOutcome o = s.outcome();
        Assertions.assertEquals(BrewingOutcome.Status.MISSING_SUPPLIES, o.status());
        Assertions.assertEquals(FailureReason.RESOURCE_MISSING, o.failureReason());
        Assertions.assertTrue(o.isFailure());
        Assertions.assertEquals(2, o.reagentLoads("minecraft:nether_wart"));
        Assertions.assertEquals(1, o.fuelLoads());
        Assertions.assertEquals(1, o.stagesVerified());
        // The first terminal outcome wins: a later cancel must not overwrite the reported blocker.
        s.markCancelled(0, "stopped");
        Assertions.assertEquals(BrewingOutcome.Status.MISSING_SUPPLIES, s.outcome().status());
    }

    @Test
    void conflictAndVerificationFailuresMapToDistinctStatuses() {
        BrewingSession a = session(order("healing", 3, false));
        a.markConflict(0, "bottle slot 0 holds swiftness");
        Assertions.assertEquals(BrewingOutcome.Status.STAND_OCCUPIED, a.outcome().status());
        Assertions.assertEquals(FailureReason.PRECONDITION_FAILED, a.outcome().failureReason());

        BrewingSession b = session(order("healing", 3, false));
        b.markVerificationFailed(0, "slot 1 expected healing but found water");
        Assertions.assertEquals(BrewingOutcome.Status.VERIFICATION_FAILED, b.outcome().status());
        Assertions.assertTrue(b.outcome().isFailure());
    }
}

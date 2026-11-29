package adris.altoclef.tasks.replenish;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CraftShortfallPlannerTest {

    private static final CraftShortfallPlanner.Recipe TORCH =
            new CraftShortfallPlanner.Recipe("torch", 4, Map.of("coal", 1, "stick", 1));

    @Test
    void craftsOnlyWholeBatchesNeededForTheShortfall() {
        CraftShortfallPlanner.Plan p = CraftShortfallPlanner.plan(TORCH, 41, Map.of("coal", 20, "stick", 20));
        assertEquals(11, p.crafts());
        assertEquals(44, p.produced());
        assertTrue(p.complete());
        assertEquals("nothing", p.describeMissing());
    }

    @Test
    void exactMultipleProducesExactlyTheRequest() {
        CraftShortfallPlanner.Plan p = CraftShortfallPlanner.plan(TORCH, 40, Map.of("coal", 99, "stick", 99));
        assertEquals(10, p.crafts());
        assertEquals(40, p.produced());
    }

    @Test
    void reportsExactMissingInputsWhenNothingCanBeCrafted() {
        CraftShortfallPlanner.Plan p = CraftShortfallPlanner.plan(TORCH, 54, Map.of("coal", 1));
        assertEquals(0, p.crafts());
        assertEquals(0, p.produced());
        assertFalse(p.complete());
        assertEquals(Map.of("coal", 13, "stick", 14), p.missing());
        assertEquals("13 coal, 14 stick", p.describeMissing());
    }

    @Test
    void craftsWhatItCanAndReportsTheRest() {
        CraftShortfallPlanner.Plan p = CraftShortfallPlanner.plan(TORCH, 54, Map.of("coal", 3, "stick", 5));
        assertEquals(3, p.crafts());
        assertEquals(12, p.produced());
        assertEquals(Map.of("coal", 11, "stick", 9), p.missing());
    }

    @Test
    void zeroNeedCraftsNothingAndMissesNothing() {
        CraftShortfallPlanner.Plan p = CraftShortfallPlanner.plan(TORCH, 0, Map.of());
        assertEquals(0, p.crafts());
        assertTrue(p.missing().isEmpty());
    }
}

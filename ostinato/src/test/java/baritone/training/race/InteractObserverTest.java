package baritone.training.race;

// Ostinato: the live checklist credits a step only when the world or a screen actually changed.

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class InteractObserverTest {

    @Test
    public void familyPaths() {
        assertEquals("door", InteractFamilies.of("minecraft:oak_door"));
        assertEquals("button", InteractFamilies.of("oak_button"));
        assertEquals("lever", InteractFamilies.of("lever"));
        assertEquals("chest", InteractFamilies.of("chest"));
        assertEquals("furnace", InteractFamilies.of("furnace"));
        assertEquals("crafting", InteractFamilies.of("crafting_table"));
        assertEquals("bed", InteractFamilies.of("red_bed"));
        assertEquals("", InteractFamilies.of("oak_trapdoor"));
        assertEquals("", InteractFamilies.of("trapped_chest"));
        assertEquals("", InteractFamilies.of("blast_furnace"));
        assertEquals("door", InteractFamilies.of("iron_door"));
    }

    @Test
    public void useNeedsARealChange() {
        assertFalse(InteractObserver.used("door", false, false, false));
        assertTrue(InteractObserver.used("door", true, false, false));
        assertFalse(InteractObserver.used("chest", true, false, false));
        assertTrue(InteractObserver.used("chest", false, true, false));
        assertFalse(InteractObserver.used("bed", true, false, false));
        assertTrue(InteractObserver.used("bed", false, false, true));
        assertFalse(InteractObserver.used("unknown", true, true, true));
    }

    @Test
    public void breakAndPlaceNeedTheBeforeAndAfter() {
        assertTrue(InteractObserver.broken(true, true));
        assertFalse(InteractObserver.broken(true, false));
        assertFalse(InteractObserver.broken(false, true));
        assertTrue(InteractObserver.placed(true, true));
        assertFalse(InteractObserver.placed(false, true));
        assertFalse(InteractObserver.placed(true, false));
    }

    @Test
    public void bedUsesLastSoThePlayerIsAwakeForBreakAndPlace() {
        assertEquals("door.use", InteractObserver.step("door", "use"));
        assertEquals("use", InteractObserver.actions("door")[0]);
        assertEquals("break", InteractObserver.actions("bed")[0]);
        assertEquals("use", InteractObserver.actions("bed")[2]);
    }
}

package baritone.headless.inprocess;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** A bot's ping as whole ticks each way on the in-process arena's wire. */
public class LockstepLinkTest {

    private static void assertSplit(int pingMs, int down, int up) {
        LockstepLink link = LockstepLink.forPing("b", pingMs);
        assertEquals("down ticks for " + pingMs + " ms", down, link.downTicks());
        assertEquals("up ticks for " + pingMs + " ms", up, link.upTicks());
    }

    @Test
    public void pingRoundsToWholeTicksWithTheOddTickInbound() {
        assertSplit(0, 0, 0);
        assertSplit(20, 0, 0);   // 0.4 tick
        assertSplit(30, 1, 0);   // 0.6 tick
        assertSplit(50, 1, 0);
        assertSplit(75, 1, 1);   // 1.5 rounds up to 2
        assertSplit(100, 1, 1);
        assertSplit(150, 2, 1);
        assertSplit(240, 3, 2);  // 4.8 -> 5
    }

    @Test
    public void negativePingIsNoPing() {
        assertSplit(-80, 0, 0);
    }

    @Test
    public void negativeTicksAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> new LockstepLink("b", -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new LockstepLink("b", 0, -1));
    }

    @Test
    public void aNewLinkIsQuietAndStill() {
        LockstepLink link = new LockstepLink("b", 2, 1);
        assertEquals(true, link.quiet());
        assertEquals(0L, link.motion());
        assertEquals(false, link.closed());
    }
}

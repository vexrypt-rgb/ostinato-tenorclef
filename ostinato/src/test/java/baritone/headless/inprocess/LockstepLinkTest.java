package baritone.headless.inprocess;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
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

    /**
     * Drives {@code rounds} rounds of one link the way {@link ArenaLockstep} does: begin the round, one frame one way
     * reaches the bot end, then the round's release. Returns, per frame, the round it got through, in arrival order
     * (each as {@code [frameRound, arrivalRound]}).
     */
    private static List<long[]> drive(LockstepLink link, int rounds, boolean inbound) {
        EmbeddedChannel ch = new EmbeddedChannel(link.botEnd);
        List<long[]> got = new ArrayList<>();
        // a few quiet rounds at the end let the last held frames through
        for (long t = 1; t <= rounds + 4; t++) {
            link.begin(t);
            if (t <= rounds && inbound) ch.writeInbound(Long.valueOf(t));
            else if (t <= rounds) ch.writeOutbound(Long.valueOf(t));
            if (inbound) link.releaseIn(t);
            else link.releaseOut(t);
            ch.runPendingTasks();
            for (Object m; (m = inbound ? ch.readInbound() : ch.readOutbound()) != null; ) {
                got.add(new long[]{(Long) m, t});
            }
        }
        ch.finishAndReleaseAll();
        return got;
    }

    private static long[] delays(List<long[]> got) {
        return got.stream().mapToLong(g -> g[1] - g[0]).toArray();
    }

    @Test
    public void noJitterIsExactLockstep() {
        for (boolean inbound : new boolean[]{true, false}) {
            List<long[]> got = drive(LockstepLink.forPing("b", 0), 50, inbound);
            assertEquals(50, got.size());
            for (long d : delays(got)) assertEquals(0L, d);
        }
    }

    @Test
    public void fullJitterHoldsEveryRoundOneTickEachWay() {
        for (boolean inbound : new boolean[]{true, false}) {
            List<long[]> got = drive(new LockstepLink("b", 0, 0, 1.0, 7L), 50, inbound);
            assertEquals(50, got.size());
            for (long d : delays(got)) assertEquals(1L, d);
        }
    }

    @Test
    public void jitterOnTopOfPingAddsAtMostOneTick() {
        List<long[]> got = drive(new LockstepLink("b", 2, 0, 0.5, 3L), 400, true);
        for (long d : delays(got)) assertTrue("delay " + d, d == 2 || d == 3);
    }

    @Test
    public void partialJitterSlipsSomeRoundsAndNeverReorders() {
        for (boolean inbound : new boolean[]{true, false}) {
            List<long[]> got = drive(new LockstepLink("b", 0, 0, 0.25, 11L), 400, inbound);
            assertEquals(400, got.size());
            int slipped = 0;
            for (int i = 0; i < got.size(); i++) {
                assertEquals("frame order", i + 1L, got.get(i)[0]);
                long d = got.get(i)[1] - got.get(i)[0];
                assertTrue("delay " + d, d == 0 || d == 1);
                if (d == 1) slipped++;
            }
            // 400 draws at 0.25: 100 expected, 5 standard deviations is about +-43
            assertTrue("slipped " + slipped, slipped > 57 && slipped < 143);
        }
    }

    @Test
    public void jitterIsSeededPerLink() {
        long[] a = delays(drive(new LockstepLink("b", 0, 0, 0.5, 42L), 200, true));
        long[] b = delays(drive(new LockstepLink("b", 0, 0, 0.5, 42L), 200, true));
        long[] c = delays(drive(new LockstepLink("b", 0, 0, 0.5, 43L), 200, true));
        long[] d = delays(drive(new LockstepLink("c", 0, 0, 0.5, 42L), 200, true));
        assertEquals(java.util.Arrays.toString(a), java.util.Arrays.toString(b));
        assertNotEquals(java.util.Arrays.toString(a), java.util.Arrays.toString(c));
        assertNotEquals("two bots on one seed differ", java.util.Arrays.toString(a), java.util.Arrays.toString(d));
    }

    @Test
    public void jitterOutsideZeroToOneIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new LockstepLink("b", 0, 0, -0.1, 0L));
        assertThrows(IllegalArgumentException.class, () -> new LockstepLink("b", 0, 0, 1.5, 0L));
        assertThrows(IllegalArgumentException.class, () -> new LockstepLink("b", 0, 0, Double.NaN, 0L));
    }
}

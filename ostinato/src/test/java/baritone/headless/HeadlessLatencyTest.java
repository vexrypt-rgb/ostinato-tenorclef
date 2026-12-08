package baritone.headless;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class HeadlessLatencyTest {

    private static EmbeddedChannel channel(int ms) {
        EmbeddedChannel ch = new EmbeddedChannel();
        ch.freezeTime();
        ch.pipeline().addFirst(HeadlessLatency.NAME, new HeadlessLatency(ms));
        return ch;
    }

    private static ByteBuf buf(int b) {
        return Unpooled.wrappedBuffer(new byte[]{(byte) b});
    }

    private static int read(Object o) {
        ByteBuf b = (ByteBuf) o;
        try {
            return b.readByte();
        } finally {
            b.release();
        }
    }

    @Test
    public void inboundIsHeldHalfTheRoundTripInOrder() {
        EmbeddedChannel ch = channel(80);
        ch.writeInbound(buf(1));
        ch.advanceTimeBy(10, TimeUnit.MILLISECONDS);
        ch.writeInbound(buf(2));
        ch.advanceTimeBy(29, TimeUnit.MILLISECONDS);
        ch.runScheduledPendingTasks();
        assertNull("nothing before 40 ms", ch.readInbound());
        ch.advanceTimeBy(1, TimeUnit.MILLISECONDS);
        ch.runScheduledPendingTasks();
        assertEquals(1, read(ch.readInbound()));
        assertNull(ch.readInbound());
        ch.advanceTimeBy(10, TimeUnit.MILLISECONDS);
        ch.runScheduledPendingTasks();
        assertEquals(2, read(ch.readInbound()));
        ch.finishAndReleaseAll();
    }

    @Test
    public void outboundIsHeldHalfTheRoundTripAndFlushed() {
        EmbeddedChannel ch = channel(81); // 40 out, 41 in
        ch.writeAndFlush(buf(1));
        ch.writeAndFlush(buf(2));
        assertNull("a flush does not overtake held writes", ch.readOutbound());
        ch.advanceTimeBy(39, TimeUnit.MILLISECONDS);
        ch.runScheduledPendingTasks();
        assertNull(ch.readOutbound());
        ch.advanceTimeBy(1, TimeUnit.MILLISECONDS);
        ch.runScheduledPendingTasks();
        assertEquals(1, read(ch.readOutbound()));
        assertEquals(2, read(ch.readOutbound()));
        ch.finishAndReleaseAll();
    }

    @Test
    public void noLatencyPassesStraightThrough() {
        EmbeddedChannel ch = channel(0);
        ch.writeInbound(buf(7));
        assertEquals(7, read(ch.readInbound()));
        ch.writeAndFlush(buf(8));
        assertEquals(8, read(ch.readOutbound()));
        ch.finishAndReleaseAll();
    }

    @Test
    public void pingSpecPicksPerBotAndIsStable() {
        assertEquals(0, HeadlessLatency.pingFor("", "G1"));
        assertEquals(0, HeadlessLatency.pingFor("junk", "G1"));
        assertEquals(80, HeadlessLatency.pingFor("80", "G1"));
        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (int i = 0; i < 64; i++) {
            int p = HeadlessLatency.pingFor("0-120", "G" + i);
            assertTrue(p >= 0 && p <= 120);
            assertEquals(p, HeadlessLatency.pingFor("0-120", "G" + i));
            seen.add(p / 30);
        }
        assertTrue("64 bots spread over the range: " + seen, seen.size() >= 4);
    }
}

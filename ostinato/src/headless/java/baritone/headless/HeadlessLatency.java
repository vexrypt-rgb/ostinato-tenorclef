/*
 * Ostinato: artificial network latency for headless bots. New file, replaces no Baritone code.
 */
package baritone.headless;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;

import java.util.concurrent.TimeUnit;

/**
 * Holds a bot's traffic for a fixed time each way, as a far server would: bytes from the server reach the bot half the
 * round trip late, and bytes to the server leave half the round trip late, so the server's keep-alive measure (and the
 * tab list's latency) reads the whole round trip. It sits at the socket end of the bot's own pipeline, below framing,
 * compression and encryption, so what it delays is the wire and nothing in the game code changes.
 * <p>
 * Order is kept each way: a message never leaves before one that came in ahead of it. One instance per connection,
 * touched only on that channel's event loop.
 */
public final class HeadlessLatency extends ChannelDuplexHandler {

    /** Pipeline name, ahead of everything vanilla adds. */
    public static final String NAME = "ostinato_latency";
    /** The system property: a round trip in milliseconds ("80") or a range ("0-120") a bot's name picks from. */
    public static final String PROPERTY = "ostinato.headless.pingMs";

    private final long inNanos;
    private final long outNanos;
    private long lastIn; // deadline of the newest message held inbound (the event loop's ticker), while heldIn > 0
    private long lastOut;
    private int heldIn;
    private int heldOut;

    /** @param roundTripMs the round trip to add; half is held each way (the odd millisecond inbound). */
    public HeadlessLatency(int roundTripMs) {
        if (roundTripMs < 0) throw new IllegalArgumentException("roundTripMs " + roundTripMs);
        long half = roundTripMs / 2;
        this.outNanos = TimeUnit.MILLISECONDS.toNanos(half);
        this.inNanos = TimeUnit.MILLISECONDS.toNanos(roundTripMs - half);
    }

    public int roundTripMs() {
        return (int) TimeUnit.NANOSECONDS.toMillis(inNanos + outNanos);
    }

    /** When a message held now may leave: its own delay, but never ahead of one held before it. */
    private static long due(long now, long delay, int held, long last) {
        long due = now + delay;
        return held > 0 && last - due > 0 ? last : due;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (inNanos == 0 && heldIn == 0) {
            ctx.fireChannelRead(msg);
            return;
        }
        long now = ctx.executor().ticker().nanoTime();
        long due = due(now, inNanos, heldIn, lastIn);
        lastIn = due;
        heldIn++;
        ctx.executor().schedule(() -> {
            heldIn--;
            if (ctx.isRemoved()) {
                ReferenceCountUtil.release(msg);
                return;
            }
            ctx.fireChannelRead(msg);
            ctx.fireChannelReadComplete();
        }, due - now, TimeUnit.NANOSECONDS);
    }

    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        // a held read sends its own read-complete when it is let through
        if (inNanos == 0 && heldIn == 0) ctx.fireChannelReadComplete();
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (outNanos == 0 && heldOut == 0) {
            ctx.write(msg, promise);
            return;
        }
        long now = ctx.executor().ticker().nanoTime();
        long due = due(now, outNanos, heldOut, lastOut);
        lastOut = due;
        heldOut++;
        ctx.executor().schedule(() -> {
            heldOut--;
            ctx.write(msg, promise);
            ctx.flush();
        }, due - now, TimeUnit.NANOSECONDS);
    }

    @Override
    public void flush(ChannelHandlerContext ctx) {
        // held writes flush themselves when they leave; with none held, everything written is already through
        if (heldOut == 0) ctx.flush();
    }

    /**
     * The round trip for a bot from the property's value: blank or unreadable is none, "80" is 80 for every bot, and
     * "0-120" spreads bots over the range by name, the same bot always at the same ping.
     */
    public static int pingFor(String spec, String botName) {
        if (spec == null || spec.isBlank()) return 0;
        String s = spec.trim();
        try {
            int dash = s.indexOf('-', 1);
            if (dash < 0) return Math.max(0, Integer.parseInt(s));
            int lo = Integer.parseInt(s.substring(0, dash).trim());
            int hi = Integer.parseInt(s.substring(dash + 1).trim());
            if (lo < 0 || hi < lo) return 0;
            int h = botName == null ? 0 : botName.hashCode();
            h ^= h >>> 16;
            h *= 0x45d9f3b;
            h ^= h >>> 16;
            return lo + Math.floorMod(h, hi - lo + 1);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

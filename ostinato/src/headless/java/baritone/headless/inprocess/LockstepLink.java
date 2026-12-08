/*
 * Ostinato: one bot's in-memory wire to the in-process server, counted and delayed in whole ticks. New file.
 */
package baritone.headless.inprocess;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;

import java.util.ArrayDeque;
import java.util.SplittableRandom;

/**
 * The two ends of one bot's in-memory connection. Each end sits at the wire end of its pipeline (below framing, as
 * {@link baritone.headless.HeadlessLatency} does over TCP), so what it holds and counts are whole frames and nothing in
 * the game code changes. Vanilla's memory pipeline still encodes and decodes every packet both ways (its placeholder
 * codecs become the real ones at each protocol switch); a frame here is one encoded packet in vanilla's
 * {@code HiddenByteBuf} wrapper, with no compression or encryption and no length prefix.
 * <p>
 * Counting: a frame is <i>sent</i> when an end flushes it into the channel and <i>arrived</i> when the other end reads
 * it. {@link ArenaLockstep} waits until every link has {@code sent == arrived} both ways before it lets the next step run,
 * so a lockstep round never races the netty threads.
 * <p>
 * Ping: the bot end holds frames from the server for {@code downTicks} and frames to the server for {@code upTicks},
 * releasing them only when {@link ArenaLockstep} says a tick has come ({@link #releaseIn}, {@link #releaseOut}); the round
 * trip in ticks is the two summed.
 * <p>
 * Jitter: on a real server the bot's tick and the server's tick run on separate clocks, so a frame sent in one tick now
 * and then lands a tick later than its fellows. Lockstep has no such slip, and two mirrored bots then act in exactly the
 * same tick forever (a uhc pair was seen trading shield-and-axe swaps for the whole 2400-tick fight). With
 * {@code jitter > 0} each round draws, from the link's own seeded generator, whether that round's frames each way are
 * held one tick more; order is kept, so a held round also holds the rounds behind it. Each counter is touched only on its end's event loop and read by the server thread
 * after a barrier on every loop, which orders the reads after the writes.
 */
public final class LockstepLink {

    /** Pipeline name of each end, ahead of everything vanilla adds. */
    public static final String NAME = "ostinato_lockstep";

    private final String name;
    private final int downTicks;
    private final int upTicks;
    private final double jitter;
    private final SplittableRandom rng;
    final BotEnd botEnd = new BotEnd();
    final ServerEnd serverEnd = new ServerEnd();

    // S -> C: counted by the server end at flush, by the bot end at read. C -> S: the other way round.
    private volatile long s2cSent;
    private volatile long s2cArrived;
    private volatile long c2sSent;
    private volatile long c2sArrived;
    private volatile boolean closed;

    public LockstepLink(String name, int downTicks, int upTicks) {
        this(name, downTicks, upTicks, 0.0, 0L);
    }

    /** As {@link #LockstepLink(String, int, int)}, each round held one tick more each way with chance {@code jitter}. */
    public LockstepLink(String name, int downTicks, int upTicks, double jitter, long seed) {
        if (downTicks < 0 || upTicks < 0) throw new IllegalArgumentException("ticks " + downTicks + "/" + upTicks);
        if (!(jitter >= 0.0 && jitter <= 1.0)) throw new IllegalArgumentException("jitter " + jitter);
        this.name = name;
        this.downTicks = downTicks;
        this.upTicks = upTicks;
        this.jitter = jitter;
        this.rng = new SplittableRandom(seed ^ name.hashCode() * 0x9E3779B97F4A7C15L);
    }

    /**
     * A round trip in milliseconds as whole ticks each way: the nearest number of ticks, the odd one inbound, as
     * {@link baritone.headless.HeadlessLatency} splits an odd millisecond.
     */
    public static LockstepLink forPing(String name, int roundTripMs) {
        return forPing(name, roundTripMs, 0.0, 0L);
    }

    /** {@link #forPing(String, int)} with {@code jitter} (see the class note), seeded from {@code seed} and the name. */
    public static LockstepLink forPing(String name, int roundTripMs, double jitter, long seed) {
        int rtt = Math.max(0, Math.round(roundTripMs / 50.0f));
        int up = rtt / 2;
        return new LockstepLink(name, rtt - up, up, jitter, seed);
    }

    public double jitter() {
        return jitter;
    }

    public String name() {
        return name;
    }

    public int downTicks() {
        return downTicks;
    }

    public int upTicks() {
        return upTicks;
    }

    /** Every frame either end has flushed has been read by the other (or the link is closed). */
    boolean quiet() {
        return closed || (s2cSent == s2cArrived && c2sSent == c2sArrived);
    }

    /** A number that changes whenever a frame moves; equal across a barrier means nothing moved. */
    long motion() {
        return s2cSent + s2cArrived + c2sSent + c2sArrived;
    }

    boolean closed() {
        return closed;
    }

    /**
     * The round now under way: a frame that reaches either side of the bot end from here on is due {@code tick} plus
     * its way's delay. Called before the server's tick {@code tick} runs.
     */
    void begin(long tick) {
        if (jitter > 0.0) {
            botEnd.slipIn = rng.nextDouble() < jitter ? 1 : 0;
            botEnd.slipOut = rng.nextDouble() < jitter ? 1 : 0;
        }
        botEnd.tick = tick;
    }

    /** Lets frames from the server that are due by {@code tick} reach the bot, in order, on the bot end's loop. */
    void releaseIn(long tick) {
        botEnd.release(tick, true);
    }

    /** Lets the bot's frames that are due by {@code tick} leave for the server, in order. */
    void releaseOut(long tick) {
        botEnd.release(tick, false);
    }

    private record Held(long dueTick, Object msg, ChannelPromise promise) {
    }

    /** The bot's end: holds both ways for the ping, counts what arrives from the server and what it sends. */
    final class BotEnd extends ChannelDuplexHandler {
        private final ArrayDeque<Held> in = new ArrayDeque<>();
        private final ArrayDeque<Held> out = new ArrayDeque<>();
        private volatile ChannelHandlerContext ctx;
        /** The round under way ({@link #begin}); read on the loop when a frame is held. */
        private volatile long tick;
        /** This round's extra tick each way (jitter); written with {@link #tick}, before it. */
        private volatile int slipIn;
        private volatile int slipOut;
        /** The latest due tick held each way, so a slipped round never lets a later one overtake it. */
        private long lastIn;
        private long lastOut;
        private long unflushed;

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
            this.ctx = ctx;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            s2cArrived++;
            long t = tick;
            int delay = downTicks + slipIn;
            if (delay == 0 && in.isEmpty()) {
                ctx.fireChannelRead(msg);
                return;
            }
            lastIn = Math.max(lastIn, t + delay);
            in.add(new Held(lastIn, msg, null));
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) {
            if (downTicks + slipIn == 0 && in.isEmpty()) ctx.fireChannelReadComplete();
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            long t = tick;
            int delay = upTicks + slipOut;
            if (delay == 0 && out.isEmpty()) {
                unflushed++;
                ctx.write(msg, promise);
                return;
            }
            lastOut = Math.max(lastOut, t + delay);
            out.add(new Held(lastOut, msg, promise));
        }

        @Override
        public void flush(ChannelHandlerContext ctx) {
            c2sSent += unflushed;
            unflushed = 0;
            ctx.flush();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            closed = true;
            drop(in);
            drop(out);
            super.channelInactive(ctx);
        }

        private void drop(ArrayDeque<Held> q) {
            for (Held h; (h = q.poll()) != null; ) {
                ReferenceCountUtil.release(h.msg());
                if (h.promise() != null) h.promise().tryFailure(new java.nio.channels.ClosedChannelException());
            }
        }

        void release(long now, boolean inbound) {
            ChannelHandlerContext c = ctx;
            if (c == null || closed) return;
            ArrayDeque<Held> q = inbound ? in : out;
            c.executor().execute(() -> {
                boolean any = false;
                for (Held h; (h = q.peek()) != null && h.dueTick() <= now; ) {
                    q.poll();
                    any = true;
                    if (c.isRemoved()) {
                        ReferenceCountUtil.release(h.msg());
                        continue;
                    }
                    if (inbound) {
                        c.fireChannelRead(h.msg());
                    } else {
                        c.write(h.msg(), h.promise());
                        c2sSent++;
                    }
                }
                if (any && !c.isRemoved()) {
                    if (inbound) c.fireChannelReadComplete();
                    else c.flush();
                }
            });
        }
    }

    /** The server's end: counts only. */
    final class ServerEnd extends ChannelDuplexHandler {
        private long unflushed;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            c2sArrived++;
            ctx.fireChannelRead(msg);
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            unflushed++;
            ctx.write(msg, promise);
        }

        @Override
        public void flush(ChannelHandlerContext ctx) {
            s2cSent += unflushed;
            unflushed = 0;
            ctx.flush();
        }

        @Override
        public void channelInactive(ChannelHandlerContext ctx) throws Exception {
            closed = true;
            super.channelInactive(ctx);
        }
    }
}

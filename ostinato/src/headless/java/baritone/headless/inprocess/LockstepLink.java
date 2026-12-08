/*
 * Ostinato: one bot's in-memory wire to the in-process server, counted and delayed in whole ticks. New file.
 */
package baritone.headless.inprocess;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.ReferenceCountUtil;

import java.util.ArrayDeque;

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
 * trip in ticks is the two summed. Each counter is touched only on its end's event loop and read by the server thread
 * after a barrier on every loop, which orders the reads after the writes.
 */
public final class LockstepLink {

    /** Pipeline name of each end, ahead of everything vanilla adds. */
    public static final String NAME = "ostinato_lockstep";

    private final String name;
    private final int downTicks;
    private final int upTicks;
    final BotEnd botEnd = new BotEnd();
    final ServerEnd serverEnd = new ServerEnd();

    // S -> C: counted by the server end at flush, by the bot end at read. C -> S: the other way round.
    private volatile long s2cSent;
    private volatile long s2cArrived;
    private volatile long c2sSent;
    private volatile long c2sArrived;
    private volatile boolean closed;

    public LockstepLink(String name, int downTicks, int upTicks) {
        if (downTicks < 0 || upTicks < 0) throw new IllegalArgumentException("ticks " + downTicks + "/" + upTicks);
        this.name = name;
        this.downTicks = downTicks;
        this.upTicks = upTicks;
    }

    /**
     * A round trip in milliseconds as whole ticks each way: the nearest number of ticks, the odd one inbound, as
     * {@link baritone.headless.HeadlessLatency} splits an odd millisecond.
     */
    public static LockstepLink forPing(String name, int roundTripMs) {
        int rtt = Math.max(0, Math.round(roundTripMs / 50.0f));
        int up = rtt / 2;
        return new LockstepLink(name, rtt - up, up);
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
        private long unflushed;

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
            this.ctx = ctx;
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            s2cArrived++;
            if (downTicks == 0 && in.isEmpty()) {
                ctx.fireChannelRead(msg);
                return;
            }
            in.add(new Held(tick + downTicks, msg, null));
        }

        @Override
        public void channelReadComplete(ChannelHandlerContext ctx) {
            if (downTicks == 0 && in.isEmpty()) ctx.fireChannelReadComplete();
        }

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            if (upTicks == 0 && out.isEmpty()) {
                unflushed++;
                ctx.write(msg, promise);
                return;
            }
            out.add(new Held(tick + upTicks, msg, promise));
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

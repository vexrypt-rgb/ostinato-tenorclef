/*
 * Ostinato: the in-process server's lockstep round: one bot tick per server tick, with the wire settled between. New file.
 */
package baritone.headless.inprocess;

import baritone.headless.HeadlessTickScheduler;
import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;

/**
 * Runs on the server thread after each server tick (from {@link ArenaServer}'s wait for the next tick), so the server
 * never sleeps and every bot ticks exactly once per server tick. For server tick {@code T}:
 * <ol>
 *   <li>the timed tasks due at {@code T} (the academy's step, on the clock {@link #nowMs()}), on this thread, so the
 *       commands they run go straight to the server;</li>
 *   <li>{@link #settle()}: every frame the server flushed during {@code T} reaches its bot end;</li>
 *   <li>each link lets through the server frames due by {@code T} (ping), and the wire settles again;</li>
 *   <li>every bot ticks once ({@link HeadlessTickScheduler#tickOnce()}): it handles what reached it, then acts;</li>
 *   <li>each link lets through the bot frames due by {@code T}, and the wire settles, so the server's next tick starts
 *       with them queued, as a real server has a client's packets of the last 50 ms;</li>
 *   <li>the links open round {@code T + 1}.</li>
 * </ol>
 * The server's own clock (keepalive, tab-list ping) still reads wall time; nothing a bot decides reads it.
 */
public final class ArenaLockstep {

    /** Game milliseconds per tick: the clock the academy runs on here. */
    public static final long TICK_MS = 50;
    /** Barriers before a round gives up waiting for a quiet wire (and counts a {@link #stalls() stall}). */
    static final int MAX_BARRIERS = 2_000;

    /** A barrier: run a no-op on every loop that carries a bot's wire and wait for all of them. */
    interface Barrier {
        void await();
    }

    /** What the round ticks: the fleet's scheduler in the launcher, a counter in a test. */
    interface Ticker {
        void tickOnce();
    }

    private record Timed(long periodTicks, LongConsumer task) {
    }

    private final List<LockstepLink> links = new CopyOnWriteArrayList<>();
    private final List<Timed> timed = new CopyOnWriteArrayList<>();
    private final Barrier barrier;
    private final Ticker ticker;
    private volatile long epochMs = Long.MIN_VALUE;
    private volatile long tick;
    private volatile long rounds;
    private volatile long barriers;
    private volatile long stalls;
    private volatile long roundNanos;
    private volatile long roundNanosTotal;
    private volatile long botNanosTotal;
    private volatile long firstRoundNanoTime;

    ArenaLockstep(Barrier barrier, Ticker ticker) {
        this.barrier = barrier;
        this.ticker = ticker;
    }

    /** The launcher's: barriers on {@code loops} (the in-memory channels' loops), ticking {@code scheduler}. */
    public static ArenaLockstep of(EventLoopGroup loops, HeadlessTickScheduler scheduler) {
        return new ArenaLockstep(barrierOn(loops), scheduler::tickOnce);
    }

    /** A barrier that waits for a no-op on every loop of {@code loops}. */
    static Barrier barrierOn(EventLoopGroup loops) {
        return () -> awaitAll(loops);
    }

    private static void awaitAll(EventLoopGroup loops) {
        List<Future<?>> done = new ArrayList<>();
        for (EventExecutor e : loops) done.add(e.submit(() -> {
        }));
        for (Future<?> f : done) {
            if (!f.awaitUninterruptibly(10, TimeUnit.SECONDS)) throw new IllegalStateException("a netty loop did not answer in 10 s");
        }
    }

    void add(LockstepLink link) {
        link.begin(tick + 1);
        links.add(link);
    }

    /**
     * Runs {@code task} with {@link #nowMs()} every {@code periodMs} of game time (whole ticks, at least one), at the
     * start of a round. Returns what stops it.
     */
    public Runnable every(long periodMs, LongConsumer task) {
        Timed t = new Timed(Math.max(1, Math.round(periodMs / (double) TICK_MS)), task);
        timed.add(t);
        return () -> timed.remove(t);
    }

    /** Game time: the first round's wall time plus 50 ms a tick; wall time until the first round. */
    public long nowMs() {
        long e = epochMs;
        return e == Long.MIN_VALUE ? System.currentTimeMillis() : e + tick * TICK_MS;
    }

    public long rounds() {
        return rounds;
    }

    public long barriers() {
        return barriers;
    }

    /** Rounds that went on without a quiet wire after {@link #MAX_BARRIERS} barriers (a stuck channel). */
    public long stalls() {
        return stalls;
    }

    /** Wall time of the last round, ns: settling and the bots' tick. */
    public long lastRoundNanos() {
        return roundNanos;
    }

    /** Wall time spent in rounds since the first, ns: settling and the bots' ticks. */
    public long roundNanosTotal() {
        return roundNanosTotal;
    }

    /** Wall time spent in the bots' ticks since the first round, ns. The rest of a round is settling. */
    public long botNanosTotal() {
        return botNanosTotal;
    }

    /** Wall time since the first round began, ns (0 before it). What rounds do not take is the server's own tick. */
    public long wallNanos() {
        long f = firstRoundNanoTime;
        return rounds == 0 ? 0 : System.nanoTime() - f;
    }

    public int links() {
        return links.size();
    }

    /** The round after server tick {@code serverTick}; server thread only. */
    void round(long serverTick) {
        long start = System.nanoTime();
        if (rounds == 0) firstRoundNanoTime = start;
        if (epochMs == Long.MIN_VALUE) epochMs = System.currentTimeMillis() - serverTick * TICK_MS;
        tick = serverTick;
        long now = nowMs();
        for (Timed t : timed) {
            if (serverTick % t.periodTicks() != 0) continue;
            try {
                t.task().accept(now);
            } catch (RuntimeException e) {
                System.err.println("[ArenaLockstep] timed task failed: " + e);
                e.printStackTrace(System.err);
            }
        }
        links.removeIf(LockstepLink::closed);
        settle();
        for (LockstepLink l : links) l.releaseIn(serverTick);
        settle();
        long bot = System.nanoTime();
        ticker.tickOnce();
        botNanosTotal += System.nanoTime() - bot;
        for (LockstepLink l : links) l.releaseOut(serverTick);
        settle();
        for (LockstepLink l : links) l.begin(serverTick + 1);
        rounds++;
        roundNanos = System.nanoTime() - start;
        roundNanosTotal += roundNanos;
    }

    /**
     * Barriers until every link has read all that was flushed into it and nothing moved across the last barrier. A
     * frame in flight is always on a loop's queue or counted as sent and not yet arrived, so this cannot stop early.
     */
    void settle() {
        long before = motion();
        for (int i = 0; i < MAX_BARRIERS; i++) {
            barrier.await();
            barriers++;
            long m = motion();
            if (m == before && quiet()) return;
            before = m;
        }
        stalls++;
        System.err.println("[ArenaLockstep] wire not quiet after " + MAX_BARRIERS + " barriers at tick " + tick);
    }

    private boolean quiet() {
        for (LockstepLink l : links) if (!l.quiet()) return false;
        return true;
    }

    private long motion() {
        long m = 0;
        for (LockstepLink l : links) m += l.motion();
        return m;
    }
}

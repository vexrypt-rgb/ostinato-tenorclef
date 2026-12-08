/*
 * Ostinato: background CPU cap. Not part of upstream Baritone.
 */

package baritone.utils;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.locks.LockSupport;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Caps the CPU that Ostinato's background work (path searches, chunk packing, section prefetch, world scans, the native
 * planner) may use, as a share of the machine's logical processors, by making those threads sleep when they run ahead of
 * their budget.
 *
 * <p>It is a token bucket measured in CPU-nanoseconds. Budget accrues with wall time at
 * {@code capPercent / 100 * processors} CPU-ns per wall-ns, up to a short burst. Every governed thread calls
 * {@link #checkpoint()} at points it already visits regularly (the A* time check, once per chunk, ...); the checkpoint
 * charges the CPU the calling thread burned since its last checkpoint and, if the bucket is empty, sleeps for the time
 * the budget needs to catch up. Many threads therefore share one budget: with a 25% cap on 8 logical processors they
 * average 2 cores between them however many are busy, and a single search that stays under 2 cores is never slowed.
 *
 * <p>Only cooperating code is capped. The client (render) thread is never put to sleep by this class, and CPU used by
 * native threads is only counted where the caller reports it through {@link #charge(long)}. Sleep time counts against a
 * search's own wall-clock timeouts, so a throttled search stops after fewer nodes (a slightly worse path) instead of
 * taking longer to answer.
 *
 * <p>Pure JDK: planner code must not read {@code Baritone.settings()}, so the cap is injected through
 * {@link #configure(IntSupplier)}; unconfigured, the cap is off.
 */
public final class CpuGovernor {

    /** Burst the bucket may bank, in wall time at the budgeted rate. */
    static final long BURST_WALL_NS = 100_000_000L;
    /** One checkpoint never sleeps longer than this, so cancellation and timeouts stay responsive. */
    static final long MAX_SLEEP_NS = 50_000_000L;
    /** Sleeps shorter than this are skipped (the debt is carried into the next checkpoint). */
    static final long MIN_SLEEP_NS = 200_000L;

    public record Stats(long cpuChargedNs, long sleptNs, long throttledCheckpoints, long checkpoints) {
    }

    /** Sleeps the calling thread for about {@code nanos}; replaced in tests. */
    public interface Sleeper {
        void sleep(long nanos);
    }

    private static final Sleeper PARK = nanos -> LockSupport.parkNanos(nanos);

    private final LongSupplier clockNs;
    private final LongSupplier threadCpuNs;
    private final IntSupplier capPercent;
    private final int processors;
    private final Sleeper sleeper;

    private final Object lock = new Object();
    private double tokensNs;
    private long lastRefillNs;
    private boolean started;
    private long cpuChargedNs;
    private long sleptNs;
    private long throttledCheckpoints;
    private long checkpoints;

    /** CPU time of the calling thread at its previous checkpoint, or -1 before the first one. */
    private final ThreadLocal<long[]> lastCpu = ThreadLocal.withInitial(() -> new long[]{-1L});

    public CpuGovernor(LongSupplier clockNs, LongSupplier threadCpuNs, IntSupplier capPercent, int processors, Sleeper sleeper) {
        this.clockNs = clockNs;
        this.threadCpuNs = threadCpuNs;
        this.capPercent = capPercent;
        this.processors = Math.max(1, processors);
        this.sleeper = sleeper;
    }

    // ------------------------------------------------------------------------------------------ process-wide instance

    private static volatile IntSupplier configuredCap = () -> 0;
    private static final CpuGovernor GLOBAL = new CpuGovernor(System::nanoTime, CpuGovernor::currentThreadCpuNs,
            () -> configuredCap.getAsInt(), Runtime.getRuntime().availableProcessors(), PARK);

    /** Sets where the cap (percent of all logical processors, 0 = off) is read from. Called once by Baritone. */
    public static void configure(IntSupplier capPercent) {
        configuredCap = capPercent == null ? () -> 0 : capPercent;
    }

    /** Governed threads call this at a point they reach every fraction of a millisecond to a few milliseconds. */
    public static void checkpoint() {
        GLOBAL.checkpointNow();
    }

    /** Charges CPU used on the caller's behalf by threads this class cannot see (the native planner). */
    public static void charge(long cpuNs) {
        GLOBAL.chargeNow(cpuNs);
    }

    public static Stats stats() {
        return GLOBAL.statsNow();
    }

    /** Cap in percent of all logical processors, 0 when off. */
    public static int capPercent() {
        return Math.max(0, configuredCap.getAsInt());
    }

    /** Whole processors the cap allows (at least 1): used to size thread counts that must not exceed the budget. */
    public static int capCores() {
        int cap = capPercent();
        int cpus = Runtime.getRuntime().availableProcessors();
        if (cap <= 0) {
            return cpus;
        }
        return Math.max(1, Math.min(cpus, (int) Math.floor(cap / 100.0 * cpus)));
    }

    public static int processors() {
        return Runtime.getRuntime().availableProcessors();
    }

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final boolean CPU_TIME = THREADS.isCurrentThreadCpuTimeSupported();

    private static long currentThreadCpuNs() {
        return CPU_TIME ? THREADS.getCurrentThreadCpuTime() : -1L;
    }

    // ------------------------------------------------------------------------------------------ instance

    public void checkpointNow() {
        int cap = capPercent.getAsInt();
        if (cap <= 0) {
            return;
        }
        long now = clockNs.getAsLong();
        long cpu = threadCpuNs.getAsLong();
        long[] last = lastCpu.get();
        long delta;
        if (cpu < 0) {
            delta = 0; // no per-thread CPU time on this JVM: nothing to charge, so nothing to throttle
        } else if (last[0] < 0) {
            delta = 0;
            last[0] = cpu;
        } else {
            delta = Math.max(0, cpu - last[0]);
            last[0] = cpu;
        }
        long sleep;
        synchronized (lock) {
            checkpoints++;
            sleep = account(delta, now, cap);
        }
        if (sleep >= MIN_SLEEP_NS) {
            long s = Math.min(sleep, MAX_SLEEP_NS);
            synchronized (lock) {
                sleptNs += s;
                throttledCheckpoints++;
            }
            sleeper.sleep(s);
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt(); // keep the interrupt for the caller; do not swallow a cancel
            }
        }
    }

    public void chargeNow(long cpuNs) {
        int cap = capPercent.getAsInt();
        if (cap <= 0 || cpuNs <= 0) {
            return;
        }
        long now = clockNs.getAsLong();
        synchronized (lock) {
            account(cpuNs, now, cap);
        }
    }

    public Stats statsNow() {
        synchronized (lock) {
            return new Stats(cpuChargedNs, sleptNs, throttledCheckpoints, checkpoints);
        }
    }

    /** Refills for the elapsed wall time, charges {@code costNs}, returns how long the caller should sleep (ns). */
    private long account(long costNs, long now, int cap) {
        double rate = Math.min(100, cap) / 100.0 * processors; // CPU-ns of budget per wall-ns
        double burst = BURST_WALL_NS * rate;
        if (!started) {
            started = true;
            tokensNs = burst;
            lastRefillNs = now;
        } else {
            long elapsed = Math.max(0, now - lastRefillNs);
            lastRefillNs = now;
            tokensNs = Math.min(burst, tokensNs + elapsed * rate);
        }
        tokensNs -= costNs;
        cpuChargedNs += costNs;
        if (tokensNs >= 0) {
            return 0;
        }
        return (long) Math.ceil(-tokensNs / rate);
    }
}

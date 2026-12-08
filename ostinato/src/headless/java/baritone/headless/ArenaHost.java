/*
 * Ostinato: where an arena or academy gets its clock, its step loop and its admin. New file.
 */
package baritone.headless;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

/**
 * What runs an arena or an academy. Against a real server ({@link #WALL}): wall time, a step thread of its own and RCON.
 * Against the in-process server ({@code --server inprocess}): game time, steps at the start of a lockstep round on the
 * server thread, and commands run directly by that server.
 */
public interface ArenaHost {

    /** The admin to use: {@code rcon} builds the RCON one a real server needs; an in-process host ignores it. */
    ArenaAdmin admin(Supplier<ArenaAdmin> rcon);

    /** The clock the arena's times are on. */
    long nowMs();

    /** Calls {@code step} with {@link #nowMs()} every {@code periodMs}; returns what stops it (idempotent). */
    Runnable every(long periodMs, String threadName, LongConsumer step);

    /** Whether the server runs on wall time, so its tick budget and lag mean what they would in a real game. */
    default boolean realTime() {
        return true;
    }

    /** A real server: wall time, a daemon thread per runner, RCON. */
    ArenaHost WALL = new ArenaHost() {
        @Override
        public ArenaAdmin admin(Supplier<ArenaAdmin> rcon) {
            return rcon.get();
        }

        @Override
        public long nowMs() {
            return System.currentTimeMillis();
        }

        @Override
        public Runnable every(long periodMs, String threadName, LongConsumer step) {
            ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, threadName);
                t.setDaemon(true);
                return t;
            });
            exec.scheduleAtFixedRate(() -> step.accept(System.currentTimeMillis()), 0, periodMs, TimeUnit.MILLISECONDS);
            return exec::shutdown;
        }
    };
}

/*
 * Ostinato: arenas and academies on an in-process server's game clock. New file.
 */
package baritone.headless.inprocess;

import baritone.headless.ArenaAdmin;
import baritone.headless.ArenaHost;

import java.util.Objects;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

/**
 * {@link ArenaHost} for {@code --server inprocess}: game time ({@link ArenaLockstep#nowMs()}), steps at the start of a
 * lockstep round on the server thread, and commands run by the server itself ({@link InProcessAdmin}).
 */
public final class InProcessHost implements ArenaHost {

    private final ArenaServer server;
    private final InProcessAdmin admin;

    public InProcessHost(ArenaServer server) {
        this.server = Objects.requireNonNull(server, "server");
        this.admin = new InProcessAdmin(server);
    }

    @Override
    public ArenaAdmin admin(Supplier<ArenaAdmin> rcon) {
        return admin;
    }

    @Override
    public long nowMs() {
        return server.lockstep().nowMs();
    }

    @Override
    public Runnable every(long periodMs, String threadName, LongConsumer step) {
        return server.lockstep().every(periodMs, step);
    }

    /** Lockstep ticks as fast as the CPU allows: no tick budget, no lag. */
    @Override
    public boolean realTime() {
        return false;
    }
}

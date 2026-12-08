/*
 * Ostinato: the arena's admin commands run directly on an in-process server. New file.
 */
package baritone.headless.inprocess;

import baritone.headless.ArenaAdmin;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Runs arena commands on an {@link ArenaServer} in the same JVM, through the same console source RCON uses, so the
 * replies have the same text as {@link baritone.headless.RconAdmin}'s. A batch runs inline when called from the
 * server thread (the lockstep round's timed tasks); from any other thread the whole batch is handed to the server
 * thread as one task and the caller waits, so the shared console source is only ever touched by the server thread.
 */
public final class InProcessAdmin implements ArenaAdmin {

    private final ArenaServer server;

    public InProcessAdmin(ArenaServer server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    @Override
    public List<String> run(List<String> commands) {
        List<String> copy = List.copyOf(commands);
        if (server.isSameThread()) {
            return runHere(copy);
        }
        return server.submit((java.util.function.Supplier<List<String>>) () -> runHere(copy)).join();
    }

    private List<String> runHere(List<String> commands) {
        List<String> out = new ArrayList<>(commands.size());
        for (String c : commands) {
            try {
                out.add(server.runCommand(c));
            } catch (RuntimeException e) {
                out.add("INPROCESS ERROR " + e.getMessage());
            }
        }
        return out;
    }
}

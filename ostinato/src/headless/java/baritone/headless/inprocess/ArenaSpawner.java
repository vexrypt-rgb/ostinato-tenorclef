/*
 * Ostinato: bots join an in-process arena server over an in-memory, lockstepped connection. New file.
 */
package baritone.headless.inprocess;

import baritone.headless.HeadlessBot;
import baritone.headless.HeadlessFleetController;
import baritone.headless.HeadlessLatency;
import baritone.headless.HeadlessTransport;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.Connection;

import java.util.Objects;

/**
 * The fleet's {@link HeadlessFleetController.BotSpawner} for {@code --server inprocess}: each bot gets a
 * {@link LockstepLink} (its ping in whole ticks, from the same {@code -Dostinato.headless.pingMs} spec the network
 * spawner reads) and connects to the {@link ArenaServer} in this JVM. The bot itself is built exactly as for a real
 * server: same transport type, same login, same packets (still encoded and decoded), play packets handled on its tick.
 */
public final class ArenaSpawner {

    private ArenaSpawner() {
    }

    public static HeadlessFleetController.BotSpawner of(ArenaServer server, RegistryAccess.Frozen registries, String pingSpec) {
        return of(server, registries, pingSpec, 0.0, 0L);
    }

    /** As {@link #of(ArenaServer, RegistryAccess.Frozen, String)}, each link with {@link LockstepLink}'s jitter. */
    public static HeadlessFleetController.BotSpawner of(ArenaServer server, RegistryAccess.Frozen registries, String pingSpec,
                                                        double jitter, long seed) {
        Objects.requireNonNull(server, "server");
        Objects.requireNonNull(registries, "registries");
        String spec = pingSpec == null ? "" : pingSpec;
        return (account, context, host, port) -> {
            LockstepLink link = LockstepLink.forPing(account.username(), HeadlessLatency.pingFor(spec, account.username()),
                    jitter, seed);
            Connection connection = server.connect(account.username(), link);
            HeadlessTransport.ConnectionTransport transport = new HeadlessTransport.ConnectionTransport(connection);
            HeadlessBot bot = new HeadlessBot(
                    transport, host, port,
                    account.username(), account.uuid(),
                    registries, context, account.accessToken());
            // lockstep: frames released for tick T are queued, then handled by the bot's tick T, as a client does
            bot.setInboundOnTick(true);
            return new HeadlessFleetController.SpawnedBot(bot, transport);
        };
    }
}

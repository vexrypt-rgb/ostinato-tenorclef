/*
 * Ostinato: what the combat modules read of the server connection. New file.
 */
package baritone.api.combat;

import java.util.UUID;

/** The server connection as the fight sees it: which one it is, and how late the server says it is for a player. */
public interface ICombatWorld {

    /** Identity of the current server connection (compared with {@code ==}); null when there is none. */
    Object connection();

    /** The latency the server reports for the player in the tab list, in milliseconds; -1 when not known. */
    int latencyMs(UUID player);
}

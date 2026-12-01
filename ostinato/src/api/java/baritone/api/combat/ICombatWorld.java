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

    /** Where this context's fight logs go; null means the default {@code pvplogs/} of a client. */
    default java.nio.file.Path recordDir() {
        return null;
    }

    /** A name that tells this context's fights from another's in one directory or one JVM; null for a client. */
    default String botId() {
        return null;
    }

    /**
     * Ostinato: whether this entity is on our scoreboard team, so never a target (team formats in the arena). The
     * client answers false, so its targeting is what it was.
     */
    default boolean isTeammate(net.minecraft.world.entity.Entity entity) {
        return false;
    }
}

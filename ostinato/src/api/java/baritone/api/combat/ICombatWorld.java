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

    /**
     * Ostinato: a learner shared by a fleet of bots (a {@code baritone.process.FleetSpsa}) for this context to tune with
     * instead of its own; null for a client, which keeps its own.
     */
    default Object fleetTuning() {
        return null;
    }

    /**
     * Ostinato: how many deaths the server has told this player of (PlayerCombatKill), for a host that keeps one player
     * object across respawns; -1 for a client, whose respawn makes a new player object and is seen by that.
     */
    default int deaths() {
        return -1;
    }

    /** Ostinato: a combat model the host puts in force for this context (an arena's model evaluation), or null. */
    /**
     * Ostinato: the name of the kit an arena gave this fighter for its fights now, when the arena asks for tuning by kit
     * ({@code "kitContexts"} in an academy plan); null on a client and otherwise. PvpProcess adds it to the tuning
     * context, so kits that carry the same weapons are tuned apart.
     */
    default String kitLabel() {
        return null;
    }

    /**
     * Ostinato: behaviours switched on for this fighter only, for an A/B in the combat academy ({@code "sideTraits"} in a
     * plan). Empty on a client and for every fleet bot outside such a plan: the fight is then the default one.
     */
    default java.util.Set<String> traits() {
        return java.util.Set.of();
    }

    default Object combatModel() {
        return null;
    }
}

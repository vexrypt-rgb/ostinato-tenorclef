/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * Scoreboard teams as the server sends them (ClientboundSetPlayerTeamPacket): which player is on which team, and the
 * team's friendly-fire option. A vanilla client keeps the same table in its Scoreboard; the fight code reads it so a
 * bot does not hit a teammate and picks a team's enemies as targets.
 */
package baritone.headless;

import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class HeadlessTeams {

    /** Option bits of the team packet. */
    private static final int ALLOW_FRIENDLY_FIRE = 1;

    private static final class Team {
        final String name;
        volatile byte options;
        final Set<String> members = ConcurrentHashMap.newKeySet();

        Team(String name) {
            this.name = name;
        }
    }

    private final Map<String, Team> teams = new ConcurrentHashMap<>();
    private final Map<String, Team> byMember = new ConcurrentHashMap<>();

    /** True when {@code packet} was a team packet. Follows the client's order: team first, then its parameters, then members. */
    public boolean handle(Object packet) {
        if (!(packet instanceof ClientboundSetPlayerTeamPacket p)) {
            return false;
        }
        apply(p.getName(), p.getTeamAction(), p.getPlayerAction(), p.getPlayers(),
                p.getParameters().map(ClientboundSetPlayerTeamPacket.Parameters::options).orElse(null));
        return true;
    }

    /** The packet's effect, in the terms of its parts (testable without a packet). */
    void apply(String name, Action teamAction, Action playerAction, Collection<String> players, Byte options) {
        Team team = teamAction == Action.ADD ? teams.computeIfAbsent(name, Team::new) : teams.get(name);
        if (team == null) {
            return; // a change for a team never added is ignored
        }
        if (options != null) {
            team.options = options;
        }
        if (playerAction == Action.ADD) {
            for (String player : players) {
                Team old = byMember.put(player, team);
                if (old != null && old != team) {
                    old.members.remove(player);
                }
                team.members.add(player);
            }
        } else if (playerAction == Action.REMOVE) {
            for (String player : players) {
                if (byMember.remove(player, team)) {
                    team.members.remove(player);
                }
            }
        }
        if (teamAction == Action.REMOVE) {
            teams.remove(name);
            for (String member : team.members) {
                byMember.remove(member, team);
            }
            team.members.clear();
        }
    }

    /** The name of the player's team, or null when they are on none. */
    public String teamOf(String player) {
        Team team = player == null ? null : byMember.get(player);
        return team == null ? null : team.name;
    }

    /** Whether both are on the same team. Two players on no team are not teammates. */
    public boolean sameTeam(String a, String b) {
        String ta = teamOf(a);
        return ta != null && ta.equals(teamOf(b));
    }

    /** Whether the player's team lets its members hurt each other. A player on no team has no such rule: true. */
    public boolean friendlyFire(String player) {
        Team team = player == null ? null : byMember.get(player);
        return team == null || (team.options & ALLOW_FRIENDLY_FIRE) != 0;
    }

    public Set<String> membersOf(String team) {
        Team t = teams.get(team);
        return t == null ? Set.of() : Set.copyOf(t.members);
    }

    public int teamCount() {
        return teams.size();
    }

    public void clear() {
        teams.clear();
        byMember.clear();
    }
}

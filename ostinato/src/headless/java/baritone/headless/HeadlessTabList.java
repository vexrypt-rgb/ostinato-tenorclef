/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * The tab list: who is online, under which name, with which latency and game mode. A vanilla client keeps the same
 * table in ClientPacketListener (PlayerInfo) and the fight code reads it for the player's name (#pvp <name>), the
 * server's latency figure (the lag band) and the game mode (a spectator is not a target).
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action;
import net.minecraft.world.level.GameType;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class HeadlessTabList {

    /** One row of the tab list. Written on the packet thread, read on the tick thread, so every field is volatile. */
    public static final class Row {
        public final UUID id;
        private volatile GameProfile profile;
        private volatile int latencyMs = -1;
        private volatile GameType gameMode = GameType.SURVIVAL;
        private volatile boolean listed;
        private volatile Component displayName;

        Row(UUID id, GameProfile profile) {
            this.id = id;
            this.profile = profile;
        }

        public GameProfile profile() {
            return profile;
        }

        public String name() {
            return profile == null ? null : profile.name();
        }

        public int latencyMs() {
            return latencyMs;
        }

        public GameType gameMode() {
            return gameMode;
        }

        public boolean listed() {
            return listed;
        }

        public Component displayName() {
            return displayName;
        }
    }

    private final Map<UUID, Row> rows = new ConcurrentHashMap<>();

    /** Handles the two tab-list packets; true when {@code packet} was one of them. */
    public boolean handle(Object packet) {
        if (packet instanceof ClientboundPlayerInfoUpdatePacket update) {
            apply(update.actions(), update.entries());
            return true;
        }
        if (packet instanceof ClientboundPlayerInfoRemovePacket remove) {
            for (UUID id : remove.profileIds()) {
                rows.remove(id);
            }
            return true;
        }
        return false;
    }

    /** What a vanilla client does with an update: an ADD_PLAYER row is created, every other action changes only its own field. */
    public void apply(EnumSet<Action> actions, List<ClientboundPlayerInfoUpdatePacket.Entry> entries) {
        for (ClientboundPlayerInfoUpdatePacket.Entry entry : entries) {
            Row row = rows.get(entry.profileId());
            if (actions.contains(Action.ADD_PLAYER)) {
                // ClientPacketListener.handlePlayerInfoUpdate: playerInfoMap.putIfAbsent, so a repeated ADD keeps the first
                row = rows.computeIfAbsent(entry.profileId(), id -> new Row(id, entry.profile()));
            }
            if (row == null) {
                continue; // an update for a player never added is ignored, as the client's own table does
            }
            if (actions.contains(Action.UPDATE_GAME_MODE)) {
                row.gameMode = entry.gameMode();
            }
            if (actions.contains(Action.UPDATE_LISTED)) {
                row.listed = entry.listed();
            }
            if (actions.contains(Action.UPDATE_LATENCY)) {
                row.latencyMs = entry.latency();
            }
            if (actions.contains(Action.UPDATE_DISPLAY_NAME)) {
                row.displayName = entry.displayName();
            }
        }
    }

    public Row get(UUID id) {
        return rows.get(id);
    }

    /** The player's name, or null when the tab list does not know them. */
    public String nameOf(UUID id) {
        Row row = rows.get(id);
        return row == null ? null : row.name();
    }

    /** The latency the server reports for the player, or -1. */
    public int latencyMs(UUID id) {
        Row row = rows.get(id);
        return row == null ? -1 : row.latencyMs();
    }

    public int size() {
        return rows.size();
    }

    public void clear() {
        rows.clear();
    }
}

/*
 * Ostinato: the client's view of the server connection for the fight modules. New file.
 */
package baritone.utils.player;

import baritone.api.combat.ICombatWorld;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;

import java.util.UUID;

/** The connection and tab-list latency {@code PvpProcess.lagBand} read before {@link ICombatWorld} existed. */
public final class ClientCombatWorld implements ICombatWorld {

    private final Minecraft mc;

    public ClientCombatWorld(Minecraft mc) {
        this.mc = mc;
    }

    @Override
    public Object connection() {
        return mc.getConnection();
    }

    @Override
    public int latencyMs(UUID player) {
        ClientPacketListener net = mc.getConnection();
        PlayerInfo info = net == null ? null : net.getPlayerInfo(player);
        return info == null ? -1 : info.getLatency();
    }
}

/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * What the fight modules read of the server connection: the tab list's latency (the lag band), and where this bot's
 * fight logs go. One per bot.
 */
package baritone.headless;

import baritone.api.combat.ICombatWorld;

import java.nio.file.Path;
import java.util.UUID;

final class HeadlessCombatWorld implements ICombatWorld {

    private final HeadlessBot bot;

    HeadlessCombatWorld(HeadlessBot bot) {
        this.bot = bot;
    }

    @Override
    public Object connection() {
        return bot;
    }

    @Override
    public int latencyMs(UUID player) {
        return bot.tabList().latencyMs(player);
    }

    /** {@code -Dostinato.pvp.logdir=DIR} puts every bot's fights under {@code DIR/<botId>}; otherwise in the bot's own config directory. */
    @Override
    public Path recordDir() {
        String root = System.getProperty("ostinato.pvp.logdir");
        return root != null ? Path.of(root).resolve(bot.botId()) : bot.botContext().configDir().resolve("pvplogs");
    }

    @Override
    public String botId() {
        return bot.botId();
    }

    /** The headless body survives a respawn (HeadlessPlayer.respawnReset): the fight learns of a death by this count. */
    @Override
    public int deaths() {
        return bot.deaths();
    }

    @Override
    public Object combatModel() {
        return bot.combatModel();
    }

    @Override
    public String kitLabel() {
        return bot.kitLabel();
    }

    @Override
    public java.util.Set<String> traits() {
        return bot.traits();
    }

    @Override
    public Object fleetTuning() {
        return bot.fleetTuning();
    }

    /** Same scoreboard team, neutral team (e.g. Guild), or inside Overworld sanctuary bounds. */
    @Override
    public boolean isTeammate(net.minecraft.world.entity.Entity entity) {
        if (!(entity instanceof net.minecraft.world.entity.player.Player p)) {
            return false;
        }
        return bot.teams().isProtectedFromPvp(
                bot.username(),
                p.getGameProfile().name(),
                bot.dimensionChar(),
                bot.x(), bot.z(),
                p.getX(), p.getZ());
    }
}

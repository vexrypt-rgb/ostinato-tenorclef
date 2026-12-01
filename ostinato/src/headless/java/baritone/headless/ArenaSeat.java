/*
 * Ostinato: one fighter as the arena sees it. New file.
 */
package baritone.headless;

/** A bot the arena can put in a match: its player name, whether it can fight now, its death count, and its command line. */
public interface ArenaSeat {

    String name();

    /** In the world, loaded, alive. */
    boolean ready();

    /** Deaths since the bot connected; the arena compares it with the count at the match start. */
    int deaths();

    /** A bot command line, as the control port takes it ("pvp Foe", "pvp stop"). */
    void command(String line);

    /** The combat model this fighter's next fights are fought with (null: the heuristic alone). */
    default void model(Object model) {
    }

    /** A fleet bot as a seat. */
    static ArenaSeat of(HeadlessFleetController fleet, HeadlessFleetController.ManagedBot bot) {
        return new ArenaSeat() {
            @Override
            public String name() {
                return bot.bot().username();
            }

            @Override
            public boolean ready() {
                HeadlessBot b = bot.bot();
                return b.state() == HeadlessBot.State.PLAY && b.playerLoaded() && !b.isDead();
            }

            @Override
            public int deaths() {
                return bot.bot().deaths();
            }

            @Override
            public void command(String line) {
                fleet.dispatchCommand(bot.id(), line, "arena", null);
            }

            @Override
            public void model(Object model) {
                bot.bot().setCombatModel(model);
            }
        };
    }
}

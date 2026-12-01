/*
 * Ostinato: what PvpProcess asks of the spsa learner. New file.
 */
package baritone.process;

import java.util.List;

/**
 * Ostinato: the calls PvpProcess makes on its spsa learner, so a fleet of bots can share one ({@link FleetSpsa}) while a
 * client keeps its own ({@link CombatSpsa}, unchanged).
 */
interface SpsaLearner {
    boolean on();

    void on(boolean on);

    void clear();

    /** The value of one number for the next fight in this context; its baseline while off. */
    int value(String context, int knob);

    /** A fight has ended, fought under the values {@link #value} named. */
    void fight(CombatOutcome.Fight f);

    boolean dirty();

    boolean urgent();

    void saved();

    List<String> report();

    List<String> save();

    int load(Iterable<String> lines);

    /** Whether the fleet's learner stands in (the spsa mode is then on, whatever the bot's own settings say). */
    default boolean fleet() {
        return false;
    }
}

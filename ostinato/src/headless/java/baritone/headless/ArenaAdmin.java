/*
 * Ostinato: the arena's hands on the server (kits, healing, placement, teams). New file.
 */
package baritone.headless;

import java.util.List;

/** Server commands the arena needs run as an operator, in order; returns each command's reply. */
public interface ArenaAdmin extends AutoCloseable {

    List<String> run(List<String> commands);

    @Override
    default void close() {
    }
}

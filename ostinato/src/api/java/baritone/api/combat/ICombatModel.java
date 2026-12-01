/*
 * Ostinato: a learned gate over the PvP process's decision chain. New file.
 */
package baritone.api.combat;

/**
 * Ostinato: a combat model consulted by {@code PvpProcess} before each optional stage of its decision chain (heal, eat,
 * flee, shield, close, jab, prepare, ...). {@code false} skips that stage for this tick: it does not act, and the chain
 * falls through to the next. It cannot make the process do anything the heuristic would not; the totem hold and the
 * final melee or spear exchange are never gated. With no model the gate is never asked, so the process is unchanged.
 */
public interface ICombatModel {

    /**
     * @param stage    the stage about to run (see {@code PvpProcess} for the names)
     * @param features this tick's feature vector ({@code CombatFeatures}: names, order and hash fixed per version)
     */
    boolean allow(String stage, float[] features);

    /** For logs and dataset manifests. */
    String name();
}

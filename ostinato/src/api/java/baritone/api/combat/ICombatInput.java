/*
 * Ostinato: the controls-only input surface of PvP (and of the other fight modules). New file.
 */
package baritone.api.combat;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * What the combat modules do with the hands: key presses, the hotbar, what is under the crosshair, the screen.
 * <p>
 * The client implementation hands every call to the same {@code ControlInput} / {@code KeyMapping} call the combat
 * code made before this seam existed, so a client fight is unchanged. A headless implementation turns the same calls
 * into the packets vanilla's {@code LocalPlayer} sends for the same key and mouse input, and nothing else: no packet
 * a keyboard and mouse could not have caused.
 * <p>
 * One instance per player context. Implementations hold their own state; none of it is static.
 */
public interface ICombatInput {

    /** A press of the use key (eat, raise a shield, throw, draw, place), handled where vanilla handles keybinds. */
    void pressUse();

    /** A press of the attack key. */
    void pressAttack();

    /** The hotbar key for {@code slot} (0 to 8), as a keyboard press. */
    void selectHotbar(int slot);

    /** Holds or releases the use key. */
    void holdUse(boolean down);

    /** Whether the use key is held. */
    boolean useHeld();

    /**
     * Whether an attack or use press of this tick has not been handled yet. Vanilla handles keybinds only with no screen
     * open, and opening one releases every key, so a screen opened now would swallow that click.
     */
    boolean clickPending();

    /**
     * Whether a click pressed this tick is handled before this tick's move, from the eye where the player stands now (a
     * handleKeybinds run in the same tick), rather than at the start of the next tick, from the eye this tick's move
     * reaches (a key press queued for the client). An aim for a click is taken from that eye.
     */
    boolean clicksBeforeMove();

    /** The entity under the crosshair this tick, or null. */
    Entity crosshairEntity();

    /** Whether the crosshair's block result is {@code pos}. */
    boolean crosshairOnBlock(BlockPos pos);

    /** Whether any screen is open. */
    boolean screenOpen();

    /** The simple class name of the open screen, or null when none is. */
    String screenName();

    /** Whether the open screen is the player's own inventory. */
    boolean inventoryScreenOpen();

    /** Opens the player's own inventory when no screen is open; returns a handle for {@link #screenIs}, or null if nothing was opened. */
    Object openInventory(Player me);

    /** Whether the open screen is the one {@link #openInventory} returned. */
    boolean screenIs(Object handle);

    /** Closes the open screen. */
    void closeScreen();
}

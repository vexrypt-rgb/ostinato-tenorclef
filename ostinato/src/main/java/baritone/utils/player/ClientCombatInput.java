/*
 * Ostinato: the client's hands for the fight modules. New file.
 */
package baritone.utils.player;

import baritone.api.combat.ICombatInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;

/**
 * Every call is the call the combat code made on the client before {@link ICombatInput} existed, moved here unchanged:
 * key presses go through the static {@link ControlInput} mailbox, the rest read {@link Minecraft} directly.
 */
public final class ClientCombatInput implements ICombatInput {

    private final Minecraft mc;

    public ClientCombatInput(Minecraft mc) {
        this.mc = mc;
    }

    @Override
    public void pressUse() {
        ControlInput.press(mc.options.keyUse);
    }

    @Override
    public void pressAttack() {
        ControlInput.press(mc.options.keyAttack);
    }

    @Override
    public void selectHotbar(int slot) {
        ControlInput.selectSlot(slot);
        ControlInput.press(mc.options.keyHotbarSlots[slot]);
    }

    @Override
    public void holdUse(boolean down) {
        if (mc.options != null) mc.options.keyUse.setDown(down);
    }

    @Override
    public boolean useHeld() {
        return mc.options.keyUse.isDown();
    }

    @Override
    public boolean clickPending() {
        return ControlInput.clickPending();
    }

    /** A press is queued and handled at the start of the next client tick, after this tick's move. */
    @Override
    public boolean clicksBeforeMove() {
        return false;
    }

    @Override
    public Entity crosshairEntity() {
        return mc.hitResult instanceof EntityHitResult er ? er.getEntity() : null;
    }

    @Override
    public boolean crosshairOnBlock(BlockPos pos) {
        return mc.hitResult instanceof BlockHitResult b && b.getBlockPos().equals(pos);
    }

    @Override
    public boolean screenOpen() {
        return mc.gui.screen() != null;
    }

    @Override
    public String screenName() {
        Screen s = mc.gui.screen();
        return s == null ? null : s.getClass().getSimpleName();
    }

    @Override
    public boolean inventoryScreenOpen() {
        return mc.gui.screen() instanceof InventoryScreen;
    }

    @Override
    public Object openInventory(Player me) {
        if (mc.gui.screen() != null) return null;
        Screen opened = new InventoryScreen(me);
        mc.gui.setScreen(opened);
        return opened;
    }

    @Override
    public boolean screenIs(Object handle) {
        return mc.gui.screen() == handle;
    }

    @Override
    public void closeScreen() {
        mc.gui.setScreen(null);
    }
}

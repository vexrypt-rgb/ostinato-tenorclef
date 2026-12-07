package baritone.process;

import baritone.api.combat.ICombatInput;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.IPlayerController;
import baritone.headless.HeadlessLevel;
import baritone.headless.HeadlessPlayer;
import baritone.headless.HeadlessRegistries;
import baritone.headless.HeadlessRuntime;
import baritone.headless.HeadlessChunkStore;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: an inventory swap opens the screen on one tick and clicks on the next. A screen releases every key, so the
 * open waits out a tick on which the fight pressed attack or use: train-1v1-2's mace dives asked for the shield back on
 * the tick of the hit, and 1077 of 1079 of those hits never went out.
 */
public class CombatInventorySwapTest {

    @BeforeClass
    public static void boot() {
        HeadlessRuntime.ensureBootstrapped();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    /** The screen and the keys as {@link ICombatInput} reports them; a press is pending until the test ends the tick. */
    private static final class Hands implements ICombatInput {
        boolean attack, use, open;
        int opens;
        Object screen;

        void endTick() {
            attack = use = false;
        }

        @Override public void pressUse() { use = true; }
        @Override public void pressAttack() { attack = true; }
        @Override public void selectHotbar(int slot) {}
        @Override public void holdUse(boolean down) {}
        @Override public boolean useHeld() { return false; }
        @Override public boolean clickPending() { return attack || use; }
        @Override public boolean clicksBeforeMove() { return true; }
        @Override public Entity crosshairEntity() { return null; }
        @Override public boolean crosshairOnBlock(BlockPos pos) { return false; }
        @Override public boolean screenOpen() { return open; }
        @Override public String screenName() { return open ? "InventoryScreen" : null; }
        @Override public boolean inventoryScreenOpen() { return open; }
        @Override public Object openInventory(Player me) {
            if (open) return null;
            open = true;
            opens++;
            screen = new Object();
            return screen;
        }
        @Override public boolean screenIs(Object handle) { return open && handle == screen; }
        @Override public void closeScreen() { open = false; screen = null; }
    }

    private static final Hands hands = new Hands();
    private static final List<int[]> clicks = new ArrayList<>();

    private static CombatInventory inventory() {
        IPlayerController controller = (IPlayerController) Proxy.newProxyInstance(IPlayerController.class.getClassLoader(),
                new Class<?>[]{IPlayerController.class}, (InvocationHandler) (proxy, m, args) -> {
                    if (m.getName().equals("windowClick")) clicks.add(new int[]{(int) args[0], (int) args[1], (int) args[2], ((ContainerInput) args[3]).ordinal()});
                    return m.isDefault() ? InvocationHandler.invokeDefault(proxy, m, args) : null;
                });
        IPlayerContext ctx = (IPlayerContext) Proxy.newProxyInstance(IPlayerContext.class.getClassLoader(),
                new Class<?>[]{IPlayerContext.class}, (InvocationHandler) (proxy, m, args) -> switch (m.getName()) {
                    case "combatInput" -> hands;
                    case "playerController" -> controller;
                    default -> m.isDefault() ? InvocationHandler.invokeDefault(proxy, m, args) : null;
                });
        return new CombatInventory(ctx);
    }

    private static HeadlessPlayer me() {
        HeadlessChunkStore store = new HeadlessChunkStore();
        store.setDimension(-64, 384);
        store.createEmptyChunk(0, 0);
        HeadlessPlayer me = new HeadlessPlayer(HeadlessLevel.create(store, HeadlessRuntime.sharedRegistries()), new GameProfile(UUID.randomUUID(), "Me"));
        me.getInventory().setItem(0, new ItemStack(Items.MACE));
        me.getInventory().setItem(20, new ItemStack(Items.SHIELD));
        me.getInventory().setItem(40, new ItemStack(Items.TOTEM_OF_UNDYING));
        return me;
    }

    @Test
    public void aSwapAskedOnTheTickOfAHitOpensTheScreenOnlyAfterIt() {
        hands.open = false;
        hands.opens = 0;
        clicks.clear();
        CombatInventory inv = inventory();
        HeadlessPlayer me = me();
        me.tickCount = 100;
        hands.pressAttack(); // the dive's hit
        assertFalse(inv.toOffhand(me, Items.SHIELD));
        assertFalse("no screen over the hit", hands.open);
        hands.endTick();

        me.tickCount = 101;
        assertFalse(inv.toOffhand(me, Items.SHIELD));
        assertTrue("asked again with nothing pressed: opened", hands.open);
        assertEquals(1, hands.opens);
        assertTrue(clicks.isEmpty());
        hands.endTick();

        me.tickCount = 102;
        assertTrue(inv.toOffhand(me, Items.SHIELD));
        assertEquals(1, clicks.size());
        assertEquals("main inventory slot 20 is menu slot 20", 20, clicks.get(0)[1]);
        assertEquals("button 40 swaps with the offhand", 40, clicks.get(0)[2]);
        assertEquals(ContainerInput.SWAP.ordinal(), clicks.get(0)[3]);
        assertFalse("closed after the click", hands.open);
    }

    @Test
    public void aUsePressHoldsTheScreenBackToo() {
        hands.open = false;
        hands.opens = 0;
        clicks.clear();
        CombatInventory inv = inventory();
        HeadlessPlayer me = me();
        me.tickCount = 50;
        hands.pressUse(); // a wind charge thrown
        assertFalse(inv.toOffhand(me, Items.SHIELD));
        assertEquals(0, hands.opens);
        hands.endTick();
        me.tickCount = 51;
        inv.toOffhand(me, Items.SHIELD);
        assertEquals(1, hands.opens);
    }
}

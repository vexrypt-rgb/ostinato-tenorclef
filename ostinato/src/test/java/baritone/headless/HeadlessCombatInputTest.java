/*
 * Ostinato: HeadlessCombatInput against what the decompiled 26.3 client does for the same key and mouse input
 * (Minecraft.startAttack / startUseItem / handleKeybinds, MultiPlayerGameMode). Each test names the vanilla rule.
 */
package baritone.headless;

import baritone.api.context.BotContextScope;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HeadlessCombatInputTest {

    private static net.minecraft.core.RegistryAccess.Frozen access;

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
        access = HeadlessRuntime.sharedRegistries();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    /** A bot, a flat world, and a foe (or none) straight ahead; the input is driven by hand, one tick at a time. */
    private static final class Rig {
        final RecordingTransport transport = new RecordingTransport();
        final HeadlessBot bot = new HeadlessBot(transport, "127.0.0.1", 25570, "Me", UUID.randomUUID(), access);
        final HeadlessLevel level;
        final HeadlessPlayer me;
        final HeadlessPlayerController controller;
        final HeadlessCombatInput input;
        final HeadlessInputOverrideHandler keys = new HeadlessInputOverrideHandler();

        Rig(Double foeZ) {
            var store = bot.chunks();
            store.setDimension(-64, 384);
            store.createEmptyChunk(0, 0);
            for (int x = 0; x <= 8; x++) {
                for (int z = 0; z <= 8; z++) {
                    store.setBlockState(new BlockPos(x, -61, z), Blocks.STONE.defaultBlockState());
                }
            }
            level = HeadlessLevel.create(store, access);
            level.bindEntityTracker(bot.entities());
            me = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Me"));
            me.setId(1);
            me.setPos(0.5, -60.0, 0.5);
            me.setYRot(0f);
            me.setXRot(0f);
            me.setOnGround(true);
            controller = new HeadlessPlayerController(bot, me, level);
            controller.assumeCarriedIfUnsent(); // what HeadlessPvp.start does: a client's carriedIndex starts at 0
            input = new HeadlessCombatInput(bot, me, level, controller, keys);
            bot.entities().setMirror(true);
            if (foeZ != null) {
                UUID foe = UUID.randomUUID();
                bot.tabList().apply(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE),
                        List.of(new ClientboundPlayerInfoUpdatePacket.Entry(foe, new GameProfile(foe, "Foe"), true, 5, GameType.SURVIVAL, null, true, 0, null)));
                bot.entities().handle(new ClientboundAddEntityPacket(7, foe, 0.5, -60.0, foeZ, 0f, 0f, EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
            }
        }

        /** One client tick of keys: pick from the look on the wire, the caller's presses, then the keybinds. Returns what went out. */
        List<Packet<?>> tick(Runnable presses) {
            int from = transport.sent.size();
            BotContextScope.runWith(bot.botContext(), () -> {
                input.beginTick(0f, 0f);
                presses.run();
                input.flush();
            });
            return new ArrayList<>(transport.sent.subList(from, transport.sent.size()));
        }

        List<Packet<?>> tick() {
            return tick(() -> {
            });
        }
    }

    /**
     * LivingEntity.startUsingItem on a client only records the item; isUsingItem() reads the living-entity flag, which the
     * client learns from the server's entity data. This is that update, through the self mirror, as the server sends it.
     */
    private static void serverSetsUsing(HeadlessPlayer me, boolean using) {
        try {
            var field = net.minecraft.world.entity.LivingEntity.class.getDeclaredField("DATA_LIVING_ENTITY_FLAGS");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            var accessor = (net.minecraft.network.syncher.EntityDataAccessor<Byte>) field.get(null);
            byte flags = (byte) (using ? 1 : 0);
            HeadlessSelfMirror.handle(me, new net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket(me.getId(),
                    List.of(net.minecraft.network.syncher.SynchedEntityData.DataValue.create(accessor, flags))), me.getId());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static <T> List<T> of(List<Packet<?>> packets, Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Packet<?> p : packets) {
            if (type.isInstance(p)) {
                out.add(type.cast(p));
            }
        }
        return out;
    }

    // startAttack: entity -> Attack, then Punch (the local swing in between); the crosshair was picked at the head of the tick
    @Test
    public void attackingAFoeSendsAttackThenPunchAndResetsTheCharge() {
        Rig r = new Rig(2.0);
        r.me.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
        for (int i = 0; i < 10; i++) {
            r.me.tickAttackStrength();
        }
        assertEquals(1.0f, r.me.getAttackStrengthScale(0f), 0f);
        List<Packet<?>> out = r.tick(r.input::pressAttack);
        assertEquals(2, out.size());
        assertEquals(7, ((ServerboundAttackPacket) out.get(0)).entityId());
        assertTrue(out.get(1) instanceof ServerboundPunchPacket);
        assertEquals("the charge is spent", 0f, r.me.getAttackStrengthScale(0f), 1e-6f);
        assertTrue("and the swing is local too", r.me.isSwinging());
    }

    // startAttack: a miss -> missTime = 10; nothing more is attacked until it has run down
    @Test
    public void aMissLocksTheAttackKeyForTenTicks() {
        Rig r = new Rig(null);
        r.me.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
        List<Packet<?>> first = r.tick(r.input::pressAttack);
        assertEquals("a swing at nothing is a Punch and no Attack", 1, first.size());
        assertTrue(first.get(0) instanceof ServerboundPunchPacket);
        int punches = 0;
        for (int t = 0; t < 9; t++) {
            punches += of(r.tick(r.input::pressAttack), ServerboundPunchPacket.class).size();
        }
        assertEquals("nine more presses inside the lockout send nothing", 0, punches);
        assertEquals("the tenth tick after the miss is free again", 1,
                of(r.tick(r.input::pressAttack), ServerboundPunchPacket.class).size());
    }

    // startAttack: a piercing weapon sends STAB from MultiPlayerGameMode.piercingAttack, and no Attack, no Punch
    @Test
    public void aSpearSendsStabAndNothingElse() {
        Rig r = new Rig(2.0);
        r.me.getInventory().setItem(0, new ItemStack(Items.IRON_SPEAR));
        for (int i = 0; i < 20; i++) {
            r.me.tickAttackStrength();
        }
        List<Packet<?>> out = r.tick(r.input::pressAttack);
        List<ServerboundPlayerActionPacket> actions = of(out, ServerboundPlayerActionPacket.class);
        assertEquals(out.toString(), 1, actions.size());
        assertEquals(ServerboundPlayerActionPacket.Action.STAB, actions.get(0).getAction());
        assertEquals("no sequence number", 0, actions.get(0).getSequence());
        assertTrue("no Attack", of(out, ServerboundAttackPacket.class).isEmpty());
        assertTrue("no Punch", of(out, ServerboundPunchPacket.class).isEmpty());
    }

    // startUseItem, per hand: Interact on the entity under the crosshair, then UseItem if the hand holds something.
    // A stick in the main hand and nothing in the offhand: Interact(main), UseItem(main), Interact(off), and no UseItem for the empty hand.
    @Test
    public void usingAnItemOnAFoeFollowsTheHandLoop() {
        Rig r = new Rig(2.0);
        r.me.getInventory().setItem(0, new ItemStack(Items.STICK));
        List<Packet<?>> out = r.tick(r.input::pressUse);
        List<Packet<?>> relevant = new ArrayList<>();
        for (Packet<?> p : out) {
            if (p instanceof ServerboundInteractPacket || p instanceof ServerboundUseItemPacket) {
                relevant.add(p);
            }
        }
        assertEquals(out.toString(), 3, relevant.size());
        ServerboundInteractPacket mainInteract = (ServerboundInteractPacket) relevant.get(0);
        assertEquals(7, mainInteract.entityId());
        assertEquals(InteractionHand.MAIN_HAND, mainInteract.hand());
        assertFalse(mainInteract.usingSecondaryAction());
        assertTrue("the location is relative to the entity, inside its box", Math.abs(mainInteract.location().x) <= 0.4);
        assertEquals(InteractionHand.MAIN_HAND, ((ServerboundUseItemPacket) relevant.get(1)).hand());
        assertEquals(InteractionHand.OFF_HAND, ((ServerboundInteractPacket) relevant.get(2)).hand());
    }

    // startUseItem: rightClickDelay = 4 and a held key repeats; MultiPlayerGameMode.useItem sends every time
    @Test
    public void aHeldUseKeyStartsAUseEveryFourthTick() {
        Rig r = new Rig(null);
        r.me.getInventory().setItem(0, new ItemStack(Items.STICK));
        r.input.holdUse(true);
        int uses = 0;
        List<Integer> at = new ArrayList<>();
        for (int t = 0; t < 20; t++) {
            int n = of(r.tick(), ServerboundUseItemPacket.class).size();
            uses += n;
            if (n > 0) {
                at.add(t);
            }
        }
        assertEquals("every fourth tick: " + at, List.of(0, 4, 8, 12, 16), at);
        assertEquals(5, uses);
    }

    // releaseUsingItem: RELEASE_USE_ITEM from the three-argument constructor, so no sequence number is consumed
    @Test
    public void releasingAUseSendsNoSequenceAndConsumesNone() {
        Rig r = new Rig(null);
        r.me.getInventory().setItem(0, new ItemStack(Items.COOKED_BEEF));
        r.me.getFoodData().setFoodLevel(10); // a full player does not start eating, as in vanilla
        r.input.holdUse(true);
        List<Packet<?>> start = r.tick();
        ServerboundUseItemPacket first = of(start, ServerboundUseItemPacket.class).get(0);
        // LocalPlayer.startUsingItem sets startedUsingItem at once (this read "a client does not know it is eating until
        // the server's data says so", which is LivingEntity's flag, not what LocalPlayer.isUsingItem answers)
        assertTrue("a client knows it is eating from the tick it starts", r.me.isUsingItem());
        serverSetsUsing(r.me, true);
        assertTrue(r.me.isUsingItem());
        r.input.holdUse(false);
        List<Packet<?>> release = r.tick();
        ServerboundPlayerActionPacket released = of(release, ServerboundPlayerActionPacket.class).get(0);
        assertEquals(ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM, released.getAction());
        assertEquals("vanilla's release carries no sequence", 0, released.getSequence());
        serverSetsUsing(r.me, false);
        for (int i = 0; i < 4; i++) {
            r.tick();
        }
        r.input.holdUse(true);
        ServerboundUseItemPacket next = of(r.tick(), ServerboundUseItemPacket.class).get(0);
        assertEquals("the next use took the next sequence: the release did not take one", first.sequence() + 1, next.sequence());
    }

    // handleKeybinds: while an item is in use, attack and use clicks are swallowed
    @Test
    public void whileEatingAttackAndUseClicksAreSwallowed() {
        Rig r = new Rig(2.0);
        r.me.getInventory().setItem(0, new ItemStack(Items.COOKED_BEEF));
        r.me.getFoodData().setFoodLevel(10);
        r.input.holdUse(true);
        r.tick();
        serverSetsUsing(r.me, true);
        assertTrue(r.me.isUsingItem());
        List<Packet<?>> out = r.tick(() -> {
            r.input.pressAttack();
            r.input.pressUse();
        });
        assertTrue(out.toString(), out.isEmpty());
    }

    // the slot key sets the slot in handleKeybinds; the packet waits for the next action, or the next tick's gameMode.tick
    @Test
    public void aHotbarKeyIsSentWithTheNextActionOrAtTheNextTick() {
        Rig r = new Rig(null);
        r.me.getInventory().setItem(3, new ItemStack(Items.STICK));
        assertTrue("a fresh player already holds slot 0: nothing to send", of(r.tick(), ServerboundSetCarriedItemPacket.class).isEmpty());
        List<Packet<?>> pressed = r.tick(() -> r.input.selectHotbar(3));
        assertEquals("the slot is set at once", 3, r.me.getInventory().getSelectedSlot());
        assertTrue("and nothing is sent yet: " + pressed, of(pressed, ServerboundSetCarriedItemPacket.class).isEmpty());
        List<Packet<?>> next = r.tick();
        assertEquals("the next tick's gameMode.tick sends it", 1, of(next, ServerboundSetCarriedItemPacket.class).size());
        assertEquals(3, of(next, ServerboundSetCarriedItemPacket.class).get(0).getSlot());

        Rig s = new Rig(2.0);
        s.me.getInventory().setItem(3, new ItemStack(Items.DIAMOND_SWORD));
        List<Packet<?>> both = s.tick(() -> {
            s.input.selectHotbar(3);
            s.input.pressAttack();
        });
        assertTrue("an attack on the same tick sends the slot first: " + both,
                both.get(0) instanceof ServerboundSetCarriedItemPacket || both.stream().noneMatch(p -> p instanceof ServerboundAttackPacket));
    }

    // AbstractContainerScreen.onClose -> LocalPlayer.closeContainer: ContainerClose with the menu's id; opening sends nothing
    @Test
    public void openingTheInventorySendsNothingAndClosingSendsContainerClose() {
        Rig r = new Rig(null);
        int before = r.transport.sent.size();
        Object screen = r.input.openInventory(r.me);
        assertTrue(r.input.inventoryScreenOpen());
        assertEquals("opening is silent in survival", before, r.transport.sent.size());
        assertTrue(r.input.screenIs(screen));
        r.input.closeScreen();
        assertFalse(r.input.screenOpen());
        List<ServerboundContainerClosePacket> closes = of(new ArrayList<>(r.transport.sent), ServerboundContainerClosePacket.class);
        assertEquals(1, closes.size());
        assertEquals(r.me.inventoryMenu.containerId, closes.get(0).getContainerId());
    }

    // Minecraft.setScreen releases every key and handleKeybinds runs only with no screen: a press on the tick the inventory
    // opens never becomes a click. clickPending is what the fight checks before opening one.
    @Test
    public void aScreenOpenedOnTheTickOfAClickSwallowsIt() {
        Rig r = new Rig(2.0);
        r.me.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
        r.tick();
        List<Packet<?>> lost = r.tick(() -> {
            r.input.pressAttack();
            assertTrue("pressed, not yet handled", r.input.clickPending());
            r.input.openInventory(r.me);
        });
        assertTrue(of(lost, ServerboundAttackPacket.class).isEmpty());
        assertFalse("the press is gone with the tick", r.input.clickPending());
        r.input.closeScreen();
        List<Packet<?>> sent = r.tick(() -> {
            r.input.pressAttack();
            assertTrue(r.input.clickPending());
        });
        assertEquals(1, of(sent, ServerboundAttackPacket.class).size());
        assertFalse(r.input.clickPending());
        r.tick(() -> r.input.pressUse());
        assertFalse("a use press is handled at the keybinds too", r.input.clickPending());
        r.tick(() -> {
            r.input.pressUse();
            assertTrue(r.input.clickPending());
        });
    }

    // Player.attack -> causeExtraKnockback: a full-charge sprint hit scales the attacker's own velocity by (0.6, 1, 0.6) and
    // stops its sprint, on the client as well (it is the prediction). RemotePlayer.hurtClient is true, so a hit "lands".
    @Test
    public void aSprintingFullChargeHitSlowsTheAttackerAndStopsItsSprint() {
        Rig r = new Rig(2.0);
        r.me.getInventory().setItem(0, new ItemStack(Items.DIAMOND_SWORD));
        for (int i = 0; i < 10; i++) {
            r.me.tickAttackStrength();
        }
        r.me.setSprinting(true);
        r.me.setDeltaMovement(0.2, -0.0784, 0.2);
        List<Packet<?>> out = r.tick(r.input::pressAttack);
        assertEquals(1, of(out, ServerboundAttackPacket.class).size());
        assertFalse("the sprint is stopped", r.me.isSprinting());
        assertEquals(0.12, r.me.getDeltaMovement().x, 1e-9);
        assertEquals("vertical motion is untouched", -0.0784, r.me.getDeltaMovement().y, 1e-9);
        assertEquals(0.12, r.me.getDeltaMovement().z, 1e-9);
    }

    private static final class RecordingTransport implements HeadlessTransport {
        final List<Packet<?>> sent = new ArrayList<>();

        @Override
        public void initiate(String host, int port, net.minecraft.network.protocol.login.ClientLoginPacketListener loginListener) {
        }

        @Override
        public void send(Packet<?> packet) {
            sent.add(packet);
        }

        @Override
        public void setupInbound(net.minecraft.network.ProtocolInfo<?> info, net.minecraft.network.PacketListener listener) {
        }

        @Override
        public void setupOutbound(net.minecraft.network.ProtocolInfo<?> info) {
        }

        @Override
        public void setupCompression(int threshold, boolean rejectBadPackets) {
        }

        @Override
        public void tick() {
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }

    /**
     * LocalPlayer.startedUsingItem: a bite is in use from the tick the client starts it (the movement that tick is
     * already slowed), not from the server's entity flag a round trip later; the server's "not using" ends it.
     */
    @Test
    public void aUseIsInUseTheTickItStartsAndTheServerEndsIt() {
        Rig r = new Rig(null);
        r.me.getInventory().setItem(0, new ItemStack(Items.GOLDEN_APPLE, 4));
        r.me.getInventory().setSelectedSlot(0);
        assertFalse(r.me.isUsingItem());
        List<Packet<?>> out = r.tick(r.input::pressUse);
        assertEquals(1, of(out, ServerboundUseItemPacket.class).size());
        assertTrue("in use at once, before any entity data", r.me.isUsingItem());
        assertTrue("food slows", r.me.isSlowDueToUsingItem());
        assertEquals(0.2f, r.me.itemUseSpeedMultiplier(), 0f);
        serverSetsUsing(r.me, false);
        assertFalse("the server's flag ends it", r.me.isUsingItem());
        serverSetsUsing(r.me, true);
        assertTrue("and the server's flag starts one the client missed", r.me.isUsingItem());
    }

    // Minecraft.continueAttack: a held attack key is a click the tick it goes down (START), then MultiPlayerGameMode
    // .continueDestroyBlock every tick after (a Punch each), and STOP once the block's progress reaches 1; letting go
    // mid-dig is stopDestroyBlock (ABORT). Before this the held key did nothing after its first tick, and a bot walled
    // into a pit held it on the wall for 4329 ticks (ranked-kits-2, mace).
    @Test
    public void aHeldAttackKeyKeepsDiggingTheBlockUnderTheCrosshair() {
        Rig r = new Rig(null);
        BlockPos wall = new BlockPos(0, -59, 1);
        r.bot.chunks().setBlockState(wall, Blocks.DIRT.defaultBlockState());
        Runnable hold = () -> r.keys.setInputForceState(baritone.api.utils.input.Input.CLICK_LEFT, true);
        List<ServerboundPlayerActionPacket> first = of(r.tick(hold), ServerboundPlayerActionPacket.class);
        assertEquals(1, first.size());
        assertEquals(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, first.get(0).getAction());
        assertEquals(wall, first.get(0).getPos());
        int ticks = 1, punches = 0;
        ServerboundPlayerActionPacket stop = null;
        while (stop == null && ticks < 40) {
            List<Packet<?>> out = r.tick(hold);
            ticks++;
            punches += of(out, ServerboundPunchPacket.class).size();
            for (ServerboundPlayerActionPacket a : of(out, ServerboundPlayerActionPacket.class)) {
                assertEquals("no second START while the dig goes on", ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, a.getAction());
                stop = a;
            }
        }
        // startDestroyBlock leaves the progress at 0 and handleKeybinds continues the same tick (instantAttack is only a
        // block broken outright), so 15 ticks of 1/15 (hardness 0.5, bare hands) reach 1 on the 15th tick
        assertTrue("STOP on the 15th tick the key was down, came at " + ticks, stop != null && ticks == 15);
        assertEquals(wall, stop.getPos());
        assertEquals("a Punch every tick it mined", ticks - 1, punches);

        Rig g = new Rig(null);
        g.bot.chunks().setBlockState(wall, Blocks.DIRT.defaultBlockState());
        Runnable gHold = () -> g.keys.setInputForceState(baritone.api.utils.input.Input.CLICK_LEFT, true);
        g.tick(gHold);
        g.tick(gHold);
        List<ServerboundPlayerActionPacket> let = of(g.tick(() -> g.keys.setInputForceState(baritone.api.utils.input.Input.CLICK_LEFT, false)),
                ServerboundPlayerActionPacket.class);
        assertEquals(1, let.size());
        assertEquals(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, let.get(0).getAction());
        assertTrue("and nothing after", of(g.tick(), ServerboundPlayerActionPacket.class).isEmpty());
    }
}

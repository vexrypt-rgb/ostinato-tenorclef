package baritone.process;

import baritone.headless.HeadlessBot;
import baritone.headless.HeadlessLevel;
import baritone.headless.HeadlessPlayer;
import baritone.headless.HeadlessRegistries;
import baritone.headless.HeadlessRuntime;
import baritone.headless.HeadlessTransport;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Ostinato: a crystal or anchor is only set up on a block whose top face the crosshair reaches (Minecraft.pick: the
 * outline ray, and no pickable body nearer). ranked-kits-2's crystal bots stood within a block of each other and held an
 * anchor on a face the foe's body covered, tick after tick: the click never landed and the fight stalled.
 */
public class CombatCrystalClickTest {

    @BeforeClass
    public static void boot() {
        HeadlessRuntime.ensureBootstrapped();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    private static final BlockPos BASE = new BlockPos(0, -61, 3); // obsidian in the floor, 2.5 blocks ahead

    /** Me at (0.5, -60, 0.5) looking along +z over a stone floor with obsidian at BASE; a foe at {@code foeZ}, or none. */
    private static Object[] rig(Double foeZ) {
        return rig(0.5, foeZ);
    }

    private static Object[] rig(double foeX, Double foeZ) {
        HeadlessTransport transport = (HeadlessTransport) Proxy.newProxyInstance(HeadlessTransport.class.getClassLoader(),
                new Class<?>[]{HeadlessTransport.class},
                (InvocationHandler) (proxy, m, args) -> m.isDefault() ? InvocationHandler.invokeDefault(proxy, m, args) : null);
        var access = HeadlessRuntime.sharedRegistries();
        HeadlessBot bot = new HeadlessBot(transport, "127.0.0.1", 25570, "Me", UUID.randomUUID(), access);
        var store = bot.chunks();
        store.setDimension(-64, 384);
        store.createEmptyChunk(0, 0);
        for (int x = 0; x <= 8; x++) {
            for (int z = 0; z <= 8; z++) store.setBlockState(new BlockPos(x, -61, z), Blocks.STONE.defaultBlockState());
        }
        store.setBlockState(BASE, Blocks.OBSIDIAN.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, access);
        level.bindEntityTracker(bot.entities());
        HeadlessPlayer me = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Me"));
        me.setId(1);
        me.setPos(0.5, -60.0, 0.5);
        bot.entities().setMirror(true);
        if (foeZ != null) {
            UUID foe = UUID.randomUUID();
            bot.tabList().apply(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE),
                    List.of(new ClientboundPlayerInfoUpdatePacket.Entry(foe, new GameProfile(foe, "Foe"), true, 5, GameType.SURVIVAL, null, true, 0, null)));
            bot.entities().handle(new ClientboundAddEntityPacket(7, foe, foeX, -60.0, foeZ, 0f, 0f, EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        }
        return new Object[]{level, me};
    }

    @Test
    public void anOpenTopFaceIsClickedAtItsCentre() {
        Object[] r = rig(null);
        Vec3 at = CombatExplosives.clickPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], BASE);
        assertNotNull(at);
        assertEquals(new Vec3(0.5, -60.0, 3.5), at);
    }

    @Test
    public void aFoeStandingOnTheFaceHidesIt() {
        Object[] r = rig(3.5);
        assertNull("the foe's body covers every point of the face", CombatExplosives.clickPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], BASE));
    }

    @Test
    public void aFoeBetweenUsHidesTheCentreButNotACornerItDoesNotCover() {
        // its box spans x 0.45..1.05, z 1.3..1.9: the ray to the centre passes x 0.5 there, the one to the -x corners 0.39
        Object[] r = rig(0.75, 1.6);
        Vec3 at = CombatExplosives.clickPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], BASE);
        assertNotNull("a corner point is clear of the body", at);
        assertEquals(0.2, at.x, 1e-9);
    }

    @Test
    public void aFoeSquarelyBetweenUsHidesTheWholeFace() {
        Object[] r = rig(1.6);
        assertNull(CombatExplosives.clickPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], BASE));
    }

    @Test
    public void aFaceOutOfReachIsNotClicked() {
        Object[] r = rig(null);
        ((HeadlessPlayer) r[1]).setPos(0.5, -60.0, -3.0); // 6.5 blocks back
        assertNull(CombatExplosives.clickPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], BASE));
    }
}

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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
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
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: breaking a crystal looks at a point of it the crosshair picks, and the aim check measures that same point.
 * The look went to the crystal's foot and the check to its box centre, a block higher; two or three blocks off they are
 * 15-20 degrees apart, the 6 degree check never passed, and the crystal mirrors stood "hitting" crystals they never
 * swung at.
 */
public class CombatCrystalBreakTest {

    @BeforeClass
    public static void boot() {
        HeadlessRuntime.ensureBootstrapped();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    /** A crystal on obsidian 3 blocks ahead of us along +z, its foot at (0.5, -60, 3.5). */
    private static final Vec3 CRYSTAL = new Vec3(0.5, -60.0, 3.5);

    /** Me at (0.5, -60, 0.5) over a stone floor, the crystal at CRYSTAL, and a foe at ({@code foeX}, {@code foeZ}) or none. */
    private static Object[] rig(Double foeX, Double foeZ) {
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
        store.setBlockState(new BlockPos(0, -61, 3), Blocks.OBSIDIAN.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, access);
        level.bindEntityTracker(bot.entities());
        HeadlessPlayer me = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Me"));
        me.setId(1);
        me.setPos(0.5, -60.0, 0.5);
        bot.entities().setMirror(true);
        bot.entities().handle(new ClientboundAddEntityPacket(9, UUID.randomUUID(), CRYSTAL.x, CRYSTAL.y, CRYSTAL.z, 0f, 0f,
                EntityTypes.END_CRYSTAL, 0, Vec3.ZERO, 0.0), 1);
        if (foeZ != null) {
            UUID foe = UUID.randomUUID();
            bot.tabList().apply(EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER, ClientboundPlayerInfoUpdatePacket.Action.UPDATE_GAME_MODE),
                    List.of(new ClientboundPlayerInfoUpdatePacket.Entry(foe, new GameProfile(foe, "Foe"), true, 5, GameType.SURVIVAL, null, true, 0, null)));
            bot.entities().handle(new ClientboundAddEntityPacket(7, foe, foeX, -60.0, foeZ, 0f, 0f, EntityTypes.PLAYER, 0, Vec3.ZERO, 0.0), 1);
        }
        Entity crystal = level.getEntitiesOfClass(EndCrystal.class, new AABB(CRYSTAL, CRYSTAL).inflate(1)).getFirst();
        return new Object[]{level, me, crystal};
    }

    /** Degrees between the directions from {@code eye} to {@code a} and to {@code b}. */
    private static double degreesApart(Vec3 eye, Vec3 a, Vec3 b) {
        return Math.toDegrees(Math.acos(a.subtract(eye).normalize().dot(b.subtract(eye).normalize())));
    }

    @Test
    public void theCrystalsFootAndItsCentreAreFarApartFromBesideIt() {
        Object[] r = rig(null, null);
        HeadlessPlayer me = (HeadlessPlayer) r[1];
        Entity crystal = (Entity) r[2];
        double apart = degreesApart(me.getEyePosition(), crystal.position(), crystal.getBoundingBox().getCenter());
        assertTrue("a look at the foot fails a 6 degree check against the centre: " + apart, apart > 6);
    }

    @Test
    public void aCrystalInTheOpenHasAPointTheCrosshairPicks() {
        Object[] r = rig(null, null);
        HeadlessPlayer me = (HeadlessPlayer) r[1];
        Entity crystal = (Entity) r[2];
        Vec3 at = CombatExplosives.breakPoint((HeadlessLevel) r[0], me, crystal);
        assertNotNull(at);
        Vec3 eye = me.getEyePosition();
        Vec3 far = eye.add(at.subtract(eye).normalize().scale(4));
        var hit = crystal.getBoundingBox().clip(eye, far);
        assertTrue("the look ray reaches the crystal", hit.isPresent());
        assertTrue("within the entity interaction range", eye.distanceTo(hit.get()) <= me.entityInteractionRange());
    }

    @Test
    public void aFoeSquarelyInFrontCoversTheWholeCrystal() {
        Object[] r = rig(0.5, 1.6);
        assertNull("every ray to it meets the foe's body first",
                CombatExplosives.breakPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], (Entity) r[2]));
    }

    @Test
    public void aFoeOffToTheSideLeavesTheCrystalOpen() {
        Object[] r = rig(2.5, 2.0);
        Vec3 at = CombatExplosives.breakPoint((HeadlessLevel) r[0], (HeadlessPlayer) r[1], (Entity) r[2]);
        assertNotNull(at);
        assertEquals("the nearest point of the box, at eye height", ((HeadlessPlayer) r[1]).getEyePosition().y, at.y, 1e-9);
    }
}

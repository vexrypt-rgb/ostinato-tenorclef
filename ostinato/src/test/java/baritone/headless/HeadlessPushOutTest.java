package baritone.headless;

import baritone.pathing.kinematic.PlayerSim;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.RegistryLayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: LocalPlayer.aiStep's moveTowardsClosestSpace on headless bots ({@link HeadlessMovement#pushOutOfBlocks}).
 * A wall fills z 8..9 along x 0..15, y -60..-50. The four test corners sit 0.21 (0.6 * 0.35) from the centre; a corner
 * inside a suffocating block pushes 0.1 toward the nearer free face of its cell (the wall's neighbours along x are wall,
 * so only north and south are free), and the calls run (-x,+z), (-x,-z), (+x,-z), (+x,+z), the last one winning.
 * Positions and outcomes worked by hand from that code.
 */
public class HeadlessPushOutTest {

    private static RegistryAccess.Frozen access;

    @BeforeClass
    public static void boot() {
        HeadlessRuntime.ensureBootstrapped();
        access = HeadlessRuntime.sharedRegistries();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
        // 26.3 suffocation is the #causes_suffocation block tag (and a full collision box). A live bot has the server's
        // tags (ClientboundUpdateTagsPacket, HeadlessRegistries); here they come from the bundled vanilla datapack, as in
        // HeadlessRegistriesTest.
        if (!Blocks.STONE.defaultBlockState().is(BlockTags.CAUSES_SUFFOCATION)) {
            try (VanillaDatapackResourceManager datapack = VanillaDatapackResourceManager.fromClasspath()) {
                RegistryAccess.Frozen loading = RegistryLayer.createRegistryAccess().getAccessForLoading(RegistryLayer.RELOADABLE);
                TagLoader.loadTagsForExistingRegistries(datapack, loading).forEach(Registry.PendingTags::apply);
            }
        }
        assertTrue(Blocks.STONE.defaultBlockState().is(BlockTags.CAUSES_SUFFOCATION));
    }

    /** The speed after the push, with a bot walking out north (vz -0.05) and a little east (vx 0.02). */
    private static PlayerSim at(Block wall, double z) {
        HeadlessChunkStore store = new HeadlessChunkStore();
        store.setDimension(-64, 384);
        store.createEmptyChunk(0, 0);
        for (int x = 0; x < 16; x++) {
            for (int y = -60; y <= -50; y++) store.setBlockState(new BlockPos(x, y, 8), wall.defaultBlockState());
        }
        HeadlessLevel level = HeadlessLevel.create(store, access);
        HeadlessPlayer body = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "P"));
        PlayerSim sim = new PlayerSim(new PlayerSim.World() {
            @Override
            public void collect(double a, double b, double c, double d, double e, double f, List<double[]> out) {
            }

            @Override
            public float slipperiness(int x, int y, int z) {
                return 0.6f;
            }
        });
        sim.x = 4.5;
        sim.y = -55;
        sim.z = z;
        sim.vx = 0.02;
        sim.vz = -0.05;
        HeadlessMovement.pushOutOfBlocks(sim, level, body);
        return sim;
    }

    @Test
    public void aBoxBarelyInTheWallIsLeftAlone() {
        // z 9.25: the box reaches 0.05 into the wall (to 8.95), but the corners are at 9.04 and 9.46, outside it: no push
        assertEquals(-0.05, at(Blocks.STONE, 9.25).vz, 0);
        assertEquals("clear of the wall", -0.05, at(Blocks.STONE, 11.5).vz, 0);
    }

    @Test
    public void aBoxMostlyInsideIsPushedBackTheWayItCame() {
        // z 8.6: corners 8.39 (south face 0.61, north 0.39: north) and 8.81 (south 0.19: south); the +z corner runs last
        PlayerSim sim = at(Blocks.STONE, 8.6);
        assertEquals(0.1, sim.vz, 0);
        assertEquals("the other axis is kept", 0.02, sim.vx, 0);
        // z 8.75: corners 8.54 (south 0.46) and 8.96 (south 0.04)
        assertEquals(0.1, at(Blocks.STONE, 8.75).vz, 0);
    }

    @Test
    public void pastTheMiddleOfTheCellTheNearerFaceIsTheFarSide() {
        // z 8.25: corners 8.04 (north 0.04) and 8.46 (north 0.46 < south 0.54): out the far side, as a vanilla client goes
        assertEquals(-0.1, at(Blocks.STONE, 8.25).vz, 0);
    }

    @Test
    public void theArenasBarrierWallPushesBackInLikeStone() {
        // #causes_suffocation is #blocks_motion, barrier included: crystal-mace-fix-1 G8-2-G9's pearl left G9 in the
        // pad's barrier wall, and with no push it walked out the far side
        assertEquals(0.1, at(Blocks.BARRIER, 8.6).vz, 0);
        assertEquals(0.1, at(Blocks.BARRIER, 8.75).vz, 0);
    }

    @Test
    public void aBlockWithoutAFullCollisionBoxDoesNotPush() {
        // suffocation also needs a full collision box: a carpet's is a sixteenth high
        assertEquals(-0.05, at(Blocks.MOSS_CARPET, 8.6).vz, 0);
    }
}

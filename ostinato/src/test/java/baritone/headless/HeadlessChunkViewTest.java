/*
 * Ostinato: HeadlessLevel hands vanilla entity code a chunk over the store, so vanilla's fluid checks see water.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class HeadlessChunkViewTest {

    @BeforeClass
    public static void bootstrap() {
        PlayerSimVanillaDiffTest.bootstrap();
    }

    /** Entity.updateFluidInteraction asks the chunk's sections whether they hold fluid before it reads a block. */
    @Test
    public void vanillaEntitySeesWaterAndItsRemoval() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        BlockPos cell = new BlockPos(0, -60, 0);
        store.setBlockState(cell, Blocks.WATER.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPlayer body = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Wet"));
        body.setPos(0.5, -60.0, 0.5);

        level.asClient(body::baseTick);
        assertTrue("standing in a water cell", body.isInWater());

        store.setBlockState(cell, Blocks.AIR.defaultBlockState());
        level.asClient(body::baseTick);
        assertFalse("the view follows a store write", body.isInWater());

        store.setBlockState(cell, Blocks.WATER.defaultBlockState());
        level.asClient(body::baseTick);
        assertTrue("and the next one", body.isInWater());
    }

    @Test
    public void viewIsKeptUntilTheColumnChanges() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        var first = level.getChunk(0, 0, ChunkStatus.FULL, false);
        assertNotNull(first);
        assertSame(first, level.getChunk(0, 0, ChunkStatus.FULL, false));
        store.setBlockState(new BlockPos(1, -60, 1), Blocks.WATER.defaultBlockState());
        var second = level.getChunk(0, 0, ChunkStatus.FULL, false);
        assertTrue("rebuilt after a write", first != second);
        assertTrue(second.getSection(second.getSectionIndex(-60)).hasFluid());
        assertSame(Blocks.WATER.defaultBlockState(), second.getBlockState(new BlockPos(1, -60, 1)));
    }

    /** ClientChunkCache.getChunk: an absent column is null without load, the empty chunk with it. */
    @Test
    public void absentColumn() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        assertNull(level.getChunk(40, 40, ChunkStatus.FULL, false));
        var empty = level.getChunk(40, 40);
        assertNotNull(empty);
        assertTrue(empty.getBlockState(new BlockPos(640, -60, 640)).isAir());
        assertFalse(level.containsAnyLiquid(new net.minecraft.world.phys.AABB(640, -61, 640, 642, -58, 642)));
    }
}

package baritone.process;

import baritone.headless.HeadlessRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: a fighter walled off from its foe digs only through what a hand can break in reasonable time. Barrier and
 * bedrock have a destroy speed of -1 (unbreakable), which the old {@code < 10} test let through.
 */
public class CombatApproachDigTest {

    @BeforeClass
    public static void boot() {
        HeadlessRuntime.ensureBootstrapped();
    }

    private static boolean dig(Block b) {
        return CombatApproach.diggable(b.defaultBlockState().getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO));
    }

    @Test
    public void unbreakableAndObsidianAreNotDug() {
        assertFalse(dig(Blocks.BARRIER));
        assertFalse(dig(Blocks.BEDROCK));
        assertFalse(dig(Blocks.OBSIDIAN));
    }

    @Test
    public void ordinaryBlocksAreDug() {
        assertTrue(dig(Blocks.DIRT));
        assertTrue(dig(Blocks.STONE));
        assertTrue(dig(Blocks.OAK_PLANKS));
    }
}

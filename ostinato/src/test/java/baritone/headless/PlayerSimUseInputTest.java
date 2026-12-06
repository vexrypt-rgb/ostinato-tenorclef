package baritone.headless;

import baritone.pathing.kinematic.PlayerSim;
import net.minecraft.world.phys.Vec2;
import org.junit.Test;

import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato Phase 5 (Grim NoSlow): the sim's key input while an item is in use against vanilla's own LocalPlayer code.
 * LocalPlayer.modifyInput: the key vector (KeyboardInput: normalised) scaled by 0.98, then by the used item's
 * UseEffects.speedMultiplier, then by the sneaking speed (0.3), then modifyInputSpeedForSquareMovement, called here by
 * reflection (it is private static, so no client is needed).
 */
public class PlayerSimUseInputTest {

    private static Vec2 vanilla(int forward, int strafe, float use, boolean sneak) throws Exception {
        Vec2 in = new Vec2(strafe, forward).normalized();
        if (in.lengthSquared() == 0f) {
            return in;
        }
        Vec2 v = in.scale(0.98f);
        v = v.scale(use);
        if (sneak) {
            v = v.scale(0.3f);
        }
        Method square = Class.forName("net.minecraft.client.player.LocalPlayer").getDeclaredMethod("modifyInputSpeedForSquareMovement", Vec2.class);
        square.setAccessible(true);
        return (Vec2) square.invoke(null, v);
    }

    @Test
    public void usingAnItemScalesTheKeysAsVanillaDoes() throws Exception {
        for (float use : new float[]{0.2f, 0.5f, 1.0f}) {
            for (int f = -1; f <= 1; f++) {
                for (int s = -1; s <= 1; s++) {
                    for (boolean sneak : new boolean[]{false, true}) {
                        Vec2 v = vanilla(f, s, use, sneak);
                        float[] sim = PlayerSim.keyInput(f, s, use, sneak);
                        String at = "use " + use + " keys " + f + "," + s + " sneak " + sneak;
                        assertEquals(at + " strafe", v.x, sim[0], 0f);
                        assertEquals(at + " forward", v.y, sim[1], 0f);
                    }
                }
            }
        }
        // the boolean form is the default UseEffects multiplier
        float[] a = PlayerSim.keyInput(1, 0, true, false), b = PlayerSim.keyInput(1, 0, 0.2f, false);
        assertEquals(a[1], b[1], 0f);
    }

    /** LocalPlayer.canStartSprinting refuses while the item slows; a sprint already running goes on (shouldStopRunSprinting). */
    @Test
    public void anItemInUseBlocksTheSprintKeyButNotARunningSprint() {
        var store = PlayerSimVanillaDiff.flat(net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        PlayerSim sim = new PlayerSim(new baritone.pathing.kinematic.BsiWorld(new HeadlessBlockStateInterface(store)));
        sim.x = 0.5;
        sim.y = -60;
        sim.z = 0.5;
        sim.onGround = true;
        sim.sprintStartBlocked = true;
        float[] in = PlayerSim.keyInput(1, 0, 0.2f, false);
        sim.tickImpulse(0f, in[0], in[1], true, true, false, false);
        assertFalse("the key does not start a sprint while the item slows", sim.sprinting);
        sim.sprintStartBlocked = false;
        sim.tickImpulse(0f, in[0], in[1], true, true, false, false);
        assertTrue(sim.sprinting);
        sim.sprintStartBlocked = true;
        sim.tickImpulse(0f, in[0], in[1], true, true, false, false);
        assertTrue("a running sprint goes on", sim.sprinting);
    }
}

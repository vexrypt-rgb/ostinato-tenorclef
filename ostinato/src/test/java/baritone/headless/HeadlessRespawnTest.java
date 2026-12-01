/*
 * Ostinato: a respawn gives the headless bot vanilla's fresh body, and a teleport drops motion queued before it.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HeadlessRespawnTest {

    @BeforeClass
    public static void bootstrap() {
        PlayerSimVanillaDiffTest.bootstrap();
    }

    @Test
    public void respawnResetIsAFreshBody() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPlayer p = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Me"));
        p.addEffect(new MobEffectInstance(MobEffects.SPEED, 600, 1));
        p.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, 600, 1));
        p.setDeltaMovement(0.4, 0.3, -0.2);
        p.fallDistance = 3.5;
        p.setSprinting(true);
        for (int i = 0; i < 30; i++) p.tickAttackStrength();
        p.hurtTime = 7;
        p.setYRot(38.85f);
        double sprintingSpeed = p.getAttributeValue(Attributes.MOVEMENT_SPEED);
        assertTrue(p.getAttackStrengthScale(0f) > 0.9f);

        p.respawnReset();

        assertTrue("effects gone", p.getActiveEffects().isEmpty());
        assertEquals("and their speed modifier with them", 0.1f, (float) p.getAttributeValue(Attributes.MOVEMENT_SPEED), 1e-7f);
        assertTrue(sprintingSpeed > p.getAttributeValue(Attributes.MOVEMENT_SPEED));
        assertEquals(Vec3.ZERO, p.getDeltaMovement());
        assertEquals(0.0, p.fallDistance, 0.0);
        assertFalse(p.isSprinting());
        assertTrue("an empty attack charge", p.getAttackStrengthScale(0f) < 0.2f);
        assertEquals(0, p.hurtTime);
        assertEquals("handleRespawn: a new player faces -180 until the teleport", -180.0f, p.getYRot(), 0f);
    }

    /** Knockback received before a teleport is overwritten by it (vanilla applied it on receipt); the packet's delta wins. */
    @Test
    public void teleportDropsQueuedMotionAndTakesThePacketsDelta() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessMovement m = new HeadlessMovement(new HeadlessBlockStateInterface(store), List.of());
        m.rotation(0f, 0f);
        m.start(0.5, -60.0, 0.5, true);
        m.applyVelocity(new Vec3(0.6, 0.4, 0.6));
        assertTrue(m.hasPendingVelocity());
        m.resync(9.5, -60.0, -5.5, true, Vec3.ZERO);
        assertFalse("the queued knockback does not outlive the teleport", m.hasPendingVelocity());
        assertEquals(0.0, m.sim().vx, 0.0);
        assertEquals(0.0, m.sim().vz, 0.0);
        m.applyVelocity(new Vec3(0.6, 0.4, 0.6));
        m.resync(9.5, -60.0, -5.5, true, new Vec3(0.1, 0.0, -0.1));
        assertFalse(m.hasPendingVelocity());
        assertEquals(0.1, m.sim().vx, 0.0);
        assertEquals(-0.1, m.sim().vz, 0.0);
    }
}

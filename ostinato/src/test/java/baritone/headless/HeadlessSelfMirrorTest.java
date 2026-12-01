/*
 * Ostinato: the bot's own player as the fight reads it: effects, cooldowns, absorption and hurt from the server's
 * packets, and a client tick that moves timers and nothing the sim owns.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.protocol.game.ClientboundCooldownPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HeadlessSelfMirrorTest {

    private static final int SELF = 3;

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    private static HeadlessPlayer self() {
        HeadlessLevel level = HeadlessLevel.create(new HeadlessChunkStore(), HeadlessRuntime.sharedRegistries());
        HeadlessPlayer p = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Me"));
        p.setId(SELF);
        return p;
    }

    @Test
    public void effectsComeAndGoWithTheServersPackets() {
        HeadlessPlayer me = self();
        assertFalse(me.hasEffect(MobEffects.STRENGTH));
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundUpdateMobEffectPacket(SELF,
                new MobEffectInstance(MobEffects.STRENGTH, 200, 1), false), SELF));
        assertTrue(me.hasEffect(MobEffects.STRENGTH));
        assertEquals(1, me.getEffect(MobEffects.STRENGTH).getAmplifier());
        // someone else's effect is not this player's
        assertFalse(HeadlessSelfMirror.handle(me, new ClientboundUpdateMobEffectPacket(SELF + 1,
                new MobEffectInstance(MobEffects.SPEED, 200, 0), false), SELF));
        assertFalse(me.hasEffect(MobEffects.SPEED));
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundRemoveMobEffectPacket(SELF, MobEffects.STRENGTH), SELF));
        assertFalse(me.hasEffect(MobEffects.STRENGTH));
    }

    @Test
    public void aCooldownPacketPutsTheItemOnCooldownAndItRunsOut() {
        HeadlessPlayer me = self();
        ItemStack pearl = new ItemStack(Items.ENDER_PEARL);
        assertFalse(me.getCooldowns().isOnCooldown(pearl));
        var group = me.getCooldowns().getCooldownGroup(pearl);
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundCooldownPacket(group, 3), SELF));
        assertTrue(me.getCooldowns().isOnCooldown(pearl));
        for (int i = 0; i < 3; i++) {
            HeadlessSelfMirror.tick(me);
        }
        assertFalse("the cooldown runs out as the client's ticks go by", me.getCooldowns().isOnCooldown(pearl));
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundCooldownPacket(group, 40), SELF));
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundCooldownPacket(group, 0), SELF));
        assertFalse("a zero duration clears it", me.getCooldowns().isOnCooldown(pearl));
    }

    @Test
    public void absorptionComesFromTheServersEntityData() {
        HeadlessPlayer me = self(), server = self();
        // absorption is clamped to the max-absorption attribute, which a golden apple's effect raises; give the server body that
        server.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_ABSORPTION).setBaseValue(20.0);
        server.setAbsorptionAmount(4.0f);
        var dirty = server.getEntityData().packDirty();
        assertTrue(dirty != null && !dirty.isEmpty());
        assertEquals(0.0f, me.getAbsorptionAmount(), 0.0f);
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundSetEntityDataPacket(SELF, dirty), SELF));
        assertEquals("absorption hearts reach the bot", 4.0f, me.getAbsorptionAmount(), 0.0f);
    }

    @Test
    public void theHurtFlashIsSetAndRunsDown() {
        HeadlessPlayer me = self();
        assertTrue(HeadlessSelfMirror.handle(me, new ClientboundHurtAnimationPacket(SELF, 0f), SELF));
        assertTrue(me.hurtTime > 0);
        for (int i = 0; i < 20; i++) {
            HeadlessSelfMirror.tick(me);
        }
        assertEquals(0, me.hurtTime);
    }

    @Test
    public void aSelfTickAdvancesTimersAndLeavesTheSimsBodyAlone() {
        HeadlessPlayer me = self();
        me.setPos(10.5, 64.0, -3.25);
        me.setDeltaMovement(0.1, -0.0784, 0.2);
        me.setYRot(77f);
        me.setXRot(12f);
        me.setOnGround(true);
        me.setSprinting(true);
        me.setPose(Pose.STANDING);
        int before = me.tickCount;
        for (int i = 0; i < 5; i++) {
            HeadlessSelfMirror.tick(me);
        }
        assertEquals("tickCount counts client ticks", before + 5, me.tickCount);
        assertEquals(10.5, me.getX(), 0.0);
        assertEquals(64.0, me.getY(), 0.0);
        assertEquals(-3.25, me.getZ(), 0.0);
        assertEquals(new Vec3(0.1, -0.0784, 0.2), me.getDeltaMovement());
        assertEquals(77f, me.getYRot(), 0f);
        assertEquals(12f, me.getXRot(), 0f);
        assertTrue(me.isSprinting());
        assertEquals(Pose.STANDING, me.getPose());
    }

    @Test
    public void attackStrengthGainsExactlyOneTickPerClientTick() {
        // The live driver also calls tickAttackStrength() because the player is otherwise never ticked. If the vanilla
        // Player.tick() ticks the charge too, a fight that ticks both would charge twice as fast: the real charge is a
        // rule, so this pins what one self tick adds.
        HeadlessPlayer me = self();
        me.resetAttackStrengthTicker();
        float zero = me.getAttackStrengthScale(0.0f);
        HeadlessSelfMirror.tick(me);
        float afterSelfTick = me.getAttackStrengthScale(0.0f);
        me.resetAttackStrengthTicker();
        me.tickAttackStrength();
        float afterManualTick = me.getAttackStrengthScale(0.0f);
        System.out.println("ATTACKSTRENGTH zero=" + zero + " afterSelfTick=" + afterSelfTick + " afterManualTick=" + afterManualTick);
        assertEquals("one self tick = one tick of charge, the same as the manual tick the driver would otherwise make",
                afterManualTick, afterSelfTick, 1e-6f);
    }
}

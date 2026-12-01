/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * The bot's own player as the fight reads it. HeadlessPlayer is never ticked by the game and ignores packets about
 * itself, so a fight would see no mob effects, no item cooldowns (pearls, a disabled shield), no absorption hearts,
 * no hurt flash and a tick count stuck at 0. This applies those packets, and ticks the player once a tick, the way a
 * vanilla client's LocalPlayer sees them, through the same vanilla methods the client's packet handlers call.
 * <p>
 * Movement stays with PlayerSim: the tick below changes timers, never the body's position, velocity or pose, and the
 * live driver copies the sim body back over it each tick regardless.
 */
package baritone.headless;

import net.minecraft.network.protocol.game.ClientboundCooldownPacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;

public final class HeadlessSelfMirror {

    /** The living-entity death event: the bot's own death arrives as PlayerCombatKill, so this one is left to it. */
    private static final byte DEATH_EVENT = 3;

    private HeadlessSelfMirror() {
    }

    /**
     * Applies a packet about the bot's own player.
     *
     * @return true when the packet was about {@code selfId} and has been dealt with; false when it is someone else's
     * (or not one of these), so the caller goes on to the entity tracker
     */
    public static boolean handle(HeadlessPlayer self, Object packet, int selfId) {
        if (self == null) {
            return false;
        }
        if (packet instanceof ClientboundUpdateMobEffectPacket p && p.getEntityId() == selfId) {
            applyEffect(self, p);
            return true;
        }
        if (packet instanceof ClientboundRemoveMobEffectPacket p && p.entityId() == selfId) {
            self.removeEffectNoUpdate(p.effect());
            return true;
        }
        if (packet instanceof ClientboundCooldownPacket p) {
            // a cooldown packet is always about the receiving player
            if (p.duration() == 0) {
                self.getCooldowns().removeCooldown(p.cooldownGroup());
            } else {
                self.getCooldowns().addCooldown(p.cooldownGroup(), p.duration());
            }
            return true;
        }
        if (packet instanceof ClientboundSetEntityDataPacket p && p.id() == selfId) {
            // Everything but the shared flags and the pose, which PlayerSim owns: absorption, and the use-item flags
            // that end an eat or a draw (as a LocalPlayer learns it from the server).
            self.applyServerData(p.packedItems());
            return true;
        }
        if (packet instanceof ClientboundHurtAnimationPacket p && p.id() == selfId) {
            self.animateHurt(p.yaw());
            return true;
        }
        if (packet instanceof ClientboundDamageEventPacket p && p.entityId() == selfId) {
            try {
                self.handleDamageEvent(p.getSource(self.level()));
            } catch (RuntimeException e) {
                self.animateHurt(0f);
            }
            return true;
        }
        if (packet instanceof ClientboundEntityEventPacket p && HeadlessPacketAccess.entityEventId(p) == selfId) {
            if (p.getEventId() != DEATH_EVENT) {
                try {
                    self.handleEntityEvent(p.getEventId());
                } catch (RuntimeException ignored) {
                }
            }
            return true;
        }
        return false;
    }

    /**
     * One client tick of the bot's own player, as ClientLevel.tickNonPassenger runs it. Timers only: the vanilla tick
     * also drags the velocity and may touch the flags PlayerSim owns, so those are put back as they were. It ticks the
     * attack-strength charge itself (one tick, the same as {@link HeadlessPlayer#tickAttackStrength}), so a caller that
     * runs this must not also call that, or the charge would fill twice as fast.
     */
    public static void tick(HeadlessPlayer self) {
        net.minecraft.world.phys.Vec3 pos = self.position(), vel = self.getDeltaMovement();
        boolean ground = self.onGround(), sprint = self.isSprinting(), swim = self.isSwimming(), shift = self.isShiftKeyDown();
        boolean hCollide = self.horizontalCollision, vCollide = self.verticalCollision;
        net.minecraft.world.entity.Pose pose = self.getPose();
        float yRot = self.getYRot(), xRot = self.getXRot();
        Runnable body = () -> {
            self.commonTick(); // ClientLevel.tickNonPassenger: commonTick() (invulnerableTime, old pos, interpolation, tickCount), then tick()
            self.tick();
            if (!self.position().equals(pos)) {
                self.setPos(pos);
            }
            self.setDeltaMovement(vel);
            self.setOnGround(ground);
            self.setSprinting(sprint);
            self.setSwimming(swim);
            self.setShiftKeyDown(shift);
            self.horizontalCollision = hCollide;
            self.verticalCollision = vCollide;
            self.setYRot(yRot);
            self.setXRot(xRot);
            if (self.getPose() != pose) {
                self.setPose(pose);
            }
        };
        if (self.level() instanceof HeadlessLevel level) {
            level.asClient(body);
        } else {
            body.run();
        }
    }

    /** What an entity that is not the bot's own looks like to the effect packets: used for remote entities. */
    public static void applyEffect(LivingEntity entity, ClientboundUpdateMobEffectPacket p) {
        // ClientPacketListener.handleUpdateMobEffect, line for line
        MobEffectInstance instance = new MobEffectInstance(p.getEffect(), p.getEffectDurationTicks(), p.getEffectAmplifier(),
                p.isEffectAmbient(), p.isEffectVisible(), p.effectShowsIcon(), null);
        if (!p.shouldBlend()) {
            instance.skipBlending();
        }
        entity.forceAddEffect(instance, null);
    }
}

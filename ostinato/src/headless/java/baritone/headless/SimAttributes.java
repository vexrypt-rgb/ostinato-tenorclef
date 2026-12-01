/*
 * Ostinato: the parts of the client body's attributes and effects that PlayerSim reads, taken the way vanilla reads them.
 */
package baritone.headless;

import baritone.pathing.kinematic.PlayerSim;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * Ostinato: PlayerSim's ground speed, jump power and slow-block efficiency from the headless body, which carries the
 * server's attribute snapshots (HeadlessBot.applyAttributeUpdates) and effects (HeadlessSelfMirror). Without this the
 * headless sim ran at plain speed under Speed, Slowness and Jump Boost, so the position it reported was not where the
 * server (or a vanilla client) would put the body: a correction every tick of a speed-potion fight.
 * <ul>
 *     <li>Player.getSpeed is the MOVEMENT_SPEED value; the sprint part of it is PlayerSim's own (it decides the
 *     sprint), so the scale is the value without LivingEntity's "sprinting" modifier, over the 0.1F base.</li>
 *     <li>LivingEntity.getJumpPower: JUMP_STRENGTH, plus getJumpBoostPower's 0.1F per Jump Boost level.</li>
 *     <li>LivingEntity.getBlockSpeedFactor: MOVEMENT_EFFICIENCY.</li>
 * </ul>
 */
public final class SimAttributes {

    private static final Identifier SPRINTING = Identifier.withDefaultNamespace("sprinting");
    private static final double BASE_SPEED = 0.1f;

    private SimAttributes() {
    }

    public static void apply(PlayerSim sim, LivingEntity body) {
        AttributeInstance speed = body.getAttribute(Attributes.MOVEMENT_SPEED);
        sim.speedScale = speed == null ? 1.0 : walkSpeed(speed) / BASE_SPEED;
        sim.jumpStrength = body.getAttributeValue(Attributes.JUMP_STRENGTH);
        MobEffectInstance boost = body.getEffect(MobEffects.JUMP_BOOST);
        sim.jumpBoost = boost == null ? 0.0 : (double) (0.1F * (boost.getAmplifier() + 1.0F));
        sim.movementEfficiency = body.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY);
    }

    /** The MOVEMENT_SPEED value as AttributeInstance.calculateValue gives it with the sprint modifier left out. */
    static double walkSpeed(AttributeInstance speed) {
        if (speed.getModifier(SPRINTING) == null) {
            return speed.getValue();
        }
        AttributeInstance copy = new AttributeInstance(speed.getAttribute(), ignored -> {
        });
        copy.replaceFrom(speed);
        copy.removeModifier(SPRINTING);
        return copy.getValue();
    }
}

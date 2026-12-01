/*
 * Ostinato: what a combat model sees of a fight tick. New file.
 */
package baritone.process;

import baritone.health.Hp;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * Ostinato: the fixed feature vector of one fight tick, for the dataset and for a model's inputs. Every value is scaled
 * to about -1..1. Velocities are in the frame of the line to the foe: along it (positive closing) and across it. The
 * names, their order and {@link #VERSION} make {@link #hash}; a model file carries the hash it was trained on and is
 * refused under any other (a model reading the wrong column is worse than no model).
 */
public final class CombatFeatures {

    public static final int VERSION = 1;

    public static final List<String> NAMES = List.of(
            "my_hp", "my_abs", "foe_hp", "dist", "hdist", "dy",
            "my_v_along", "my_v_across", "my_vy", "foe_v_along", "foe_v_across", "foe_vy",
            "my_ground", "foe_ground", "my_sprint", "foe_swinging", "foe_using", "foe_eating", "foe_blocking",
            "charge", "my_hurt", "foe_hurt", "my_fall", "my_using", "los",
            "apples", "heal_pots", "totem_off", "totems", "pearls", "shield_off",
            "held_sword", "held_axe", "held_mace", "held_spear", "eat_ticks", "mace_phase", "pearl_stage");

    public static final int SIZE = NAMES.size();

    private CombatFeatures() {
    }

    /** {@link #NAMES} and {@link #VERSION} hashed: what a model file must name to be used. */
    public static String hash() {
        return Integer.toHexString((VERSION + ":" + String.join(",", NAMES)).hashCode());
    }

    static float[] read(Player me, LivingEntity foe, Vec3 foeVel, boolean los, int eatTicks, int macePhase, int pearlStage) {
        float[] f = new float[SIZE];
        Vec3 gap = foe.position().subtract(me.position());
        double h = Math.sqrt(gap.x * gap.x + gap.z * gap.z);
        double ux = h > 1e-6 ? gap.x / h : 0, uz = h > 1e-6 ? gap.z / h : 1;
        Vec3 mv = me.getDeltaMovement();
        int i = 0;
        f[i++] = (me.getHealth() + me.getAbsorptionAmount()) / 20f;
        f[i++] = me.getAbsorptionAmount() / 20f;
        f[i++] = Hp.total(foe) / 20f;
        f[i++] = (float) (CombatGeometry.eyeToBox(me, foe) / 8);
        f[i++] = (float) (h / 8);
        f[i++] = (float) (gap.y / 4);
        f[i++] = (float) ((mv.x * ux + mv.z * uz) * 3);
        f[i++] = (float) ((mv.x * uz - mv.z * ux) * 3);
        f[i++] = (float) mv.y;
        f[i++] = (float) (-(foeVel.x * ux + foeVel.z * uz) * 3); // positive: coming at us
        f[i++] = (float) ((foeVel.x * uz - foeVel.z * ux) * 3);
        f[i++] = (float) foeVel.y;
        f[i++] = me.onGround() ? 1 : 0;
        f[i++] = foe.onGround() ? 1 : 0;
        f[i++] = me.isSprinting() ? 1 : 0;
        f[i++] = foe.isSwinging() ? 1 : 0;
        f[i++] = foe.isUsingItem() ? 1 : 0;
        f[i++] = foe.isUsingItem() && foe.getUseItem().has(DataComponents.FOOD) ? 1 : 0;
        f[i++] = foe.isBlocking() ? 1 : 0;
        f[i++] = me.getAttackStrengthScale(0.5f);
        f[i++] = me.hurtTime / 10f;
        f[i++] = foe.hurtTime / 10f;
        f[i++] = (float) Math.min(1, me.fallDistance / 4);
        f[i++] = me.isUsingItem() ? 1 : 0;
        f[i++] = los ? 1 : 0;
        int apples = 0, pots = 0, totems = 0, pearls = 0;
        for (int s = 0; s < me.getInventory().getContainerSize(); s++) {
            ItemStack st = me.getInventory().getItem(s);
            if (st.isEmpty()) continue;
            if (st.is(Items.GOLDEN_APPLE) || st.is(Items.ENCHANTED_GOLDEN_APPLE)) apples += st.getCount();
            else if (st.is(Items.SPLASH_POTION) || st.is(Items.POTION)) pots += st.getCount();
            else if (st.is(Items.TOTEM_OF_UNDYING)) totems += st.getCount();
            else if (st.is(Items.ENDER_PEARL)) pearls += st.getCount();
        }
        ItemStack off = me.getOffhandItem(), held = me.getMainHandItem();
        f[i++] = Math.min(1, apples / 16f);
        f[i++] = Math.min(1, pots / 8f);
        f[i++] = off.is(Items.TOTEM_OF_UNDYING) ? 1 : 0;
        f[i++] = Math.min(1, totems / 4f);
        f[i++] = Math.min(1, pearls / 16f);
        f[i++] = off.is(Items.SHIELD) ? 1 : 0;
        String id = held.isEmpty() ? "" : held.getItem().toString();
        f[i++] = id.endsWith("_sword") ? 1 : 0;
        f[i++] = id.endsWith("_axe") ? 1 : 0;
        f[i++] = held.is(Items.MACE) ? 1 : 0;
        f[i++] = id.endsWith("_spear") ? 1 : 0;
        f[i++] = Math.min(1, eatTicks / 32f);
        f[i++] = macePhase > 0 ? 1 : 0;
        f[i++] = pearlStage > 0 ? 1 : 0;
        return f;
    }
}

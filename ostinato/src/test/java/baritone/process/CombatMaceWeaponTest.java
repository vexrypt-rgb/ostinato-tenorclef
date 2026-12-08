package baritone.process;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Items;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: off the dive, the mace play puts the mace or a wind charge away and leaves the sword-or-axe choice to melee,
 * which takes the axe to a raised shield. Re-picking the sword whenever an axe was in hand made a sword/axe swap loop,
 * a run of ticks without a swing, 5 to 12 times in every ranked-kits-2 mace fight.
 */
public class CombatMaceWeaponTest {

    @BeforeClass
    public static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    public void swordsAndAxesAreLeftToMelee() {
        assertTrue(CombatMace.meleeInHand(Items.NETHERITE_SWORD));
        assertTrue("the axe melee drew for a shield stays out", CombatMace.meleeInHand(Items.NETHERITE_AXE));
        assertTrue(CombatMace.meleeInHand(Items.COPPER_AXE));
    }

    @Test
    public void theMaceAndWhatItFliesWithArePutAway() {
        assertFalse(CombatMace.meleeInHand(Items.MACE));
        assertFalse(CombatMace.meleeInHand(Items.WIND_CHARGE));
        assertFalse(CombatMace.meleeInHand(Items.GOLDEN_APPLE));
    }

    @Test
    public void aBlockKeepsAWeaponThatLeavesTheUseKeyToTheShield() {
        // a weapon already in hand lets the shield rise: no swap, so no lost charge
        assertTrue(CombatShield.keepsHandWhileBlocking(Items.NETHERITE_AXE));
        assertTrue(CombatShield.keepsHandWhileBlocking(Items.NETHERITE_SWORD));
        assertTrue(CombatShield.keepsHandWhileBlocking(Items.MACE));
        // these have a use of their own, which the use key would start instead of the shield
        assertFalse(CombatShield.keepsHandWhileBlocking(Items.GOLDEN_APPLE));
        assertFalse(CombatShield.keepsHandWhileBlocking(Items.WIND_CHARGE));
        assertFalse(CombatShield.keepsHandWhileBlocking(Items.ENDER_PEARL));
    }

    @Test
    public void aDiveOntoARaisedShieldKeepsTheAxeUntilItSwings() {
        // train-1v1-1 G9-12-G8 t151-156: falling 2.7 above a raised shield, in reach, no axe swung yet
        assertTrue(CombatMace.breachSlam(true, true, 2.7, 1000, 2.79));
        // then the mace: no shield, no axe, a fresh axe swing, a short fall, or out of reach
        assertFalse(CombatMace.breachSlam(false, true, 2.7, 1000, 2.79));
        assertFalse(CombatMace.breachSlam(true, false, 2.7, 1000, 2.79));
        assertFalse("the axe swung this tick: the mace lands next", CombatMace.breachSlam(true, true, 2.7, 0, 2.79));
        assertFalse(CombatMace.breachSlam(true, true, 1.0, 1000, 2.79));
        assertFalse(CombatMace.breachSlam(true, true, 2.7, 1000, 3.2));
    }

    @Test
    public void aBreachIsFollowedByTheMaceAtAnyChargeWhenTheTraitIsOn() {
        // run 8 G9-5-G8 t4577-4581: the axe at 2.45 above a raised shield, the mace back in hand at 0.00 charge, landed unswung
        assertTrue(CombatMace.breachFollowUp(true, 2, 2.4));
        assertTrue(CombatMace.breachFollowUp(true, 6, 3.0));
        assertFalse("off: the default dive", CombatMace.breachFollowUp(false, 2, 2.4));
        assertFalse("the axe swung this tick", CombatMace.breachFollowUp(true, 0, 2.4));
        assertFalse("too long after the axe", CombatMace.breachFollowUp(true, 7, 2.4));
        assertFalse("no smash without a fall", CombatMace.breachFollowUp(true, 2, 1.5));
    }

    @Test
    public void aDiveOntoARaisedShieldTakesTheAxeUpATickBeforeReach() {
        // ab-breach-1 G10-4-G1 t3664: 3.01 out, falling 0.87 a tick, above a raised shield
        assertTrue(CombatMace.breachArmNow(true, true, 2.0, 1000, 3.01, -0.87));
        assertTrue(CombatMace.breachArmNow(true, true, 2.0, 1000, 4.2, -0.87));
        assertFalse("in reach: the breach itself", CombatMace.breachArmNow(true, true, 2.0, 1000, 2.9, -0.87));
        assertFalse("two ticks out", CombatMace.breachArmNow(true, true, 2.0, 1000, 4.5, -0.87));
        assertFalse("no shield", CombatMace.breachArmNow(false, true, 2.0, 1000, 3.5, -0.87));
        assertFalse("no axe", CombatMace.breachArmNow(true, false, 2.0, 1000, 3.5, -0.87));
        assertFalse("not falling yet", CombatMace.breachArmNow(true, true, 1.0, 1000, 3.5, -0.87));
        assertFalse("the axe swung lately", CombatMace.breachArmNow(true, true, 2.0, 5, 3.5, -0.87));
    }
}

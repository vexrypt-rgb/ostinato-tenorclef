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
        // crystal-mace-fix-1 G4-1-G5 ticks 665-668: the block took the mace, the ground play the axe, every tick
        assertTrue(CombatShield.keepsHandWhileBlocking(Items.NETHERITE_AXE));
        assertTrue(CombatShield.keepsHandWhileBlocking(Items.NETHERITE_SWORD));
        assertTrue(CombatShield.keepsHandWhileBlocking(Items.MACE));
        // these have a use of their own, which the use key would start instead of the shield
        assertFalse(CombatShield.keepsHandWhileBlocking(Items.GOLDEN_APPLE));
        assertFalse(CombatShield.keepsHandWhileBlocking(Items.WIND_CHARGE));
        assertFalse(CombatShield.keepsHandWhileBlocking(Items.ENDER_PEARL));
    }
}

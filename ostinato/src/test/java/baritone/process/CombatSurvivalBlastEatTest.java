package baritone.process;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Ostinato: the crystal fighter's apple line (combat theory C1, gap G5); "cryeat" lowers it for the academy A/B. */
public class CombatSurvivalBlastEatTest {

    @Test
    public void theDefaultLineIsUnchangedAndCryeatLowersIt() {
        CombatSurvival s = new CombatSurvival(null, null, null, null, null, null, null, null);
        assertEquals(16f, s.blastEatLine(false), 0f);
        assertEquals(12f, s.blastEatLine(true), 0f);
        s.lowBlastEat = true;
        assertEquals(10f, s.blastEatLine(false), 0f);
        assertEquals(8f, s.blastEatLine(true), 0f);
    }
}

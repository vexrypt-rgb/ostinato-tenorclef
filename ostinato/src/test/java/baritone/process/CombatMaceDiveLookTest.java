package baritone.process;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Where the dive looks, against the eye its click is handled at. The positions are train-1v1-4 fight
 * 013409-G11-163-G19 tick 343: falling 0.99 a tick next to a target standing on the ground, the swing went out and did
 * nothing.
 */
public class CombatMaceDiveLookTest {

    private static final Vec3 FEET = new Vec3(996.96, -59.20, 1896.76);
    private static final Vec3 MOTION = new Vec3(-0.07, -0.99, -0.11);
    private static final Vec3 TARGET = new Vec3(996.23, -60.00, 1896.29);
    private static final AABB BOX = new AABB(TARGET.x - 0.3, TARGET.y, TARGET.z - 0.3, TARGET.x + 0.3, TARGET.y + 1.8, TARGET.z + 0.3);

    private static Vec3 eye(Vec3 feet) {
        return feet.add(0, 1.62, 0);
    }

    /** Where the dive aims: the box's point nearest the eye. */
    private static final Vec3 AIM = CombatGeometry.aimPoint(eye(FEET), BOX);

    /** The click's ray: from the eye, toward where the look points, as far as the reach. */
    private static boolean rayHits(Vec3 eye, Vec3 lookAt) {
        Vec3 dir = lookAt.subtract(eye).normalize();
        return BOX.clip(eye, eye.add(dir.scale(3.0))).isPresent();
    }

    @Test
    public void aClickHandledBeforeTheMoveLooksAtTheTargetFromWhereItStands() {
        Vec3 look = CombatMace.diveLook(AIM, MOTION, false, true);
        assertEquals(AIM, look);
        assertTrue(rayHits(eye(FEET), look));
    }

    @Test
    public void theNextTickLeadFromTodaysEyeGoesOverTheHead() {
        Vec3 led = CombatMace.diveLook(AIM, MOTION, false, false);
        assertFalse("the miss the logs showed", rayHits(eye(FEET), led));
        assertEquals("the client keeps its lead", AIM.subtract(MOTION), led);
    }

    @Test
    public void aSpearDiveLooksAtTheAimPointEitherWay() {
        assertEquals(AIM, CombatMace.diveLook(AIM, MOTION, true, false));
        assertEquals(AIM, CombatMace.diveLook(AIM, MOTION, true, true));
    }
}

package baritone.headless;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The fleet's start-up preload finds and loads the Baritone stack the client builds at game start. */
public class HeadlessClassWarmupTest {

    @Test
    public void theFightStackIsListedAndLoads() {
        List<String> names = HeadlessClassWarmup.classNames(baritone.process.PvpProcess.class);
        assertTrue("PvpProcess itself: " + names.size(), names.contains("baritone.process.PvpProcess"));
        assertTrue("its combat parts", names.contains("baritone.process.CombatMelee"));
        assertTrue("the planner", names.stream().anyMatch(n -> n.startsWith("baritone.scherzo.")));
        for (String n : names) {
            assertTrue("only Baritone: " + n, n.startsWith("baritone."));
            assertFalse("no launch glue: " + n, n.startsWith("baritone.launch."));
        }
        int loaded = HeadlessClassWarmup.preload(baritone.process.PvpProcess.class);
        assertTrue("most of them load: " + loaded + " of " + names.size(), loaded >= names.size() * 9 / 10);
    }

    @Test
    public void mixinGlueIsNeverLoadedDirectly() {
        assertFalse(HeadlessClassWarmup.wanted("baritone/launch/mixins/MixinMinecraft.class"));
        assertFalse(HeadlessClassWarmup.wanted("net/minecraft/client/Minecraft.class"));
        assertTrue(HeadlessClassWarmup.wanted("baritone/process/PvpProcess.class"));
    }
}

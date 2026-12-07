package baritone.process;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** Ostinato: a dataset tag is a relative path under the dataset directory, never one that climbs out of it. */
public class CombatDatasetTagTest {

    @Test
    public void tagsAreCleanRelativePaths() {
        assertNull(CombatDataset.cleanTag(null));
        assertNull(CombatDataset.cleanTag(""));
        assertNull(CombatDataset.cleanTag("/../.."));
        assertEquals("run1/c000-dataset-1v1-sword.diamond_iron", CombatDataset.cleanTag("run1/c000-dataset-1v1-sword.diamond@iron"));
        assertEquals("escape/x", CombatDataset.cleanTag("../escape/./x/.."));
        assertEquals("a/b", CombatDataset.cleanTag("a\\b"));
        assertEquals("a_b", CombatDataset.cleanTag("a b"));
    }
}

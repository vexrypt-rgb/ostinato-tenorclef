package baritone.gui.hud;

import baritone.process.ModelStatus;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Ostinato: which stages the model card shows. */
public class ModelHudTest {

    private static ModelStatus status(String acted, String vetoed) {
        ModelStatus st = new ModelStatus();
        st.stages = new String[]{"a", "b", "c", "d", "e", "f", "g", "h", "i"};
        st.p = new float[]{0.3f, 0.2f, 0.15f, 0.1f, 0.08f, 0.06f, 0.05f, 0.04f, 0.02f};
        st.acted = acted;
        st.vetoed = vetoed;
        st.threshold = 0.03f;
        return st;
    }

    @Test
    public void theHighestRatedWhenNothingElseMatters() {
        assertEquals(List.of(0, 1, 2, 3, 4, 5), ModelHud.rows(status("a", "")));
    }

    @Test
    public void theActedAndTheHeldBackAlwaysShow() {
        List<Integer> rows = ModelHud.rows(status("h", "i"));
        assertEquals(ModelHud.ROWS, rows.size());
        assertTrue(rows.contains(7));
        assertTrue(rows.contains(8));
        assertEquals("highest first, the extra ones in place of the lowest", List.of(0, 1, 2, 3, 7, 8), rows);
    }


    @Test
    public void gridsAreSquare() {
        assertEquals(8, ModelHud.side(64));
        assertEquals(4, ModelHud.side(16));
        assertEquals(7, ModelHud.side(38));
        assertEquals(1, ModelHud.side(0));
    }

    @Test
    public void stageTagsAreUniqueForTheBundledModel() throws Exception {
        String[] stages = baritone.process.CombatGateModel.bundled().stages().toArray(new String[0]);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < stages.length; i++) {
            String t = ModelHud.tag(stages, i);
            assertEquals(2, t.length());
            assertTrue("tag " + t + " for " + stages[i] + " repeats", seen.add(t));
        }
    }

    @Test
    public void strongestBySize() {
        org.junit.Assert.assertArrayEquals(new int[]{2, 0}, ModelHud.strongest(new float[]{0.5f, 0.1f, -0.9f}, 2));
        assertEquals(1, ModelHud.strongest(new float[]{1}, 3).length);
    }

    @Test
    public void heightWithAndWithoutANetwork() {
        ModelStatus net = status("a", "");
        net.layers = new float[][]{new float[38], new float[64], new float[64]};
        assertTrue(ModelHud.height(net) > ModelHud.height(status("a", "")));
    }
}

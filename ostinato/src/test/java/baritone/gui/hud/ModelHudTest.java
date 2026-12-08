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
    public void heightFollowsTheRows() {
        ModelStatus none = new ModelStatus();
        assertTrue(ModelHud.height(status("a", "")) > ModelHud.height(none));
    }
}

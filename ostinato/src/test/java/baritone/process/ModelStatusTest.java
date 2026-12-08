package baritone.process;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/** Ostinato: the model card's snapshot, and the gate's probabilities it reads. */
public class ModelStatusTest {

    @Test
    public void barsAreOnALogScaleFromTheFloorToOne() {
        assertEquals(0, ModelStatus.bar(0), 0);
        assertEquals(0, ModelStatus.bar(ModelStatus.FLOOR), 1e-6);
        assertEquals(0, ModelStatus.bar(Float.NaN), 0);
        assertEquals(1, ModelStatus.bar(1), 0);
        assertEquals("a tenth of the way per decade over three decades", 1 / 3.0, ModelStatus.bar(0.01f), 1e-5);
        assertTrue(ModelStatus.bar(0.02f) < ModelStatus.bar(0.5f));
    }

    @Test
    public void percentagesStayShort() {
        assertEquals("43%", ModelStatus.pct(0.431f));
        assertEquals("2.0%", ModelStatus.pct(0.02f));
        assertEquals("0.3%", ModelStatus.pct(0.003f));
        assertEquals("<0.1%", ModelStatus.pct(0.0001f));
        assertEquals("100%", ModelStatus.pct(0.999f));
    }

    @Test
    public void topVetoedAndAsked() {
        ModelStatus st = new ModelStatus();
        st.stages = new String[]{"eat", "close", "melee", "guard"};
        st.p = new float[]{0.05f, 0.6f, 0.3f, 0.05f};
        st.vetoed = "eat";
        st.asked = "eat,close";
        assertEquals(List.of(1, 2), st.top(2));
        assertEquals(4, st.top(10).size());
        assertTrue(st.vetoed("eat"));
        assertFalse("a name inside another is not it", st.vetoed("ea"));
        assertTrue(st.asked("close"));
        assertFalse(st.asked("melee"));
        assertTrue(new ModelStatus().top(3).isEmpty());
    }

    @Test
    public void recentCountsOnlyTheWindow() {
        ModelStatus.Recent r = new ModelStatus.Recent(4);
        r.add(true, true);
        r.add(true, false);
        r.add(false, false);
        ModelStatus st = new ModelStatus();
        r.into(st);
        assertEquals(3, st.window);
        assertEquals(2, st.askedTicks);
        assertEquals(1, st.vetoTicks);
        assertEquals(50, st.vetoPct());
        r.add(true, false);
        r.add(true, false); // the veto falls out of the window
        r.into(st);
        assertEquals(4, st.window);
        assertEquals(3, st.askedTicks);
        assertEquals(0, st.vetoTicks);
        assertEquals("held back 0% of 3", st.rate());
        r.clear();
        r.into(st);
        assertEquals(-1, st.vetoPct());
        assertEquals("not asked yet", st.rate());
    }

    @Test
    public void theCachedProbabilitiesAreTheGatesOwn() throws IOException {
        List<String> stages = List.of("eat", "close", "melee");
        CombatGateModel m = CombatGateModel.read(new ByteArrayInputStream(CombatGateModelTest.model(
                CombatFeatures.hash(), CombatFeatures.VERSION, stages, 0.2f, new float[]{0, 1, -1})), "t");
        float[] x = new float[CombatFeatures.SIZE];
        float[] p = m.cached(x);
        assertArrayEquals(m.probabilities(x), p, 0);
        assertSame("the same vector reads the same array", p, m.cached(x));
        assertEquals(m.allow("melee", x), p[2] >= m.threshold());
        assertEquals(m.allow("close", x), p[1] >= m.threshold());
    }

    @Test
    public void theBundledModelRatesEveryStage() throws IOException {
        CombatGateModel m = CombatGateModel.bundled();
        float[] p = m.cached(new float[CombatFeatures.SIZE]);
        assertEquals(m.stages().size(), p.length);
        double sum = 0;
        for (float v : p) sum += v;
        assertEquals(1, sum, 1e-4);
    }

    @Test
    public void activationsEndInTheProbabilities() throws IOException {
        CombatGateModel m = CombatGateModel.bundled();
        float[] x = new float[CombatFeatures.SIZE];
        x[0] = 0.5f;
        x[3] = 0.3f;
        float[][] layers = m.activations(x);
        assertEquals(CombatFeatures.SIZE, layers[0].length);
        assertArrayEquals(m.probabilities(x), layers[layers.length - 1], 0);
        for (int l = 1; l < layers.length - 1; l++) for (float v : layers[l]) assertTrue("ReLU", v >= 0);
    }

    @Test
    public void litIsAgainstTheLargestInTheLayer() {
        float[] a = {0, 2, -4};
        assertEquals(0, ModelStatus.lit(a, 0), 0);
        assertEquals(0.5f, ModelStatus.lit(a, 1), 1e-6);
        assertEquals(1, ModelStatus.lit(a, 2), 0);
        assertEquals(0, ModelStatus.lit(new float[3], 1), 0);
        assertEquals(0, ModelStatus.lit(null, 0), 0);
        assertEquals(ModelStatus.KEYS.length, new ModelStatus().keys.length);
    }
}

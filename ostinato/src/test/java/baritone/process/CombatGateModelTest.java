package baritone.process;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Ostinato: the gate model's file format and its allow rule. */
public class CombatGateModelTest {

    /** A one-layer model (logits = W x + b) over the real feature size, with the given stage biases. */
    static byte[] model(String hash, int version, List<String> stages, float threshold, float[] bias) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeBytes(CombatGateModel.MAGIC);
        out.writeInt(version);
        out.writeUTF(hash);
        out.writeInt(stages.size());
        for (String s : stages) out.writeUTF(s);
        out.writeFloat(threshold);
        int n = CombatFeatures.SIZE;
        out.writeInt(n);
        for (int i = 0; i < n; i++) out.writeFloat(0);
        for (int i = 0; i < n; i++) out.writeFloat(1);
        out.writeInt(1);
        out.writeInt(n);
        out.writeInt(stages.size());
        for (int o = 0; o < stages.size(); o++) for (int i = 0; i < n; i++) out.writeFloat(i == 0 ? (o == 0 ? 2 : 0) : 0); // stage 0 rises with my_hp
        for (int o = 0; o < stages.size(); o++) out.writeFloat(bias[o]);
        out.flush();
        return bytes.toByteArray();
    }

    @Test
    public void roundTripProbabilitiesAndTheGate() throws IOException {
        List<String> stages = List.of("eat", "close", "melee");
        CombatGateModel m = CombatGateModel.read(new ByteArrayInputStream(
                model(CombatFeatures.hash(), CombatFeatures.VERSION, stages, 0.2f, new float[]{0, 0, 0})), "t");
        float[] low = new float[CombatFeatures.SIZE], high = new float[CombatFeatures.SIZE];
        high[0] = 2; // full health
        float[] p = m.probabilities(low);
        assertEquals(1.0, p[0] + p[1] + p[2], 1e-5);
        assertEquals("equal logits", 1 / 3.0, p[0], 1e-5);
        assertTrue(m.allow("eat", low));
        float[] ph = m.probabilities(high);
        assertTrue(ph[0] > 0.9);
        assertFalse("close below the threshold at full health", m.allow("close", high));
        assertTrue("a stage the model does not know is allowed", m.allow("guard", high));
        assertEquals(stages, m.stages());
    }

    /**
     * The model trained by tools/train/train_gate.py (committed under headless-bot-logs/pvp/phase4/model) gives the
     * probabilities Python computed for its self-check vectors: the Java forward pass and the trainer agree.
     */
    @Test
    public void theTrainedModelMatchesTheTrainer() throws Exception {
        java.nio.file.Path dir = java.nio.file.Path.of("..", "headless-bot-logs", "pvp", "phase4", "model");
        java.nio.file.Path bin = dir.resolve("gate.bin"), report = dir.resolve("gate.report.json");
        org.junit.Assume.assumeTrue("no trained model in this checkout", java.nio.file.Files.exists(bin) && java.nio.file.Files.exists(report));
        CombatGateModel m = CombatGateModel.load(bin);
        com.google.gson.JsonObject r = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(report)).getAsJsonObject();
        com.google.gson.JsonArray checks = r.getAsJsonArray("selfcheck");
        assertTrue(checks.size() > 0);
        for (var c : checks) {
            var x = c.getAsJsonObject().getAsJsonArray("x");
            var p = c.getAsJsonObject().getAsJsonArray("p");
            float[] f = new float[x.size()];
            for (int i = 0; i < f.length; i++) f[i] = x.get(i).getAsFloat();
            float[] got = m.probabilities(f);
            for (int i = 0; i < got.length; i++) assertEquals("stage " + m.stages().get(i), p.get(i).getAsDouble(), got[i], 1e-4);
        }
    }

    @Test
    public void aModelForOtherFeaturesIsRefused() {
        assertThrows(IOException.class, () -> CombatGateModel.read(new ByteArrayInputStream(
                model("deadbeef", CombatFeatures.VERSION, List.of("eat"), 0.1f, new float[]{0})), "t"));
        assertThrows(IOException.class, () -> CombatGateModel.read(new ByteArrayInputStream(
                model(CombatFeatures.hash(), CombatFeatures.VERSION + 1, List.of("eat"), 0.1f, new float[]{0})), "t"));
    }

    /**
     * One model serves the whole fleet: bots on many threads asking at once get what one thread alone gets (the
     * per-thread cache of the last vector never leaks one bot's answer into another's).
     */
    @Test
    public void oneModelServesManyThreads() throws Exception {
        List<String> stages = List.of("eat", "close", "melee");
        CombatGateModel m = CombatGateModel.read(new java.io.ByteArrayInputStream(
                model(CombatFeatures.hash(), CombatFeatures.VERSION, stages, 0.2f, new float[]{0, 0, 0})), "t");
        int threads = 8, per = 2_000;
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger wrong = new java.util.concurrent.atomic.AtomicInteger();
        List<Thread> ts = new java.util.ArrayList<>();
        for (int t = 0; t < threads; t++) {
            int seed = t;
            Thread th = new Thread(() -> {
                java.util.Random r = new java.util.Random(seed);
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int i = 0; i < per; i++) {
                    float[] f = new float[CombatFeatures.SIZE];
                    f[0] = r.nextFloat() * 4 - 2;
                    boolean expect = m.probabilities(f)[1] >= 0.2f;
                    if (m.allow("close", f) != expect || m.allow("close", f) != expect) wrong.incrementAndGet();
                }
            });
            ts.add(th);
            th.start();
        }
        go.countDown();
        for (Thread th : ts) th.join();
        assertEquals(0, wrong.get());
    }
}

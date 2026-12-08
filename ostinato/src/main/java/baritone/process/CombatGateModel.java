/*
 * Ostinato: a small trained network that gates the PvP decision chain. New file.
 */
package baritone.process;

import baritone.api.combat.ICombatModel;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Ostinato: a multilayer perceptron (ReLU hidden layers, softmax output) over {@link CombatFeatures}, trained offline
 * (tools/train/train_gate.py) to say which stage of the chain acts in a tick. As a gate it allows a stage whose
 * probability is at least the file's threshold, and any stage it was not trained on. Pure Java: a few thousand
 * multiply-adds a tick, no native code. Immutable once loaded, so one instance may serve any number of bots.
 * <p>
 * File (big-endian, {@link java.io.DataOutput}): {@code "OSTGATE1"}, int schema version, UTF schema hash, int stage count,
 * that many UTF stage names, float threshold, int input size, float[in] mean, float[in] scale, int layer count, then per
 * layer: int in, int out, float[out * in] weights (row by row), float[out] bias.
 */
public final class CombatGateModel implements ICombatModel {

    static final String MAGIC = "OSTGATE1";

    private final String name;
    private final List<String> stages;
    private final Map<String, Integer> index = new HashMap<>();
    private final float threshold;
    private final float[] mean, scale;
    private final float[][][] w; // layer, out, in
    private final float[][] b;

    CombatGateModel(String name, List<String> stages, float threshold, float[] mean, float[] scale, float[][][] w, float[][] b) {
        this.name = name;
        this.stages = List.copyOf(stages);
        for (int i = 0; i < stages.size(); i++) index.put(stages.get(i), i);
        this.threshold = threshold;
        this.mean = mean;
        this.scale = scale;
        this.w = w;
        this.b = b;
    }

    /** Ostinato: the model a release carries (tools/academy/bundle.py), used when {@code pvpModel} is on with no file named. */
    public static final String BUNDLED = "/baritone/pvp/gate.bin";

    /** The bundled model; an IOException if the jar has none or it was trained on other features than this build reads. */
    public static CombatGateModel bundled() throws IOException {
        try (InputStream in = CombatGateModel.class.getResourceAsStream(BUNDLED)) {
            if (in == null) throw new IOException("no bundled model");
            return read(in, "bundled gate.bin");
        }
    }

    public static CombatGateModel load(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            return read(in, file.getFileName().toString());
        }
    }

    static CombatGateModel read(InputStream raw, String name) throws IOException {
        DataInputStream in = new DataInputStream(raw);
        byte[] magic = new byte[MAGIC.length()];
        in.readFully(magic);
        if (!MAGIC.equals(new String(magic, java.nio.charset.StandardCharsets.US_ASCII))) throw new IOException("not a gate model");
        int version = in.readInt();
        String hash = in.readUTF();
        if (version != CombatFeatures.VERSION || !hash.equals(CombatFeatures.hash())) {
            throw new IOException("trained on features v" + version + "/" + hash + ", this build reads v" + CombatFeatures.VERSION + "/" + CombatFeatures.hash());
        }
        int k = in.readInt();
        List<String> stages = new ArrayList<>(k);
        for (int i = 0; i < k; i++) stages.add(in.readUTF());
        float threshold = in.readFloat();
        int n = in.readInt();
        if (n != CombatFeatures.SIZE) throw new IOException("input size " + n + ", features " + CombatFeatures.SIZE);
        float[] mean = new float[n], scale = new float[n];
        for (int i = 0; i < n; i++) mean[i] = in.readFloat();
        for (int i = 0; i < n; i++) scale[i] = in.readFloat();
        int layers = in.readInt();
        float[][][] w = new float[layers][][];
        float[][] b = new float[layers][];
        int prev = n;
        for (int l = 0; l < layers; l++) {
            int li = in.readInt(), lo = in.readInt();
            if (li != prev) throw new IOException("layer " + l + " takes " + li + ", previous gives " + prev);
            w[l] = new float[lo][li];
            for (int o = 0; o < lo; o++) for (int i = 0; i < li; i++) w[l][o][i] = in.readFloat();
            b[l] = new float[lo];
            for (int o = 0; o < lo; o++) b[l][o] = in.readFloat();
            prev = lo;
        }
        if (prev != k) throw new IOException("output " + prev + ", stages " + k);
        return new CombatGateModel(name, stages, threshold, mean, scale, w, b);
    }

    /** Probabilities over {@link #stages()} for a feature vector. */
    public float[] probabilities(float[] x) {
        float[][] layers = activations(x);
        return layers[layers.length - 1];
    }

    /**
     * Every layer's values for a feature vector: the normalized input first, then each hidden layer after its ReLU,
     * then the probabilities over {@link #stages()} last.
     */
    public float[][] activations(float[] x) {
        float[][] out = new float[w.length + 1][];
        float[] a = new float[x.length];
        for (int i = 0; i < x.length; i++) a[i] = (x[i] - mean[i]) / scale[i];
        out[0] = a;
        for (int l = 0; l < w.length; l++) {
            float[] z = new float[w[l].length];
            for (int o = 0; o < z.length; o++) {
                float s = b[l][o];
                float[] row = w[l][o];
                for (int i = 0; i < row.length; i++) s += row[i] * a[i];
                z[o] = l < w.length - 1 ? Math.max(0, s) : s;
            }
            a = z;
            if (l < w.length - 1) out[l + 1] = z;
        }
        a = a.clone();
        out[w.length] = a;
        float max = Float.NEGATIVE_INFINITY;
        for (float v : a) max = Math.max(max, v);
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            a[i] = (float) Math.exp(a[i] - max);
            sum += a[i];
        }
        for (int i = 0; i < a.length; i++) a[i] /= (float) sum;
        return out;
    }

    /** The last input (by identity) and its probabilities, per thread: a tick asks about several stages with one vector. */
    private final ThreadLocal<Object[]> last = ThreadLocal.withInitial(() -> new Object[2]);

    @Override
    public boolean allow(String stage, float[] features) {
        Integer i = index.get(stage);
        if (i == null) return true;
        return cached(features)[i] >= threshold;
    }

    /** {@link #probabilities}, the same array again for the same input (by identity) on this thread. Do not change it. */
    float[] cached(float[] features) {
        Object[] c = last.get();
        if (c[0] == features) return (float[]) c[1];
        float[] p = probabilities(features);
        c[0] = features;
        c[1] = p;
        return p;
    }

    @Override
    public String name() {
        return name;
    }

    /** The same network with another threshold (an evaluation trying a stricter or looser gate). */
    public CombatGateModel withThreshold(float threshold) {
        return new CombatGateModel(name + "@" + threshold, stages, threshold, mean, scale, w, b);
    }

    public List<String> stages() {
        return Collections.unmodifiableList(stages);
    }

    public float threshold() {
        return threshold;
    }
}

/*
 * Ostinato: what the combat model is doing, for the HUD card. New file, replaces no Baritone code.
 */
package baritone.process;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * What the combat model made of this tick, as plain values for the HUD card: the model in force, its probability for
 * every stage against the threshold, the stage that acted, the stages it held back and how often it has held one back
 * lately. A copy made for show: nothing reads it back, and no decision looks at it.
 */
public final class ModelStatus {

    /** Lowest probability the bars show: below it a bar is empty. The bars are on a log scale from here to 1. */
    public static final float FLOOR = 1e-3f;

    /** A fight is under way and a model is in force. */
    public boolean active;
    /** The model's name ("<bundled>", a file name) and the probability a stage needs to be let start. */
    public String model = "";
    public float threshold;
    /** The stages the model rates, and its probability for each this tick (null when it has none: no gate model). */
    public String[] stages = new String[0];
    public float[] p;
    /** The stage that acted this tick ("" for none), the decision it took ("-" for none). */
    public String acted = "";
    public String dec = "-";
    /** The stages asked this tick and the ones held back, comma-separated ("" for none). */
    public String asked = "";
    public String vetoed = "";
    /**
     * The network's layers this tick: the normalized input, each hidden layer after its ReLU (null when it has none: no
     * gate model). The last layer, the probabilities, is {@link #p}.
     */
    public float[][] layers;
    /** The keys the client sent this tick, in {@link #KEYS} order: the HUD fills them in, from the client's own input. */
    public boolean[] keys = new boolean[KEYS.length];
    /** Forward, left, back, right, jump, sprint, sneak, attack (the arm swinging), use (an item in use). */
    public static final String[] KEYS = {"W", "A", "S", "D", "JMP", "SPR", "SNK", "ATK", "USE"};

    /** The fight's lag band, in whole ticks of round trip. */
    public int lag;
    /** Of the last {@code window} ticks under the model, how many it was asked in and how many it held a stage back in. */
    public int window, askedTicks, vetoTicks;

    /**
     * How lit a unit is: its value over the largest in its layer, 0 for none. A hidden unit after its ReLU is never
     * below 0; an input can be, and is shown by its size.
     */
    public static float lit(float[] layer, int i) {
        if (layer == null || i < 0 || i >= layer.length) return 0;
        float max = 0;
        for (float v : layer) max = Math.max(max, Math.abs(v));
        return max > 0 ? Math.abs(layer[i]) / max : 0;
    }

    public boolean vetoed(String stage) {
        return has(vetoed, stage);
    }

    public boolean asked(String stage) {
        return has(asked, stage);
    }

    private static boolean has(String list, String stage) {
        if (list == null || list.isEmpty() || stage == null) return false;
        for (String s : list.split(",")) if (s.equals(stage)) return true;
        return false;
    }

    /** How full a bar is for a probability: 0 at {@link #FLOOR} or below, 1 at 1, on a log scale. */
    public static float bar(float p) {
        if (!(p > FLOOR)) return 0;
        if (p >= 1) return 1;
        return (float) (Math.log(p / FLOOR) / Math.log(1 / FLOOR));
    }

    /** The indices of the {@code n} stages the model rates highest, highest first. */
    public List<Integer> top(int n) {
        List<Integer> out = new ArrayList<>();
        if (p == null) return out;
        Integer[] idx = new Integer[Math.min(p.length, stages.length)];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> Float.compare(p[b], p[a]));
        for (int i = 0; i < idx.length && i < n; i++) out.add(idx[i]);
        return out;
    }

    /** Of the recent ticks the model was asked in, the share in which it held a stage back, in percent (-1 for none yet). */
    public int vetoPct() {
        return askedTicks == 0 ? -1 : Math.round(100f * vetoTicks / askedTicks);
    }

    /** "held back 12% of 80 ticks" or "not asked yet". */
    public String rate() {
        int pct = vetoPct();
        return pct < 0 ? "not asked yet" : String.format(Locale.ROOT, "held back %d%% of %d", pct, askedTicks);
    }

    /** A probability as a short percentage: "43%", "2.1%", "0.3%", "<0.1%". */
    public static String pct(float p) {
        if (p >= 0.995f) return "100%";
        if (p >= 0.1f) return Math.round(p * 100) + "%";
        if (p >= 0.001f) return String.format(Locale.ROOT, "%.1f%%", p * 100);
        return "<0.1%";
    }

    /**
     * The ticks the model was asked in and the ticks it held a stage back in, over a fixed window of recent ticks under
     * the model. One per {@link PvpProcess}.
     */
    static final class Recent {
        private final byte[] ring;
        private int at, filled, asked, vetoed;

        Recent(int size) {
            ring = new byte[size];
        }

        /** One tick under the model: 0 not asked, 1 asked and let through, 2 asked and held one back. */
        void add(boolean wasAsked, boolean wasVetoed) {
            byte b = (byte) (!wasAsked ? 0 : wasVetoed ? 2 : 1);
            if (filled == ring.length) drop(ring[at]);
            else filled++;
            ring[at] = b;
            if (b > 0) asked++;
            if (b == 2) vetoed++;
            at = (at + 1) % ring.length;
        }

        private void drop(byte b) {
            if (b > 0) asked--;
            if (b == 2) vetoed--;
        }

        void clear() {
            Arrays.fill(ring, (byte) 0);
            at = filled = asked = vetoed = 0;
        }

        void into(ModelStatus st) {
            st.window = filled;
            st.askedTicks = asked;
            st.vetoTicks = vetoed;
        }
    }
}

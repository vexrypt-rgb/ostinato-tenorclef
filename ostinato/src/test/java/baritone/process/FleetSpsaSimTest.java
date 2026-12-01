package baritone.process;

import org.junit.Assume;
import org.junit.Test;

import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Ostinato: sizing the fleet learner's head-to-head confirm test (HEADLESS_PVP_PLAN 6.2.2) on made-up fights. A hill of
 * win chance against a neutral foe sits a few steps off the baselines on three whole-fight numbers (or nowhere: the
 * baselines are the top). Solo pairs fight that foe; head-to-head pairs fight each other, the plus arm winning with the
 * Bradley-Terry chance of the two arms' strengths. Reported: the true win chance (against the neutral foe) of what each
 * learner trusts after so many fights, how many runs ended below the baseline, and in the empty world how many runs kept
 * anything. A bench: {@code -Dostinato.bench=true}.
 */
public class FleetSpsaSimTest {

    private static final String CTX = "sword+apple/player@0";

    static final class World {
        final List<CombatPolicy.Tuned> k;
        final int[] relevant, off;
        final double base, gain, width;

        World(List<CombatPolicy.Tuned> k, String[] names, int[] off, double base, double gain, double width) {
            this.k = k;
            this.off = off;
            this.base = base;
            this.gain = gain;
            this.width = width;
            relevant = new int[names.length];
            for (int j = 0; j < names.length; j++) {
                for (int i = 0; i < k.size(); i++) if (k.get(i).name.equals(names[j])) relevant[j] = i;
            }
        }

        /** Win chance against the neutral foe: base at the baselines, base + gain at the top of the hill. */
        double p(int[] v) {
            double dist = 0, distBase = 0;
            for (int j = 0; j < relevant.length; j++) {
                CombatPolicy.Tuned t = k.get(relevant[j]);
                double x = (double) (v[relevant[j]] - t.base) / t.step - off[j];
                dist += x * x;
                distBase += (double) off[j] * off[j];
            }
            double hill = Math.exp(-dist / (2 * width * width)), hillBase = Math.exp(-distBase / (2 * width * width));
            if (hillBase > 1 - 1e-9) return base; // no hill off the baselines: every setting is the baseline's
            return Math.max(0.02, Math.min(0.98, base + gain * (hill - hillBase) / (1 - hillBase)));
        }
    }

    private static double logit(double p) {
        return Math.log(p / (1 - p));
    }

    private static double value(boolean win, double score) {
        return (win ? 1 : 0) + CombatSpsa.Rules.MARGIN * Math.max(-1, Math.min(1, score));
    }

    private static int[] trusted(FleetSpsa f, int n) {
        int[] v = new int[n];
        for (int i = 0; i < n; i++) v[i] = f.trusted(CTX, i);
        return v;
    }

    /** True win chance of the trusted setting at each checkpoint (in fights), and the keeps. */
    static double[] run(World w, boolean h2h, double deltaH2H, long seed, int[] cps) {
        FleetSpsa f = new FleetSpsa(w.k, null, seed, 8, deltaH2H, s -> {});
        Random r = new Random(seed * 31 + 7);
        double[] out = new double[cps.length + 2];
        int c = 0, fights = 0;
        int n = w.k.size();
        while (c < cps.length) {
            if (h2h) {
                f.pairUp("A", "B");
                FleetSpsa.Ticket a = f.lease("A", CTX), b = f.lease("B", CTX);
                double pa = w.p(a.values), pb = w.p(b.values);
                double q = 1 / (1 + Math.exp(-(logit(pa) - logit(pb))));
                boolean aWins = r.nextDouble() < q;
                double score = (aWins ? 0.6 : -0.6) + 0.4 * r.nextGaussian();
                f.report(a, value(aWins, score), "apple", false);
                f.report(b, value(!aWins, -score), "apple", false);
                fights++;
            } else {
                FleetSpsa.Ticket a = f.lease("S", CTX);
                boolean win = r.nextDouble() < w.p(a.values);
                f.report(a, value(win, (win ? 0.6 : -0.6) + 0.4 * r.nextGaussian()), "apple", false);
                fights++;
            }
            while (c < cps.length && fights >= cps[c]) out[c++] = w.p(trusted(f, n));
        }
        int kept = 0, tests = 0;
        for (String line : f.report()) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+) tests, (\\d+) kept").matcher(line);
            if (m.find()) {
                tests += Integer.parseInt(m.group(1));
                kept += Integer.parseInt(m.group(2));
            }
        }
        out[cps.length] = kept;
        out[cps.length + 1] = tests;
        return out;
    }

    @Test
    public void sizeTheHeadToHeadTest() {
        Assume.assumeTrue(Boolean.getBoolean("ostinato.bench"));
        int seeds = Integer.getInteger("ostinato.race.seeds", 40);
        int[] cps = {500, 1000, 2000, 4000};
        List<CombatPolicy.Tuned> k = FleetSpsa.knobsOf(new CombatPolicy());
        String[][] scenes = {
                {"whole3", "heal.eatNear,heal.eatFar,heal.eatSafe", "2,-2,2"},
                {"null", "heal.eatNear,heal.eatFar,heal.eatSafe", "0,0,0"},
        };
        Object[][] arms = {{"solo", false, 0.08}, {"h2h d=0.08", true, 0.08}, {"h2h d=0.16", true, 0.16}};
        for (String[] sc : scenes) {
            int[] off = java.util.Arrays.stream(sc[2].split(",")).mapToInt(Integer::parseInt).toArray();
            World w = new World(k, sc[1].split(","), off, 0.5, 0.1, 1.5);
            for (Object[] arm : arms) {
                double[] mean = new double[cps.length];
                int below = 0, anyKeep = 0, keeps = 0, tests = 0;
                for (long seed = 1; seed <= seeds; seed++) {
                    double[] o = run(w, (Boolean) arm[1], (Double) arm[2], seed, cps);
                    for (int c = 0; c < cps.length; c++) mean[c] += o[c] / seeds;
                    if (o[cps.length - 1] < 0.5 - 1e-9) below++;
                    if (o[cps.length] > 0) anyKeep++;
                    keeps += (int) o[cps.length];
                    tests += (int) o[cps.length + 1];
                }
                StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "FLEET-SPSA %s %-11s seeds=%d", sc[0], arm[0], seeds));
                for (int c = 0; c < cps.length; c++) sb.append(String.format(Locale.ROOT, " | %d fights %.3f", cps[c], mean[c]));
                sb.append(String.format(Locale.ROOT, " | below baseline %d/%d | runs with a keep %d/%d | keeps %d of %d tests (%.2f)", below, seeds,
                        anyKeep, seeds, keeps, tests, tests == 0 ? 0 : (double) keeps / tests));
                System.out.println(sb);
            }
        }
    }
}

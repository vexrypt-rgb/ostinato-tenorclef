/*
 * Ostinato: the autotune's spsa mode for a fleet of bots in one JVM. New file.
 */
package baritone.process;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;

/**
 * Ostinato: {@link CombatSpsa}'s method run by a whole fleet at once: one learner per context (kit, kind of foe, lag band),
 * shared by every bot, thread-safe (one lock per learner; the bots call it between fights, never inside a tick's
 * decisions). What differs from the one-client learner:
 * <ul>
 *     <li><b>Many pairs in flight.</b> A pair's two arms are fought by whichever bots ask, at the same time. The gradient
 *     comes from completed pairs only, in the order they complete; a pair still open when its learner moves on (a test
 *     starts or ends) is dropped. At most {@link #maxOpen} pairs are open per learner; a bot that asks past that fights
 *     the trusted values, not counted.</li>
 *     <li><b>Head-to-head pairs.</b> When two bots of the same learner are matched against each other
 *     ({@link #pairUp}), one fights the plus arm and the other the minus arm of one pair: a single fight completes it,
 *     and its difference {@code y(+) - y(-)} is about {@code 2y - 1}, twice the scale of a solo pair's. The confirm test of
 *     a head-to-head learner therefore uses {@link #deltaH2H} (sized in simulation, FleetSpsaSimTest), not
 *     {@link CombatSpsa.Rules#DELTA}.</li>
 *     <li><b>A guard against self-play.</b> A candidate that crosses the upper bound against the trusted setting is kept only
 *     if, over the fights the candidate's side fought against anyone in the test, it did not do worse than the trusted side
 *     by more than {@link #GUARD} (a setting that only beats a copy of itself shows here as no edge elsewhere). With one
 *     kit and head-to-head pairs every test fight is candidate against trusted, so the guard only bites when solo fights
 *     against other opponents are in the test; the frozen-baseline validation is the arena's job.</li>
 * </ul>
 * What is learned is written in {@link CombatSpsa}'s own format ({@code spsa 1}, one {@code sctx=} line per learner), by
 * atomic replace, so a client loads it unchanged; every verdict is appended to a history file with its numbers.
 */
public final class FleetSpsa {

    /** A keep needs the candidate's own fights not to be worse than the trusted side's by more than this (fight value). */
    static final double GUARD = 0.05;

    private final List<CombatPolicy.Tuned> knobs;
    private final Random rng;
    private final Consumer<String> log;
    private final Map<String, Learner> learners = new LinkedHashMap<>();
    private final Map<String, Partner> partners = new HashMap<>();
    final int maxOpen;
    final double deltaH2H;
    private final Path file, history;
    private volatile boolean on = true;
    private volatile boolean validating;

    /**
     * Validation instead of tuning: each pair of matched bots fights the trusted setting against the baselines (which
     * side is which at random), and nothing learned moves. What the tuning promoted is put to fresh fights here.
     */
    public void validate(boolean validating) {
        this.validating = validating;
    }

    public boolean validating() {
        return validating;
    }

    /** One fight's values and where its result goes. A null pair is not counted (trusted values, outside any pair). */
    public static final class Ticket {
        final String context;
        final Pair pair;
        final int arm; // +1 plus (or candidate), -1 minus (or trusted)
        final int[] values;

        Ticket(String context, Pair pair, int arm, int[] values) {
            this.context = context;
            this.pair = pair;
            this.arm = arm;
            this.values = values;
        }

        public String context() {
            return context;
        }

        public boolean counted() {
            return pair != null;
        }

        public int arm() {
            return arm;
        }
    }

    /** Two bots matched against each other: the first of them to ask makes the pair, the other takes its other arm. */
    private static final class Partner {
        final String other;
        Ticket waiting; // the arm kept for this bot, made when its partner asked first
        Partner(String other) {
            this.other = other;
        }
    }

    final class Pair {
        final long id;
        final boolean confirm, h2h;
        boolean validation; // trusted (plus) against the baselines (minus); counted apart, moves nothing
        final int[] plus, minus, sign;
        boolean plusOut, minusOut; // an arm handed to a bot
        Double yPlus, yMinus;
        String carriedPlus = "", carriedMinus = "";
        final long createdMs = System.currentTimeMillis();

        Pair(long id, boolean confirm, boolean h2h, int[] plus, int[] minus, int[] sign) {
            this.id = id;
            this.confirm = confirm;
            this.h2h = h2h;
            this.plus = plus;
            this.minus = minus;
            this.sign = sign;
        }
    }

    /** One context: its point, trusted setting, the test under way and the pairs in flight. */
    final class Learner {
        final String name;
        final double[] phi = new double[knobs.size()];
        final int[] trusted = new int[knobs.size()], candidate = new int[knobs.size()];
        final boolean[] use;
        boolean confirming;
        int k, sincePair, cn, kept, dropped, tests, discarded, draws;
        double cs, cs2;
        // guard: what each side of the test scored in all its test fights
        double candSum, trustSum;
        int candN, trustN;
        long nextPair = 1;
        // validation: trusted against the baselines, head-to-head, on fresh fights
        int vn, vWins, vLosses;
        double vs, vs2;
        boolean h2hSeen;
        boolean soloInTest; // a solo pair was fought in the test under way (only then can the guard see anything)
        final List<Pair> open = new ArrayList<>();
        String last = "tuning";

        Learner(String name) {
            this.name = name;
            String plain = weapons(CombatOutcome.plain(name));
            int slash = plain.lastIndexOf('/');
            List<String> kit = new ArrayList<>(Arrays.asList((slash < 0 ? plain : plain.substring(0, slash)).split("\\+")));
            if (slash >= 0) kit.add(plain.substring(slash));
            use = new boolean[knobs.size()];
            for (int i = 0; i < knobs.size(); i++) {
                CombatPolicy.Tuned t = knobs.get(i);
                trusted[i] = t.base;
                candidate[i] = t.base;
                use[i] = t.whole ? t.kit == null || kit.contains(t.kit) || CombatSpsa_CARRIED.contains(t.kit)
                        : (t.kit == null || kit.contains(t.kit)) && (t.not == null || !kit.contains(t.not));
            }
        }

        Pair newPair(boolean h2h) {
            int n = knobs.size();
            int[] plus = new int[n], minus = new int[n], sign = new int[n];
            if (confirming) {
                System.arraycopy(candidate, 0, plus, 0, n);
                System.arraycopy(trusted, 0, minus, 0, n);
            } else {
                double c = Math.max(1.0, CombatSpsa.Rules.C0 / Math.pow(k + 1, CombatSpsa.Rules.GAMMA));
                for (int i = 0; i < n; i++) {
                    if (!use[i]) {
                        plus[i] = minus[i] = trusted[i];
                        continue;
                    }
                    sign[i] = rng.nextBoolean() ? 1 : -1;
                    plus[i] = onGrid(i, phi[i] + c * sign[i]);
                    minus[i] = onGrid(i, phi[i] - c * sign[i]);
                }
            }
            Pair p = new Pair(nextPair++, confirming, h2h, plus, minus, sign);
            open.add(p);
            return p;
        }
    }

    private static final List<String> CombatSpsa_CARRIED = List.of("apple", "heal", "totem", "pearl");

    /**
     * @param dir where {@code autotune.txt} and {@code autotune-history.jsonl} go; null keeps nothing on disk
     * @param maxOpen the most pairs in flight per learner
     * @param deltaH2H the effect a head-to-head confirm test looks for, in head-to-head difference units
     */
    public FleetSpsa(Path dir, long seed, int maxOpen, double deltaH2H, Consumer<String> log) {
        this(knobsOf(new CombatPolicy()), dir, seed, maxOpen, deltaH2H, log);
    }

    FleetSpsa(List<CombatPolicy.Tuned> knobs, Path dir, long seed, int maxOpen, double deltaH2H, Consumer<String> log) {
        this.knobs = knobs;
        this.rng = new Random(seed);
        this.maxOpen = Math.max(1, maxOpen);
        this.deltaH2H = deltaH2H;
        this.log = log == null ? s -> {} : log;
        this.file = dir == null ? null : dir.resolve("autotune.txt");
        this.history = dir == null ? null : dir.resolve("autotune-history.jsonl");
    }

    static List<CombatPolicy.Tuned> knobsOf(CombatPolicy p) {
        List<CombatPolicy.Tuned> all = new ArrayList<>(p.tuned);
        all.addAll(p.whole);
        return all;
    }

    public int knobCount() {
        return knobs.size();
    }

    public void on(boolean on) {
        this.on = on;
    }

    public boolean on() {
        return on;
    }

    // ------------------------------------------------------------------ matching

    /** The next fights of these two bots are one head-to-head pair (if they ask under the same context). */
    public synchronized void pairUp(String a, String b) {
        partners.put(a, new Partner(b));
        partners.put(b, new Partner(a));
    }

    /** Forget a bot's pairing (its match ended without a fight, or it left). */
    public synchronized void unpair(String bot) {
        Partner p = partners.remove(bot);
        if (p != null) {
            Partner q = partners.get(p.other);
            if (q != null && bot.equals(q.other)) partners.remove(p.other);
        }
    }

    // ------------------------------------------------------------------ kit contexts

    /**
     * A context's name without its kit label: {@code sword#ranked_pot/player@2} is {@code sword/player@2}. A fleet bot
     * whose arena names its kit tunes under the labelled context (PvpProcess.kit), so that kits that carry the same
     * weapons (a sword kit, the pot kit and the nethpot kit) do not share one learner. A client has no label.
     */
    static String weapons(String context) {
        int hash = context.indexOf('#');
        if (hash < 0) return context;
        int slash = context.indexOf('/', hash);
        return context.substring(0, hash) + (slash < 0 ? "" : context.substring(slash));
    }

    /** A new labelled learner starts where its kit's weapons' learner is (loaded from an earlier run): its trusted values, point and step count. */
    private void seed(Learner l) {
        String from = weapons(l.name);
        if (from.equals(l.name)) return;
        Learner w = learners.get(from);
        if (w == null) return;
        synchronized (w) {
            System.arraycopy(w.trusted, 0, l.trusted, 0, l.trusted.length);
            System.arraycopy(w.phi, 0, l.phi, 0, l.phi.length);
            l.k = w.k;
        }
        for (int i = 0; i < knobs.size(); i++) if (!l.use[i]) l.trusted[i] = knobs.get(i).base;
        l.last = "seeded from " + from;
    }

    // ------------------------------------------------------------------ leasing

    /** The values for this bot's next fight under {@code context}. */
    public Ticket lease(String bot, String context) {
        Learner l;
        synchronized (this) {
            l = learners.get(context);
            if (l == null) {
                l = new Learner(context);
                seed(l);
                learners.put(context, l);
            }
            Partner me = bot == null ? null : partners.get(bot);
            if (me != null) {
                partners.remove(bot);
                if (me.waiting != null) {
                    Ticket t = me.waiting;
                    if (t.context.equals(context)) return t;
                    release(t); // the partner asked under another context: no pair
                } else {
                    Partner other = partners.get(me.other);
                    if (other != null && bot.equals(other.other)) {
                        synchronized (l) {
                            if (validating) {
                                Pair p = new Pair(l.nextPair++, false, true, l.trusted.clone(), baselines(), new int[knobs.size()]);
                                p.validation = true;
                                p.plusOut = p.minusOut = true;
                                l.open.add(p);
                                int arm = rng.nextBoolean() ? 1 : -1;
                                other.waiting = new Ticket(context, p, -arm, arm < 0 ? p.plus : p.minus);
                                return new Ticket(context, p, arm, arm > 0 ? p.plus : p.minus);
                            }
                            if (l.open.size() < maxOpen) {
                                Pair p = l.newPair(true);
                                l.h2hSeen = true;
                                int arm = rng.nextBoolean() ? 1 : -1;
                                p.plusOut = p.minusOut = true;
                                other.waiting = new Ticket(context, p, -arm, arm < 0 ? p.plus : p.minus);
                                return new Ticket(context, p, arm, arm > 0 ? p.plus : p.minus);
                            }
                        }
                    }
                }
            }
        }
        synchronized (l) {
            if (validating) return new Ticket(context, null, 1, l.trusted.clone()); // unmatched: the trusted setting, not counted
            // a solo arm: the other arm of an open solo pair if there is one, else a new pair's plus arm
            for (Pair p : l.open) {
                if (p.h2h || p.confirm != l.confirming) continue;
                if (!p.plusOut) {
                    p.plusOut = true;
                    return new Ticket(context, p, 1, p.plus);
                }
                if (!p.minusOut) {
                    p.minusOut = true;
                    return new Ticket(context, p, -1, p.minus);
                }
            }
            if (l.open.size() >= maxOpen) return new Ticket(context, null, -1, l.trusted.clone());
            Pair p = l.newPair(false);
            int arm = rng.nextBoolean() ? 1 : -1;
            if (arm > 0) p.plusOut = true;
            else p.minusOut = true;
            return new Ticket(context, p, arm, arm > 0 ? p.plus : p.minus);
        }
    }

    /** A ticket that will not be fought (its bot left, or its context changed before the fight): its arm goes back. */
    public void release(Ticket t) {
        if (t == null || t.pair == null) return;
        Learner l = learner(t.context);
        if (l == null) return;
        synchronized (l) {
            if (t.pair.h2h) {
                l.open.remove(t.pair); // the other arm cannot be matched again
                return;
            }
            if (t.arm > 0 && t.pair.yPlus == null) t.pair.plusOut = false;
            if (t.arm < 0 && t.pair.yMinus == null) t.pair.minusOut = false;
        }
    }

    // ------------------------------------------------------------------ results

    /** A judged fight's value under its ticket ({@link CombatSpsa#value(CombatOutcome.Fight)}). */
    public void report(Ticket t, double y, String carried, boolean draw) {
        if (t == null || t.pair == null) return;
        Learner l = learner(t.context);
        if (l == null) return;
        String verdictLine = null;
        synchronized (l) {
            Pair p = t.pair;
            if (!l.open.contains(p)) return; // dropped when the learner moved on
            if (draw) l.draws++;
            if (t.arm > 0) {
                p.yPlus = y;
                p.carriedPlus = carried == null ? "" : carried;
            } else {
                p.yMinus = y;
                p.carriedMinus = carried == null ? "" : carried;
            }
            if (p.confirm) {
                if (!p.h2h) l.soloInTest = true;
                if (t.arm > 0) {
                    l.candSum += y;
                    l.candN++;
                } else {
                    l.trustSum += y;
                    l.trustN++;
                }
            }
            if (p.yPlus == null || p.yMinus == null) return;
            l.open.remove(p);
            double d = p.yPlus - p.yMinus;
            if (p.validation) {
                l.vn++;
                l.vs += d;
                l.vs2 += d * d;
                if (p.yPlus > p.yMinus) l.vWins++;
                else if (p.yPlus < p.yMinus) l.vLosses++;
                return;
            }
            if (p.confirm != l.confirming) {
                l.discarded++;
                return;
            }
            if (!l.confirming) step(l, p, d);
            else verdictLine = confirm(l, p, d);
        }
        if (verdictLine != null) {
            log.accept(verdictLine);
            save();
        }
    }

    private void step(Learner l, Pair p, double d) {
        double a = CombatSpsa.Rules.A_FIRST * Math.pow(CombatSpsa.Rules.A_STAB + 1, CombatSpsa.Rules.ALPHA)
                / Math.pow(CombatSpsa.Rules.A_STAB + l.k + 1, CombatSpsa.Rules.ALPHA);
        if (p.h2h) d /= 2; // a head-to-head difference is about 2y - 1: put it on the solo pair's scale
        for (int i = 0; i < knobs.size(); i++) {
            if (!l.use[i]) continue;
            CombatPolicy.Tuned t = knobs.get(i);
            if (t.whole && t.kit != null && CombatSpsa_CARRIED.contains(t.kit)
                    && !(p.carriedPlus.contains(t.kit) && p.carriedMinus.contains(t.kit))) continue;
            int spread = (p.plus[i] - p.minus[i]) / t.step;
            if (spread == 0) continue;
            l.phi[i] = clamp(i, l.phi[i] + a * d / spread);
        }
        l.k++;
        if (++l.sincePair >= CombatSpsa.Rules.BATCH) {
            l.sincePair = 0;
            boolean differs = false;
            for (int i = 0; i < knobs.size(); i++) {
                l.candidate[i] = l.use[i] ? knobs.get(i).base + (int) Math.round(l.phi[i]) * knobs.get(i).step : l.trusted[i];
                differs |= l.candidate[i] != l.trusted[i];
            }
            if (differs) {
                l.confirming = true;
                l.cn = 0;
                l.cs = l.cs2 = 0;
                l.candSum = l.trustSum = 0;
                l.candN = l.trustN = 0;
                l.soloInTest = false;
                l.tests++;
                l.open.removeIf(q -> !q.confirm);
                l.last = "testing " + describe(l.candidate, l.trusted);
            }
        }
    }

    /** The GSPRT of {@link CombatSpsa#llr} with this learner's effect size. */
    double llr(Learner l) {
        if (l.cn < 2) return 0;
        double delta = l.h2hSeen ? deltaH2H : CombatSpsa.Rules.DELTA;
        double mean = l.cs / l.cn, var = Math.max(1e-6, (l.cs2 - l.cn * mean * mean) / (l.cn - 1));
        return delta / var * (l.cs - l.cn * delta / 2);
    }

    private String confirm(Learner l, Pair p, double d) {
        l.cn++;
        l.cs += d;
        l.cs2 += d * d;
        if (l.cn < CombatSpsa.Rules.MIN_CONFIRM) return null;
        double llr = llr(l);
        String verdict = llr >= CombatSpsa.upper() ? "keep" : llr <= CombatSpsa.lower() ? "drop"
                : l.cn >= CombatSpsa.Rules.MAX_CONFIRM ? "drop" : null;
        if (verdict == null) return null;
        double candMean = l.candN == 0 ? 0 : l.candSum / l.candN, trustMean = l.trustN == 0 ? 0 : l.trustSum / l.trustN;
        boolean guarded = false;
        if (verdict.equals("keep") && l.candN > 0 && l.trustN > 0 && l.soloInTest && candMean < trustMean - GUARD) {
            verdict = "drop";
            guarded = true;
        }
        String what = describe(l.candidate, l.trusted);
        int[] before = l.trusted.clone();
        if (verdict.equals("keep")) {
            System.arraycopy(l.candidate, 0, l.trusted, 0, l.trusted.length);
            l.kept++;
        } else {
            l.dropped++;
        }
        l.last = String.format(Locale.ROOT, "%s %s: %d pairs, %+.3f a pair, llr %.2f%s", verdict, what, l.cn, l.cs / l.cn, llr,
                guarded ? " (guard)" : "");
        writeHistory(l, verdict, guarded, llr, what, before, candMean, trustMean);
        l.confirming = false;
        l.open.removeIf(q -> q.confirm);
        return String.format(Locale.ROOT, "fleet-spsa ctx=%s verdict=%s pairs=%d mean=%.4f llr=%.3f k=%d set=%s%s", l.name, verdict, l.cn,
                l.cs / l.cn, llr, l.k, what.replace(' ', '_'), guarded ? " guard" : "");
    }

    // ------------------------------------------------------------------ reading

    private synchronized Learner learner(String context) {
        return learners.get(context);
    }

    /** The trusted value of one number in a context (the baseline before anything was kept). */
    public int trusted(String context, int knob) {
        Learner l = learner(context);
        if (l == null) return knobs.get(knob).base;
        synchronized (l) {
            return l.trusted[knob];
        }
    }

    /** One line per learner, as {@link CombatSpsa#report} words it, plus the fleet's counts. */
    public List<String> report() {
        List<Learner> ls;
        synchronized (this) {
            ls = new ArrayList<>(learners.values());
        }
        List<String> lines = new ArrayList<>();
        for (Learner l : ls) {
            synchronized (l) {
                lines.add(String.format(Locale.ROOT,
                        "%s: fleet spsa %s, %d pairs, %d tests, %d kept, %d dropped, %d open, %d discarded, %d draws; trusted %s; last: %s",
                        l.name, l.confirming ? String.format(Locale.ROOT, "testing (%d pairs, llr %.2f)", l.cn, llr(l)) : "tuning",
                        l.k, l.tests, l.kept, l.dropped, l.open.size(), l.discarded, l.draws, describe(l.trusted, baselines()), l.last)
                        + validationText(l));
            }
        }
        return lines;
    }

    /**
     * Trusted against the baselines so far: fights, trusted's wins and losses, its win rate with a 95% Wilson interval,
     * the mean head-to-head difference, and the GSPRT of {@link #llr} on those fights (deltaH2H).
     */
    private String validationText(Learner l) {
        if (l.vn == 0) return "";
        int decided = l.vWins + l.vLosses;
        double rate = decided == 0 ? 0.5 : (double) l.vWins / decided;
        double z = 1.96, n = Math.max(1, decided);
        double centre = (rate + z * z / (2 * n)) / (1 + z * z / n);
        double half = z * Math.sqrt(rate * (1 - rate) / n + z * z / (4 * n * n)) / (1 + z * z / n);
        double llr = 0;
        if (l.vn >= 2) {
            double mean = l.vs / l.vn, var = Math.max(1e-6, (l.vs2 - l.vn * mean * mean) / (l.vn - 1));
            llr = deltaH2H / var * (l.vs - l.vn * deltaH2H / 2);
        }
        return String.format(Locale.ROOT, "; validation: %d fights, trusted %d-%d against the baselines (%.3f, 95%% %.3f..%.3f), mean %+.3f, llr %.2f (bounds %.2f/%.2f)",
                l.vn, l.vWins, l.vLosses, rate, centre - half, centre + half, l.vs / l.vn, llr, CombatSpsa.lower(), CombatSpsa.upper());
    }

    /** Reads trusted settings (and points) from {@link #lines} / CombatSpsa's format; contexts whose baselines differ are left out. */
    public int load(Iterable<String> lines) {
        CombatSpsa reader = new CombatSpsa(knobs, s -> {}, new Random(0));
        int n = reader.load(lines);
        List<String> names = new ArrayList<>();
        for (String line : reader.save()) if (line.startsWith("sctx=")) names.add(line.substring(5, line.indexOf(' ')));
        for (String name : names) {
            CombatSpsa.Ctx c = reader.peek(name);
            Learner l;
            synchronized (this) {
                l = learners.computeIfAbsent(name, Learner::new);
            }
            synchronized (l) {
                System.arraycopy(c.trusted, 0, l.trusted, 0, l.trusted.length);
                System.arraycopy(c.phi, 0, l.phi, 0, l.phi.length);
                l.k = c.k;
                l.kept = c.kept;
                l.dropped = c.dropped;
                l.tests = c.tests;
            }
        }
        return n;
    }

    /** Pairs in flight that are older than {@code ageMs} are dropped (a bot that left mid-pair). Returns how many. */
    public int expire(long ageMs) {
        long now = System.currentTimeMillis();
        int n = 0;
        List<Learner> ls;
        synchronized (this) {
            ls = new ArrayList<>(learners.values());
        }
        for (Learner l : ls) {
            synchronized (l) {
                Iterator<Pair> it = l.open.iterator();
                while (it.hasNext()) {
                    if (now - it.next().createdMs > ageMs) {
                        it.remove();
                        l.discarded++;
                        n++;
                    }
                }
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ persistence

    /** {@link CombatSpsa#save}'s lines for every learner (no test under way is carried: a fleet test restarts). */
    public List<String> lines() {
        List<Learner> ls;
        synchronized (this) {
            ls = new ArrayList<>(learners.values());
        }
        List<String> out = new ArrayList<>();
        out.add(CombatSpsa.VERSION);
        for (Learner l : ls) {
            synchronized (l) {
                StringBuilder sb = new StringBuilder("sctx=").append(l.name).append(" k=").append(l.k).append(" since=").append(l.sincePair)
                        .append(" kept=").append(l.kept).append(" dropped=").append(l.dropped).append(" tests=").append(l.tests);
                for (int i = 0; i < knobs.size(); i++) {
                    CombatPolicy.Tuned t = knobs.get(i);
                    sb.append(" sk=").append(t.name).append(':').append(t.base).append(':').append(l.trusted[i]).append(':')
                            .append(String.format(Locale.ROOT, "%.4f", l.phi[i])).append(':').append(l.trusted[i]);
                }
                out.add(sb.toString());
            }
        }
        return out;
    }

    /** Writes {@link #lines} by atomic replace. */
    public synchronized void save() {
        if (file == null) return;
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, lines(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.accept("fleet-spsa save failed: " + e);
        }
    }

    private void writeHistory(Learner l, String verdict, boolean guarded, double llr, String what, int[] before,
                              double candMean, double trustMean) {
        if (history == null) return;
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"time\":").append(System.currentTimeMillis());
        sb.append(",\"context\":\"").append(l.name.replace("\"", "'")).append('"');
        sb.append(",\"verdict\":\"").append(verdict).append('"');
        sb.append(",\"guard\":").append(guarded);
        sb.append(",\"pairs\":").append(l.cn);
        sb.append(String.format(Locale.ROOT, ",\"mean\":%.5f,\"llr\":%.4f,\"upper\":%.4f,\"lower\":%.4f", l.cs / l.cn, llr, CombatSpsa.upper(), CombatSpsa.lower()));
        sb.append(String.format(Locale.ROOT, ",\"delta\":%.4f,\"h2h\":%b", l.h2hSeen ? deltaH2H : CombatSpsa.Rules.DELTA, l.h2hSeen));
        sb.append(String.format(Locale.ROOT, ",\"candidateMean\":%.4f,\"trustedMean\":%.4f", candMean, trustMean));
        sb.append(",\"k\":").append(l.k);
        sb.append(",\"set\":\"").append(what).append('"');
        sb.append(",\"baseline\":{");
        for (int i = 0; i < knobs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(knobs.get(i).name).append("\":[").append(knobs.get(i).base).append(',').append(before[i]).append(',')
                    .append(l.candidate[i]).append(']');
        }
        sb.append("}}");
        try {
            Files.createDirectories(history.getParent());
            try (Writer w = Files.newBufferedWriter(history, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                w.write(sb.toString());
                w.write('\n');
            }
        } catch (IOException e) {
            log.accept("fleet-spsa history failed: " + e);
        }
    }

    // ------------------------------------------------------------------ one bot's view

    /** One bot's side of the fleet learner: holds the ticket of its next (or current) fight. */
    final class Client implements SpsaLearner {
        private final String bot;
        private boolean clientOn;
        private Ticket ticket;

        Client(String bot) {
            this.bot = bot;
        }

        @Override
        public boolean on() {
            return clientOn;
        }

        @Override
        public void on(boolean on) {
            if (clientOn == on) return;
            clientOn = on;
            release(ticket); // a fight cut by switching is not counted
            ticket = null;
        }

        @Override
        public void clear() {
            // what the fleet learned is the fleet's: one bot does not forget it
        }

        @Override
        public synchronized int value(String context, int knob) {
            if (!clientOn || !FleetSpsa.this.on) return knobs.get(knob).base;
            if (ticket == null || !ticket.context.equals(context) || pendingPartner(bot) && ticket.pair != null && !ticket.pair.h2h) {
                release(ticket);
                ticket = lease(bot, context);
            }
            return ticket.values[knob];
        }

        @Override
        public synchronized void fight(CombatOutcome.Fight f) {
            if (!clientOn || f == null || f.context == null || ticket == null) return;
            if (f.unsynced || f.mixed) return; // judged for nothing: the same arm is fought again
            if (!ticket.context.equals(f.context)) {
                release(ticket);
                ticket = null;
                return;
            }
            FleetSpsa.this.report(ticket, CombatSpsa.value(f), f.carried, !"win".equals(f.end) && !f.death());
            ticket = null;
        }

        @Override
        public boolean dirty() {
            return false;
        }

        @Override
        public boolean urgent() {
            return false;
        }

        @Override
        public void saved() {
        }

        @Override
        public List<String> report() {
            return FleetSpsa.this.report();
        }

        @Override
        public List<String> save() {
            return List.of(); // the fleet writes its own file
        }

        @Override
        public int load(Iterable<String> lines) {
            return 0;
        }

        @Override
        public boolean fleet() {
            return true;
        }
    }

    private final Map<String, Client> clients = new HashMap<>();

    /** The learner a bot's PvpProcess uses while this fleet learner is in force (one per bot name). */
    synchronized SpsaLearner client(String bot) {
        return clients.computeIfAbsent(bot, Client::new);
    }

    private synchronized boolean pendingPartner(String bot) {
        return partners.containsKey(bot);
    }

    // ------------------------------------------------------------------ grid

    private int onGrid(int i, double phiValue) {
        CombatPolicy.Tuned t = knobs.get(i);
        double x = clamp(i, phiValue);
        double fl = Math.floor(x);
        int steps = (int) (rng.nextDouble() < x - fl ? fl + 1 : fl);
        return t.base + steps * t.step;
    }

    private double clamp(int i, double phiValue) {
        CombatPolicy.Tuned t = knobs.get(i);
        double lo = -Math.floor((double) (t.base - t.min) / t.step), hi = Math.floor((double) (t.max - t.base) / t.step);
        return Math.max(lo, Math.min(hi, phiValue));
    }

    private int[] baselines() {
        int[] b = new int[knobs.size()];
        for (int i = 0; i < b.length; i++) b[i] = knobs.get(i).base;
        return b;
    }

    private String describe(int[] v, int[] against) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (v[i] == against[i]) continue;
            CombatPolicy.Tuned t = knobs.get(i);
            sb.append(sb.length() > 0 ? "," : "").append(t.name).append(':').append(t.show(against[i])).append('>').append(t.show(v[i]));
        }
        return sb.length() == 0 ? "nothing" : sb.toString();
    }
}

package baritone.process;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Ostinato: the fleet's shared spsa learner: pairing, leasing, persistence, threads, and one bot's view of it. */
public class FleetSpsaTest {

    private static final String CTX = "sword+apple/player@0";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static FleetSpsa fleet(Path dir, int maxOpen) {
        return new FleetSpsa(FleetSpsa.knobsOf(new CombatPolicy()), dir, 42, maxOpen, 0.16, s -> {});
    }

    private static CombatOutcome.Fight fight(String ctx, boolean win) {
        CombatOutcome.Fight f = new CombatOutcome.Fight();
        f.context = ctx;
        f.stance = CombatPolicy.BASE;
        f.carried = "apple";
        f.end = win ? "win" : "death";
        f.wall = f.active = 400;
        return f;
    }

    private static int pairs(FleetSpsa f) {
        String line = f.report().get(0);
        return Integer.parseInt(line.replaceAll(".*?, (\\d+) pairs,.*", "$1"));
    }

    @Test
    public void twoMatchedBotsFightTheTwoArmsOfOnePair() {
        FleetSpsa f = fleet(null, 8);
        f.pairUp("A", "B");
        FleetSpsa.Ticket a = f.lease("A", CTX), b = f.lease("B", CTX);
        assertTrue(a.counted() && b.counted());
        assertEquals("one pair", a.pair, b.pair);
        assertEquals("opposite arms", -a.arm(), b.arm());
        assertTrue(a.pair.h2h);
        f.report(a, 1.0, "apple", false);
        assertEquals("half a pair moves nothing", 0, pairs(f));
        f.report(b, 0.0, "apple", false);
        assertEquals("one fight completed the pair", 1, pairs(f));
    }

    @Test
    public void soloBotsSharePairsAndTheCapHoldsTheRest() {
        FleetSpsa f = fleet(null, 2);
        FleetSpsa.Ticket t1 = f.lease("A", CTX), t2 = f.lease("B", CTX);
        assertEquals("the second bot takes the first pair's other arm", t1.pair, t2.pair);
        assertEquals(-t1.arm(), t2.arm());
        FleetSpsa.Ticket t3 = f.lease("C", CTX), t4 = f.lease("D", CTX), t5 = f.lease("E", CTX);
        assertEquals(t3.pair, t4.pair);
        assertFalse("past two open pairs a fight is not counted", t5.counted());
        f.release(t4);
        FleetSpsa.Ticket t6 = f.lease("F", CTX);
        assertEquals("a released arm is handed out again", t3.pair, t6.pair);
        assertEquals(t4.arm(), t6.arm());
    }

    @Test
    public void aPartnerUnderAnotherContextGetsNoPair() {
        FleetSpsa f = fleet(null, 8);
        f.pairUp("A", "B");
        FleetSpsa.Ticket a = f.lease("A", CTX);
        FleetSpsa.Ticket b = f.lease("B", "axe/player@0");
        assertTrue(a.pair.h2h);
        assertFalse("B's ticket is a solo arm of its own context", b.pair.h2h);
    }

    /** What the fleet writes is CombatSpsa's own format: a client loads it and trusts the same values. */
    @Test
    public void theSavedFileLoadsIntoAClient() throws Exception {
        Path dir = tmp.getRoot().toPath();
        FleetSpsa f = fleet(dir, 8);
        Random r = new Random(3);
        for (int i = 0; i < 400; i++) {
            f.pairUp("A", "B");
            FleetSpsa.Ticket a = f.lease("A", CTX), b = f.lease("B", CTX);
            boolean aw = r.nextBoolean();
            f.report(a, aw ? 1 : 0, "apple", false);
            f.report(b, aw ? 0 : 1, "apple", false);
        }
        f.save();
        List<String> lines = Files.readAllLines(dir.resolve("autotune.txt"));
        assertEquals(CombatSpsa.VERSION, lines.get(0));
        List<CombatPolicy.Tuned> k = FleetSpsa.knobsOf(new CombatPolicy());
        CombatSpsa client = new CombatSpsa(k, s -> {}, new Random(1));
        assertEquals(1, client.load(lines));
        for (int i = 0; i < k.size(); i++) assertEquals(k.get(i).name, f.trusted(CTX, i), client.trusted(CTX, i));
    }

    @Test
    public void manyBotsOnManyThreadsCountEveryCompletedPair() throws Exception {
        FleetSpsa f = fleet(null, 64);
        int threads = 8, fights = 200;
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> err = new AtomicReference<>();
        List<Thread> ts = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            String a = "A" + t, b = "B" + t;
            Thread th = new Thread(() -> {
                try {
                    go.await();
                    Random r = new Random(a.hashCode());
                    for (int i = 0; i < fights; i++) {
                        f.pairUp(a, b);
                        FleetSpsa.Ticket x = f.lease(a, CTX), y = f.lease(b, CTX);
                        boolean w = r.nextBoolean();
                        f.report(x, w ? 1 : 0, "apple", false);
                        f.report(y, w ? 0 : 1, "apple", false);
                    }
                } catch (Throwable e) {
                    err.set(e);
                }
            });
            ts.add(th);
            th.start();
        }
        go.countDown();
        for (Thread th : ts) th.join();
        assertNull(String.valueOf(err.get()), err.get());
        String line = f.report().get(0);
        int k = pairs(f);
        int discarded = Integer.parseInt(line.replaceAll(".*, (\\d+) discarded,.*", "$1"));
        int open = Integer.parseInt(line.replaceAll(".*, (\\d+) open,.*", "$1"));
        // a pair in tuning that a test start dropped is neither counted nor open; every other pair is one or the other
        assertTrue("k=" + k + " " + line, k > threads * fights / 2);
        assertEquals(0, open);
        assertTrue(discarded >= 0);
    }

    /** One bot's view: the same values for the whole of a fight, the result reported once, an unjudged fight fought again. */
    @Test
    public void aBotsClientHoldsItsTicketForTheFight() {
        FleetSpsa f = fleet(null, 8);
        SpsaLearner c = f.client("A");
        assertFalse(c.on());
        int base0 = FleetSpsa.knobsOf(new CombatPolicy()).get(0).base;
        assertEquals("off is the baselines", base0, c.value(CTX, 0));
        c.on(true);
        assertTrue(c.fleet());
        int[] v = new int[f.knobCount()];
        for (int i = 0; i < v.length; i++) v[i] = c.value(CTX, i);
        for (int i = 0; i < v.length; i++) assertEquals("stable", v[i], c.value(CTX, i));
        CombatOutcome.Fight cut = fight(CTX, true);
        cut.unsynced = true;
        c.fight(cut);
        for (int i = 0; i < v.length; i++) assertEquals("an unjudged fight is fought again under the same arm", v[i], c.value(CTX, i));
        SpsaLearner d = f.client("B");
        d.on(true);
        d.value(CTX, 0); // B takes the other arm of A's pair
        c.fight(fight(CTX, true));
        d.fight(fight(CTX, false));
        assertEquals(1, pairs(f));
    }

    /** Validation: matched bots fight trusted against the baselines; nothing learned moves; the record is kept apart. */
    @Test
    public void validationPutsTrustedAgainstTheBaselines() throws Exception {
        Path dir = tmp.getRoot().toPath();
        FleetSpsa tuned = fleet(dir, 8);
        Random r = new Random(9);
        // a learner whose trusted setting differs from the baselines: tune until something is kept
        for (int i = 0; i < 20_000 && tuned.report().stream().noneMatch(x -> x.contains(" 1 kept")); i++) {
            tuned.pairUp("A", "B");
            FleetSpsa.Ticket a = tuned.lease("A", CTX), b = tuned.lease("B", CTX);
            boolean aw = r.nextDouble() < (a.arm() > 0 ? 0.7 : 0.3); // the plus arm wins more: something will be kept
            tuned.report(a, aw ? 1 : 0, "apple", false);
            tuned.report(b, aw ? 0 : 1, "apple", false);
        }
        tuned.save();
        FleetSpsa v = fleet(null, 8);
        assertEquals(1, v.load(Files.readAllLines(dir.resolve("autotune.txt"))));
        List<CombatPolicy.Tuned> k = FleetSpsa.knobsOf(new CombatPolicy());
        int differs = -1;
        for (int i = 0; i < k.size(); i++) if (v.trusted(CTX, i) != k.get(i).base) differs = i;
        assertTrue("a trusted value off its baseline was loaded", differs >= 0);
        v.validate(true);
        v.pairUp("A", "B");
        FleetSpsa.Ticket a = v.lease("A", CTX), b = v.lease("B", CTX);
        FleetSpsa.Ticket trustedSide = a.arm() > 0 ? a : b, baseSide = a.arm() > 0 ? b : a;
        assertEquals(v.trusted(CTX, differs), trustedSide.values[differs]);
        assertEquals(k.get(differs).base, baseSide.values[differs]);
        v.report(trustedSide, 1, "apple", false);
        v.report(baseSide, 0, "apple", false);
        String line = v.report().get(0);
        assertTrue(line, line.contains("validation: 1 fights, trusted 1-0"));
        assertTrue("nothing tuned moved: " + line, line.contains(", 0 pairs,") || line.contains(" pairs, 0 tests") || !line.contains("testing"));
        int[] before = new int[k.size()];
        for (int i = 0; i < k.size(); i++) before[i] = v.trusted(CTX, i);
        for (int i = 0; i < 400; i++) {
            v.pairUp("A", "B");
            FleetSpsa.Ticket x = v.lease("A", CTX), y = v.lease("B", CTX);
            v.report(x, 1, "apple", false);
            v.report(y, 0, "apple", false);
        }
        for (int i = 0; i < k.size(); i++) assertEquals("validation moves nothing", before[i], v.trusted(CTX, i));
    }

    @Test
    public void twoFleetsShareNothing() {
        FleetSpsa f = fleet(null, 8), g = fleet(null, 8);
        f.pairUp("A", "B");
        FleetSpsa.Ticket a = f.lease("A", CTX), b = f.lease("B", CTX);
        f.report(a, 1, "apple", false);
        f.report(b, 0, "apple", false);
        assertEquals(1, pairs(f));
        assertTrue(g.report().isEmpty());
        assertArrayEquals(new int[]{f.trusted(CTX, 0)}, new int[]{g.trusted(CTX, 0)});
    }

    // ------------------------------------------------------------------ kit contexts (academy "kitContexts")

    @Test
    public void aKitLabelIsLeftOutOfTheWeapons() {
        assertEquals("sword/player@2", FleetSpsa.weapons("sword#ranked_pot/player@2"));
        assertEquals("sword+axe+shield/player", FleetSpsa.weapons("sword+axe+shield#ranked_smp/player"));
        assertEquals("sword/player", FleetSpsa.weapons("sword/player"));
    }

    /** The smp kit's shield numbers are tuned under its labelled context, as they are under its weapons' context. */
    @Test
    public void aLabelledContextTunesTheNumbersItsWeaponsUse() {
        List<CombatPolicy.Tuned> k = FleetSpsa.knobsOf(new CombatPolicy());
        int shield = -1;
        for (int i = 0; i < k.size(); i++) if (k.get(i).name.equals("shield.raiseCharge")) shield = i;
        FleetSpsa f = fleet(null, 8);
        boolean moved = false;
        for (int i = 0; i < 20 && !moved; i++) {
            f.pairUp("A", "B");
            FleetSpsa.Ticket a = f.lease("A", "sword+axe+shield#ranked_smp/player"), b = f.lease("B", "sword+axe+shield#ranked_smp/player");
            moved = a.values[shield] != b.values[shield];
            f.report(a, 1, "apple", false);
            f.report(b, 0, "apple", false);
        }
        assertTrue("the shield's number is perturbed in the smp kit's own context", moved);
    }

    /** A kit's first learner starts from what its weapons' learner had learned (an earlier run's file), not from the baselines. */
    @Test
    public void aLabelledContextStartsFromItsWeaponsLearner() {
        List<CombatPolicy.Tuned> k = FleetSpsa.knobsOf(new CombatPolicy());
        int duel = -1;
        for (int i = 0; i < k.size(); i++) if (k.get(i).name.equals("melee.duelCharge")) duel = i;
        FleetSpsa earlier = fleet(null, 8);
        earlier.release(earlier.lease(null, "sword/player"));
        List<String> lines = new ArrayList<>();
        for (String line : earlier.lines()) lines.add(line.replace("sk=melee.duelCharge:90:90:", "sk=melee.duelCharge:90:100:"));
        FleetSpsa f = fleet(null, 8);
        assertEquals(1, f.load(lines));
        assertEquals(100, f.trusted("sword/player", duel));
        f.release(f.lease("A", "sword#ranked_pot/player"));
        assertEquals("seeded from the weapons' learner", 100, f.trusted("sword#ranked_pot/player", duel));
        f.release(f.lease("A", "axe#axe.diamond_iron/player"));
        assertEquals("no weapons' learner: the baseline", k.get(duel).base, f.trusted("axe#axe.diamond_iron/player", duel));
    }

    /** A kit's name goes into a context without the characters a context reads: '@' (lag band) and '/' (foe kind). */
    @Test
    public void aKitNameIsMadeSafeForAContext() {
        assertEquals("sword.diamond_iron", PvpProcess.kitLabel("sword.diamond@iron"));
        assertEquals("ranked_pot", PvpProcess.kitLabel("ranked:pot"));
        String ctx = CombatOutcome.context("sword#" + PvpProcess.kitLabel("sword.diamond@iron"), true, 2);
        assertEquals("sword#sword.diamond_iron/player@2", ctx);
        assertEquals("sword#sword.diamond_iron/player", CombatOutcome.plain(ctx));
    }
}

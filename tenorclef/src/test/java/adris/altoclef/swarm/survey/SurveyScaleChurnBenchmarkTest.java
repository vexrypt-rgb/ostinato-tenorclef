package adris.altoclef.swarm.survey;

import adris.altoclef.swarm.AgentLifecycle;
import adris.altoclef.swarm.Capability;
import adris.altoclef.swarm.SwarmCoordinator;
import adris.altoclef.swarm.SwarmMessage;
import adris.altoclef.swarm.SwarmWorker;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Fixture B (4+ scouts with mid-run disconnect/rejoin churn): head-to-head benchmark comparing
 * Phase 9.1 Central Scheduler ({@code distributedBidding=false}) against Bounded Distributed Bidding
 * ({@code distributedBidding=true}) across 4 layouts (4 scouts) plus 1 stress layout (6 scouts),
 * reporting unique coverage, duplicate travel, assignment latency, failover recovery time,
 * time to 95% coverage, and message overhead.
 */
class SurveyScaleChurnBenchmarkTest {
    static final int VIEW = 6;

    static SwarmCoordinator.Config cfg(boolean distributedBidding) {
        SwarmCoordinator.Config c = new SwarmCoordinator.Config();
        c.heartbeatTimeoutMs = 15_000;
        c.offerTimeoutMs = 10_000;
        c.distributedBidding = distributedBidding;
        c.bidWindowMs = 2_000;
        c.bidCandidateLimit = 8;
        return c;
    }

    static List<SurveySim.Scenario> layouts() {
        List<SurveySim.Scenario> out = new ArrayList<>();
        // 1. Open flat 36x36, 4 scouts starting near four corners
        out.add(SurveySim.scenario("open-flat 36x36 (4s)", 0, 0, 36, 36, VIEW, 10,
                (x, z) -> 10,
                SurveySim.at(1, 1), SurveySim.at(34, 1), SurveySim.at(1, 34), SurveySim.at(34, 34)));
        // 2. River with single narrow ford 36x28, 4 scouts (2 west bank, 2 east bank)
        out.add(SurveySim.scenario("river-ford 36x28 (4s)", 0, 0, 36, 28, VIEW, 10,
                (x, z) -> (x == 17 || x == 18) ? ((z >= 13 && z <= 14) ? 15 : -1) : 10,
                SurveySim.at(2, 4), SurveySim.at(2, 23), SurveySim.at(33, 4), SurveySim.at(33, 23)));
        // 3. Lake & hills 32x32, 4 scouts starting clustered near base camp (southwest)
        out.add(SurveySim.scenario("lake-hills-base 32x32 (4s)", 0, 0, 32, 32, VIEW, 10,
                (x, z) -> Math.hypot(x - 15.5, z - 15.5) <= 4.2 ? -1 : (z >= 20 && z <= 25 ? 25 : 10),
                SurveySim.at(1, 1), SurveySim.at(2, 1), SurveySim.at(1, 2), SurveySim.at(2, 2)));
        // 4. Split canyon walls with narrow passes 40x24, 4 scouts
        out.add(SurveySim.scenario("canyon-passes 40x24 (4s)", 0, 0, 40, 24, VIEW, 10,
                (x, z) -> {
                    if ((x == 13 || x == 14) && (z < 18 || z > 20)) return -1;
                    if ((x == 26 || x == 27) && (z < 3 || z > 5)) return -1;
                    return z < 12 ? 18 : 10;
                },
                SurveySim.at(1, 2), SurveySim.at(1, 21), SurveySim.at(38, 2), SurveySim.at(38, 21)));
        // 5. 6-scout stress layout on 40x40 split by central ridge with 2 passes
        out.add(SurveySim.scenario("ridge-6scout 40x40 (6s)", 0, 0, 40, 40, VIEW, 10,
                (x, z) -> ((x == 19 || x == 20) && (z < 8 || (z > 12 && z < 28) || z > 32)) ? -1 : 10,
                SurveySim.at(1, 1), SurveySim.at(1, 20), SurveySim.at(1, 38),
                SurveySim.at(38, 1), SurveySim.at(38, 20), SurveySim.at(38, 38)));
        return out;
    }

    record ChurnReport(String layout, String mode, double uniqueCov, long uniqueChunks, long totalChunks,
                       double t95Sec, double dupAt95, double totalAt95,
                       double failover1Ms, double failover2Ms,
                       double meanAssignLatMs, long maxAssignLatMs, double meanSchedUs,
                       int msgToLeader, int msgToAgents, int regions) {}

    private record WireMsg(long deliverAt, String fromOrTo, boolean toLeader, String encoded) {}

    /**
     * Runs one churn scenario with optional one-way transport delay ({@code linkDelayMs}), identical physics,
     * and identical disconnect/rejoin schedule for both Central Scheduler and Distributed Bidding.
     */
    private static ChurnReport runChurn(SurveySim.Scenario sc, boolean distributedBidding,
                                        boolean twoDisconnects, boolean rejoinFirst, long linkDelayMs) {
        long[] clock = {1_000};
        SurveySim.Oracle oracle = new SurveySim.Oracle(sc.world(), sc.area(), clock[0]);
        List<SurveySim.Bot> bots = new ArrayList<>();
        Map<String, SwarmWorker> workers = new LinkedHashMap<>();
        Set<String> offline = new HashSet<>();
        Deque<WireMsg> wire = new ArrayDeque<>();
        int[] toLeader = {0}, toAgents = {0};

        SwarmCoordinator[] leaderRef = new SwarmCoordinator[1];
        SwarmCoordinator leader = new SwarmCoordinator((agent, m) -> {
            toAgents[0]++;
            String enc = m.encode();
            if (linkDelayMs <= 0) {
                SwarmWorker w = workers.get(agent);
                if (w != null && !offline.contains(agent)) w.onMessage(SwarmMessage.decode(enc), clock[0]);
            } else {
                wire.addLast(new WireMsg(clock[0] + linkDelayMs, agent, false, enc));
            }
        }, cfg(distributedBidding));
        leaderRef[0] = leader;

        for (int i = 0; i < sc.starts().size(); i++) {
            double[] s = sc.starts().get(i);
            SurveySim.Bot b = new SurveySim.Bot("scout" + (char) ('A' + i), sc.world(), s[0], s[1], () -> clock[0]);
            bots.add(b);
            oracle.enter(b, 0, 0, true, clock[0]);
            SurveyScout scout = new SurveyScout(b);
            String id = b.id;
            SwarmWorker w = new SwarmWorker(id, EnumSet.of(Capability.CAN_SCOUT), scout, m -> {
                if (offline.contains(id)) return;
                toLeader[0]++;
                String enc = m.encode();
                if (linkDelayMs <= 0) {
                    leaderRef[0].onMessage(id, SwarmMessage.decode(enc), clock[0]);
                } else {
                    wire.addLast(new WireMsg(clock[0] + linkDelayMs, id, true, enc));
                }
            }, 2_000);
            workers.put(id, w);
            w.register(clock[0]);
        }

        // Flush registration on delayed links before starting the survey
        if (linkDelayMs > 0) {
            for (int i = 0; i < 6; i++) {
                clock[0] += SurveySim.DT_MS;
                deliverReady(wire, clock[0], offline, leader, workers);
                leader.tick(clock[0]);
            }
        }
        SurveyBoard board = leader.startSurvey(sc.area(), clock[0]);
        SurveySim.Cutoff cut = new SurveySim.Cutoff();

        boolean cut1 = false, cut2 = false, rejoined1 = false;
        long tCut1 = -1, tExp1 = -1, region1 = -1;
        long tCut2 = -1, tExp2 = -1, region2 = -1;

        while (!board.done() && clock[0] - oracle.t0 < 3_600_000) {
            if (!cut1 && oracle.coverage() >= 0.25) {
                cut1 = true;
                tCut1 = clock[0];
                region1 = findHeldRegion(board, "scoutA");
                offline.add("scoutA");
                bots.get(0).online = false;
                bots.get(0).path.clear();
            }
            if (twoDisconnects && !cut2 && oracle.coverage() >= 0.50) {
                cut2 = true;
                tCut2 = clock[0];
                region2 = findHeldRegion(board, "scoutC");
                offline.add("scoutC");
                bots.get(2).online = false;
                bots.get(2).path.clear();
            }
            if (rejoinFirst && cut1 && !rejoined1 && clock[0] - tCut1 >= 25_000) {
                rejoined1 = true;
                offline.remove("scoutA");
                bots.get(0).online = true;
            }

            clock[0] += SurveySim.DT_MS;
            for (SurveySim.Bot b : bots) {
                int fx = b.cellX, fz = b.cellZ;
                if (b.step(SurveySim.DT_MS / 1000.0)) oracle.enter(b, fx, fz, false, clock[0]);
            }
            deliverReady(wire, clock[0], offline, leader, workers);
            for (Map.Entry<String, SwarmWorker> e : workers.entrySet()) {
                if (!offline.contains(e.getKey())) e.getValue().tick(clock[0]);
            }
            deliverReady(wire, clock[0], offline, leader, workers);
            leader.tick(clock[0]);
            deliverReady(wire, clock[0], offline, leader, workers);
            cut.check(oracle, clock[0]);

            if (cut1 && tExp1 < 0 && leader.agent("scoutA").lifecycle() == AgentLifecycle.DISCONNECTED) {
                if (region1 < 0 || !"scoutA".equals(board.holder((int) region1))) {
                    tExp1 = clock[0] - tCut1;
                }
            }
            if (cut2 && tExp2 < 0 && leader.agent("scoutC").lifecycle() == AgentLifecycle.DISCONNECTED) {
                if (region2 < 0 || !"scoutC".equals(board.holder((int) region2))) {
                    tExp2 = clock[0] - tCut2;
                }
            }
        }
        assertTrue(board.done(), sc.name() + " (" + (distributedBidding ? "bidding" : "central") + ") must complete");
        return new ChurnReport(
                sc.name(), distributedBidding ? "bidding" : "central",
                oracle.coverage(), board.snapshot().observed(), board.snapshot().total(),
                cut.t95, cut.dup95, cut.tot95,
                tExp1, tExp2,
                board.metrics().meanAssignmentLatencyMs(), board.metrics().maxAssignmentLatencyMs(),
                board.metrics().meanSchedulerCpuUs(),
                toLeader[0], toAgents[0], board.regionCount()
        );
    }

    private static void deliverReady(Deque<WireMsg> wire, long now, Set<String> offline,
                                     SwarmCoordinator leader, Map<String, SwarmWorker> workers) {
        int limit = wire.size() + 64;
        while (!wire.isEmpty() && wire.peekFirst().deliverAt() <= now && limit-- > 0) {
            WireMsg wm = wire.pollFirst();
            if (offline.contains(wm.fromOrTo())) continue;
            SwarmMessage decoded = SwarmMessage.decode(wm.encoded());
            if (decoded == null) continue;
            if (wm.toLeader()) {
                leader.onMessage(wm.fromOrTo(), decoded, now);
            } else {
                SwarmWorker w = workers.get(wm.fromOrTo());
                if (w != null) w.onMessage(decoded, now);
            }
        }
    }

    private static int findHeldRegion(SurveyBoard b, String agent) {
        for (int r = 0; r < b.regionCount(); r++) {
            if (agent.equals(b.holder(r))) return r;
        }
        return -1;
    }

    private static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v);
        Collections.sort(s);
        int n = s.size();
        return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2.0;
    }

    @Test
    void headToHeadCentralVsDistributedBiddingAtFourPlusScoutsWithChurn() {
        StringBuilder sb = new StringBuilder();
        sb.append("=== FIXTURE B: CENTRAL SCHEDULER VS BOUNDED DISTRIBUTED BIDDING (4-6 SCOUTS + CHURN) ===\n");
        for (long linkDelayMs : new long[]{0L, 500L}) {
            sb.append(String.format(Locale.ROOT, "\n--- Transport one-way delay: %d ms (2-drop + rejoin churn) ---%n", linkDelayMs));
            sb.append(String.format(Locale.ROOT, "%-28s | %-7s | %6s %6s %7s %7s | %7s %7s | %8s %6s | %6s %5s%n",
                    "layout", "mode", "cov%", "t95(s)", "dup@95", "tot@95", "rec1ms", "rec2ms", "lat(ms)", "cpuUs", "toLead", "toAg"));
            List<Double> cDup = new ArrayList<>(), bDup = new ArrayList<>();
            List<Double> cT95 = new ArrayList<>(), bT95 = new ArrayList<>();
            List<Double> cLat = new ArrayList<>(), bLat = new ArrayList<>();
            List<Double> cMsg = new ArrayList<>(), bMsg = new ArrayList<>();

            for (SurveySim.Scenario sc : layouts()) {
                ChurnReport rc = runChurn(sc, false, true, true, linkDelayMs);
                ChurnReport rb = runChurn(sc, true, true, true, linkDelayMs);
                for (ChurnReport r : List.of(rc, rb)) {
                    sb.append(String.format(Locale.ROOT, "%-28s | %-7s | %5.1f%% %6.1f %7.0f %7.0f | %7.0f %7.0f | %4.0f/%-3d %6.1f | %6d %5d%n",
                            r.layout(), r.mode(), 100.0 * r.uniqueCov(), r.t95Sec(), r.dupAt95(), r.totalAt95(),
                            r.failover1Ms(), r.failover2Ms(), r.meanAssignLatMs(), r.maxAssignLatMs(),
                            r.meanSchedUs(), r.msgToLeader(), r.msgToAgents()));
                }
                cDup.add(rc.dupAt95()); bDup.add(rb.dupAt95());
                cT95.add(rc.t95Sec()); bT95.add(rb.t95Sec());
                cLat.add(rc.meanAssignLatMs()); bLat.add(rb.meanAssignLatMs());
                cMsg.add((double) rc.msgToAgents()); bMsg.add((double) rb.msgToAgents());

                assertTrue(rc.uniqueCov() >= 0.999, rc.layout() + " central full coverage");
                assertTrue(rb.uniqueCov() >= 0.999, rb.layout() + " bidding full coverage");
                // Last heartbeat may have occurred up to heartbeatMs (2s) before the cut, so expiry is in [12s, 22s].
                assertTrue(rc.failover1Ms() >= 12_000 && rc.failover1Ms() <= 22_000, "central rec1 bounded: " + rc.failover1Ms());
                assertTrue(rb.failover1Ms() >= 12_000 && rb.failover1Ms() <= 22_000, "bidding rec1 bounded: " + rb.failover1Ms());
                assertTrue(rc.msgToAgents() <= 3 * rc.regions(), "central traffic proportional to regions: " + rc.msgToAgents());
                assertTrue(rb.msgToAgents() <= 6 * rb.regions(), "bidding traffic bounded by active regions: " + rb.msgToAgents());
            }
            sb.append(String.format(Locale.ROOT,
                    "MEDIAN (%dms link): central dup=%.0f t95=%.1fs lat=%.0fms toAg=%.0f | bidding dup=%.0f t95=%.1fs lat=%.0fms toAg=%.0f%n",
                    linkDelayMs, median(cDup), median(cT95), median(cLat), median(cMsg),
                    median(bDup), median(bT95), median(bLat), median(bMsg)));
        }
        System.out.println(sb);
    }
}

package adris.altoclef.swarm.survey;

import adris.altoclef.swarm.Assignment;
import adris.altoclef.swarm.AssignmentExecutor;
import adris.altoclef.swarm.AssignmentState;
import adris.altoclef.swarm.Capability;
import adris.altoclef.swarm.Objective;
import adris.altoclef.swarm.SwarmCoordinator;
import adris.altoclef.swarm.SwarmLedger.Type;
import adris.altoclef.swarm.SwarmMessage;
import adris.altoclef.swarm.SwarmWorker;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Fixture A (construction-integrated scouting) acceptance & failure-case tests on the deterministic
 * client-visible chunk simulator (NOT a live Fabric client; see live fixture report separately).
 * Exercises the full SwarmCoordinator -> SwarmWorker -> SurveyScout + CorridorBuilder path.
 */
class CorridorScoutingAcceptanceTest {
    static final int VIEW = 3; // tighter view radius so a 24-chunk corridor spans genuinely unknown terrain

    static SwarmCoordinator.Config cfg() {
        SwarmCoordinator.Config c = new SwarmCoordinator.Config();
        c.heartbeatTimeoutMs = 15_000;
        c.offerTimeoutMs = 10_000;
        c.surveyRegionSide = 4;
        return c;
    }

    /** Simulated builder body walking to and constructing each unlocked corridor chunk; fails if ever sent to unverified terrain. */
    static final class SimBuilderPort implements CorridorBuilder.Port {
        final SurveySim.Bot bot;
        final Set<Long> built = new HashSet<>();
        final Set<Long> oracleObserved;
        final double buildSecondsPerChunk;
        int unverifiedBuildAttempts;
        Integer activeCx, activeCz;
        double remainingBuildSec;

        SimBuilderPort(SurveySim.Bot bot, Set<Long> oracleObserved, double buildSecondsPerChunk) {
            this.bot = bot;
            this.oracleObserved = oracleObserved;
            this.buildSecondsPerChunk = buildSecondsPerChunk;
        }

        @Override public String dimension() { return bot.dimension(); }
        @Override public double[] position() { return bot.position(); }

        @Override
        public void startBuildChunk(int cx, int cz) {
            if (!oracleObserved.contains(SurveyGrid.pack(cx, cz))) {
                unverifiedBuildAttempts++;
            }
            activeCx = cx;
            activeCz = cz;
            remainingBuildSec = buildSecondsPerChunk;
            bot.plan(cx * 16.0 + 8.0, cz * 16.0 + 8.0);
        }

        void step(double dtSec) {
            if (activeCx == null) return;
            if (bot.moving()) {
                bot.step(dtSec);
            } else {
                remainingBuildSec -= dtSec;
                if (remainingBuildSec <= 1e-9) {
                    built.add(SurveyGrid.pack(activeCx, activeCz));
                    activeCx = null;
                    activeCz = null;
                }
            }
        }

        @Override public boolean building() { return activeCx != null; }
        @Override public boolean isChunkBuilt(int cx, int cz) { return built.contains(SurveyGrid.pack(cx, cz)); }
        @Override public void stopBuilding() { bot.stopMoving(); activeCx = null; activeCz = null; }
        @Override public long nowMs() { return bot.nowMs(); }
    }

    @Test
    void fixtureA_scoutPrioritizesCorridorChunksAndBuilderUnlocksWithoutBlindStalls() {
        // 28x20 world; background area survey covers the full 28x20, while the planned road corridor runs
        // east-west across z=10 from chunk 2 to chunk 25 (24 chunks spanning unknown terrain).
        SurveyArea bgArea = new SurveyArea("overworld", 0, 0, 27, 19);
        SurveySim.World world = new SurveySim.World("overworld", -6, -6, 33, 25, VIEW, (x, z) -> 10);
        long[] clock = {1_000};
        SurveySim.Oracle oracle = new SurveySim.Oracle(world, bgArea, clock[0]);

        SurveySim.Bot scoutBot = new SurveySim.Bot("scout1", world, 2 * 16 + 8, 10 * 16 + 8, () -> clock[0]);
        SurveySim.Bot builderBot = new SurveySim.Bot("builder1", world, 2 * 16 + 8, 10 * 16 + 8, () -> clock[0]);
        // Only the scout's client-visible observations count toward the oracle for scouting verification.
        oracle.enter(scoutBot, 0, 0, true, clock[0]);

        SurveyScout scoutExec = new SurveyScout(scoutBot);
        SimBuilderPort builderPort = new SimBuilderPort(builderBot, oracle.observed, 1.5);
        CorridorBuilder builderExec = new CorridorBuilder(builderPort);

        Map<String, SwarmWorker> workers = new LinkedHashMap<>();
        int[] toLeader = {0}, toAgents = {0};
        SwarmCoordinator[] leaderRef = new SwarmCoordinator[1];
        SwarmCoordinator leader = new SwarmCoordinator((agent, m) -> {
            toAgents[0]++;
            SwarmWorker w = workers.get(agent);
            if (w != null) w.onMessage(SwarmMessage.decode(m.encode()), clock[0]);
        }, cfg());
        leaderRef[0] = leader;

        SwarmWorker scoutW = new SwarmWorker("scout1", EnumSet.of(Capability.CAN_SCOUT), scoutExec,
                m -> { toLeader[0]++; leaderRef[0].onMessage("scout1", SwarmMessage.decode(m.encode()), clock[0]); }, 2_000);
        SwarmWorker builderW = new SwarmWorker("builder1", EnumSet.of(Capability.CAN_BUILD), builderExec,
                m -> { toLeader[0]++; leaderRef[0].onMessage("builder1", SwarmMessage.decode(m.encode()), clock[0]); }, 2_000);
        workers.put("scout1", scoutW);
        workers.put("builder1", builderW);
        scoutW.register(clock[0]);
        builderW.register(clock[0]);

        // Start a wide background survey first, then immediately submit a road corridor job inside it.
        SurveyBoard bgBoard = leader.startSurvey(bgArea, clock[0]);
        CorridorFootprint corridor = CorridorFootprint.fromLine("overworld", "east-road",
                2 * 16 + 8, 10 * 16 + 8, 25 * 16 + 8, 10 * 16 + 8, 4);
        assertEquals(24, corridor.size());

        CorridorJob job = leader.startCorridorBuild(corridor, "road east", clock[0]);
        assertEquals(bgBoard.id(), job.surveyId(), "corridor reuses the enclosing active survey board");
        Assignment builderAssign = leader.assignment(job.builderAssignmentId());
        assertNotNull(builderAssign);
        assertEquals("builder1", builderAssign.agentId());

        long tCorridorVerified = -1;
        long tBuilderFirstChunkBuilt = -1;
        long tBuilderDone = -1;
        double bgCovAtCorridorVerified = -1;
        boolean builtWhileScoutStillWorking = false;

        for (int step = 0; step < 3_000 && tBuilderDone < 0; step++) {
            clock[0] += SurveySim.DT_MS;
            int fx = scoutBot.cellX, fz = scoutBot.cellZ;
            if (scoutBot.step(SurveySim.DT_MS / 1000.0)) oracle.enter(scoutBot, fx, fz, false, clock[0]);
            builderPort.step(SurveySim.DT_MS / 1000.0);

            scoutW.tick(clock[0]);
            builderW.tick(clock[0]);
            leader.tick(clock[0]);

            CorridorJob.Status st = job.status();
            if (tCorridorVerified < 0 && st.fullyVerified()) {
                tCorridorVerified = clock[0] - oracle.t0;
                bgCovAtCorridorVerified = bgBoard.metrics().coverage();
            }
            if (tBuilderFirstChunkBuilt < 0 && !builderExec.builtIndices().isEmpty()) {
                tBuilderFirstChunkBuilt = clock[0] - oracle.t0;
                if (!st.fullyVerified()) builtWhileScoutStillWorking = true;
            }
            if (builderAssign.state().isTerminal()) {
                tBuilderDone = clock[0] - oracle.t0;
            }
        }

        assertEquals(AssignmentState.SUCCEEDED, builderAssign.state(), "builder must succeed cleanly");
        assertTrue(job.status().fullyVerified(), "every corridor chunk must be verified");
        assertEquals(0, job.status().unreachable(), "no unreachable pockets in open corridor");
        assertEquals(corridor.size(), builderPort.built.size(), "every corridor chunk must be built");
        assertEquals(0, builderExec.blindStalls(), "zero blind stalls on unknown terrain");
        assertEquals(0, builderPort.unverifiedBuildAttempts, "builder never touched an unverified chunk");
        assertTrue(builtWhileScoutStillWorking, "builder unlocked and began building progressively before full corridor was verified");
        assertTrue(bgCovAtCorridorVerified < 0.70,
                "scout prioritized corridor ahead of background survey (bg cov at corridor verified=" + bgCovAtCorridorVerified + ")");
        assertTrue(leader.ledger().count(Type.CORRIDOR_REQUESTED) >= 1);
        assertTrue(leader.ledger().count(Type.CORRIDOR_UNLOCKED) >= 1);
        assertTrue(leader.ledger().count(Type.CORRIDOR_COMPLETE) >= 1);

        System.out.printf(Locale.ROOT,
                "FIXTURE A (corridor 24 chunks in 28x20 bg): corridorVerified=%.1fs (bgCov=%.1f%%), firstBuild=%.1fs, builderDone=%.1fs, built=%d/%d, blindStalls=%d, unverifiedAttempts=%d, msgs(toLead=%d,toAg=%d)%n",
                tCorridorVerified / 1000.0, 100.0 * bgCovAtCorridorVerified,
                tBuilderFirstChunkBuilt / 1000.0, tBuilderDone / 1000.0,
                builderPort.built.size(), corridor.size(), builderExec.blindStalls(),
                builderPort.unverifiedBuildAttempts, toLeader[0], toAgents[0]);
    }

    @Test
    void fixtureA_unreachableCorridorPocketIsReportedCleanlyWithoutStallingBuilder() {
        // 28x16 world with a massive impassable 12x16 chasm across chunks x=10..21 so chunks x=14..17
        // cannot even be seen from either bank at view=3!
        SurveyArea area = new SurveyArea("overworld", 0, 0, 27, 15);
        SurveySim.World world = new SurveySim.World("overworld", -4, -4, 31, 19, VIEW,
                (x, z) -> (x >= 10 && x <= 21) ? -1 : 10);
        long[] clock = {1_000};
        SurveySim.Oracle oracle = new SurveySim.Oracle(world, area, clock[0]);

        SurveySim.Bot scoutBot = new SurveySim.Bot("scout1", world, 1 * 16 + 8, 8 * 16 + 8, () -> clock[0]);
        SurveySim.Bot builderBot = new SurveySim.Bot("builder1", world, 1 * 16 + 8, 8 * 16 + 8, () -> clock[0]);
        oracle.enter(scoutBot, 0, 0, true, clock[0]);

        SurveyScout scoutExec = new SurveyScout(scoutBot);
        SimBuilderPort builderPort = new SimBuilderPort(builderBot, oracle.observed, 1.0);
        CorridorBuilder builderExec = new CorridorBuilder(builderPort);

        Map<String, SwarmWorker> workers = new LinkedHashMap<>();
        int[] toAgents = {0};
        SwarmCoordinator[] leaderRef = new SwarmCoordinator[1];
        SwarmCoordinator leader = new SwarmCoordinator((agent, m) -> {
            toAgents[0]++;
            SwarmWorker w = workers.get(agent);
            if (w != null) w.onMessage(SwarmMessage.decode(m.encode()), clock[0]);
        }, cfg());
        leaderRef[0] = leader;

        SwarmWorker scoutW = new SwarmWorker("scout1", EnumSet.of(Capability.CAN_SCOUT), scoutExec,
                m -> leaderRef[0].onMessage("scout1", SwarmMessage.decode(m.encode()), clock[0]), 2_000);
        SwarmWorker builderW = new SwarmWorker("builder1", EnumSet.of(Capability.CAN_BUILD), builderExec,
                m -> leaderRef[0].onMessage("builder1", SwarmMessage.decode(m.encode()), clock[0]), 2_000);
        workers.put("scout1", scoutW);
        workers.put("builder1", builderW);
        scoutW.register(clock[0]);
        builderW.register(clock[0]);

        // Corridor from chunk (1,8) across the chasm to chunk (24,8)
        CorridorFootprint corridor = CorridorFootprint.fromLine("overworld", "chasm-road",
                1 * 16 + 8, 8 * 16 + 8, 24 * 16 + 8, 8 * 16 + 8, 0);
        CorridorJob job = leader.startCorridorBuild(corridor, "", clock[0]);
        Assignment builderAssign = leader.assignment(job.builderAssignmentId());

        for (int step = 0; step < 3_000 && !builderAssign.state().isTerminal(); step++) {
            clock[0] += SurveySim.DT_MS;
            int fx = scoutBot.cellX, fz = scoutBot.cellZ;
            if (scoutBot.step(SurveySim.DT_MS / 1000.0)) oracle.enter(scoutBot, fx, fz, false, clock[0]);
            builderPort.step(SurveySim.DT_MS / 1000.0);
            scoutW.tick(clock[0]);
            builderW.tick(clock[0]);
            leader.tick(clock[0]);
        }

        CorridorJob.Status st = job.status();
        assertTrue(st.settled(), "corridor must settle cleanly without looping");
        assertTrue(st.verified() >= 10, "reachable west bank chunks must be verified: " + st.verified());
        assertTrue(st.hasUnreachable(), "chasm interior/east bank must be flagged unreachable");
        assertEquals(AssignmentState.SUCCEEDED, builderAssign.state(), "builder finishes all reachable chunks and reports unreachable pockets cleanly");
        assertEquals(st.verified(), builderPort.built.size(), "every verified chunk was built");
        assertEquals(0, builderExec.blindStalls());
        assertEquals(0, builderPort.unverifiedBuildAttempts);
        assertTrue(builderExec.unreachableSummary().contains("NO_PATH"), "builder carries exact pocket reason: " + builderExec.unreachableSummary());
        String desc = String.join("\n", job.describe());
        assertTrue(desc.contains("unreachable pocket"), desc);
        assertTrue(leader.ledger().count(Type.CORRIDOR_UNREACHABLE) >= 1);

        // Once settled, advancing simulation time must stay completely quiet (no message or ledger spam).
        int eventsAfter = leader.ledger().all().size();
        int sentAfter = toAgents[0];
        for (int i = 0; i < 200; i++) {
            clock[0] += SurveySim.DT_MS;
            scoutW.tick(clock[0]);
            builderW.tick(clock[0]);
            leader.tick(clock[0]);
        }
        assertEquals(eventsAfter, leader.ledger().all().size(), "settled corridor generates no ledger noise");
        assertEquals(sentAfter, toAgents[0], "settled corridor sends no messages");

        System.out.printf(Locale.ROOT,
                "FIXTURE A (unreachable pocket): verified=%d/%d, unreachable=%d, built=%d, blindStalls=%d, reasons=%s%n",
                st.verified(), st.total(), st.unreachable(), builderPort.built.size(),
                builderExec.blindStalls(), builderExec.unreachableSummary());
    }

    @Test
    void wrongDimensionObservationsNeverUnlockCorridorAndUnverifiedBuilderSuccessIsRejected() {
        SurveyHarness h = new SurveyHarness();
        h.join("scout1", 8, 8, EnumSet.of(Capability.CAN_SCOUT));
        h.nodes.get("scout1").scout.dim = "NETHER"; // wrong dimension!

        // Scripted rogue builder that immediately claims SUCCEEDED before any chunk is verified
        AssignmentExecutor rogueBuilder = new AssignmentExecutor() {
            Objective obj;
            @Override public void start(Objective o) { obj = o; }
            @Override public Status poll() {
                if (obj == null) return Status.idle();
                return Status.succeeded(Map.of("built", "4", "blindStalls", "0"));
            }
            @Override public void cancel() { obj = null; }
        };
        SwarmWorker rogueW = new SwarmWorker("builder1", EnumSet.of(Capability.CAN_BUILD), rogueBuilder,
                m -> h.leader.onMessage("builder1", SwarmMessage.decode(m.encode()), h.clock), 1_000);
        // Wire leader outbox for builder1 via a custom small coordinator check
        SwarmCoordinator.Config c = SurveyHarness.defaultConfig();
        SwarmCoordinator[] lref = new SwarmCoordinator[1];
        Map<String, SwarmWorker> wmap = new LinkedHashMap<>();
        SwarmCoordinator leader = new SwarmCoordinator((agent, m) -> {
            SwarmWorker w = wmap.get(agent);
            if (w != null) w.onMessage(SwarmMessage.decode(m.encode()), h.clock);
        }, c);
        lref[0] = leader;
        SwarmWorker bw = new SwarmWorker("builder1", EnumSet.of(Capability.CAN_BUILD), rogueBuilder,
                m -> lref[0].onMessage("builder1", SwarmMessage.decode(m.encode()), h.clock), 1_000);
        wmap.put("builder1", bw);
        bw.register(h.clock);

        CorridorFootprint fp = CorridorFootprint.fromLine("OVERWORLD", "test-road", 8, 8, 56, 8, 0);
        CorridorJob job = leader.startCorridorBuild(fp, "", h.clock);
        // Send wrong-dimension coverage directly
        leader.onMessage("builder1", SwarmMessage.of("cov", "sv", job.surveyId(), "dim", "NETHER", "m", "0:ffff"), h.clock);
        assertEquals(0, job.status().verified(), "wrong-dimension observations must not unlock corridor");
        assertTrue(leader.ledger().count(Type.SURVEY_REJECTED) >= 1);

        // Rogue builder ticks and claims success while corridor is still unknown -> rejected as TASK_UNVERIFIED
        h.clock += 500;
        bw.tick(h.clock);
        leader.tick(h.clock);
        assertTrue(leader.ledger().count(Type.TASK_UNVERIFIED) >= 1, "premature builder success must be rejected");
        Assignment ba = leader.assignment(job.builderAssignmentId());
        assertNotEquals(AssignmentState.SUCCEEDED, ba.state());
    }

    @Test
    void reconnectedScoutHoldingStaleUnassignedRegionIsNotRejectedAsBusyWhenOfferedAnotherRegion() {
        SurveyHarness h = new SurveyHarness();
        SurveyHarness.Node a = h.join("A", 0, 0);
        SurveyHarness.Node b = h.join("B", 112, 0);
        a.scout.perPoll = 0; // A sits on region 0 without finishing
        SurveyBoard board = h.leader.startSurvey(new SurveyArea("OVERWORLD", 0, 0, 7, 7), h.clock); // 4 regions
        assertEquals("A", board.holder(0));

        // Cut A offline until its claim expires (heartbeatTimeoutMs = 5s)
        h.offline.add("A");
        h.run(14, 500);
        assertNotEquals("A", board.holder(0));

        // Move A near region 3 (east/south) and bring it back online while region 0 is still unassigned or held by B
        a.scout.x = 112;
        a.scout.z = 112;
        a.scout.perPoll = 4;
        h.offline.remove("A");
        h.run(6, 500);

        // Must have ZERO TASK_REJECTED events from stale-assignment "busy" collision!
        assertEquals(0, h.leader.ledger().count(Type.TASK_REJECTED),
                "reconnected scout must receive cancel for stale assignment before a different offer");
        assertTrue(h.runUntilDone(board, 100, 500), "survey must finish cleanly after reconnect");
    }

    @Test
    void boundedDistributedBiddingHandlesMidAuctionDisconnectWithoutStalling() {
        SwarmCoordinator.Config cfg = SurveyHarness.defaultConfig();
        cfg.distributedBidding = true;
        cfg.bidWindowMs = 2_000;
        SurveyHarness h = new SurveyHarness(cfg);
        SurveyHarness.Node a = h.join("A", 0, 0);
        SurveyHarness.Node b = h.join("B", 112, 0);
        // Cut A off right BEFORE starting the survey (leader still thinks A is READY until heartbeat timeout!)
        h.offline.add("A");
        SurveyBoard board = h.leader.startSurvey(new SurveyArea("OVERWORLD", 0, 0, 7, 3), h.clock);
        // Auction invites both A and B; B bids immediately, A never replies -> must resolve at bidWindowMs (2s)
        h.run(6, 500); // 3s > bidWindowMs (2s)
        assertEquals("B", board.holder(1), "B must be awarded after bid window expires even though A dropped mid-auction");
        assertTrue(h.runUntilDone(board, 100, 500), "B must finish the entire survey despite A dropping mid-auction");
        assertEquals(32, board.snapshot().observed());
    }
}

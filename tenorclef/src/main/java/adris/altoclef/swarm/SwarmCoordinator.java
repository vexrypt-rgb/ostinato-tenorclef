package adris.altoclef.swarm;

import adris.altoclef.swarm.SwarmLedger.Type;
import adris.altoclef.swarm.spawnproof.SpawnProofBoard;
import adris.altoclef.swarm.spawnproof.SpawnProofBox;
import adris.altoclef.swarm.spawnproof.SpawnProofMergedReport;
import adris.altoclef.swarm.spawnproof.SpawnProofPartitioner;
import adris.altoclef.swarm.spawnproof.SpawnProofRegionReport;
import adris.altoclef.swarm.spawnproof.SpawnProofTask;
import adris.altoclef.swarm.survey.CorridorBuildTask;
import adris.altoclef.swarm.survey.CorridorFootprint;
import adris.altoclef.swarm.survey.CorridorJob;
import adris.altoclef.swarm.survey.SurveyArea;
import adris.altoclef.swarm.survey.SurveyBoard;
import adris.altoclef.swarm.survey.SurveyGrid;
import adris.altoclef.swarm.survey.SurveyTask;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The swarm's decision layer. It never touches the game: it observes agents through messages,
 * decides WHAT each should do, checks the outcome against evidence, and reassigns on failure.
 * HOW a task is carried out (pathing, combat, recovery) stays with the agent and Ostinato.
 *
 * Time is passed in, so behaviour is deterministic and testable. All entry points are synchronized
 * because messages arrive off the game thread.
 */
public final class SwarmCoordinator {
    public interface Outbox {
        void send(String agentId, SwarmMessage message);
    }

    public static final class Config {
        public long heartbeatTimeoutMs = 15_000;
        public long offerTimeoutMs = 10_000;
        public long runTimeoutMs = 10 * 60_000;
        /** After accepting, the agent must keep claiming the work in heartbeats. */
        public long abandonGraceMs = 5_000;
        public int maxAttempts = 3;
        /** Wait before retrying after a situational failure (danger, death): retrying into the same threat just burns attempts. */
        public long situationalRetryDelayMs = 10_000;
        /** A held survey region with no new chunk and no movement for this long is taken back and reassigned. */
        public long surveyStallMs = 120_000;
        /** Blocks of penalty per chunk of overlap when a region would sit right next to another scout's region. */
        public double surveyCrowdWeight = 0.5;
        /** Least time between "chunks changed under you" updates to one holder. */
        public long surveyUpdMs = 5_000;
        public int surveyRegionSide = SurveyGrid.DEFAULT_SIDE;
        /** Surveys running at once; each is bounded by SurveyGrid.MAX_REGIONS regions. */
        public int maxActiveSurveys = 4;
        /** Finished or stopped surveys kept for inspection. */
        public int keptFinishedSurveys = 4;
        /**
         * Toggle for bounded distributed bidding (cfp/bid/award) on survey regions instead of
         * central Scheduler assignment. Off by default; enable to benchmark or prefer local path-cost bids.
         */
        public boolean distributedBidding = false;
        /** Maximum time to wait for invited idle scouts to return bids before awarding. */
        public long bidWindowMs = 2_000;
        /** Maximum candidate open regions included in one cfp message to an idle scout. */
        public int bidCandidateLimit = 8;
        /** A held spawn-proof sub-region lease with no movement for this long is expired and reassigned. */
        public long spawnProofLeaseMs = 120_000;
        /** Spawn-proof jobs running concurrently. */
        public int maxActiveSpawnProofs = 4;
        /** Finished or stopped spawn-proof jobs retained for report inspection. */
        public int keptFinishedSpawnProofs = 4;
    }

    private final Outbox outbox;
    private final Config cfg;
    private final Map<String, AgentInfo> agents = new LinkedHashMap<>();
    private final Map<String, Assignment> assignments = new LinkedHashMap<>();
    private final ReservationTable reservations = new ReservationTable();
    private final BeliefBoard beliefs = new BeliefBoard();
    private final SwarmLedger ledger = new SwarmLedger();
    private int nextId = 1;
    private int nextSurvey = 1;
    public static final int CORRIDOR_REGION_PRIORITY = 10;

    private final Map<String, SurveyBoard> surveys = new LinkedHashMap<>();
    private final Map<String, Assignment> surveyRegions = new LinkedHashMap<>(); // "sv1/3" -> its assignment
    private final Map<String, Long> lastUpd = new LinkedHashMap<>();
    private final Set<String> surveysCompleted = new LinkedHashSet<>();
    private int nextCorridor = 1;
    private final Map<String, CorridorJob> corridors = new LinkedHashMap<>();
    private int nextSpawnProof = 1;
    private final Map<String, SpawnProofBoard> spawnProofs = new LinkedHashMap<>();
    private final Map<String, Assignment> spawnProofRegions = new LinkedHashMap<>(); // "sp1/0" -> active assignment
    private final Set<String> spawnProofsCompleted = new LinkedHashSet<>();
    private int nextAuction = 1;
    private SurveyAuction openAuction;
    private boolean scheduling;

    /** Bounded per-round call-for-proposals state when {@link Config#distributedBidding} is enabled. */
    private static final class SurveyAuction {
        final String id;
        final long openedAtMs;
        final long deadlineMs;
        final Set<String> invited = new LinkedHashSet<>();
        final Set<String> replied = new LinkedHashSet<>();
        // agentId -> ("sv1/3" -> bidCost)
        final Map<String, Map<String, Double>> bids = new LinkedHashMap<>();

        SurveyAuction(String id, long openedAtMs, long deadlineMs) {
            this.id = id;
            this.openedAtMs = openedAtMs;
            this.deadlineMs = deadlineMs;
        }
    }

    public SwarmCoordinator(Outbox outbox) { this(outbox, new Config()); }

    public SwarmCoordinator(Outbox outbox, Config cfg) {
        this.outbox = outbox;
        this.cfg = cfg;
    }

    // ---- views ----

    public synchronized AgentInfo agent(String id) { return agents.get(id); }
    public synchronized Assignment assignment(String id) { return assignments.get(id); }
    public synchronized List<AgentInfo> agents() { return new ArrayList<>(agents.values()); }
    public synchronized List<Assignment> assignments() { return new ArrayList<>(assignments.values()); }
    public ReservationTable reservations() { return reservations; }
    public BeliefBoard beliefs() { return beliefs; }
    public SwarmLedger ledger() { return ledger; }

    // ---- work in ----

    public synchronized Assignment create(Objective objective, int priority, Set<Capability> required) {
        return new Assignment("a" + nextId++, objective, priority, required);
    }

    public synchronized Assignment submit(Assignment a, long now) {
        enqueue(a, now);
        schedule(now);
        return a;
    }

    private void enqueue(Assignment a, long now) {
        assignments.put(a.id, a);
        a.move(AssignmentState.UNASSIGNED, now);
        ledger.add(now, Type.TASK_SUBMITTED, null, a.id, a.objective.describe() + " needs " + a.required() + " prio " + a.priority);
    }

    // ---- surveys ----

    /**
     * Starts surveying a marked area. The area is cut into bounded regions, each one an ordinary assignment that goes
     * through the same scheduler, offer, accept, heartbeat, timeout and reassignment path as any other work.
     *
     * @throws IllegalArgumentException if the area is larger than one survey may be
     * @throws IllegalStateException    if too many surveys are already running
     */
    public synchronized SurveyBoard startSurvey(SurveyArea area, long now) {
        SurveyBoard b = createSurveyInternal(area, now);
        schedule(now);
        return b;
    }

    private SurveyBoard createSurveyInternal(SurveyArea area, long now) {
        pruneSurveys();
        int active = 0;
        for (SurveyBoard b : surveys.values()) if (!b.closed() && !b.done()) active++;
        if (active >= cfg.maxActiveSurveys) throw new IllegalStateException("already running " + active + " surveys; stop one first");
        String id = "sv" + nextSurvey++;
        SurveyBoard b = new SurveyBoard(id, area, cfg.surveyRegionSide, now);
        surveys.put(id, b);
        SurveyGrid g = b.grid();
        ledger.add(now, Type.SURVEY_STARTED, null, null, id + " " + area + " as " + b.regionCount() + " regions of up to " + g.side() + "x" + g.side());
        for (int r = 0; r < b.regionCount(); r++) {
            SurveyTask t = new SurveyTask(id, r, area, g.side(), b.todo(r));
            Assignment a = create(Objective.survey(t), 5, EnumSet.noneOf(Capability.class));
            a.target(g.centerX(r), 64, g.centerZ(r));
            surveyRegions.put(id + "/" + r, a);
            enqueue(a, now);
        }
        return b;
    }

    public synchronized SurveyBoard survey(String id) { return surveys.get(id); }
    public synchronized List<SurveyBoard> surveys() { return new ArrayList<>(surveys.values()); }
    public synchronized CorridorJob corridor(String id) { return corridors.get(id); }
    public synchronized List<CorridorJob> corridors() { return new ArrayList<>(corridors.values()); }
    public synchronized SpawnProofBoard spawnProof(String id) { return spawnProofs.get(id); }
    public synchronized List<SpawnProofBoard> spawnProofs() { return new ArrayList<>(spawnProofs.values()); }

    // ---- multi-bot spawn-proofing ----

    /**
     * Starts a coordinated multi-bot spawn-proofing job over {@code baseBox}: partitions the selection into
     * non-overlapping sub-regions with leases (using {@code basePlan}'s base-wide minimum-torch plan if supplied),
     * enqueues one {@link Objective.Kind#SPAWN_PROOF} assignment per sub-region, and schedules them across capable bots.
     */
    public synchronized SpawnProofBoard startSpawnProof(String dimension, SpawnProofBox baseBox,
                                                        SpawnProofBoard.BasePlan basePlan, int desiredParts, long now) {
        pruneSpawnProofs();
        int active = 0;
        for (SpawnProofBoard b : spawnProofs.values()) if (!b.closed() && !b.done()) active++;
        if (active >= cfg.maxActiveSpawnProofs) {
            throw new IllegalStateException("already running " + active + " spawn-proof jobs; stop one first");
        }
        String id = "sp" + nextSpawnProof++;
        int parts = desiredParts > 0 ? desiredParts : Math.max(1, countLiveBuilders());
        SpawnProofBoard board = new SpawnProofBoard(id, dimension, baseBox, parts, basePlan, now);
        spawnProofs.put(id, board);
        ledger.add(now, Type.SPAWN_PROOF_STARTED, null, null,
                id + " " + baseBox.describe() + " (" + dimension + ") partitioned into " + board.regionCount() + " sub-region(s)");
        for (int r = 0; r < board.regionCount(); r++) {
            SpawnProofTask task = board.taskFor(r);
            Assignment a = create(Objective.spawnProof(task), 6, EnumSet.of(Capability.CAN_BUILD));
            SpawnProofBox rb = board.regionBox(r);
            a.target(rb.centerX(), rb.centerY(), rb.centerZ());
            spawnProofRegions.put(id + "/" + r, a);
            enqueue(a, now);
        }
        schedule(now);
        return board;
    }

    /** Stops every unfinished sub-region of a spawn-proof job and releases all leases. */
    public synchronized boolean stopSpawnProof(String id, long now) {
        SpawnProofBoard b = spawnProofs.get(id);
        if (b == null || b.closed()) return false;
        for (int r = 0; r < b.regionCount(); r++) {
            Assignment a = spawnProofRegions.get(id + "/" + r);
            if (a != null && !a.state().isTerminal()) cancel(a.id, now);
        }
        b.close(now);
        SpawnProofMergedReport rep = b.mergedReport(now);
        ledger.add(now, Type.SPAWN_PROOF_STOPPED, null, null,
                id + " stopped (" + rep.verifiedRegions() + "/" + rep.totalRegions() + " regions verified, torches=" + rep.torchesPlaced() + ")");
        return true;
    }

    private int countLiveBuilders() {
        int n = 0;
        for (AgentInfo a : agents.values()) {
            if (!a.lifecycle().isGone() && a.capabilities().contains(Capability.CAN_BUILD)) n++;
        }
        return n;
    }

    private void pruneSpawnProofs() {
        List<String> finished = new ArrayList<>();
        for (SpawnProofBoard b : spawnProofs.values()) if (b.closed() || b.done()) finished.add(b.id());
        for (int i = 0; i < finished.size() - cfg.keptFinishedSpawnProofs; i++) {
            String id = finished.get(i);
            SpawnProofBoard b = spawnProofs.remove(id);
            for (int r = 0; r < b.regionCount(); r++) {
                Assignment a = spawnProofRegions.remove(id + "/" + r);
                if (a != null && a.state().isTerminal()) assignments.remove(a.id);
            }
            spawnProofsCompleted.remove(id);
        }
    }

    private SpawnProofBoard spawnProofBoardOf(Assignment a) {
        return a.objective.isSpawnProof() ? spawnProofs.get(a.objective.spawnProof().jobId()) : null;
    }
    public synchronized boolean isDistributedBidding() { return cfg.distributedBidding; }
    public synchronized void setDistributedBidding(boolean on) {
        cfg.distributedBidding = on;
        if (!on) openAuction = null;
    }

    /**
     * Construction-integrated scouting: registers priority frontier scouting for unknown chunks along a planned
     * road/blueprint corridor. Reuses an enclosing active survey in the same dimension if one exists (boosting
     * the corridor's regions to priority {@link #CORRIDOR_REGION_PRIORITY}), or starts a bounded survey covering
     * the corridor's bounds. Scouts immediately prioritize those frontier chunks and publish verified observations.
     */
    public synchronized CorridorJob requestCorridorScout(CorridorFootprint footprint, long now) {
        CorridorJob job = registerCorridorInternal(footprint, "", now);
        schedule(now);
        return job;
    }

    /**
     * Starts a coordinated corridor/blueprint job with both priority frontier scouting and a {@code CAN_BUILD}
     * builder assignment. The builder unlocks progressively as scouts publish verified chunk observations, never
     * stalls blindly on unknown terrain, and receives exact unreachable-pocket reports if any chunks cannot be reached.
     */
    public synchronized CorridorJob startCorridorBuild(CorridorFootprint footprint, String buildSpec, long now) {
        CorridorJob job = registerCorridorInternal(footprint, buildSpec, now);
        CorridorBuildTask bt = new CorridorBuildTask(job.id(), job.surveyId(), footprint, buildSpec);
        Assignment builderAssign = create(Objective.corridorBuild(bt), CORRIDOR_REGION_PRIORITY, EnumSet.of(Capability.CAN_BUILD));
        long startChunk = footprint.orderedChunks().get(0);
        builderAssign.target(SurveyGrid.unpackX(startChunk) * 16.0 + 8, 64, SurveyGrid.unpackZ(startChunk) * 16.0 + 8);
        job.setBuilderAssignmentId(builderAssign.id);
        enqueue(builderAssign, now);
        schedule(now);
        return job;
    }

    private CorridorJob registerCorridorInternal(CorridorFootprint footprint, String buildSpec, long now) {
        if (footprint == null) throw new IllegalArgumentException("corridor footprint required");
        SurveyBoard board = findEnclosingActiveSurvey(footprint.bounds());
        if (board == null) {
            board = createSurveyInternal(footprint.bounds(), now);
        }
        Set<Integer> touched = board.addPriorityChunks(footprint.orderedChunks());
        for (int r : touched) {
            Assignment a = surveyRegions.get(board.id() + "/" + r);
            if (a == null || a.state().isTerminal()) continue;
            a.elevatePriority(CORRIDOR_REGION_PRIORITY);
            if (a.state().isHeld() && a.agentId() != null && board.priorityTodo(r) != 0) {
                outbox.send(a.agentId(), SwarmMessage.of("upd", "a", a.id,
                        "todo", Long.toHexString(board.todo(r)),
                        "prio", Long.toHexString(board.priorityTodo(r))));
            }
        }
        String cid = "cor" + nextCorridor++;
        CorridorJob job = new CorridorJob(cid, footprint, board, buildSpec, now);
        corridors.put(cid, job);
        ledger.add(now, Type.CORRIDOR_REQUESTED, null, null,
                cid + " " + footprint + " linked to " + board.id() + " (" + touched.size() + " priority regions)");
        return job;
    }

    private SurveyBoard findEnclosingActiveSurvey(SurveyArea need) {
        SurveyBoard completedMatch = null;
        for (SurveyBoard b : surveys.values()) {
            if (b.closed()) continue;
            SurveyArea a = b.area();
            if (a.dimension().equals(need.dimension())
                    && a.minCx() <= need.minCx() && a.maxCx() >= need.maxCx()
                    && a.minCz() <= need.minCz() && a.maxCz() >= need.maxCz()) {
                if (!b.done()) return b;
                completedMatch = b;
            }
        }
        return completedMatch;
    }

    /** Calls off every unfinished region of a survey. What was observed stays observed. */
    public synchronized boolean stopSurvey(String id, long now) {
        SurveyBoard b = surveys.get(id);
        if (b == null || b.closed()) return false;
        for (int r = 0; r < b.regionCount(); r++) {
            Assignment a = surveyRegions.get(id + "/" + r);
            if (a != null && !a.state().isTerminal()) cancel(a.id, now);
        }
        b.close();
        ledger.add(now, Type.SURVEY_STOPPED, null, null, id + " stopped at " + b.snapshot().observed() + "/" + b.snapshot().total() + " observed");
        return true;
    }

    private void pruneSurveys() {
        List<String> finished = new ArrayList<>();
        for (SurveyBoard b : surveys.values()) if (b.closed() || b.done()) finished.add(b.id());
        for (int i = 0; i < finished.size() - cfg.keptFinishedSurveys; i++) {
            String id = finished.get(i);
            SurveyBoard b = surveys.remove(id);
            for (int r = 0; r < b.regionCount(); r++) {
                Assignment a = surveyRegions.remove(id + "/" + r);
                if (a != null && a.state().isTerminal()) assignments.remove(a.id);
                lastUpd.remove(id + "/" + r);
            }
            surveysCompleted.remove(id);
        }
    }

    private SurveyBoard boardOf(Assignment a) {
        return a.objective.isSurvey() ? surveys.get(a.objective.survey().surveyId()) : null;
    }

    public synchronized boolean cancel(String id, long now) {
        Assignment a = assignments.get(id);
        if (a == null || a.state().isTerminal()) return false;
        String agent = a.agentId();
        SurveyBoard sb = boardOf(a);
        if (sb != null) sb.release(a.objective.survey().region());
        SpawnProofBoard spb = spawnProofBoardOf(a);
        if (spb != null) spb.release(a.objective.spawnProof().regionId());
        if (agent != null) {
            outbox.send(agent, SwarmMessage.of("cancel", "a", a.id));
            freeAgent(agent, a, now);
        }
        a.release(now);
        a.move(AssignmentState.CANCELLED, now);
        ledger.add(now, Type.TASK_CANCELLED, agent, a.id, "cancelled by leader");
        return true;
    }

    // ---- messages in ----

    public synchronized void onMessage(String from, SwarmMessage m, long now) {
        switch (m.op) {
            case "reg" -> register(from, m, now);
            case "bye" -> loseAgent(from, AgentLifecycle.DISCONNECTED, "said goodbye", now);
            case "hb" -> heartbeat(from, m, now);
            case "accept" -> accepted(from, m, now);
            case "reject" -> rejected(from, m, now);
            case "prog" -> progress(from, m, now);
            case "result" -> result(from, m, now);
            case "obs" -> observed(from, m, now);
            case "cov" -> covered(from, m, now);
            case "bid" -> surveyBid(from, m, now);
            default -> { /* unknown ops from newer agents are ignored */ }
        }
        schedule(now);
    }

    private void register(String id, SwarmMessage m, long now) {
        Set<Capability> caps = Capability.decode(m.get("caps", ""));
        AgentInfo old = agents.get(id);
        if (old != null && old.assignmentId() != null) {
            // A fresh registration means the agent restarted; whatever it was doing is gone.
            failHeld(old, FailureDiagnosis.agentLost(AgentLifecycle.DISCONNECTED), now);
        }
        AgentInfo a = new AgentInfo(id, caps, now);
        if (m.get("x") != null) a.setPosition(m.getDouble("x", 0), m.getDouble("y", 0), m.getDouble("z", 0));
        if (m.get("torches") != null) a.setTorches(m.getInt("torches", -1));
        agents.put(id, a);
        ledger.add(now, Type.AGENT_REGISTERED, id, null, "caps " + caps);
        a.setLifecycle(AgentLifecycle.READY);
        a.setReadySince(now);
        ledger.add(now, Type.AGENT_READY, id, null, "");
    }

    private void heartbeat(String id, SwarmMessage m, long now) {
        AgentInfo a = agents.get(id);
        if (a == null) {
            // It joined a leader that has since restarted and does not know to register again.
            outbox.send(id, SwarmMessage.of("who"));
            return;
        }
        a.touch(now);
        if (m.get("x") != null) a.setPosition(m.getDouble("x", 0), m.getDouble("y", 0), m.getDouble("z", 0));
        if (m.get("torches") != null) a.setTorches(m.getInt("torches", -1));
        Assignment holding = a.assignmentId() == null ? null : assignments.get(a.assignmentId());
        SurveyBoard hb = holding == null ? null : boardOf(holding);
        if (hb != null && a.hasPosition() && holding.state().isHeld()) hb.touch(holding.objective.survey().region(), id, a.x(), a.z(), now);
        SpawnProofBoard sphb = holding == null ? null : spawnProofBoardOf(holding);
        if (sphb != null && a.hasPosition() && holding.state().isHeld()) {
            sphb.touch(holding.objective.spawnProof().regionId(), id, a.x(), a.y(), a.z(), now);
        }
        a.setHealth((float) m.getDouble("hp", a.health()));
        a.setRisk(m.get("risk", ""));
        boolean alive = !"0".equals(m.get("alive", "1"));
        if (!alive) {
            loseAgent(id, AgentLifecycle.DEAD, "reported dead", now);
            return;
        }
        if (a.lifecycle().isGone()) {
            a.setLifecycle(AgentLifecycle.READY);
            a.setReadySince(now);
            ledger.add(now, Type.AGENT_READY, id, null, "back after " + "silence");
        }
        String claimed = m.get("a");
        a.setReportedAssignment(claimed);
        if (claimed != null) {
            Assignment c = assignments.get(claimed);
            // Still at work on something that is over or is now someone else's (it was written off while silent).
            // Work that is merely waiting for an agent is left alone so it may be handed straight back;
            // if the scheduler chooses a different assignment instead, it cancels the stale one first.
            if (c == null || c.state().isTerminal() || (c.agentId() != null && !id.equals(c.agentId()))) {
                outbox.send(id, SwarmMessage.of("cancel", "a", claimed));
                a.setReportedAssignment(null);
            }
        }
        Assignment held = a.assignmentId() == null ? null : assignments.get(a.assignmentId());
        if (held != null && (held.state() == AssignmentState.ACCEPTED || held.state() == AssignmentState.RUNNING)
                && !held.id.equals(claimed) && now - held.stateSinceMs() > cfg.abandonGraceMs) {
            failHeld(a, FailureDiagnosis.abandoned(), now);
        }
    }

    private void accepted(String id, SwarmMessage m, long now) {
        Assignment a = ownedBy(id, m.get("a"), now, "accept");
        if (a == null || a.state() != AssignmentState.ASSIGNED) return;
        a.move(AssignmentState.ACCEPTED, now);
        ledger.add(now, Type.TASK_ACCEPTED, id, a.id, "");
    }

    private void rejected(String id, SwarmMessage m, long now) {
        Assignment a = ownedBy(id, m.get("a"), now, "reject");
        if (a == null) return;
        ledger.add(now, Type.TASK_REJECTED, id, a.id, m.get("why", ""));
        fail(a, FailureDiagnosis.rejected(m.get("why", "no reason")), now);
    }

    private void progress(String id, SwarmMessage m, long now) {
        Assignment a = ownedBy(id, m.get("a"), now, "prog");
        if (a == null) return;
        if (a.state() == AssignmentState.ASSIGNED) {
            // Progress implies acceptance; the accept may simply have been lost.
            a.move(AssignmentState.ACCEPTED, now);
            ledger.add(now, Type.TASK_ACCEPTED, id, a.id, "implied by progress");
        }
        if (a.state() == AssignmentState.ACCEPTED) {
            a.move(AssignmentState.RUNNING, now);
            ledger.add(now, Type.TASK_STARTED, id, a.id, "");
        }
        int p = m.getInt("pct", a.progress());
        if (p != a.progress()) {
            a.setProgress(p);
            ledger.add(now, Type.TASK_PROGRESS, id, a.id, p + "%");
        }
    }

    private void result(String id, SwarmMessage m, long now) {
        Assignment a = ownedBy(id, m.get("a"), now, "result");
        if (a == null) return;
        String status = m.get("status", "FAILED");
        SurveyBoard sb = boardOf(a);
        if (status.equals("SUCCEEDED") && sb != null) {
            // The scout's word is not enough: the region must be settled in the merged observations.
            int r = a.objective.survey().region();
            if (sb.todo(r) == 0) {
                freeAgent(id, a, now);
                sb.release(r);
                a.setProgress(100);
                a.move(AssignmentState.SUCCEEDED, now);
                ledger.add(now, Type.TASK_SUCCEEDED, id, a.id, "verified, region " + r + " settled in merged observations");
                checkSurveyComplete(sb, now);
            } else {
                ledger.add(now, Type.TASK_UNVERIFIED, id, a.id, "region " + r + " still has " + Long.bitCount(sb.todo(r)) + " unobserved chunks");
                fail(a, FailureDiagnosis.unverified(Long.bitCount(sb.todo(r)) + " chunks of region " + r + " unobserved"), now);
            }
            return;
        }
        if (status.equals("SUCCEEDED") && a.objective.isCorridor()) {
            CorridorJob job = corridors.get(a.objective.corridor().corridorId());
            if (job == null) {
                fail(a, FailureDiagnosis.unverified("unknown corridor " + a.objective.corridor().corridorId()), now);
                return;
            }
            CorridorJob.Status cs = job.status();
            int built = m.getInt("built", -1);
            int blindStalls = m.getInt("blindStalls", 0);
            if (cs.settled() && built >= cs.verified() && blindStalls == 0) {
                freeAgent(id, a, now);
                a.setProgress(100);
                a.move(AssignmentState.SUCCEEDED, now);
                String unreachNote = cs.hasUnreachable()
                        ? ", unreachable=" + cs.unreachable() + " (" + job.summarizeUnreachableReasons(cs) + ")"
                        : "";
                ledger.add(now, Type.TASK_SUCCEEDED, id, a.id,
                        "corridor " + job.id() + " verified built=" + built + "/" + cs.total() + unreachNote);
            } else {
                String why = "corridor " + job.id() + " not verified (settled=" + cs.settled()
                        + " built=" + built + " verified=" + cs.verified() + " blindStalls=" + blindStalls + ")";
                ledger.add(now, Type.TASK_UNVERIFIED, id, a.id, why);
                fail(a, FailureDiagnosis.unverified(why), now);
            }
            return;
        }
        SpawnProofBoard spb = spawnProofBoardOf(a);
        if (spb != null) {
            handleSpawnProofResult(id, a, spb, status, m, now);
            return;
        }
        if (status.equals("SUCCEEDED")) {
            if (a.objective.verify(m.fields())) {
                freeAgent(id, a, now);
                a.setProgress(100);
                a.move(AssignmentState.SUCCEEDED, now);
                ledger.add(now, Type.TASK_SUCCEEDED, id, a.id, "verified, have=" + m.get("have"));
                reservations.releaseAll(id).forEach(r -> ledger.add(now, Type.RESOURCE_RELEASED, id, a.id, r));
            } else {
                ledger.add(now, Type.TASK_UNVERIFIED, id, a.id, "have=" + m.get("have") + " need=" + a.objective.count);
                fail(a, FailureDiagnosis.unverified("have=" + m.get("have")), now);
            }
        } else if (status.equals("CANCELLED")) {
            fail(a, FailureDiagnosis.reported("CANCELLED_BY_AGENT"), now);
        } else {
            fail(a, FailureDiagnosis.reported(m.get("reason")), now);
        }
    }

    private void observed(String from, SwarmMessage m, long now) {
        String key = m.get("key");
        String value = m.get("value");
        if (key == null || value == null) return;
        if (beliefs.observe(key, value, m.getDouble("conf", 0.7), now, from)) {
            ledger.add(now, Type.WORLD_BELIEF_UPDATED, from, null, key + "=" + value);
        }
    }

    /**
     * Merges one scout's chunk observations. Observations are facts about that client's world, so they are accepted from any
     * live agent for a running survey (even for chunks outside its own region); only the dimension has to match.
     */
    private void covered(String from, SwarmMessage m, long now) {
        AgentInfo ag = agents.get(from);
        SurveyBoard b = surveys.get(m.get("sv", ""));
        if (ag == null || ag.lifecycle().isGone() || b == null || b.closed()) return;
        ag.touch(now);
        if (m.get("x") != null) ag.setPosition(m.getDouble("x", 0), ag.y(), m.getDouble("z", 0));
        Map<Integer, Long> masks = new LinkedHashMap<>();
        String raw = m.get("m", "");
        if (!raw.isEmpty()) {
            for (String part : raw.split(",")) {
                int colon = part.indexOf(':');
                if (colon <= 0) continue;
                try {
                    masks.merge(Integer.parseInt(part.substring(0, colon)), Long.parseUnsignedLong(part.substring(colon + 1), 16), (x, y) -> x | y);
                } catch (NumberFormatException ignored) {
                    // a garbled entry is dropped, the rest still counts
                }
            }
        }
        SurveyBoard.MergeResult r = b.merge(from, m.get("dim", ""), masks, now);
        if (r.rejected()) {
            ledger.add(now, Type.SURVEY_REJECTED, from, null, b.id() + ": observation in dimension '" + m.get("dim", "") + "' ignored, survey is " + b.area().dimension());
            return;
        }
        if (ag.hasPosition()) b.metrics().leg(b.legSince(from, ag.x(), ag.z()), r.fresh(), r.duplicate());
        if (r.fresh() > 0 || r.duplicate() > 0) {
            ledger.add(now, Type.SURVEY_COVERAGE, from, null, b.id() + " +" + r.fresh() + " new, " + r.duplicate() + " already seen; "
                    + b.snapshot().observed() + "/" + b.snapshot().total() + " observed");
        }
        for (int region : r.touchedHeld()) {
            Assignment held = surveyRegions.get(b.id() + "/" + region);
            String key = b.id() + "/" + region;
            if (held == null || held.agentId() == null || !held.state().isHeld()) continue;
            if (now - lastUpd.getOrDefault(key, Long.MIN_VALUE / 2) < cfg.surveyUpdMs && b.todo(region) != 0) continue;
            lastUpd.put(key, now);
            outbox.send(held.agentId(), SwarmMessage.of("upd", "a", held.id, "todo", Long.toHexString(b.todo(region))));
        }
        publishCorridorUpdates(b, now);
        checkSurveyComplete(b, now);
    }

    private void publishCorridorUpdates(SurveyBoard b, long now) {
        for (CorridorJob job : corridors.values()) {
            if (!job.surveyId().equals(b.id())) continue;
            CorridorJob.Status s = job.status();
            if (!job.hasNewUnlockState(s)) continue;
            job.markPublished(s);
            if (s.verified() > 0) {
                ledger.add(now, Type.CORRIDOR_UNLOCKED, null, job.builderAssignmentId(),
                        job.id() + " verified " + s.verified() + "/" + s.total() + " (prefix " + s.unlockedPrefix() + ")");
            }
            if (s.hasUnreachable()) {
                ledger.add(now, Type.CORRIDOR_UNREACHABLE, null, job.builderAssignmentId(),
                        job.id() + " unreachable " + s.unreachable() + "/" + s.total() + ": " + job.summarizeUnreachableReasons(s));
            }
            if (job.builderAssignmentId() != null) {
                Assignment ba = assignments.get(job.builderAssignmentId());
                if (ba != null && ba.agentId() != null && ba.state().isHeld()) {
                    SwarmMessage upd = SwarmMessage.of("upd", "a", ba.id, "cor", job.id());
                    String obs = job.encodeVerifiedIndices(s);
                    String unreach = job.encodeUnreachableIndices(s);
                    String reasons = job.summarizeUnreachableReasons(s);
                    if (!obs.isEmpty()) upd.put("obs", obs);
                    if (!unreach.isEmpty()) upd.put("unreach", unreach);
                    if (!reasons.isEmpty()) upd.put("reasons", reasons);
                    outbox.send(ba.agentId(), upd);
                }
            }
            if (s.settled() && job.markSettledLogged()) {
                ledger.add(now, Type.CORRIDOR_COMPLETE, null, job.builderAssignmentId(),
                        job.id() + " settled: verified=" + s.verified() + "/" + s.total()
                                + (s.hasUnreachable() ? ", unreachable=" + s.unreachable() : ""));
            }
        }
    }

    private void checkSurveyComplete(SurveyBoard b, long now) {
        if (!b.done() || !surveysCompleted.add(b.id())) return;
        SurveyBoard.Snapshot s = b.snapshot();
        ledger.add(now, Type.SURVEY_COMPLETE, null, null, b.id() + " observed " + s.observed() + "/" + s.total()
                + (s.unreachable() > 0 ? ", " + s.unreachable() + " unreachable" : "") + "; " + b.metrics().summary());
    }

    /** The message must come from the agent that currently holds the assignment; stale ones are dropped. */
    private Assignment ownedBy(String agent, String assignmentId, long now, String op) {
        Assignment a = assignmentId == null ? null : assignments.get(assignmentId);
        if (a == null || a.state().isTerminal() || !agent.equals(a.agentId())) return null;
        agents.computeIfPresent(agent, (k, v) -> { v.touch(now); return v; });
        return a;
    }

    // ---- time ----

    public synchronized void tick(long now) {
        for (AgentInfo a : new ArrayList<>(agents.values())) {
            if (!a.lifecycle().isGone() && now - a.lastSeenMs() > cfg.heartbeatTimeoutMs) {
                loseAgent(a.id, AgentLifecycle.DISCONNECTED, "heartbeat silent " + (now - a.lastSeenMs()) + "ms", now);
            }
        }
        for (Assignment a : new ArrayList<>(assignments.values())) {
            long held = now - a.stateSinceMs();
            if (a.state() == AssignmentState.ASSIGNED && held > cfg.offerTimeoutMs) {
                // The agent may have taken the offer and only the accept was lost; do not leave it working unowned.
                if (a.agentId() != null) outbox.send(a.agentId(), SwarmMessage.of("cancel", "a", a.id));
                fail(a, FailureDiagnosis.offerTimeout(), now);
            } else if ((a.state() == AssignmentState.ACCEPTED || a.state() == AssignmentState.RUNNING)
                    && now - startOfHold(a) > cfg.runTimeoutMs) {
                if (a.agentId() != null) outbox.send(a.agentId(), SwarmMessage.of("cancel", "a", a.id));
                fail(a, FailureDiagnosis.runTimeout(), now);
            }
        }
        for (SurveyBoard b : new ArrayList<>(surveys.values())) {
            if (b.closed() || b.done()) continue;
            for (int r : b.stale(now, cfg.surveyStallMs)) {
                Assignment a = surveyRegions.get(b.id() + "/" + r);
                if (a == null || !a.state().isHeld()) continue;
                ledger.add(now, Type.SURVEY_CLAIM_EXPIRED, a.agentId(), a.id, b.id() + " region " + r + " claim expired: no new chunk and no movement");
                if (a.agentId() != null) outbox.send(a.agentId(), SwarmMessage.of("cancel", "a", a.id));
                fail(a, FailureDiagnosis.stalled(cfg.surveyStallMs), now);
            }
        }
        for (SpawnProofBoard b : new ArrayList<>(spawnProofs.values())) {
            if (b.closed() || b.done()) continue;
            for (int r : b.stale(now, cfg.spawnProofLeaseMs)) {
                Assignment a = spawnProofRegions.get(b.id() + "/" + r);
                if (a == null || !a.state().isHeld()) continue;
                ledger.add(now, Type.SPAWN_PROOF_LEASE_EXPIRED, a.agentId(), a.id, b.id() + " region " + r + " lease expired: no movement");
                if (a.agentId() != null) outbox.send(a.agentId(), SwarmMessage.of("cancel", "a", a.id));
                fail(a, FailureDiagnosis.stalled(cfg.spawnProofLeaseMs), now);
            }
        }
        schedule(now);
    }

    private final Map<String, Long> heldSince = new LinkedHashMap<>();

    private long startOfHold(Assignment a) { return heldSince.getOrDefault(a.id, a.stateSinceMs()); }

    // ---- failure and recovery ----

    private void loseAgent(String id, AgentLifecycle how, String why, long now) {
        AgentInfo a = agents.get(id);
        if (a == null || a.lifecycle().isGone()) return;
        a.setLifecycle(how);
        ledger.add(now, how == AgentLifecycle.DEAD ? Type.AGENT_DIED : Type.AGENT_DISCONNECTED, id, a.assignmentId(), why);
        if (a.assignmentId() != null) failHeld(a, FailureDiagnosis.agentLost(how), now);
        for (String r : reservations.releaseAll(id)) ledger.add(now, Type.RESOURCE_RELEASED, id, null, r + " (agent gone)");
    }

    private void failHeld(AgentInfo a, FailureDiagnosis d, long now) {
        Assignment as = assignments.get(a.assignmentId());
        if (as != null) fail(as, d, now);
    }

    /** Records the diagnosis, frees the agent and resources, and either requeues or ends the assignment. */
    private void fail(Assignment a, FailureDiagnosis d, long now) {
        String agent = a.agentId();
        SurveyBoard sb = boardOf(a);
        if (sb != null) {
            // The claim ends with the attempt; what the scout already saw stays observed, only the rest is reassigned.
            sb.release(a.objective.survey().region());
            sb.recordFailure(a.objective.survey().region(), agent == null ? "-" : agent, d.kind() + ": " + d.detail());
        }
        SpawnProofBoard spb = spawnProofBoardOf(a);
        if (spb != null) {
            spb.release(a.objective.spawnProof().regionId());
            spb.recordFailure(a.objective.spawnProof().regionId(), agent == null ? "-" : agent, d.kind() + ": " + d.detail(), null);
        }
        if (agent != null) freeAgent(agent, a, now);
        ledger.add(now, Type.TASK_FAILED, agent, a.id, d.kind() + ": " + d.detail());
        ledger.add(now, Type.FAILURE_DIAGNOSED, agent, a.id,
                (d.blameAgent() ? "agent excluded from this work" : "agent not blamed")
                        + (d.restart() ? ", restart from scratch" : ", resume"));
        a.setFailure(d.kind() + ": " + d.detail());
        if (d.blameAgent() && agent != null) a.excluded().add(agent);
        a.release(now);
        if (d.kind() == FailureDiagnosis.Kind.REPORTED && !d.blameAgent()) a.setNotBefore(now + cfg.situationalRetryDelayMs);

        if (a.attempts() >= cfg.maxAttempts) {
            a.move(AssignmentState.FAILED, now);
            ledger.add(now, Type.TASK_FAILED, null, a.id, "gave up after " + a.attempts() + " attempts");
            if (sb != null) giveUpRegion(a, sb, "gave up after " + a.attempts() + " attempts", now);
            if (spb != null) giveUpSpawnProofRegion(a, spb, "gave up after " + a.attempts() + " attempts", now);
            return;
        }
        boolean anyone = false;
        for (AgentInfo x : agents.values()) if (Scheduler.capable(x, a)) { anyone = true; break; }
        if (!anyone && d.blameAgent()) {
            a.move(AssignmentState.FAILED, now);
            ledger.add(now, Type.TASK_FAILED, null, a.id, "no remaining capable agent");
            if (sb != null) giveUpRegion(a, sb, "no capable scout left to try it", now);
            if (spb != null) giveUpSpawnProofRegion(a, spb, "no capable builder left to try it", now);
            return;
        }
        ledger.add(now, Type.TASK_REASSIGNED, agent, a.id, "requeued, " + (anyone ? "candidates remain" : "waiting for an agent"));
    }

    /** Bounded retries are spent: what is still unknown in the region is marked unreachable, with the reason. */
    private void giveUpRegion(Assignment a, SurveyBoard sb, String why, long now) {
        int r = a.objective.survey().region();
        List<String> tries = sb.failures(r);
        String last = tries.isEmpty() ? "no report" : tries.get(tries.size() - 1);
        String reason = last + " (" + why + "; " + tries.size() + " failed tries: " + String.join(" | ", tries) + ")";
        int n = sb.markUnreachable(r, reason);
        ledger.add(now, Type.SURVEY_UNREACHABLE, null, a.id, sb.id() + " region " + r + ": " + n + " chunks unreachable, " + reason);
        publishCorridorUpdates(sb, now);
        checkSurveyComplete(sb, now);
    }

    private void freeAgent(String agentId, Assignment a, long now) {
        AgentInfo ag = agents.get(agentId);
        if (ag != null) {
            ag.setAssignment(null);
            if (a != null && a.id.equals(ag.reportedAssignment())) ag.setReportedAssignment(null);
            if (!ag.lifecycle().isGone()) {
                ag.setLifecycle(AgentLifecycle.READY);
                ag.setReadySince(now);
            }
        }
        for (String r : a.reservations()) reservations.release(r, agentId);
    }

    private void surveyBid(String from, SwarmMessage m, long now) {
        AgentInfo ag = agents.get(from);
        if (ag == null || ag.lifecycle().isGone()) return;
        ag.touch(now);
        if (m.get("x") != null) ag.setPosition(m.getDouble("x", 0), ag.y(), m.getDouble("z", 0));
        SurveyAuction auc = openAuction;
        if (auc == null || !auc.id.equals(m.get("aid")) || !auc.invited.contains(from)) return;
        auc.replied.add(from);
        if ("1".equals(m.get("busy"))) return;
        Map<String, Double> map = auc.bids.computeIfAbsent(from, k -> new LinkedHashMap<>());
        String raw = m.get("b", "");
        if (!raw.isEmpty()) {
            for (String entry : raw.split(",")) {
                String[] parts = entry.split(":");
                if (parts.length < 3) continue;
                try {
                    String key = parts[0] + "/" + Integer.parseInt(parts[1]);
                    double cost = "inf".equalsIgnoreCase(parts[2]) ? Double.POSITIVE_INFINITY : Double.parseDouble(parts[2]);
                    map.put(key, cost);
                } catch (NumberFormatException ignored) {
                    // drop malformed bid entry
                }
            }
        }
    }

    // ---- assignment ----

    private void schedule(long now) {
        if (scheduling) return;
        scheduling = true;
        try {
            List<Assignment> pending = new ArrayList<>();
            for (Assignment a : assignments.values()) if (a.state() == AssignmentState.UNASSIGNED) pending.add(a);
            pending.sort(Comparator.comparingInt((Assignment a) -> -a.priority));
            for (Assignment a : pending) {
                if (a.objective.isSurvey() || a.objective.isSpawnProof()) continue; // matched jointly below
                if (now < a.notBeforeMs()) continue;
                Scheduler.Choice c = Scheduler.choose(agents.values(), a);
                if (c == null) continue;
                AgentInfo ag = c.agent();
                if (!reserveFor(a, ag, now)) continue;
                cancelStaleIfDifferent(ag, a.id);
                ag.setAssignment(a.id);
                ag.setLifecycle(AgentLifecycle.BUSY);
                a.assign(ag.id, now);
                heldSince.put(a.id, now);
                ledger.add(now, Type.TASK_ASSIGNED, ag.id, a.id, c.why());
                if (a.objective.isCorridor()) {
                    SwarmMessage offer = SwarmMessage.of("offer", "a", a.id);
                    a.objective.corridor().writeTo(offer);
                    CorridorJob cj = corridors.get(a.objective.corridor().corridorId());
                    if (cj != null) {
                        CorridorJob.Status cs = cj.status();
                        String obs = cj.encodeVerifiedIndices(cs);
                        String unreach = cj.encodeUnreachableIndices(cs);
                        String reasons = cj.summarizeUnreachableReasons(cs);
                        if (!obs.isEmpty()) offer.put("obs", obs);
                        if (!unreach.isEmpty()) offer.put("unreach", unreach);
                        if (!reasons.isEmpty()) offer.put("reasons", reasons);
                        cj.markPublished(cs);
                    }
                    outbox.send(ag.id, offer);
                } else {
                    outbox.send(ag.id, SwarmMessage.of("offer", "a", a.id, "item", a.objective.item, "n", String.valueOf(a.objective.count)));
                }
            }
            scheduleSpawnProofs(now);
            scheduleSurveys(now);
        } finally {
            scheduling = false;
        }
    }

    /** If a reconnected worker still holds an old unassigned task and we are assigning something else, cancel the old one first. */
    private void cancelStaleIfDifferent(AgentInfo ag, String nextAssignmentId) {
        String prev = ag.reportedAssignment();
        if (prev != null && !prev.equals(nextAssignmentId)) {
            outbox.send(ag.id, SwarmMessage.of("cancel", "a", prev));
            ag.setReportedAssignment(null);
        }
    }

    /**
     * Pairs idle scouts with open regions one best pair at a time: the scout nearest to unobserved ground of a region,
     * less a penalty for sitting beside another scout's region (or via bounded distributed bidding when enabled).
     * Does nothing unless a scout is idle and a region is open, so the cost follows active regions, not time.
     */
    private void scheduleSurveys(long now) {
        long t0 = System.nanoTime();
        closeCoveredRegions(now);
        if (cfg.distributedBidding) {
            scheduleSurveysBidding(now);
        } else {
            scheduleSurveysCentral(now);
        }
        long elapsed = System.nanoTime() - t0;
        for (SurveyBoard b : surveys.values()) {
            if (!b.closed() && !b.done()) b.metrics().recordSchedulerCpuNanos(elapsed);
        }
    }

    private int effectiveRegionPriority(Assignment a, SurveyBoard b, int r) {
        return b.hasPriorityTodo(r) ? Math.max(a.priority, CORRIDOR_REGION_PRIORITY) : Math.min(a.priority, 5);
    }

    private void scheduleSurveysCentral(long now) {
        for (int guard = 0; guard < SurveyGrid.MAX_REGIONS * cfg.maxActiveSurveys; guard++) {
            Assignment bestA = null;
            AgentInfo bestG = null;
            int bestPrio = Integer.MIN_VALUE;
            int bestOrder = Integer.MAX_VALUE;
            double bestCost = Double.POSITIVE_INFINITY;
            for (Assignment a : assignments.values()) {
                if (!a.objective.isSurvey() || a.state() != AssignmentState.UNASSIGNED || now < a.notBeforeMs()) continue;
                SurveyBoard b = boardOf(a);
                if (b == null || b.closed()) continue;
                int r = a.objective.survey().region();
                int prio = effectiveRegionPriority(a, b, r);
                int order = b.hasPriorityTodo(r) ? b.priorityOrder(r) : Integer.MAX_VALUE;
                for (AgentInfo g : agents.values()) {
                    if (!Scheduler.eligible(g, a)) continue;
                    double cost = (g.hasPosition() ? b.distanceToUnknown(r, g.x(), g.z()) : 0) + b.crowding(r, g.id, cfg.surveyCrowdWeight);
                    boolean better = prio > bestPrio
                            || (prio == bestPrio && order < bestOrder)
                            || (prio == bestPrio && order == bestOrder && (cost < bestCost
                            || (cost == bestCost && bestA != null && (g.id.compareTo(bestG.id) < 0 || (g.id.equals(bestG.id) && r < bestA.objective.survey().region())))));
                    if (better) {
                        bestA = a;
                        bestG = g;
                        bestPrio = prio;
                        bestOrder = order;
                        bestCost = cost;
                    }
                }
            }
            if (bestA == null) return;
            SurveyBoard b = boardOf(bestA);
            int r = bestA.objective.survey().region();
            if (!assignSurveyRegion(bestA, bestG, b, r, now, String.format(java.util.Locale.ROOT,
                    "%s region %d: %d chunks left%s, cost %.0f", b.id(), r, Long.bitCount(b.todo(r)),
                    b.hasPriorityTodo(r) ? " [priority=" + Long.bitCount(b.priorityTodo(r)) + "]" : "", bestCost))) {
                return;
            }
        }
    }

    private void scheduleSurveysBidding(long now) {
        // Resolve an in-flight auction once all invited idle scouts replied or the bounded bid window expires.
        if (openAuction != null) {
            boolean allIn = true;
            for (String id : openAuction.invited) {
                AgentInfo g = agents.get(id);
                if (g == null || g.lifecycle() != AgentLifecycle.READY || g.assignmentId() != null) continue;
                if (!openAuction.replied.contains(id)) {
                    allIn = false;
                    break;
                }
            }
            if (!allIn && now < openAuction.deadlineMs) return;
            resolveSurveyAuction(now);
            closeCoveredRegions(now);
        }

        // Open a new bounded auction only if there is at least one eligible (idle scout, open region) pair.
        List<Assignment> openRegions = new ArrayList<>();
        for (Assignment a : assignments.values()) {
            if (!a.objective.isSurvey() || a.state() != AssignmentState.UNASSIGNED || now < a.notBeforeMs()) continue;
            SurveyBoard b = boardOf(a);
            if (b != null && !b.closed() && b.todo(a.objective.survey().region()) != 0) openRegions.add(a);
        }
        if (openRegions.isEmpty()) return;

        List<AgentInfo> idleScouts = new ArrayList<>();
        for (AgentInfo g : agents.values()) {
            if (g.lifecycle() != AgentLifecycle.READY || g.assignmentId() != null) continue;
            for (Assignment a : openRegions) {
                if (Scheduler.eligible(g, a)) {
                    idleScouts.add(g);
                    break;
                }
            }
        }
        if (idleScouts.isEmpty()) return;

        int limit = Math.max(1, cfg.bidCandidateLimit);
        SurveyAuction auc = new SurveyAuction("auc" + nextAuction++, now, now + Math.max(1L, cfg.bidWindowMs));
        for (AgentInfo g : idleScouts) auc.invited.add(g.id);
        openAuction = auc;

        // Track already-suggested regions across scouts in this round so clustered idle scouts get diverse frontier options.
        Set<String> suggested = new LinkedHashSet<>();
        for (AgentInfo g : idleScouts) {
            List<Assignment> eligible = new ArrayList<>();
            for (Assignment a : openRegions) {
                if (Scheduler.eligible(g, a)) eligible.add(a);
            }
            eligible.sort((a1, a2) -> {
                SurveyBoard b1 = boardOf(a1), b2 = boardOf(a2);
                int r1 = a1.objective.survey().region(), r2 = a2.objective.survey().region();
                int pc = Integer.compare(effectiveRegionPriority(a2, b2, r2), effectiveRegionPriority(a1, b1, r1));
                if (pc != 0) return pc;
                int o1 = b1.hasPriorityTodo(r1) ? b1.priorityOrder(r1) : Integer.MAX_VALUE;
                int o2 = b2.hasPriorityTodo(r2) ? b2.priorityOrder(r2) : Integer.MAX_VALUE;
                int oc = Integer.compare(o1, o2);
                if (oc != 0) return oc;
                double d1 = (g.hasPosition() ? b1.distanceToUnknown(r1, g.x(), g.z()) : 0) + b1.crowding(r1, g.id, cfg.surveyCrowdWeight);
                double d2 = (g.hasPosition() ? b2.distanceToUnknown(r2, g.x(), g.z()) : 0) + b2.crowding(r2, g.id, cfg.surveyCrowdWeight);
                int dc = Double.compare(d1, d2);
                return dc != 0 ? dc : Integer.compare(r1, r2);
            });
            List<Assignment> chosen = new ArrayList<>(limit);
            // First pick up to limit/2 closest regions (local frontier), then prefer un-suggested regions for spatial spread.
            int localCap = Math.max(1, limit / 2);
            for (Assignment a : eligible) {
                if (chosen.size() >= localCap) break;
                chosen.add(a);
            }
            for (Assignment a : eligible) {
                if (chosen.size() >= limit) break;
                if (chosen.contains(a)) continue;
                String k = a.objective.survey().surveyId() + "/" + a.objective.survey().region();
                if (!suggested.contains(k)) chosen.add(a);
            }
            for (Assignment a : eligible) {
                if (chosen.size() >= limit) break;
                if (!chosen.contains(a)) chosen.add(a);
            }
            StringBuilder c = new StringBuilder();
            for (Assignment a : chosen) {
                SurveyBoard b = boardOf(a);
                int r = a.objective.survey().region();
                suggested.add(b.id() + "/" + r);
                double[] pt = g.hasPosition() ? b.nearestUnknownPoint(r, g.x(), g.z()) : new double[]{b.grid().centerX(r), b.grid().centerZ(r)};
                if (c.length() > 0) c.append(',');
                c.append(b.id()).append(':').append(r).append(':').append(Math.round(pt[0])).append(':').append(Math.round(pt[1]));
            }
            cancelStaleIfDifferent(g, "");
            outbox.send(g.id, SwarmMessage.of("cfp", "aid", auc.id, "c", c.toString()));
        }

        // On synchronous transports, replies may already have arrived during send().
        if (openAuction == auc) {
            boolean allReplied = true;
            for (String id : auc.invited) {
                if (!auc.replied.contains(id)) {
                    allReplied = false;
                    break;
                }
            }
            if (allReplied) resolveSurveyAuction(now);
        }
    }

    private void resolveSurveyAuction(long now) {
        SurveyAuction auc = openAuction;
        openAuction = null;
        if (auc == null) return;

        for (int guard = 0; guard < auc.invited.size(); guard++) {
            Assignment bestA = null;
            AgentInfo bestG = null;
            int bestPrio = Integer.MIN_VALUE;
            int bestOrder = Integer.MAX_VALUE;
            double bestCost = Double.POSITIVE_INFINITY;
            boolean bestFinite = false;
            for (Assignment a : assignments.values()) {
                if (!a.objective.isSurvey() || a.state() != AssignmentState.UNASSIGNED || now < a.notBeforeMs()) continue;
                SurveyBoard b = boardOf(a);
                if (b == null || b.closed()) continue;
                int r = a.objective.survey().region();
                String key = b.id() + "/" + r;
                int prio = effectiveRegionPriority(a, b, r);
                int order = b.hasPriorityTodo(r) ? b.priorityOrder(r) : Integer.MAX_VALUE;
                for (String id : auc.invited) {
                    AgentInfo g = agents.get(id);
                    if (g == null || !Scheduler.eligible(g, a)) continue;
                    Map<String, Double> agentBids = auc.bids.get(id);
                    if (agentBids == null || !agentBids.containsKey(key)) continue;
                    double rawBid = agentBids.get(key);
                    boolean finite = Double.isFinite(rawBid);
                    double cost = finite
                            ? rawBid + b.crowding(r, g.id, cfg.surveyCrowdWeight)
                            : (g.hasPosition() ? b.distanceToUnknown(r, g.x(), g.z()) : 0) + b.crowding(r, g.id, cfg.surveyCrowdWeight);
                    boolean better = prio > bestPrio
                            || (prio == bestPrio && order < bestOrder)
                            || (prio == bestPrio && order == bestOrder && (finite && !bestFinite))
                            || (prio == bestPrio && order == bestOrder && finite == bestFinite && (cost < bestCost
                            || (cost == bestCost && bestA != null && (g.id.compareTo(bestG.id) < 0 || (g.id.equals(bestG.id) && r < bestA.objective.survey().region())))));
                    if (better) {
                        bestA = a;
                        bestG = g;
                        bestPrio = prio;
                        bestOrder = order;
                        bestCost = cost;
                        bestFinite = finite;
                    }
                }
            }
            if (bestA == null) break;
            SurveyBoard b = boardOf(bestA);
            int r = bestA.objective.survey().region();
            if (!assignSurveyRegion(bestA, bestG, b, r, now, String.format(java.util.Locale.ROOT,
                    "%s region %d: %d chunks left, bid %.0f (%s)", b.id(), r, Long.bitCount(b.todo(r)), bestCost, auc.id))) {
                break;
            }
        }
    }

    private boolean assignSurveyRegion(Assignment bestA, AgentInfo bestG, SurveyBoard b, int r, long now, String detail) {
        if (!b.claim(r, bestG.id, now)) return false; // cannot happen for an unassigned region with work left; never spin
        cancelStaleIfDifferent(bestG, bestA.id);
        long waitSince = Math.max(bestA.stateSinceMs(), bestG.readySinceMs());
        b.metrics().recordAssignmentLatency(Math.max(0L, now - waitSince));
        bestG.setAssignment(bestA.id);
        bestG.setLifecycle(AgentLifecycle.BUSY);
        bestA.assign(bestG.id, now);
        heldSince.put(bestA.id, now);
        ledger.add(now, Type.TASK_ASSIGNED, bestG.id, bestA.id, detail);
        SwarmMessage offer = SwarmMessage.of("offer", "a", bestA.id);
        bestA.objective.survey().withTodoAndPriority(b.todo(r), b.priorityTodo(r)).writeTo(offer); // only what is still unknown, plus corridor priority mask
        outbox.send(bestG.id, offer);
        return true;
    }

    private void handleSpawnProofResult(String id, Assignment a, SpawnProofBoard spb, String status, SwarmMessage m, long now) {
        SpawnProofTask task = a.objective.spawnProof();
        int r = task.regionId();
        SpawnProofRegionReport rep = SpawnProofRegionReport.fromEvidenceMap(m.fields(), task.regionBox());
        if (rep != null && !rep.dimension().isEmpty() && !spb.dimension().equals(rep.dimension())) {
            ledger.add(now, Type.SPAWN_PROOF_REJECTED, id, a.id,
                    spb.id() + " region " + r + ": wrong dimension '" + rep.dimension() + "', expected " + spb.dimension());
            fail(a, FailureDiagnosis.unverified("wrong dimension " + rep.dimension()), now);
            return;
        }
        if (status.equals("SUCCEEDED")) {
            if (rep == null || !rep.settled() || rep.torchesOutsideBox() > 0 || rep.protectedBreakAttempts() > 0) {
                String why = rep == null ? "missing spawn-proof evidence"
                        : !rep.settled() ? "light not settled"
                        : rep.torchesOutsideBox() > 0 ? "placed " + rep.torchesOutsideBox() + " torch(es) outside selection"
                        : "protected break attempt";
                ledger.add(now, Type.TASK_UNVERIFIED, id, a.id, spb.id() + " region " + r + ": " + why);
                spb.recordPartialReport(r, rep);
                fail(a, FailureDiagnosis.unverified(why), now);
                return;
            }
            if (rep.remainingEligible() == 0 && rep.unknown() == 0) {
                freeAgent(id, a, now);
                spb.recordVerified(r, id, rep, now);
                a.setProgress(100);
                a.move(AssignmentState.SUCCEEDED, now);
                ledger.add(now, Type.SPAWN_PROOF_REGION_VERIFIED, id, a.id,
                        spb.id() + " region " + r + " verified: safe=" + rep.verifiedSafe()
                                + " unres=" + rep.unresolvedUnreachable() + " torches=" + rep.torchesPlaced());
                releaseAwaitingPeerAndRequeue(spb, now);
                checkSpawnProofComplete(spb, now);
                return;
            }
            if (!spb.offeredFallback(r) && rep.unknown() == 0 && rep.remainingEligible() > 0) {
                // Phase 1 across a cross-seam split: this bot placed its planned torches and settled light;
                // remaining dark cells near the seam wait for peer sub-regions to finish placing before re-verification.
                freeAgent(id, a, now);
                spb.recordAwaitingPeer(r, id, rep, now);
                a.setProgress(90);
                a.move(AssignmentState.SUCCEEDED, now);
                ledger.add(now, Type.SPAWN_PROOF_AWAITING_PEER, id, a.id,
                        spb.id() + " region " + r + " awaiting peer light (" + rep.remainingEligible() + " dark cell(s))");
                releaseAwaitingPeerAndRequeue(spb, now);
                return;
            }
            String why = "region " + r + " still has remaining=" + rep.remainingEligible() + " unknown=" + rep.unknown();
            ledger.add(now, Type.TASK_UNVERIFIED, id, a.id, spb.id() + " " + why);
            spb.recordPartialReport(r, rep);
            fail(a, FailureDiagnosis.unverified(why), now);
            return;
        }
        String reason = status.equals("CANCELLED") ? "CANCELLED_BY_AGENT" : m.get("reason", "FAILED");
        spb.recordPartialReport(r, rep);
        if ("OUT_OF_TORCHES".equals(reason) || (rep != null && rep.outOfTorches())) {
            AgentInfo ag = agents.get(id);
            if (ag != null) ag.setTorches(0);
        }
        fail(a, FailureDiagnosis.reported(reason), now);
    }

    private void releaseAwaitingPeerAndRequeue(SpawnProofBoard spb, long now) {
        if (spb.closed()) return;
        for (int r : spb.releaseAwaitingPeer()) {
            SpawnProofTask followUp = spb.taskFor(r);
            Assignment fa = create(Objective.spawnProof(followUp), 6, EnumSet.of(Capability.CAN_BUILD));
            SpawnProofBox rb = spb.regionBox(r);
            fa.target(rb.centerX(), rb.centerY(), rb.centerZ());
            spawnProofRegions.put(spb.id() + "/" + r, fa);
            enqueue(fa, now);
        }
    }

    private void giveUpSpawnProofRegion(Assignment a, SpawnProofBoard spb, String why, long now) {
        int r = a.objective.spawnProof().regionId();
        List<String> tries = spb.failures(r);
        String last = tries.isEmpty() ? "no report" : tries.get(tries.size() - 1);
        String reason = last + " (" + why + ")";
        spb.markIncomplete(r, reason, now);
        ledger.add(now, Type.SPAWN_PROOF_INCOMPLETE, null, a.id, spb.id() + " region " + r + " incomplete: " + reason);
        releaseAwaitingPeerAndRequeue(spb, now);
        checkSpawnProofComplete(spb, now);
    }

    private void checkSpawnProofComplete(SpawnProofBoard spb, long now) {
        if (!spb.done() || !spawnProofsCompleted.add(spb.id())) return;
        SpawnProofMergedReport rep = spb.mergedReport(now);
        ledger.add(now, Type.SPAWN_PROOF_COMPLETE, null, null,
                spb.id() + " complete: regions=" + rep.verifiedRegions() + "/" + rep.totalRegions()
                        + " safe=" + rep.verifiedSafe() + " rem=" + rep.remainingEligible()
                        + " unres=" + rep.unresolvedUnreachable() + " torches=" + rep.torchesPlaced());
    }

    /**
     * Pairs idle capable builders with open spawn-proof sub-regions by nearest distance, respecting leases and
     * skipping bots known to have 0 torches when a sub-region still needs torches placed.
     */
    private void scheduleSpawnProofs(long now) {
        for (int guard = 0; guard < SpawnProofPartitioner.MAX_PARTS * cfg.maxActiveSpawnProofs; guard++) {
            Assignment bestA = null;
            AgentInfo bestG = null;
            double bestCost = Double.POSITIVE_INFINITY;
            for (Assignment a : assignments.values()) {
                if (!a.objective.isSpawnProof() || a.state() != AssignmentState.UNASSIGNED || now < a.notBeforeMs()) continue;
                SpawnProofBoard b = spawnProofBoardOf(a);
                if (b == null || b.closed()) continue;
                int r = a.objective.spawnProof().regionId();
                if (b.state(r) != SpawnProofBoard.RegionState.OPEN) continue;
                SpawnProofTask currentTask = b.taskFor(r);
                boolean needsTorches = !currentTask.verifyOnly()
                        && (currentTask.plannedTorchesXYZ() == null || currentTask.plannedTorchCount() > 0);
                for (AgentInfo g : agents.values()) {
                    if (!Scheduler.eligible(g, a)) continue;
                    if (needsTorches && g.torches() == 0) continue;
                    double cost = g.hasPosition() ? b.distanceToRegion(r, g.x(), g.y(), g.z()) : 0.0;
                    if (bestA == null || cost < bestCost
                            || (cost == bestCost && (g.id.compareTo(bestG.id) < 0
                            || (g.id.equals(bestG.id) && r < bestA.objective.spawnProof().regionId())))) {
                        bestA = a;
                        bestG = g;
                        bestCost = cost;
                    }
                }
            }
            if (bestA == null) return;
            SpawnProofBoard b = spawnProofBoardOf(bestA);
            int r = bestA.objective.spawnProof().regionId();
            if (!b.claim(r, bestG.id, now)) return;
            cancelStaleIfDifferent(bestG, bestA.id);
            bestG.setAssignment(bestA.id);
            bestG.setLifecycle(AgentLifecycle.BUSY);
            bestA.assign(bestG.id, now);
            heldSince.put(bestA.id, now);
            SpawnProofTask offerTask = b.taskFor(r);
            b.setOfferedFallback(r, offerTask.allowLocalFallback());
            ledger.add(now, Type.TASK_ASSIGNED, bestG.id, bestA.id,
                    String.format(java.util.Locale.ROOT, "%s region %d %s dist=%.1f fb=%s",
                            b.id(), r, b.regionBox(r).describe(), bestCost, offerTask.allowLocalFallback()));
            SwarmMessage offer = SwarmMessage.of("offer", "a", bestA.id);
            offerTask.writeTo(offer);
            outbox.send(bestG.id, offer);
        }
    }

    /** An open region that other scouts already saw in full needs no visit. */
    private void closeCoveredRegions(long now) {
        for (Assignment a : assignments.values()) {
            if (!a.objective.isSurvey() || a.state() != AssignmentState.UNASSIGNED) continue;
            SurveyBoard b = boardOf(a);
            if (b == null || b.closed()) continue;
            int r = a.objective.survey().region();
            if (b.todo(r) == 0 && b.state(r) == SurveyBoard.RegionState.OBSERVED) {
                a.setProgress(100);
                a.move(AssignmentState.SUCCEEDED, now);
                ledger.add(now, Type.TASK_SUCCEEDED, null, a.id, "region " + r + " already fully observed by other scouts");
                checkSurveyComplete(b, now);
            }
        }
    }

    private boolean reserveFor(Assignment a, AgentInfo ag, long now) {
        List<String> taken = new ArrayList<>();
        for (String r : a.reservations()) {
            if (!reservations.reserve(r, ag.id, a.objective.describe())) {
                ledger.add(now, Type.RESOURCE_CONTENDED, ag.id, a.id, r + " held by " + reservations.holder(r));
                for (String t : taken) reservations.release(t, ag.id);
                return false;
            }
            taken.add(r);
            ledger.add(now, Type.RESOURCE_RESERVED, ag.id, a.id, r);
        }
        return true;
    }

    /** One line per agent and assignment, for @swarm status. */
    public synchronized List<String> status() {
        List<String> out = new ArrayList<>();
        for (AgentInfo a : agents.values()) out.add("agent " + a);
        for (SurveyBoard b : surveys.values()) {
            SurveyBoard.Snapshot s = b.snapshot();
            out.add("survey " + b.id() + " " + b.area() + ": observed " + s.observed() + " claimed " + s.claimed() + " unknown " + s.unknown()
                    + " unreachable " + s.unreachable() + (b.closed() ? " [stopped]" : b.done() ? " [complete]" : "") + " (@swarm survey status " + b.id() + ")");
        }
        for (CorridorJob c : corridors.values()) {
            CorridorJob.Status s = c.status();
            out.add("corridor " + c.id() + " (" + c.footprint().label() + ", " + c.surveyId() + "): verified " + s.verified() + "/" + s.total()
                    + " prefix " + s.unlockedPrefix() + " unreachable " + s.unreachable()
                    + (s.fullyVerified() ? " [unlocked]" : s.settled() ? " [settled-partial]" : "")
                    + " (@swarm corridor status " + c.id() + ")");
        }
        long now = System.currentTimeMillis();
        for (SpawnProofBoard sp : spawnProofs.values()) {
            SpawnProofMergedReport r = sp.mergedReport(now);
            out.add("spawnproof " + sp.id() + " " + sp.baseBox().describe() + ": regions " + r.verifiedRegions() + "/" + r.totalRegions()
                    + " safe=" + r.verifiedSafe() + " rem=" + r.remainingEligible() + " unres=" + r.unresolvedUnreachable()
                    + " torches=" + r.torchesPlaced()
                    + (sp.closed() ? " [stopped]" : sp.done() ? " [complete]" : "")
                    + " (@swarm spawnproof report " + sp.id() + ")");
        }
        for (Assignment a : assignments.values()) {
            if (a.objective.isSurvey() || a.objective.isSpawnProof()) continue; // one line per job above, not one per region
            out.add("task " + a + (a.failure().isEmpty() ? "" : " last failure: " + a.failure())
                    + " attempts=" + a.attempts() + " progress=" + a.progress() + "%");
        }
        for (ReservationTable.Claim c : reservations.all()) out.add("reserved " + c.resource() + " by " + c.owner() + " for " + c.purpose());
        return out;
    }
}

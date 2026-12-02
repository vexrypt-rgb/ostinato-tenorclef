package adris.altoclef.swarm.spawnproof;

import adris.altoclef.swarm.AssignmentExecutor;
import adris.altoclef.swarm.Objective;

import java.util.Map;

/**
 * Pure-Java worker-side driver for {@link Objective.Kind#SPAWN_PROOF} (parallels {@code SurveyScout} and
 * {@code CorridorBuilder}). Owns zero Minecraft classes; interacts with the world strictly through {@link Port}.
 * <p>
 * Workflow per leased sub-region:
 * <ol>
 *   <li>Check dimension matches the task.</li>
 *   <li>Approach the sub-region if farther than {@link #APPROACH_MARGIN} blocks away so client chunks are loaded and
 *       Ostinato's reach flood starts inside/adjacent to the sub-region.</li>
 *   <li>Start Ostinato's bounded {@code lightRegion} (which places torches strictly inside {@code regionBox}, waits
 *       for client block light to settle, and rereads real client block light).</li>
 *   <li>Emit exact settled verification evidence (never assuming success without a settled reread).</li>
 * </ol>
 */
public final class SpawnProofWorkerDriver {

    public static final double APPROACH_MARGIN = 6.0;
    public static final long APPROACH_TIMEOUT_MS = 60_000L;

    public interface Port {
        String dimension();
        double[] position();
        int torchCount();
        void goTo(double x, double y, double z);
        boolean moving();
        void stopMoving();
        /** Starts Ostinato's bounded spawn-proof run; returns null on accepted start, or an error string on refusal. */
        String startLightRegion(SpawnProofBox box, int[] plannedTorchesXYZ, boolean allowLocalFallback);
        boolean lightRegionRunning();
        /** Structured result snapshot once {@link #lightRegionRunning()} becomes false. */
        SpawnProofRegionReport lastResult(double travelBlocks);
        void cancelLightRegion();
        long nowMs();
    }

    private enum Phase { IDLE, APPROACHING, LIGHTING, DONE }

    private final Port port;
    private SpawnProofTask task;
    private Phase phase = Phase.IDLE;
    private long approachStartMs;
    private boolean approachSent;
    private double[] lastPos;
    private double travelBlocks;

    public SpawnProofWorkerDriver(Port port) {
        this.port = port;
    }

    public void start(Objective objective) {
        if (objective == null || !objective.isSpawnProof()) {
            throw new IllegalArgumentException("spawn-proof objective required");
        }
        this.task = objective.spawnProof();
        this.phase = Phase.APPROACHING;
        this.approachStartMs = port.nowMs();
        this.approachSent = false;
        this.lastPos = port.position();
        this.travelBlocks = 0.0;
    }

    public String dimension() {
        return port.dimension();
    }

    public int torchCount() {
        return port.torchCount();
    }

    public AssignmentExecutor.Status poll() {
        if (task == null || phase == Phase.IDLE) {
            return AssignmentExecutor.Status.idle();
        }
        trackTravel();

        String dim = port.dimension();
        if (dim != null && !dim.isEmpty() && !dim.equals(task.dimension())) {
            cancel();
            return AssignmentExecutor.Status.failed("WRONG_DIMENSION:" + dim, Map.of("dim", dim));
        }

        if (phase == Phase.APPROACHING) {
            double[] pos = port.position();
            double dist = pos == null ? 0.0 : task.regionBox().distanceTo(pos[0], pos[1], pos[2]);
            if (dist <= APPROACH_MARGIN) {
                port.stopMoving();
                return startLighting();
            }
            if (port.nowMs() - approachStartMs > APPROACH_TIMEOUT_MS) {
                port.stopMoving();
                phase = Phase.DONE;
                return AssignmentExecutor.Status.failed("APPROACH_TIMEOUT", Map.of("dim", task.dimension()));
            }
            if (!approachSent || !port.moving()) {
                double[] target = approachTarget(task);
                port.goTo(target[0], target[1], target[2]);
                approachSent = true;
            }
            return AssignmentExecutor.Status.running(10);
        }

        if (phase == Phase.LIGHTING) {
            if (port.lightRegionRunning()) {
                return AssignmentExecutor.Status.running(50);
            }
            phase = Phase.DONE;
            SpawnProofRegionReport rep = port.lastResult(travelBlocks);
            if (rep == null) {
                return AssignmentExecutor.Status.failed("NO_REPORT", Map.of("dim", task.dimension()));
            }
            Map<String, String> ev = rep.toEvidenceMap();
            if (!rep.settled()) {
                return AssignmentExecutor.Status.failed("LIGHT_UNSETTLED", ev);
            }
            if (rep.torchesOutsideBox() > 0) {
                return AssignmentExecutor.Status.failed("OUTSIDE_SELECTION", ev);
            }
            if (rep.protectedBreakAttempts() > 0) {
                return AssignmentExecutor.Status.failed("PROTECTED_BREAK", ev);
            }
            if (rep.remainingEligible() == 0 && rep.unknown() == 0) {
                return AssignmentExecutor.Status.succeeded(ev);
            }
            if (rep.outOfTorches() && rep.remainingEligible() > 0) {
                return AssignmentExecutor.Status.failed("OUT_OF_TORCHES", ev);
            }
            // Phase 1 across a cross-seam split: our planned torches are placed & settled; any remaining dark cells
            // may be awaiting a peer's boundary torch, so report the exact settled evidence to the leader.
            if (!task.allowLocalFallback() && rep.unknown() == 0) {
                return AssignmentExecutor.Status.succeeded(ev);
            }
            return AssignmentExecutor.Status.failed(
                    "INCOMPLETE:rem=" + rep.remainingEligible() + ",unk=" + rep.unknown(), ev);
        }

        return AssignmentExecutor.Status.idle();
    }

    private AssignmentExecutor.Status startLighting() {
        int[] plan = task.verifyOnly() ? new int[0] : task.plannedTorchesXYZ();
        // If we clearly need torches to place and have 0 torches right now, report OUT_OF_TORCHES immediately so
        // the coordinator reassigns this sub-region to a bot with torches instead of wasting time.
        if (!task.verifyOnly() && plan != null && plan.length >= 3 && port.torchCount() == 0) {
            // Still let Ostinato run if the torches might already be in the world (e.g. after a peer disconnected).
            // Ostinato's lightRegion checks isTorch(p) and only sets outOfTorches when unplaced torches remain!
        }
        String err = port.startLightRegion(task.regionBox(), plan, task.allowLocalFallback());
        if (err != null && !err.isEmpty()) {
            phase = Phase.DONE;
            return AssignmentExecutor.Status.failed("START_REFUSED:" + err, Map.of("dim", task.dimension()));
        }
        phase = Phase.LIGHTING;
        return AssignmentExecutor.Status.running(25);
    }

    public void cancel() {
        port.stopMoving();
        port.cancelLightRegion();
        phase = Phase.IDLE;
        task = null;
    }

    private void trackTravel() {
        double[] p = port.position();
        if (p != null && lastPos != null) {
            double d = Math.hypot(p[0] - lastPos[0], p[2] - lastPos[2]);
            if (d > 0.0 && d < 64.0) {
                travelBlocks += d;
            }
        }
        if (p != null) {
            lastPos = p;
        }
    }

    private static double[] approachTarget(SpawnProofTask t) {
        int[] pt = t.plannedTorchesXYZ();
        if (pt != null && pt.length >= 3) {
            return new double[]{pt[0] + 0.5, pt[1], pt[2] + 0.5};
        }
        SpawnProofBox b = t.regionBox();
        return new double[]{b.centerX(), b.minY() + 1.0, b.centerZ()};
    }
}

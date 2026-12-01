/*
 * Ostinato: new file (predictive physics engine). Not part of upstream Baritone.
 */
package baritone.physics.mc;

import baritone.api.physics.PhysicsTelemetry;
import baritone.api.physics.PredictionRequest;
import baritone.api.physics.PredictionResult;
import baritone.api.physics.PredictionTicket;
import baritone.physics.PhysicsStats;
import baritone.physics.PredictionCache;
import baritone.physics.PredictionScheduler;
import baritone.physics.Terrain;
import net.minecraft.world.level.Level;

/**
 * Ostinato: the engine without its host. One per bot: its own section copies, result cache, scheduler (and worker,
 * started on the first submit) and telemetry. The host decides which thread is the game thread and which level is the
 * world, and forwards ticks and world changes; {@link PredictivePhysics} is the client's host, the headless bot has
 * its own. Every method but {@link #telemetry} is for the host's game thread.
 */
public final class PhysicsEngine {
    private final PhysicsStats stats = new PhysicsStats();
    private final PredictionCache cache = new PredictionCache(PredictivePhysics.RESULTS);
    private final PredictionScheduler scheduler = new PredictionScheduler(PredictivePhysics.QUEUE, cache, stats);
    private final TerrainCapture capture = new TerrainCapture(stats);
    private final int[] box = new int[6];
    private long tick, spentThisTick;

    /** Answer now against a snapshot of {@code level}. */
    public PredictionResult predict(PredictionRequest r, Level level) {
        long t0 = System.nanoTime();
        try {
            return scheduler.predict(r, snapshot(r, level));
        } finally {
            spent(t0);
        }
    }

    /** Copy what the request can reach now and queue it on the worker. */
    public PredictionTicket submit(PredictionRequest r, Level level) {
        long t0 = System.nanoTime();
        try {
            scheduler.start();
            return scheduler.submit(r, snapshot(r, level));
        } finally {
            spent(t0);
        }
    }

    /** A ticket already answered (a refusal). */
    public PredictionTicket done(PredictionRequest r, PredictionResult result) {
        return scheduler.done(r, result);
    }

    public PhysicsTelemetry telemetry() {
        return scheduler.telemetry();
    }

    /** Captures that stopped copying at their request's deadline (Presto v4 budget). */
    public long captureCuts() {
        return stats.captureCuts.sum();
    }

    /** Section copies currently kept. */
    public int retainedSections() {
        return capture.retained();
    }

    /** Start of a game tick: section ages advance, and the last tick's main-thread time is recorded. */
    public void tick() {
        tick++;
        if (spentThisTick > 0) {
            stats.tick.recordNanos(spentThisTick);
            spentThisTick = 0;
        }
    }

    public void blockChanged(int x, int y, int z) {
        capture.blockChanged(x, y, z);
    }

    public void chunkChanged(Level level, int cx, int cz) {
        capture.chunkChanged(level, cx, cz);
    }

    /** The world was replaced or left: nothing copied or answered for it is current, and the worker stops. */
    public void worldChanged() {
        capture.clear();
        cache.clear();
        scheduler.stop();
    }

    /** IPredictivePhysics.capture's body read, for a host outside this package (it checks the type first). */
    public static baritone.api.physics.BodyState capture(net.minecraft.world.entity.Entity entity, boolean local,
                                                         baritone.api.utils.IHealthEstimator health) {
        if (!BodyCapture.supported(entity)) throw new IllegalArgumentException("no body type for " + entity.getType());
        return BodyCapture.read(entity, local, health);
    }

    private void spent(long t0) {
        long dt = System.nanoTime() - t0;
        stats.mainThreadNanos.add(dt);
        spentThisTick += dt;
    }

    private Terrain snapshot(PredictionRequest r, Level level) {
        double ox, oy, oz;
        if (r.subject != null) {
            ox = r.subject.x;
            oy = r.subject.y;
            oz = r.subject.z;
        } else {
            ox = r.ex;
            oy = r.ey;
            oz = r.ez;
        }
        PredictivePhysics.region(r, box);
        return capture.capture(level, tick, box[0], box[1], box[2], box[3], box[4], box[5], ox, oy, oz,
                r.subject == null ? -1 : r.subject.entityId, r.deadlineNanos);
    }
}

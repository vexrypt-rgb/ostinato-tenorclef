/*
 * Ostinato: the predictive physics engine on a headless bot.
 */
package baritone.headless;

import baritone.api.physics.BodyState;
import baritone.api.physics.IPredictivePhysics;
import baritone.api.physics.PhysicsTelemetry;
import baritone.api.physics.PredictionRequest;
import baritone.api.physics.PredictionResult;
import baritone.api.physics.PredictionTicket;
import baritone.api.utils.IHealthEstimator;
import baritone.physics.PredictorWarmUp;
import baritone.physics.mc.PhysicsEngine;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Supplier;

/**
 * Ostinato: the client's {@link baritone.physics.mc.PredictivePhysics}, hosted by a headless bot. The engine is the
 * same {@link PhysicsEngine} (section capture, predictor, cache, scheduler); what the client gets from Minecraft this
 * host gets from the bot:
 * <ul>
 *     <li>the game thread is whichever thread is running this bot's tick ({@link #tick} records it): a request from
 *     any other thread is refused NOT_MAIN_THREAD, as the client refuses one off the render thread;</li>
 *     <li>the world is the bot's {@link HeadlessLevel}, whose chunk views ({@link HeadlessLevel#getChunk}) the
 *     capture copies sections from, with the entity mirror's bodies as obstacles;</li>
 *     <li>block and column changes come from the chunk store, on whatever thread wrote them, and are applied at the
 *     next tick (the client gets them as events on its own thread).</li>
 * </ul>
 * One per bot; nothing here is shared between bots but the predictor's one-time warm-up.
 */
public final class HeadlessPredictivePhysics implements IPredictivePhysics, HeadlessChunkStore.ChangeListener {

    private final PhysicsEngine engine = new PhysicsEngine();
    private final Supplier<Level> level;
    private final Supplier<Entity> self;
    private final IHealthEstimator health;
    /** Changes past this many before a tick (a bot that stopped ticking, a whole region reloading) drop everything. */
    static final int MAX_PENDING = 4096;

    private final ConcurrentLinkedQueue<long[]> changes = new ConcurrentLinkedQueue<>();
    private final java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger();
    private volatile Thread owner;
    private volatile boolean cleared;

    public HeadlessPredictivePhysics(Supplier<Level> level, Supplier<Entity> self, IHealthEstimator health) {
        this.level = level;
        this.self = self;
        this.health = health;
    }

    /** Start of the bot's tick, on its tick thread: the changes since the last one, then the engine's tick. */
    public void tick() {
        owner = Thread.currentThread();
        if (cleared) {
            changes.clear();
            pending.set(0);
            cleared = false;
            engine.worldChanged();
        }
        Level world = level.get();
        long[] c;
        while ((c = changes.poll()) != null) {
            pending.decrementAndGet();
            if (c.length == 3) {
                engine.blockChanged((int) c[0], (int) c[1], (int) c[2]);
            } else if (world != null) {
                engine.chunkChanged(world, (int) c[0], (int) c[1]);
            }
        }
        engine.tick();
    }

    @Override
    public PredictionResult predict(PredictionRequest r) {
        PredictionResult refused = refuse(r);
        if (refused != null) return refused;
        return engine.predict(r, level.get());
    }

    @Override
    public PredictionTicket submit(PredictionRequest r) {
        PredictionResult refused = refuse(r);
        if (refused != null) return engine.done(r, refused);
        return engine.submit(r, level.get());
    }

    @Override
    public BodyState capture(Entity entity) {
        if (Thread.currentThread() != owner) throw new IllegalStateException("capture off the bot's tick thread");
        return PhysicsEngine.capture(entity, entity == self.get(), health);
    }

    @Override
    public boolean warmUp() {
        PredictorWarmUp.start();
        return PredictorWarmUp.done();
    }

    @Override
    public PhysicsTelemetry telemetry() {
        return engine.telemetry();
    }

    /** The host is gone: drop the copies and stop the worker. */
    public void close() {
        changes.clear();
        pending.set(0);
        engine.worldChanged();
    }

    public long captureCuts() {
        return engine.captureCuts();
    }

    public int retainedSections() {
        return engine.retainedSections();
    }

    private PredictionResult refuse(PredictionRequest r) {
        if (Thread.currentThread() != owner) {
            return PredictionResult.failed(PredictionResult.Status.FAILED, PredictionResult.Failure.NOT_MAIN_THREAD, r.fidelity, 0);
        }
        if (level.get() == null) {
            return PredictionResult.failed(PredictionResult.Status.FAILED, PredictionResult.Failure.NO_WORLD, r.fidelity, 0);
        }
        return null;
    }

    // ------------------------------------------------------------------ HeadlessChunkStore.ChangeListener

    @Override
    public void blockChanged(int x, int y, int z) {
        note(new long[]{x, y, z});
    }

    @Override
    public void columnChanged(int cx, int cz) {
        note(new long[]{cx, cz});
    }

    /** Queue a change; past {@link #MAX_PENDING} the next tick drops every copy instead (the queue stays bounded). */
    private void note(long[] change) {
        if (cleared) return;
        if (pending.incrementAndGet() > MAX_PENDING) {
            cleared = true;
            return;
        }
        changes.add(change);
    }

    int pendingChanges() {
        return pending.get();
    }

    @Override
    public void cleared() {
        cleared = true;
    }
}

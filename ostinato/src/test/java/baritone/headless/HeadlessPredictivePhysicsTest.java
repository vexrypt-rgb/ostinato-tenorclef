/*
 * Ostinato: the predictive physics engine hosted by a headless bot: thread confinement, world changes, teardown.
 */
package baritone.headless;

import baritone.api.physics.BodyState;
import baritone.api.physics.PredictionRequest;
import baritone.api.physics.PredictionResult;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class HeadlessPredictivePhysicsTest {

    @BeforeClass
    public static void bootstrap() {
        PlayerSimVanillaDiffTest.bootstrap();
    }

    private static PredictionRequest fall(BodyState body) {
        return PredictionRequest.fall(body, 40).fidelity(PredictionRequest.Fidelity.SCREENING).consumer("test").build();
    }

    /** As the client refuses a request off the render thread: only the thread ticking this bot may ask. */
    @Test
    public void refusesOffTheTickThread() throws Exception {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPlayer self = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Self"));
        self.setId(7);
        self.setPos(0.5, -55, 0.5);
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> self, null);
        BodyState body = BodyState.builder(BodyState.Type.PLAYER).pos(0.5, -55, 0.5).build();
        PredictionResult before = ppe.predict(fall(body));
        assertEquals("no tick yet: no game thread", PredictionResult.Failure.NOT_MAIN_THREAD, before.failure);
        ppe.tick();
        assertTrue(ppe.predict(fall(body)).ok());
        AtomicReference<PredictionResult> other = new AtomicReference<>();
        Thread t = new Thread(() -> other.set(ppe.predict(fall(body))));
        t.start();
        t.join();
        assertEquals(PredictionResult.Failure.NOT_MAIN_THREAD, other.get().failure);
        ppe.close();
    }

    @Test
    public void noWorldIsRefused() {
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> null, () -> null, null);
        ppe.tick();
        BodyState body = BodyState.builder(BodyState.Type.PLAYER).pos(0.5, -55, 0.5).build();
        assertEquals(PredictionResult.Failure.NO_WORLD, ppe.predict(fall(body)).failure);
    }

    /**
     * A block written to the store (a server BlockUpdate, a predicted placement) reaches the next prediction: the
     * store tells the host, the host drops the section copy at its next tick.
     */
    @Test
    public void storeWritesReachTheNextPrediction() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPlayer self = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Self"));
        self.setId(7);
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> self, null);
        store.setChangeListener(ppe);
        ppe.tick();
        BodyState body = BodyState.builder(BodyState.Type.PLAYER).pos(0.5, -55, 0.5).build();
        PredictionResult onFloor = ppe.predict(fall(body));
        assertTrue(onFloor.ok());
        assertNotNull(onFloor.landing);
        assertEquals(-60.0, onFloor.landing.y, 1e-9);

        store.setBlockState(new BlockPos(0, -58, 0), Blocks.STONE.defaultBlockState());
        ppe.tick();
        PredictionResult onPillar = ppe.predict(fall(body));
        assertNotNull(onPillar.landing);
        assertEquals("lands on the new block", -57.0, onPillar.landing.y, 1e-9);

        store.setChangeListener(null);
        ppe.close();
        assertEquals(0, ppe.retainedSections());
    }

    /** A bot that stops ticking cannot grow the change queue past its bound; the next tick starts from fresh copies. */
    @Test
    public void changeQueueIsBounded() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> null, null);
        store.setChangeListener(ppe);
        ppe.tick();
        BodyState body = BodyState.builder(BodyState.Type.PLAYER).pos(0.5, -55, 0.5).build();
        ppe.predict(fall(body));
        for (int i = 0; i < HeadlessPredictivePhysics.MAX_PENDING * 3; i++) {
            store.setBlockState(new BlockPos(20, -60, (i % 50) - 25), (i & 1) == 0 ? Blocks.STONE.defaultBlockState() : Blocks.AIR.defaultBlockState());
        }
        assertTrue(ppe.pendingChanges() <= HeadlessPredictivePhysics.MAX_PENDING + 1);
        store.setBlockState(new BlockPos(0, -58, 0), Blocks.STONE.defaultBlockState());
        ppe.tick();
        assertEquals(0, ppe.pendingChanges());
        assertEquals("the overflow dropped the old copy too", -57.0, ppe.predict(fall(body)).landing.y, 1e-9);
        ppe.close();
    }

    /** Per-bot isolation: two bots' engines keep their own copies, caches and telemetry. */
    @Test
    public void twoBotsShareNothing() {
        HeadlessChunkStore storeA = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessChunkStore storeB = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel a = HeadlessLevel.create(storeA, PlayerSimVanillaDiffTest.access());
        HeadlessLevel b = HeadlessLevel.create(storeB, PlayerSimVanillaDiffTest.access());
        HeadlessPredictivePhysics ppeA = new HeadlessPredictivePhysics(() -> a, () -> null, null);
        HeadlessPredictivePhysics ppeB = new HeadlessPredictivePhysics(() -> b, () -> null, null);
        storeA.setChangeListener(ppeA);
        storeB.setChangeListener(ppeB);
        ppeA.tick();
        ppeB.tick();
        BodyState body = BodyState.builder(BodyState.Type.PLAYER).pos(0.5, -55, 0.5).build();
        ppeA.predict(fall(body));
        assertEquals(0, ppeB.retainedSections());
        assertTrue(ppeA.retainedSections() > 0);
        storeA.setBlockState(new BlockPos(0, -58, 0), Blocks.STONE.defaultBlockState());
        ppeA.tick();
        ppeB.tick();
        assertEquals(-57.0, ppeA.predict(fall(body)).landing.y, 1e-9);
        assertEquals("bot B's world is its own", -60.0, ppeB.predict(fall(body)).landing.y, 1e-9);
        assertTrue(ppeA.telemetry() != ppeB.telemetry());
        ppeA.close();
        ppeB.close();
    }

    /** The self body is captured as the local player (its own health, no CLIENT_VIEW). */
    @Test
    public void capturesTheSelfAsLocal() {
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(Blocks.STONE.defaultBlockState());
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPlayer self = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "Self"));
        self.setId(7);
        self.setPos(0.5, -60, 0.5);
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> self, null);
        ppe.tick();
        BodyState s = ppe.capture(self);
        assertSame(BodyState.Type.PLAYER, s.type);
        assertTrue(!s.has(BodyState.CLIENT_VIEW));
        assertEquals(7, s.entityId);
    }
}

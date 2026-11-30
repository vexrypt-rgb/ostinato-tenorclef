package adris.altoclef.tasks.replenish;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CourierClaimLedgerTest {

    private static final String SRC = "c:o:0,64,0";
    private static final String DST = "c:o:10,64,0";

    private static CourierClaimLedger memory() {
        return new CourierClaimLedger(new CourierClaimLedger.MemoryStore(), 15_000L, 90_000L);
    }

    @Test
    void secondCourierOnlyGetsWhatTheFirstLeftOpen() {
        CourierClaimLedger l = memory();
        CourierClaimLedger.Grant a = l.claim("a", "torch", SRC, DST, 44, 1_000L);
        assertEquals(44, a.granted());
        CourierClaimLedger.Grant b = l.claim("b", "torch", SRC, DST, 44, 1_100L);
        assertTrue(b.isEmpty(), "peer already has the whole deficit in flight");
        assertEquals(44, b.othersInFlight());
        // Deficit grows by 10 (consumption): b may cover just the new part.
        CourierClaimLedger.Grant c = l.claim("b", "torch", SRC, DST, 54, 1_200L);
        assertEquals(10, c.granted());
        assertEquals(54, l.inFlightToDestination("torch", DST, 1_200L));
    }

    @Test
    void differentDestinationsDoNotCompete() {
        CourierClaimLedger l = memory();
        assertEquals(40, l.claim("a", "torch", SRC, DST, 40, 0L).granted());
        assertEquals(30, l.claim("b", "torch", SRC, "c:o:20,64,0", 30, 0L).granted());
    }

    @Test
    void deliveriesNeverExceedTheDeficitEvenWithAHumanTopUp() {
        CourierClaimLedger l = memory();
        String a = l.claim("a", "torch", SRC, DST, 32, 1_000L).claimId();
        String b = l.claim("b", "torch", SRC, DST, 64, 1_100L).claimId(); // 64-32 = 32 granted
        assertNotNull(b);
        // A human tops up 20 in transit: fresh deficit is 44. The younger courier may only place what the older
        // courier's undelivered share leaves over; the older one is not limited by the younger.
        assertEquals(12, l.destAllowance(b, 44, 1_200L));
        assertEquals(44, l.destAllowance(a, 44, 1_200L));
        l.recordDelivered(a, 32, 1_300L);
        assertEquals(12, l.destAllowance(b, 12, 1_300L));
    }

    @Test
    void sourceWithdrawalsAreBoundedByOlderPendingPromises() {
        CourierClaimLedger l = memory();
        String a = l.claim("a", "torch", SRC, DST, 30, 1_000L).claimId();
        String b = l.claim("b", "torch", SRC, "c:o:20,64,0", 30, 1_100L).claimId();
        assertEquals(20, l.reserveSource(a, 20, 1_200L)); // surplus above reserve is 20, a needs 30
        assertEquals(0, l.reserveSource(b, 20, 1_300L), "a promised all 20 and has not withdrawn yet");
        l.recordWithdrawn(a, 20, 1_400L);
        assertEquals(0, l.reserveSource(b, 0, 1_500L), "stock now really is at reserve");
    }

    @Test
    void silentCourierLosesItsReservationAndAPeerCoversTheVerifiedDeficit() {
        CourierClaimLedger l = memory();
        l.claim("a", "torch", SRC, DST, 54, 0L);
        l.heartbeat("a", 5_000L);
        assertTrue(l.claim("b", "torch", SRC, DST, 54, 10_000L).isEmpty(), "a is still alive");
        // a disconnects: no more heartbeats. Heartbeat TTL 15 s after its last one at t=5 s.
        CourierClaimLedger.Grant g = l.claim("b", "torch", SRC, DST, 54, 20_100L);
        assertEquals(54, g.granted());
        assertEquals(1, l.stats(20_100L).expiredClaims());
    }

    @Test
    void aHeartbeatingButStalledCourierAlsoExpires() {
        CourierClaimLedger l = memory();
        String a = l.claim("a", "torch", SRC, DST, 20, 0L).claimId();
        for (long t = 1_000L; t < 100_000L; t += 1_000L) {
            l.heartbeat("a", t);
        }
        assertFalse(l.isLive(a, 100_000L), "no progress for longer than the stall limit");
        assertEquals(20, l.claim("b", "torch", SRC, DST, 20, 100_000L).granted());
    }

    @Test
    void progressKeepsAClaimAliveBeyondTheStallLimit() {
        CourierClaimLedger l = memory();
        String a = l.claim("a", "torch", SRC, DST, 20, 0L).claimId();
        for (long t = 1_000L; t < 300_000L; t += 1_000L) {
            l.heartbeat("a", t);
            if (t % 30_000L == 0) {
                l.touchProgress(a, t);
            }
        }
        assertTrue(l.isLive(a, 300_000L));
    }

    @Test
    void chestVisitLocksAreExclusiveAndExpire() {
        CourierClaimLedger l = memory();
        assertTrue(l.tryLockChest(SRC, "a", 0L));
        assertTrue(l.tryLockChest(SRC, "a", 100L), "re-entrant for the holder");
        assertFalse(l.tryLockChest(SRC, "b", 200L));
        l.unlockChest(SRC, "b"); // not the holder: no effect
        assertFalse(l.tryLockChest(SRC, "b", 300L));
        assertTrue(l.tryLockChest(SRC, "b", 16_000L), "a stopped heartbeating, lock expired");
        assertEquals(1, l.stats(16_000L).expiredLocks());
    }

    @Test
    void releaseAllFreesEverythingACourierHolds() {
        CourierClaimLedger l = memory();
        l.claim("a", "torch", SRC, DST, 10, 0L);
        l.tryLockChest(SRC, "a", 0L);
        l.releaseAll("a");
        assertEquals(0, l.stats(1L).liveClaims());
        assertTrue(l.tryLockChest(SRC, "b", 1L));
    }

    @Test
    void fileStoreIsSharedBetweenLedgerInstances(@TempDir Path dir) {
        Path file = dir.resolve("claims.txt");
        CourierClaimLedger one = new CourierClaimLedger(new CourierClaimLedger.FileStore(file));
        CourierClaimLedger two = new CourierClaimLedger(new CourierClaimLedger.FileStore(file)); // "another client"
        assertEquals(44, one.claim("a", "torch", SRC, DST, 44, 1_000L).granted());
        CourierClaimLedger.Grant g = two.claim("b", "torch", SRC, DST, 44, 1_100L);
        assertTrue(g.isEmpty());
        assertEquals(44, g.othersInFlight());
        assertTrue(one.tryLockChest(SRC, "a", 1_200L));
        assertFalse(two.tryLockChest(SRC, "b", 1_300L));
        two.releaseAll("a"); // peer cleanup of a dead courier
        assertTrue(two.tryLockChest(SRC, "b", 1_400L));
    }

    @Test
    void sourceDryObservationIsSharedAndExpires() {
        CourierClaimLedger l = memory();
        assertFalse(l.isSourceDry("torch", SRC, 1_000L));
        l.markSourceDry("torch", SRC, "alice", 1_000L);
        assertTrue(l.isSourceDry("torch", SRC, 5_000L));
        assertTrue(l.isSourceDryByPeer("torch", SRC, "bob", 5_000L));
        assertFalse(l.isSourceDryByPeer("torch", SRC, "alice", 5_000L), "your own old observation does not count");
        assertFalse(l.isSourceDry("torch", "c:o:99,64,0", 5_000L), "other sources are unaffected");
        assertFalse(l.isSourceDry("arrow", SRC, 5_000L), "other items are unaffected");
        l.clearSourceDry("torch", SRC);
        assertFalse(l.isSourceDry("torch", SRC, 5_000L));
        l.markSourceDry("torch", SRC, "alice", 10_000L);
        assertFalse(l.isSourceDry("torch", SRC, 10_000L + CourierClaimLedger.SOURCE_DRY_TTL_MS),
                "a stale observation no longer lets anyone skip the check");
    }

    @Test
    void sourceDryObservationCrossesProcessesThroughTheFileStore(@TempDir Path dir) {
        Path file = dir.resolve("claims.txt");
        CourierClaimLedger one = new CourierClaimLedger(new CourierClaimLedger.FileStore(file));
        CourierClaimLedger two = new CourierClaimLedger(new CourierClaimLedger.FileStore(file));
        one.markSourceDry("torch", SRC, "alice", 1_000L);
        assertTrue(two.isSourceDryByPeer("torch", SRC, "bob", 2_000L));
        two.clearSourceDry("torch", SRC);
        assertFalse(one.isSourceDry("torch", SRC, 2_100L));
    }
}

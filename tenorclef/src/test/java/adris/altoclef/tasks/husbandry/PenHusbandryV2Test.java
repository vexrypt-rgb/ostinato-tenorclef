package adris.altoclef.tasks.husbandry;

import adris.altoclef.tasksystem.FailureReason;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PenHusbandryV2Test {

    private static PenBounds samplePenWithGate(int originX, int originZ) {
        Set<Long> interior = Set.of(
                PenBounds.packXZ(originX, originZ), PenBounds.packXZ(originX + 1, originZ),
                PenBounds.packXZ(originX, originZ + 1), PenBounds.packXZ(originX + 1, originZ + 1));
        PenBounds.BlockKey gate = new PenBounds.BlockKey(originX, 64, originZ + 2);
        PenBounds.BlockKey fence = new PenBounds.BlockKey(originX + 1, 64, originZ + 2);
        return new PenBounds(originX, 64, originZ, originX + 1, 64, originZ + 1,
                interior, Set.of(gate, fence), Set.of(gate));
    }

    private static AnimalObservation animal(int id, AnimalSpecies species,
                                            double x, double z,
                                            boolean baby, boolean named,
                                            boolean leashedToPlayer, boolean insidePen) {
        return new AnimalObservation(id, new UUID(0L, id), species, x, 64.0, z,
                baby, true, named, leashedToPlayer, false, insidePen);
    }

    @Test
    void multiSpeciesMc263BreedAndDropDefinitionsMatchVanilla() {
        assertEquals(List.of("wheat"), AnimalSpecies.COW.breedItemIds());
        assertEquals(List.of("wheat"), AnimalSpecies.SHEEP.breedItemIds());
        assertEquals(List.of("carrot", "potato", "beetroot"), AnimalSpecies.PIG.breedItemIds());
        assertTrue(AnimalSpecies.CHICKEN.breedItemIds().containsAll(
                List.of("wheat_seeds", "melon_seeds", "pumpkin_seeds", "beetroot_seeds",
                        "torchflower_seeds", "pitcher_pod")));
        assertTrue(AnimalSpecies.SHEEP.isDropItemId("minecraft:pink_wool"));
        assertTrue(AnimalSpecies.COW.isDropItemId("beef"));
        assertTrue(AnimalSpecies.PIG.isDropItemId("porkchop"));
        assertTrue(AnimalSpecies.CHICKEN.isDropItemId("feather"));
    }

    @Test
    void passCase1LeadsTwoSheepIntoEmptyPenWithSafeGateAndZeroEscapes() {
        PenBounds sheepPen = samplePenWithGate(0, 0);
        HusbandryRequest req = HusbandryRequest.transport(
                AnimalSpecies.SHEEP, 2, HusbandryRequest.TransportMode.LEAD_ONLY);
        PenHusbandrySession session = new PenHusbandrySession(req, sheepPen);

        List<AnimalObservation> inside = new ArrayList<>();
        List<AnimalObservation> outside = new ArrayList<>(List.of(
                animal(10, AnimalSpecies.SHEEP, 0.5, 8.5, false, false, false, false),
                animal(11, AnimalSpecies.SHEEP, 1.5, 9.5, false, false, false, false)
        ));
        boolean gateOpen = false;
        boolean playerInside = false;
        int leads = 2;
        long tick = 0L;

        for (int i = 0; i < 2; i++) {
            // 1. Attach lead (gate must stay closed!)
            var dAttach = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.ATTACH_LEAD, dAttach.kind());
            assertFalse(gateOpen, "gate must be closed when attaching lead");
            int targetId = dAttach.targetEntityId();
            session.recordLeadAttachAttempt(leads);
            leads--;
            // Mark sheep leashed to player outside pen.
            outside.replaceAll(a -> a.entityId() == targetId
                    ? animal(targetId, AnimalSpecies.SHEEP, a.x(), a.z(), false, false, true, false) : a);
            tick += 5;

            // 2. Lead to gate
            var dLead = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.LEAD_TO_GATE, dLead.kind());
            // Move sheep near gate exterior
            outside.replaceAll(a -> a.entityId() == targetId
                    ? animal(targetId, AnimalSpecies.SHEEP, 0.5, 3.5, false, false, true, false) : a);
            tick += 20;

            // 3. Open gate
            var dOpen = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.OPEN_GATE, dOpen.kind());
            gateOpen = true;
            tick += 2;

            // 4. Pull into pen
            var dPull = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.PULL_INTO_PEN, dPull.kind());
            // Move player and sheep inside pen
            playerInside = true;
            outside.removeIf(a -> a.entityId() == targetId);
            inside.add(animal(targetId, AnimalSpecies.SHEEP, 0.5, 0.5, false, false, true, true));

            // Confirm inside for ENCLOSURE_CONFIRM_TICKS
            for (int c = 0; c < PenHusbandrySession.ENCLOSURE_CONFIRM_TICKS - 1; c++) {
                tick++;
                var dConfirm = session.evaluate(new AnimalObservation.PenObservation(
                        tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
                assertEquals(PenHusbandrySession.ActionKind.PULL_INTO_PEN, dConfirm.kind());
            }
            tick++;

            // 5. Seal gate immediately once inside before detaching lead (zero-escape safety!)
            var dSeal = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.CLOSE_GATE, dSeal.kind());
            gateOpen = false;
            tick += 2;

            // 6. Detach lead safely behind closed gate
            var dDetach = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.DETACH_LEAD, dDetach.kind());
            inside.replaceAll(a -> a.entityId() == targetId
                    ? animal(targetId, AnimalSpecies.SHEEP, 0.5, 0.5, false, false, false, true) : a);
            leads++; // dropped lead picked up
            tick += 2;

            // 7. Settle to collect dropped lead behind closed gate
            var dSettle = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.SETTLE_AFTER_DETACH, dSettle.kind());
            tick += PenHusbandrySession.DETACH_SETTLE_TICKS;

            // 8. Briefly open gate to exit pen
            var dOpenExit = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.OPEN_GATE, dOpenExit.kind());
            gateOpen = true;
            tick += 2;

            // 9. Exit pen
            var dExit = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.EXIT_PEN, dExit.kind());
            playerInside = false;
            tick += 4;

            // 10. Close gate immediately
            var dClose = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.CLOSE_GATE, dClose.kind());
            gateOpen = false;
            tick += 2;

            // 11. Verify enclosed with gate closed
            var dVerify = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
            assertEquals(PenHusbandrySession.ActionKind.VERIFY_ENCLOSED, dVerify.kind());
            tick += PenHusbandrySession.VERIFY_ENCLOSED_TICKS;
        }

        // Final evaluation after second sheep verified enclosed -> COMPLETE!
        var done = session.evaluate(new AnimalObservation.PenObservation(
                tick, true, true, playerInside, true, gateOpen, 16, leads, 0, inside, outside));
        assertEquals(PenHusbandrySession.ActionKind.COMPLETE, done.kind());
        assertTrue(session.outcome().isSuccess());
        assertEquals(2, session.animalsTransported());
        assertEquals(2, inside.size());
        assertEquals(0, outside.size());
        assertFalse(gateOpen);
    }

    @Test
    void passCase2CullsExactlyTwoUnmarkedAdultsNeverTouchingCalfOrNamedCow() {
        PenBounds cowPen = samplePenWithGate(10, 0);
        HusbandryRequest req = HusbandryRequest.cull(AnimalSpecies.COW, 6, 6);
        PenHusbandrySession session = new PenHusbandrySession(req, cowPen);

        // Overpopulated cow pen: 8 total adults (7 unmarked + 1 named "Bessie") + 1 calf!
        List<AnimalObservation> cows = new ArrayList<>();
        for (int id = 1; id <= 7; id++) {
            cows.add(animal(id, AnimalSpecies.COW, 10.5, 0.5, false, false, false, true));
        }
        AnimalObservation namedCow = animal(99, AnimalSpecies.COW, 10.5, 0.5, false, true, false, true);
        AnimalObservation calf = animal(100, AnimalSpecies.COW, 10.5, 0.5, true, false, false, true);
        cows.add(namedCow);
        cows.add(calf);

        int drops = 0;
        long tick = 0L;

        // Stability tick 1 -> waits for CULL_STABILITY_TICKS before first cull
        var dStable = session.evaluate(new AnimalObservation.PenObservation(
                tick++, true, true, false, true, false, 10, 0, drops, cows, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.FREEZE_WAIT, dStable.kind());

        // Should cull EXACTLY 2 unmarked adults (8 -> 7 -> 6)
        for (int c = 0; c < 2; c++) {
            var dCull = session.evaluate(new AnimalObservation.PenObservation(
                    tick, true, true, false, true, false, 10, 0, drops, cows, List.of()));
            assertEquals(PenHusbandrySession.ActionKind.CULL_ANIMAL, dCull.kind());
            int targetId = dCull.targetEntityId();
            assertNotEquals(99, targetId, "MUST NEVER cull named cow!");
            assertNotEquals(100, targetId, "MUST NEVER cull calf!");

            // Target cow dies and drops beef/leather!
            cows.removeIf(a -> a.entityId() == targetId);
            drops += 2;
            tick += 10;
        }

        // After 2nd cull death + drop verification -> recount sees 6 adults -> COMPLETE!
        var done = session.evaluate(new AnimalObservation.PenObservation(
                tick, true, true, false, true, false, 10, 0, drops, cows, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.COMPLETE, done.kind());
        assertTrue(session.outcome().isSuccess());
        assertEquals(2, session.cullsCompleted());
        assertEquals(2, session.dropsVerified());
        assertEquals(6, cows.stream().filter(AnimalObservation::isAdult).count());
        assertTrue(cows.stream().anyMatch(a -> a.entityId() == 99 && a.named()), "named cow untouched");
        assertTrue(cows.stream().anyMatch(a -> a.entityId() == 100 && a.baby()), "calf untouched");
    }

    @Test
    void cullingNeverKillsProtectedAnimalsOrDropsBelowMinimumBreedingStock() {
        PenBounds cowPen = samplePenWithGate(10, 0);

        // Case A: 8 named adult cows (all protected!) -> culls 0!
        List<AnimalObservation> allNamed = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            allNamed.add(animal(i, AnimalSpecies.COW, 10.5, 0.5, false, true, false, true));
        }
        PenHusbandrySession namedSession = new PenHusbandrySession(HusbandryRequest.cull(AnimalSpecies.COW, 6, 6), cowPen);
        namedSession.evaluate(new AnimalObservation.PenObservation(0L, true, true, false, true, false, 0, 0, 0, allNamed, List.of()));
        var dNamed = namedSession.evaluate(new AnimalObservation.PenObservation(1L, true, true, false, true, false, 0, 0, 0, allNamed, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.COMPLETE, dNamed.kind());
        assertEquals(0, namedSession.cullsCompleted(), "must never cull named animals");

        // Case B: Floor clamped to MIN_BREEDING_STOCK (2): 3 unmarked adults with cap/floor 2 -> culls 1, stops at 2!
        List<AnimalObservation> three = new ArrayList<>(List.of(
                animal(1, AnimalSpecies.COW, 10.5, 0.5, false, false, false, true),
                animal(2, AnimalSpecies.COW, 10.5, 0.5, false, false, false, true),
                animal(3, AnimalSpecies.COW, 10.5, 0.5, false, false, false, true)));
        PenHusbandrySession floorSession = new PenHusbandrySession(HusbandryRequest.cull(AnimalSpecies.COW, 2, 1), cowPen);
        floorSession.evaluate(new AnimalObservation.PenObservation(0L, true, true, false, true, false, 0, 0, 0, three, List.of()));
        var dCullOne = floorSession.evaluate(new AnimalObservation.PenObservation(1L, true, true, false, true, false, 0, 0, 0, three, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.CULL_ANIMAL, dCullOne.kind());
        three.removeIf(a -> a.entityId() == dCullOne.targetEntityId());
        var dStop = floorSession.evaluate(new AnimalObservation.PenObservation(10L, true, true, false, true, false, 0, 0, 2, three, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.COMPLETE, dStop.kind());
        assertEquals(1, floorSession.cullsCompleted());
        assertEquals(2, three.size(), "never drops below minimum breeding stock of 2");
    }

    @Test
    void failureCasesUnloadedPenUncertainCountAndMissingLeadsOrFeedFreezeOrReportCleanly() {
        PenBounds pen = samplePenWithGate(0, 0);

        // 1. Unloaded pen -> freezes culling/breeding cleanly (zero culls, zero false completion!)
        List<AnimalObservation> overpop = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            overpop.add(animal(i, AnimalSpecies.COW, 0.5, 0.5, false, false, false, true));
        }
        PenHusbandrySession unloadSession = new PenHusbandrySession(HusbandryRequest.cull(AnimalSpecies.COW, 6, 6), pen);
        var dUnloaded = unloadSession.evaluate(new AnimalObservation.PenObservation(
                10L, false, true, false, true, false, 16, 2, 0, overpop, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.FREEZE_WAIT, dUnloaded.kind());
        assertEquals(PenHusbandrySession.Phase.FROZEN_UNCERTAIN, unloadSession.phase());
        assertEquals(0, unloadSession.cullsCompleted());

        // 2. Uncertain/flickering count drop -> freezes culling cleanly!
        PenHusbandrySession flickerSession = new PenHusbandrySession(HusbandryRequest.cull(AnimalSpecies.COW, 6, 6), pen);
        flickerSession.evaluate(new AnimalObservation.PenObservation(10L, true, true, false, true, false, 16, 2, 0, overpop, List.of()));
        List<AnimalObservation> flickered = overpop.subList(0, 7); // 1 cow flickered out of client tracking
        var dFlicker = flickerSession.evaluate(new AnimalObservation.PenObservation(11L, true, true, false, true, false, 16, 2, 0, flickered, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.FREEZE_WAIT, dFlicker.kind());
        assertEquals(PenHusbandrySession.Phase.FROZEN_UNCERTAIN, flickerSession.phase());
        assertEquals(0, flickerSession.cullsCompleted());

        // 3. Missing leads when leading sheep -> LEAD_SHORTAGE without false completion
        PenHusbandrySession noLeadSession = new PenHusbandrySession(
                HusbandryRequest.transport(AnimalSpecies.SHEEP, 2, HusbandryRequest.TransportMode.LEAD_ONLY), pen);
        List<AnimalObservation> outsideSheep = List.of(
                animal(20, AnimalSpecies.SHEEP, 0.5, 7.5, false, false, false, false));
        var dNoLead = noLeadSession.evaluate(new AnimalObservation.PenObservation(
                0L, true, true, false, true, false, 16, 0, 0, List.of(), outsideSheep));
        assertEquals(PenHusbandrySession.ActionKind.FAIL, dNoLead.kind());
        assertEquals(HusbandryOutcome.Status.LEAD_SHORTAGE, noLeadSession.outcome().status());
        assertEquals(FailureReason.RESOURCE_MISSING, noLeadSession.outcome().failureReason());
        assertFalse(noLeadSession.outcome().isSuccess());

        // 4. Missing feed when breeding pigs -> FEED_SHORTAGE without false completion
        PenHusbandrySession noFeedSession = new PenHusbandrySession(HusbandryRequest.grow(AnimalSpecies.PIG, 6), pen);
        List<AnimalObservation> twoPigs = List.of(
                animal(30, AnimalSpecies.PIG, 0.5, 0.5, false, false, false, true),
                animal(31, AnimalSpecies.PIG, 1.5, 0.5, false, false, false, true));
        var dNoFeed = noFeedSession.evaluate(new AnimalObservation.PenObservation(
                0L, true, true, false, true, false, 0, 0, 0, twoPigs, List.of()));
        assertEquals(PenHusbandrySession.ActionKind.FAIL, dNoFeed.kind());
        assertEquals(HusbandryOutcome.Status.FEED_SHORTAGE, noFeedSession.outcome().status());
        assertFalse(noFeedSession.outcome().isSuccess());
    }

    @Test
    void passCase3RecurringRanchSchedulerCyclesBoundedWithoutBusyLoopingAndProportionalToActivePens() {
        RanchScheduler scheduler = new RanchScheduler();

        // 0 active pens -> INACTIVE (zero background work)
        assertEquals(RanchScheduler.PollKind.INACTIVE, scheduler.pollNextVisit(0L).kind());

        PenBounds sheepPen = samplePenWithGate(0, 0);
        PenBounds cowPen = samplePenWithGate(12, 0);
        scheduler.addOrReplacePen(new RanchPenAssignment(
                "sheep", AnimalSpecies.SHEEP, sheepPen, 6, 6, 6, true, 2, HusbandryRequest.TransportMode.LEAD_ONLY));
        scheduler.addOrReplacePen(new RanchPenAssignment(
                "cows", AnimalSpecies.COW, cowPen, 6, 6, 6, true, 0, HusbandryRequest.TransportMode.NONE));
        scheduler.start(200L, 100L);

        // Cycle 1: visits sheep pen, then cow pen
        var p1 = scheduler.pollNextVisit(100L);
        assertEquals(RanchScheduler.PollKind.VISIT_PEN, p1.kind());
        assertEquals("sheep", p1.assignment().id());
        scheduler.recordVisitResult("sheep",
                HusbandryOutcome.success(3, 6, 1, 2, 0, 0, 2, 2, "led 2 sheep + 1 lamb"),
                2, 1, 140L);

        // Remaining lead count on sheep pen must now be 0 (not re-leading on cycle 2!)
        assertEquals(0, scheduler.pens().get(0).remainingLeadCount());

        var p2 = scheduler.pollNextVisit(141L);
        assertEquals(RanchScheduler.PollKind.VISIT_PEN, p2.kind());
        assertEquals("cows", p2.assignment().id());
        scheduler.recordVisitResult("cows",
                HusbandryOutcome.success(7, 6, 0, 0, 2, 2, 0, 0, "culled 2 excess adults"),
                6, 1, 180L);

        // Cycle 1 complete! Between tick 180 and tick 379, scheduler sleeps cleanly (ZERO dispatches!).
        for (long t = 181L; t < 380L; t += 25L) {
            var sleep = scheduler.pollNextVisit(t);
            assertEquals(RanchScheduler.PollKind.SLEEP_UNTIL_DUE, sleep.kind());
        }
        assertEquals(1, scheduler.metrics().cyclesCompleted());
        assertEquals(2, scheduler.metrics().workDispatches());

        // Tick 380 -> Cycle 2 starts cleanly!
        var c2p1 = scheduler.pollNextVisit(380L);
        assertEquals(RanchScheduler.PollKind.VISIT_PEN, c2p1.kind());
        assertEquals("sheep", c2p1.assignment().id());
        scheduler.recordVisitResult("sheep",
                HusbandryOutcome.success(3, 6, 0, 0, 0, 0, 0, 0, "cooldown"),
                2, 1, 390L);

        var c2p2 = scheduler.pollNextVisit(391L);
        assertEquals(RanchScheduler.PollKind.VISIT_PEN, c2p2.kind());
        assertEquals("cows", c2p2.assignment().id());
        scheduler.recordVisitResult("cows",
                HusbandryOutcome.success(7, 6, 0, 0, 0, 0, 0, 0, "at cap 6"),
                6, 1, 400L);

        var metrics = scheduler.metrics();
        assertEquals(2, metrics.activePens());
        assertEquals(2, metrics.cyclesCompleted());
        assertEquals(4, metrics.visitsCompleted());
        assertEquals(2, metrics.animalsTransported());
        assertEquals(1, metrics.birthsObserved());
        assertEquals(2, metrics.cullsCompleted());
        assertEquals(2, metrics.dropsVerified());
        assertEquals(2, metrics.feedUsed());
        assertEquals(2, metrics.leadsUsed());
        assertEquals(4, metrics.workDispatches());
    }

    @Test
    void innerFenceMarginAndTransportFreezeRecoveryStaySafe() {
        PenBounds pen = samplePenWithGate(0, 0);
        // Calf pressed flush against inner face of fence at z = 2.15 (fence post is at z = 2.375..2.625) -> INSIDE!
        assertTrue(pen.containsPoint(0.5, 64.0, 2.15));
        // Animal outside the fence centerline at z = 2.50 or 2.85 -> OUTSIDE!
        assertFalse(pen.containsPoint(0.5, 64.0, 2.50));
        assertFalse(pen.containsPoint(0.5, 64.0, 2.85));

        // Missing leads reports LEAD_SHORTAGE even before outside entities appear.
        PenHusbandrySession noLeads = new PenHusbandrySession(
                HusbandryRequest.transport(AnimalSpecies.SHEEP, 2, HusbandryRequest.TransportMode.LEAD_ONLY), pen);
        var dLead = noLeads.evaluate(new AnimalObservation.PenObservation(
                0L, true, true, false, true, false, 16, 0, 0, List.of(), List.of()));
        assertEquals(PenHusbandrySession.ActionKind.FAIL, dLead.kind());
        assertEquals(HusbandryOutcome.Status.LEAD_SHORTAGE, noLeads.outcome().status());

        // Temporary FROZEN_UNCERTAIN mid-transport recovers transport phase cleanly instead of falling through to NO_BREEDING_PAIR.
        PenHusbandrySession recover = new PenHusbandrySession(
                HusbandryRequest.maintain(AnimalSpecies.SHEEP, 6, 6, 2, HusbandryRequest.TransportMode.LEAD_ONLY), pen);
        List<AnimalObservation> outside = List.of(
                animal(50, AnimalSpecies.SHEEP, 0.5, 9.5, false, false, true, false));
        // Start with leashed sheep outside -> enters TRANSPORT_LEAD_TO_GATE
        var d1 = recover.evaluate(new AnimalObservation.PenObservation(
                10L, true, true, false, true, false, 16, 1, 0, List.of(), outside));
        assertEquals(PenHusbandrySession.ActionKind.LEAD_TO_GATE, d1.kind());
        // Simulate brief out-of-range / unload freeze overwriting phase to FROZEN_UNCERTAIN
        var dFreeze = recover.evaluate(new AnimalObservation.PenObservation(
                11L, false, true, false, true, false, 16, 1, 0, List.of(), outside));
        assertEquals(PenHusbandrySession.ActionKind.FREEZE_WAIT, dFreeze.kind());
        assertEquals(PenHusbandrySession.Phase.FROZEN_UNCERTAIN, recover.phase());
        // Recover -> MUST resume LEAD_TO_GATE, NOT fail NO_BREEDING_PAIR!
        var dResume = recover.evaluate(new AnimalObservation.PenObservation(
                12L, true, true, false, true, false, 16, 1, 0, List.of(), outside));
        assertEquals(PenHusbandrySession.ActionKind.LEAD_TO_GATE, dResume.kind());
        assertFalse(recover.isTerminal());
    }
}

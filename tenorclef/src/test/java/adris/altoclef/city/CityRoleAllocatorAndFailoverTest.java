package adris.altoclef.city;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Simulates {@code N = 8}, {@code N = 16}, and {@code N = 32} bots across 2+ surface town rings and
 * 10+ Backrooms tiles, verifying proportional role allocation, non-overlapping leases, stairwell alignment,
 * resource backpressure, live real-time scaling up/down, and 2-bot disconnect failover.
 */
class CityRoleAllocatorAndFailoverTest {

    private static List<String> makeBots(int n) {
        List<String> bots = new ArrayList<>(n);
        for (int i = 1; i <= n; i++) {
            bots.add("CityBot" + i);
        }
        return bots;
    }

    @Test
    void proportionalAllocationScalesCleanlyFor8_16_32Bots() {
        for (int n : new int[]{8, 16, 32}) {
            Map<String, CityRole> assigned = CityRoleAllocator.assign(makeBots(n), Map.of(), false);
            assertEquals(n, assigned.size());
            long distinctRoles = assigned.values().stream().distinct().count();
            if (n >= 10) {
                assertEquals(CityRole.values().length, distinctRoles,
                        "N=" + n + " must staff all 10 specialized roles");
            } else {
                assertEquals(n, distinctRoles, "N=" + n + " must staff top-" + n + " priority roles");
            }
            // Resource bottleneck boosts Miners & Couriers
            var normal = CityRoleAllocator.targetCounts(n, false);
            var tight = CityRoleAllocator.targetCounts(n, true);
            assertTrue(tight.get(CityRole.MINER) >= normal.get(CityRole.MINER));
            assertTrue(tight.get(CityRole.COURIER) >= normal.get(CityRole.COURIER));
        }
    }

    @Test
    void dualLayerExpansionWithLiveScalingAndTwoBotFailover() {
        CityBackpressure bp = new CityBackpressure(new CityBackpressure.Floors(64, 128, 32, 32, 4, 4));
        CityCoordinator coord = new CityCoordinator(
                0, 64, 0, 8, CityDistrictSpec.Palette.SURVIVAL, "overworld", bp,
                CityLayoutPlanner.HazardProbe.ALWAYS_SAFE);

        long t = 1_000L;
        List<String> roster = makeBots(8);
        List<CityCoordinator.BotAssignment> initial = coord.syncBots(roster, t);
        assertEquals(8, initial.size());
        assertTrue(coord.hasNoOverlappingLeases());

        // Spawn-proofer role MUST require keepLight=true
        assertTrue(initial.stream().anyMatch(a -> a.role() == CityRole.SPAWNPROOF_UPKEEP && a.keepLightRequired()));

        // Verify Ring 0 hub & root stairwell align cleanly
        int[] sHatch = coord.planner().surfaceStairwellWorldPos();
        int[] bTop = coord.planner().backroomsStairwellTopWorldPos();
        assertEquals(sHatch[0], bTop[0]);
        assertEquals(sHatch[2], bTop[2]);

        // Complete Ring 0 hub & root stairwell
        coord.markSurfacePlotOperational(coord.planner().hubPlot().id);
        coord.markBackroomsTileOperational(coord.planner().rootStairwell().id);

        // Live scale up: 8 -> 16 -> 24 bots while expanding 2+ surface rings & 12+ Backrooms tiles
        roster = makeBots(16);
        coord.setTargetBotCount(16);
        List<CityCoordinator.BotAssignment> scaled16 = coord.syncBots(roster, t += 1_000L);
        assertEquals(16, scaled16.size());
        assertTrue(coord.hasNoOverlappingLeases());

        // Complete 8 surface plots (spanning Ring 1 + Ring 2) & 12 Backrooms tiles
        for (int step = 0; step < 12; step++) {
            coord.requestExpand(false);
            coord.syncBots(roster, t += 500L);
            assertTrue(coord.hasNoOverlappingLeases(), "leases overlapped at step " + step);

            for (CityLayoutPlanner.SurfacePlot p : coord.planner().surfacePlots()) {
                if (!p.isVerifiedOperational()) {
                    coord.markSurfacePlotOperational(p.id);
                    break;
                }
            }
            for (CityLayoutPlanner.BackroomsTile bt : coord.planner().backroomsTiles()) {
                if (!bt.isOperational()) {
                    coord.markBackroomsTileOperational(bt.id);
                    break;
                }
            }
        }
        assertTrue(coord.planner().currentRing() >= 2, "must expand to Ring 2+");
        assertTrue(coord.planner().completedBackroomsCount() >= 10, "must complete 10+ Backrooms tiles");
        assertTrue(coord.planner().verifyBackroomsSocketConsistency());

        // Live scale up to 24, then graceful scale down to 12
        roster = makeBots(24);
        coord.setTargetBotCount(24);
        assertEquals(24, coord.syncBots(roster, t += 500L).size());
        roster = makeBots(12);
        coord.setTargetBotCount(12);
        assertEquals(12, coord.syncBots(roster, t += 500L).size());
        assertTrue(coord.hasNoOverlappingLeases());

        // Mid-run 2-bot hard kill failover: pick two active leased bots & disconnect them
        coord.requestExpand(true);
        coord.syncBots(roster, t += 500L);
        List<String> leasedHolders = coord.activeLeases().stream()
                .map(CityCoordinator.Lease::holderBot)
                .distinct()
                .limit(2)
                .toList();
        assertEquals(2, leasedHolders.size(), "need at least 2 leased bots to test failover");
        int beforeFailovers = coord.counters().failoverReassignments;
        for (String killed : leasedHolders) {
            coord.onBotDisconnected(killed, t += 500L);
        }
        assertTrue(coord.counters().failoverReassignments > beforeFailovers,
                "killing 2 leased bots must reclaim and reassign their leases");
        assertTrue(coord.hasNoOverlappingLeases());
        // Remaining 10 bots still hold active surface/Backrooms assignments without stalling
        assertEquals(10, coord.assignments().size());

        // Telemetry JSON is well-formed & non-empty
        String json = coord.toTelemetryJson();
        assertTrue(json.contains("\"running\":true"));
        assertTrue(json.contains("\"backroomsCompleted\":"));
        assertTrue(json.contains("\"buildings\":["));
    }
}

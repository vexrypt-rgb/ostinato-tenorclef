/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.road;

import baritone.road.RoadProbe.CellKind;
import baritone.road.RoadProbe.SurfaceKind;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Held-out terrain road fixtures:
 * <ul>
 *     <li>Phase 7.1: five 40–80-block level corridors (4 feasible, 1 infeasible).</li>
 *     <li>Wave 2: 3-waypoint graded road network (hall, hilltop +8 blocks higher, village across a stream,
 *         protected farm plot) + over-budget infeasible 3-waypoint fixture + gentle slab/stair slope fixture.</li>
 * </ul>
 * Shared by pure unit/acceptance tests and the live Minecraft Java 26.3 Fabric test harnesses.
 */
public final class RoadCorridorFixtures {

    public static final int DECK_Y = 63;
    public static final int FEET_Y = DECK_Y + 1;
    public static final int BUDGET = 48;

    private RoadCorridorFixtures() {}

    /** Mutable voxel world used for deterministic offline fixtures and to mirror terrain into live Fabric worlds. */
    public static final class SyntheticWorld implements RoadProbe {
        private final Map<Long, CellKind> cells = new HashMap<>();
        private final Map<Long, SurfaceKind> surfaces = new HashMap<>();
        private final int defaultDeckY;

        public SyntheticWorld(int defaultDeckY) {
            this.defaultDeckY = defaultDeckY;
        }

        @Override
        public CellKind get(int x, int y, int z) {
            CellKind override = cells.get(ProtectedZone.key(x, y, z));
            if (override != null) return override;
            return y <= defaultDeckY ? CellKind.SOLID_FULL : CellKind.AIR;
        }

        @Override
        public SurfaceKind surfaceAt(int x, int y, int z) {
            SurfaceKind override = surfaces.get(ProtectedZone.key(x, y, z));
            if (override != null) return override;
            return SurfaceKind.fromCellKind(get(x, y, z));
        }

        public void set(int x, int y, int z, CellKind kind) {
            long k = ProtectedZone.key(x, y, z);
            cells.put(k, kind);
            surfaces.remove(k);
        }

        public void setSurface(int x, int y, int z, SurfaceKind surface) {
            long k = ProtectedZone.key(x, y, z);
            if (surface == SurfaceKind.NONE) {
                cells.put(k, CellKind.AIR);
                surfaces.remove(k);
            } else if (surface == SurfaceKind.FULL) {
                cells.put(k, CellKind.SOLID_FULL);
                surfaces.put(k, SurfaceKind.FULL);
            } else {
                cells.put(k, CellKind.SOLID_NON_FULL_CLEARABLE);
                surfaces.put(k, surface);
            }
        }

        public Map<Long, CellKind> overrides() {
            return cells;
        }

        /** Carves a stream channel at {@code deckY} (water at deckY and deckY-1, solid riverbed at deckY-2). */
        public void fillStream(int x0, int x1, int z0, int z1) {
            for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                    set(x, defaultDeckY, z, CellKind.FLUID);
                    set(x, defaultDeckY - 1, z, CellKind.FLUID);
                    set(x, defaultDeckY - 2, z, CellKind.SOLID_FULL);
                }
            }
        }

        /** Places a solid mound/plateau extending up to {@code defaultDeckY + heightAboveDeck}. */
        public void fillHill(int x0, int x1, int z0, int z1, int heightAboveDeck) {
            for (int x = Math.min(x0, x1); x <= Math.max(x0, x1); x++) {
                for (int z = Math.min(z0, z1); z <= Math.max(z0, z1); z++) {
                    for (int dy = 1; dy <= heightAboveDeck; dy++) {
                        set(x, defaultDeckY + dy, z, CellKind.SOLID_FULL);
                    }
                }
            }
        }

        /** Places a small tree/bush obstacle at {@code baseDeckY + 1 .. +2}. */
        public void placeTree(int x, int z) {
            placeTreeAt(x, defaultDeckY, z);
        }

        public void placeTreeAt(int x, int baseDeckY, int z) {
            set(x, baseDeckY + 1, z, CellKind.SOLID_FULL);
            set(x, baseDeckY + 2, z, CellKind.SOLID_NON_FULL_CLEARABLE);
            set(x + 1, baseDeckY + 2, z, CellKind.SOLID_NON_FULL_CLEARABLE);
            set(x - 1, baseDeckY + 2, z, CellKind.SOLID_NON_FULL_CLEARABLE);
        }

        /** Marks a farm plot with farmland (non-full) at deckY and crops at deckY+1 so edits are immediately detectable. */
        public void populateProtectedField(ProtectedZone zone) {
            for (int x = zone.minX(); x <= zone.maxX(); x++) {
                for (int z = zone.minZ(); z <= zone.maxZ(); z++) {
                    set(x, defaultDeckY, z, CellKind.SOLID_NON_FULL_CLEARABLE);
                    set(x, defaultDeckY + 1, z, CellKind.PASSABLE_PLANT);
                }
            }
        }
    }

    public record Fixture(
            String id,
            String description,
            RoadSpec spec,
            SyntheticWorld world,
            boolean expectedFeasible,
            List<ConstraintFailure.Kind> expectedFailureKinds
    ) {}

    /** Returns all 5 Phase 7.1 held-out 40–80-block level corridors (4 feasible + 1 infeasible). */
    public static List<Fixture> heldOutFive() {
        return List.of(
                fixture1HallToVillageNarrowFord(),
                fixture2WideMarshVsNarrowCrossing(),
                fixture3DiagonalHillAndCreek(),
                fixture4TightBudgetDoubleChannel(),
                fixture5InfeasibleBudgetProtectedWall()
        );
    }

    /** Returns the Wave 2 acceptance fixtures (3-waypoint graded network + over-budget infeasible fixture). */
    public static List<Fixture> wave2NetworkSuite() {
        return List.of(
                fixtureWave2ThreeWaypointNetwork(),
                fixtureWave2InfeasibleOverBudget()
        );
    }

    /**
     * Wave 2 primary acceptance fixture:
     * 3-waypoint terrain connecting:
     * <ul>
     *     <li>{@code hall} at (0, 64, 0)</li>
     *     <li>{@code hilltop} at (35, 72, 20) (+8 blocks higher atop a sloped hill)</li>
     *     <li>{@code village} at (48, 64, 4) (across a stream with a narrow 4-block southern ford)</li>
     * </ul>
     * A protected crop plot {@code farm_plot} blocks the direct hall-to-village line, encouraging a shared southern
     * trunk that crosses the narrow ford once and splits at a flat 2x2 junction on the east bank: one branch stays
     * flat to {@code village}, while the other climbs +8 blocks via properly oriented 2-wide stairs/slabs to {@code hilltop}.
     */
    public static Fixture fixtureWave2ThreeWaypointNetwork() {
        return buildWave2ThreeWaypointFixture(
                "W2_hall_hilltop_village_network",
                "3-waypoint graded network (hall, hilltop +8, village across stream) with protected farm plot and shared trunk",
                48, true, List.of());
    }

    /**
     * Wave 2 over-budget infeasible fixture: same 3-waypoint terrain with a tight 14-block budget that cannot cover
     * both the narrow stream ford and the +8-block hilltop stairs, failing before any world edits with BUDGET_EXCEEDED.
     */
    public static Fixture fixtureWave2InfeasibleOverBudget() {
        return buildWave2ThreeWaypointFixture(
                "W2_infeasible_over_budget_network",
                "3-waypoint graded network with tight 18-block budget -> must fail before building with BUDGET_EXCEEDED",
                18, false, List.of(ConstraintFailure.Kind.BUDGET_EXCEEDED));
    }

    private static Fixture buildWave2ThreeWaypointFixture(
            String id,
            String description,
            int budget,
            boolean expectedFeasible,
            List<ConstraintFailure.Kind> expectedFailures) {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        ProtectedZone farmPlot = ProtectedZone.columns("farm_plot", 10, -4, 20, 4);
        w.populateProtectedField(farmPlot);

        // N-S stream spanning the entire corridor separating hall (west) from village & hilltop (east):
        // Wide (11 blocks, x=21..31) everywhere except the narrow 4-block ford at z=7..10 (x=25..28).
        for (int z = -34; z <= 54; z++) {
            int x0, x1;
            if (z >= 7 && z <= 10) {
                x0 = 25; x1 = 28; // 4-block narrow ford -> 8 placed cobblestone
            } else {
                x0 = 21; x1 = 31; // 11-block wide channel -> 22 placed blocks if crossed separately!
            }
            w.fillStream(x0, x1, z, z);
        }

        // Sloped hill on the east bank (x=32..44) rising +8 blocks smoothly from z=11 (deckY=64) to z=18 (deckY=71),
        // with a flat hilltop outpost plateau across x=32..44, z=18..25 at deckY=71 (feet Y=72).
        for (int step = 1; step <= 8; step++) {
            int z = 10 + step;
            w.fillHill(32, 44, z, z, step);
        }
        w.fillHill(32, 44, 19, 25, 8);

        // A small natural 1-block rise on the east bank near village with a tree to clear.
        w.placeTreeAt(39, DECK_Y, 6);
        w.placeTreeAt(36, DECK_Y + 8, 22);

        List<RoadSpec.Waypoint> wps = List.of(
                new RoadSpec.Waypoint("hall", 0, FEET_Y, 0),
                new RoadSpec.Waypoint("hilltop", 35, FEET_Y + 8, 20),
                new RoadSpec.Waypoint("village", 48, FEET_Y, 4)
        );
        RoadSpec spec = RoadSpec.gradedNetwork(wps, budget, List.of(farmPlot));
        return new Fixture(id, description, spec, w, expectedFeasible, expectedFailures);
    }

    /**
     * Gentle 1:2 terraced slope fixture (+4 blocks over 16 blocks, 2 blocks per rise step) that exercises bottom
     * half-slabs smoothly ascending and descending without jumping.
     */
    public static Fixture fixtureWave2GentleSlopeSlabs() {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        // Gentle 1:2 terrace rising +1 every 2 X columns: x=10..11 (+1), 12..13 (+2), 14..15 (+3), 16..34 (+4).
        w.fillHill(10, 11, -8, 8, 1);
        w.fillHill(12, 13, -8, 8, 2);
        w.fillHill(14, 15, -8, 8, 3);
        w.fillHill(16, 36, -8, 8, 4);

        RoadSpec spec = new RoadSpec(
                List.of(
                        new RoadSpec.Waypoint("base", 0, FEET_Y, 0),
                        new RoadSpec.Waypoint("terrace", 26, FEET_Y + 4, 0)
                ),
                2, 2, 32, 16,
                "cobblestone", "none", "cobblestone_slab", true, List.of());
        return new Fixture("W2_gentle_slab_terrace",
                "Gentle 1:2 terrace rising +4 blocks using bottom half-slabs only",
                spec, w, true, List.of());
    }

    // ---- Phase 7.1 Held-Out 5 Corridors (Preserved Unchanged) ----

    public static Fixture fixture1HallToVillageNarrowFord() {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        ProtectedZone field = ProtectedZone.columns("field", 10, -4, 20, 4);
        w.populateProtectedField(field);

        for (int z = -26; z <= 26; z++) {
            int x0, x1;
            if (z >= 7 && z <= 12) {
                x0 = 26; x1 = 29;
            } else {
                x0 = 23; x1 = 33;
            }
            w.fillStream(x0, x1, z, z);
        }
        w.placeTree(36, 8);
        w.placeTree(42, 4);
        w.set(34, DECK_Y, 9, CellKind.SOLID_NON_FULL_CLEARABLE);

        RoadSpec spec = RoadSpec.levelTwoWide("hall", 0, FEET_Y, 0, "village", 52, FEET_Y, 0, BUDGET, List.of(field));
        return new Fixture("F1_hall_to_village_narrow_ford",
                "52-block corridor: central protected crop field + stream narrowing to 4-block ford",
                spec, w, true, List.of());
    }

    public static Fixture fixture2WideMarshVsNarrowCrossing() {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        ProtectedZone vineyard = ProtectedZone.columns("vineyard", 14, -18, 30, -5);
        w.populateProtectedField(vineyard);

        for (int z = -26; z <= 26; z++) {
            int x0, x1;
            if (z >= 10 && z <= 16) {
                x0 = 30; x1 = 35;
            } else {
                x0 = 18; x1 = 43;
            }
            w.fillStream(x0, x1, z, z);
        }
        w.fillHill(8, 15, -3, 4, 1);
        w.placeTree(46, 11);

        RoadSpec spec = RoadSpec.levelTwoWide("hall", 0, FEET_Y, 0, "village", 64, FEET_Y, 0, BUDGET, List.of(vineyard));
        return new Fixture("F2_wide_marsh_vs_narrow_crossing",
                "64-block corridor: 26-block over-budget marsh on direct line, northern protected vineyard, southern 6-block crossing",
                spec, w, true, List.of());
    }

    public static Fixture fixture3DiagonalHillAndCreek() {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        ProtectedZone pasture = ProtectedZone.columns("pasture", 16, 10, 26, 20);
        w.populateProtectedField(pasture);

        for (int z = -24; z <= 60; z++) {
            int centerX = 36 - (z / 3);
            int halfW = (z >= 24 && z <= 34) ? 2 : 5;
            w.fillStream(centerX - halfW, centerX + halfW, z, z);
        }
        w.fillHill(8, 14, 1, 9, 1);
        w.placeTree(36, 28);

        RoadSpec spec = RoadSpec.levelTwoWide("hall", 0, FEET_Y, 0, "village", 48, FEET_Y, 36, BUDGET, List.of(pasture));
        return new Fixture("F3_diagonal_hill_and_creek",
                "60-block diagonal corridor: central protected pasture, natural hill on walking line, diagonal creek",
                spec, w, true, List.of());
    }

    public static Fixture fixture4TightBudgetDoubleChannel() {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        ProtectedZone wheatField = ProtectedZone.columns("wheat_field", 32, -4, 46, 8);
        w.populateProtectedField(wheatField);

        for (int z = -26; z <= 26; z++) {
            if (z >= -12 && z <= -7) {
                w.fillStream(18, 26, z, z);
                w.fillStream(52, 61, z, z);
            } else {
                w.fillStream(14, 27, z, z);
                w.fillStream(49, 63, z, z);
            }
        }
        w.placeTree(38, -9);
        w.placeTree(66, -6);

        RoadSpec spec = RoadSpec.levelTwoWide("hall", 0, FEET_Y, 0, "village", 76, FEET_Y, 0, BUDGET, List.of(wheatField));
        return new Fixture("F4_tight_budget_double_channel",
                "76-block corridor: dual braided channels (58 blocks direct vs 38 blocks via northern narrowings) + protected wheat field",
                spec, w, true, List.of());
    }

    public static Fixture fixture5InfeasibleBudgetProtectedWall() {
        SyntheticWorld w = new SyntheticWorld(DECK_Y);
        ProtectedZone sanctuary = ProtectedZone.columns("sanctuary_meadow", 15, -13, 41, -4);

        for (int z = -26; z <= 26; z++) {
            if (z >= -11 && z <= -6) {
                w.fillStream(24, 31, z, z);
                for (int x = 15; x <= 41; x++) {
                    if (x < 24 || x > 31) {
                        w.set(x, DECK_Y + 1, z, CellKind.PASSABLE_PLANT);
                    }
                }
            } else {
                w.fillStream(15, 41, z, z);
            }
        }

        RoadSpec spec = RoadSpec.levelTwoWide("hall", 0, FEET_Y, 0, "village", 56, FEET_Y, 0, BUDGET, List.of(sanctuary));
        return new Fixture("F5_infeasible_budget_and_protected",
                "56-block corridor: narrow crossing inside protected sanctuary; all legal detours need >=54 placed blocks > 48 budget",
                spec, w, false, List.of(ConstraintFailure.Kind.BUDGET_EXCEEDED, ConstraintFailure.Kind.PROTECTED_ZONE));
    }
}

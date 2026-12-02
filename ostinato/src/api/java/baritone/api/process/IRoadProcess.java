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

package baritone.api.process;

import java.util.List;
import java.util.Map;

/**
 * Ostinato: terrain-aware graded road &amp; multi-waypoint network planning, preview, guarded construction,
 * managed-supply pause/resume, and physical verification process.
 * Exposed through {@code baritone.api.*} so high-level drivers (e.g. TenorClef) can invoke road building and
 * supply replenishment without importing Ostinato internals.
 */
public interface IRoadProcess extends IBaritoneProcess {

    /**
     * Surveys the bounded corridor and plans a candidate alignment or multi-segment network without editing the world.
     *
     * @param specText road command arguments (same syntax as {@code #road plan ...})
     * @return human-readable preview, bill of materials, or exact infeasibility diagnosis
     */
    String plan(String specText);

    /**
     * Returns the current planned road preview and itemized bill of materials, or a status message if none is staged.
     */
    String preview();

    /**
     * Accepts the staged feasible road plan and begins guarded construction (refusing upfront if inventory is short).
     *
     * @return status summary or refusal reason
     */
    String accept();

    /**
     * Plans, previews, validates, and immediately starts building if the best alignment is feasible and stocked.
     * Fails before any world edits when infeasible.
     *
     * @param specText road command arguments (same syntax as {@code #road build ...})
     * @return preview + start status, or exact infeasibility diagnosis
     */
    String planAndBuild(String specText);

    /**
     * Re-verifies the completed physical deck, stair/slab orientation, headroom clearance, protected-plot integrity,
     * and bidirectional no-jump walkability across all waypoint pairs in the client-visible world.
     */
    String verify();

    /**
     * Returns current road build status, metrics (planner time, placed blocks, retries), and last outcome.
     */
    String status();

    /**
     * Cancels active or paused construction or clears any staged preview and releases all temporary guards.
     */
    String cancel();

    // ---- Wave 2 managed material supply & network telemetry (pure Java, no MC classes) ----

    /**
     * Accepts the staged feasible road plan in managed-supply mode: starts building immediately with available
     * inventory and pauses cleanly in {@link #isWaitingForMaterials()} whenever the next stage requires restocking.
     */
    default String acceptManagedSupply() {
        return accept();
    }

    /**
     * Resumes a paused road build after an external supply driver (e.g. TenorClef) has restocked inventory.
     */
    default String resumeAfterSupply() {
        return status();
    }

    /**
     * Aborts a paused or active road build due to an external supply shortfall and releases all guards cleanly.
     */
    default String failExternalSupply(String reason) {
        return cancel();
    }

    /** True when the builder is paused waiting for external material replenishment before the next stage. */
    default boolean isWaitingForMaterials() {
        return false;
    }

    /** True when the road build is actively building or paused waiting for material replenishment. */
    default boolean isBuildingOrWaiting() {
        return isActive() || isWaitingForMaterials();
    }

    /** True when the most recent {@link #plan(String)} succeeded with a feasible alignment/network. */
    default boolean hasFeasiblePlan() {
        return false;
    }

    /** Total itemized bill of materials (normalized block id -> count) for the staged/active plan. */
    default Map<String, Integer> plannedBillOfMaterials() {
        return Map.of();
    }

    /** Gross remaining materials required for all unfinished stages (normalized block id -> count). */
    default Map<String, Integer> remainingBillOfMaterials() {
        return Map.of();
    }

    /** Net additional materials needed beyond current player inventory to finish all remaining stages. */
    default Map<String, Integer> missingMaterials() {
        return Map.of();
    }

    /** Net additional materials needed beyond current player inventory just to execute the next stage. */
    default Map<String, Integer> nextStageMissingMaterials() {
        return Map.of();
    }

    /** Protected zone bounding boxes as {@code int[]{minX, minY, minZ, maxX, maxY, maxZ}} for external drivers. */
    default List<int[]> protectedZoneBoxes() {
        return List.of();
    }

    /** Planner runtime in milliseconds for the most recent plan, or -1 if none. */
    default double lastPlannerTimeMs() {
        return -1.0;
    }

    /** Total blocks placed so far in the current/last build. */
    default int actualPlacedBlocks() {
        return 0;
    }

    /** Total planned placed blocks in the staged/active plan. */
    default int plannedPlacedBlocks() {
        return 0;
    }

    /** Configured placed-block budget limit of the staged/active plan. */
    default int budgetLimit() {
        return 0;
    }

    /**
     * Terminal/live outcome of the most recent road request.
     */
    @Override
    default ProcessOutcome outcome() {
        return ProcessOutcome.NONE;
    }
}

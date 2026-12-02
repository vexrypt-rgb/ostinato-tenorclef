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

/**
 * Ostinato: finds the dark floor in the current selection where an ordinary hostile could spawn, lights it with
 * ordinary torches, and reports exactly what it could verify. Scope is ordinary darkness-based hostile ground spawns
 * only (see {@code baritone.spawn.SpawnRules}); it never certifies spawners, slimes or special-rule mobs.
 * Exposed through {@code baritone.api.*} so high-level drivers (e.g. TenorClef) can use it without Ostinato internals.
 */
public interface ISpawnProofProcess extends IBaritoneProcess {

    /** Pure-data summary of an unreachable dark pocket (no Minecraft classes). */
    record PocketInfo(int cells, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    }

    /**
     * Pure-data snapshot of a spawn-proof survey or completed lighting run, exposed through {@code baritone.api.*} so
     * multi-bot coordinators (TenorClef) can partition base-wide plans and merge settled verification reports without
     * depending on Ostinato internals or scraping formatted chat text.
     */
    record Snapshot(
            boolean ok,
            String error,
            String scope,
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ,
            int verifiedSafe,
            int remainingEligible,
            int unresolvedUnreachable,
            int unknown,
            int notSpawnable,
            int notSurface,
            int torchesPlanned,
            int torchesPlaced,
            int torchesOutsideBox,
            int rounds,
            boolean settled,
            boolean outOfTorches,
            int baselineGridTorches,
            int baselineGridPitch,
            int baselineAnchoredTorches,
            int baselineAnchoredPitch,
            int baselineNaiveTorches,
            int dugBlocks,
            int digOnlyDarkCells,
            int protectedBreakAttempts,
            int[] plannedTorchesXYZ,
            int[] darkReachableXYZ,
            List<PocketInfo> pockets,
            String note
    ) {
        public static Snapshot failed(String scope, String error) {
            return new Snapshot(false, error == null ? "failed" : error, scope == null ? "" : scope,
                    0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, 0, 0,
                    0, 0, 0, 0, false, false,
                    -1, 0, -1, 0, -1,
                    0, 0, 0,
                    new int[0], new int[0], List.of(), error == null ? "" : error);
        }
    }

    /**
     * Read-only: surveys the selection and plans torch cells without editing the world.
     *
     * @return the structured report plus the torch plan, or the reason it could not run
     */
    String survey();

    /**
     * Surveys, places torches inside the selection, waits for the client light to settle, rereads it, and repeats a
     * bounded number of rounds. Needs the bot to stand on a walkable cell inside exactly one selection.
     *
     * @return the start summary, or a refusal with zero world edits
     */
    String light();

    /** The latest finished report, or a message when there is none. */
    String report();

    /** Live phase, round, torch counts and last outcome. */
    String status();

    /** Stops placing, releases every guard and setting, and claims nothing verified. */
    String cancel();

    /** Explicit verified MC 26.3 rule scope quoted in every report. */
    default String ruleScope() {
        return "";
    }

    /**
     * Read-only structured survey and base-wide minimum-torch plan for an explicit 3D inclusive box, using only
     * client-visible loaded chunks and block light. Makes zero world edits.
     */
    default Snapshot surveyBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return Snapshot.failed(ruleScope(), "surveyBox not supported");
    }

    /**
     * Places torches strictly inside the given 3D inclusive sub-region box, waits for client block light to settle,
     * and rereads real client light before finishing.
     *
     * @param plannedTorchesXYZ  optional flat {@code [x0,y0,z0, ...]} base-wide planned torch cells inside this box;
     *                           pass {@code null} to plan locally for this box, or empty array to verify settled light only
     * @param allowLocalFallback when true, any reachable dark cells still remaining after placing {@code plannedTorchesXYZ}
     *                           and settling light receive bounded local follow-up rounds inside the box
     * @return start summary, or refusal message with zero world edits
     */
    default String lightRegion(int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                               int[] plannedTorchesXYZ, boolean allowLocalFallback) {
        return "lightRegion not supported";
    }

    /** Latest structured survey or finished-run snapshot, or {@code null} when none has completed yet. */
    default Snapshot lastSnapshot() {
        return null;
    }

    /** True while actively placing torches or waiting for client block light to settle. */
    default boolean isRunning() {
        return isActive();
    }

    /** Current ordinary torch count in the bot's client inventory. */
    default int torchCount() {
        return 0;
    }

    @Override
    default ProcessOutcome outcome() {
        return ProcessOutcome.NONE;
    }
}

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

/**
 * Ostinato: finds the dark floor in the current selection where an ordinary hostile could spawn, lights it with
 * ordinary torches, and reports exactly what it could verify. Scope is ordinary darkness-based hostile ground spawns
 * only (see {@code baritone.spawn.SpawnRules}); it never certifies spawners, slimes or special-rule mobs.
 * Exposed through {@code baritone.api.*} so high-level drivers (e.g. TenorClef) can use it without Ostinato internals.
 */
public interface ISpawnProofProcess extends IBaritoneProcess {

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

    @Override
    default ProcessOutcome outcome() {
        return ProcessOutcome.NONE;
    }
}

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

package baritone.swarm.rts;

import baritone.swarm.rts.BlueprintRepairSession.CellObservation;
import org.junit.Test;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/** Ostinato: a repair of more kinds than the hotbar holds goes to the builder in batches of a few kinds. */
public class BlueprintRepairBatchTest {

    private static final String[] KINDS = {"stone_bricks", "cobblestone", "oak_planks", "spruce_planks", "birch_planks",
            "bricks", "andesite", "diorite", "granite"};

    private static Set<String> kindsOf(Blueprint bp, Set<Long> keys) {
        Set<String> k = new HashSet<>();
        for (Blueprint.Cell c : bp.cells()) {
            if (keys.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                k.add(c.block());
            }
        }
        return k;
    }

    @Test
    public void builderGetsAtMostFiveKindsThenTheRest() {
        Blueprint bp = new Blueprint("batch");
        for (int i = 0; i < KINDS.length; i++) {
            bp.paint(i, 64, 0, KINDS[i]);
            bp.paint(i, 64, 1, KINDS[i]);
        }
        Map<Long, CellObservation> world = new HashMap<>();
        BlueprintRepairSession.WorldReader reader = (x, y, z) ->
                world.getOrDefault(Blueprint.cellKey(x, y, z), CellObservation.air());
        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, reader, null, 1, 3);

        BlueprintRepairSession.Action a = s.tick(reader, false, false);
        assertEquals(BlueprintRepairSession.ActionKind.START_BUILDER, a.kind());
        Set<String> first = kindsOf(bp, a.targetCells());
        assertEquals(BlueprintRepairSession.MAX_KINDS_PER_BATCH, first.size());
        assertEquals(2 * first.size(), a.targetCells().size());

        // while the builder works on the batch, it is not restarted with other kinds
        assertEquals(BlueprintRepairSession.ActionKind.NONE, s.tick(reader, true, false).kind());

        // the batch is placed; the next start carries only the kinds that are left
        for (Long key : a.targetCells()) {
            Blueprint.Cell c = bp.cells().stream().filter(cc -> Blueprint.cellKey(cc.x(), cc.y(), cc.z()) == key).findFirst().get();
            world.put(key, CellObservation.of(c.block(), Map.of()));
        }
        BlueprintRepairSession.Action next = null;
        for (int i = 0; i < 6 && (next == null || next.kind() != BlueprintRepairSession.ActionKind.START_BUILDER); i++) {
            next = s.tick(reader, false, false);
        }
        assertEquals(BlueprintRepairSession.ActionKind.START_BUILDER, next.kind());
        Set<String> second = kindsOf(bp, next.targetCells());
        assertEquals(KINDS.length - first.size(), second.size());
        second.retainAll(first);
        assertTrue(second.isEmpty());
    }
}

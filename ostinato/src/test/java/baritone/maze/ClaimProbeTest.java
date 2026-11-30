package baritone.maze;

import baritone.maze.BlockProbe.BlockKind;
import baritone.maze.ClaimProbe.Area;
import baritone.maze.ClaimProbe.State;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Ostinato: server land-claim filtering for backrooms and connected rooms. */
public class ClaimProbeTest {

    private static final BlockProbe SOLID = (x, y, z) -> BlockKind.SOLID;

    @Test
    public void areaSourcesDistinguishFreeClaimedAndUnknown() {
        ClaimProbe complete = ClaimProbe.areas(List.of(ClaimProbe.griefPrevention(10, 10, 20, 20)), true);
        assertEquals(State.FREE, complete.at(0, 0));
        assertEquals(State.CLAIMED, complete.at(15, 15));
        assertFalse(complete.blockedBox(0, 0, 5, 5));
        assertTrue(complete.blockedBox(18, 18, 25, 25));

        ClaimProbe partial = ClaimProbe.areas(List.of(ClaimProbe.griefPrevention(10, 10, 20, 20)), false);
        assertEquals(State.UNKNOWN, partial.at(0, 0));
        assertTrue(partial.blockedBox(0, 0, 5, 5));
        assertTrue(partial.blocked(15, 15));

        Area chunk = ClaimProbe.townyChunk(2, -1);
        assertEquals(32, chunk.minX());
        assertEquals(-16, chunk.minZ());
        assertEquals(47, chunk.maxX());
        assertEquals(-1, chunk.maxZ());
        assertEquals("Towny", chunk.source());
    }

    @Test
    public void openProbeChangesNothing() {
        assertEquals(State.FREE, ClaimProbe.OPEN.at(12345, -6789));
        assertFalse(ClaimProbe.backroomsBlocked(ClaimProbe.OPEN, 3, 4));
        assertFalse(ClaimProbe.roomBlocked(ClaimProbe.OPEN, MazePlanner.layout(1, 0, 0, 8, 20, 8)));
    }

    @Test
    public void cellFilterCombinesMazeMapAndServerClaims() {
        MazeMap map = new MazeMap(MazeSwarmBus.Nop.INSTANCE);
        ClaimProbe server = ClaimProbe.areas(List.of(ClaimProbe.plot(
                MazeSeed.originX(1), MazeSeed.originZ(1),
                MazeSeed.originX(1) + MazePlanner.SIZE_X - 1,
                MazeSeed.originZ(1) + MazePlanner.SIZE_Z - 1)), true);
        MazePlanner.CellClaims filter = ClaimProbe.cellFilter(map, server);

        assertFalse(filter.claimed(0, 0));
        assertTrue(filter.claimed(1, 1));
        assertTrue(map.claim(2, 2, 1L, "yellow_office", "bot"));
        assertTrue(filter.claimed(2, 2));
    }

    @Test
    public void placeOpenSkipsAServerClaimedCell() {
        Area cell = ClaimProbe.plot(MazeSeed.originX(0), MazeSeed.originZ(0),
                MazeSeed.originX(0) + MazePlanner.SIZE_X - 1,
                MazeSeed.originZ(0) + MazePlanner.SIZE_Z - 1);
        ClaimProbe server = ClaimProbe.areas(List.of(cell), true);
        MazePlanner.CellClaims filter = ClaimProbe.cellFilter(null, server);

        MazePlanner.Attempt open = MazePlanner.placeOpen(1L, 0, 0, 20, -64, 320, SOLID, null, 0);
        assertTrue(open.refusal, open.ok());
        MazePlanner.Attempt blocked = MazePlanner.placeOpen(1L, 0, 0, 20, -64, 320, SOLID, filter, 0);
        assertFalse(blocked.ok());
        assertEquals("every nearby cell is already claimed", blocked.refusal);
    }

    @Test
    public void connectedFirstRoomAndFrontierSkipClaims() {
        ClaimProbe everyCell = ClaimProbe.areas(List.of(ClaimProbe.plot(-512, -512, 512, 512)), true);
        List<String> why = new ArrayList<>();
        assertNull(ConnectedPlan.firstRoom(0, 0, 0, 40, -64, 320, SOLID, why, everyCell));
        assertTrue(why.toString(), why.stream().anyMatch(s -> s.contains("claimed")));

        why.clear();
        ConnectedPlan.First first = ConnectedPlan.firstRoom(0, 0, 0, 40, -64, 320, SOLID, why);
        assertNotNull(first);
        ConnectedPlan.Complex c = first.complex();
        c.put(ConnectedPlan.first(c, 0, 0, first.originY()).room);
        ConnectedPlan.Choice choice = ConnectedPlan.next(c, SOLID, (x, z) -> 64, -64, 320, 64, everyCell);
        assertTrue(choice.why(), choice.parentDir() < 0);
        assertTrue(choice.why(), choice.why().contains("claimed"));
    }
}

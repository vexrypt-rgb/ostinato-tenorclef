package baritone.pathing.kinematic;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * LivingEntity.travelInAir (26.3): on a client, when Level.hasChunkAt(posBelow) is false the vertical movement is set
 * to -0.1 instead of losing gravity (0 at or below getMinY), then the 0.98 drag applies. A world that cannot tell keeps
 * gravity everywhere, so every existing PlayerSim user is unchanged.
 */
public class PlayerSimUnloadedChunkTest {

    private static PlayerSim.World empty(boolean loaded, int minY) {
        return new PlayerSim.World() {
            @Override
            public void collect(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, List<double[]> out) {
            }

            @Override
            public float slipperiness(int x, int y, int z) {
                return 0.6f;
            }

            @Override
            public boolean chunkLoaded(int x, int y, int z) {
                return loaded;
            }

            @Override
            public int minY() {
                return minY;
            }
        };
    }

    @Test
    public void overAChunkTheClientLacksTheFallIsFixed() {
        PlayerSim s = new PlayerSim(empty(false, -64));
        s.x = 0.5;
        s.y = 70.0;
        s.z = 0.5;
        s.tick(0f, false, false, false);
        assertEquals("no move from rest", 70.0, s.y, 0.0);
        assertEquals("-0.1 then the 0.98 drag", -0.1 * (double) 0.98f, s.vy, 0.0);
        s.tick(0f, false, false, false);
        assertEquals(70.0 - 0.1 * (double) 0.98f, s.y, 1e-12);
        assertEquals("fixed, not accumulating", -0.1 * (double) 0.98f, s.vy, 0.0);
    }

    @Test
    public void atTheBottomOfTheWorldItStops() {
        PlayerSim s = new PlayerSim(empty(false, 80));
        s.x = 0.5;
        s.y = 70.0;
        s.z = 0.5;
        s.vy = -0.5;
        s.tick(0f, false, false, false);
        assertEquals(0.0, s.vy, 0.0);
    }

    @Test
    public void aLoadedChunkKeepsGravity() {
        PlayerSim s = new PlayerSim(empty(true, -64));
        s.x = 0.5;
        s.y = 70.0;
        s.z = 0.5;
        s.tick(0f, false, false, false);
        assertEquals((0.0 - 0.08) * (double) 0.98f, s.vy, 0.0);
    }
}

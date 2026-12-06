package baritone.headless;

import baritone.pathing.kinematic.BsiWorld;
import baritone.pathing.kinematic.PlayerSim;

import java.util.List;

/**
 * Ostinato: the bot's own body as vanilla's client level sees it. Blocks come from {@link BsiWorld} over the bot's
 * chunk store, and the store also says which chunks the client has, so a body over a chunk it has not received falls
 * the way LivingEntity.travelInAir makes a client one fall (Level.hasChunkAt false: -0.1 per tick, none below minY).
 * Per bot: it holds only that bot's block interface and store.
 */
final class HeadlessSimWorld implements PlayerSim.World {

    private final BsiWorld blocks;
    private final HeadlessChunkStore store;

    HeadlessSimWorld(HeadlessBlockStateInterface bsi) {
        this.blocks = new BsiWorld(bsi);
        this.store = bsi.store();
    }

    @Override
    public void collect(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, List<double[]> out) {
        blocks.collect(minX, minY, minZ, maxX, maxY, maxZ, out);
    }

    @Override
    public float slipperiness(int x, int y, int z) {
        return blocks.slipperiness(x, y, z);
    }

    @Override
    public boolean bouncy(int x, int y, int z) {
        return blocks.bouncy(x, y, z);
    }

    @Override
    public float bounce(int x, int y, int z) {
        return blocks.bounce(x, y, z);
    }

    @Override
    public boolean water(int x, int y, int z) {
        return blocks.water(x, y, z);
    }

    @Override
    public boolean climbable(int x, int y, int z) {
        return blocks.climbable(x, y, z);
    }

    @Override
    public float speedFactor(int x, int y, int z) {
        return blocks.speedFactor(x, y, z);
    }

    @Override
    public float jumpFactor(int x, int y, int z) {
        return blocks.jumpFactor(x, y, z);
    }

    @Override
    public boolean sticky(int x, int y, int z) {
        return blocks.sticky(x, y, z);
    }

    @Override
    public boolean cellBoxes(int x, int y, int z, List<double[]> out) {
        return blocks.cellBoxes(x, y, z, out);
    }

    @Override
    public boolean chunkLoaded(int x, int y, int z) {
        return store.isChunkLoaded(x >> 4, z >> 4);
    }

    @Override
    public int minY() {
        return store.minSection() << 4;
    }
}

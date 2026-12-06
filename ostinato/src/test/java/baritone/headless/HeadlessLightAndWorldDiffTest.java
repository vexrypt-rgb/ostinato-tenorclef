package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.login.ClientLoginPacketListener;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import org.junit.BeforeClass;
import org.junit.Test;

import javax.crypto.Cipher;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Verifies:
 * <ol>
 *   <li>Opt-in {@code keepLight} block/sky light storage in {@link HeadlessChunkStore} and {@link HeadlessLevel#getBrightness}.</li>
 *   <li>Bounded memory &amp; LRU eviction plus incremental sequence diffing in {@link HeadlessWorldDiffTracker}.</li>
 *   <li>Real-time fleet scaling up &amp; graceful non-leader scaling down in {@link HeadlessFleetController#scaleTo}.</li>
 * </ol>
 */
public class HeadlessLightAndWorldDiffTest {

    private static RegistryAccess.Frozen registries;

    @BeforeClass
    public static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    @Test
    public void keepLightReadsRealDecodedBlockLightAndTracksSettleVersion() {
        HeadlessChunkStore store = new HeadlessChunkStore();
        store.setKeepLight(true);
        store.createEmptyChunk(0, 0);
        store.setBlockState(new BlockPos(4, 63, 4), Blocks.STONE.defaultBlockState());

        HeadlessLevel level = HeadlessLevel.create(store, registries);
        assertEquals(0, level.getBrightness(LightLayer.BLOCK, new BlockPos(4, 64, 4)));

        long before = store.lightUpdates();
        store.setBlockLight(4, 64, 4, 14);
        assertTrue("lightUpdates must increment on light update", store.lightUpdates() > before);
        assertEquals(14, level.getBrightness(LightLayer.BLOCK, new BlockPos(4, 64, 4)));
        assertEquals(14, level.getRawBrightness(new BlockPos(4, 64, 4), 0));

        // Disabling keepLight returns 0 without crashing
        store.setKeepLight(false);
        assertEquals(0, level.getBrightness(LightLayer.BLOCK, new BlockPos(4, 64, 4)));
    }

    @Test
    public void worldDiffTrackerBoundsSectionsWithLruEvictionAndReplaysDiffs() {
        HeadlessWorldDiffTracker tracker = new HeadlessWorldDiffTracker(20, 512);
        assertEquals(0L, tracker.currentSeq());

        // Write into 35 distinct 16x16x16 sections -> must stay <= 20 sections via LRU eviction
        for (int s = 0; s < 35; s++) {
            tracker.recordBlockName(s * 16 + 1, 64, 1, "stone_bricks");
        }
        assertTrue("sections must stay bounded at <= 20, got " + tracker.sectionCount(),
                tracker.sectionCount() <= 20);
        assertTrue("expected LRU evictions", tracker.evictedSections() >= 15);
        assertEquals(35L, tracker.currentSeq());

        JsonObject snap = tracker.snapshotJson(20);
        assertEquals(35L, snap.get("seq").getAsLong());
        assertTrue(snap.getAsJsonArray("palette").size() >= 2);
        assertTrue(snap.getAsJsonArray("sections").size() <= 20);

        // Incremental diffs since seq 30 returns exactly 5 block changes (4 ints each = 20 entries)
        JsonObject diff = tracker.diffsJson(30L, 100);
        assertFalse(diff.get("reset").getAsBoolean());
        JsonArray entries = diff.getAsJsonArray("diffs");
        assertEquals(20, entries.size());
        assertEquals(35L, diff.get("nextSeq").getAsLong());
    }

    @Test
    public void realTimeFleetScaleUpAndGracefulScaleDownPreservesLeader() {
        HeadlessTickScheduler scheduler = new HeadlessTickScheduler(2);
        try {
            List<String> created = new ArrayList<>();
            HeadlessFleetController fleet = new HeadlessFleetController(
                    scheduler,
                    null,
                    "127.0.0.1",
                    25565,
                    Path.of("build/tmp/test-scale"),
                    (account, ctx, host, port) -> {
                        created.add(account.username());
                        HeadlessTransport transport = new NoOpTransport();
                        HeadlessBot bot = new HeadlessBot(
                                transport, host, port,
                                account.username(), account.uuid(),
                                registries, ctx, "");
                        return new HeadlessFleetController.SpawnedBot(bot, transport);
                    });

            JsonObject up1 = fleet.scaleTo(4, 0, "CityBot");
            assertEquals(4, up1.get("current").getAsInt());
            assertEquals(4, fleet.botCount());
            String leader = fleet.listBots().get(0).id();
            fleet.swarmBus().setLeader(leader);

            // Scale up live to 10 bots
            JsonObject up2 = fleet.scaleTo(10, 0, "CityBot");
            assertEquals(10, up2.get("current").getAsInt());
            assertEquals(6, up2.get("spawnedCount").getAsInt());
            assertEquals(10, fleet.botCount());
            assertEquals(10, fleet.targetBotCount());

            // Scale down live to 5 bots -> leader must survive
            JsonObject down = fleet.scaleTo(5, 0, "CityBot");
            assertEquals(5, down.get("current").getAsInt());
            assertEquals(5, down.get("stoppedCount").getAsInt());
            assertNotNull("leader must be preserved on scale-down", fleet.getBot(leader));

            fleet.stopAllBots();
        } finally {
            scheduler.stop();
        }
    }

    private static final class NoOpTransport implements HeadlessTransport {
        private volatile boolean open = true;
        @Override public void initiate(String host, int port, ClientLoginPacketListener loginListener) {}
        @Override public void send(Packet<?> packet) {}
        @Override public void setupInbound(ProtocolInfo<?> info, PacketListener listener) {}
        @Override public void setupOutbound(ProtocolInfo<?> info) {}
        @Override public void setupCompression(int threshold, boolean rejectBadPackets) {}
        @Override public void setupEncryption(Cipher decryptCipher, Cipher encryptCipher) {}
        @Override public void disconnect(String reason) { open = false; }
        @Override public void tick() {}
        @Override public boolean isConnected() { return open; }
    }
}

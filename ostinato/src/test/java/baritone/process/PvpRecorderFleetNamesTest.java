package baritone.process;

import baritone.headless.HeadlessChunkStore;
import baritone.headless.HeadlessLevel;
import baritone.headless.HeadlessPlayer;
import baritone.headless.HeadlessRuntime;
import com.mojang.authlib.GameProfile;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: two bots in one JVM that fight the same target name in the same second used to write one file, the second
 * truncating the first. A fleet recorder names its bot and numbers its fights, so none of them share a name.
 */
public class PvpRecorderFleetNamesTest {

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
    }

    private static HeadlessPlayer player(HeadlessLevel level, String name) {
        return new HeadlessPlayer(level, new GameProfile(UUID.nameUUIDFromBytes(name.getBytes()), name));
    }

    @Test
    public void fleetRecordersNeverShareAFileName() throws IOException {
        Path dir = Files.createTempDirectory("pvp-fleet-names");
        HeadlessLevel level = HeadlessLevel.create(new HeadlessChunkStore(), HeadlessRuntime.sharedRegistries());
        HeadlessPlayer foe = player(level, "Foe");
        PvpRecorder a = new PvpRecorder(dir, "BotA"), b = new PvpRecorder(dir, "BotB");
        HeadlessPlayer meA = player(level, "BotA"), meB = player(level, "BotB");
        for (int fight = 0; fight < 3; fight++) {
            a.begin(meA, foe, "t");
            b.begin(meB, foe, "t");
            assertTrue("recording is on", a.active() && b.active());
            a.end(meA, "lost");
            b.end(meB, "lost");
        }
        List<String> names;
        try (Stream<Path> files = Files.list(dir)) {
            names = files.map(p -> p.getFileName().toString()).sorted().collect(Collectors.toList());
        }
        assertEquals("six fights, six files: " + names, 6, names.size());
        assertEquals(6, names.stream().distinct().count());
        assertTrue(names.stream().anyMatch(n -> n.contains("-BotA-3-Foe")));
        assertTrue(names.stream().anyMatch(n -> n.contains("-BotB-1-Foe")));
    }

    @Test
    public void theClientRecorderKeepsItsOwnName() throws IOException {
        Path dir = Files.createTempDirectory("pvp-client-name");
        HeadlessLevel level = HeadlessLevel.create(new HeadlessChunkStore(), HeadlessRuntime.sharedRegistries());
        PvpRecorder client = new PvpRecorder(dir); // the spectator-log constructor: no bot id
        client.begin(player(level, "Me"), player(level, "Foe"), "t");
        client.end(player(level, "Me"), "lost");
        try (Stream<Path> files = Files.list(dir)) {
            String name = files.findFirst().orElseThrow().getFileName().toString();
            assertTrue(name, name.matches("fight-\\d{8}-\\d{6}-Foe\\.log\\.gz"));
        }
    }
}

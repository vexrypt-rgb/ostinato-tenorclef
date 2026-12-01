package baritone.headless;

import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/** Ostinato: each bot's packet log is its own file, stamped with its own tick. */
public class HeadlessPacketLogTest {

    @org.junit.Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void oneFilePerBotWithItsOwnTick() throws Exception {
        HeadlessRuntime.ensureBootstrapped();
        String before = System.getProperty("ostinato.packetLogDir");
        Path dir = tmp.getRoot().toPath();
        System.setProperty("ostinato.packetLogDir", dir.toString());
        try {
            HeadlessPacketLog a = HeadlessPacketLog.open("A");
            HeadlessPacketLog b = HeadlessPacketLog.open("B");
            a.tick(5);
            b.tick(41);
            a.outbound(ServerboundClientTickEndPacket.INSTANCE);
            b.outbound(ServerboundClientTickEndPacket.INSTANCE);
            a.outbound(ServerboundClientTickEndPacket.INSTANCE);
            a.close();
            b.close();
            List<String> la = Files.readAllLines(dir.resolve("A.log"));
            List<String> lb = Files.readAllLines(dir.resolve("B.log"));
            assertEquals(List.of("t=5 OUT ClientTickEnd", "t=5 OUT ClientTickEnd"), la);
            assertEquals(List.of("t=41 OUT ClientTickEnd"), lb);
        } finally {
            if (before == null) System.clearProperty("ostinato.packetLogDir");
            else System.setProperty("ostinato.packetLogDir", before);
        }
        assertNull("off without the property", HeadlessPacketLog.open("C"));
    }
}

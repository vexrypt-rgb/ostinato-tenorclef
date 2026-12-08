package baritone.process;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import static org.junit.Assert.*;

/** Ostinato: the model and autotune a release carries (tools/academy/bundle.py). */
public class PvpBundleTest {

    @Test
    public void theBundledModelLoadsInThisBuild() throws Exception {
        CombatGateModel m = CombatGateModel.bundled(); // throws if missing or trained on other features
        assertNotNull(m.name());
    }

    @Test
    public void aPlayerWithNoFileStartsFromTheBundledAutotune() throws Exception {
        Path none = Files.createTempDirectory("pvpbundle").resolve("autotune.txt");
        List<String> lines = PvpProcess.startingLines(none);
        assertFalse(lines.isEmpty());
        assertTrue("a client context is bundled", lines.stream().anyMatch(l -> l.startsWith("sctx=sword/player ")));
    }

    @Test
    public void aPlayersOwnFileWins() throws Exception {
        Path own = Files.createTempDirectory("pvpbundle").resolve("autotune.txt");
        Files.write(own, List.of("spsa 1"), StandardCharsets.UTF_8);
        assertEquals(List.of("spsa 1"), PvpProcess.startingLines(own));
    }

    @Test
    public void aClientSpsaTakesTheBundledTrustedValues() throws Exception {
        List<String> lines = PvpProcess.startingLines(Files.createTempDirectory("pvpbundle").resolve("autotune.txt"));
        String sword = lines.stream().filter(l -> l.startsWith("sctx=sword/player ")).findFirst().orElseThrow();
        List<CombatPolicy.Tuned> knobs = FleetSpsa.knobsOf(new CombatPolicy());
        CombatSpsa s = new CombatSpsa(knobs, l -> {}, new Random(1));
        assertTrue(s.load(lines) > 0);
        int checked = 0;
        for (String part : sword.split(" ")) {
            if (!part.startsWith("sk=")) continue;
            String[] f = part.substring(3).split(":");
            int knob = -1;
            for (int i = 0; i < knobs.size(); i++) if (knobs.get(i).name.equals(f[0])) knob = i;
            if (knob < 0) continue;
            assertEquals(f[0], Integer.parseInt(f[2]), s.trusted("sword/player", knob));
            checked++;
        }
        assertTrue(checked > 0);
    }
}

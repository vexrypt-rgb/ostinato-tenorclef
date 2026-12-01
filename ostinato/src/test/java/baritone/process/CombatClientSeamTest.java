package baritone.process;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.Assert.assertTrue;

/**
 * Ostinato: the PvP modules reach the keyboard, the crosshair, the screens and the connection only through
 * {@code ICombatInput} / {@code ICombatWorld}, so a headless bot can supply its own. This fails the build when a
 * client type, a {@code Minecraft} handle or the static {@code ControlInput} mailbox comes back into them.
 * <p>
 * The one exception is {@code CombatAim.press(KeyMapping)}, which the PvE and Bastion processes still call; no PvP
 * module calls it.
 */
public class CombatClientSeamTest {

    private static final Path DIR = Paths.get("src/main/java/baritone/process");
    private static final String[] BANNED = {"net.minecraft.client", ".minecraft()", "ControlInput", "KeyMapping", "BaritoneProcessHelper"};

    @Test
    public void pvpModulesTouchNoClientType() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.list(DIR)) {
            for (Path f : (Iterable<Path>) files.filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(".java") && (n.startsWith("Combat") || n.startsWith("Pvp"));
            }).sorted()::iterator) {
                String name = f.getFileName().toString();
                List<String> lines = Files.readAllLines(f);
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    String t = line.trim();
                    if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) continue;
                    if (name.equals("CombatAim.java") && (line.contains("KeyMapping") || line.contains("ControlInput"))) continue;
                    for (String banned : BANNED) {
                        if (line.contains(banned)) found.add(name + ":" + (i + 1) + " " + t);
                    }
                }
            }
        }
        assertTrue("client references in the PvP modules (use ctx.combatInput()/combatWorld()):\n" + String.join("\n", found), found.isEmpty());
    }
}

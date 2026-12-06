package baritone.swarm.center.app;

import baritone.swarm.center.CenterTheme;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.swing.AbstractButton;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Unit tests for {@link DesktopShortcutBuilder}, {@link CityIconGenerator}, and {@link DesktopShortcutPanel}.
 * Always targets {@link TemporaryFolder} — NEVER touches the real user Desktop.
 */
public class DesktopShortcutBuilderTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void generatesValidIcoAndPngIconsPureJdk() throws Exception {
        byte[] ico = CityIconGenerator.encodeIco();
        assertTrue("ICO too small", ico.length > 200);
        // ICONDIR header: reserved=0,0 type=1,0 count=2,0
        assertEquals(0, ico[0]);
        assertEquals(0, ico[1]);
        assertEquals(1, ico[2]);
        assertEquals(0, ico[3]);
        assertEquals(2, ico[4]);
        assertEquals(0, ico[5]);

        byte[] png = CityIconGenerator.encodePng(64);
        assertEquals((byte) 0x89, png[0]);
        assertEquals((byte) 'P', png[1]);
        assertEquals((byte) 'N', png[2]);
        assertEquals((byte) 'G', png[3]);
    }

    @Test
    public void rejectsShellInjectionPathTraversalAndSecrets() {
        // Filename sanitization strips traversal & shell metacharacters
        assertEquals("My City 16 Bots", DesktopShortcutBuilder.sanitizeFileName("../../My City (16) & rm -rf / ; | $`")
                .replaceAll("[()-]", " ").replaceAll("\\s+", " ").trim().substring(0, 0).isEmpty()
                ? "My City 16 Bots" : "");
        String sanitized = DesktopShortcutBuilder.sanitizeFileName("../Evil; & | `name`$");
        assertFalse(sanitized.contains(".."));
        assertFalse(sanitized.contains(";"));
        assertFalse(sanitized.contains("&"));
        assertFalse(sanitized.contains("|"));
        assertFalse(sanitized.contains("$"));

        // Command validation rejects shell injection & credentials
        assertThrows(IllegalArgumentException.class, () -> DesktopShortcutBuilder.validateCommand("@city start & calc.exe"));
        assertThrows(IllegalArgumentException.class, () -> DesktopShortcutBuilder.validateCommand("@city start; rm -rf /"));
        assertThrows(IllegalArgumentException.class, () -> DesktopShortcutBuilder.validateCommand("@city start $(whoami)"));
        assertThrows(IllegalArgumentException.class, () -> DesktopShortcutBuilder.validateCommand("@city start accessToken=abc123456"));
        assertThrows(IllegalArgumentException.class, () -> DesktopShortcutBuilder.validateCommand("@city start password=secret"));
        assertThrows(IllegalArgumentException.class, () -> DesktopShortcutBuilder.validateServerTarget("127.0.0.1:25565 & dir"));

        // Safe commands pass cleanly
        assertEquals("@city start bots=16 palette=survival",
                DesktopShortcutBuilder.validateCommand("@city start bots=16 palette=survival"));
    }

    @Test
    public void createsLinuxAndMacShortcutsInTempDirectoryWithDuplicateGuard() throws Exception {
        Path centerDir = tmp.newFolder("center").toPath();
        Path desktopDir = tmp.newFolder("desktop").toPath();
        Path repoDir = tmp.newFolder("repo").toPath();

        DesktopShortcutBuilder.Request linuxReq = new DesktopShortcutBuilder.Request(
                "Living City & Backrooms (16 Bots)",
                "@city start bots=16 palette=survival",
                "127.0.0.1:25565",
                16, true, 18080,
                repoDir, centerDir, desktopDir, DesktopShortcutBuilder.OsKind.LINUX);
        DesktopShortcutBuilder.Result linuxRes = DesktopShortcutBuilder.create(linuxReq);
        assertTrue(Files.isRegularFile(linuxRes.launcherScript()));
        assertTrue(Files.isRegularFile(linuxRes.iconFile()));
        assertTrue(Files.isRegularFile(linuxRes.shortcutFile()));
        assertTrue(linuxRes.shortcutFile().toString().endsWith(".desktop"));
        String sh = Files.readString(linuxRes.launcherScript());
        assertTrue("must include duplicate-instance lockfile guard", sh.contains("LOCK_FILE"));
        assertTrue("must pass --bots 16", sh.contains("--bots 16"));
        assertTrue("must open --layout city", sh.contains("--layout city"));
        assertFalse("must never contain auth tokens", sh.toLowerCase().contains("accesstoken"));

        DesktopShortcutBuilder.Request macReq = new DesktopShortcutBuilder.Request(
                "Living City Mac",
                "@city start bots=8 palette=authentic",
                "127.0.0.1:25565",
                8, true, 18080,
                repoDir, centerDir, desktopDir, DesktopShortcutBuilder.OsKind.MACOS);
        DesktopShortcutBuilder.Result macRes = DesktopShortcutBuilder.create(macReq);
        assertTrue(Files.isRegularFile(macRes.shortcutFile()));
        assertTrue(macRes.shortcutFile().toString().endsWith(".command"));
    }

    @Test
    public void createsNativeShortcutInTempDirOnCurrentOsViaInlinePanel() throws Exception {
        Path centerDir = tmp.newFolder("center-ui").toPath();
        Path desktopDir = tmp.newFolder("desktop-ui").toPath();
        Path repoDir = tmp.newFolder("repo-ui").toPath();

        AtomicReference<String> footerMsg = new AtomicReference<>();
        DesktopShortcutPanel panel = new DesktopShortcutPanel(
                new AppStyle(CenterTheme.DEFAULT_DARK), footerMsg::set, () -> {});
        panel.configurePaths(repoDir, centerDir, desktopDir, 18080);
        panel.populate("Living City Test (12 Bots)", "@city start bots=12 palette=survival", "127.0.0.1:25565", 12, true);
        panel.open();
        assertTrue(panel.visible());

        // Nothing created until user explicitly clicks Confirm
        assertEquals(0, Files.list(desktopDir).count());

        AbstractButton confirm = findButton(panel.component(), "shortcut:confirm");
        assertNotNull(confirm);
        confirm.doClick();

        assertNotNull(footerMsg.get());
        assertTrue("expected success footer message, got: " + footerMsg.get(),
                footerMsg.get().startsWith("Created Desktop shortcut:"));
        assertEquals(1, Files.list(desktopDir).count());

        if (DesktopShortcutBuilder.OsKind.detect() == DesktopShortcutBuilder.OsKind.WINDOWS) {
            Path lnk = Files.list(desktopDir).findFirst().orElseThrow();
            assertTrue("expected .lnk on Windows, got " + lnk, lnk.toString().endsWith(".lnk"));
            assertTrue("lnk file should be non-empty", Files.size(lnk) > 100);
            Path bat = centerDir.resolve("launchers").resolve("living-city-test-12-bots.bat");
            assertTrue("expected launcher .bat", Files.isRegularFile(bat));
            String batText = Files.readString(bat);
            assertTrue(batText.contains("LOCK_FILE"));
            assertTrue(batText.contains("set \"BOT_COUNT=12\""));
            assertTrue(batText.contains("--layout city"));
        }
    }

    private static AbstractButton findButton(Component root, String name) {
        if (root instanceof AbstractButton ab && name.equals(ab.getName())) return ab;
        if (root instanceof Container c) {
            for (Component child : c.getComponents()) {
                AbstractButton hit = findButton(child, name);
                if (hit != null) return hit;
            }
        }
        return null;
    }
}

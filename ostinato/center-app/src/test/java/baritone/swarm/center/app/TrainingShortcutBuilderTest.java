package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import baritone.swarm.center.app.fake.FakeCommandPort;
import baritone.swarm.center.feed.BenchmarkFeed;
import baritone.swarm.center.feed.Json;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.swing.AbstractButton;
import javax.swing.JSpinner;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Ostinato: the training Desktop shortcut: its settings, its launchers, and its form. Writes only under a temporary folder. */
public class TrainingShortcutBuilderTest {

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private TrainingShortcutBuilder.Request request(Path root, DesktopShortcutBuilder.OsKind os, int bots, boolean bench) {
        return new TrainingShortcutBuilder.Request("Ostinato Training", "127.0.0.1:25566", "127.0.0.1:25576", bots, 6, 10, 36,
                18085, bench, true, root.resolve("repo"), root.resolve("center"), root.resolve("Desktop"), os);
    }

    @Test
    public void settingsAreCheckedAndClamped() throws Exception {
        Path root = tmp.newFolder().toPath();
        TrainingShortcutBuilder.Settings s = TrainingShortcutBuilder.settings(request(root, DesktopShortcutBuilder.OsKind.LINUX, 91, false));
        assertEquals("a 1v1 needs two bots: an odd count is rounded down", 90, s.bots());
        assertEquals(25576, s.rconPort());
        assertEquals("-Dostinato.rcon.host=127.0.0.1 -Dostinato.rcon.port=25576 -Dostinato.pvp.logdir=headless-bot-logs/pvp/fights"
                + " -Dostinato.academy.concurrent=36", s.jvmProps());
        assertEquals("--bots 90 --prefix Trainee --host 127.0.0.1 --port 25566 --control-port 18085 --tick-threads 6"
                + " --stagger-ms 200 --seconds 0 --no-stdin", s.fleetArgs());
        assertEquals("{\"from\":10,\"to\":90,\"stepBy\":8}", s.benchmarkJson());

        // RCON on the server's host and port 25575 when left out; a bare host gets 25575 too
        TrainingShortcutBuilder.Request noRcon = new TrainingShortcutBuilder.Request("T", "mc.example.org:25565", "", 8, 0, 0, 0, 0,
                false, false, root, root, root, DesktopShortcutBuilder.OsKind.LINUX);
        TrainingShortcutBuilder.Settings d = TrainingShortcutBuilder.settings(noRcon);
        assertEquals("mc.example.org", d.rconHost());
        assertEquals(25575, d.rconPort());
        assertEquals(1, d.tickThreads());
        assertEquals(1, d.heapGb());
        assertEquals(1, d.fights());
        assertEquals(18085, d.controlPort());
        assertEquals("{\"from\":8,\"to\":8,\"stepBy\":2}", d.benchmarkJson());

        // the same checks as the city shortcut: no shell metacharacters anywhere they could reach a script
        for (String bad : new String[]{"127.0.0.1;rm -rf /", "host$(id):25565", "a&b:25565"}) {
            assertThrows(IllegalArgumentException.class, () -> TrainingShortcutBuilder.settings(new TrainingShortcutBuilder.Request(
                    "T", bad, "", 8, 4, 4, 4, 18085, false, false, root, root, root, DesktopShortcutBuilder.OsKind.LINUX)));
            assertThrows(IllegalArgumentException.class, () -> TrainingShortcutBuilder.settings(new TrainingShortcutBuilder.Request(
                    "T", "127.0.0.1:25565", bad, 8, 4, 4, 4, 18085, false, false, root, root, root, DesktopShortcutBuilder.OsKind.LINUX)));
        }
    }

    @Test
    public void linuxShortcutStartsTheFleetSizedByHandAndWritesNoPassword() throws Exception {
        Path root = tmp.newFolder().toPath();
        DesktopShortcutBuilder.Result r = TrainingShortcutBuilder.create(request(root, DesktopShortcutBuilder.OsKind.LINUX, 90, true));
        assertTrue(Files.isRegularFile(r.launcherScript()));
        assertTrue(Files.isRegularFile(r.iconFile()));
        assertEquals(root.resolve("Desktop").resolve("Ostinato Training.desktop").toAbsolutePath(), r.shortcutFile());
        assertTrue(Files.isExecutable(r.launcherScript()));
        String sh = Files.readString(r.launcherScript());
        assertTrue(sh, sh.contains("export HEAP_MAX=10g\n"));
        assertTrue(sh, sh.contains("export OSTINATO_JVM_PROPS='-Dostinato.rcon.host=127.0.0.1 -Dostinato.rcon.port=25576"));
        assertTrue(sh, sh.contains("/scripts/start-headless-multi.sh\" --bots 90 --prefix Trainee --host 127.0.0.1 --port 25566"
                + " --control-port 18085 --tick-threads 6"));
        assertTrue(sh, sh.contains("--data '{\"from\":10,\"to\":90,\"stepBy\":8}' \"http://127.0.0.1:$CTRL_PORT/benchmark/start\""));
        assertTrue(sh, sh.contains("--args=\"--control-port $CTRL_PORT --layout academy\""));
        // the password: read at run time from the variable or the file, never written
        assertTrue(sh, sh.contains("PASSWORD_FILE=\"$SCRIPT_DIR/../rcon-password\""));
        assertTrue(sh, sh.contains("export OSTINATO_RCON_PASSWORD=\"${OSTINATO_RCON_PASSWORD:-}\""));
        assertFalse(sh, sh.contains("rcon.password"));
        assertFalse(sh, sh.toLowerCase().contains("pvpfleet"));
        String desktop = Files.readString(r.shortcutFile());
        assertTrue(desktop, desktop.contains("Terminal=true"));
        assertTrue(desktop, desktop.contains("Comment=Combat academy training: 90 bots, 6 tick threads, 10 GB fleet heap, 36 fights at once, machine benchmark first"));

        // without the benchmark, nothing is posted to it
        Path root2 = tmp.newFolder().toPath();
        String plain = Files.readString(TrainingShortcutBuilder.create(request(root2, DesktopShortcutBuilder.OsKind.LINUX, 40, false)).launcherScript());
        assertFalse(plain.contains("/benchmark/start"));
    }

    @Test
    public void windowsLauncherSetsTheSameLimits() throws Exception {
        Path root = tmp.newFolder().toPath();
        String bat = TrainingShortcutBuilder.renderWindowsBat(
                TrainingShortcutBuilder.settings(request(root, DesktopShortcutBuilder.OsKind.WINDOWS, 60, true)));
        assertTrue(bat, bat.contains("set \"HEAP_MAX=10g\"\r\n"));
        assertTrue(bat, bat.contains("set \"OSTINATO_JVM_PROPS=-Dostinato.rcon.host=127.0.0.1 -Dostinato.rcon.port=25576"));
        assertTrue(bat, bat.contains("start-headless-multi.bat\" --bots 60 --prefix Trainee"));
        assertTrue(bat, bat.contains("set \"BENCH_JSON={\"from\":10,\"to\":60,\"stepBy\":6}\""));
        assertTrue(bat, bat.contains("set /p OSTINATO_RCON_PASSWORD=<\"%PASSWORD_FILE%\""));
        assertTrue(bat, bat.contains("--layout academy"));
        assertFalse(bat, bat.contains("rcon.password"));
        for (String line : bat.split("\r\n", -1)) assertFalse("CRLF line endings throughout", line.contains("\n"));
    }

    @Test
    public void theAcademyViewsFormFillsFromTheBenchmarkAndCreatesTheIcon() throws Exception {
        Path root = tmp.newFolder().toPath();
        Commands commands = new Commands(new FakeCommandPort("A1"), Runnable::run, Runnable::run, () -> 1000L);
        CenterShell shell = new CenterShell(new AppStyle(CenterTheme.DEFAULT_DARK), commands, CenterLayout.ACADEMY);
        AcademyView v = shell.academyView();
        v.configureShortcutPaths(root.resolve("repo"), root.resolve("center"), root.resolve("Desktop"), 18090);
        TrainingShortcutPanel p = v.trainingShortcut();
        assertFalse(p.component().isVisible());
        ((AbstractButton) AcademyViewTest.find(v.component(), "academy:shortcut")).doClick();
        assertTrue(p.component().isVisible());

        // before a benchmark, "Use benchmark" says so and changes nothing
        p.useBenchmark();
        assertTrue(p.statusText(), p.statusText().startsWith("No benchmark answer yet"));
        assertEquals(40, ((Number) ((JSpinner) AcademyViewTest.find(v.component(), "training:bots")).getValue()).intValue());

        shell.updateBenchmark(BenchmarkFeed.fromObject(Json.object(AcademyViewTest.BENCHMARK)));
        ((AbstractButton) AcademyViewTest.find(v.component(), "training:frombench")).doClick();
        TrainingShortcutBuilder.Request req = p.buildRequest();
        assertEquals(40, req.bots());
        assertEquals(20, req.fightsAtOnce());
        assertEquals(2, req.heapGb());
        assertEquals(18090, req.controlPort());
        ((JSpinner) AcademyViewTest.find(v.component(), "training:threads")).setValue(3);
        assertTrue(p.previewText(), p.previewText().startsWith("Combat academy training: 40 bots, 3 tick threads, 2 GB fleet heap, 20 fights at once"));

        if (DesktopShortcutBuilder.OsKind.detect() != DesktopShortcutBuilder.OsKind.WINDOWS) {
            ((AbstractButton) AcademyViewTest.find(v.component(), "training:create")).doClick();
            assertTrue(p.statusText(), p.statusText().startsWith("Created training shortcut: "));
            assertTrue(Files.isRegularFile(root.resolve("center").resolve("launchers").resolve("ostinato-training.sh")));
        }
    }
}

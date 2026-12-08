package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import baritone.swarm.center.app.fake.FakeCommandPort;
import baritone.swarm.center.app.fake.DemoSwarm;
import baritone.swarm.center.channel.CenterClient;
import baritone.swarm.center.channel.CommandPort;
import baritone.swarm.center.channel.CompositeCommandPort;
import baritone.swarm.center.channel.HeadlessControlCommandPort;
import baritone.swarm.center.channel.HeadlessEndpoint;
import baritone.swarm.center.feed.CenterFeed;
import baritone.swarm.center.feed.CompositeSwarmSource;
import baritone.swarm.center.feed.FeedReader;
import baritone.swarm.center.feed.HeadlessControlSource;
import baritone.swarm.center.feed.SwarmSource;
import baritone.swarm.center.feed.SwarmView;

import javax.swing.AbstractButton;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Ostinato: Phase 3, the standalone command-center window. Its own JVM with no Minecraft classes: it reads the feed
 * directory and sends commands over the authenticated loopback channel. Closing it ends only this process; every bot,
 * the coordinator and the command host keep running.
 *
 * <pre>
 *   java -cp &lt;jar&gt; baritone.swarm.center.app.CenterApp --dir &lt;swarmCenterDir&gt;
 *        [--theme dark|light|high-contrast|colorblind] [--layout wall|map|editor|fights|city|academy] [--pos x,y] [--log file]
 *        [--fight-dir path]                       live combat-matrix directory for the Fights tab
 *        [--fake N]                               moving demo swarm of N bots (DemoSwarm), no files, no host
 *        [--auto "secs|bot|formId|arg=value,..."] press a tile button programmatically (live checks; no mouse)
 * </pre>
 *
 * Focus rules (design doc): the window is shown without activating, alerts are drawn in it only (no dialog, sound or
 * taskbar flash), and it takes focus only when the user clicks into it.
 */
public final class CenterApp {

    public static final String DEFAULT_POS = "2600,40";
    public static final long REFRESH_MS = 500;

    private CenterApp() {}

    public static void main(String[] args) throws Exception {
        Map<String, List<String>> a = parse(args);
        if (first(a, "fight-dir") != null) {
            System.setProperty("ostinato.combatMatrix", first(a, "fight-dir"));
        }
        String log = first(a, "log");
        List<HeadlessEndpoint> headlessEndpoints = parseHeadlessEndpoints(a);
        if (first(a, "fake") == null && first(a, "dir") == null && headlessEndpoints.isEmpty()) {
            System.err.println("usage: CenterApp [--dir <swarmCenterDir>] [--control-port <port>] [--headless <host:port>] | --fake N");
            System.exit(2);
        }
        SwarmSource source;
        CommandPort port;
        HeadlessControlSource headlessSourceRef = null;
        Path dir = first(a, "dir") == null ? null : Path.of(first(a, "dir"));
        if (first(a, "fake") != null) {
            DemoSwarm demo = new DemoSwarm(Math.max(1, Integer.parseInt(first(a, "fake"))), System::currentTimeMillis);
            source = demo;
            port = new FakeCommandPort(demo.swarm().hostName());
        } else if (!headlessEndpoints.isEmpty() && dir == null) {
            HeadlessControlSource hSource = new HeadlessControlSource(headlessEndpoints, System::currentTimeMillis);
            headlessSourceRef = hSource;
            source = hSource;
            port = new HeadlessControlCommandPort(headlessEndpoints, hSource::endpointForBot, System::currentTimeMillis);
        } else if (!headlessEndpoints.isEmpty()) {
            FeedReader feedReader = new FeedReader(dir, System::currentTimeMillis);
            HeadlessControlSource hSource = new HeadlessControlSource(headlessEndpoints, System::currentTimeMillis);
            headlessSourceRef = hSource;
            source = new CompositeSwarmSource(List.of(feedReader, hSource), System::currentTimeMillis);
            CommandPort hPort = new HeadlessControlCommandPort(headlessEndpoints, hSource::endpointForBot, System::currentTimeMillis);
            CommandPort cPort = new CenterClient(dir, System::currentTimeMillis);
            port = new CompositeCommandPort(
                    hPort,
                    cPort,
                    bot -> hSource.endpointForBot(bot) != null,
                    () -> Files.isRegularFile(CenterFeed.hostFile(dir)));
        } else {
            source = new FeedReader(dir, System::currentTimeMillis);
            port = new CenterClient(dir, System::currentTimeMillis);
        }
        final HeadlessControlSource liveHeadless = headlessSourceRef;
        final int liveControlPort = headlessEndpoints.isEmpty() ? 18080 : headlessEndpoints.get(0).port();
        if (source instanceof AutoCloseable closeable) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    closeable.close();
                } catch (Exception ignored) {
                }
            }, "center-source-close"));
        }
        final Path prefs = dir;
        CenterTheme theme = theme(first(a, "theme"));
        CenterLayout layout = first(a, "layout") == null ? CenterLayout.WALL : CenterLayout.parse(first(a, "layout"));
        String pos = first(a, "pos") != null ? first(a, "pos") : System.getProperty("ostinato.windowPos", DEFAULT_POS);
        Logger logger = new Logger(log == null ? null : Path.of(log));
        logger.line("start pid=" + ProcessHandle.current().pid() + " layout=" + layout.wire() + " pos=" + pos);

        ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "center-worker");
            t.setDaemon(true);
            return t;
        });
        Commands commands = new Commands(port, worker, SwingUtilities::invokeLater, System::currentTimeMillis);
        commands.onReply(r -> logger.line("reply " + (r.admitted() ? "admitted" : "refused") + " " + r.summary()));
        SwingUtilities.invokeAndWait(() -> {
            CenterShell shell = new CenterShell(new AppStyle(theme), commands, layout);
            if (prefs != null) {
                shell.setPrefsDir(prefs);
            }
            if (shell.cityView() != null) {
                shell.cityView().configureShortcutPaths(resolveRepoRoot(), prefs, null, liveControlPort);
            }
            if (shell.academyView() != null) {
                shell.academyView().configureShortcutPaths(resolveRepoRoot(), prefs, null, liveControlPort);
            }
            if (liveHeadless != null) {
                shell.setOnScaleFleet(liveHeadless::scaleFleet);
                shell.setOnCityDimensionChange(liveHeadless::setActiveDimension);
                shell.setOnCityCameraFocus(xyz -> liveHeadless.setCameraFocus(xyz[0], xyz[1], xyz[2]));
                shell.setAcademyHandlers(
                        planJson -> liveHeadless.startAcademy(planJson, body -> SwingUtilities.invokeLater(() -> shell.academyView().reply(body))),
                        abort -> liveHeadless.stopAcademy(abort, body -> SwingUtilities.invokeLater(() -> shell.academyView().reply(body))));
                shell.setBenchmarkHandlers(
                        json -> liveHeadless.startBenchmark(json, body -> SwingUtilities.invokeLater(() -> shell.academyView().benchmarkReply(body))),
                        () -> liveHeadless.stopBenchmark(body -> SwingUtilities.invokeLater(() -> shell.academyView().benchmarkReply(body))));
            }
            JFrame frame = frame(shell, pos);
            Probe probe = new Probe(logger, first(a, "shots") == null ? null : Path.of(first(a, "shots")));
            worker.scheduleWithFixedDelay(() -> {
                SwarmView view = source.snapshot();
                CenterShell.Prefs read = CenterShell.readPrefs(prefs);
                SwingUtilities.invokeLater(() -> {
                    shell.update(view, read);
                    if (liveHeadless != null) {
                        shell.updateCity(liveHeadless.cityWorld(), liveHeadless.cityTelemetry(), view);
                        shell.updateCompetition(liveHeadless.competitionTelemetry());
                        shell.updateAcademy(liveHeadless.academyTelemetry(), view);
                        shell.updateBenchmark(liveHeadless.benchmark());
                    }
                    probe.after(shell, view);
                });
                logger.tiles(view);
            }, 0, REFRESH_MS, TimeUnit.MILLISECONDS);
            for (String auto : a.getOrDefault("auto", List.of())) {
                scheduleAuto(worker, shell, auto, logger);
            }
            if (first(a, "auto-file") != null) {
                Path autoFile = Path.of(first(a, "auto-file"));
                worker.scheduleWithFixedDelay(() -> runAutoFile(autoFile, worker, shell, logger), 250, 250,
                        TimeUnit.MILLISECONDS);
            }
            logger.line("shown at " + frame.getX() + "," + frame.getY());
        });
    }

    private static Path resolveRepoRoot() {
        Path cur = Path.of(".").toAbsolutePath().normalize();
        for (int i = 0; i < 6 && cur != null; i++) {
            if (Files.isRegularFile(cur.resolve("scripts").resolve("start-headless-multi.bat"))
                    || Files.isRegularFile(cur.resolve("scripts").resolve("start-headless-multi.sh"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return Path.of(".").toAbsolutePath().normalize();
    }

    /** The frame, shown at {@code pos} (second monitor) without taking focus. */
    static JFrame frame(CenterShell shell, String pos) {
        JFrame f = new JFrame("Ostinato command center");
        f.setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE); // Ostinato: ends this process only
        f.setContentPane(shell.component());
        f.setSize(1280, 860);
        int[] at = place(screens(), pos);
        f.setLocation(at[0], at[1]);
        f.setAutoRequestFocus(false);
        f.setFocusableWindowState(false);
        f.setVisible(true);
        f.setFocusableWindowState(true); // Ostinato: may take focus later, when clicked into
        return f;
    }

    static List<Rectangle> screens() {
        List<Rectangle> out = new ArrayList<>();
        if (!GraphicsEnvironment.isHeadless()) {
            for (GraphicsDevice d : GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices()) {
                out.add(d.getDefaultConfiguration().getBounds());
            }
        }
        return out;
    }

    /**
     * Where the window goes: {@code pos} when it is on a screen; else 40,40 into the second screen; else {@code pos}
     * (same rule as the in-game window's {@code WindowPlacement}).
     */
    static int[] place(List<Rectangle> screens, String pos) {
        int[] p = pair(pos);
        if (p == null) {
            p = pair(DEFAULT_POS);
        }
        for (Rectangle s : screens) {
            if (s.contains(p[0], p[1])) {
                return p;
            }
        }
        if (screens.size() >= 2) {
            return new int[]{screens.get(1).x + 40, screens.get(1).y + 40};
        }
        return p;
    }

    static int[] pair(String raw) {
        if (raw == null) {
            return null;
        }
        String[] f = raw.trim().split(",");
        try {
            return f.length == 2 ? new int[]{Integer.parseInt(f[0].trim()), Integer.parseInt(f[1].trim())} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static CenterTheme theme(String name) {
        if (name == null) {
            return CenterTheme.DEFAULT_DARK;
        }
        String canonical = baritone.swarm.center.ThemeChoice.canonical(name);
        return CenterTheme.builtIn(canonical == null ? "dark" : canonical);
    }

    /**
     * {@code --auto "secs|bot|formId|arg=value,arg=value"}: after {@code secs}, fill that tile's fields and press its
     * button through Swing ({@code doClick}), the same code path as a mouse click, without moving the mouse.
     */
    static void scheduleAuto(ScheduledExecutorService worker, CenterShell shell, String spec, Logger logger) {
        String[] f = spec.split("\\|", -1);
        if (f.length < 3) {
            logger.line("auto: bad spec " + spec);
            return;
        }
        long delay = (long) (Double.parseDouble(f[0]) * 1000);
        Map<String, String> values = new LinkedHashMap<>();
        if (f.length > 3 && !f[3].isBlank()) {
            for (String kv : f[3].split(",")) {
                int eq = kv.indexOf('=');
                if (eq > 0) {
                    values.put(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
                }
            }
        }
        worker.schedule(() -> SwingUtilities.invokeLater(() -> {
            String bot = f[1], form = f[2];
            if ("@set".equals(bot)) {
                // Ostinato: live checks fill a named field (area:ore, area:y1, ...).
                Component field = find(shell.component(), form);
                if (field instanceof javax.swing.text.JTextComponent t) {
                    t.setText(f.length > 3 ? f[3] : "");
                    logger.line("auto: set " + form + "=" + t.getText());
                } else if (field instanceof javax.swing.JComboBox<?> box) {
                    box.setSelectedItem(f.length > 3 ? f[3] : ""); // Ostinato: RTS role picker
                    logger.line("auto: set " + form + "=" + box.getSelectedItem());
                } else {
                    logger.line("auto: no field " + form);
                }
                return;
            }
            if ("@map".equals(bot)) {
                logger.line("auto: map " + form + " -> " + mapAuto(shell, form));
                return;
            }
            if ("@".equals(bot)) {
                // Ostinato: live checks press a header button (layout toggle, theme pick) by component name.
                Component any = find(shell.component(), form);
                if (any instanceof AbstractButton button) {
                    logger.line("auto: press @" + form);
                    button.doClick();
                } else {
                    logger.line("auto: no button " + form);
                }
                return;
            }
            for (Map.Entry<String, String> e : values.entrySet()) {
                Component c = find(shell.component(), "tile:" + bot + ":field:" + form + ":" + e.getKey());
                if (c instanceof JTextField t) {
                    t.setText(e.getValue());
                }
            }
            Component b = find(shell.component(), "tile:" + bot + ":button:" + form);
            if (b instanceof AbstractButton button) {
                logger.line("auto: press " + bot + " " + form + " " + values);
                button.doClick();
            } else {
                logger.line("auto: no button tile:" + bot + ":button:" + form);
            }
        }), delay, TimeUnit.MILLISECONDS);
    }

    /**
     * Ostinato: {@code --auto-file <path>}: a live check writes auto specs without the delay ({@code bot|form|values},
     * one per line); the worker reads the file, deletes it, and runs each line at once, in order. Lets a check press
     * the next button only after the previous reply, instead of guessing delays at start.
     */
    static void runAutoFile(Path file, ScheduledExecutorService worker, CenterShell shell, Logger logger) {
        List<String> lines;
        try {
            if (!Files.isRegularFile(file)) {
                return;
            }
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            Files.delete(file);
        } catch (IOException | RuntimeException e) {
            return; // the writer still has it open; next poll
        }
        for (String line : lines) {
            if (!line.isBlank()) {
                scheduleAuto(worker, shell, "0|" + line.trim(), logger);
            }
        }
    }

    /**
     * Ostinato: map gestures for live checks, dispatched as synthetic mouse events on the map canvas (the same code
     * path as a click or drag, without moving the mouse). {@code select:A+B} clicks A's marker, then shift-clicks the
     * others; {@code area:x1,z1,x2,z2} places the camera on the box, arms the area tool and drags corner to corner
     * (inclusive blocks). Returns what the map then holds.
     */
    static String mapAuto(CenterShell shell, String spec) {
        MapView map = null;
        for (LayoutView v : shell.views()) {
            if (v instanceof MapView m) {
                map = m;
            }
        }
        if (map == null || !(find(shell.component(), "map:canvas") instanceof javax.swing.JComponent canvas)) {
            return "no map";
        }
        if (spec.startsWith("select:") && find(shell.component(), "rts:bp:paint") instanceof AbstractButton paint
                && paint.isSelected()) {
            paint.doClick(); // Ostinato: with Paint on, a click paints; selecting turns Paint off first
        }
        if (spec.startsWith("select:")) {
            String[] names = spec.substring("select:".length()).split("\\+");
            map.centerOn(names[0]);
            for (int i = 0; i < names.length; i++) {
                double[] at = map.markerScreen(names[i]);
                if (at == null) {
                    return "no marker " + names[i] + "; selected=" + map.selected();
                }
                int mods = i == 0 ? 0 : java.awt.event.InputEvent.SHIFT_DOWN_MASK;
                int sx = (int) Math.round(at[0]);
                int sy = (int) Math.round(at[1]);
                long now = System.currentTimeMillis();
                canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_PRESSED,
                        now, mods, sx, sy, 1, false, java.awt.event.MouseEvent.BUTTON1));
                canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_RELEASED,
                        now, mods, sx, sy, 1, false, java.awt.event.MouseEvent.BUTTON1));
            }
            return "selected=" + map.selected();
        }
        if (spec.startsWith("area:")) {
            String[] n = spec.substring("area:".length()).split(",");
            int x1 = Integer.parseInt(n[0].trim()), z1 = Integer.parseInt(n[1].trim());
            int x2 = Integer.parseInt(n[2].trim()), z2 = Integer.parseInt(n[3].trim());
            map.placeCamera(8, (x1 + x2 + 1) / 2.0, (z1 + z2 + 1) / 2.0);
            if (!map.areaArmed() && find(shell.component(), "area:tool") instanceof AbstractButton tool) {
                tool.doClick();
            }
            int ax, az, bx, bz;
            if (map.isometric()) {
                IsoMapCamera iso = map.isoCamera();
                double y = iso.refY();
                double[] pa = iso.worldToScreen(Math.min(x1, x2) + 0.5, y, Math.min(z1, z2) + 0.5);
                double[] pb = iso.worldToScreen(Math.max(x1, x2) + 0.5, y, Math.max(z1, z2) + 0.5);
                ax = (int) Math.round(pa[0]);
                az = (int) Math.round(pa[1]);
                bx = (int) Math.round(pb[0]);
                bz = (int) Math.round(pb[1]);
            } else {
                MapCamera cam = map.camera();
                ax = (int) Math.round(cam.screenX(Math.min(x1, x2) + 0.25));
                az = (int) Math.round(cam.screenZ(Math.min(z1, z2) + 0.25));
                bx = (int) Math.round(cam.screenX(Math.max(x1, x2) + 0.75));
                bz = (int) Math.round(cam.screenZ(Math.max(z1, z2) + 0.75));
            }
            long now = System.currentTimeMillis();
            canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_PRESSED, now, 0,
                    ax, az, 1, false, java.awt.event.MouseEvent.BUTTON1));
            canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_DRAGGED, now,
                    java.awt.event.InputEvent.BUTTON1_DOWN_MASK, bx, bz, 0, false, java.awt.event.MouseEvent.BUTTON1));
            canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_RELEASED, now, 0,
                    bx, bz, 1, false, java.awt.event.MouseEvent.BUTTON1));
            int[] a = map.area();
            return a == null ? "no area" : "area=" + a[0] + "," + a[1] + "," + a[2] + "," + a[3];
        }
        if (spec.startsWith("iso:")) {
            return isoAuto(map, shell, spec.substring("iso:".length()));
        }
        if (spec.startsWith("danger:")) {
            boolean want = "on".equals(spec.substring("danger:".length()).trim());
            map.setShowDanger(want);
            return "danger=" + map.showDanger();
        }
        if (spec.startsWith("yslice:")) {
            String v = spec.substring("yslice:".length()).trim();
            if ("off".equalsIgnoreCase(v)) {
                map.setYSlice(false, map.ySlice());
            } else if ("on".equalsIgnoreCase(v)) {
                map.setYSlice(true, map.ySlice());
            } else {
                map.setYSlice(true, Integer.parseInt(v));
            }
            return "yslice=" + map.ySliceEnabled() + ":" + map.ySlice();
        }
        if (spec.startsWith("rts:")) {
            return rtsAuto(map, canvas, shell, spec.substring("rts:".length()));
        }
        if (spec.startsWith("ed:")) {
            return editorAuto(shell, spec.substring("ed:".length()));
        }
        return "bad map spec";
    }

    /** Ostinato: 3D isometric map auto controls ({@code iso:on|off|rot:0..3}). */
    static String isoAuto(MapView map, CenterShell shell, String spec) {
        if ("on".equals(spec) || "off".equals(spec)) {
            boolean want = "on".equals(spec);
            if (map.isometric() != want && find(shell.component(), "map:toggle:iso") instanceof AbstractButton b) {
                b.doClick();
            }
            return "iso=" + map.isometric() + " rot=" + map.isoRotation();
        }
        if (spec.startsWith("rot:")) {
            int r = Integer.parseInt(spec.substring("rot:".length()).trim());
            map.setIsoRotation(r);
            return "iso=" + map.isometric() + " rot=" + map.isoRotation();
        }
        return "bad iso spec";
    }

    /**
     * Ostinato: RTS live checks. {@code rts:on} shows the panel; {@code rts:paint:x1,z1,x2,z2} and
     * {@code rts:erase:x1,z1,x2,z2} drag the paint tool over every block of the box (left paints, right erases);
     * {@code rts:order:x,z} right-clicks open ground. All synthetic events on the canvas, never the real mouse.
     */
    static String rtsAuto(MapView map, javax.swing.JComponent canvas, CenterShell shell, String spec) {
        RtsPanel rts = map.rts();
        if (spec.startsWith("iso:")) {
            return isoAuto(map, shell, spec.substring("iso:".length()));
        }
        if (spec.equals("on")) {
            if (!rts.visible() && find(shell.component(), "map:toggle:rts") instanceof AbstractButton b) {
                b.doClick();
            }
            return "rts=" + rts.visible();
        }
        boolean erase = spec.startsWith("erase:");
        if (spec.startsWith("paint:") || erase) {
            String[] n = spec.substring(spec.indexOf(':') + 1).split(",");
            int x1 = Integer.parseInt(n[0].trim()), z1 = Integer.parseInt(n[1].trim());
            int x2 = Integer.parseInt(n[2].trim()), z2 = Integer.parseInt(n[3].trim());
            map.placeCamera(8, (x1 + x2 + 1) / 2.0, (z1 + z2 + 1) / 2.0);
            if (find(shell.component(), "rts:bp:paint") instanceof AbstractButton paint && !paint.isSelected()) {
                paint.doClick();
            }
            MapCamera cam = map.camera();
            IsoMapCamera iso = map.isoCamera();
            int button = erase ? java.awt.event.MouseEvent.BUTTON3 : java.awt.event.MouseEvent.BUTTON1;
            int downMask = erase ? java.awt.event.InputEvent.BUTTON3_DOWN_MASK : java.awt.event.InputEvent.BUTTON1_DOWN_MASK;
            long now = System.currentTimeMillis();
            boolean first = true;
            int lx = 0, lz = 0;
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++) {
                for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) {
                    if (map.isometric()) {
                        double[] pt = iso.worldToScreen(x + 0.5, rts.layerY() + 1.0, z + 0.5);
                        lx = (int) Math.round(pt[0]);
                        lz = (int) Math.round(pt[1]);
                    } else {
                        lx = (int) Math.round(cam.screenX(x + 0.5));
                        lz = (int) Math.round(cam.screenZ(z + 0.5));
                    }
                    canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, first ? java.awt.event.MouseEvent.MOUSE_PRESSED
                            : java.awt.event.MouseEvent.MOUSE_DRAGGED, now, first ? 0 : downMask, lx, lz, first ? 1 : 0, false, button));
                    first = false;
                }
            }
            canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_RELEASED, now, 0,
                    lx, lz, 1, false, button));
            return "blueprint " + rts.blueprint().name() + " " + rts.blueprint().size() + " blocks v" + rts.blueprint().version();
        }
        if (spec.startsWith("order:")) {
            if (find(shell.component(), "rts:bp:paint") instanceof AbstractButton paint && paint.isSelected()) {
                paint.doClick();
            }
            String[] n = spec.substring("order:".length()).split(",");
            int x = Integer.parseInt(n[0].trim()), z = Integer.parseInt(n[1].trim());
            int sx, sz;
            if (map.isometric()) {
                IsoMapCamera iso = map.isoCamera();
                double[] pt = iso.worldToScreen(x + 0.5, iso.refY(), z + 0.5);
                sx = (int) Math.round(pt[0]);
                sz = (int) Math.round(pt[1]);
            } else {
                MapCamera cam = map.camera();
                sx = (int) Math.round(cam.screenX(x + 0.5));
                sz = (int) Math.round(cam.screenZ(z + 0.5));
            }
            long now = System.currentTimeMillis();
            canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_PRESSED, now, 0,
                    sx, sz, 1, false, java.awt.event.MouseEvent.BUTTON3));
            canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_RELEASED, now, 0,
                    sx, sz, 1, false, java.awt.event.MouseEvent.BUTTON3));
            return "order " + x + "," + z + " for " + map.selected();
        }
        return "bad rts spec";
    }

    /**
     * Ostinato: 3D editor live checks. {@code ed:paint:x1,z1,x2,z2} and {@code ed:erase:x1,z1,x2,z2}
     * paint the current layer (and {@code ed:h} up) through {@link EditorView#paintBox}, the same method a
     * canvas click uses.
     */
    static String editorAuto(CenterShell shell, String spec) {
        EditorView ed = shell.editor();
        if (ed == null) {
            return "no editor";
        }
        boolean erase = spec.startsWith("erase:");
        if (spec.startsWith("paint:") || erase) {
            String[] n = spec.substring(spec.indexOf(':') + 1).split(",");
            int x1 = Integer.parseInt(n[0].trim());
            int z1 = Integer.parseInt(n[1].trim());
            int x2, z2;
            if (n.length >= 4) {
                x2 = Integer.parseInt(n[2].trim());
                z2 = Integer.parseInt(n[3].trim());
            } else {
                x2 = x1;
                z2 = z1;
            }
            ed.syncLayer();
            ed.paintBox(x1, z1, x2, z2, erase);
            return "blueprint " + ed.blueprint().name() + " " + ed.blueprint().size() + " blocks v" + ed.blueprint().version();
        }
        if (spec.equals("status")) {
            ed.readStatus();
            return ed.blueprint().name() + " " + ed.blueprint().size() + " placed=" + ed.placed().size()
                    + " discrepancies=" + ed.discrepancies().size();
        }
        if (spec.equals("verify")) {
            ed.verifyLive();
            return "verify " + ed.blueprint().name() + " discrepancies=" + ed.discrepancies().size();
        }
        if (spec.equals("repair")) {
            ed.repairMisoriented();
            return "repair " + ed.blueprint().name() + " wrong_state=" + ed.wrongStateDiscrepancies().size();
        }
        if (spec.startsWith("repair:")) {
            String raw = spec.substring("repair:".length()).trim();
            List<int[]> cells = new ArrayList<>();
            if (!raw.isEmpty()) {
                for (String token : raw.split(";")) {
                    String[] p = token.trim().split(",");
                    if (p.length == 3) {
                        cells.add(new int[]{
                                Integer.parseInt(p[0].trim()),
                                Integer.parseInt(p[1].trim()),
                                Integer.parseInt(p[2].trim())
                        });
                    }
                }
            }
            ed.repairCells(cells);
            return "repair " + ed.blueprint().name() + " cells=" + cells.size();
        }
        return "bad editor spec";
    }

    /** Depth-first search by component name. */
    public static Component find(Component root, String name) {
        if (name.equals(root.getName())) {
            return root;
        }
        if (root instanceof Container c) {
            for (Component child : c.getComponents()) {
                Component hit = find(child, name);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static Map<String, List<String>> parse(String[] args) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                String k = args[i].substring(2);
                String v = i + 1 < args.length && !args[i + 1].startsWith("--") ? args[++i] : "";
                out.computeIfAbsent(k, x -> new ArrayList<>()).add(v);
            }
        }
        return out;
    }

    private static String first(Map<String, List<String>> a, String k) {
        List<String> v = a.get(k);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static List<HeadlessEndpoint> parseHeadlessEndpoints(Map<String, List<String>> a) {
        List<HeadlessEndpoint> out = new ArrayList<>();
        for (String raw : a.getOrDefault("control-port", List.of())) {
            if (!raw.isBlank()) {
                out.add(HeadlessEndpoint.parse(raw));
            }
        }
        for (String raw : a.getOrDefault("headless", List.of())) {
            if (!raw.isBlank()) {
                out.add(HeadlessEndpoint.parse(raw));
            }
        }
        return out;
    }

    /** Optional append-only log for live checks: replies, and every 10 s one line per tile. */
    static final class Logger {
        private final Path file;
        private long nextTiles;

        Logger(Path file) {
            this.file = file;
        }

        synchronized void line(String text) {
            if (file == null) {
                return;
            }
            try {
                Files.writeString(file, LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " " + text
                        + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ignored) {
                // a log write never stops the window
            }
        }

        void tiles(SwarmView view) {
            if (file == null || view.readAtMs() < nextTiles) {
                return;
            }
            nextTiles = view.readAtMs() + 10_000;
            for (SwarmView.BotState b : view.bots()) {
                line("tile " + b.name() + " " + b.freshness().name().toLowerCase(java.util.Locale.ROOT) + " age="
                        + b.ageMs() + " pos=" + TileText.position(b.feed()) + " task=" + TileText.task(b.feed())
                        + " health=" + b.feed().health() + " alerts=" + view.alertsFor(b.name()).size());
            }
        }
    }

    /**
     * Ostinato: what a live check reads from the window log. A {@code state} line (and, with {@code --shots <dir>},
     * a PNG of the window) whenever the shown layout or theme changes; a {@code map} line every second while the map is
     * shown: each bot in the map's dimension with its feed position, its marker's screen point, and which bot the
     * hit test finds there. Runs on the Swing thread after a refresh; does nothing else while the state is unchanged.
     */
    static final class Probe {
        private final Logger logger;
        private final Path shots;
        private String state;
        private int shot;
        private long nextMap;
        private boolean cityWorldSnapped;

        Probe(Logger logger, Path shots) {
            this.logger = logger;
            this.shots = shots;
        }

        void after(CenterShell shell, SwarmView view) {
            String now = "layout=" + shell.shown().wire() + " theme=" + shell.themeName();
            if (!now.equals(state)) {
                state = now;
                logger.line("state " + now);
                snap(shell, shell.shown().wire() + "-" + shell.themeName());
            } else if (!cityWorldSnapped && shell.shown() == CenterLayout.CITY
                    && shell.cityView() != null && shell.cityView().canvas().loadedSections() > 0) {
                cityWorldSnapped = true;
                snap(shell, "city-" + shell.themeName() + "-world");
            }
            if (shell.shown() != CenterLayout.MAP || view.readAtMs() < nextMap) {
                return;
            }
            nextMap = view.readAtMs() + 1_000;
            if (!(find(shell.component(), "map:canvas") instanceof MapCanvas canvas) || !canvas.isVisible() || canvas.getWidth() <= 0) {
                return;
            }
            StringBuilder line = new StringBuilder("map dim=" + canvas.dim() + " size=" + canvas.getWidth() + "x"
                    + canvas.getHeight());
            for (SwarmView.BotState b : view.bots()) {
                double[] at = canvas.markerScreen(b.name());
                if (at == null || b.feed().pos() == null) {
                    continue;
                }
                int sx = (int) Math.round(at[0]);
                int sy = (int) Math.round(at[1]);
                line.append(" | ").append(b.name()).append(" feed=").append(Math.round(b.feed().pos().x())).append(',')
                        .append(Math.round(b.feed().pos().z())).append(" screen=").append(sx).append(',').append(sy)
                        .append(" hit=").append(canvas.hit(sx, sy));
            }
            MapCamera cam = null;
            for (LayoutView v : shell.views()) {
                if (v instanceof MapView m) {
                    cam = m.camera();
                }
            }
            for (MapOverlay.LeaseMark lease : MapOverlay.leases(view.coordinator(), canvas.dim())) {
                if (lease.box() == null || cam == null) {
                    continue;
                }
                int[] b = lease.box();
                MapOverlay.Rect r = MapOverlay.screenBox(cam, b);
                int ex = (int) Math.round(cam.screenX(Math.min(b[0], b[3])));
                int ez = (int) Math.round(cam.screenZ(Math.min(b[2], b[5])));
                int ew = (Math.abs(b[3] - b[0]) + 1) * cam.zoom();
                int eh = (Math.abs(b[5] - b[2]) + 1) * cam.zoom();
                line.append(" | lease ").append(lease.id()).append(' ').append(lease.bot()).append(" gen=")
                        .append(lease.gen()).append(" state=").append(lease.state()).append(" live=")
                        .append(lease.live()).append(" box=").append(b[0]).append(',').append(b[1]).append(',')
                        .append(b[2]).append(',').append(b[3]).append(',').append(b[4]).append(',').append(b[5])
                        .append(" rect=").append(r.x()).append(',').append(r.y()).append(',').append(r.w())
                        .append(',').append(r.h()).append(" expect=").append(ex).append(',').append(ez).append(',')
                        .append(ew).append(',').append(eh);
            }
            line.append(" ghost=").append(canvas.ghostCount());
            if (find(shell.component(), "area:mats") instanceof javax.swing.JLabel mats) {
                String text = mats.getText() == null ? "" : mats.getText().trim();
                if (!text.isEmpty()) {
                    line.append(" mats=").append(text);
                }
            }
            logger.line(line.toString());
        }

        void snap(CenterShell shell, String name) {
            if (shots == null) {
                return;
            }
            Component c = shell.component();
            // Ostinato: run the layout that setText and a theme rebuild only queued, so the PNG is what the screen shows.
            c.validate();
            if (c.getWidth() <= 0 || c.getHeight() <= 0) {
                return;
            }
            try {
                Files.createDirectories(shots);
                // At the screen's scale (a 200% panel lays text out at 2x; a 1x print hints wider and clips it).
                double scale = c.getGraphicsConfiguration() == null ? 1
                        : c.getGraphicsConfiguration().getDefaultTransform().getScaleX();
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                        (int) Math.ceil(c.getWidth() * scale), (int) Math.ceil(c.getHeight() * scale),
                        java.awt.image.BufferedImage.TYPE_INT_RGB);
                java.awt.Graphics2D g = img.createGraphics();
                g.scale(scale, scale);
                c.printAll(g);
                g.dispose();
                Path out = shots.resolve(String.format("%02d-%s.png", ++shot, name));
                javax.imageio.ImageIO.write(img, "png", out.toFile());
                logger.line("shot " + out.getFileName());
            } catch (IOException | RuntimeException e) {
                logger.line("shot failed " + e);
            }
        }
    }
}

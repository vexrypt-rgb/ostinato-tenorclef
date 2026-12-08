package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.feed.AcademyTelemetryFeed;
import baritone.swarm.center.feed.BenchmarkFeed;
import baritone.swarm.center.feed.Json;
import baritone.swarm.center.feed.SwarmView;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Ostinato: the combat academy layout ({@link CenterLayout#ACADEMY}, {@code --layout academy}), the training
 * counterpart of the Living City view. A plan (a preset, or edited by hand) is sent to the fleet's
 * {@code /academy/start}; the plan's cells are drawn as a kit by format matrix coloured by the chosen measure
 * (progress, decided rate, fight length, model lift); a live bot scaler resizes the fleet; the HUD shows the run, the
 * fleet, the current cell and the kit check, and a click on a cell shows its results.
 */
public final class AcademyView implements LayoutView {

    /** The plan presets: name to plan JSON (the fleet fills in RCON, origin and the rest from its defaults). */
    static final Map<String, String> PRESETS = new LinkedHashMap<>();

    static {
        PRESETS.put("Kit check: every weapon, tier and armour", Json.write(Json.map("stages", List.of(
                Json.map("mode", "kitcheck", "kits", "everything")))));
        PRESETS.put("Weapons: every family and tier, 1v1", Json.write(Json.map("stages", List.of(
                Json.map("mode", "fight", "formats", List.of("1v1"), "kits", "all", "matches", 10)))));
        PRESETS.put("Team sizes: 1v1 to 4v4", Json.write(Json.map("stages", List.of(
                Json.map("mode", "fight", "formats", List.of("1v1", "2v2", "3v3", "4v4"), "kits", "sword,axe,mace", "matches", 10)))));
        PRESETS.put("Team counts: 2 to 4 teams of 2", Json.write(Json.map("stages", List.of(
                Json.map("mode", "fight", "formats", List.of("2v2", "2v2v2", "2v2v2v2", "ffa4"), "kits", "sword,axe", "matches", 10)))));
        PRESETS.put("Outnumbered: 1v2 and 2v3", Json.write(Json.map("stages", List.of(
                Json.map("mode", "fight", "formats", List.of("uneven:1v2", "uneven:2v3"), "kits", "sword,totem,shield", "matches", 10)))));
        PRESETS.put("Mixed formats at once: 1v1, 2v3, 4v4v5", Json.write(Json.map("concurrent", 8, "stages", List.of(
                Json.map("mode", "fight", "formats", List.of("1v1", "uneven:2v3", "uneven:4v4v5"), "kits", "sword,axe", "matches", 10)))));
        // ranked fights (healing potions, totems, golden apples) last minutes: live, 10 of 12 timed out at 120 s
        PRESETS.put("Ranked kits: pot, nethpot, smp, mace, crystal", Json.write(Json.map("concurrent", 8, "timeoutMs", 300000, "stages", List.of(
                Json.map("mode", "kitcheck", "kits", "ranked"),
                Json.map("mode", "fight", "formats", List.of("1v1", "2v2"), "kits", "ranked", "matches", 10)))));
        PRESETS.put("Matchups: weapon against weapon", Json.write(Json.map("stages", List.of(
                Json.map("mode", "fight", "formats", List.of("1v1"), "matches", 20, "matchups", List.of(
                        List.of("sword", "axe"), List.of("mace", "shield"), List.of("spear", "sword"), List.of("bow", "sword"),
                        List.of("crossbow", "shield"), List.of("trident", "axe")))))));
        PRESETS.put("AI: dataset, train, evaluate", Json.write(Json.map("stages", List.of(
                Json.map("mode", "dataset", "formats", List.of("1v1", "2v2"), "kits", "sword,axe,mace,spear", "matches", 30),
                Json.map("mode", "train", "args", List.of("--epochs", "30")),
                Json.map("mode", "eval", "formats", List.of("1v1", "2v2", "2v2v2"), "kits", "sword,axe,mace,spear",
                        "matches", 30, "model", "@trained")))));
        PRESETS.put("Tune: duels per weapon", Json.write(Json.map("stages", List.of(
                Json.map("mode", "tune", "formats", List.of("1v1"), "kits", "sword,axe,mace,spear,shield", "matches", 60)))));
    }

    enum Metric { PROGRESS, DECIDED, FIGHT, LIFT }

    private final AppStyle style;
    private final Commands commands;
    private final JPanel root;
    private final MatrixCanvas matrix;
    private final JComboBox<String> preset;
    private final JTextArea plan;
    private final JSpinner bots;
    private final JLabel hudRun, hudFleet, hudCells, hudCurrent, hudModel, hudKitCheck, inspectTitle;
    private final JProgressBar progress;
    private final JPanel inspectBody;
    private final JSpinner benchFrom, benchTo, benchStep, benchWarmup, benchSample, benchCpu, benchP95;
    private final JLabel benchHeadline, benchMachine, benchAdvice;
    private final JPanel benchSteps;
    private Consumer<String> onBenchmark = s -> {};
    private Runnable onBenchmarkStop = () -> {};
    private BenchmarkFeed bench = BenchmarkFeed.EMPTY;
    private final TrainingShortcutPanel shortcut;
    private Consumer<String> onStart = s -> {};
    private Consumer<Boolean> onStop = b -> {};
    private IntConsumer onScaleFleet;
    private Consumer<String> onFooterStatus = s -> {};
    private AcademyTelemetryFeed last = AcademyTelemetryFeed.EMPTY;
    private SwarmView lastView = SwarmView.EMPTY;
    private Metric metric = Metric.PROGRESS;
    private String selected;

    public AcademyView(AppStyle style, Commands commands) {
        this.style = style;
        this.commands = commands;
        root = style.panel(new BorderLayout(), style.bg());
        root.setName("academy:root");

        JPanel toolbar = style.panel(new FlowLayout(FlowLayout.LEFT, 6, 4), style.surface());
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, style.line()));
        preset = new JComboBox<>(PRESETS.keySet().toArray(new String[0]));
        preset.setName("academy:preset");
        JButton start = style.button("Start");
        start.setName("academy:start");
        start.setToolTipText("Send the plan to the fleet's /academy/start");
        JButton stop = style.button("Stop");
        stop.setName("academy:stop");
        stop.setToolTipText("Finish the running matches, start no more cells");
        JButton abort = style.dangerButton("Abort");
        abort.setName("academy:abort");
        toolbar.add(style.label("Plan:", style.text(), Font.BOLD, 11f));
        toolbar.add(preset);
        toolbar.add(start);
        toolbar.add(stop);
        toolbar.add(abort);
        toolbar.add(style.label("  Colour:", style.text(), Font.BOLD, 11f));
        ButtonGroup metrics = new ButtonGroup();
        for (Metric m : Metric.values()) {
            JToggleButton t = style.toggle(switch (m) {
                case PROGRESS -> "Progress";
                case DECIDED -> "Decided %";
                case FIGHT -> "Fight length";
                case LIFT -> "Model lift";
            });
            t.setName("academy:metric:" + m.name().toLowerCase(Locale.ROOT));
            t.setSelected(m == metric);
            t.addActionListener(e -> setMetric(m));
            metrics.add(t);
            toolbar.add(t);
        }
        toolbar.add(style.label("  Bots:", style.text(), Font.BOLD, 11f));
        JButton minus = style.button("-2");
        minus.setName("academy:bots:minus");
        bots = new JSpinner(new SpinnerNumberModel(12, 1, 100, 1));
        bots.setName("academy:bots:count");
        bots.setPreferredSize(new Dimension(56, 24));
        JButton plus = style.button("+2");
        plus.setName("academy:bots:plus");
        JButton scale = style.button("Scale Live");
        scale.setName("academy:bots:apply");
        toolbar.add(minus);
        toolbar.add(bots);
        toolbar.add(plus);
        toolbar.add(scale);
        JButton shortcutButton = style.button("Training shortcut");
        shortcutButton.setName("academy:shortcut");
        shortcutButton.setToolTipText("Make a Desktop icon that starts a training fleet (bots, tick threads, RAM, fights at once) and this view");
        toolbar.add(shortcutButton);
        root.add(toolbar, BorderLayout.NORTH);
        shortcut = new TrainingShortcutPanel(style, s -> onFooterStatus.accept(s));
        root.add(shortcut.component(), BorderLayout.SOUTH);
        shortcutButton.addActionListener(e -> shortcut.toggle());

        matrix = new MatrixCanvas();
        matrix.setName("academy:matrix");
        root.add(matrix, BorderLayout.CENTER);

        JPanel side = style.panel(null, style.surface());
        side.setLayout(new BoxLayout(side, BoxLayout.Y_AXIS));
        side.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, style.line()),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        side.add(title("Combat Academy"));
        hudRun = hud("academy:hud:run", "No academy run yet");
        hudFleet = hud("academy:hud:fleet", "Fleet: 0 bots (0 ready)");
        hudCells = hud("academy:hud:cells", "Cells: 0 / 0");
        progress = new JProgressBar(0, 1000);
        progress.setName("academy:hud:progress");
        progress.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        progress.setStringPainted(true);
        hudCurrent = hud("academy:hud:current", "Current: none");
        hudModel = hud("academy:hud:model", "Model: none trained");
        hudKitCheck = hud("academy:hud:kitcheck", "Kit check: not run");
        for (JComponent c : new JComponent[]{hudRun, hudFleet, hudCells, progress, hudCurrent, hudModel, hudKitCheck}) side.add(c);
        side.add(Box.createVerticalStrut(8));
        side.add(title("Plan (JSON, sent as is)"));
        plan = new JTextArea(PRESETS.values().iterator().next(), 8, 26);
        plan.setName("academy:plan");
        plan.setLineWrap(true);
        plan.setFont(AppStyle.font(Font.PLAIN, 11f));
        JScrollPane planScroll = new JScrollPane(plan);
        planScroll.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        planScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 170));
        side.add(planScroll);
        side.add(Box.createVerticalStrut(8));
        side.add(title("Machine benchmark"));
        JLabel benchHelp = style.label("<html>Climbs from From to To bots under real 1v1 fight load and finds the most this "
                + "machine trains with: host CPU, the server's tick P95 and the fleet's late ticks under their limits.</html>",
                style.muted(), Font.PLAIN, 10f);
        benchHelp.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        benchHelp.setMaximumSize(new Dimension(290, 60));
        side.add(benchHelp);
        benchFrom = spinner("academy:bench:from", 10, 2, 100, 2);
        benchTo = spinner("academy:bench:to", 100, 2, 100, 2);
        benchStep = spinner("academy:bench:step", 10, 2, 50, 2);
        benchWarmup = spinner("academy:bench:warmup", 30, 0, 600, 5);
        benchSample = spinner("academy:bench:sample", 60, 10, 900, 10);
        benchCpu = spinner("academy:bench:cpu", 85, 10, 100, 5);
        benchP95 = spinner("academy:bench:p95", 40, 5, 200, 5);
        side.add(row(style.label("Bots from", style.text(), Font.PLAIN, 11f), benchFrom, style.label("to", style.text(), Font.PLAIN, 11f),
                benchTo, style.label("step", style.text(), Font.PLAIN, 11f), benchStep));
        side.add(row(style.label("Warm-up s", style.text(), Font.PLAIN, 11f), benchWarmup,
                style.label("Sample s", style.text(), Font.PLAIN, 11f), benchSample));
        side.add(row(style.label("CPU limit %", style.text(), Font.PLAIN, 11f), benchCpu,
                style.label("Server P95 ms", style.text(), Font.PLAIN, 11f), benchP95));
        JButton benchRun = style.button("Benchmark");
        benchRun.setName("academy:bench:start");
        benchRun.setToolTipText("POST /benchmark/start: needs the whole fleet, so no academy may be running");
        JButton benchStop = style.button("Stop");
        benchStop.setName("academy:bench:stop");
        JButton benchApply = style.button("Apply");
        benchApply.setName("academy:bench:apply");
        benchApply.setToolTipText("Scale the fleet to the recommended bots and put them (and the fights at once) in the plan");
        side.add(row(benchRun, benchStop, benchApply));
        benchHeadline = hud("academy:bench:headline", "Not run: press Benchmark");
        benchMachine = hud("academy:bench:machine", "");
        benchAdvice = hud("academy:bench:advice", "");
        benchSteps = style.panel(null, null);
        benchSteps.setLayout(new BoxLayout(benchSteps, BoxLayout.Y_AXIS));
        benchSteps.setName("academy:bench:steps");
        benchSteps.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        for (JComponent c : new JComponent[]{benchHeadline, benchMachine, benchAdvice, benchSteps}) side.add(c);
        benchRun.addActionListener(e -> {
            onBenchmark.accept(benchmarkSettings());
            onFooterStatus.accept("Benchmark: started");
        });
        benchStop.addActionListener(e -> {
            onBenchmarkStop.run();
            onFooterStatus.accept("Benchmark: stopping after this step");
        });
        benchApply.addActionListener(e -> applyBenchmark());
        side.add(Box.createVerticalStrut(8));
        side.add(title("Inspector (click a cell)"));
        inspectTitle = style.label("None selected", style.text(), Font.BOLD, 11f);
        inspectTitle.setName("academy:inspect:title");
        inspectTitle.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        inspectBody = style.panel(null, null);
        inspectBody.setLayout(new BoxLayout(inspectBody, BoxLayout.Y_AXIS));
        inspectBody.setName("academy:inspect:body");
        inspectBody.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        side.add(inspectTitle);
        side.add(inspectBody);
        side.add(Box.createVerticalGlue());
        JScrollPane sideScroll = new JScrollPane(side);
        sideScroll.setBorder(null);
        sideScroll.setPreferredSize(new Dimension(310, 560));
        root.add(sideScroll, BorderLayout.EAST);

        preset.addActionListener(e -> plan.setText(PRESETS.get((String) preset.getSelectedItem())));
        start.addActionListener(e -> {
            onStart.accept(plan.getText());
            onFooterStatus.accept("Academy: plan sent (" + preset.getSelectedItem() + ")");
        });
        stop.addActionListener(e -> {
            onStop.accept(false);
            onFooterStatus.accept("Academy: stopping after the running matches");
        });
        abort.addActionListener(e -> {
            onStop.accept(true);
            onFooterStatus.accept("Academy: aborting");
        });
        minus.addActionListener(e -> adjust(-2));
        plus.addActionListener(e -> adjust(2));
        scale.addActionListener(e -> scaleTo(((Number) bots.getValue()).intValue()));
    }

    private JLabel title(String text) {
        JLabel l = style.label(text, style.accent(), Font.BOLD, 11f);
        l.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        return l;
    }

    private JSpinner spinner(String name, int value, int min, int max, int step) {
        JSpinner sp = new JSpinner(new SpinnerNumberModel(value, min, max, step));
        sp.setName(name);
        sp.setPreferredSize(new Dimension(52, 22));
        return sp;
    }

    private JPanel row(JComponent... parts) {
        JPanel r = style.panel(new FlowLayout(FlowLayout.LEFT, 3, 1), null);
        r.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        for (JComponent c : parts) r.add(c);
        r.setMaximumSize(new Dimension(Integer.MAX_VALUE, r.getPreferredSize().height));
        return r;
    }

    private static int val(JSpinner s) {
        return ((Number) s.getValue()).intValue();
    }

    /** The settings the Benchmark button sends to {@code /benchmark/start}. */
    String benchmarkSettings() {
        int from = val(benchFrom), to = Math.max(from, val(benchTo));
        return Json.write(Json.map("from", from, "to", to, "stepBy", val(benchStep), "warmupMs", val(benchWarmup) * 1000L,
                "sampleMs", val(benchSample) * 1000L, "limits", Json.map("cpu", val(benchCpu) / 100.0, "serverP95Ms", val(benchP95))));
    }

    public void setBenchmarkHandlers(Consumer<String> start, Runnable stop) {
        this.onBenchmark = start == null ? s -> {} : start;
        this.onBenchmarkStop = stop == null ? () -> {} : stop;
    }

    /** The server's answer to a benchmark start or stop. */
    public void benchmarkReply(String body) {
        Map<String, Object> o;
        try {
            o = Json.object(body);
        } catch (RuntimeException e) {
            onFooterStatus.accept("Benchmark: error: unreadable reply");
            return;
        }
        String error = Json.str(o, "error", null);
        if (error != null) onFooterStatus.accept("Benchmark: error: " + error);
        else updateBenchmark(BenchmarkFeed.fromObject(o));
    }

    public void updateBenchmark(BenchmarkFeed feed) {
        bench = feed == null ? BenchmarkFeed.EMPTY : feed;
        shortcut.setBenchmark(bench);
        benchHeadline.setText("<html>" + bench.headline() + "</html>");
        benchMachine.setText(bench.machineLine());
        benchAdvice.setText(bench.recommendedBots() <= 0 ? "" : "Use: " + bench.recommendedBots() + " bots, "
                + bench.recommendedFights() + " fights at once"
                + (bench.suggestedXmxGb() > 0 ? ", fleet heap " + bench.suggestedXmxGb() + " GB or more" : ""));
        benchSteps.removeAll();
        for (BenchmarkFeed.Step st : bench.steps()) {
            JLabel l = style.label("<html>" + st.line() + "</html>", st.pass() ? style.muted() : style.danger(), Font.PLAIN, 10f);
            l.setAlignmentX(JComponent.LEFT_ALIGNMENT);
            l.setMaximumSize(new Dimension(290, 60));
            benchSteps.add(l);
        }
        benchSteps.revalidate();
        benchSteps.repaint();
    }

    /** Where the training shortcut writes its launcher and icon, and the fleet's control port it opens. */
    public void configureShortcutPaths(java.nio.file.Path repoRoot, java.nio.file.Path swarmCenterDir,
                                       java.nio.file.Path desktopDirOverride, int controlPort) {
        shortcut.configurePaths(repoRoot, swarmCenterDir, desktopDirOverride, controlPort);
    }

    public TrainingShortcutPanel trainingShortcut() {
        return shortcut;
    }

    public BenchmarkFeed benchmark() {
        return bench;
    }

    /** Apply: the fleet to the recommended bots, and the plan's bots and cells at once to match (a 1v1 cell takes two). */
    void applyBenchmark() {
        int n = bench.recommendedBots();
        if (n <= 0) {
            onFooterStatus.accept("Benchmark: no recommendation yet");
            return;
        }
        bots.setValue(Math.min(100, n));
        scaleTo(n);
        try {
            Map<String, Object> p = new LinkedHashMap<>(Json.object(plan.getText()));
            p.put("bots", n);
            p.put("concurrent", Math.max(1, bench.recommendedFights()));
            plan.setText(Json.write(p));
            onFooterStatus.accept("Benchmark applied: " + n + " bots, " + bench.recommendedFights() + " fights at once");
        } catch (RuntimeException e) {
            onFooterStatus.accept("Benchmark: error: the plan is not JSON, so only the fleet was scaled");
        }
    }

    private JLabel hud(String name, String text) {
        JLabel l = style.label(text, style.text(), Font.PLAIN, 11f);
        l.setName(name);
        l.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        return l;
    }

    private void adjust(int delta) {
        int next = Math.max(1, Math.min(100, ((Number) bots.getValue()).intValue() + delta));
        bots.setValue(next);
        scaleTo(next);
    }

    private void scaleTo(int target) {
        int n = Math.max(1, Math.min(100, target));
        if (onScaleFleet != null) onScaleFleet.accept(n);
        onFooterStatus.accept("Scaling headless fleet live to " + n + " bot(s)...");
    }

    public void setOnStart(Consumer<String> onStart) {
        this.onStart = onStart == null ? s -> {} : onStart;
    }

    public void setOnStop(Consumer<Boolean> onStop) {
        this.onStop = onStop == null ? b -> {} : onStop;
    }

    public void setOnScaleFleet(IntConsumer onScaleFleet) {
        this.onScaleFleet = onScaleFleet;
    }

    public void setOnFooterStatus(Consumer<String> onFooterStatus) {
        this.onFooterStatus = onFooterStatus == null ? s -> {} : onFooterStatus;
    }

    /** The server's answer to a start or stop: an error goes to the footer as one. */
    public void reply(String body) {
        Map<String, Object> o;
        try {
            o = Json.object(body);
        } catch (RuntimeException e) {
            onFooterStatus.accept("Academy: error: unreadable reply");
            return;
        }
        String error = Json.str(o, "error", null);
        if (error != null) onFooterStatus.accept("Academy: error: " + error);
        else onFooterStatus.accept("Academy: " + Json.str(o, "runId", "") + " " + (Json.bool(o, "running", false) ? "running" : "stopped"));
    }

    public void updateAcademy(AcademyTelemetryFeed feed, SwarmView view) {
        last = feed == null ? AcademyTelemetryFeed.EMPTY : feed;
        if (view != null) lastView = view;
        if (!last.present()) {
            hudRun.setText("No academy run yet");
        } else {
            hudRun.setText("Run " + last.runId() + (last.running() ? " (running)" : " (stopped)"));
        }
        hudFleet.setText("Fleet: " + last.bots() + " bots (" + last.ready() + " ready)");
        hudCells.setText("Cells: " + last.cellsDone() + " done, " + last.cellsFailed() + " failed or skipped, of " + last.cellsTotal());
        double total = 0;
        for (AcademyTelemetryFeed.Cell c : last.cells()) total += c.progress();
        int permille = last.cells().isEmpty() ? 0 : (int) Math.round(1000 * total / last.cells().size());
        progress.setValue(permille);
        progress.setString(String.format(Locale.ROOT, "%.1f%%", permille / 10.0));
        AcademyTelemetryFeed.Cell cur = last.current();
        if (last.active().size() > 1) {
            // several cells side by side: name each format, with its matches done of its target
            StringBuilder sb = new StringBuilder("Running " + last.active().size() + " cells: ");
            for (int i = 0; i < last.active().size(); i++) {
                AcademyTelemetryFeed.Cell c = last.active().get(i);
                sb.append(i > 0 ? ", " : "").append(c.format()).append(' ').append(c.kit()).append(" ")
                        .append(c.finished()).append('/').append(c.target());
            }
            hudCurrent.setText(sb.toString());
        } else {
            hudCurrent.setText(cur == null ? "Current: none" : "Current: " + cur.mode() + " " + cur.format() + " " + cur.kit()
                    + " (" + cur.finished() + "/" + cur.target() + ", " + cur.active() + " on " + cur.pads() + " pads)");
        }
        hudModel.setText(last.model().isEmpty() ? "Model: none trained" : "Model: " + last.model());
        int checked = 0, passed = 0;
        for (AcademyTelemetryFeed.Cell c : last.cells()) {
            if (!"kitcheck".equals(c.mode()) || c.kits().isEmpty()) continue;
            checked += c.kits().size();
            passed += c.kitsPassed();
        }
        hudKitCheck.setText(checked == 0 ? "Kit check: not run" : "Kit check: " + passed + " of " + checked + " kits passed");
        if (selected != null) inspect(selected);
        matrix.repaint();
    }

    public AcademyTelemetryFeed telemetry() {
        return last;
    }

    void setMetric(Metric m) {
        metric = m;
        matrix.repaint();
    }

    Metric metric() {
        return metric;
    }

    /** Selects a cell by id, as a click on it does. */
    void inspect(String cellId) {
        selected = cellId;
        AcademyTelemetryFeed.Cell c = null;
        for (AcademyTelemetryFeed.Cell x : last.cells()) if (x.id().equals(cellId)) c = x;
        inspectBody.removeAll();
        if (c == null) {
            inspectTitle.setText("None selected");
        } else {
            inspectTitle.setText(c.mode() + " " + c.format() + ": " + c.kit());
            List<String> lines = new ArrayList<>();
            lines.add("State: " + c.state() + (c.error() != null ? " (" + c.error() + ")" : ""));
            lines.add("Matches: " + c.matches() + " of " + c.target() + ", " + c.decided() + " decided, " + c.timeouts() + " timeouts");
            if (c.meanFightMs() >= 0) lines.add(String.format(Locale.ROOT, "Mean decided fight: %.1f s", c.meanFightMs() / 1000.0));
            if (c.hasModel()) lines.add(String.format(Locale.ROOT, "Model: %.3f won, fair share %.3f, lift %.2f", c.rate(), c.fair(), c.lift()));
            if (c.kitChecked() > 0) lines.add("Kit check: " + c.kitFailed() + " of " + c.kitChecked() + " fighters missing items");
            if (c.adminErrors() > 0) lines.add("Commands refused: " + c.adminErrors());
            for (Map.Entry<String, AcademyTelemetryFeed.KitResult> k : c.kits().entrySet()) {
                lines.add(k.getKey() + ": " + k.getValue().wins() + "/" + k.getValue().played() + (k.getValue().ok() ? "" : "  KIT FAILED"));
            }
            for (String line : lines) {
                JLabel l = style.label(line, style.muted(), Font.PLAIN, 11f);
                l.setAlignmentX(JComponent.LEFT_ALIGNMENT);
                inspectBody.add(l);
            }
        }
        inspectBody.revalidate();
        inspectBody.repaint();
    }

    String inspectedTitle() {
        return inspectTitle.getText();
    }

    @Override
    public CenterLayout layout() {
        return CenterLayout.ACADEMY;
    }

    @Override
    public JComponent component() {
        return root;
    }

    @Override
    public void update(SwarmView view) {
        lastView = view;
    }

    /** The colour and the text of a cell under the current measure. */
    Color colour(AcademyTelemetryFeed.Cell c) {
        if ("failed".equals(c.state()) || "skipped".equals(c.state())) return style.danger();
        return switch (metric) {
            case PROGRESS -> "done".equals(c.state()) ? style.ok() : "pending".equals(c.state()) ? style.raised()
                    : blend(style.raised(), style.accent(), 0.35 + 0.65 * c.progress());
            case DECIDED -> Double.isNaN(c.decidedRate()) ? style.raised() : blend(style.danger(), style.ok(), c.decidedRate());
            case FIGHT -> c.meanFightMs() < 0 ? style.raised() : blend(style.accent(), style.warn(), Math.min(1.0, c.meanFightMs() / 60_000.0));
            case LIFT -> !c.hasModel() ? style.raised() : c.lift() >= 1 ? blend(style.raised(), style.ok(), Math.min(1.0, c.lift() - 1 + 0.3))
                    : blend(style.raised(), style.danger(), Math.min(1.0, 1 - c.lift() + 0.3));
        };
    }

    String text(AcademyTelemetryFeed.Cell c) {
        if ("failed".equals(c.state()) || "skipped".equals(c.state())) return c.state();
        return switch (metric) {
            case PROGRESS -> Math.max(c.matches(), c.finished()) + "/" + c.target();
            case DECIDED -> Double.isNaN(c.decidedRate()) ? "-" : Math.round(100 * c.decidedRate()) + "%";
            case FIGHT -> c.meanFightMs() < 0 ? "-" : String.format(Locale.ROOT, "%.1fs", c.meanFightMs() / 1000.0);
            case LIFT -> !c.hasModel() ? "-" : String.format(Locale.ROOT, "%.2fx", c.lift());
        };
    }

    private static Color blend(Color a, Color b, double t) {
        double u = Math.max(0, Math.min(1, t));
        return new Color((int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * u),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * u),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * u));
    }

    /** The kit by format matrix. Rows: kits (with their mode); columns: formats; a cell: the plan cell there. */
    final class MatrixCanvas extends JComponent {
        static final int ROW_HEAD = 230, COL_HEAD = 34, CELL_W = 92, CELL_H = 24;

        MatrixCanvas() {
            setOpaque(true);
            setToolTipText("");
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    AcademyTelemetryFeed.Cell c = cellAt(e.getX(), e.getY());
                    if (c != null) inspect(c.id());
                }
            });
        }

        AcademyTelemetryFeed.Cell cellAt(int x, int y) {
            List<String> cols = last.formats(), rows = last.kitRows();
            int col = (x - ROW_HEAD) / CELL_W, row = (y - COL_HEAD) / CELL_H;
            if (x < ROW_HEAD || y < COL_HEAD || col >= cols.size() || row >= rows.size()) return null;
            return last.cellAt(rows.get(row), cols.get(col));
        }

        @Override
        public String getToolTipText(MouseEvent e) {
            AcademyTelemetryFeed.Cell c = cellAt(e.getX(), e.getY());
            return c == null ? null : c.id() + ": " + c.state() + ", " + c.matches() + "/" + c.target() + " matches";
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(ROW_HEAD + CELL_W * Math.max(1, last.formats().size()) + 20,
                    COL_HEAD + CELL_H * Math.max(1, last.kitRows().size()) + 20);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(style.bg());
            g.fillRect(0, 0, getWidth(), getHeight());
            List<String> cols = last.formats(), rows = last.kitRows();
            g.setFont(AppStyle.font(Font.PLAIN, 11f));
            FontMetrics fm = g.getFontMetrics();
            if (cols.isEmpty()) {
                g.setColor(style.muted());
                g.drawString(last.present() ? "This plan has no fight cells (kit check or training only): see the HUD."
                        : "No academy yet: pick a plan and press Start.", 16, 28);
                g.dispose();
                return;
            }
            g.setColor(style.text());
            for (int i = 0; i < cols.size(); i++) {
                g.drawString(cols.get(i), ROW_HEAD + i * CELL_W + 6, COL_HEAD - 10);
            }
            for (int r = 0; r < rows.size(); r++) {
                int y = COL_HEAD + r * CELL_H;
                g.setColor(style.text());
                String label = rows.get(r);
                while (fm.stringWidth(label) > ROW_HEAD - 12 && label.length() > 4) label = label.substring(0, label.length() - 2);
                g.drawString(label, 8, y + CELL_H - 8);
                for (int i = 0; i < cols.size(); i++) {
                    AcademyTelemetryFeed.Cell c = last.cellAt(rows.get(r), cols.get(i));
                    int x = ROW_HEAD + i * CELL_W;
                    if (c == null) {
                        g.setColor(style.surface());
                        g.fillRect(x + 1, y + 1, CELL_W - 2, CELL_H - 2);
                        continue;
                    }
                    Color fill = colour(c);
                    g.setColor(fill);
                    g.fillRect(x + 1, y + 1, CELL_W - 2, CELL_H - 2);
                    if (c.id().equals(selected) || "running".equals(c.state())) {
                        g.setColor(style.accent());
                        g.drawRect(x + 1, y + 1, CELL_W - 3, CELL_H - 3);
                    }
                    double lum = 0.299 * fill.getRed() + 0.587 * fill.getGreen() + 0.114 * fill.getBlue();
                    g.setColor(lum > 140 ? Color.BLACK : Color.WHITE);
                    g.drawString(text(c), x + 6, y + CELL_H - 8);
                }
            }
            g.dispose();
        }
    }
}

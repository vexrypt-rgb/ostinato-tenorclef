package baritone.swarm.center.app;

import baritone.swarm.center.feed.BenchmarkFeed;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Ostinato: the academy view's "Training shortcut" form: a Desktop icon that starts a training fleet sized by hand
 * (bots, tick threads, fleet heap, fights at once) and the Command Center, through {@link TrainingShortcutBuilder}.
 * "Use benchmark" fills it from the machine benchmark's answer.
 */
public final class TrainingShortcutPanel {

    private final AppStyle style;
    private final JPanel root;
    private final JTextField name, server, rcon;
    private final JSpinner bots, threads, heap, fights;
    private final JCheckBox benchmarkFirst, openCenter;
    private final JLabel preview, status;
    private final Consumer<String> onStatus;
    private Path repoRoot, swarmCenterDir, desktopDirOverride;
    private int controlPort = 18085;
    private BenchmarkFeed bench = BenchmarkFeed.EMPTY;

    public TrainingShortcutPanel(AppStyle style, Consumer<String> onStatus) {
        this.style = style;
        this.onStatus = onStatus == null ? s -> {} : onStatus;
        root = style.panel(new BorderLayout(6, 4), style.surface());
        root.setName("training:panel");
        root.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, style.accent()),
                BorderFactory.createEmptyBorder(6, 10, 6, 10)));
        root.setVisible(false);

        name = style.field(20, "Ostinato Training", "Shortcut name");
        name.setName("training:name");
        server = style.field(14, "127.0.0.1:25565", "Minecraft server host:port");
        server.setName("training:server");
        rcon = style.field(14, "127.0.0.1:25575", "The server's RCON host:port (the password is never written: see below)");
        rcon.setName("training:rcon");
        name.setText("Ostinato Training");
        server.setText("127.0.0.1:25565");
        rcon.setText("127.0.0.1:25575");
        int cores = Runtime.getRuntime().availableProcessors();
        bots = spinner("training:bots", 40, 2, 100, 2);
        threads = spinner("training:threads", Math.max(1, Math.min(8, cores)), 1, 64, 1);
        heap = spinner("training:heap", 4, 1, 64, 1);
        fights = spinner("training:fights", 20, 1, 50, 1);
        benchmarkFirst = check("training:benchmark", "Benchmark the machine first", false);
        openCenter = check("training:center", "Open the Command Center", true);

        JPanel rows = style.panel(null, null);
        rows.setLayout(new javax.swing.BoxLayout(rows, javax.swing.BoxLayout.Y_AXIS));
        rows.add(row(label("Training shortcut", true), label("Name", false), name, label("Server", false), server,
                label("RCON", false), rcon));
        rows.add(row(label("Bots", false), bots, label("Tick threads", false), threads, label("Fleet RAM GB", false), heap,
                label("Fights at once", false), fights, benchmarkFirst, openCenter));
        preview = label("", false);
        preview.setName("training:preview");
        status = label("No password is written: the launcher reads " + TrainingShortcutBuilder.PASSWORD_ENV + ", or the file "
                + TrainingShortcutBuilder.PASSWORD_FILE + " beside its launchers folder.", false);
        status.setName("training:status");
        rows.add(row(preview));
        rows.add(row(status));
        root.add(rows, BorderLayout.CENTER);

        JPanel buttons = style.panel(new FlowLayout(FlowLayout.RIGHT, 4, 0), null);
        JButton fromBench = style.button("Use benchmark");
        fromBench.setName("training:frombench");
        fromBench.setToolTipText("Fill bots, fights at once and fleet RAM from the machine benchmark's answer");
        fromBench.addActionListener(e -> useBenchmark());
        JButton create = style.button("Create Desktop Icon");
        create.setName("training:create");
        create.addActionListener(e -> create());
        JButton close = style.button("Close");
        close.setName("training:close");
        close.addActionListener(e -> root.setVisible(false));
        buttons.add(fromBench);
        buttons.add(create);
        buttons.add(close);
        root.add(buttons, BorderLayout.EAST);

        javax.swing.event.ChangeListener refresh = e -> refreshPreview();
        for (JSpinner s : new JSpinner[]{bots, threads, heap, fights}) s.addChangeListener(refresh);
        benchmarkFirst.addActionListener(e -> refreshPreview());
        refreshPreview();
    }

    private JSpinner spinner(String n, int v, int min, int max, int step) {
        JSpinner s = new JSpinner(new SpinnerNumberModel(v, min, max, step));
        s.setName(n);
        s.setPreferredSize(new java.awt.Dimension(54, 22));
        return s;
    }

    private JCheckBox check(String n, String text, boolean on) {
        JCheckBox c = new JCheckBox(text, on);
        c.setName(n);
        c.setOpaque(false);
        c.setForeground(style.text());
        c.setFont(AppStyle.font(Font.PLAIN, 11f));
        return c;
    }

    private JLabel label(String text, boolean bold) {
        return style.label(text, bold ? style.accent() : style.muted(), bold ? Font.BOLD : Font.PLAIN, 11f);
    }

    private JPanel row(JComponent... parts) {
        JPanel r = style.panel(new FlowLayout(FlowLayout.LEFT, 4, 1), null);
        for (JComponent c : parts) r.add(c);
        return r;
    }

    private static int val(JSpinner s) {
        return ((Number) s.getValue()).intValue();
    }

    public JComponent component() {
        return root;
    }

    public void toggle() {
        refreshPreview();
        root.setVisible(!root.isVisible());
        root.revalidate();
    }

    public void configurePaths(Path repoRoot, Path swarmCenterDir, Path desktopDirOverride, int controlPort) {
        this.repoRoot = repoRoot;
        this.swarmCenterDir = swarmCenterDir;
        this.desktopDirOverride = desktopDirOverride;
        if (controlPort > 0) this.controlPort = controlPort;
        refreshPreview();
    }

    public void setBenchmark(BenchmarkFeed feed) {
        bench = feed == null ? BenchmarkFeed.EMPTY : feed;
    }

    /** Fills bots, fights at once and the fleet heap from the benchmark's answer. */
    void useBenchmark() {
        if (bench.recommendedBots() <= 0) {
            status.setText("No benchmark answer yet: run the machine benchmark first.");
            status.setForeground(style.warn());
            return;
        }
        bots.setValue(Math.max(2, Math.min(100, bench.recommendedBots())));
        fights.setValue(Math.max(1, Math.min(50, bench.recommendedFights())));
        if (bench.suggestedXmxGb() > 0) heap.setValue(Math.max(1, Math.min(64, bench.suggestedXmxGb())));
        status.setText("Filled from the benchmark: " + bench.recommendedBots() + " bots, " + bench.recommendedFights() + " fights at once.");
        status.setForeground(style.ok());
        refreshPreview();
    }

    public TrainingShortcutBuilder.Request buildRequest() {
        return new TrainingShortcutBuilder.Request(name.getText(), server.getText(), rcon.getText(), val(bots), val(threads), val(heap),
                val(fights), controlPort, benchmarkFirst.isSelected(), openCenter.isSelected(), repoRoot, swarmCenterDir,
                desktopDirOverride, null);
    }

    private void refreshPreview() {
        try {
            TrainingShortcutBuilder.Request req = buildRequest();
            TrainingShortcutBuilder.Settings s = TrainingShortcutBuilder.settings(req);
            preview.setText(TrainingShortcutBuilder.describe(s) + ". Icon: "
                    + DesktopShortcutBuilder.previewShortcutPath(req.asShortcut()).getFileName());
            preview.setForeground(style.muted());
        } catch (IllegalArgumentException e) {
            preview.setText("Invalid input: " + e.getMessage());
            preview.setForeground(style.warn());
        }
    }

    private void create() {
        try {
            DesktopShortcutBuilder.Result r = TrainingShortcutBuilder.create(buildRequest());
            status.setText(r.summary());
            status.setForeground(style.ok());
            onStatus.accept(r.summary());
        } catch (Exception ex) {
            String msg = "Training shortcut error: " + ex.getMessage();
            status.setText(msg);
            status.setForeground(style.danger());
            onStatus.accept(msg);
        }
    }

    String previewText() {
        return preview.getText();
    }

    String statusText() {
        return status.getText();
    }
}

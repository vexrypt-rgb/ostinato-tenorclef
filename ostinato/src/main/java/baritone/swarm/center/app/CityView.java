package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.feed.CityTelemetryFeed;
import baritone.swarm.center.feed.CityVoxelWorld;
import baritone.swarm.center.feed.SwarmView;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JToggleButton;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Real-time isometric Living City &amp; Subterranean Backrooms layout ({@link CenterLayout#CITY}, {@code --layout city}).
 * Combines:
 * <ul>
 *   <li>Live {@link CityIsoCanvas} with {@code Surface}, {@code Backrooms Cutaway}, and {@code Split / X-Ray} modes.</li>
 *   <li>Real-time bot count scaler ({@code -2 / spinner / +2 / Scale}) adjusting {@code N} live without restarting.</li>
 *   <li>One-click {@code Create Desktop Icon} button toggling the inline {@link DesktopShortcutPanel}.</li>
 *   <li>Live HUD sidebar (bots, per-role counts, RAM MB &amp; MB/bot, town ring, buildings &amp; Backrooms tiles,
 *       warehouse stock, active blueprint progress bars, and click-to-inspect details).</li>
 * </ul>
 */
public final class CityView implements LayoutView {

    private final AppStyle style;
    private final Commands commands;
    private final JPanel root;
    private final CityIsoCanvas canvas;
    private final DesktopShortcutPanel shortcutPanel;

    private final JToggleButton surfaceBtn;
    private final JToggleButton cutawayBtn;
    private final JToggleButton xrayBtn;
    private final JSpinner cutawayYSpinner;
    private final JSpinner botCountSpinner;
    private final JToggleButton desktopIconBtn;

    private final JLabel hudBots;
    private final JLabel hudRam;
    private final JLabel hudRing;
    private final JLabel hudBackrooms;
    private final JLabel hudRoles;
    private final JLabel hudWarehouse;
    private final JPanel progressList;
    private final JLabel inspectTitle;
    private final JPanel inspectBody;

    private IntConsumer onScaleFleet;
    private Consumer<String> onFooterStatus = s -> {};
    private SwarmView lastView = SwarmView.EMPTY;
    private CityTelemetryFeed lastTelemetry = CityTelemetryFeed.EMPTY;
    private boolean updatingControls;

    public CityView(AppStyle style, Commands commands) {
        this.style = style;
        this.commands = commands;

        root = style.panel(new BorderLayout(), style.bg());
        root.setName("city:root");

        // --- Top City Toolbar ---
        JPanel toolbar = style.panel(new FlowLayout(FlowLayout.LEFT, 6, 4), style.surface());
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, style.line()));

        ButtonGroup modeGroup = new ButtonGroup();
        surfaceBtn = style.toggle("Surface");
        surfaceBtn.setName("city:mode:surface");
        surfaceBtn.setSelected(true);
        cutawayBtn = style.toggle("Backrooms Cutaway");
        cutawayBtn.setName("city:mode:cutaway");
        xrayBtn = style.toggle("Split / X-Ray");
        xrayBtn.setName("city:mode:xray");
        modeGroup.add(surfaceBtn);
        modeGroup.add(cutawayBtn);
        modeGroup.add(xrayBtn);

        toolbar.add(surfaceBtn);
        toolbar.add(cutawayBtn);
        toolbar.add(xrayBtn);

        toolbar.add(style.label("Cut Y:", style.muted(), Font.PLAIN, 11f));
        cutawayYSpinner = new JSpinner(new SpinnerNumberModel(56, -64, 256, 1));
        cutawayYSpinner.setName("city:cutawayY");
        cutawayYSpinner.setPreferredSize(new Dimension(58, 24));
        toolbar.add(cutawayYSpinner);

        JButton rotL = style.button("⟲");
        rotL.setName("city:rotL");
        JButton rotR = style.button("⟳");
        rotR.setName("city:rotR");
        JButton resetCam = style.button("Reset");
        resetCam.setName("city:resetCam");
        toolbar.add(rotL);
        toolbar.add(rotR);
        toolbar.add(resetCam);

        // --- Real-Time Adjustable Bot Count Control ---
        toolbar.add(style.label("  Bots:", style.text(), Font.BOLD, 11f));
        JButton minusBots = style.button("-2");
        minusBots.setName("city:bots:minus");
        botCountSpinner = new JSpinner(new SpinnerNumberModel(12, 1, 100, 1));
        botCountSpinner.setName("city:bots:count");
        botCountSpinner.setPreferredSize(new Dimension(56, 24));
        JButton plusBots = style.button("+2");
        plusBots.setName("city:bots:plus");
        JButton applyScale = style.button("Scale Live");
        applyScale.setName("city:bots:apply");
        applyScale.setToolTipText("Adjust headless bot count in real time without restarting");
        toolbar.add(minusBots);
        toolbar.add(botCountSpinner);
        toolbar.add(plusBots);
        toolbar.add(applyScale);

        // --- One-Click Desktop Shortcut Button ---
        desktopIconBtn = style.toggle("Create Desktop Icon");
        desktopIconBtn.setName("city:desktopIcon");
        desktopIconBtn.setToolTipText("Create a clickable Desktop shortcut to launch this Living City showcase");
        toolbar.add(desktopIconBtn);

        shortcutPanel = new DesktopShortcutPanel(style,
                msg -> onFooterStatus.accept(msg),
                () -> {
                    desktopIconBtn.setSelected(false);
                    root.revalidate();
                });

        JPanel topStack = style.panel(new BorderLayout(), null);
        topStack.add(toolbar, BorderLayout.NORTH);
        topStack.add(shortcutPanel.component(), BorderLayout.SOUTH);
        root.add(topStack, BorderLayout.NORTH);

        // --- Center Isometric Canvas ---
        canvas = new CityIsoCanvas(style);
        root.add(canvas, BorderLayout.CENTER);

        // --- Right Live HUD & Inspector Sidebar ---
        JPanel sidebar = style.panel(null, style.surface());
        sidebar.setLayout(new BoxLayout(sidebar, BoxLayout.Y_AXIS));
        sidebar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 1, 0, 0, style.line()),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        sidebar.setPreferredSize(new Dimension(285, 560));

        sidebar.add(sectionTitle("Living City & Backrooms HUD"));
        hudBots = hudLine("city:hud:bots", "Bots: 0 / 0 active");
        hudRam = hudLine("city:hud:ram", "RAM: 0.0 MB (0.0 MB/bot)");
        hudRing = hudLine("city:hud:ring", "Surface: Ring 0 | 0 / 0 buildings");
        hudBackrooms = hudLine("city:hud:backrooms", "Backrooms: 0 / 0 tiles (Y=50)");
        sidebar.add(hudBots);
        sidebar.add(hudRam);
        sidebar.add(hudRing);
        sidebar.add(hudBackrooms);
        sidebar.add(Box.createVerticalStrut(8));

        sidebar.add(sectionTitle("Roles"));
        hudRoles = hudLine("city:hud:roles", "No roles assigned yet");
        sidebar.add(hudRoles);
        sidebar.add(Box.createVerticalStrut(8));

        sidebar.add(sectionTitle("Warehouse Reserves"));
        hudWarehouse = hudLine("city:hud:warehouse", "Empty / awaiting warehouse");
        sidebar.add(hudWarehouse);
        sidebar.add(Box.createVerticalStrut(8));

        sidebar.add(sectionTitle("Active Blueprint Progress"));
        progressList = style.panel(null, null);
        progressList.setLayout(new BoxLayout(progressList, BoxLayout.Y_AXIS));
        progressList.setName("city:hud:progress");
        sidebar.add(progressList);
        sidebar.add(Box.createVerticalStrut(8));

        sidebar.add(sectionTitle("Inspector (Click Bot or Building)"));
        inspectTitle = style.label("None selected", style.text(), Font.BOLD, 11f);
        inspectTitle.setName("city:inspect:title");
        inspectBody = style.panel(null, null);
        inspectBody.setLayout(new BoxLayout(inspectBody, BoxLayout.Y_AXIS));
        inspectBody.setName("city:inspect:body");
        sidebar.add(inspectTitle);
        sidebar.add(inspectBody);
        sidebar.add(Box.createVerticalGlue());

        JScrollPane sideScroll = new JScrollPane(sidebar);
        sideScroll.setBorder(null);
        sideScroll.setPreferredSize(new Dimension(295, 560));
        root.add(sideScroll, BorderLayout.EAST);

        // --- Listeners ---
        surfaceBtn.addActionListener(e -> canvas.setMode(CityIsoCanvas.Mode.SURFACE));
        cutawayBtn.addActionListener(e -> canvas.setMode(CityIsoCanvas.Mode.BACKROOMS_CUTAWAY));
        xrayBtn.addActionListener(e -> canvas.setMode(CityIsoCanvas.Mode.SPLIT_XRAY));
        cutawayYSpinner.addChangeListener(e -> {
            if (!updatingControls) {
                canvas.setCutawayY(((Number) cutawayYSpinner.getValue()).intValue());
            }
        });
        rotL.addActionListener(e -> canvas.rotateQuarter(-1));
        rotR.addActionListener(e -> canvas.rotateQuarter(1));
        resetCam.addActionListener(e -> canvas.resetCamera());

        minusBots.addActionListener(e -> adjustBots(-2));
        plusBots.addActionListener(e -> adjustBots(2));
        applyScale.addActionListener(e -> triggerLiveScale(((Number) botCountSpinner.getValue()).intValue()));

        desktopIconBtn.addActionListener(e -> {
            if (desktopIconBtn.isSelected()) {
                int n = ((Number) botCountSpinner.getValue()).intValue();
                String pal = lastTelemetry.palette() == null || lastTelemetry.palette().isBlank() ? "survival" : lastTelemetry.palette();
                shortcutPanel.populate(
                        "Living City & Backrooms (" + n + " Bots)",
                        "@city start bots=" + n + " palette=" + pal,
                        lastView.server(),
                        n,
                        true);
                shortcutPanel.open();
            } else {
                shortcutPanel.hide();
            }
            root.revalidate();
        });

        canvas.setOnInspect(insp -> {
            inspectTitle.setText(insp.kind() + ": " + insp.title());
            inspectBody.removeAll();
            for (String line : insp.lines()) {
                JLabel l = style.label(line, style.muted(), Font.PLAIN, 11f);
                inspectBody.add(l);
            }
            inspectBody.revalidate();
            inspectBody.repaint();
        });
    }

    private JLabel sectionTitle(String text) {
        JLabel l = style.label(text, style.accent(), Font.BOLD, 11f);
        l.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        return l;
    }

    private JLabel hudLine(String name, String text) {
        JLabel l = style.label(text, style.text(), Font.PLAIN, 11f);
        l.setName(name);
        l.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        return l;
    }

    private void adjustBots(int delta) {
        int cur = ((Number) botCountSpinner.getValue()).intValue();
        int next = Math.max(1, Math.min(100, cur + delta));
        botCountSpinner.setValue(next);
        triggerLiveScale(next);
    }

    private void triggerLiveScale(int target) {
        int clamped = Math.max(1, Math.min(100, target));
        if (onScaleFleet != null) {
            onScaleFleet.accept(clamped);
        }
        String host = lastView.hostBot();
        if (commands != null) {
            commands.line("@city scale " + clamped, host, null);
        }
        onFooterStatus.accept("Scaling headless fleet live to " + clamped + " bot(s)...");
    }

    public void setOnScaleFleet(IntConsumer onScaleFleet) {
        this.onScaleFleet = onScaleFleet;
    }

    public void setOnFooterStatus(Consumer<String> onFooterStatus) {
        this.onFooterStatus = onFooterStatus == null ? s -> {} : onFooterStatus;
    }

    public void configureShortcutPaths(Path repoRoot, Path swarmCenterDir, Path desktopDirOverride, int controlPort) {
        shortcutPanel.configurePaths(repoRoot, swarmCenterDir, desktopDirOverride, controlPort);
    }

    public CityIsoCanvas canvas() { return canvas; }
    public DesktopShortcutPanel shortcutPanel() { return shortcutPanel; }

    public void setMode(CityIsoCanvas.Mode mode) {
        canvas.setMode(mode);
        surfaceBtn.setSelected(mode == CityIsoCanvas.Mode.SURFACE);
        cutawayBtn.setSelected(mode == CityIsoCanvas.Mode.BACKROOMS_CUTAWAY);
        xrayBtn.setSelected(mode == CityIsoCanvas.Mode.SPLIT_XRAY);
    }

    /** Updates live voxel world + city telemetry alongside the standard {@link SwarmView}. */
    public void updateCity(CityVoxelWorld world, CityTelemetryFeed telemetry, SwarmView view) {
        this.lastView = view == null ? SwarmView.EMPTY : view;
        this.lastTelemetry = telemetry == null ? CityTelemetryFeed.EMPTY : telemetry;
        canvas.updateData(world, this.lastTelemetry, this.lastView);
        refreshHud();
    }

    @Override
    public CenterLayout layout() {
        return CenterLayout.CITY;
    }

    @Override
    public JComponent component() {
        return root;
    }

    @Override
    public void update(SwarmView view) {
        this.lastView = view == null ? SwarmView.EMPTY : view;
        canvas.updateData(null, lastTelemetry, this.lastView);
        refreshHud();
    }

    private void refreshHud() {
        CityTelemetryFeed t = lastTelemetry;
        int curBots = Math.max(t.currentBots(), lastView.bots().size());
        int tgtBots = t.targetBots() > 0 ? t.targetBots() : curBots;
        hudBots.setText("Bots: " + curBots + " / " + tgtBots + " active | Leases: " + t.activeLeases());
        hudRam.setText(String.format("RAM: %.1f MB (%.2f MB/bot)", t.ramUsedMb(), t.ramPerBotMb()));
        hudRing.setText("Surface: Ring " + t.ring() + " | " + t.surfaceCompleted() + "/" + t.surfaceTotal() + " buildings");
        hudBackrooms.setText("Backrooms: " + t.backroomsCompleted() + "/" + t.backroomsTotal() + " tiles (Y=" + t.backroomsY() + ")");

        if (t.roleCounts().isEmpty()) {
            hudRoles.setText("<html>Awaiting @city start</html>");
        } else {
            StringBuilder rb = new StringBuilder("<html>");
            int col = 0;
            for (Map.Entry<String, Integer> e : t.roleCounts().entrySet()) {
                if (e.getValue() <= 0) continue;
                if (col > 0) rb.append(col % 2 == 0 ? "<br/>" : " &nbsp; ");
                rb.append(shortRole(e.getKey())).append(": <b>").append(e.getValue()).append("</b>");
                col++;
            }
            rb.append("</html>");
            hudRoles.setText(rb.toString());
        }

        if (t.warehouseStock().isEmpty()) {
            hudWarehouse.setText("<html>No stock reported yet</html>");
        } else {
            StringBuilder wb = new StringBuilder("<html>");
            int idx = 0;
            for (Map.Entry<String, Integer> e : t.warehouseStock().entrySet()) {
                if (idx >= 8) break;
                if (idx > 0) wb.append(idx % 2 == 0 ? "<br/>" : " | ");
                wb.append(e.getKey()).append(": <b>").append(e.getValue()).append("</b>");
                idx++;
            }
            wb.append("</html>");
            hudWarehouse.setText(wb.toString());
        }

        progressList.removeAll();
        List<CityTelemetryFeed.StructureInfo> active = new java.util.ArrayList<>();
        for (CityTelemetryFeed.StructureInfo b : t.buildings()) {
            if (!"OPERATIONAL".equalsIgnoreCase(b.stage())) active.add(b);
        }
        for (CityTelemetryFeed.StructureInfo bt : t.backroomsTiles()) {
            if (!"OPERATIONAL".equalsIgnoreCase(bt.stage())) active.add(bt);
        }
        int shown = Math.min(5, active.size());
        if (shown == 0) {
            progressList.add(style.label("All planned structures complete", style.muted(), Font.PLAIN, 11f));
        } else {
            for (int i = 0; i < shown; i++) {
                CityTelemetryFeed.StructureInfo st = active.get(i);
                int pct = (int) Math.round(st.progressRatio() * 100.0);
                JProgressBar bar = new JProgressBar(0, 100);
                bar.setValue(pct);
                bar.setStringPainted(true);
                bar.setString((st.backrooms() ? "[BR] " : "[SF] ") + st.kind() + " " + pct + "%");
                bar.setMaximumSize(new Dimension(260, 18));
                bar.setAlignmentX(JComponent.LEFT_ALIGNMENT);
                progressList.add(bar);
                progressList.add(Box.createVerticalStrut(3));
            }
        }
        progressList.revalidate();
        progressList.repaint();

        if (!updatingControls && tgtBots > 0 && !botCountSpinner.isFocusOwner()) {
            updatingControls = true;
            try {
                if (lastTelemetry != CityTelemetryFeed.EMPTY) {
                    cutawayYSpinner.setValue(canvas.cutawayY());
                }
            } finally {
                updatingControls = false;
            }
        }
    }

    private static String shortRole(String role) {
        return switch (role) {
            case "SURFACE_BUILDER" -> "Builders";
            case "BACKROOMS_CREW" -> "Backrooms";
            case "FARMER_RANCHER" -> "Farmers";
            case "SPAWNPROOF_UPKEEP" -> "Light/Upkeep";
            case "COURIER" -> "Couriers";
            case "MINER" -> "Miners";
            case "ALCHEMIST" -> "Alchemists";
            case "ARTISAN" -> "Artisans";
            case "GUARD" -> "Guards";
            case "SCOUT" -> "Scouts";
            default -> role;
        };
    }
}

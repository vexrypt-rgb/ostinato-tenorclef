package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.feed.BotFeed;
import baritone.swarm.center.feed.CityTelemetryFeed;
import baritone.swarm.center.feed.CityVoxelWorld;
import baritone.swarm.center.feed.CompetitionTelemetryFeed;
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
    private final JToggleButton goalsBtn;
    private final JToggleButton dimOverworldBtn;
    private final JToggleButton dimNetherBtn;
    private final JToggleButton dimEndBtn;
    private final JSpinner cutawayYSpinner;
    private final JSpinner botCountSpinner;
    private final JToggleButton desktopIconBtn;
    private final javax.swing.JComboBox<String> followBotBox;
    private final JPanel goalRosterPanel;

    // Live Race, Strategy & Manhunt Scoreboard panel
    private final JPanel racePanel;
    private final JPanel legacyCityPanel;
    private final JLabel raceMetaLabel;
    private final JLabel raceScoresLabel;
    private final JLabel raceEggLabel;
    private final JLabel raceCrimsonLabel;
    private final JLabel raceCobaltLabel;
    private final JLabel raceGuildLabel;
    private final JLabel raceTickerLabel;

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
    private Consumer<Character> onDimensionChange = d -> {};
    private Consumer<String> onFooterStatus = s -> {};
    private SwarmView lastView = SwarmView.EMPTY;
    private CityTelemetryFeed lastTelemetry = CityTelemetryFeed.EMPTY;
    private CompetitionTelemetryFeed lastCompetition = CompetitionTelemetryFeed.EMPTY;
    private boolean updatingControls;

    public CityView(AppStyle style, Commands commands) {
        this.style = style;
        this.commands = commands;

        root = style.panel(new BorderLayout(), style.bg());
        root.setName("city:root");

        // --- Top City Toolbar ---
        JPanel toolbar = style.panel(new FlowLayout(FlowLayout.LEFT, 4, 3), style.surface());
        toolbar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, style.line()));

        ButtonGroup modeGroup = new ButtonGroup();
        surfaceBtn = style.toggle("Surface");
        surfaceBtn.setName("city:mode:surface");
        surfaceBtn.setSelected(true);
        cutawayBtn = style.toggle("Cutaway");
        cutawayBtn.setName("city:mode:cutaway");
        xrayBtn = style.toggle("X-Ray");
        xrayBtn.setName("city:mode:xray");
        modeGroup.add(surfaceBtn);
        modeGroup.add(cutawayBtn);
        modeGroup.add(xrayBtn);

        toolbar.add(surfaceBtn);
        toolbar.add(cutawayBtn);
        toolbar.add(xrayBtn);

        goalsBtn = style.toggle("Goals");
        goalsBtn.setName("city:goals");
        goalsBtn.setSelected(true);
        goalsBtn.setToolTipText("Toggle 3D planned paths, destination beacons, and live goal tags");
        toolbar.add(goalsBtn);

        // --- Dimension Switcher (Overworld | Nether | The End) ---
        toolbar.add(style.label(" Dim:", style.text(), Font.BOLD, 11f));
        ButtonGroup dimGroup = new ButtonGroup();
        dimOverworldBtn = style.toggle("Overworld");
        dimOverworldBtn.setName("city:dim:o");
        dimOverworldBtn.setSelected(true);
        dimNetherBtn = style.toggle("Nether");
        dimNetherBtn.setName("city:dim:n");
        dimEndBtn = style.toggle("End");
        dimEndBtn.setName("city:dim:e");
        dimGroup.add(dimOverworldBtn);
        dimGroup.add(dimNetherBtn);
        dimGroup.add(dimEndBtn);
        toolbar.add(dimOverworldBtn);
        toolbar.add(dimNetherBtn);
        toolbar.add(dimEndBtn);

        toolbar.add(style.label("Y:", style.muted(), Font.PLAIN, 11f));
        cutawayYSpinner = new JSpinner(new SpinnerNumberModel(56, -64, 256, 1));
        cutawayYSpinner.setName("city:cutawayY");
        cutawayYSpinner.setPreferredSize(new Dimension(52, 24));
        toolbar.add(cutawayYSpinner);

        JButton rotL = style.button("⟲");
        rotL.setName("city:rotL");
        JButton rotR = style.button("⟳");
        rotR.setName("city:rotR");
        JButton resetCam = style.button("Reset");
        resetCam.setName("city:resetCam");
        JButton focusGuild = style.button("Citadel");
        focusGuild.setName("city:cam:guild");
        JButton focusCrimson = style.button("Crimson");
        focusCrimson.setName("city:cam:crimson");
        JButton focusCobalt = style.button("Cobalt");
        focusCobalt.setName("city:cam:cobalt");
        toolbar.add(rotL);
        toolbar.add(rotR);
        toolbar.add(resetCam);
        toolbar.add(focusGuild);
        toolbar.add(focusCrimson);
        toolbar.add(focusCobalt);

        // --- Real-Time Adjustable Bot Count Control ---
        toolbar.add(style.label(" Bots:", style.text(), Font.BOLD, 11f));
        JButton minusBots = style.button("-2");
        minusBots.setName("city:bots:minus");
        botCountSpinner = new JSpinner(new SpinnerNumberModel(12, 1, 100, 1));
        botCountSpinner.setName("city:bots:count");
        botCountSpinner.setPreferredSize(new Dimension(50, 24));
        JButton plusBots = style.button("+2");
        plusBots.setName("city:bots:plus");
        JButton applyScale = style.button("Scale");
        applyScale.setName("city:bots:apply");
        applyScale.setToolTipText("Adjust headless bot count in real time without restarting");
        toolbar.add(minusBots);
        toolbar.add(botCountSpinner);
        toolbar.add(plusBots);
        toolbar.add(applyScale);

        // --- One-Click Desktop Shortcut Button ---
        desktopIconBtn = style.toggle("Shortcut");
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
        sidebar.setPreferredSize(new Dimension(320, 560));

        // --- Live Race, Strategy & Manhunt Scoreboard ---
        racePanel = style.panel(null, style.surface());
        racePanel.setLayout(new BoxLayout(racePanel, BoxLayout.Y_AXIS));
        racePanel.setName("city:race:panel");
        racePanel.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        racePanel.add(sectionTitle("Race, Strategy & Dragon Egg Manhunt"));
        raceMetaLabel = hudLine("city:race:meta", "22 bots | 20.0 TPS | 0 MB");
        raceScoresLabel = hudLine("city:race:scores", "<html><b style='color:#E53935'>Crimson 0</b> vs <b style='color:#2979FF'>Cobalt 0</b></html>");
        raceEggLabel = hudLine("city:race:egg", "Egg: End Island (0, 65, 0)");
        raceCrimsonLabel = hudLine("city:race:crimson", "<html><b style='color:#E53935'>Crimson</b>: awaiting @compete start</html>");
        raceCobaltLabel = hudLine("city:race:cobalt", "<html><b style='color:#2979FF'>Cobalt</b>: awaiting @compete start</html>");
        raceGuildLabel = hudLine("city:race:guild", "<html><b style='color:#FFB300'>Guild</b>: 0/6 Medieval Citadel structures</html>");
        raceTickerLabel = hudLine("city:race:ticker", "<html><i>No live events yet</i></html>");
        racePanel.add(raceMetaLabel);
        racePanel.add(raceScoresLabel);
        racePanel.add(raceEggLabel);
        racePanel.add(Box.createVerticalStrut(4));
        racePanel.add(raceCrimsonLabel);
        racePanel.add(Box.createVerticalStrut(4));
        racePanel.add(raceCobaltLabel);
        racePanel.add(Box.createVerticalStrut(4));
        racePanel.add(raceGuildLabel);
        racePanel.add(Box.createVerticalStrut(4));
        racePanel.add(sectionTitle("Live Ticker (Claims & PvP)"));
        racePanel.add(raceTickerLabel);
        racePanel.add(Box.createVerticalStrut(8));
        racePanel.setVisible(false);
        sidebar.add(racePanel);

        legacyCityPanel = style.panel(null, style.surface());
        legacyCityPanel.setLayout(new BoxLayout(legacyCityPanel, BoxLayout.Y_AXIS));
        legacyCityPanel.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        legacyCityPanel.add(sectionTitle("Living City & Backrooms HUD"));
        hudBots = hudLine("city:hud:bots", "Bots: 0 / 0 active");
        hudRam = hudLine("city:hud:ram", "RAM: 0.0 MB (0.0 MB/bot)");
        hudRing = hudLine("city:hud:ring", "Surface: Ring 0 | 0 / 0 buildings");
        hudBackrooms = hudLine("city:hud:backrooms", "Backrooms: 0 / 0 tiles (Y=50)");
        legacyCityPanel.add(hudBots);
        legacyCityPanel.add(hudRam);
        legacyCityPanel.add(hudRing);
        legacyCityPanel.add(hudBackrooms);
        legacyCityPanel.add(Box.createVerticalStrut(8));

        legacyCityPanel.add(sectionTitle("Roles"));
        hudRoles = hudLine("city:hud:roles", "No roles assigned yet");
        legacyCityPanel.add(hudRoles);
        legacyCityPanel.add(Box.createVerticalStrut(8));

        legacyCityPanel.add(sectionTitle("Warehouse Reserves"));
        hudWarehouse = hudLine("city:hud:warehouse", "Empty / awaiting warehouse");
        legacyCityPanel.add(hudWarehouse);
        legacyCityPanel.add(Box.createVerticalStrut(8));
        sidebar.add(legacyCityPanel);

        sidebar.add(sectionTitle("Active Blueprint Progress"));
        progressList = style.panel(null, null);
        progressList.setLayout(new BoxLayout(progressList, BoxLayout.Y_AXIS));
        progressList.setName("city:hud:progress");
        sidebar.add(progressList);
        sidebar.add(Box.createVerticalStrut(8));

        sidebar.add(sectionTitle("Camera Follow Bot"));
        followBotBox = new javax.swing.JComboBox<>(new String[]{"(Free camera)"});
        followBotBox.setName("city:followBot");
        followBotBox.setMaximumSize(new Dimension(280, 24));
        followBotBox.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        followBotBox.addActionListener(e -> {
            if (!updatingControls) {
                Object sel = followBotBox.getSelectedItem();
                canvas.followBot(sel instanceof String s ? s : null);
            }
        });
        sidebar.add(followBotBox);
        sidebar.add(Box.createVerticalStrut(6));

        sidebar.add(sectionTitle("Live Bot Goals (Click to Follow)"));
        goalRosterPanel = style.panel(null, null);
        goalRosterPanel.setLayout(new BoxLayout(goalRosterPanel, BoxLayout.Y_AXIS));
        goalRosterPanel.setName("city:goalRoster");
        goalRosterPanel.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        sidebar.add(goalRosterPanel);
        sidebar.add(Box.createVerticalStrut(6));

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
        sideScroll.setPreferredSize(new Dimension(330, 560));
        root.add(sideScroll, BorderLayout.EAST);

        // --- Listeners ---
        surfaceBtn.addActionListener(e -> canvas.setMode(CityIsoCanvas.Mode.SURFACE));
        cutawayBtn.addActionListener(e -> canvas.setMode(CityIsoCanvas.Mode.BACKROOMS_CUTAWAY));
        xrayBtn.addActionListener(e -> canvas.setMode(CityIsoCanvas.Mode.SPLIT_XRAY));
        goalsBtn.addActionListener(e -> canvas.setShowGoals(goalsBtn.isSelected()));
        dimOverworldBtn.addActionListener(e -> selectDimension('o'));
        dimNetherBtn.addActionListener(e -> selectDimension('n'));
        dimEndBtn.addActionListener(e -> selectDimension('e'));
        cutawayYSpinner.addChangeListener(e -> {
            if (!updatingControls) {
                canvas.setCutawayY(((Number) cutawayYSpinner.getValue()).intValue());
            }
        });
        rotL.addActionListener(e -> canvas.rotateQuarter(-1));
        rotR.addActionListener(e -> canvas.rotateQuarter(1));
        resetCam.addActionListener(e -> {
            selectFollowUi("(Free camera)");
            canvas.resetCamera();
        });
        focusGuild.addActionListener(e -> {
            selectFollowUi("(Free camera)");
            canvas.focusCamera(0, 66, 0, 64);
        });
        focusCrimson.addActionListener(e -> {
            selectFollowUi("(Free camera)");
            canvas.focusCamera(-100, 66, 0, 64);
        });
        focusCobalt.addActionListener(e -> {
            selectFollowUi("(Free camera)");
            canvas.focusCamera(100, 66, 0, 64);
        });
        canvas.setOnAutoDimSwitch(dim -> {
            dimOverworldBtn.setSelected(dim == 'o');
            dimNetherBtn.setSelected(dim == 'n');
            dimEndBtn.setSelected(dim == 'e');
            onDimensionChange.accept(dim);
        });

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

    public void setOnDimensionChange(Consumer<Character> onDimensionChange) {
        this.onDimensionChange = onDimensionChange == null ? d -> {} : onDimensionChange;
    }

    public void setOnCameraFocus(Consumer<int[]> onCameraFocus) {
        canvas.setOnCameraFocus(onCameraFocus);
    }

    private void selectFollowUi(String item) {
        updatingControls = true;
        try {
            followBotBox.setSelectedItem(item);
        } finally {
            updatingControls = false;
        }
    }

    private void syncFollowBotList() {
        int expected = 1 + lastView.bots().size();
        if (followBotBox.getItemCount() == expected) {
            return;
        }
        String prev = canvas.followedBot();
        updatingControls = true;
        try {
            followBotBox.removeAllItems();
            followBotBox.addItem("(Free camera)");
            for (SwarmView.BotState bs : lastView.bots()) {
                followBotBox.addItem(bs.name());
            }
            followBotBox.setSelectedItem(prev != null ? prev : "(Free camera)");
        } finally {
            updatingControls = false;
        }
    }

    public void selectDimension(char dim) {
        char norm = (dim == 'n' || dim == 'e') ? dim : 'o';
        dimOverworldBtn.setSelected(norm == 'o');
        dimNetherBtn.setSelected(norm == 'n');
        dimEndBtn.setSelected(norm == 'e');
        canvas.setActiveDimension(norm);
        onDimensionChange.accept(norm);
        onFooterStatus.accept("Viewing dimension: " + (norm == 'n' ? "The Nether" : (norm == 'e' ? "The End" : "Overworld")));
    }

    public void updateCompetition(CompetitionTelemetryFeed comp) {
        this.lastCompetition = comp == null ? CompetitionTelemetryFeed.EMPTY : comp;
        canvas.setCompetition(this.lastCompetition);
        refreshCompetitionHud();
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
        syncFollowBotList();
        canvas.updateData(world, this.lastTelemetry, this.lastView);
        refreshGoalRoster();
        refreshHud();
        refreshCompetitionHud();
    }

    private void refreshGoalRoster() {
        goalRosterPanel.removeAll();
        if (lastView.bots().isEmpty()) {
            goalRosterPanel.add(style.label("No bots connected", style.muted(), Font.PLAIN, 10.5f));
            goalRosterPanel.revalidate();
            goalRosterPanel.repaint();
            return;
        }
        String followed = canvas.followedBot();
        for (SwarmView.BotState bs : lastView.bots()) {
            BotFeed bf = bs.feed();
            CompetitionTelemetryFeed.BotInfo cb = lastCompetition.botInfo(bf.name());
            CityTelemetryFeed.BotRoleInfo ci = lastTelemetry.botInfo(bf.name());
            String task = cb != null && !cb.task().isBlank() ? cb.task()
                    : (ci != null && !ci.task().isBlank() ? ci.task() : bf.process());
            CityIsoCanvas.GoalSummary gs = CityIsoCanvas.summarizeGoal(bf, cb, task);
            char dim = bf.pos() != null ? bf.pos().dim() : 'o';
            String dimStr = CompetitionTelemetryFeed.dimBadge(dim);
            String fCol = bf.name().startsWith("Crimson") ? "#EF5350"
                    : (bf.name().startsWith("Cobalt") ? "#42A5F5"
                    : (bf.name().startsWith("Guild") ? "#FFCA28" : "#B0BEC5"));
            String gHex = String.format("#%06X", gs.colorRgb() & 0xFFFFFF);
            boolean isFol = bf.name().equalsIgnoreCase(followed);
            String html = "<html><span style='color:" + fCol + "'><b>" + (isFol ? "▶ " : "") + escHtml(bf.name())
                    + "</b></span> <span style='color:#8A94A6'>[" + dimStr + "]</span> "
                    + "<span style='color:" + gHex + "'>" + escHtml(gs.shortLabel()) + "</span>"
                    + " <span style='color:#788496'>(" + bf.health() + "hp)</span></html>";
            JLabel row = style.label(html, style.text(), Font.PLAIN, 10.5f);
            row.setAlignmentX(JComponent.LEFT_ALIGNMENT);
            row.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR));
            row.setToolTipText("Click to follow " + bf.name() + " | " + task);
            final String botName = bf.name();
            row.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                    selectFollowUi(botName);
                    canvas.followBot(botName);
                }
            });
            goalRosterPanel.add(row);
        }
        goalRosterPanel.revalidate();
        goalRosterPanel.repaint();
    }

    private void refreshCompetitionHud() {
        // Update live per-dimension bot counts on toolbar Dimension Switcher
        int owCount = 0, netCount = 0, endCount = 0;
        for (SwarmView.BotState bs : lastView.bots()) {
            BotFeed.Pos pos = bs.feed().pos();
            char d = pos == null ? 'o' : pos.dim();
            if (d == 'n') netCount++;
            else if (d == 'e') endCount++;
            else owCount++;
        }
        dimOverworldBtn.setText("OW (" + owCount + ")");
        dimNetherBtn.setText("Net (" + netCount + ")");
        dimEndBtn.setText("End (" + endCount + ")");

        CompetitionTelemetryFeed c = lastCompetition;
        boolean show = c != null && (c.running() || c.manifestTotal() > 0 || !c.bots().isEmpty());
        racePanel.setVisible(show);
        legacyCityPanel.setVisible(!show);
        if (!show) {
            return;
        }
        int curBots = Math.max(c.bots().size(), lastView.bots().size());
        String statusPrefix = c.matchCompleted()
                ? ("VICTORY: " + (c.winner().isEmpty() ? "MATCH COMPLETE" : c.winner().toUpperCase()) + " | ")
                : "";
        raceMetaLabel.setText(String.format("%s%d bots | %.1f TPS | %.0f MB | %ds",
                statusPrefix, curBots, c.tpsX10() / 10.0, c.ramUsedMb(), c.elapsedSec()));
        CompetitionTelemetryFeed.TeamInfo cr = c.crimson();
        CompetitionTelemetryFeed.TeamInfo cb = c.cobalt();
        String bannerHtml = c.matchCompleted()
                ? ("<b style='color:#FFD54F'>★ WINNER: " + escHtml(c.winner().toUpperCase())
                + (c.winReason().isEmpty() ? "" : " — " + escHtml(c.winReason())) + " ★</b><br/>")
                : "";
        raceScoresLabel.setText("<html>"
                + bannerHtml
                + "<b style='color:#E53935'>Crimson " + cr.score() + " pts</b> (" + cr.uniqueItems() + " itm, +" + cr.lockoutPoints() + " lock, K/D " + cr.kills() + "/" + cr.deaths() + ")<br/>"
                + "<b style='color:#2979FF'>Cobalt " + cb.score() + " pts</b> (" + cb.uniqueItems() + " itm, +" + cb.lockoutPoints() + " lock, K/D " + cb.kills() + "/" + cb.deaths() + ")<br/>"
                + "<b style='color:#FFB300'>Guild " + c.guild().score() + " pts</b> (" + c.guild().uniqueItems() + " itm, +" + c.guild().lockoutPoints() + " lock, " + c.guild().completed() + "/" + c.guild().total() + " Cit)"
                + "</html>");
        raceEggLabel.setText("<html><b>Dragon Egg (+" + c.dragonEggWeight() + " pts):</b> " + escHtml(c.dragonEgg().displayText()) + "</html>");
        raceCrimsonLabel.setText(formatTeamBlock("#E53935", "Crimson", cr));
        raceCobaltLabel.setText(formatTeamBlock("#2979FF", "Cobalt", cb));
        CompetitionTelemetryFeed.DiplomacyInfo dip = c.diplomacy();
        if (dip != null && !dip.pairs().isEmpty()) {
            StringBuilder db = new StringBuilder("<html><b style='color:#00E676'>Diplomacy &amp; Barter</b> ");
            db.append("<span style='font-size:9px'>(Trades: ").append(dip.completedTrades())
              .append(" | Truces: ").append(dip.mediatedTruces())
              .append(" | Lockouts: ").append(dip.lockoutTotal()).append(")</span><br/><span style='font-size:9px'>");
            for (int i = 0; i < dip.pairs().size(); i++) {
                CompetitionTelemetryFeed.RelationPair p = dip.pairs().get(i);
                if (i > 0) db.append(" | ");
                String sc = "War".equalsIgnoreCase(p.stance()) ? "#FF5252"
                        : ("Rivalry".equalsIgnoreCase(p.stance()) ? "#FFA726"
                        : ("Truce".equalsIgnoreCase(p.stance()) ? "#FFD54F"
                        : ("Friendly".equalsIgnoreCase(p.stance()) || "Allied".equalsIgnoreCase(p.stance()) ? "#69F0AE" : "#B0BEC5")));
                db.append(shortFac(p.a())).append("-").append(shortFac(p.b())).append(": ")
                  .append("<b style='color:").append(sc).append("'>").append(escHtml(p.stance())).append("</b>(")
                  .append(p.score() >= 0 ? "+" : "").append(p.score()).append(")");
            }
            db.append("</span></html>");
            raceGuildLabel.setText(db.toString());
        } else {
            raceGuildLabel.setText("<html><b style='color:#FFB300'>Architects' Guild (" + c.guild().bots() + ")</b>: "
                    + c.guild().completed() + "/" + c.guild().total() + " Citadel<br/>"
                    + "<span style='font-size:9px'>Sanctuary bounds: +/-" + c.guild().sanctuaryHalfExtent() + "</span></html>");
        }

        if (c.ticker().isEmpty()) {
            raceTickerLabel.setText("<html><i>Awaiting claims, trades &amp; lockouts...</i></html>");
        } else {
            StringBuilder tb = new StringBuilder("<html>");
            int cap = Math.min(8, c.ticker().size());
            for (int i = 0; i < cap; i++) {
                CompetitionTelemetryFeed.TickerItem it = c.ticker().get(i);
                String col = switch (it.kind().toUpperCase(java.util.Locale.ROOT)) {
                    case "TRADE" -> "#69F0AE";
                    case "MEDIATION" -> "#FFD54F";
                    case "CONFLICT" -> "#FF8A65";
                    case "LOCKOUT" -> "#CE93D8";
                    case "PVP" -> "#FF5252";
                    default -> "crimson".equalsIgnoreCase(it.faction()) ? "#EF9A9A"
                            : ("cobalt".equalsIgnoreCase(it.faction()) ? "#90CAF9" : "#FFE082");
                };
                if (i > 0) tb.append("<br/>");
                tb.append("<span style='color:").append(col).append("'>[").append(escHtml(it.kind())).append("] ")
                  .append(escHtml(it.text())).append("</span>");
            }
            tb.append("</html>");
            raceTickerLabel.setText(tb.toString());
        }
    }

    private static String formatTeamBlock(String colorHex, String name, CompetitionTelemetryFeed.TeamInfo t) {
        String ms = (t.nether() ? "[NET] " : "net ")
                + (t.stronghold() ? "[SH] " : "sh ")
                + (t.dragonSlain() ? "[DRG] " : "drg ")
                + (t.eggCaptured() ? "[EGG] " : "egg ")
                + (t.elytraLooted() ? "[ELY]" : "ely");
        return "<html><b style='color:" + colorHex + "'>" + name + "</b>: <b>" + escHtml(t.strategy())
                + "</b> [" + escHtml(t.roleSplit()) + "] (pivots: " + t.pivots() + ")<br/>"
                + "<span style='font-size:9px'>Pivot: " + escHtml(t.lastPivotReason()) + "<br/>"
                + "Milestones: " + ms + "</span></html>";
    }

    private static String shortFac(String f) {
        if (f == null) return "?";
        return switch (f.toLowerCase(java.util.Locale.ROOT)) {
            case "crimson" -> "CR";
            case "cobalt" -> "CB";
            case "guild" -> "GD";
            default -> f.toUpperCase(java.util.Locale.ROOT);
        };
    }

    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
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

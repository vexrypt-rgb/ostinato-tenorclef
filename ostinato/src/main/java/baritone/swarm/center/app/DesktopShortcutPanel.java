package baritone.swarm.center.app;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Compact, non-focus-stealing inline Swing panel for creating a one-click Desktop shortcut
 * and sanitized launcher script via {@link DesktopShortcutBuilder}.
 * Reusable from both {@link CityView} and {@link CommandPalette}.
 */
public final class DesktopShortcutPanel {

    private final AppStyle style;
    private final JPanel root;
    private final JTextField nameField;
    private final JTextField commandField;
    private final JTextField serverField;
    private final JSpinner botsSpinner;
    private final JCheckBox openIsoBox;
    private final JLabel previewLabel;
    private final JLabel statusLabel;
    private final Consumer<String> onStatus;
    private final Runnable onClose;

    private Path swarmCenterDir;
    private Path repoRoot;
    private Path desktopDirOverride;
    private int controlPort = 18080;

    public DesktopShortcutPanel(AppStyle style, Consumer<String> onStatus, Runnable onClose) {
        this.style = style;
        this.onStatus = onStatus == null ? s -> {} : onStatus;
        this.onClose = onClose == null ? () -> {} : onClose;

        root = style.panel(new BorderLayout(8, 6), style.surface());
        root.setName("shortcut:panel");
        root.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 2, 0, style.accent()),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        root.setVisible(false);

        JPanel head = style.panel(new BorderLayout(), null);
        head.add(style.label("Create Desktop Shortcut (no auth tokens written)", style.text(), Font.BOLD, 12f),
                BorderLayout.WEST);
        JButton closeBtn = style.button("Close");
        closeBtn.setName("shortcut:cancel");
        closeBtn.addActionListener(e -> hide());
        head.add(closeBtn, BorderLayout.EAST);
        root.add(head, BorderLayout.NORTH);

        JPanel form = style.panel(new GridBagLayout(), null);
        GridBagConstraints gc = new GridBagConstraints();
        gc.insets = new Insets(2, 4, 2, 6);
        gc.anchor = GridBagConstraints.WEST;
        gc.fill = GridBagConstraints.HORIZONTAL;

        nameField = style.field(26, "Living City & Backrooms (16 Bots)", "Shortcut display name");
        nameField.setName("shortcut:name");
        commandField = style.field(32, "@city start bots=16 palette=survival", "Command dispatched on launch");
        commandField.setName("shortcut:command");
        serverField = style.field(18, "127.0.0.1:25565", "Target Minecraft server host:port");
        serverField.setName("shortcut:server");
        botsSpinner = new JSpinner(new SpinnerNumberModel(16, 1, 100, 1));
        botsSpinner.setName("shortcut:bots");
        openIsoBox = new JCheckBox("Open Isometric View (--layout city)", true);
        openIsoBox.setName("shortcut:iso");
        openIsoBox.setOpaque(false);
        openIsoBox.setForeground(style.text());
        openIsoBox.setFont(AppStyle.font(Font.PLAIN, 11f));

        addField(form, gc, 0, 0, "Shortcut Name:", nameField);
        addField(form, gc, 2, 0, "Server / Target:", serverField);
        addField(form, gc, 0, 1, "Command:", commandField);
        addField(form, gc, 2, 1, "Bot Count N:", botsSpinner);

        gc.gridx = 0;
        gc.gridy = 2;
        gc.gridwidth = 4;
        JPanel optRow = style.panel(new FlowLayout(FlowLayout.LEFT, 8, 0), null);
        optRow.add(openIsoBox);
        previewLabel = style.label("Output: -", style.muted(), Font.PLAIN, 11f);
        previewLabel.setName("shortcut:preview");
        optRow.add(previewLabel);
        form.add(optRow, gc);
        root.add(form, BorderLayout.CENTER);

        JPanel foot = style.panel(new BorderLayout(8, 0), null);
        statusLabel = style.label("Review target paths above, then confirm to create.", style.muted(), Font.PLAIN, 11f);
        statusLabel.setName("shortcut:status");
        foot.add(statusLabel, BorderLayout.CENTER);
        JButton confirm = style.button("Confirm & Create Desktop Icon");
        confirm.setName("shortcut:confirm");
        confirm.addActionListener(e -> confirmCreate());
        foot.add(confirm, BorderLayout.EAST);
        root.add(foot, BorderLayout.SOUTH);

        DocumentListener dl = new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refreshPreview(); }
            @Override public void removeUpdate(DocumentEvent e) { refreshPreview(); }
            @Override public void changedUpdate(DocumentEvent e) { refreshPreview(); }
        };
        nameField.getDocument().addDocumentListener(dl);
        commandField.getDocument().addDocumentListener(dl);
        serverField.getDocument().addDocumentListener(dl);
        botsSpinner.addChangeListener(e -> {
            int n = ((Number) botsSpinner.getValue()).intValue();
            String curName = nameField.getText();
            if (curName.startsWith("Living City & Backrooms (")) {
                nameField.setText("Living City & Backrooms (" + n + " Bots)");
            }
            String curCmd = commandField.getText();
            if (curCmd.contains("bots=")) {
                commandField.setText(curCmd.replaceAll("bots=\\d+", "bots=" + n));
            }
            refreshPreview();
        });

        populate("Living City & Backrooms (16 Bots)", "@city start bots=16 palette=survival", "127.0.0.1:25565", 16, true);
    }

    private void addField(JPanel form, GridBagConstraints gc, int col, int row, String label, JComponent comp) {
        gc.gridwidth = 1;
        gc.weightx = 0.0;
        gc.gridx = col;
        gc.gridy = row;
        form.add(style.label(label, style.muted(), Font.PLAIN, 11f), gc);
        gc.weightx = 1.0;
        gc.gridx = col + 1;
        form.add(comp, gc);
    }

    public JComponent component() { return root; }
    public boolean visible() { return root.isVisible(); }

    public void configurePaths(Path repoRoot, Path swarmCenterDir, Path desktopDirOverride, int controlPort) {
        this.repoRoot = repoRoot;
        this.swarmCenterDir = swarmCenterDir;
        this.desktopDirOverride = desktopDirOverride;
        if (controlPort > 0) this.controlPort = controlPort;
        refreshPreview();
    }

    public void populate(String name, String command, String server, int bots, boolean openIso) {
        int clamped = Math.max(1, Math.min(100, bots));
        botsSpinner.setValue(clamped);
        nameField.setText(name == null || name.isBlank() ? "Living City & Backrooms (" + clamped + " Bots)" : name);
        commandField.setText(command == null || command.isBlank() ? "@city start bots=" + clamped + " palette=survival" : command);
        serverField.setText(server == null || server.isBlank() || "no server".equalsIgnoreCase(server) ? "127.0.0.1:25565" : server);
        openIsoBox.setSelected(openIso);
        statusLabel.setText("Review target paths above, then confirm to create.");
        statusLabel.setForeground(style.muted());
        refreshPreview();
    }

    public void open() {
        refreshPreview();
        root.setVisible(true);
    }

    public void hide() {
        root.setVisible(false);
        onClose.run();
    }

    public DesktopShortcutBuilder.Request buildRequest() {
        return new DesktopShortcutBuilder.Request(
                nameField.getText(),
                commandField.getText(),
                serverField.getText(),
                ((Number) botsSpinner.getValue()).intValue(),
                openIsoBox.isSelected(),
                controlPort,
                repoRoot,
                swarmCenterDir,
                desktopDirOverride,
                null);
    }

    private void refreshPreview() {
        try {
            DesktopShortcutBuilder.Request req = buildRequest();
            Path sc = DesktopShortcutBuilder.previewShortcutPath(req);
            Path ln = DesktopShortcutBuilder.previewLauncherPath(req);
            previewLabel.setText("Shortcut: " + sc + "  |  Launcher: " + ln.getFileName());
            previewLabel.setForeground(style.muted());
        } catch (IllegalArgumentException e) {
            previewLabel.setText("Invalid input: " + e.getMessage());
            previewLabel.setForeground(style.warn());
        }
    }

    private void confirmCreate() {
        try {
            DesktopShortcutBuilder.Result res = DesktopShortcutBuilder.create(buildRequest());
            statusLabel.setText(res.summary());
            statusLabel.setForeground(style.ok());
            onStatus.accept(res.summary());
        } catch (Exception ex) {
            String msg = "Desktop shortcut error: " + ex.getMessage();
            statusLabel.setText(msg);
            statusLabel.setForeground(style.danger());
            onStatus.accept(msg);
        }
    }
}

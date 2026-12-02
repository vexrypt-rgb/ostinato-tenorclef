package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.feed.SwarmView;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Ostinato: command-center Fights tab. Read-only scoreboard for the live combat matrix (kits, group size, and
 * HBotAc flags from Grim, NoCheatPlus, Spartan, and LightAntiCheat). It does not send commands and it does not
 * count foe flags.
 */
final class FightWatchView implements LayoutView {

    private final JPanel root;
    private final JLabel fresh;
    private final JLabel mode;
    private final JLabel path;
    private final JLabel fights;
    private final JLabel goal;
    private final JLabel wins;
    private final JLabel losses;
    private final JLabel partials;
    private final JLabel stalls;
    private final JLabel kit;
    private final JLabel group;
    private final JLabel attempts;
    private final JLabel kicks;
    private final JLabel foeKicks;
    private final JLabel disabled;
    private final JProgressBar progress;
    private final JTextArea log;
    private final Map<String, JTextArea> flagAreas = new java.util.LinkedHashMap<>();
    private final Map<String, JLabel> flagTitles = new java.util.LinkedHashMap<>();
    private final AppStyle style;
    private FightSnapshot held;

    FightWatchView(AppStyle style) {
        this.style = style;
        root = style.panel(new BorderLayout(0, 8), style.bg());
        root.setName("fights:panel");
        root.setBorder(BorderFactory.createEmptyBorder(12, 14, 12, 14));

        JPanel titleRow = style.panel(new FlowLayout(FlowLayout.LEFT, 12, 0), null);
        titleRow.add(style.label("Fight training", style.text(), Font.BOLD, 18f));
        fresh = named(style.label("waiting", style.muted(), Font.BOLD, 13f), "fights:fresh");
        mode = named(style.label(" ", style.muted(), Font.PLAIN, 13f), "fights:mode");
        titleRow.add(fresh);
        titleRow.add(mode);

        JPanel stats = style.panel(new GridLayout(1, 6, 8, 0), null);
        fights = stat(stats, "fights:fights", "Fights");
        goal = stat(stats, "fights:goal", "Goal");
        wins = stat(stats, "fights:wins", "Wins");
        losses = stat(stats, "fights:losses", "Losses");
        partials = stat(stats, "fights:partials", "Partials");
        stalls = stat(stats, "fights:stalls", "Stalls");

        progress = new JProgressBar(0, 20000);
        progress.setName("fights:progress");
        progress.setStringPainted(true);
        progress.setForeground(style.accent());
        progress.setBackground(style.raised());
        progress.setFont(AppStyle.font(Font.PLAIN, 12f));
        progress.setString("0 / 20000");

        JPanel meta = style.panel(new FlowLayout(FlowLayout.LEFT, 16, 0), null);
        kit = meta("Kit", "fights:kit", meta);
        group = meta("Group", "fights:group", meta);
        attempts = meta("Attempts", "fights:attempts", meta);
        kicks = meta("HBotAc kicks", "fights:kicks", meta);
        foeKicks = meta("Foe drops", "fights:foe-kicks", meta);
        disabled = meta("Dropped kits", "fights:disabled", meta);

        path = named(style.label(" ", style.faint(), Font.PLAIN, 11f), "fights:dir");
        JLabel note = style.label(
                "HBotAc flags only. Foe flags are not counted. Spartan gravity-simulation also flags vanilla jumps. This tab does not send commands.",
                style.faint(), Font.PLAIN, 11f);
        note.setName("fights:note");

        JPanel north = style.panel(new BorderLayout(), null);
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        for (JComponent row : List.of(titleRow, stats, progress, meta, path, note)) {
            row.setAlignmentX(0f);
            int h = Math.max(1, row.getPreferredSize().height);
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, h));
            north.add(row);
            north.add(javax.swing.Box.createVerticalStrut(6));
        }
        root.add(north, BorderLayout.NORTH);

        JPanel flags = style.panel(new GridLayout(1, 4, 8, 0), null);
        flags.setPreferredSize(new Dimension(100, 150));
        for (String ac : FightSnapshot.ANTICHEATS) {
            flags.add(flagCard(ac));
        }
        JPanel body = style.panel(new BorderLayout(0, 8), null);
        body.add(flags, BorderLayout.NORTH);
        log = new JTextArea(8, 40);
        log.setName("fights:log");
        log.setEditable(false);
        log.setLineWrap(false);
        log.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        log.setBackground(style.bg());
        log.setForeground(style.text());
        log.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        JScrollPane scroll = new JScrollPane(log);
        scroll.setBorder(BorderFactory.createLineBorder(style.line(), 1));
        scroll.setName("fights:log-scroll");
        body.add(scroll, BorderLayout.CENTER);
        root.add(body, BorderLayout.CENTER);
    }

    private JPanel flagCard(String ac) {
        JPanel card = style.panel(new BorderLayout(0, 4), style.surface());
        card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(style.line(), 1),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)));
        String title = switch (ac) {
            case "grim" -> "Grim";
            case "ncp" -> "NoCheatPlus";
            case "spartan" -> "Spartan";
            default -> "LightAntiCheat";
        };
        JLabel heading = style.label(title, style.text(), Font.BOLD, 13f);
        heading.setName("fights:flag-title:" + ac);
        flagTitles.put(ac, heading);
        card.add(heading, BorderLayout.NORTH);
        JTextArea area = new JTextArea("clear");
        area.setName("fights:flag:" + ac);
        area.setEditable(false);
        area.setOpaque(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setFont(AppStyle.font(Font.PLAIN, 12f));
        area.setForeground(style.ok());
        flagAreas.put(ac, area);
        card.add(area, BorderLayout.CENTER);
        return card;
    }

    private JLabel stat(JPanel into, String name, String caption) {
        JPanel card = style.panel(new BorderLayout(0, 2), style.surface());
        card.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(style.line(), 1),
                BorderFactory.createEmptyBorder(8, 10, 8, 10)));
        JLabel value = named(style.label("–", style.text(), Font.BOLD, 26f), name);
        card.add(value, BorderLayout.CENTER);
        card.add(style.label(caption, style.muted(), Font.PLAIN, 11f), BorderLayout.SOUTH);
        into.add(card);
        return value;
    }

    private JLabel meta(String caption, String name, JPanel into) {
        JPanel bit = style.panel(new BorderLayout(0, 0), null);
        bit.add(style.label(caption, style.faint(), Font.PLAIN, 11f), BorderLayout.NORTH);
        JLabel value = named(style.label("–", style.text(), Font.BOLD, 13f), name);
        bit.add(value, BorderLayout.SOUTH);
        into.add(bit);
        return value;
    }

    private JLabel named(JLabel label, String name) {
        label.setName(name);
        return label;
    }

    @Override
    public CenterLayout layout() {
        return CenterLayout.FIGHTS;
    }

    @Override
    public JComponent component() {
        return root;
    }

    @Override
    public void update(SwarmView view) {
        FightSnapshot next = FightSnapshot.read(FightSnapshot.directory(), System.currentTimeMillis());
        if (next.parseFailed() && held != null) {
            fresh.setText("read error, last good snapshot");
            fresh.setForeground(style.warn());
            return;
        }
        if (!next.parseFailed() && next.freshness() != FightSnapshot.Freshness.MISSING) {
            held = next;
        }
        apply(next);
    }

    private void apply(FightSnapshot s) {
        path.setText(s.watchedDir() == null ? " " : s.watchedDir().toString());
        fresh.setText(freshText(s));
        fresh.setForeground(freshColor(s.freshness()));
        mode.setText(s.modeLine());
        mode.setForeground(s.modeLine().startsWith("Training on") ? style.ok() : style.muted());
        fights.setText(Integer.toString(s.fights()));
        goal.setText(Integer.toString(s.goal()));
        wins.setText(Integer.toString(s.wins()));
        losses.setText(Integer.toString(s.losses()));
        losses.setForeground(s.losses() > 0 ? style.danger() : style.text());
        partials.setText(Integer.toString(s.partials()));
        stalls.setText(Integer.toString(s.stalls()));
        int goal = Math.max(1, s.goal());
        progress.setMaximum(goal);
        progress.setValue(Math.min(goal, Math.max(0, s.fights())));
        progress.setString(s.fights() + " / " + s.goal());
        kit.setText(s.kit() == null || s.kit().isBlank() ? "–" : s.kit());
        group.setText(s.group() > 0 ? "1v" + s.group() : "–");
        attempts.setText(Integer.toString(s.attempts()));
        kicks.setText(s.hbotKicks() < 0 ? "–" : Integer.toString(s.hbotKicks()));
        kicks.setForeground(s.hbotKicks() > 0 ? style.danger() : style.text());
        foeKicks.setText(s.foeKicks() < 0 ? "–" : Integer.toString(s.foeKicks()));
        disabled.setText(s.disabled().isEmpty() ? "none" : String.join(", ", s.disabled()));
        for (String ac : FightSnapshot.ANTICHEATS) {
            Map<String, Integer> checks = s.flags(ac);
            JTextArea area = flagAreas.get(ac);
            JLabel title = flagTitles.get(ac);
            if (checks.isEmpty()) {
                area.setText("clear");
                area.setForeground(style.ok());
                if (title != null) {
                    title.setForeground(style.text());
                }
            } else {
                List<String> lines = new ArrayList<>();
                for (Map.Entry<String, Integer> e : checks.entrySet()) {
                    lines.add(e.getKey() + " " + e.getValue());
                }
                area.setText(String.join("\n", lines));
                area.setForeground(style.danger());
                if (title != null) {
                    title.setForeground(style.danger());
                }
            }
        }
        String joined = String.join("\n", s.recent());
        if (!joined.equals(log.getText())) {
            int len = log.getDocument().getLength();
            boolean follow = len == 0 || log.getCaretPosition() >= len - 1;
            log.setText(joined);
            if (follow) {
                log.setCaretPosition(log.getDocument().getLength());
            }
        }
    }

    private String freshText(FightSnapshot s) {
        if (s.freshness() == FightSnapshot.Freshness.MISSING) {
            return "waiting";
        }
        String age = age(s.ageMs());
        return switch (s.freshness()) {
            case LIVE -> "live · " + age;
            case QUIET -> "quiet · " + age;
            case STALE -> "stale · " + age;
            case MISSING -> "waiting";
        };
    }

    private Color freshColor(FightSnapshot.Freshness freshness) {
        return switch (freshness) {
            case LIVE -> style.ok();
            case QUIET -> style.warn();
            case STALE -> style.danger();
            case MISSING -> style.muted();
        };
    }

    private static String age(long ms) {
        if (ms < 0) {
            return "–";
        }
        long sec = ms / 1000;
        if (sec < 60) {
            return sec + "s ago";
        }
        long min = sec / 60;
        if (min < 60) {
            return min + "m ago";
        }
        return (min / 60) + "h ago";
    }
}

package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import baritone.swarm.center.app.fake.FakeCommandPort;
import baritone.swarm.center.feed.AcademyTelemetryFeed;
import baritone.swarm.center.feed.Json;
import baritone.swarm.center.feed.SwarmView;
import org.junit.Test;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Ostinato: the combat academy layout over a snapshot as HeadlessControlServer sends it. */
public class AcademyViewTest {

    /** The "academy" object of /center/snapshot, as CombatAcademy.statusJson writes it: a kit check, two fights, a train, an eval. */
    static final String ACADEMY = """
            {"running":true,"runId":"academy-1","dir":"headless-bot-logs/pvp/academy/academy-1","cellIndex":4,"cellsTotal":6,
             "cellsDone":4,"cellsFailed":0,"bots":12,"ready":11,"createdMs":1,"model":"cells/c003-train-gate/gate.bin",
             "current":{"cell":"c004-eval-2v2v2-sword.diamond_iron","index":4,"mode":"eval","format":"2v2v2","players":6,
                        "kit":"sword.diamond@iron","target":10,"state":"running","started":5,"finished":3,"timeouts":0,"pads":2,
                        "active":2,"modelEval":{"modelWins":2,"modelLosses":1,"draws":0,"rate":0.667,"fairShare":0.333,"lift":2.0}},
             "cells":[
              {"cell":"c000-kitcheck-1v1-3kits","index":0,"mode":"kitcheck","format":"1v1","players":2,"kit":"3 kits","target":3,
               "state":"done","matches":3,"decided":0,"timeouts":3,"kitChecked":6,"kitFailed":1,"adminErrors":0,
               "kits":{"sword.diamond@iron":{"played":2,"wins":0,"kitMissing":0,"adminErrors":0,"ok":true},
                       "mace@iron":{"played":2,"wins":0,"kitMissing":0,"adminErrors":0,"ok":true},
                       "trident@iron":{"played":2,"wins":0,"kitMissing":1,"adminErrors":0,"ok":false}}},
              {"cell":"c001-fight-1v1-sword.diamond_iron","index":1,"mode":"fight","format":"1v1","players":2,
               "kit":"sword.diamond@iron","target":10,"state":"done","matches":10,"decided":9,"timeouts":1,"meanFightMs":14200,
               "kits":{"sword.diamond@iron":{"played":20,"wins":9,"ok":true}}},
              {"cell":"c002-fight-2v2v2-sword.diamond_iron","index":2,"mode":"fight","format":"2v2v2","players":6,
               "kit":"sword.diamond@iron","target":10,"state":"done","matches":10,"decided":6,"timeouts":4,"meanFightMs":41000},
              {"cell":"c003-train-gate","index":3,"mode":"train","format":"1v1","players":2,"kit":"-","target":0,"state":"done",
               "model":"cells/c003-train-gate/gate.bin"},
              {"cell":"c004-eval-2v2v2-sword.diamond_iron","index":4,"mode":"eval","format":"2v2v2","players":6,
               "kit":"sword.diamond@iron","target":10,"state":"running"},
              {"cell":"c005-fight-1v1-mace_iron","index":5,"mode":"fight","format":"1v1","players":2,"kit":"mace@iron",
               "target":10,"state":"failed","error":"needs 2 ready bots, had 0"}]}""";

    static AcademyTelemetryFeed feed() {
        return AcademyTelemetryFeed.fromAcademyObject(Json.object(ACADEMY));
    }

    @Test
    public void theFeedReadsTheAcademyAndItsMatrix() {
        AcademyTelemetryFeed f = feed();
        assertTrue(f.present());
        assertTrue(f.running());
        assertEquals(6, f.cells().size());
        assertEquals(List.of("1v1", "2v2v2"), f.formats());
        assertEquals("kit checks and training are not matrix rows",
                List.of("sword.diamond@iron · fight", "sword.diamond@iron · eval", "mace@iron · fight"), f.kitRows());
        assertEquals("c004-eval-2v2v2-sword.diamond_iron", f.cellAt("sword.diamond@iron · eval", "2v2v2").id());
        assertEquals(null, f.cellAt("mace@iron · fight", "2v2v2"));
        assertEquals(2.0, f.current().lift(), 1e-9);
        assertFalse(f.cells().get(1).hasModel());
        assertEquals(0.9, f.cells().get(1).decidedRate(), 1e-9);
        assertEquals(2, f.cells().get(0).kitsPassed());
        assertEquals(AcademyTelemetryFeed.EMPTY, AcademyTelemetryFeed.fromAcademyObject(Map.of()));
    }

    @Test
    public void theViewShowsTheRunStartsStopsAndScales() throws Exception {
        Commands commands = new Commands(new FakeCommandPort("A1"), Runnable::run, Runnable::run, () -> 1000L);
        CenterShell shell = new CenterShell(new AppStyle(CenterTheme.DEFAULT_DARK), commands, CenterLayout.ACADEMY);
        assertEquals(CenterLayout.ACADEMY, shell.shown());
        AcademyView v = shell.academyView();
        assertEquals(CenterLayout.ACADEMY, v.layout());
        List<String> started = new ArrayList<>();
        List<Boolean> stopped = new ArrayList<>();
        List<Integer> scaled = new ArrayList<>();
        shell.setAcademyHandlers(started::add, stopped::add);
        shell.setOnScaleFleet(scaled::add);
        shell.update(SwarmView.EMPTY);
        shell.updateAcademy(feed(), SwarmView.EMPTY);

        assertEquals("Run academy-1 (running)", label(v, "academy:hud:run"));
        assertEquals("Fleet: 12 bots (11 ready)", label(v, "academy:hud:fleet"));
        assertTrue(label(v, "academy:hud:current"), label(v, "academy:hud:current").contains("eval 2v2v2 sword.diamond@iron (3/10, 2 on 2 pads)"));
        assertEquals("Kit check: 2 of 3 kits passed", label(v, "academy:hud:kitcheck"));
        assertTrue(label(v, "academy:hud:model").contains("gate.bin"));

        // presets fill the plan; Start sends the plan as it stands
        @SuppressWarnings("unchecked") JComboBox<String> preset = (JComboBox<String>) find(v.component(), "academy:preset");
        preset.setSelectedItem("Team counts: 2 to 4 teams of 2");
        JTextArea plan = (JTextArea) find(v.component(), "academy:plan");
        assertTrue(plan.getText(), plan.getText().contains("2v2v2v2"));
        ((AbstractButton) find(v.component(), "academy:start")).doClick();
        assertEquals(List.of(plan.getText()), started);
        Map<String, Object> sent = Json.object(started.get(0));
        assertEquals("fight", Json.str(Json.objs(sent, "stages").get(0), "mode", ""));
        ((AbstractButton) find(v.component(), "academy:stop")).doClick();
        ((AbstractButton) find(v.component(), "academy:abort")).doClick();
        assertEquals(List.of(false, true), stopped);
        ((AbstractButton) find(v.component(), "academy:bots:plus")).doClick();
        assertEquals(List.of(14), scaled);

        // every preset is a plan the fleet can read
        for (String p : AcademyView.PRESETS.values()) assertFalse(p, Json.objs(Json.object(p), "stages").isEmpty());

        // the measures colour the same cell differently; failures are failures under every measure
        AcademyTelemetryFeed.Cell fight = feed().cells().get(1), eval = feed().current(), failed = feed().cells().get(5);
        v.setMetric(AcademyView.Metric.PROGRESS);
        assertEquals("10/10", v.text(fight));
        java.awt.Color progressColour = v.colour(fight);
        v.setMetric(AcademyView.Metric.DECIDED);
        assertEquals("90%", v.text(fight));
        assertNotEquals(progressColour, v.colour(fight));
        v.setMetric(AcademyView.Metric.FIGHT);
        assertEquals("14.2s", v.text(fight));
        v.setMetric(AcademyView.Metric.LIFT);
        assertEquals("2.00x", v.text(eval));
        assertEquals("-", v.text(fight));
        assertEquals("failed", v.text(failed));

        // a click on a cell (by its place in the matrix) inspects it
        AcademyView.MatrixCanvas canvas = (AcademyView.MatrixCanvas) find(v.component(), "academy:matrix");
        AcademyTelemetryFeed.Cell hit = canvas.cellAt(AcademyView.MatrixCanvas.ROW_HEAD + AcademyView.MatrixCanvas.CELL_W + 5,
                AcademyView.MatrixCanvas.COL_HEAD + AcademyView.MatrixCanvas.CELL_H + 5);
        assertNotNull(hit);
        assertEquals("c004-eval-2v2v2-sword.diamond_iron", hit.id());
        v.inspect(hit.id());
        assertEquals("eval 2v2v2: sword.diamond@iron", v.inspectedTitle());

        // the server's answers go to the footer
        List<String> footer = new ArrayList<>();
        v.setOnFooterStatus(footer::add);
        v.reply("{\"error\":\"an arena is already running; stop it first\"}");
        v.reply("{\"runId\":\"academy-2\",\"running\":true}");
        assertEquals(List.of("Academy: error: an arena is already running; stop it first", "Academy: academy-2 running"), footer);

        // a picture of it, for the eye
        v.setMetric(AcademyView.Metric.PROGRESS);
        canvas.setSize(canvas.getPreferredSize());
        BufferedImage img = new BufferedImage(canvas.getWidth(), canvas.getHeight(), BufferedImage.TYPE_INT_RGB);
        canvas.paint(img.getGraphics());
        Path out = Path.of("build", "screens");
        Files.createDirectories(out);
        ImageIO.write(img, "png", out.resolve("academy-matrix.png").toFile());
        assertTrue(Files.size(out.resolve("academy-matrix.png")) > 1000);
    }

    @Test
    public void anEmptyAcademyRendersAndSaysSo() {
        Commands commands = new Commands(new FakeCommandPort("A1"), Runnable::run, Runnable::run, () -> 1000L);
        CenterShell shell = new CenterShell(new AppStyle(CenterTheme.LIGHT), commands, CenterLayout.ACADEMY);
        shell.updateAcademy(AcademyTelemetryFeed.EMPTY, SwarmView.EMPTY);
        AcademyView v = shell.academyView();
        assertEquals("No academy run yet", label(v, "academy:hud:run"));
        assertEquals("Kit check: not run", label(v, "academy:hud:kitcheck"));
        AcademyView.MatrixCanvas canvas = (AcademyView.MatrixCanvas) find(v.component(), "academy:matrix");
        canvas.setSize(400, 200);
        BufferedImage img = new BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB);
        canvas.paint(img.getGraphics());
    }

    static String label(AcademyView v, String name) {
        return ((JLabel) find(v.component(), name)).getText();
    }

    static Component find(Component c, String name) {
        if (name.equals(c.getName())) return c;
        if (c instanceof Container k) {
            for (Component ch : k.getComponents()) {
                Component f = find(ch, name);
                if (f != null) return f;
            }
        }
        return null;
    }
}

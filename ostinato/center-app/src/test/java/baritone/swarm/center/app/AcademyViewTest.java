package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.CenterTheme;
import baritone.swarm.center.app.fake.FakeCommandPort;
import baritone.swarm.center.feed.AcademyTelemetryFeed;
import baritone.swarm.center.feed.BenchmarkFeed;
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

    /** GET /benchmark as BenchmarkRunner writes it (the shape of a live run's reply, with a failing step added). */
    static final String BENCHMARK = """
            {"phase":"done","running":false,"bots":60,"from":40,"to":100,"stepBy":20,"warmupMs":30000,"sampleMs":60000,
             "limits":{"cpu":0.85,"serverP95Ms":40.0,"lateTicks":0.05,"heap":0.8},"ready":2,"fighting":0,
             "steps":[
              {"bots":40,"fights":20,"fightsSeen":19.8,"cpu":0.61,"serverAvgMs":22.7,"serverP95Ms":34.6,"lateTicks":0.004,
               "tickWorkMs":14.3,"heap":0.31,"heapFloorBytes":1300000000,"pass":true,"reasons":[]},
              {"bots":60,"fights":30,"fightsSeen":29.5,"cpu":0.91,"serverAvgMs":31.0,"serverP95Ms":44.2,"lateTicks":0.02,
               "tickWorkMs":21.0,"heap":0.42,"heapFloorBytes":1800000000,"pass":false,
               "reasons":["host CPU 91% over 85%","server tick P95 44.2 ms over 40.0 ms"]}],
             "recommendedBots":40,"recommendedFights":20,"suggestedXmxGb":2,
             "summary":"recommended: 40 bots, 20 fights at once; 60 bots failed: host CPU 91% over 85%",
             "machine":{"cores":8,"tickThreads":4,"fleetXmxGb":4.0,"kits":"ranked","runId":"bench-20261207-082321"},"botsBefore":12}""";

    @Test
    public void theBenchmarkPanelSendsItsSettingsShowsTheStepsAndApplies() {
        BenchmarkFeed f = BenchmarkFeed.fromObject(Json.object(BENCHMARK));
        assertTrue(f.present());
        assertFalse(f.running());
        assertEquals(2, f.steps().size());
        assertEquals(40, f.recommendedBots());
        assertEquals("PASS 40 bots, 20 fights: CPU 61%, server P95 34.6 ms, late ticks 0.4%, heap 31%", f.steps().get(0).line());
        assertTrue(f.steps().get(1).line(), f.steps().get(1).line().endsWith("(host CPU 91% over 85%; server tick P95 44.2 ms over 40.0 ms)"));
        assertEquals("Machine: 8 cores; fleet: 4 tick threads, 4.0 GB heap", f.machineLine());
        assertEquals(BenchmarkFeed.EMPTY, BenchmarkFeed.fromObject(Map.of("running", false)));

        Commands commands = new Commands(new FakeCommandPort("A1"), Runnable::run, Runnable::run, () -> 1000L);
        CenterShell shell = new CenterShell(new AppStyle(CenterTheme.DEFAULT_DARK), commands, CenterLayout.ACADEMY);
        AcademyView v = shell.academyView();
        List<String> started = new ArrayList<>();
        int[] stops = {0};
        List<Integer> scaled = new ArrayList<>();
        shell.setBenchmarkHandlers(started::add, () -> stops[0]++);
        shell.setOnScaleFleet(scaled::add);
        List<String> footer = new ArrayList<>();
        v.setOnFooterStatus(footer::add);

        // the fields go out as the benchmark's settings
        ((javax.swing.JSpinner) find(v.component(), "academy:bench:from")).setValue(20);
        ((javax.swing.JSpinner) find(v.component(), "academy:bench:to")).setValue(60);
        ((javax.swing.JSpinner) find(v.component(), "academy:bench:cpu")).setValue(70);
        ((AbstractButton) find(v.component(), "academy:bench:start")).doClick();
        Map<String, Object> sent = Json.object(started.get(0));
        assertEquals(20, Json.i32(sent, "from", 0));
        assertEquals(60, Json.i32(sent, "to", 0));
        assertEquals(10, Json.i32(sent, "stepBy", 0));
        assertEquals(30_000, Json.num(sent, "warmupMs", 0));
        assertEquals(0.70, Json.dbl(Json.obj(sent, "limits"), "cpu", 0), 1e-9);
        assertEquals(40.0, Json.dbl(Json.obj(sent, "limits"), "serverP95Ms", 0), 1e-9);
        ((AbstractButton) find(v.component(), "academy:bench:stop")).doClick();
        assertEquals(1, stops[0]);

        // before a result, Apply only says so
        ((AbstractButton) find(v.component(), "academy:bench:apply")).doClick();
        assertTrue(scaled.isEmpty());
        assertEquals("Benchmark: no recommendation yet", footer.get(footer.size() - 1));

        shell.updateBenchmark(f);
        assertTrue(label(v, "academy:bench:headline"), label(v, "academy:bench:headline").contains("recommended: 40 bots, 20 fights at once"));
        assertEquals("Use: 40 bots, 20 fights at once, fleet heap 2 GB or more", label(v, "academy:bench:advice"));
        assertEquals(2, ((Container) find(v.component(), "academy:bench:steps")).getComponentCount());

        // Apply scales the fleet and puts the bots and the cells at once in the plan
        ((AbstractButton) find(v.component(), "academy:bench:apply")).doClick();
        assertEquals(List.of(40), scaled);
        Map<String, Object> plan = Json.object(((JTextArea) find(v.component(), "academy:plan")).getText());
        assertEquals(40, Json.i32(plan, "bots", 0));
        assertEquals(20, Json.i32(plan, "concurrent", 0));
        assertFalse("the plan keeps its stages", Json.objs(plan, "stages").isEmpty());

        // the server's refusals go to the footer
        v.benchmarkReply("{\"error\":\"an academy is running; stop it first (the benchmark needs the whole fleet)\"}");
        assertEquals("Benchmark: error: an academy is running; stop it first (the benchmark needs the whole fleet)", footer.get(footer.size() - 1));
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

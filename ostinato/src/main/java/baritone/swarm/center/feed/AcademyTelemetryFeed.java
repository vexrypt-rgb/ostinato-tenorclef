package baritone.swarm.center.feed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ostinato: pure-JDK snapshot of the combat academy ({@code CombatAcademy}) as {@code HeadlessControlServer} reports it
 * ({@code centerSnapshotJson().academy} or {@code GET /academy}): the run, the fleet, and every cell of the plan with
 * its progress and results.
 */
public record AcademyTelemetryFeed(boolean present, boolean running, String runId, String dir, int cellIndex, int cellsTotal,
                                   int cellsDone, int cellsFailed, int bots, int ready, String model, Cell current,
                                   List<Cell> cells, List<Cell> active, int concurrent) {

    /**
     * One cell: its plan (mode, format, kit label, target matches) and what it has done. {@code kits}: kit name to
     * {played, wins, ok}; {@code lift}/{@code rate}/{@code fair}: the model evaluation, NaN when the cell has none.
     */
    public record Cell(String id, int index, String mode, String format, int players, String kit, int target, String state,
                       int matches, int decided, int timeouts, long meanFightMs, int started, int finished, int active, int pads,
                       int kitChecked, int kitFailed, int adminErrors, double rate, double fair, double lift, String error,
                       Map<String, KitResult> kits) {

        public boolean hasModel() {
            return !Double.isNaN(lift);
        }

        /** Matches done of the target, 0..1 (a running cell counts its finished matches). */
        public double progress() {
            if ("done".equals(state) || "failed".equals(state) || "skipped".equals(state)) return 1.0;
            if (target <= 0) return "training".equals(state) ? 0.5 : 0.0;
            return Math.max(0.0, Math.min(1.0, Math.max(matches, finished) / (double) target));
        }

        public double decidedRate() {
            return matches <= 0 ? Double.NaN : decided / (double) matches;
        }

        /** Every kit of a kit-check cell passed (no checks yet: true). */
        public int kitsPassed() {
            int n = 0;
            for (KitResult k : kits.values()) if (k.ok()) n++;
            return n;
        }
    }

    public record KitResult(int played, int wins, boolean ok) {
    }

    public static final AcademyTelemetryFeed EMPTY = new AcademyTelemetryFeed(false, false, "", "", 0, 0, 0, 0, 0, 0, "", null,
            List.of(), List.of(), 1);

    /** The formats of the plan's matrix cells (not kit checks or training), in plan order. */
    public List<String> formats() {
        List<String> out = new ArrayList<>();
        for (Cell c : cells) if (matrixCell(c) && !out.contains(c.format())) out.add(c.format());
        return out;
    }

    /** The kits (or matchups) of the plan's matrix cells, in plan order. */
    public List<String> kitRows() {
        List<String> out = new ArrayList<>();
        for (Cell c : cells) if (matrixCell(c) && !out.contains(rowOf(c))) out.add(rowOf(c));
        return out;
    }

    /** The latest cell of a row and format (a kit can be in several stages: dataset, then eval). */
    public Cell cellAt(String row, String format) {
        Cell found = null;
        for (Cell c : cells) if (matrixCell(c) && rowOf(c).equals(row) && c.format().equals(format)) found = c;
        return found;
    }

    public static boolean matrixCell(Cell c) {
        return !"kitcheck".equals(c.mode()) && !"train".equals(c.mode());
    }

    /** A matrix row: the kit, with the mode when the plan has the same kit in several modes. */
    public static String rowOf(Cell c) {
        return c.kit() + " · " + c.mode();
    }

    /** Parses the {@code "academy"} object of {@code /center/snapshot} (or the body of {@code GET /academy}). */
    public static AcademyTelemetryFeed fromAcademyObject(Map<String, Object> o) {
        if (o == null || o.isEmpty()) return EMPTY;
        List<Cell> cells = new ArrayList<>();
        for (Map<String, Object> c : Json.objs(o, "cells")) cells.add(cell(c));
        Map<String, Object> cur = Json.obj(o, "current");
        List<Cell> active = new ArrayList<>();
        for (Map<String, Object> c : Json.objs(o, "active")) active.add(cell(c));
        return new AcademyTelemetryFeed(true, Json.bool(o, "running", false), Json.str(o, "runId", ""), Json.str(o, "dir", ""),
                Json.i32(o, "cellIndex", 0), Json.i32(o, "cellsTotal", cells.size()), Json.i32(o, "cellsDone", 0),
                Json.i32(o, "cellsFailed", 0), Json.i32(o, "bots", 0), Json.i32(o, "ready", 0), Json.str(o, "model", ""),
                cur == null ? null : cell(cur), List.copyOf(cells), List.copyOf(active), Json.i32(o, "concurrent", 1));
    }

    static Cell cell(Map<String, Object> c) {
        Map<String, Object> e = Json.obj(c, "modelEval");
        Map<String, KitResult> kits = new LinkedHashMap<>();
        Map<String, Object> ks = Json.obj(c, "kits");
        if (ks != null) {
            for (Map.Entry<String, Object> k : ks.entrySet()) {
                if (k.getValue() instanceof Map<?, ?> raw) {
                    @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) raw;
                    kits.put(k.getKey(), new KitResult(Json.i32(m, "played", 0), Json.i32(m, "wins", 0), Json.bool(m, "ok", false)));
                }
            }
        }
        return new Cell(Json.str(c, "cell", ""), Json.i32(c, "index", 0), Json.str(c, "mode", ""), Json.str(c, "format", ""),
                Json.i32(c, "players", 0), Json.str(c, "kit", ""), Json.i32(c, "target", 0), Json.str(c, "state", "pending"),
                Json.i32(c, "matches", 0), Json.i32(c, "decided", 0), Json.i32(c, "timeouts", 0), Json.num(c, "meanFightMs", -1),
                Json.i32(c, "started", 0), Json.i32(c, "finished", 0), Json.i32(c, "active", 0), Json.i32(c, "pads", 0),
                Json.i32(c, "kitChecked", 0), Json.i32(c, "kitFailed", 0), Json.i32(c, "adminErrors", 0),
                e == null ? Double.NaN : Json.dbl(e, "rate", Double.NaN), e == null ? Double.NaN : Json.dbl(e, "fairShare", Double.NaN),
                e == null ? Double.NaN : Json.dbl(e, "lift", Double.NaN), Json.str(c, "error", null),
                java.util.Collections.unmodifiableMap(kits));
    }
}

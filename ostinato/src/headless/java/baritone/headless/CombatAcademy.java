/*
 * Ostinato: the combat academy, a training curriculum for the fleet. New file.
 */
package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;

/**
 * Ostinato: trains and tests the fleet's fighters over a plan of cells, one {@link HeadlessArena} at a time, the way
 * the Living City runs its build plan: each cell is a fight format (team count and team size), a kit (or a matchup of
 * kits, one per side) and a mode:
 * <ul>
 *   <li>{@code kitcheck}: every kit of the stage handed out once per side, then the fight ends at once; a kit passes when
 *   the server took every command and every fighter's client holds every item of it.</li>
 *   <li>{@code fight}: plain matches; the cell reports how they went (decided, timeouts, fight length, which kit won).</li>
 *   <li>{@code dataset}: as fight, and every fighter's fights are written as training data, tagged {@code run/cell}.</li>
 *   <li>{@code train}: the gate model is trained on this run's dataset cells (tools/train/train_gate.py {@code --tag run}).</li>
 *   <li>{@code eval}: one side of every match fights with a model (a file, or {@code @trained}: the last one trained in
 *   this run), the others with the heuristic alone; the cell reports the model side's wins against its fair share.</li>
 *   <li>{@code tune}: the fleet's shared learner (FleetSpsa) tunes in duels, into the cell's own directory.</li>
 * </ul>
 * Several cells can run at once ({@link Settings#concurrent}): each running cell has its own row of pads (one pad
 * spacing further along z per row) and its own bots, reserved by name, so a 1v1, a 2v3 and a 4v4v5 fight side by side
 * on one fleet. The free bots are shared out between the cells waiting for them, the largest formats first; the first
 * waiting cell that does not fit keeps its bots' worth back from the smaller ones, so it is not starved by them.
 * A train cell starts once every cell before it is over, and an eval of {@code @trained} once every train cell before
 * it is. With {@code concurrent} 1 the cells run one at a time on the whole fleet, as before.
 * <p>
 * The fleet is scaled up to the largest cell's players when it is short (live, as the City's scaler). Everything a run
 * writes goes under {@code dir/<runId>/}: the plan, one directory per cell with its match results, {@code matrix.jsonl}
 * (one summary line per cell) and {@code report.md} (the kit by format matrix, matchups, model evaluation, kit check).
 * <p>
 * A fleet service: one per fleet, all state under this object's lock, stepped from one thread (or from a test).
 */
public final class CombatAcademy {

    public enum Mode { KITCHECK, FIGHT, DATASET, TRAIN, EVAL, TUNE;

        static Mode parse(String s) {
            try {
                return valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("mode " + s + ": kitcheck, fight, dataset, train, eval or tune");
            }
        }

        String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** What the academy needs of the fleet: its seats, its size, and a live scale. */
    public interface Fleet {
        List<ArenaSeat> seats();

        int size();

        /** Asks for {@code bots} bots (asynchronous; the academy waits for them to be ready). */
        void scaleTo(int bots);

        static Fleet of(HeadlessFleetController fleet, String prefix) {
            return new Fleet() {
                @Override
                public List<ArenaSeat> seats() {
                    List<ArenaSeat> out = new ArrayList<>();
                    for (HeadlessFleetController.ManagedBot b : fleet.listBots()) out.add(ArenaSeat.of(fleet, b));
                    return out;
                }

                @Override
                public int size() {
                    return fleet.botCount();
                }

                @Override
                public void scaleTo(int bots) {
                    fleet.scaleToAsync(bots, 200, prefix);
                }
            };
        }
    }

    /** Trains a model on the fights tagged under {@code tag}; blocking; returns the model file. */
    public interface Trainer {
        Path train(String tag, Path out, List<String> args, Path log) throws Exception;
    }

    /** One cell of the plan. {@code kits}: one kit (every side the same) or one per side of a matchup. */
    public record Cell(int index, String id, Mode mode, HeadlessArena.Format format, List<KitCatalogue.Kit> kits, int matches,
                       int pads, long timeoutMs, long budgetMs, String model, List<String> trainArgs, boolean record,
                       boolean shared, boolean validate) {
        /**
         * {@code record}: a fight, tune or eval cell's fights are also written as training data (tagged as a dataset
         * cell's); {@code shared}: a tune cell tunes the run's one learner ({@code <run>/tune/}), which carries on from
         * cell to cell and from a restart; {@code validate}: a tune cell puts a copy of what the run's learner trusts so
         * far to fresh fights against the baselines, and moves nothing.
         */
        public Cell(int index, String id, Mode mode, HeadlessArena.Format format, List<KitCatalogue.Kit> kits, int matches,
                    int pads, long timeoutMs, long budgetMs, String model, List<String> trainArgs) {
            this(index, id, mode, format, kits, matches, pads, timeoutMs, budgetMs, model, trainArgs, false, false, false);
        }

        public String kitLabel() {
            if (kits.isEmpty()) return "-";
            if (mode == Mode.KITCHECK) return kits.size() + " kits";
            List<String> names = new ArrayList<>();
            for (KitCatalogue.Kit k : kits) names.add(k.name());
            return String.join(" vs ", names);
        }
    }

    /**
     * Settings shared by every cell. {@code concurrent}: how many cells may run at once (each on its own row of pads);
     * 1 runs them one at a time on the whole fleet.
     */
    public record Settings(Path runDir, String runId, int originX, int originY, int originZ, int padSpacing, int wallRadius,
                           double radius, long settleMs, int maxPads, int bots, boolean scale, String padReset,
                           Path datasetRoot, int concurrent) {
        public Settings {
            concurrent = Math.max(1, concurrent);
        }

        /** One cell at a time. */
        public Settings(Path runDir, String runId, int originX, int originY, int originZ, int padSpacing, int wallRadius,
                        double radius, long settleMs, int maxPads, int bots, boolean scale, String padReset, Path datasetRoot) {
            this(runDir, runId, originX, originY, originZ, padSpacing, wallRadius, radius, settleMs, maxPads, bots, scale,
                    padReset, datasetRoot, 1);
        }
    }

    private enum State { PENDING, WAITING, RUNNING, STOPPING, TRAINING, DONE, SKIPPED, FAILED }

    private final class Run {
        final Cell cell;
        State state = State.PENDING;
        HeadlessArena arena;
        baritone.process.FleetSpsa learner;
        CompletableFuture<Path> training;
        long startMs = -1, endMs = -1, shortSinceMs = -1, stopAtMs = -1;
        String error;
        JsonObject summary;
        boolean asked;
        /** The row of pads this cell's arena uses (0: the origin's), -1 before it has one. */
        int lane = -1;
        /** The bots this cell fights with, by name; null: the whole fleet (one cell at a time). */
        java.util.Set<String> reserved;
        /** A fill cell: short fights on bots nothing else needs, outside the plan (see {@link Fill}). */
        boolean filler;

        boolean terminal() {
            return state == State.DONE || state == State.SKIPPED || state == State.FAILED;
        }

        boolean active() {
            return state == State.WAITING || state == State.RUNNING || state == State.STOPPING || state == State.TRAINING;
        }

        /** This cell's seats: its reserved bots, or the whole fleet. */
        List<ArenaSeat> seats() {
            List<ArenaSeat> all = fleet.seats();
            if (reserved == null) return all;
            List<ArenaSeat> out = new ArrayList<>();
            for (ArenaSeat s : all) if (reserved.contains(s.name())) out.add(s);
            return out;
        }

        Run(Cell cell) {
            this.cell = cell;
        }

        Path dir() {
            return settings.runDir().resolve("cells").resolve(cell.id());
        }
    }

    /** How long a cell waits for enough ready bots before it is skipped. */
    static final long WAIT_FOR_BOTS_MS = 180_000;

    /**
     * Fill: while bots stand idle (every waiting cell seated, every running cell with all the pads its remaining matches
     * can use) and the plan is not over, the academy runs short batches of these fights on them: {@code kits} in turn,
     * {@code matchesPerPad} matches a pad, recorded as training data in {@code dataset} mode (the run's tag, so the next
     * train cell learns from them). Fill cells come after every plan cell, so no train, eval or validation waits for one;
     * they do not count against {@code concurrent}, take no bots a waiting cell needs, and end with the plan.
     */
    public record Fill(Mode mode, List<KitCatalogue.Kit> kits, long timeoutMs, int matchesPerPad) {
        public Fill {
            if (mode != Mode.DATASET && mode != Mode.FIGHT) throw new IllegalArgumentException("fill: mode dataset or fight");
            if (kits.isEmpty()) throw new IllegalArgumentException("fill: no kits");
            matchesPerPad = Math.max(1, matchesPerPad);
        }
    }

    /** The plan's {@code "fill": {"mode": "dataset", "kits": "sword,axe,uhc", "timeoutMs": 120000, "matchesPerPad": 2}}. */
    public static Fill fill(JsonObject f) {
        return new Fill(Mode.parse(str(f, "mode", "dataset")), KitCatalogue.expand(str(f, "kits", "sword,axe")),
                lng(f, "timeoutMs", 120_000), num(f, "matchesPerPad", 2));
    }

    private Fill fill;
    private int fillers;

    /** Sets (or with null clears) the fill. */
    private boolean kitContexts;

    /** Tune every fighter under its kit's own learner context ({@code "kitContexts": true} in the plan); off by default. */
    public synchronized void setKitContexts(boolean on) {
        kitContexts = on;
    }

    private List<java.util.Set<String>> sideTraits = List.of();

    /** Ostinato: tune explosive kits under the server difficulty ({@code "difficultyContexts": true}); see HeadlessArena. */
    private String difficultyTag;

    public void setDifficultyTag(String difficulty) {
        difficultyTag = difficulty;
    }

    private List<String> mobs = List.of();

    /** Mobs the pve cells fight in turn ({@code "mobs": ["zombie", "wolf"]}); empty: HeadlessArena.DEFAULT_MOBS. */
    public synchronized void setMobs(List<String> list) {
        mobs = list == null ? List.of() : List.copyOf(list);
    }

    /** An A/B: traits per side for every planned cell ({@code "sideTraits": [["x"], []]}); filler cells get none. */
    public synchronized void setSideTraits(List<java.util.Set<String>> traits) {
        sideTraits = traits == null ? List.of() : List.copyOf(traits);
    }

    public synchronized void setFill(Fill fill) {
        this.fill = fill;
    }

    private final Settings settings;
    private final List<Run> runs = new ArrayList<>();
    private final ArenaAdmin admin;
    private final Fleet fleet;
    private final Trainer trainer;
    private final Function<Path, Object> modelLoader;
    /** Where a train cell's trainer runs: off the step thread, so a long training does not hold the other cells up. */
    private final Executor trainExecutor;
    private boolean running = true, aborted, reported;
    private Path trainedModel;
    private final long createdMs;

    public CombatAcademy(Settings settings, List<Cell> cells, ArenaAdmin admin, Fleet fleet, Trainer trainer,
                         Function<Path, Object> modelLoader, long nowMs) {
        this(settings, cells, admin, fleet, trainer, modelLoader, nowMs, new CompletableFuture<Void>().defaultExecutor());
    }

    /**
     * As above, with the executor a train cell's trainer runs on (the other constructor: {@link CompletableFuture}'s
     * default async pool, so training never blocks {@link #step}). A test can pass {@code Runnable::run} to train
     * synchronously inside the step that starts the cell.
     */
    public CombatAcademy(Settings settings, List<Cell> cells, ArenaAdmin admin, Fleet fleet, Trainer trainer,
                         Function<Path, Object> modelLoader, long nowMs, Executor trainExecutor) {
        this.trainExecutor = java.util.Objects.requireNonNull(trainExecutor, "trainExecutor");
        this.settings = settings;
        this.admin = admin;
        this.fleet = fleet;
        this.trainer = trainer;
        this.modelLoader = modelLoader;
        this.createdMs = nowMs;
        for (Cell c : cells) runs.add(new Run(c));
        if (settings.bots() > 0 && settings.scale() && fleet.size() < settings.bots()) fleet.scaleTo(Math.min(100, settings.bots()));
    }

    // ------------------------------------------------------------------ plan

    /**
     * The cells of a plan: {@code "stages": [{...}, ...]} or one stage at the top level. A stage: {@code mode},
     * {@code formats} (or {@code format}), {@code kits} (a pattern or a list of them, see {@link KitCatalogue#expand}),
     * {@code matchups} ({@code [["sword","axe"], ...]}), {@code matches}, {@code pads}, {@code timeoutMs},
     * {@code budgetMs}, {@code model} (eval: a file or {@code @trained}), {@code args} (train: trainer arguments),
     * {@code dataset} (fight, tune, eval: record the fights too), {@code shared} and {@code validate} (tune: see {@link Cell}).
     */
    public static List<Cell> plan(JsonObject req) {
        List<JsonObject> stages = new ArrayList<>();
        if (req.has("stages")) for (JsonElement e : req.getAsJsonArray("stages")) stages.add(e.getAsJsonObject());
        else stages.add(req);
        List<Cell> cells = new ArrayList<>();
        for (JsonObject st : stages) {
            Mode mode = Mode.parse(str(st, "mode", "fight"));
            int matches = num(st, "matches", 20), pads = num(st, "pads", num(req, "pads", 0));
            long timeoutMs = lng(st, "timeoutMs", lng(req, "timeoutMs", 120_000));
            long budgetMs = lng(st, "budgetMs", lng(req, "budgetMs", 30 * 60_000L));
            String model = str(st, "model", null);
            List<String> args = new ArrayList<>();
            if (st.has("args")) for (JsonElement e : st.getAsJsonArray("args")) args.add(e.getAsString());
            boolean record = st.has("dataset") && st.get("dataset").getAsBoolean();
            boolean validate = st.has("validate") && st.get("validate").getAsBoolean();
            boolean shared = validate || st.has("shared") && st.get("shared").getAsBoolean();
            if ((validate || st.has("shared")) && mode != Mode.TUNE) throw new IllegalArgumentException("shared and validate are for tune cells");
            if (record && mode != Mode.FIGHT && mode != Mode.TUNE && mode != Mode.EVAL) {
                throw new IllegalArgumentException("dataset: true is for fight, tune and eval cells");
            }
            if (validate && record) throw new IllegalArgumentException("a validation's fights are the baselines' too: not training data");
            if (mode == Mode.TRAIN) {
                cells.add(new Cell(cells.size(), id(cells.size(), mode, null, "gate"), mode, HeadlessArena.Format.parse("1v1"),
                        List.of(), 0, 0, 0, budgetMs, null, args));
                continue;
            }
            List<String> formats = new ArrayList<>();
            if (st.has("formats")) for (JsonElement e : st.getAsJsonArray("formats")) formats.add(e.getAsString());
            else formats.add(str(st, "format", "1v1"));
            List<KitCatalogue.Kit> kits = new ArrayList<>();
            if (st.has("kits")) {
                JsonElement k = st.get("kits");
                if (k.isJsonArray()) {
                    StringBuilder all = new StringBuilder();
                    for (JsonElement e : k.getAsJsonArray()) all.append(all.length() > 0 ? "," : "").append(e.getAsString());
                    kits.addAll(KitCatalogue.expand(all.toString()));
                } else {
                    kits.addAll(KitCatalogue.expand(k.getAsString()));
                }
            }
            List<List<KitCatalogue.Kit>> matchups = new ArrayList<>();
            if (st.has("matchups")) {
                for (JsonElement e : st.getAsJsonArray("matchups")) {
                    List<KitCatalogue.Kit> m = new ArrayList<>();
                    for (JsonElement k : e.getAsJsonArray()) m.add(KitCatalogue.kit(k.getAsString()));
                    if (m.size() < 2) throw new IllegalArgumentException("a matchup needs two kits or more");
                    matchups.add(m);
                }
            }
            if (kits.isEmpty() && matchups.isEmpty()) kits.add(KitCatalogue.kit("sword"));
            if (mode == Mode.KITCHECK) {
                // one cell for all the stage's kits: each match is two kits, one per side, rotating through the list
                HeadlessArena.Format f = HeadlessArena.Format.parse(formats.get(0));
                List<KitCatalogue.Kit> all = new ArrayList<>(kits);
                matchups.forEach(all::addAll);
                cells.add(new Cell(cells.size(), id(cells.size(), mode, f, all.size() + "kits"), mode, f, all,
                        st.has("matches") ? matches : all.size(), pads, 1, budgetMs, null, List.of()));
                continue;
            }
            for (String fs : formats) {
                HeadlessArena.Format f = HeadlessArena.Format.parse(fs);
                if (mode == Mode.TUNE && !f.duel() && !f.mob()) {
                    throw new IllegalArgumentException("tune cells are duels (1v1) or pve, not " + f.name());
                }
                for (KitCatalogue.Kit k : kits) {
                    cells.add(new Cell(cells.size(), id(cells.size(), mode, f, (validate ? "validate-" : "") + k.name()), mode, f, List.of(k),
                            matches, pads, timeoutMs, budgetMs, model, List.of(), record, shared, validate));
                }
                for (List<KitCatalogue.Kit> m : matchups) {
                    List<String> names = new ArrayList<>();
                    for (KitCatalogue.Kit k : m) names.add(k.name());
                    cells.add(new Cell(cells.size(), id(cells.size(), mode, f, (validate ? "validate-" : "") + String.join("-vs-", names)), mode, f, m,
                            matches, pads, timeoutMs, budgetMs, model, List.of(), record, shared, validate));
                }
            }
        }
        if (cells.isEmpty()) throw new IllegalArgumentException("the plan has no cells");
        return cells;
    }

    static String id(int index, Mode mode, HeadlessArena.Format f, String what) {
        String raw = String.format(Locale.ROOT, "c%03d-%s-%s%s", index, mode.wire(), f == null ? "" : f.name() + "-", what);
        return raw.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    // ------------------------------------------------------------------ stepping

    public synchronized boolean finished() {
        for (Run r : runs) if (!r.terminal()) return false;
        return true;
    }

    /** Every cell over and the report written. */
    public synchronized boolean done() {
        return finished() && reported;
    }

    /** The first cell not over yet (the plan's position), or the number of cells. */
    private int firstOpen() {
        for (int i = 0; i < runs.size(); i++) if (!runs.get(i).terminal()) return i;
        return runs.size();
    }

    /** Stop: the running cells' matches end as usual (or at once with {@code abort}), no other cell starts. */
    public synchronized void stop(boolean abort, long nowMs) {
        running = false;
        aborted |= abort;
        for (Run r : runs) {
            if (r.arena != null && (r.state == State.RUNNING || r.state == State.STOPPING)) {
                r.arena.stop(abort, nowMs);
                if (r.state == State.RUNNING) {
                    r.state = State.STOPPING;
                    r.stopAtMs = nowMs;
                }
            }
            if (r.state == State.PENDING || r.state == State.WAITING) {
                r.state = State.SKIPPED;
                r.error = "stopped";
            }
        }
    }

    /** One academy step: step the running cells, start the cells that may start, seat the ones waiting for bots. */
    public synchronized void step(long nowMs) {
        if (finished()) {
            if (!reported) {
                reported = true;
                writeReport();
            }
            return;
        }
        for (Run r : runs) {
            switch (r.state) {
                case RUNNING -> {
                    r.arena.step(nowMs);
                    JsonObject st = r.arena.statusJson();
                    int finished = st.get("finished").getAsInt();
                    if (finished >= r.cell.matches() && r.arena.idle()) {
                        finish(r, nowMs);
                    } else if (nowMs - r.startMs >= r.cell.budgetMs()) {
                        r.arena.stop(false, nowMs);
                        r.state = State.STOPPING;
                        r.stopAtMs = nowMs;
                    }
                }
                case STOPPING -> {
                    r.arena.step(nowMs);
                    if (!r.arena.idle() && nowMs - r.stopAtMs > r.cell.timeoutMs() + 10_000) r.arena.stop(true, nowMs);
                    if (r.arena.idle()) finish(r, nowMs);
                }
                case TRAINING -> {
                    if (r.training.isDone()) {
                        try {
                            trainedModel = r.training.join();
                        } catch (RuntimeException e) {
                            r.error = "training failed: " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
                        }
                        finish(r, nowMs);
                    }
                }
                default -> {
                }
            }
        }
        int active = 0;
        for (Run r : runs) if (r.active() && !r.filler) active++;
        for (int i = 0; i < runs.size() && active < settings.concurrent(); i++) {
            Run r = runs.get(i);
            if (r.state != State.PENDING || !mayStart(i)) continue;
            begin(r, nowMs);
            if (r.active() && !r.filler) active++;
        }
        boolean planOpen = planOpen(), planWaits = false;
        for (Run r : runs) if (!r.filler && r.state == State.WAITING) planWaits = true;
        for (Run r : runs) {
            if (!r.filler || r.state != State.RUNNING || !planWaits) continue;
            // a plan cell is waiting for bots: fill cells start no more matches, and release() hands their bots back
            r.arena.stop(false, nowMs);
            r.state = State.STOPPING;
            r.stopAtMs = nowMs;
        }
        for (Run r : runs) {
            if (!r.filler || planOpen) continue;
            // the plan is over: fill cells finish the matches they are in and take no more
            if (r.state == State.RUNNING) {
                r.arena.stop(false, nowMs);
                r.state = State.STOPPING;
                r.stopAtMs = nowMs;
            } else if (r.state == State.PENDING || r.state == State.WAITING) {
                r.state = State.SKIPPED;
                r.error = "the plan is over";
                r.endMs = nowMs;
            }
        }
        seat(nowMs);
        release();
        grow();
        fillIdle(nowMs);
    }

    /** A plan cell (not a fill cell) not over yet. */
    private boolean planOpen() {
        for (Run r : runs) if (!r.filler && !r.terminal()) return true;
        return false;
    }

    /** The ready bots no active cell holds; null when one cell holds the whole fleet (one cell at a time). */
    private List<ArenaSeat> freeSeats() {
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (Run r : runs) {
            if (!r.active() || r.state == State.WAITING || r.state == State.TRAINING) continue;
            if (r.reserved == null) return null;
            taken.addAll(r.reserved);
        }
        List<ArenaSeat> free = new ArrayList<>();
        for (ArenaSeat s : fleet.seats()) if (s.ready() && !taken.contains(s.name())) free.add(s);
        return free;
    }

    /**
     * A cell that will start no more matches hands back the bots not in one, so they can be seated elsewhere (a cell's
     * last long fights otherwise hold its whole row of bots until the very last one ends).
     */
    private void release() {
        for (Run r : runs) {
            if (r.reserved == null || r.arena == null || !(r.state == State.RUNNING || r.state == State.STOPPING)) continue;
            if (!r.arena.startsNoMore()) continue;
            java.util.Set<String> busy = r.arena.busyNames();
            java.util.Set<String> gone = new java.util.HashSet<>();
            for (String n : r.reserved) if (!busy.contains(n)) gone.add(n);
            if (gone.isEmpty()) continue;
            for (ArenaSeat s : fleet.seats()) {
                if (!gone.contains(s.name())) continue;
                if (r.cell.mode() == Mode.DATASET || r.cell.record()) s.dataset(null);
                if (r.learner != null) s.tuning(null);
            }
            r.reserved.removeAll(gone);
        }
    }

    /**
     * Bots no cell holds go to running cells that still have matches to start: a pad more at a time, the cells with the
     * longest work left first (matches not started x their timeout). Pads are fixed when a cell is seated, so without
     * this a cell seated beside many others keeps its one or two pads while bots stand idle (live, train-1v1-7: a ranked
     * mace cell played its last 10-minute fights two at a time while 60 bots waited). A waiting cell is served first,
     * and a cell given its own {@code pads} keeps them.
     */
    private void grow() {
        if (settings.concurrent() <= 1) return;
        for (Run r : runs) if (r.state == State.WAITING) return;
        List<ArenaSeat> free = freeSeats();
        if (free == null || free.isEmpty()) return;
        List<Run> open = new ArrayList<>();
        for (Run r : runs) {
            if (r.state != State.RUNNING || r.filler || r.reserved == null || r.cell.pads() > 0 || r.arena.startsNoMore()) continue;
            open.add(r);
        }
        if (open.isEmpty()) return;
        open.sort(java.util.Comparator.comparingLong((Run r) -> -(long) (r.cell.matches() - r.arena.started()) * r.cell.timeoutMs()));
        int[] add = new int[open.size()];
        int avail = free.size();
        for (boolean grew = true; grew; ) {
            grew = false;
            for (int i = 0; i < open.size(); i++) {
                Run r = open.get(i);
                int need = r.cell.format().players(), pads = r.arena.pads() + add[i];
                int onPads = r.arena.statusJson().getAsJsonArray("active").size();
                int left = r.cell.matches() - r.arena.started(), idlePads = pads - onPads;
                if (pads < settings.maxPads() && left > idlePads && avail >= need) {
                    add[i]++;
                    avail -= need;
                    grew = true;
                }
            }
        }
        java.util.Iterator<ArenaSeat> it = free.iterator();
        for (int i = 0; i < open.size(); i++) {
            if (add[i] == 0) continue;
            Run r = open.get(i);
            List<ArenaSeat> mine = new ArrayList<>();
            while (it.hasNext() && mine.size() < add[i] * r.cell.format().players()) mine.add(it.next());
            for (ArenaSeat s : mine) {
                r.reserved.add(s.name());
                if (r.cell.mode() == Mode.DATASET || r.cell.record()) s.dataset(tag(r));
                if (r.learner != null) s.tuning(r.learner);
            }
            r.arena.addPads(add[i]);
        }
    }

    /** Short fill fights on bots nothing else wants (see {@link Fill}): one fill cell at a time is started per step. */
    private void fillIdle(long nowMs) {
        if (fill == null || !running || !planOpen() || settings.concurrent() <= 1) return;
        for (Run r : runs) if (r.state == State.WAITING || r.state == State.PENDING && r.filler) return;
        List<ArenaSeat> free = freeSeats();
        HeadlessArena.Format f = HeadlessArena.Format.parse("1v1");
        if (free == null || free.size() < f.players()) return;
        int pads = Math.min(settings.maxPads(), free.size() / f.players());
        KitCatalogue.Kit kit = fill.kits().get(fillers % fill.kits().size());
        String id = String.format(Locale.ROOT, "f%03d-%s-%s-%s", fillers, fill.mode().wire(), f.name(), kit.name()).replaceAll("[^A-Za-z0-9_.-]", "_");
        fillers++;
        Cell c = new Cell(runs.size(), id, fill.mode(), f, List.of(kit), pads * fill.matchesPerPad(), pads, fill.timeoutMs(),
                fill.timeoutMs() * (fill.matchesPerPad() + 2), null, List.of(), fill.mode() == Mode.FIGHT, false, false);
        Run r = new Run(c);
        r.filler = true;
        runs.add(r);
        begin(r, nowMs);
    }

    private String tag(Run r) {
        return settings.runId() + "/" + r.cell.id();
    }

    /**
     * A train cell waits for every cell before it; an eval of this run's trained model waits for every train cell before
     * it; a validation waits for every shared tune cell before it, so it copies the learner those cells left, not one
     * half way through a round.
     */
    private boolean mayStart(int i) {
        Cell c = runs.get(i).cell;
        for (int j = 0; j < i; j++) {
            Run e = runs.get(j);
            if (e.terminal()) continue;
            if (c.mode() == Mode.TRAIN) return false;
            if (c.mode() == Mode.EVAL && "@trained".equals(c.model()) && e.cell.mode() == Mode.TRAIN) return false;
            if (c.validate() && e.cell.mode() == Mode.TUNE && e.cell.shared() && !e.cell.validate()) return false;
        }
        return true;
    }

    private void begin(Run r, long nowMs) {
        if (!running) {
            r.state = State.SKIPPED;
            return;
        }
        r.startMs = nowMs;
        try {
            Files.createDirectories(r.dir());
        } catch (IOException e) {
            fail(r, nowMs, "cell directory: " + e.getMessage());
            return;
        }
        if (r.cell.mode() == Mode.TRAIN) {
            Path root = settings.datasetRoot();
            if (root == null) {
                fail(r, nowMs, "no dataset root: start the fleet with -Dostinato.pvp.logdir, or give \"datasetRoot\"");
                return;
            }
            if (trainer == null) {
                fail(r, nowMs, "no trainer");
                return;
            }
            Path out = r.dir().resolve("gate.bin"), log = r.dir().resolve("train.log");
            r.training = CompletableFuture.supplyAsync(() -> {
                try {
                    return trainer.train(settings.runId(), out, r.cell.trainArgs(), log);
                } catch (Exception e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            }, trainExecutor);
            r.state = State.TRAINING;
            return;
        }
        r.state = State.WAITING;
    }

    /**
     * Seats the waiting cells, the largest formats first (plan order among equals). A cell the whole fleet's ready bots
     * cannot hold asks for a bigger fleet and, short for {@link #WAIT_FOR_BOTS_MS}, is skipped. The others share the free
     * ready bots in two passes: first one pad (one match) each, so as many formats as fit fight side by side; the first
     * cell that does not fit holds its players back from the smaller ones, so it starts as soon as enough bots come free. Then the bots left over
     * go round the seated cells a pad at a time, up to {@code maxPads} and the cell's matches (a cell's own {@code pads}
     * is taken as asked).
     */
    private void seat(long nowMs) {
        List<Run> waiting = new ArrayList<>();
        for (Run r : runs) if (r.state == State.WAITING) waiting.add(r);
        if (waiting.isEmpty()) return;
        // largest formats first (plan order among equals), the smaller ones fill the bots left over: a 4v4v5 seated
        // after the small cells waits for them to end and is the run's critical path (live: mixed-c8 waited 56 s)
        waiting.sort(java.util.Comparator.comparingInt((Run r) -> -r.cell.format().players()));
        List<ArenaSeat> all = fleet.seats();
        java.util.Set<String> taken = new java.util.HashSet<>();
        boolean wholeFleetTaken = false;
        for (Run r : runs) {
            if (!r.active() || r.state == State.WAITING || r.state == State.TRAINING) continue;
            if (r.reserved == null) wholeFleetTaken = true;
            else taken.addAll(r.reserved);
        }
        int totalReady = 0;
        List<ArenaSeat> free = new ArrayList<>();
        for (ArenaSeat s : all) {
            if (!s.ready()) continue;
            totalReady++;
            if (!wholeFleetTaken && !taken.contains(s.name())) free.add(s);
        }
        int avail = free.size(), held = 0;
        List<Run> seated = new ArrayList<>();
        List<int[]> pads = new ArrayList<>(); // {pads, cap}
        for (Run r : waiting) {
            int need = r.cell.format().players();
            if (totalReady < need) {
                if (settings.scale() && !r.asked && fleet.size() < need) {
                    fleet.scaleTo(Math.min(100, Math.max(need, settings.bots())));
                    r.asked = true;
                }
                if (r.shortSinceMs < 0) r.shortSinceMs = nowMs;
                if (nowMs - r.shortSinceMs > WAIT_FOR_BOTS_MS) {
                    r.state = State.SKIPPED;
                    r.error = "needs " + need + " ready bots, had " + totalReady;
                    r.endMs = nowMs;
                    summarise(r);
                }
                continue;
            }
            r.shortSinceMs = -1;
            if (avail - held < need) {
                if (held == 0) held = need;
                continue;
            }
            int cap = r.cell.pads() > 0 ? r.cell.pads() : Math.max(1, Math.min(settings.maxPads(), r.cell.matches()));
            seated.add(r);
            pads.add(new int[]{1, cap});
            avail -= need;
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (int i = 0; i < seated.size(); i++) {
                int need = seated.get(i).cell.format().players();
                int[] p = pads.get(i);
                if (p[0] < p[1] && avail - held >= need) {
                    p[0]++;
                    avail -= need;
                    grew = true;
                }
            }
        }
        for (int i = 0; i < seated.size(); i++) {
            Run r = seated.get(i);
            int n = pads.get(i)[0], need = r.cell.format().players();
            if (settings.concurrent() > 1) {
                java.util.Set<String> mine = new java.util.LinkedHashSet<>();
                for (java.util.Iterator<ArenaSeat> it = free.iterator(); it.hasNext() && mine.size() < n * need; ) {
                    mine.add(it.next().name());
                    it.remove();
                }
                r.reserved = mine;
            } else {
                r.reserved = null; // one cell at a time: the whole fleet, as before
            }
            startArena(r, r.cell.pads() > 0 ? r.cell.pads() : n, nowMs);
        }
    }

    /** The lowest row of pads no running cell uses. */
    private int freeLane() {
        java.util.Set<Integer> used = new java.util.HashSet<>();
        for (Run r : runs) if (r.active() && r.lane >= 0) used.add(r.lane);
        int lane = 0;
        while (used.contains(lane)) lane++;
        return lane;
    }

    private void startArena(Run r, int pads, long nowMs) {
        String tag = tag(r);
        List<HeadlessArena.SideKit> sideKits = new ArrayList<>();
        for (KitCatalogue.Kit k : r.cell.kits()) sideKits.add(new HeadlessArena.SideKit(k.name(), k.commands(), k.itemIds()));
        int lane = freeLane();
        HeadlessArena.Config config = new HeadlessArena.Config(r.cell.format(), pads, settings.originX(), settings.originY(),
                settings.originZ() + lane * settings.padSpacing(), settings.padSpacing(), settings.radius(), settings.settleMs(),
                r.cell.timeoutMs(), HeadlessArena.Config.defaultKit(), r.dir().resolve("results.jsonl"), r.cell.matches(),
                settings.wallRadius(), sideKits);
        HeadlessArena arena;
        try {
            arena = new HeadlessArena(config, admin, r::seats);
        } catch (IllegalArgumentException e) {
            fail(r, nowMs, e.getMessage());
            return;
        }
        if (settings.padReset() != null) arena.setPadReset(settings.padReset());
        if (r.cell.mode() == Mode.EVAL && r.cell.model() != null) {
            Path model = r.cell.model().equals("@trained") ? trainedModel : Path.of(r.cell.model());
            if (model == null) {
                fail(r, nowMs, "no model trained yet in this run");
                return;
            }
            try {
                arena.setEvalModel(modelLoader.apply(model));
            } catch (RuntimeException e) {
                fail(r, nowMs, "model " + model + ": " + e.getMessage());
                return;
            }
        }
        if (r.cell.mode() == Mode.DATASET || r.cell.record()) {
            for (ArenaSeat s : r.seats()) s.dataset(tag);
        }
        if (r.cell.mode() == Mode.TUNE) {
            if (r.cell.validate()) {
                // a copy, so the run's learner keeps tuning in the cells beside this one (validation is learner-wide)
                r.learner = new baritone.process.FleetSpsa(r.dir().resolve("tune"), r.cell.index() * 7919L + 1, 16, 0.16,
                        line -> System.out.println("[CombatAcademy " + r.cell.id() + "] " + line));
                r.learner.load(sharedLearner().lines());
                r.learner.validate(true);
            } else if (r.cell.shared()) {
                r.learner = sharedLearner();
            } else {
                r.learner = new baritone.process.FleetSpsa(r.dir().resolve("tune"), r.cell.index() * 7919L + 1, 16, 0.16,
                        line -> System.out.println("[CombatAcademy " + r.cell.id() + "] " + line));
            }
            for (ArenaSeat s : r.seats()) s.tuning(r.learner);
            arena.setTuning(r.learner);
        }
        arena.setKitContexts(kitContexts);
        arena.setMobs(mobs);
        arena.setDifficultyTag(difficultyTag);
        arena.setSideTraits(r.filler ? List.of() : sideTraits);
        r.arena = arena;
        r.lane = lane;
        r.state = State.RUNNING;
        r.startMs = nowMs; // the cell's budget counts from its first match, not from the wait
        arena.step(nowMs);
    }

    private baritone.process.FleetSpsa shared;

    /**
     * The run's one learner, at {@code <run>/tune/}: made on first use, from what an earlier start of this run left there
     * if anything, so a long run that is stopped and started again tunes on from where it was.
     */
    private baritone.process.FleetSpsa sharedLearner() {
        if (shared == null) {
            Path dir = settings.runDir().resolve("tune");
            shared = new baritone.process.FleetSpsa(dir, 104_729L, 16, 0.16, line -> System.out.println("[CombatAcademy tune] " + line));
            Path file = dir.resolve("autotune.txt");
            if (Files.isRegularFile(file)) {
                try {
                    shared.load(Files.readAllLines(file, StandardCharsets.UTF_8));
                } catch (IOException e) {
                    System.out.println("[CombatAcademy tune] could not read " + file + ": " + e);
                }
            }
        }
        return shared;
    }

    private void fail(Run r, long nowMs, String why) {
        r.state = State.FAILED;
        r.error = why;
        r.endMs = nowMs;
        summarise(r);
    }

    private void finish(Run r, long nowMs) {
        r.endMs = nowMs;
        if (r.arena != null) {
            List<String> release = r.arena.releaseCommands();
            if (!release.isEmpty()) admin.run(release);
        }
        if (r.cell.mode() == Mode.DATASET || r.cell.record()) for (ArenaSeat s : r.seats()) s.dataset(null);
        if (r.learner != null) {
            for (ArenaSeat s : r.seats()) s.tuning(null);
            r.learner.save();
        }
        r.state = r.error == null ? State.DONE : State.FAILED;
        if (r.cell.mode() != Mode.TRAIN && aborted) r.error = r.error == null ? "aborted" : r.error;
        summarise(r);
    }

    // ------------------------------------------------------------------ results

    /** The cell's summary from its results file: one line of matrix.jsonl. */
    private void summarise(Run r) {
        JsonObject o = cellHead(r);
        List<JsonObject> lines = readResults(r.dir().resolve("results.jsonl"));
        int decided = 0, timeouts = 0, aborted = 0;
        List<Long> fightMs = new ArrayList<>();
        Map<String, int[]> perKit = new LinkedHashMap<>(); // kit -> {sides played, wins, kit check failed, admin errors}
        for (KitCatalogue.Kit k : r.cell.kits()) perKit.put(k.name(), new int[4]);
        int[] sideWins = new int[r.cell.format().teams()];
        for (JsonObject l : lines) {
            String how = l.get("result").getAsString();
            if (how.equals("decided")) decided++;
            else if (how.equals("timeout")) timeouts++;
            else aborted++;
            if (how.equals("decided")) fightMs.add(l.get("fightMs").getAsLong());
            int winner = l.get("winner").getAsInt();
            if (winner >= 0 && winner < sideWins.length) sideWins[winner]++;
            JsonArray sides = l.getAsJsonArray("sides");
            JsonArray kits = l.has("kits") ? l.getAsJsonArray("kits") : null;
            JsonObject missing = l.has("kitMissing") ? l.getAsJsonObject("kitMissing") : new JsonObject();
            JsonArray adminErrors = l.has("adminErrors") ? l.getAsJsonArray("adminErrors") : new JsonArray();
            for (int t = 0; kits != null && t < kits.size() && t < sides.size(); t++) {
                int[] k = perKit.computeIfAbsent(kits.get(t).getAsString(), x -> new int[4]);
                k[0]++;
                if (winner == t) k[1]++;
                for (JsonElement who : sides.get(t).getAsJsonArray()) {
                    String name = who.getAsString();
                    if (missing.has(name)) k[2]++;
                    for (JsonElement ae : adminErrors) if (ae.getAsString().contains(" " + name + " ")) k[3]++;
                }
            }
        }
        o.addProperty("matches", lines.size());
        o.addProperty("decided", decided);
        o.addProperty("timeouts", timeouts);
        o.addProperty("aborted", aborted);
        if (!fightMs.isEmpty()) {
            Collections.sort(fightMs);
            o.addProperty("meanFightMs", fightMs.stream().mapToLong(Long::longValue).sum() / fightMs.size());
            o.addProperty("medianFightMs", fightMs.get(fightMs.size() / 2));
        }
        JsonArray sw = new JsonArray();
        for (int w : sideWins) sw.add(w);
        o.add("sideWins", sw);
        JsonObject kits = new JsonObject();
        perKit.forEach((name, k) -> {
            JsonObject x = new JsonObject();
            x.addProperty("played", k[0]);
            x.addProperty("wins", k[1]);
            x.addProperty("kitMissing", k[2]);
            x.addProperty("adminErrors", k[3]);
            x.addProperty("ok", k[0] > 0 && k[2] == 0 && k[3] == 0);
            kits.add(name, x);
        });
        o.add("kits", kits);
        if (r.arena != null) {
            JsonObject st = r.arena.statusJson();
            o.addProperty("kitChecked", st.get("kitChecked").getAsInt());
            o.addProperty("kitFailed", st.get("kitFailed").getAsInt());
            o.addProperty("adminErrors", st.get("adminErrors").getAsInt());
            if (st.has("modelEval")) o.add("modelEval", st.getAsJsonObject("modelEval"));
            if (st.has("tuning")) o.add("tuning", st.getAsJsonArray("tuning"));
        }
        if (r.cell.mode() == Mode.TRAIN && trainedModel != null && r.error == null) o.addProperty("model", trainedModel.toString());
        r.summary = o;
        append(settings.runDir().resolve("matrix.jsonl"), o.toString());
    }

    private JsonObject cellHead(Run r) {
        JsonObject o = new JsonObject();
        o.addProperty("cell", r.cell.id());
        o.addProperty("index", r.cell.index());
        o.addProperty("mode", r.cell.mode().wire());
        o.addProperty("format", r.cell.format().name());
        o.addProperty("players", r.cell.format().players());
        o.addProperty("kit", r.cell.kitLabel());
        o.addProperty("target", r.cell.matches());
        if (r.cell.record()) o.addProperty("dataset", true);
        if (r.cell.shared()) o.addProperty("shared", true);
        if (r.cell.validate()) o.addProperty("validate", true);
        if (r.filler) o.addProperty("filler", true);
        o.addProperty("state", r.state.name().toLowerCase(Locale.ROOT));
        if (r.error != null) o.addProperty("error", r.error);
        if (r.startMs >= 0 && r.endMs >= 0) o.addProperty("durationMs", r.endMs - r.startMs);
        return o;
    }

    private static List<JsonObject> readResults(Path f) {
        List<JsonObject> out = new ArrayList<>();
        if (!Files.isRegularFile(f)) return out;
        try {
            for (String l : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                if (!l.isBlank()) out.add(JsonParser.parseString(l).getAsJsonObject());
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[CombatAcademy] " + f + ": " + e);
        }
        return out;
    }

    private static void append(Path f, String line) {
        try {
            Files.createDirectories(f.getParent());
            try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                w.write(line);
                w.write('\n');
            }
        } catch (IOException e) {
            System.err.println("[CombatAcademy] " + f + ": " + e);
        }
    }

    /** {@code report.md}: the cells, the kit by format matrix, matchups, model evaluation and the kit check. */
    public synchronized String report() {
        StringBuilder md = new StringBuilder("# Combat academy ").append(settings.runId()).append("\n\n");
        md.append("| Cell | Mode | Format | Kit | Matches | Decided | Timeouts | Mean fight s | State |\n|---|---|---|---|---|---|---|---|---|\n");
        for (Run r : runs) {
            JsonObject s = r.summary != null ? r.summary : cellHead(r);
            md.append("| ").append(r.cell.id()).append(" | ").append(r.cell.mode().wire()).append(" | ").append(r.cell.format().name())
                    .append(" | ").append(r.cell.kitLabel()).append(" | ").append(i(s, "matches")).append(" | ").append(i(s, "decided"))
                    .append(" | ").append(i(s, "timeouts")).append(" | ")
                    .append(s.has("meanFightMs") ? String.format(Locale.ROOT, "%.1f", s.get("meanFightMs").getAsLong() / 1000.0) : "-")
                    .append(" | ").append(s.get("state").getAsString()).append(s.has("error") ? " (" + s.get("error").getAsString() + ")" : "")
                    .append(" |\n");
        }
        // kit x format: mean fight seconds of the mirror cells (fight, dataset, eval)
        List<String> formats = new ArrayList<>(), kits = new ArrayList<>();
        Map<String, String> grid = new LinkedHashMap<>();
        for (Run r : runs) {
            if (r.summary == null || r.cell.kits().size() != 1 || r.cell.mode() == Mode.KITCHECK || r.cell.mode() == Mode.TRAIN) continue;
            String f = r.cell.format().name(), k = r.cell.kits().get(0).name();
            if (!formats.contains(f)) formats.add(f);
            if (!kits.contains(k)) kits.add(k);
            JsonObject s = r.summary;
            grid.put(k + "|" + f, s.has("meanFightMs")
                    ? String.format(Locale.ROOT, "%.1f s (%d/%d)", s.get("meanFightMs").getAsLong() / 1000.0, i(s, "decided"), i(s, "matches"))
                    : i(s, "decided") + "/" + i(s, "matches"));
        }
        if (!grid.isEmpty()) {
            md.append("\n## Kit by format\n\nMean decided fight length (decided / matches).\n\n| Kit |");
            formats.forEach(f -> md.append(' ').append(f).append(" |"));
            md.append("\n|---|");
            formats.forEach(f -> md.append("---|"));
            md.append('\n');
            for (String k : kits) {
                md.append("| ").append(k).append(" |");
                for (String f : formats) md.append(' ').append(grid.getOrDefault(k + "|" + f, "")).append(" |");
                md.append('\n');
            }
        }
        StringBuilder mu = new StringBuilder();
        for (Run r : runs) {
            if (r.summary == null || r.cell.kits().size() < 2 || r.cell.mode() == Mode.KITCHECK) continue;
            JsonObject ks = r.summary.getAsJsonObject("kits");
            mu.append("| ").append(r.cell.format().name()).append(" |");
            for (KitCatalogue.Kit k : r.cell.kits()) {
                JsonObject x = ks.has(k.name()) ? ks.getAsJsonObject(k.name()) : null;
                int played = x == null ? 0 : x.get("played").getAsInt(), wins = x == null ? 0 : x.get("wins").getAsInt();
                mu.append(' ').append(k.name()).append(": ").append(wins).append('/').append(played).append(';');
            }
            mu.append(" | ").append(i(r.summary, "decided")).append(" decided of ").append(i(r.summary, "matches")).append(" |\n");
        }
        if (mu.length() > 0) md.append("\n## Matchups\n\nWins per side played.\n\n| Format | Kits: wins/played | Matches |\n|---|---|---|\n").append(mu);
        StringBuilder ev = new StringBuilder();
        for (Run r : runs) {
            if (r.summary == null || !r.summary.has("modelEval")) continue;
            JsonObject e = r.summary.getAsJsonObject("modelEval");
            ev.append(String.format(Locale.ROOT, "| %s | %s | %d-%d-%d | %.3f [%.3f, %.3f] | %.3f | %.2f |\n", r.cell.format().name(),
                    r.cell.kitLabel(), i(e, "modelWins"), i(e, "modelLosses"), i(e, "draws"), e.get("rate").getAsDouble(),
                    e.get("ci95Low").getAsDouble(), e.get("ci95High").getAsDouble(), e.get("fairShare").getAsDouble(),
                    e.get("lift").getAsDouble()));
        }
        if (ev.length() > 0) md.append("\n## Model evaluation\n\n| Format | Kit | W-L-D | Rate [95%] | Fair share | Lift |\n|---|---|---|---|---|---|\n").append(ev);
        StringBuilder kc = new StringBuilder();
        int passed = 0, checked = 0;
        for (Run r : runs) {
            if (r.summary == null || r.cell.mode() != Mode.KITCHECK) continue;
            JsonObject ks = r.summary.getAsJsonObject("kits");
            for (Map.Entry<String, JsonElement> e : ks.entrySet()) {
                JsonObject x = e.getValue().getAsJsonObject();
                checked++;
                if (x.get("ok").getAsBoolean()) passed++;
                else kc.append("| ").append(e.getKey()).append(" | ").append(x.get("played").getAsInt()).append(" | ")
                        .append(x.get("kitMissing").getAsInt()).append(" | ").append(x.get("adminErrors").getAsInt()).append(" |\n");
            }
        }
        if (checked > 0) {
            md.append("\n## Kit check\n\n").append(passed).append(" of ").append(checked).append(" kits passed")
                    .append(" (every command accepted, every item in every fighter's inventory).\n");
            if (kc.length() > 0) md.append("\n| Failed kit | Sides | Fighters missing items | Admin errors |\n|---|---|---|---|\n").append(kc);
        }
        return md.toString();
    }

    private void writeReport() {
        try {
            Files.createDirectories(settings.runDir());
            Files.writeString(settings.runDir().resolve("report.md"), report(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("[CombatAcademy] report: " + e);
        }
    }

    private static int i(JsonObject o, String k) {
        return o.has(k) ? o.get(k).getAsInt() : 0;
    }

    // ------------------------------------------------------------------ status

    public synchronized JsonObject statusJson() {
        JsonObject o = new JsonObject();
        o.addProperty("running", running && !finished());
        o.addProperty("runId", settings.runId());
        o.addProperty("dir", settings.runDir().toString());
        int open = firstOpen();
        o.addProperty("cellIndex", open);
        int planCells = 0, fillDone = 0, fillMatches = 0;
        for (Run r : runs) if (!r.filler) planCells++;
        o.addProperty("cellsTotal", planCells);
        o.addProperty("concurrent", settings.concurrent());
        int done = 0, failed = 0;
        for (Run r : runs) {
            if (r.filler) {
                if (r.state == State.DONE) fillDone++;
                if (r.summary != null && r.summary.has("matches")) fillMatches += r.summary.get("matches").getAsInt();
                continue;
            }
            if (r.state == State.DONE) done++;
            if (r.state == State.FAILED || r.state == State.SKIPPED) failed++;
        }
        o.addProperty("cellsDone", done);
        o.addProperty("cellsFailed", failed);
        if (fill != null) {
            o.addProperty("fillCells", fillDone);
            o.addProperty("fillMatches", fillMatches);
        }
        o.addProperty("bots", fleet.size());
        int ready = 0;
        for (ArenaSeat s : fleet.seats()) if (s.ready()) ready++;
        o.addProperty("ready", ready);
        o.addProperty("createdMs", createdMs);
        if (trainedModel != null) o.addProperty("model", trainedModel.toString());
        if (open < runs.size()) o.add("current", live(runs.get(open)));
        JsonArray now = new JsonArray();
        for (Run r : runs) if (r.active()) now.add(live(r));
        o.add("active", now);
        JsonArray cells = new JsonArray();
        for (Run r : runs) cells.add(r.summary != null ? r.summary : live(r));
        o.add("cells", cells);
        return o;
    }

    /** A cell's head with its arena's live counts (when it has an arena). */
    private JsonObject live(Run r) {
        JsonObject c = cellHead(r);
        if (r.arena != null) {
            JsonObject st = r.arena.statusJson();
            c.addProperty("started", st.get("started").getAsInt());
            c.addProperty("finished", st.get("finished").getAsInt());
            c.addProperty("timeouts", st.get("timeouts").getAsInt());
            c.addProperty("pads", st.get("pads").getAsInt());
            c.addProperty("active", st.getAsJsonArray("active").size());
            c.addProperty("lane", r.lane);
            if (r.reserved != null) c.addProperty("bots", r.reserved.size());
            if (st.has("modelEval")) c.add("modelEval", st.getAsJsonObject("modelEval"));
        }
        return c;
    }

    /** The matches fighting now in every running cell's arena (tests: the referee reads them). Null with no arena. */
    synchronized JsonObject arenaStatusForTest() {
        JsonArray active = new JsonArray();
        boolean any = false;
        for (Run r : runs) {
            if (r.arena == null || !(r.state == State.RUNNING || r.state == State.STOPPING)) continue;
            any = true;
            active.addAll(r.arena.statusJson().getAsJsonArray("active"));
        }
        if (!any) return null;
        JsonObject o = new JsonObject();
        o.add("active", active);
        return o;
    }

    // ------------------------------------------------------------------ helpers

    static String str(JsonObject o, String k, String d) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : d;
    }

    static int num(JsonObject o, String k, int d) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : d;
    }

    static long lng(JsonObject o, String k, long d) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsLong() : d;
    }

    static String newRunId() {
        return "academy-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
    }
}

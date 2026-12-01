/*
 * Ostinato: the fleet arena. New file.
 */
package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Ostinato: puts the fleet's bots into matches, one per pad, and records who won. A fleet service: one per fleet, all
 * state under this object's lock, stepped from one scheduler thread (or from a test).
 * <p>
 * A match: the admin (RCON) clears, heals, kits and places every fighter on its pad, facing the pad's centre; for team
 * formats it makes a scoreboard team per side (friendly fire off), which the bots read from the team packets and never
 * target. After {@link Config#settleMs} (the teleports answered) each fighter gets {@code pvp <foe>} (1v1) or {@code pvp}
 * (every other player in range). A fighter is out when its death count rises; the match ends when at most one side is
 * left or at the timeout, every fighter gets {@code pvp stop}, the teams are removed, one JSON line goes to the results
 * file, and the fighters go back to the queue. Pads are far enough apart that no bot's chase range reaches the next pad.
 */
public final class HeadlessArena {

    /** {@code teams} sides of {@code size} fighters; FFA is {@code n} sides of one. */
    public record Format(String name, int teams, int size) {
        public int players() {
            return teams * size;
        }

        public static Format parse(String s) {
            String f = s.trim().toLowerCase(Locale.ROOT);
            if (f.startsWith("ffa")) {
                int n = f.length() > 3 ? Integer.parseInt(f.substring(3).replaceAll("[^0-9]", "")) : 4;
                if (n < 2) throw new IllegalArgumentException("ffa needs at least 2");
                return new Format("ffa" + n, n, 1);
            }
            String[] p = f.split("v");
            if (p.length != 2 || !p[0].equals(p[1])) throw new IllegalArgumentException("format: 1v1, 2v2, 3v3, 4v4 or ffaN");
            int size = Integer.parseInt(p[0]);
            if (size < 1 || size > 8) throw new IllegalArgumentException("team size 1..8");
            return new Format(size + "v" + size, 2, size);
        }
    }

    /**
     * {@code kit}: admin commands run for each fighter at setup, "{p}" replaced by its name. {@code maxMatches}: stop
     * starting matches after this many (0: no limit).
     */
    public record Config(Format format, int pads, int originX, int originY, int originZ, int padSpacing, double radius,
                         long settleMs, long timeoutMs, List<String> kit, Path results, int maxMatches, int wallRadius) {
        /** Without walls (tests and callers that place their own arena). */
        public Config(Format format, int pads, int originX, int originY, int originZ, int padSpacing, double radius,
                      long settleMs, long timeoutMs, List<String> kit, Path results, int maxMatches) {
            this(format, pads, originX, originY, originZ, padSpacing, radius, settleMs, timeoutMs, kit, results, maxMatches, 0);
        }

        public static List<String> defaultKit() {
            return List.of("clear {p}", "effect clear {p}", "effect give {p} instant_health 1 10", "effect give {p} saturation 1 10",
                    "item replace entity {p} hotbar.0 with diamond_sword",
                    "item replace entity {p} armor.head with iron_helmet", "item replace entity {p} armor.chest with iron_chestplate",
                    "item replace entity {p} armor.legs with iron_leggings", "item replace entity {p} armor.feet with iron_boots");
        }
    }

    private enum Phase { SETUP, FIGHT }

    private final class Match {
        final int id, pad;
        final List<List<ArenaSeat>> sides;
        final Map<ArenaSeat, Integer> deathsAtStart = new HashMap<>();
        final List<String> order = new ArrayList<>(); // eliminations, in order
        final long startMs;
        Phase phase = Phase.SETUP;
        long fightMs;

        Match(int id, int pad, List<List<ArenaSeat>> sides, long now) {
            this.id = id;
            this.pad = pad;
            this.sides = sides;
            this.startMs = now;
            for (List<ArenaSeat> side : sides) {
                for (ArenaSeat s : side) deathsAtStart.put(s, s.deaths());
            }
        }

        boolean out(ArenaSeat s) {
            return s.deaths() > deathsAtStart.get(s);
        }

        String team(int k) {
            return "a" + id + "t" + k;
        }
    }

    private final Config config;
    private final ArenaAdmin admin;
    private final Supplier<List<ArenaSeat>> seats;
    private final Deque<ArenaSeat> queue = new ArrayDeque<>();
    private final Map<String, ArenaSeat> busy = new HashMap<>();
    private final Match[] onPad;
    /** Ostinato: pads whose walls are up (or that need none). */
    private final boolean[] walled;
    private final boolean[] forceloaded;
    private final Map<String, int[]> record = new LinkedHashMap<>(); // name -> {wins, losses, draws}
    private final Map<String, String> lastOpponent = new HashMap<>(); // duels: whom each seat fought last
    private final Deque<JsonObject> recent = new ArrayDeque<>();
    private int started, finished, timeouts;
    private long firstStartMs = -1, lastEndMs = -1;
    private boolean running = true;
    /** Ostinato: the fleet's shared learner, when the arena tunes (duels are then head-to-head pairs); null otherwise. */
    private volatile baritone.process.FleetSpsa tuning;
    private long lastExpire;

    public void setTuning(baritone.process.FleetSpsa tuning) {
        this.tuning = tuning;
    }

    /**
     * Ostinato: model evaluation. In each duel one fighter (at random) fights with this model and the other with the
     * heuristic alone; the model side's wins and losses are kept with a 95% interval and a GSPRT on the head-to-head
     * difference (delta 0.16, as the fleet tuner's head-to-head test).
     */
    private volatile Object evalModel;
    private int modelWins, modelLosses, modelDraws;
    private final Map<Integer, String> modelSide = new HashMap<>();

    public void setEvalModel(Object model) {
        this.evalModel = model;
    }

    public HeadlessArena(Config config, ArenaAdmin admin, Supplier<List<ArenaSeat>> seats) {
        if (config.padSpacing() < 96) {
            // PvpProcess chases players within its chase range and the fight mirror tracks far beyond it; 96 keeps every
            // pad out of the neighbour's reach (see HEADLESS_PVP_PLAN section 9, Phase 2)
            throw new IllegalArgumentException("pad spacing under 96 blocks lets fights cross pads");
        }
        this.config = config;
        this.admin = admin;
        this.seats = seats;
        this.onPad = new Match[Math.max(1, config.pads())];
        this.walled = new boolean[onPad.length];
        this.forceloaded = new boolean[onPad.length];
        if (config.wallRadius() <= 0) java.util.Arrays.fill(walled, true);
        else if (config.wallRadius() * 2 + 2 > config.padSpacing()) throw new IllegalArgumentException("walls wider than the pad spacing");
    }

    public Config config() {
        return config;
    }

    /** One arena step: end the matches that are over, fight the ones that settled, fill free pads. */
    public synchronized void step(long nowMs) {
        for (int pad = 0; pad < onPad.length; pad++) {
            Match m = onPad[pad];
            if (m == null) continue;
            if (m.phase == Phase.SETUP && nowMs - m.startMs >= config.settleMs()) {
                fight(m, nowMs);
            } else if (m.phase == Phase.FIGHT) {
                checkEnd(m, nowMs);
            }
        }
        if (!running) return;
        refreshQueue();
        for (int pad = 0; pad < onPad.length; pad++) {
            if (onPad[pad] != null) continue;
            if (config.maxMatches() > 0 && started >= config.maxMatches()) break;
            if (!walled[pad] && !buildWalls(pad)) continue;
            List<ArenaSeat> picked = take(config.format().players());
            if (picked == null) break;
            List<List<ArenaSeat>> sides = new ArrayList<>();
            for (int t = 0; t < config.format().teams(); t++) {
                sides.add(new ArrayList<>(picked.subList(t * config.format().size(), (t + 1) * config.format().size())));
            }
            if (config.format().players() == 2 && config.format().size() == 1) {
                lastOpponent.put(picked.get(0).name(), picked.get(1).name());
                lastOpponent.put(picked.get(1).name(), picked.get(0).name());
            }
            Match m = new Match(++started, pad, sides, nowMs);
            if (firstStartMs < 0) firstStartMs = nowMs;
            onPad[pad] = m;
            setup(m);
        }
    }

    /** Stop starting matches; the running ones end as usual (or at once with {@code abort}). */
    public synchronized void stop(boolean abort, long nowMs) {
        running = false;
        if (abort) {
            for (Match m : onPad) {
                if (m != null) end(m, nowMs, "aborted");
            }
        }
    }

    /**
     * Ostinato: the server state the arena leaves that costs it every tick: the pads' force-loaded chunks (450 of them for
     * 50 pads kept an idle server busy). Run when the arena has stopped and emptied; the walls stay for the next arena.
     */
    public synchronized List<String> releaseCommands() {
        List<String> out = new ArrayList<>();
        for (int pad = 0; pad < forceloaded.length; pad++) {
            if (!forceloaded[pad]) continue;
            double[] c = padCentre(pad);
            int cx = (int) Math.floor(c[0]), cz = (int) Math.floor(c[2]), r = config.wallRadius();
            out.add(String.format(Locale.ROOT, "forceload remove %d %d %d %d", cx - r, cz - r, cx + r, cz + r));
            forceloaded[pad] = false;
            walled[pad] = false; // re-checked (and the chunks loaded again) if this arena starts more matches
        }
        return out;
    }

    public synchronized boolean idle() {
        for (Match m : onPad) if (m != null) return false;
        return true;
    }

    // ------------------------------------------------------------------ match lifecycle

    private void refreshQueue() {
        for (ArenaSeat s : seats.get()) {
            if (busy.containsKey(s.name()) || queue.stream().anyMatch(q -> q.name().equals(s.name()))) continue;
            queue.addLast(s);
        }
    }

    /** {@code n} ready seats from the head of the queue (not ready ones go to its tail), or null when too few are ready. */
    private List<ArenaSeat> take(int n) {
        List<ArenaSeat> ready = new ArrayList<>();
        int scan = queue.size();
        List<ArenaSeat> skipped = new ArrayList<>();
        while (scan-- > 0 && ready.size() < n) {
            ArenaSeat s = queue.pollFirst();
            if (s.ready()) ready.add(s);
            else skipped.add(s);
        }
        if (ready.size() < n) {
            // put everything back in its order
            for (int i = ready.size() - 1; i >= 0; i--) queue.addFirst(ready.get(i));
            skipped.forEach(queue::addLast);
            return null;
        }
        skipped.forEach(queue::addLast);
        if (n == 2 && config.format().size() == 1) {
            avoidRematch(ready);
        }
        for (ArenaSeat s : ready) busy.put(s.name(), s);
        return ready;
    }

    /**
     * A duel with the same two as last time swaps the second for the first ready seat in the queue that is not the first
     * one's last opponent (the swapped one goes back to the queue's head), so pairings rotate through the fleet.
     */
    private void avoidRematch(List<ArenaSeat> pair) {
        ArenaSeat a = pair.get(0), b = pair.get(1);
        if (!b.name().equals(lastOpponent.get(a.name()))) return;
        for (ArenaSeat c : queue) {
            if (c.ready() && !c.name().equals(lastOpponent.get(a.name()))) {
                queue.remove(c);
                queue.addFirst(b);
                pair.set(1, c);
                return;
            }
        }
    }

    /**
     * Ostinato: a ring of barrier blocks {@link Config#wallRadius} out from the pad centre, 4 high: a fight stays on its
     * pad. Without it a fighter that fled at low health (the process's own choice) ran 600 blocks across the other pads
     * with its chaser at the same speed, until the 120 s timeout (tp50: 6 of 959 matches). The pad's chunks are
     * force-loaded first (fill needs them loaded) and stay so while the arena runs; a fill the server refuses is retried
     * on the next step and the pad waits.
     */
    private boolean buildWalls(int pad) {
        double[] c = padCentre(pad);
        int cx = (int) Math.floor(c[0]), cz = (int) Math.floor(c[2]), r = config.wallRadius(), y = config.originY(), top = y + 3;
        if (!forceloaded[pad]) {
            admin.run(List.of(String.format(Locale.ROOT, "forceload add %d %d %d %d", cx - r, cz - r, cx + r, cz + r)));
            forceloaded[pad] = true;
            return false; // the chunks load over the next ticks
        }
        List<String> fills = List.of(
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx - r, y, cz - r, cx + r, top, cz - r),
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx - r, y, cz + r, cx + r, top, cz + r),
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx - r, y, cz - r, cx - r, top, cz + r),
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx + r, y, cz - r, cx + r, top, cz + r));
        for (String reply : admin.run(fills)) {
            String low = reply == null ? "" : reply.toLowerCase(Locale.ROOT);
            if (!(low.contains("filled") || low.contains("no blocks were filled") || low.equals("ok"))) {
                return false;
            }
        }
        walled[pad] = true;
        return true;
    }

    private double[] padCentre(int pad) {
        return new double[]{config.originX() + pad * config.padSpacing() + 0.5, config.originY(), config.originZ() + 0.5};
    }

    private void setup(Match m) {
        List<String> cmds = new ArrayList<>();
        double[] c = padCentre(m.pad);
        int teams = m.sides.size();
        for (int t = 0; t < teams; t++) {
            if (config.format().size() > 1) {
                cmds.add("team add " + m.team(t));
                cmds.add("team modify " + m.team(t) + " friendlyFire false");
            }
            double angle = 2 * Math.PI * t / teams;
            List<ArenaSeat> side = m.sides.get(t);
            for (int i = 0; i < side.size(); i++) {
                ArenaSeat s = side.get(i);
                for (String k : config.kit()) cmds.add(k.replace("{p}", s.name()));
                // the side's fighters stand abreast, 1.5 blocks apart, all facing the pad centre
                double lateral = (i - (side.size() - 1) / 2.0) * 1.5;
                double x = c[0] + Math.sin(angle) * config.radius() + Math.cos(angle) * lateral;
                double z = c[2] - Math.cos(angle) * config.radius() + Math.sin(angle) * lateral;
                float yaw = (float) Math.toDegrees(Math.atan2(-(c[0] - x), c[2] - z));
                cmds.add(String.format(Locale.ROOT, "tp %s %.3f %d %.3f %.2f 0", s.name(), x, config.originY(), z, yaw));
                if (config.format().size() > 1) cmds.add("team join " + m.team(t) + " " + s.name());
            }
        }
        admin.run(cmds);
    }

    private void fight(Match m, long nowMs) {
        m.phase = Phase.FIGHT;
        m.fightMs = nowMs;
        Object model = evalModel;
        if (model != null && m.sides.size() == 2 && config.format().size() == 1) {
            int withModel = java.util.concurrent.ThreadLocalRandom.current().nextBoolean() ? 0 : 1;
            m.sides.get(withModel).get(0).model(model);
            m.sides.get(1 - withModel).get(0).model(null);
            modelSide.put(m.id, m.sides.get(withModel).get(0).name());
        }
        baritone.process.FleetSpsa learner = tuning;
        if (learner != null && m.sides.size() == 2 && config.format().size() == 1) {
            // a duel of two bots of one kit: one fight is a whole head-to-head pair (plus arm against minus arm)
            learner.pairUp(m.sides.get(0).get(0).name(), m.sides.get(1).get(0).name());
        }
        // the setup's deaths (a fighter killed between matches) do not count against it
        for (List<ArenaSeat> side : m.sides) for (ArenaSeat s : side) m.deathsAtStart.put(s, s.deaths());
        boolean duel = m.sides.size() == 2 && config.format().size() == 1;
        for (int t = 0; t < m.sides.size(); t++) {
            for (ArenaSeat s : m.sides.get(t)) {
                s.command(duel ? "pvp " + m.sides.get(1 - t).get(0).name() : "pvp");
            }
        }
    }

    private void checkEnd(Match m, long nowMs) {
        int alive = 0;
        for (List<ArenaSeat> side : m.sides) {
            boolean any = false;
            for (ArenaSeat s : side) {
                if (m.out(s)) {
                    if (!m.order.contains(s.name())) {
                        m.order.add(s.name());
                        s.command("pvp stop"); // respawned at the world spawn: out of this match
                    }
                } else {
                    any = true;
                }
            }
            if (any) alive++;
        }
        if (alive <= 1) end(m, nowMs, "decided");
        else if (nowMs - m.fightMs >= config.timeoutMs()) end(m, nowMs, "timeout");
    }

    private void end(Match m, long nowMs, String how) {
        onPad[m.pad] = null;
        String withModel = modelSide.remove(m.id);
        if (withModel != null) {
            for (List<ArenaSeat> side : m.sides) for (ArenaSeat seat : side) seat.model(null);
        }
        baritone.process.FleetSpsa learner = tuning;
        if (learner != null) {
            for (List<ArenaSeat> side : m.sides) for (ArenaSeat seat : side) learner.unpair(seat.name());
            if (nowMs - lastExpire > 60_000) {
                lastExpire = nowMs;
                learner.expire(10 * 60_000L); // a pair whose bot left mid-fight
            }
        }
        lastEndMs = nowMs;
        finished++;
        List<String> cmds = new ArrayList<>();
        for (List<ArenaSeat> side : m.sides) {
            for (ArenaSeat s : side) {
                s.command("pvp stop");
                busy.remove(s.name());
                queue.addLast(s);
            }
        }
        for (int t = 0; t < m.sides.size() && config.format().size() > 1; t++) cmds.add("team remove " + m.team(t));
        if (!cmds.isEmpty()) admin.run(cmds);
        int winner = -1;
        if (how.equals("decided")) {
            for (int t = 0; t < m.sides.size(); t++) {
                for (ArenaSeat s : m.sides.get(t)) if (!m.out(s)) winner = t;
            }
        } else if (how.equals("timeout")) {
            timeouts++;
        }
        if (withModel != null) {
            if (winner < 0) modelDraws++;
            else if (m.sides.get(winner).get(0).name().equals(withModel)) modelWins++;
            else modelLosses++;
        }
        for (int t = 0; t < m.sides.size(); t++) {
            for (ArenaSeat s : m.sides.get(t)) {
                int[] r = record.computeIfAbsent(s.name(), k -> new int[3]);
                if (winner < 0) r[2]++;
                else if (winner == t) r[0]++;
                else r[1]++;
            }
        }
        JsonObject line = new JsonObject();
        line.addProperty("match", m.id);
        line.addProperty("format", config.format().name());
        line.addProperty("pad", m.pad);
        JsonArray sides = new JsonArray();
        for (List<ArenaSeat> side : m.sides) {
            JsonArray a = new JsonArray();
            side.forEach(s -> a.add(s.name()));
            sides.add(a);
        }
        line.add("sides", sides);
        line.addProperty("result", how);
        line.addProperty("winner", winner);
        JsonArray order = new JsonArray();
        m.order.forEach(order::add);
        line.add("eliminated", order);
        line.addProperty("fightMs", m.phase == Phase.FIGHT ? nowMs - m.fightMs : 0);
        line.addProperty("endMs", nowMs);
        recent.addFirst(line);
        while (recent.size() > 20) recent.removeLast();
        write(line);
    }

    private void write(JsonObject line) {
        Path f = config.results();
        if (f == null) return;
        try {
            if (f.getParent() != null) Files.createDirectories(f.getParent());
            try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                w.write(line.toString());
                w.write('\n');
            }
        } catch (IOException e) {
            System.err.println("[HeadlessArena] results: " + e);
        }
    }

    // ------------------------------------------------------------------ status

    public synchronized JsonObject statusJson() {
        JsonObject o = new JsonObject();
        o.addProperty("running", running);
        o.addProperty("format", config.format().name());
        o.addProperty("pads", onPad.length);
        o.addProperty("started", started);
        o.addProperty("finished", finished);
        o.addProperty("timeouts", timeouts);
        if (firstStartMs >= 0 && lastEndMs > firstStartMs && finished > 0) {
            o.addProperty("matchesPerHour", finished * 3_600_000.0 / (lastEndMs - firstStartMs));
        }
        JsonArray active = new JsonArray();
        for (Match m : onPad) {
            if (m == null) continue;
            JsonObject a = new JsonObject();
            a.addProperty("match", m.id);
            a.addProperty("pad", m.pad);
            a.addProperty("phase", m.phase.name());
            JsonArray sides = new JsonArray();
            for (List<ArenaSeat> side : m.sides) {
                JsonArray s = new JsonArray();
                side.forEach(x -> s.add(x.name()));
                sides.add(s);
            }
            a.add("sides", sides);
            active.add(a);
        }
        o.add("active", active);
        JsonObject rec = new JsonObject();
        record.forEach((name, r) -> {
            JsonObject x = new JsonObject();
            x.addProperty("wins", r[0]);
            x.addProperty("losses", r[1]);
            x.addProperty("draws", r[2]);
            rec.add(name, x);
        });
        o.add("record", rec);
        JsonArray rs = new JsonArray();
        recent.forEach(rs::add);
        o.add("recent", rs);
        o.addProperty("queued", queue.size());
        if (evalModel != null || modelWins + modelLosses + modelDraws > 0) {
            JsonObject e = new JsonObject();
            int n = modelWins + modelLosses;
            double rate = n == 0 ? 0.5 : (double) modelWins / n, z = 1.96, nn = Math.max(1, n);
            double centre = (rate + z * z / (2 * nn)) / (1 + z * z / nn);
            double half = z * Math.sqrt(rate * (1 - rate) / nn + z * z / (4 * nn * nn)) / (1 + z * z / nn);
            // head-to-head difference per decided match: +1 the model side won, -1 it lost
            double llr = 0;
            if (n >= 2) {
                double mean = (modelWins - modelLosses) / (double) n, var = Math.max(1e-6, (n - n * mean * mean) / (n - 1));
                llr = 0.16 / var * ((modelWins - modelLosses) - n * 0.16 / 2);
            }
            e.addProperty("modelWins", modelWins);
            e.addProperty("modelLosses", modelLosses);
            e.addProperty("draws", modelDraws);
            e.addProperty("rate", rate);
            e.addProperty("ci95Low", centre - half);
            e.addProperty("ci95High", centre + half);
            e.addProperty("llr", llr);
            o.add("modelEval", e);
        }
        baritone.process.FleetSpsa learner = tuning;
        if (learner != null) {
            JsonArray tl = new JsonArray();
            learner.report().forEach(tl::add);
            o.add("tuning", tl);
        }
        return o;
    }
}

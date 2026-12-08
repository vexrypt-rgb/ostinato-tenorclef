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

    /**
     * Ostinato: the sides of a match, by size. {@code 1v1}, {@code 2v2v2}, {@code 3x4} (3 teams of 4), {@code ffaN} (N
     * sides of one); sides of different sizes only when asked for by name ({@code uneven:1v2}), so a mistyped {@code 2v3}
     * is still refused.
     */
    public record Format(String name, List<Integer> sides, boolean mob) {
        /** Players in one match, at most. */
        public static final int MAX_PLAYERS = 32;
        /** Ostinato: one bot against one mob the server summons on the pad ({@link #setMobs}). */
        public static final Format PVE = new Format("pve", List.of(1), true);

        public Format {
            sides = List.copyOf(sides);
            if (mob ? sides.size() != 1 : sides.size() < 2) {
                throw new IllegalArgumentException(mob ? "a mob match has one side" : "a match needs at least 2 sides");
            }
            if (sides.size() > 16) throw new IllegalArgumentException("at most 16 sides");
            for (int n : sides) if (n < 1 || n > 8) throw new IllegalArgumentException("team size 1..8");
            if (sides.stream().mapToInt(Integer::intValue).sum() > MAX_PLAYERS) {
                throw new IllegalArgumentException("at most " + MAX_PLAYERS + " players in a match");
            }
        }

        public Format(String name, List<Integer> sides) {
            this(name, sides, false);
        }

        public Format(String name, int teams, int size) {
            this(name, java.util.Collections.nCopies(teams, size));
        }

        public int teams() {
            return sides.size();
        }

        /** The largest side. */
        public int size() {
            return sides.stream().mapToInt(Integer::intValue).max().orElse(1);
        }

        public int players() {
            return sides.stream().mapToInt(Integer::intValue).sum();
        }

        /** Two fighters, one each side: the bots get {@code pvp <foe>}, and duels can tune and pair. */
        public boolean duel() {
            return players() == 2;
        }

        /** Some side has more than one fighter: every side gets a scoreboard team. */
        public boolean teamPlay() {
            return size() > 1;
        }

        public boolean even() {
            return sides.stream().distinct().count() == 1;
        }

        /** Index of side {@code t}'s first fighter in the match's seat list. */
        public int offset(int t) {
            int o = 0;
            for (int i = 0; i < t; i++) o += sides.get(i);
            return o;
        }

        public static Format parse(String s) {
            String f = s.trim().toLowerCase(Locale.ROOT);
            if (f.equals("pve")) return PVE;
            boolean uneven = f.startsWith("uneven:");
            if (uneven) f = f.substring("uneven:".length()).trim();
            if (f.startsWith("ffa")) {
                int n = f.length() > 3 ? Integer.parseInt(f.substring(3).replaceAll("[^0-9]", "")) : 4;
                if (n < 2) throw new IllegalArgumentException("ffa needs at least 2");
                return new Format("ffa" + n, n, 1);
            }
            List<Integer> sides = new ArrayList<>();
            try {
                if (f.matches("\\d+x\\d+")) {
                    String[] kx = f.split("x");
                    int k = Integer.parseInt(kx[0]), n = Integer.parseInt(kx[1]);
                    if (k > 16) throw new IllegalArgumentException("at most 16 sides");
                    for (int i = 0; i < k; i++) sides.add(n);
                } else if (f.matches("\\d+(v\\d+)+")) {
                    for (String p : f.split("v")) sides.add(Integer.parseInt(p));
                } else {
                    throw new IllegalArgumentException("format: 1v1, 2v2, 2v2v2, KxS (K teams of S), ffaN, uneven:1v2 or pve");
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("format: " + s);
            }
            if (!uneven && sides.stream().distinct().count() > 1) {
                throw new IllegalArgumentException("sides of different sizes: write uneven:" + f);
            }
            if (sides.size() == 2 && sides.get(0) == 1 && sides.get(1) == 1) return new Format("1v1", sides);
            boolean allOnes = sides.stream().allMatch(n -> n == 1);
            if (allOnes) return new Format("ffa" + sides.size(), sides);
            StringBuilder name = new StringBuilder(uneven && sides.stream().distinct().count() > 1 ? "uneven:" : "");
            for (int i = 0; i < sides.size(); i++) name.append(i > 0 ? "v" : "").append(sides.get(i));
            return new Format(name.toString(), sides);
        }

        /**
         * How far from the pad centre the sides stand: {@code min} or more, so that neighbouring sides, each standing
         * abreast 1.5 blocks apart, keep 3 blocks between their nearest fighters.
         */
        public double spawnRadius(double min) {
            if (mob) return min; // the bot on one side of the centre, its mob on the other
            int k = teams();
            double span = (size() - 1) * 1.5;
            double need = (span + 3) / (2 * Math.sin(Math.PI / k));
            return Math.max(min, need);
        }
    }

    /** Ostinato: one side's kit in a matchup: a label (for the results) and its admin commands ("{p}": the fighter). */
    public record SideKit(String name, List<String> commands, java.util.Set<String> expect) {
        public SideKit {
            commands = List.copyOf(commands);
            expect = expect == null ? java.util.Set.of() : java.util.Set.copyOf(expect);
        }

        public SideKit(String name, List<String> commands) {
            this(name, commands, java.util.Set.of());
        }
    }

    /**
     * {@code kit}: admin commands run for each fighter at setup, "{p}" replaced by its name. {@code maxMatches}: stop
     * starting matches after this many (0: no limit).
     */
    public record Config(Format format, int pads, int originX, int originY, int originZ, int padSpacing, double radius,
                         long settleMs, long timeoutMs, List<String> kit, Path results, int maxMatches, int wallRadius,
                         List<SideKit> sideKits) {
        public Config {
            sideKits = sideKits == null ? List.of() : List.copyOf(sideKits);
        }

        /** Every side with {@code kit}. */
        public Config(Format format, int pads, int originX, int originY, int originZ, int padSpacing, double radius,
                      long settleMs, long timeoutMs, List<String> kit, Path results, int maxMatches, int wallRadius) {
            this(format, pads, originX, originY, originZ, padSpacing, radius, settleMs, timeoutMs, kit, results, maxMatches, wallRadius, List.of());
        }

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
        /** Ostinato: the kit check: item ids a fighter should hold at the fight's start and does not. */
        final Map<String, List<String>> kitMissing = new LinkedHashMap<>();
        /** Ostinato: setup commands the server refused (its replies). */
        final List<String> adminErrors = new ArrayList<>();
        Phase phase = Phase.SETUP;
        long fightMs;
        /** Ostinato (pve): the mob's custom name and type, whether it has been found dead, and when that was last asked. */
        String mobName, mobType;
        boolean mobDead;
        long mobCheckMs;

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
    private Match[] onPad;
    /** Ostinato: pads whose walls are up (or that need none). */
    private boolean[] walled;
    private boolean[] forceloaded;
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
     * Ostinato: with a reset the pad is put back before every match: inside the walls the air is cleared up to 6 blocks,
     * the 3 blocks of floor refilled with {@code floor}, and every entity but players removed. Kits that place or break
     * blocks (crystals, anchors, buckets, cobwebs) otherwise change the pad for every later match. Null: no reset.
     */
    private volatile String padReset;
    private int kitChecked, kitFailed, adminErrorCount;

    public void setPadReset(String floor) {
        this.padReset = floor;
    }

    /**
     * Ostinato: model evaluation. In each match one side (at random) fights with this model and every other side with
     * the heuristic alone; the model side's wins and losses are kept with a 95% interval against its fair share (1/sides),
     * and for two sides a GSPRT on the head-to-head difference (delta 0.16, as the fleet tuner's head-to-head test).
     */
    private volatile Object evalModel;
    private int modelWins, modelLosses, modelDraws;
    private final Map<Integer, Integer> modelSide = new HashMap<>(); // match id -> the side with the model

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
        else if ((config.wallRadius() + WALL_THICKNESS) * 2 > config.padSpacing()) throw new IllegalArgumentException("walls wider than the pad spacing");
        if (config.wallRadius() > 0 && config.format().spawnRadius(config.radius()) > config.wallRadius() - 2) {
            throw new IllegalArgumentException(config.format().name() + " stands " + config.format().spawnRadius(config.radius())
                    + " blocks out: walls of radius " + config.wallRadius() + " are too close");
        }
    }

    public Config config() {
        return config;
    }

    /**
     * Ostinato: {@code n} more pads at the end of this arena's row, walled and loaded when first used (the academy gives a
     * running cell more pads when bots come free). The row has room: pads are {@code padSpacing} apart along x.
     */
    public synchronized void addPads(int n) {
        if (n <= 0) return;
        int old = onPad.length;
        onPad = java.util.Arrays.copyOf(onPad, old + n);
        walled = java.util.Arrays.copyOf(walled, old + n);
        forceloaded = java.util.Arrays.copyOf(forceloaded, old + n);
        if (config.wallRadius() <= 0) java.util.Arrays.fill(walled, old, old + n, true);
    }

    /** Ostinato: this arena's pads now. */
    public synchronized int pads() {
        return onPad.length;
    }

    /** Ostinato: matches started so far. */
    public synchronized int started() {
        return started;
    }

    /** Ostinato: no new match will start (stopped, or every match the config allows has started). */
    public synchronized boolean startsNoMore() {
        return !running || (config.maxMatches() > 0 && started >= config.maxMatches());
    }

    /** Ostinato: the seats in a match now, by name. */
    public synchronized java.util.Set<String> busyNames() {
        return new java.util.HashSet<>(busy.keySet());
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
            Format f = config.format();
            for (int t = 0; t < f.teams(); t++) {
                sides.add(new ArrayList<>(picked.subList(f.offset(t), f.offset(t) + f.sides().get(t))));
            }
            if (f.duel()) {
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
            int cx = (int) Math.floor(c[0]), cz = (int) Math.floor(c[2]), o = config.wallRadius() + WALL_THICKNESS - 1;
            out.add(String.format(Locale.ROOT, "forceload remove %d %d %d %d", cx - o, cz - o, cx + o, cz + o));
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
        if (config.format().duel()) {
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
     * Ostinato: a ring of barrier blocks {@link Config#wallRadius} out from the pad centre, {@link #WALL_HEIGHT} high: a
     * fight stays on its pad. Four high kept walkers in but not a mace: a wind-charge hop (and Wind Burst after a smash)
     * goes 7 to 20 blocks up, and ranked-kits-2's mace bots came down outside the ring, in craters the pad reset never
     * touches, one of them for 72 s. Without it a fighter that fled at low health (the process's own choice) ran 600 blocks across the other pads
     * with its chaser at the same speed, until the 120 s timeout (tp50: 6 of 959 matches). The pad's chunks are
     * force-loaded first (fill needs them loaded) and stay so while the arena runs; a fill the server refuses is retried
     * on the next step and the pad waits.
     */
    static final int WALL_HEIGHT = 64;
    /**
     * Two blocks thick, the inner face at the wall radius. A pearl that hits the wall puts its thrower's box up to 0.3
     * into it, and vanilla collision ignores a block the box already overlaps. LocalPlayer.moveTowardsClosestSpace eases
     * a client back in at 0.1 a tick ({@link HeadlessMovement#pushOutOfBlocks}), but a sprint away from the fight
     * (0.127) beats it and walks out through one block; the second layer starts beyond the box, so it collides.
     */
    static final int WALL_THICKNESS = 2;

    private boolean buildWalls(int pad) {
        double[] c = padCentre(pad);
        int cx = (int) Math.floor(c[0]), cz = (int) Math.floor(c[2]), r = config.wallRadius(), y = config.originY(), top = y + WALL_HEIGHT - 1;
        if (!forceloaded[pad]) {
            int o = r + WALL_THICKNESS - 1;
            admin.run(List.of(String.format(Locale.ROOT, "forceload add %d %d %d %d", cx - o, cz - o, cx + o, cz + o)));
            forceloaded[pad] = true;
            return false; // the chunks load over the next ticks
        }
        int o = r + WALL_THICKNESS - 1; // the outer face; the inner face stays r out
        List<String> fills = List.of(
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx - o, y, cz - o, cx + o, top, cz - r),
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx - o, y, cz + r, cx + o, top, cz + o),
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx - o, y, cz - o, cx - r, top, cz + o),
                String.format(Locale.ROOT, "fill %d %d %d %d %d %d barrier", cx + r, y, cz - o, cx + o, top, cz + o));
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
        String floor = padReset;
        if (floor != null) {
            int cx = (int) Math.floor(c[0]), cz = (int) Math.floor(c[2]), y = config.originY();
            int r = config.wallRadius() > 0 ? config.wallRadius() - 1 : (int) Math.ceil(config.format().spawnRadius(config.radius())) + 6;
            cmds.add(String.format(Locale.ROOT, "fill %d %d %d %d %d %d air", cx - r, y, cz - r, cx + r, y + 5, cz + r));
            cmds.add(String.format(Locale.ROOT, "fill %d %d %d %d %d %d %s", cx - r, y - 3, cz - r, cx + r, y - 1, cz + r, floor));
            cmds.add(String.format(Locale.ROOT, "kill @e[type=!minecraft:player,x=%d,y=%d,z=%d,dx=%d,dy=8,dz=%d]",
                    cx - r, y - 3, cz - r, 2 * r, 2 * r));
        }
        int teams = m.sides.size();
        double radius = config.format().spawnRadius(config.radius());
        for (int t = 0; t < teams; t++) {
            if (config.format().teamPlay()) {
                cmds.add("team add " + m.team(t));
                cmds.add("team modify " + m.team(t) + " friendlyFire false");
            }
            double angle = 2 * Math.PI * t / teams;
            List<ArenaSeat> side = m.sides.get(t);
            for (int i = 0; i < side.size(); i++) {
                ArenaSeat s = side.get(i);
                for (String k : kitOf(m, t)) cmds.add(k.replace("{p}", s.name()));
                // the side's fighters stand abreast, 1.5 blocks apart, all facing the pad centre
                double lateral = (i - (side.size() - 1) / 2.0) * 1.5;
                double x = c[0] + Math.sin(angle) * radius + Math.cos(angle) * lateral;
                double z = c[2] - Math.cos(angle) * radius + Math.sin(angle) * lateral;
                float yaw = (float) Math.toDegrees(Math.atan2(-(c[0] - x), c[2] - z));
                cmds.add(String.format(Locale.ROOT, "tp %s %.3f %d %.3f %.2f 0", s.name(), x, config.originY(), z, yaw));
                if (config.format().teamPlay()) cmds.add("team join " + m.team(t) + " " + s.name());
            }
        }
        if (config.format().mob()) {
            // the mob opposite the bot, named for this match so the bot fights its own pad's mob and no other
            m.mobType = mobOf(m);
            m.mobName = mobName(m.id, c[0], c[2]); // the pad's place: cells running at once have pads of their own
            cmds.add(summon(m.mobType, m.mobName, c[0], config.originY(), c[2] + radius));
        }
        List<String> replies = admin.run(cmds);
        for (int i = 0; replies != null && i < replies.size() && i < cmds.size(); i++) {
            if (adminError(replies.get(i)) && !cmds.get(i).startsWith("kill ")) { // a kill with nothing to kill is not an error
                adminErrorCount++;
                if (m.adminErrors.size() < 3) m.adminErrors.add(cmds.get(i) + " -> " + replies.get(i));
            }
        }
    }

    /** Ostinato: a server reply that says a command failed (an unknown item, a bad slot, a syntax error, no such player). */
    static boolean adminError(String reply) {
        if (reply == null) return false;
        String r = reply.toLowerCase(Locale.ROOT);
        return r.contains("unknown") || r.contains("incorrect argument") || r.contains("<--[here]") || r.contains("expected ")
                || r.contains("no entity was found") || r.contains("invalid") || r.contains("could not") || r.contains("can't ")
                || r.contains("cannot ") || r.contains("can only stack") || r.startsWith("error");
    }

    /** Ostinato: side {@code t}'s expected item ids (empty: no check). */
    private java.util.Set<String> expectOf(Match m, int t) {
        List<SideKit> kits = config.sideKits();
        return kits.isEmpty() ? java.util.Set.of() : kits.get(kitIndex(m, t)).expect();
    }

    /**
     * Ostinato: side {@code t}'s kit. With {@link Config#sideKits} the kits rotate one side on each match, so no kit
     * keeps a seat position (the first fighters out of the queue, or the first angle round the pad).
     */
    private List<String> kitOf(Match m, int t) {
        List<SideKit> kits = config.sideKits();
        if (kits.isEmpty()) return config.kit();
        return kits.get(kitIndex(m, t)).commands();
    }

    /** Ostinato: tune each fighter under its kit's own context (see ICombatWorld.kitLabel); off, by weapons only, as before. */
    private volatile boolean kitContexts;

    public void setKitContexts(boolean on) {
        kitContexts = on;
    }

    /**
     * Ostinato: the server difficulty, when explosive kits tune under it ({@code "difficultyContexts"} in the academy plan);
     * null: as before. Explosion damage scales with difficulty (Easy about half, Hard 1.5 times), so a crystal or anchor
     * kit's numbers learned on one difficulty do not carry to another. Melee does not scale between players.
     */
    private volatile String difficultyTag;

    public void setDifficultyTag(String difficulty) {
        difficultyTag = difficulty == null || difficulty.isEmpty() ? null : difficulty;
    }

    /** The kit label a fighter tunes under: its kit's name with kit contexts on, plus the difficulty for an explosive kit. */
    static String contextLabel(boolean kitContexts, SideKit kit, String difficulty) {
        String base = kitContexts ? kit.name() : null;
        if (difficulty == null || !explosive(kit)) return base;
        return base == null ? difficulty : base + "." + difficulty;
    }

    /** A kit that blows things up: end crystals or respawn anchors. */
    static boolean explosive(SideKit kit) {
        for (String id : kit.expect()) {
            String plain = id.startsWith("minecraft:") ? id.substring(10) : id;
            if (plain.equals("end_crystal") || plain.equals("respawn_anchor")) return true;
        }
        return false;
    }

    /**
     * Ostinato: an A/B. Each side of a match fights with one entry's traits (ICombatWorld.traits); the entries rotate with
     * the match number as kits do, so two bots that meet again swap them. Empty (the default): no traits.
     */
    private volatile List<java.util.Set<String>> sideTraits = List.of();

    public void setSideTraits(List<java.util.Set<String>> traits) {
        sideTraits = traits == null ? List.of() : List.copyOf(traits);
    }

    private java.util.Set<String> traitsOf(Match m, int t) {
        List<java.util.Set<String>> all = sideTraits;
        return all.isEmpty() ? java.util.Set.of() : all.get(Math.floorMod(t + m.id, all.size()));
    }

    private int kitIndex(Match m, int t) {
        int n = config.sideKits().size();
        return Math.floorMod(t + m.id, n);
    }

    private void fight(Match m, long nowMs) {
        m.phase = Phase.FIGHT;
        m.fightMs = nowMs;
        // the kit check: after the settle every fighter's client should hold what its side was given
        for (int t = 0; t < m.sides.size(); t++) {
            java.util.Set<String> expect = expectOf(m, t);
            if (expect.isEmpty()) continue;
            for (ArenaSeat seat : m.sides.get(t)) {
                java.util.Set<String> held = seat.items();
                if (held == null) continue;
                kitChecked++;
                List<String> missing = new ArrayList<>();
                for (String id : expect) if (!held.contains(id)) missing.add(id);
                if (!missing.isEmpty()) {
                    kitFailed++;
                    m.kitMissing.put(seat.name(), missing);
                }
            }
        }
        Object model = evalModel;
        if (model != null) {
            // one side (at random) fights with the model, every other side with the heuristic alone
            int withModel = java.util.concurrent.ThreadLocalRandom.current().nextInt(m.sides.size());
            for (int t = 0; t < m.sides.size(); t++) {
                for (ArenaSeat seat : m.sides.get(t)) seat.model(t == withModel ? model : null);
            }
            modelSide.put(m.id, withModel);
        }
        baritone.process.FleetSpsa learner = tuning;
        if (learner != null && config.format().duel()) {
            // a duel of two bots of one kit: one fight is a whole head-to-head pair (plus arm against minus arm)
            learner.pairUp(m.sides.get(0).get(0).name(), m.sides.get(1).get(0).name());
        }
        // the setup's deaths (a fighter killed between matches) do not count against it
        for (List<ArenaSeat> side : m.sides) for (ArenaSeat s : side) m.deathsAtStart.put(s, s.deaths());
        boolean duel = config.format().duel();
        for (int t = 0; t < m.sides.size(); t++) {
            String kit = config.sideKits().isEmpty() ? null : contextLabel(kitContexts, config.sideKits().get(kitIndex(m, t)), difficultyTag);
            for (ArenaSeat s : m.sides.get(t)) {
                s.kit(kit);
                s.traits(traitsOf(m, t));
                s.command(m.mobName != null ? "pvp mob " + m.mobName : duel ? "pvp " + m.sides.get(1 - t).get(0).name() : "pvp");
            }
        }
    }

    private void checkEnd(Match m, long nowMs) {
        if (m.mobName != null) {
            checkMob(m, nowMs);
            return;
        }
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

    /** Ostinato (pve): over when the bot is out (the mob wins) or its mob is gone (the bot wins), else at the timeout. */
    private void checkMob(Match m, long nowMs) {
        ArenaSeat bot = m.sides.get(0).get(0);
        if (m.out(bot)) {
            if (!m.order.contains(bot.name())) m.order.add(bot.name());
            end(m, nowMs, "decided");
            return;
        }
        if (nowMs - m.mobCheckMs >= MOB_CHECK_MS) {
            m.mobCheckMs = nowMs;
            List<String> r = admin.run(List.of("execute if entity @e[name=" + m.mobName + "]"));
            if (mobGone(r == null || r.isEmpty() ? null : r.get(0))) {
                m.mobDead = true;
                m.order.add(m.mobName);
                end(m, nowMs, "decided");
                return;
            }
        }
        if (nowMs - m.fightMs >= config.timeoutMs()) end(m, nowMs, "timeout");
    }

    /** How often a pve match asks the server whether its mob is alive. */
    static final long MOB_CHECK_MS = 250;

    /** The server's answer to {@code execute if entity}: "Test failed" when no such entity is left. */
    static boolean mobGone(String reply) {
        return reply != null && reply.trim().toLowerCase(Locale.ROOT).startsWith("test failed");
    }

    /**
     * Mobs a pve match picks from, in turn ({@code "mobs"} in the plan). Hostile ones come at the bot; neutral ones
     * (wolf, iron golem, polar bear, piglin, zombified piglin) turn on it once it hits them, as in a game. Not the
     * enderman: hit, it teleports up to 32 blocks, past the pad's wall, and the match runs to its timeout (mobsmoke-1).
     */
    public static final List<String> DEFAULT_MOBS = List.of("zombie", "husk", "skeleton", "stray", "spider", "creeper",
            "witch", "vindicator", "pillager", "wither_skeleton", "piglin_brute", "wolf", "iron_golem",
            "polar_bear", "zombified_piglin", "piglin");
    /** Mobs that burn in daylight: summoned with a leather helmet, as the arena's time is frozen at noon. */
    static final java.util.Set<String> BURNS = java.util.Set.of("zombie", "skeleton", "stray", "drowned", "zombie_villager", "bogged");

    private volatile List<String> mobs = DEFAULT_MOBS;

    /** Ostinato: the mobs pve matches take in turn; empty or null keeps {@link #DEFAULT_MOBS}. */
    public void setMobs(List<String> list) {
        mobs = list == null || list.isEmpty() ? DEFAULT_MOBS : List.copyOf(list);
    }

    private String mobOf(Match m) {
        List<String> l = mobs;
        return l.get(Math.floorMod(m.id - 1, l.size()));
    }

    /** A mob's name: unique to the match and the pad's position. */
    static String mobName(int match, double x, double z) {
        return "m" + match + "x" + (int) Math.floor(x) + "z" + (int) Math.floor(z);
    }

    /** The summon command for one academy mob: named, kept (no despawn), helmeted if it would burn. */
    static String summon(String type, String name, double x, int y, double z) {
        String id = type.contains(":") ? type : "minecraft:" + type;
        String plain = id.substring(id.indexOf(':') + 1);
        StringBuilder nbt = new StringBuilder("{CustomName:\"").append(name).append("\",PersistenceRequired:1b");
        if (BURNS.contains(plain)) nbt.append(",equipment:{head:{id:\"minecraft:leather_helmet\",count:1}}");
        nbt.append('}');
        return String.format(Locale.ROOT, "summon %s %.3f %d %.3f %s", id, x, y, z, nbt);
    }

    private void end(Match m, long nowMs, String how) {
        onPad[m.pad] = null;
        Integer withModel = modelSide.remove(m.id);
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
        for (int t = 0; t < m.sides.size() && config.format().teamPlay(); t++) cmds.add("team remove " + m.team(t));
        if (m.mobName != null && !m.mobDead) cmds.add("kill @e[name=" + m.mobName + "]"); // a timeout or a lost fight
        if (!cmds.isEmpty()) admin.run(cmds);
        int winner = -1;
        if (m.mobName != null) {
            // side 0 is the bot; 1 stands for its mob
            if (how.equals("decided")) winner = m.mobDead ? 0 : 1;
            else if (how.equals("timeout")) timeouts++;
        } else if (how.equals("decided")) {
            for (int t = 0; t < m.sides.size(); t++) {
                for (ArenaSeat s : m.sides.get(t)) if (!m.out(s)) winner = t;
            }
        } else if (how.equals("timeout")) {
            timeouts++;
        }
        if (withModel != null) {
            if (winner < 0) modelDraws++;
            else if (winner == withModel) modelWins++;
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
        if (m.mobType != null) line.addProperty("mob", m.mobType);
        if (!config.sideKits().isEmpty()) {
            JsonArray kits = new JsonArray();
            for (int t = 0; t < m.sides.size(); t++) kits.add(config.sideKits().get(kitIndex(m, t)).name());
            line.add("kits", kits);
        }
        if (withModel != null) line.addProperty("modelSide", withModel);
        if (!sideTraits.isEmpty()) {
            JsonArray traits = new JsonArray();
            for (int t = 0; t < m.sides.size(); t++) traits.add(String.join("+", new java.util.TreeSet<>(traitsOf(m, t))));
            line.add("traits", traits);
        }
        if (!m.kitMissing.isEmpty()) {
            JsonObject km = new JsonObject();
            m.kitMissing.forEach((name, ids) -> {
                JsonArray a = new JsonArray();
                ids.forEach(a::add);
                km.add(name, a);
            });
            line.add("kitMissing", km);
        }
        if (!m.adminErrors.isEmpty()) {
            JsonArray ae = new JsonArray();
            m.adminErrors.forEach(ae::add);
            line.add("adminErrors", ae);
        }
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
        o.addProperty("kitChecked", kitChecked);
        o.addProperty("kitFailed", kitFailed);
        o.addProperty("adminErrors", adminErrorCount);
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
            if (config.format().teams() == 2) e.addProperty("llr", llr);
            // Ostinato: with K sides a side that is no better wins 1/K of the decided matches, not half
            double fair = 1.0 / config.format().teams();
            e.addProperty("fairShare", fair);
            e.addProperty("lift", n == 0 ? 1.0 : rate / fair);
            e.addProperty("zVsFair", n == 0 ? 0.0 : (modelWins - n * fair) / Math.sqrt(n * fair * (1 - fair)));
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

package baritone.swarm.center.app;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Ostinato: one read of the cadence combat matrix. {@code state.json} is the scoreboard. The tail of
 * {@code matrix.log} supplies the training line, HBotAc kicks, and foe drops since the latest {@code READY}.
 * A half-written state file fails the parse and leaves the previous snapshot on screen.
 */
public final class FightSnapshot {

    /** How recently {@code state.json} was written. */
    public enum Freshness {
        MISSING, LIVE, QUIET, STALE
    }

    public static final List<String> ANTICHEATS = List.of("grim", "ncp", "spartan", "lac");
    static final long LIVE_MS = 45_000;
    static final long QUIET_MS = 180_000;
    private static final int LOG_TAIL = 1_048_576;
    private static final int RECENT_LINES = 18;

    private final Freshness freshness;
    private final long ageMs;
    private final boolean parseFailed;
    private final String problem;
    private final int fights;
    private final int wins;
    private final int losses;
    private final int partials;
    private final int stalls;
    private final int goal;
    private final int group;
    private final int maxGroup;
    private final int attempts;
    private final String kit;
    private final List<String> disabled;
    private final Map<String, Map<String, Integer>> flags;
    private final int hbotKicks;
    private final int foeKicks;
    private final String modeLine;
    private final List<String> recent;
    private final Path directory;

    private FightSnapshot(Freshness freshness, long ageMs, boolean parseFailed, String problem, int fights, int wins,
            int losses, int partials, int stalls, int goal, int group, int maxGroup, int attempts, String kit,
            List<String> disabled, Map<String, Map<String, Integer>> flags, int hbotKicks, int foeKicks,
            String modeLine, List<String> recent, Path directory) {
        this.freshness = freshness;
        this.ageMs = ageMs;
        this.parseFailed = parseFailed;
        this.problem = problem;
        this.fights = fights;
        this.wins = wins;
        this.losses = losses;
        this.partials = partials;
        this.stalls = stalls;
        this.goal = goal;
        this.group = group;
        this.maxGroup = maxGroup;
        this.attempts = attempts;
        this.kit = kit;
        this.disabled = disabled;
        this.flags = flags;
        this.hbotKicks = hbotKicks;
        this.foeKicks = foeKicks;
        this.modeLine = modeLine;
        this.recent = recent;
        this.directory = directory;
    }

    /**
     * Directory the panel reads. {@code ostinato.combatMatrix} or {@code OSTINATO_COMBAT_MATRIX} wins. Otherwise the
     * local gate audit folder, which is where the combat matrix writes on this machine.
     */
    public static Path directory() {
        String prop = System.getProperty("ostinato.combatMatrix");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop);
        }
        String env = System.getenv("OSTINATO_COMBAT_MATRIX");
        if (env != null && !env.isBlank()) {
            return Path.of(env);
        }
        return Path.of(System.getProperty("user.home", "."), "Documents", "MinecraftDev", "headless-bot-logs",
                "phase3", "gate", "client-audit", "cadence-combat-matrix");
    }

    public static FightSnapshot read(Path dir, long nowMs) {
        if (dir == null) {
            return empty(Freshness.MISSING, "no directory", null);
        }
        Path state = dir.resolve("state.json");
        try {
            if (!Files.isRegularFile(state)) {
                return empty(Freshness.MISSING, "waiting for state.json", dir);
            }
            String json = Files.readString(state);
            long age = Math.max(0, nowMs - Files.getLastModifiedTime(state).toMillis());
            Object parsed = Json.parse(json);
            if (!(parsed instanceof Map<?, ?> root)) {
                throw new IllegalArgumentException("parse: state.json is not an object");
            }
            Map<String, Map<String, Integer>> flags = flags(root);
            String log = tail(dir.resolve("matrix.log"), LOG_TAIL);
            int ready = log.lastIndexOf(" READY ");
            String since = ready >= 0 ? log.substring(ready) : "";
            int hbot = ready >= 0 ? count(since, " KICK HBotAc") : -1;
            int foes = ready >= 0 ? count(since, " KICK foe") : -1;
            return new FightSnapshot(freshness(age), age, false, null, num(root, "fights"), num(root, "wins"),
                    num(root, "losses"), num(root, "partials"), num(root, "stalls"),
                    num(root, "goal") == 0 ? 20000 : num(root, "goal"), num(root, "group"), num(root, "max_group"),
                    num(root, "attempts"), text(root, "kit"), disabled(root), flags, hbot, foes, mode(since, ready),
                    recent(log), dir);
        } catch (IllegalArgumentException e) {
            return empty(Freshness.STALE, e.getMessage(), dir).asParseFailure();
        } catch (IOException e) {
            return empty(Freshness.STALE, e.getMessage(), dir).asParseFailure();
        }
    }

    private FightSnapshot asParseFailure() {
        return new FightSnapshot(freshness, ageMs, true, problem, fights, wins, losses, partials, stalls, goal, group,
                maxGroup, attempts, kit, disabled, flags, hbotKicks, foeKicks, modeLine, recent, directory);
    }

    private static FightSnapshot empty(Freshness freshness, String problem, Path dir) {
        Map<String, Map<String, Integer>> flags = new LinkedHashMap<>();
        for (String ac : ANTICHEATS) {
            flags.put(ac, Map.of());
        }
        return new FightSnapshot(freshness, -1, false, problem, 0, 0, 0, 0, 0, 20000, 0, 0, 0, "", List.of(), flags,
                -1, -1, "Waiting for READY", List.of(), dir);
    }

    static Freshness freshness(long ageMs) {
        if (ageMs < LIVE_MS) {
            return Freshness.LIVE;
        }
        if (ageMs < QUIET_MS) {
            return Freshness.QUIET;
        }
        return Freshness.STALE;
    }

    private static String mode(String sinceReady, int readyAt) {
        if (readyAt < 0) {
            return "READY is earlier in the log";
        }
        boolean train = sinceReady.contains("training ok");
        boolean spsa = sinceReady.contains("autotune spsa");
        return (train ? "Training on" : "Training off") + " · " + (spsa ? "autotune SPSA" : "autotune off");
    }

    private static int count(String text, String token) {
        int n = 0;
        int from = 0;
        while ((from = text.indexOf(token, from)) >= 0) {
            n++;
            from += token.length();
        }
        return n;
    }

    private static List<String> recent(String log) {
        if (log.isBlank()) {
            return List.of();
        }
        String[] lines = log.split("\\R");
        int start = Math.max(0, lines.length - RECENT_LINES);
        List<String> out = new ArrayList<>();
        for (int i = start; i < lines.length; i++) {
            if (!lines[i].isBlank()) {
                out.add(lines[i]);
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, Map<String, Integer>> flags(Map<?, ?> root) {
        Map<String, Map<String, Integer>> out = new LinkedHashMap<>();
        Object raw = root.get("flags");
        Map<?, ?> flags = raw instanceof Map<?, ?> m ? m : Map.of();
        for (String ac : ANTICHEATS) {
            Object bucket = flags.get(ac);
            if (bucket == null && "grim".equals(ac) && root.get("grim") instanceof Map<?, ?> grim) {
                bucket = grim;
            }
            Map<String, Integer> checks = new LinkedHashMap<>();
            if (bucket instanceof Map<?, ?> map) {
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    if (e.getValue() instanceof Number n) {
                        checks.put(String.valueOf(e.getKey()), n.intValue());
                    }
                }
            }
            out.put(ac, checks);
        }
        return out;
    }

    private static List<String> disabled(Map<?, ?> root) {
        Object raw = root.get("disabled");
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            out.add(String.valueOf(o));
        }
        return List.copyOf(out);
    }

    private static int num(Map<?, ?> root, String key) {
        Object v = root.get(key);
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static String text(Map<?, ?> root, String key) {
        Object v = root.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    private static String tail(Path file, int maxBytes) throws IOException {
        if (!Files.isRegularFile(file)) {
            return "";
        }
        long size = Files.size(file);
        int n = (int) Math.min(size, maxBytes);
        if (n == 0) {
            return "";
        }
        byte[] buf = new byte[n];
        try (SeekableByteChannel ch = Files.newByteChannel(file, StandardOpenOption.READ)) {
            ch.position(size - n);
            int off = 0;
            while (off < n) {
                int r = ch.read(ByteBuffer.wrap(buf, off, n - off));
                if (r < 0) {
                    break;
                }
                off += r;
            }
        }
        String text = new String(buf, StandardCharsets.UTF_8);
        if (size > n) {
            int nl = text.indexOf('\n');
            if (nl >= 0 && nl + 1 < text.length()) {
                text = text.substring(nl + 1);
            }
        }
        return text;
    }

    public Freshness freshness() { return freshness; }
    public long ageMs() { return ageMs; }
    public boolean parseFailed() { return parseFailed; }
    public String problem() { return problem; }
    public int fights() { return fights; }
    public int wins() { return wins; }
    public int losses() { return losses; }
    public int partials() { return partials; }
    public int stalls() { return stalls; }
    public int goal() { return goal; }
    public int group() { return group; }
    public int maxGroup() { return maxGroup; }
    public int attempts() { return attempts; }
    public String kit() { return kit; }
    public List<String> disabled() { return disabled; }
    public Map<String, Integer> flags(String ac) {
        return flags.getOrDefault(ac, Map.of());
    }
    public int hbotKicks() { return hbotKicks; }
    public int foeKicks() { return foeKicks; }
    public String modeLine() { return modeLine; }
    public List<String> recent() { return recent; }
    public Path watchedDir() { return directory; }

    /** JDK-only JSON for the matrix file: objects, arrays, strings, and numbers. */
    static final class Json {
        private final String s;
        private int i;

        private Json(String s) {
            this.s = s == null ? "" : s;
        }

        static Object parse(String s) {
            Json p = new Json(s);
            Object v = p.value();
            p.skip();
            if (p.i != p.s.length()) {
                throw new IllegalArgumentException("parse: trailing text");
            }
            return v;
        }

        private Object value() {
            skip();
            if (i >= s.length()) {
                throw new IllegalArgumentException("parse: truncated");
            }
            char c = s.charAt(i);
            if (c == '{') {
                return object();
            }
            if (c == '[') {
                return array();
            }
            if (c == '"') {
                return string();
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return number();
            }
            throw new IllegalArgumentException("parse: bad value");
        }

        private Map<String, Object> object() {
            i++;
            Map<String, Object> out = new LinkedHashMap<>();
            skip();
            if (i < s.length() && s.charAt(i) == '}') {
                i++;
                return out;
            }
            while (i < s.length()) {
                skip();
                String key = string();
                skip();
                if (i >= s.length() || s.charAt(i) != ':') {
                    throw new IllegalArgumentException("parse: expected colon");
                }
                i++;
                out.put(key, value());
                skip();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == '}') {
                    i++;
                    return out;
                }
                throw new IllegalArgumentException("parse: expected comma or brace");
            }
            throw new IllegalArgumentException("parse: truncated object");
        }

        private List<Object> array() {
            i++;
            List<Object> out = new ArrayList<>();
            skip();
            if (i < s.length() && s.charAt(i) == ']') {
                i++;
                return out;
            }
            while (i < s.length()) {
                out.add(value());
                skip();
                if (i < s.length() && s.charAt(i) == ',') {
                    i++;
                    continue;
                }
                if (i < s.length() && s.charAt(i) == ']') {
                    i++;
                    return out;
                }
                throw new IllegalArgumentException("parse: expected comma or bracket");
            }
            throw new IllegalArgumentException("parse: truncated array");
        }

        private String string() {
            skip();
            if (i >= s.length() || s.charAt(i) != '"') {
                throw new IllegalArgumentException("parse: expected string");
            }
            i++;
            StringBuilder b = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return b.toString();
                }
                if (c == '\\' && i < s.length()) {
                    char e = s.charAt(i++);
                    b.append(e == 'n' ? '\n' : e);
                } else {
                    b.append(c);
                }
            }
            throw new IllegalArgumentException("parse: truncated string");
        }

        private Number number() {
            int start = i;
            if (s.charAt(i) == '-') {
                i++;
            }
            while (i < s.length() && ((s.charAt(i) >= '0' && s.charAt(i) <= '9') || s.charAt(i) == '.')) {
                i++;
            }
            String raw = s.substring(start, i);
            if (raw.indexOf('.') >= 0) {
                return Double.valueOf(raw);
            }
            return Long.valueOf(raw);
        }

        private void skip() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }
    }
}

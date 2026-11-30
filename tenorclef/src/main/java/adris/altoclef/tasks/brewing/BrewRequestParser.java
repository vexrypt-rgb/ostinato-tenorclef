package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java parser for the {@code @brew} command.
 * <pre>
 *   @brew status | @brew stop
 *   @brew &lt;potion words&gt; [count] [at &lt;x&gt; &lt;y&gt; &lt;z&gt;] [radius=&lt;r&gt;]
 *   @brew splash healing II 3 + extended fire_resistance 3    several potions in one run (separated by + / and / ;)
 *   @brew splash healing II total=6                           end up holding 6, however many are held now
 *   @brew healing 3 acquire                                   also go and get whatever the chests cannot supply
 * </pre>
 * Every request is checked against the 26.3 brewing graph before it is returned, so an impossible potion
 * (extended and strong together, an extended healing, a potion with no recipe) throws and nothing is ever started.
 */
public final class BrewRequestParser {

    public enum Action {
        START,
        STATUS,
        STOP
    }

    public record ParsedCommand(Action action, BrewRequest request) {
    }

    private static final Pattern COUNT_X = Pattern.compile("^(?:x(\\d+)|(\\d+)x)$");
    private static final Pattern TOTAL = Pattern.compile("^total=(\\d+)$");
    private static final Pattern COUNT_EQ = Pattern.compile("^count=(\\d+)$");

    private BrewRequestParser() {
    }

    public static ParsedCommand parseTokens(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new IllegalArgumentException(usage());
        }
        String first = tokens.get(0).trim().toLowerCase(Locale.ROOT);
        if (first.equals("status")) {
            if (tokens.size() != 1) {
                throw new IllegalArgumentException("Usage: @brew status");
            }
            return new ParsedCommand(Action.STATUS, null);
        }
        if (first.equals("stop") || first.equals("cancel")) {
            if (tokens.size() != 1) {
                throw new IllegalArgumentException("Usage: @brew stop");
            }
            return new ParsedCommand(Action.STOP, null);
        }

        boolean hasPos = false;
        int x = 0, y = 0, z = 0;
        int radius = BrewRequest.DEFAULT_SUPPLY_RADIUS;
        boolean acquire = false;
        List<List<String>> segments = new ArrayList<>();
        List<String> current = new ArrayList<>();

        int idx = 0;
        while (idx < tokens.size()) {
            String tok = tokens.get(idx).trim();
            String lower = tok.toLowerCase(Locale.ROOT);
            if (lower.equals("+") || lower.equals("and") || lower.equals(";") || lower.equals("&") || lower.equals("then")) {
                segments.add(current);
                current = new ArrayList<>();
                idx++;
            } else if (lower.equals("at")) {
                if (idx + 3 >= tokens.size()) {
                    throw new IllegalArgumentException("Expected '<x> <y> <z>' after 'at'");
                }
                x = parseInt(tokens.get(idx + 1), "x");
                y = parseInt(tokens.get(idx + 2), "y");
                z = parseInt(tokens.get(idx + 3), "z");
                hasPos = true;
                idx += 4;
            } else if (lower.startsWith("radius=")) {
                radius = parseInt(tok.substring("radius=".length()), "radius");
                idx++;
            } else if (lower.equals("acquire") || lower.equals("gather")) {
                acquire = true;
                idx++;
            } else {
                current.add(tok);
                idx++;
            }
        }
        segments.add(current);

        List<BrewOrder> orders = new ArrayList<>();
        for (List<String> seg : segments) {
            orders.add(parseSegment(seg));
        }
        BrewJob job = BrewJob.of(orders);
        return new ParsedCommand(Action.START, new BrewRequest(job, hasPos, x, y, z, radius, acquire));
    }

    private static BrewOrder parseSegment(List<String> seg) {
        int count = BrewRequest.DEFAULT_BATCH_COUNT;
        boolean countSet = false;
        boolean absolute = false;
        List<String> words = new ArrayList<>();
        for (String tok : seg) {
            String lower = tok.toLowerCase(Locale.ROOT);
            Matcher cx = COUNT_X.matcher(lower);
            Matcher tot = TOTAL.matcher(lower);
            Matcher ce = COUNT_EQ.matcher(lower);
            Integer n = null;
            boolean abs = false;
            if (isInteger(lower)) {
                n = parseInt(lower, "count");
            } else if (cx.matches()) {
                n = parseInt(cx.group(1) != null ? cx.group(1) : cx.group(2), "count");
            } else if (ce.matches()) {
                n = parseInt(ce.group(1), "count");
            } else if (tot.matches()) {
                n = parseInt(tot.group(1), "total");
                abs = true;
            }
            if (n == null) {
                words.add(tok);
                continue;
            }
            if (countSet) {
                throw new BrewValidationException(Code.BAD_COUNT,
                        "Two counts in one potion ('" + String.join(" ", seg) + "'); give one number per potion");
            }
            if (n <= 0) {
                throw new BrewValidationException(Code.BAD_COUNT, "Potion count must be >= 1, got " + n);
            }
            count = n;
            countSet = true;
            absolute = abs;
        }
        if (words.isEmpty()) {
            throw new BrewValidationException(Code.EMPTY_REQUEST, "Missing potion name. " + usage());
        }
        return new BrewOrder(PotionSpecParser.parse(words), count, absolute);
    }

    private static boolean isInteger(String s) {
        if (s == null || s.isEmpty()) return false;
        int start = (s.charAt(0) == '-' || s.charAt(0) == '+') ? 1 : 0;
        if (start >= s.length()) return false;
        for (int i = start; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private static int parseInt(String raw, String field) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + field + ": '" + raw + "'", e);
        }
    }

    public static String usage() {
        return "Usage: @brew <potion> [count] [+ <potion> [count] ...] [at <x> <y> <z>] [radius=<r>] [acquire] | @brew status | @brew stop"
                + "  (e.g. @brew splash healing II 3 + extended fire_resistance 3)";
    }
}

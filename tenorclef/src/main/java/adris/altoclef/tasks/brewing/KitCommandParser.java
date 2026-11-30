package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parser for {@code @potionkit}:
 * <pre>
 *   @potionkit add &lt;potion&gt; below=&lt;n&gt; target=&lt;m&gt;   configure a potion (restock when fewer than n, up to m)
 *   @potionkit remove &lt;potion&gt;
 *   @potionkit list | clear | check | status | stop
 *   @potionkit stock [at &lt;x&gt; &lt;y&gt; &lt;z&gt;] [radius=&lt;r&gt;] [acquire]  brew the missing batch now (acquire: fetch what the chests lack)
 *   @potionkit watch [interval=&lt;seconds&gt;] [at ...]      keep checking and restock whenever a threshold is crossed
 * </pre>
 */
public final class KitCommandParser {

    public enum Action {
        ADD, REMOVE, LIST, CLEAR, CHECK, STOCK, WATCH, STATUS, STOP
    }

    public record Parsed(Action action,
                         PotionSpec spec,
                         int below,
                         int target,
                         boolean hasPos,
                         int x,
                         int y,
                         int z,
                         int radius,
                         int intervalSeconds,
                         boolean acquire) {
    }

    public static final int DEFAULT_INTERVAL_SECONDS = 15;

    private KitCommandParser() {
    }

    public static Parsed parse(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new IllegalArgumentException(usage());
        }
        String first = tokens.get(0).trim().toLowerCase(Locale.ROOT);
        Action action = switch (first) {
            case "add", "set" -> Action.ADD;
            case "remove", "rm", "delete" -> Action.REMOVE;
            case "list", "show" -> Action.LIST;
            case "clear" -> Action.CLEAR;
            case "check", "report" -> Action.CHECK;
            case "stock", "restock", "now" -> Action.STOCK;
            case "watch", "auto" -> Action.WATCH;
            case "status" -> Action.STATUS;
            case "stop", "cancel" -> Action.STOP;
            default -> throw new IllegalArgumentException("Unknown @potionkit subcommand '" + first + "'. " + usage());
        };

        boolean hasPos = false;
        int x = 0, y = 0, z = 0;
        int radius = BrewRequest.DEFAULT_SUPPLY_RADIUS;
        int below = -1;
        int target = -1;
        int interval = DEFAULT_INTERVAL_SECONDS;
        boolean acquire = false;
        List<String> words = new ArrayList<>();

        for (int i = 1; i < tokens.size(); i++) {
            String tok = tokens.get(i).trim();
            String lower = tok.toLowerCase(Locale.ROOT);
            if (lower.equals("at")) {
                if (i + 3 >= tokens.size()) {
                    throw new IllegalArgumentException("Expected '<x> <y> <z>' after 'at'");
                }
                x = parseInt(tokens.get(i + 1), "x");
                y = parseInt(tokens.get(i + 2), "y");
                z = parseInt(tokens.get(i + 3), "z");
                hasPos = true;
                i += 3;
            } else if (lower.startsWith("radius=")) {
                radius = parseInt(tok.substring("radius=".length()), "radius");
            } else if ((lower.equals("acquire") || lower.equals("gather")) && (action == Action.STOCK || action == Action.WATCH)) {
                acquire = true;
            } else if (lower.startsWith("interval=")) {
                interval = parseInt(tok.substring("interval=".length()), "interval");
            } else if (lower.startsWith("below=") || lower.startsWith("trigger=")) {
                below = parseInt(tok.substring(tok.indexOf('=') + 1), "below");
            } else if (lower.startsWith("target=") || lower.startsWith("count=")) {
                target = parseInt(tok.substring(tok.indexOf('=') + 1), "target");
            } else if ((lower.equals("below") || lower.equals("target")) && i + 1 < tokens.size()
                    && tokens.get(i + 1).trim().matches("\\d+")) {
                int n = parseInt(tokens.get(i + 1), lower);
                if (lower.equals("below")) below = n; else target = n;
                i++;
            } else {
                words.add(tok);
            }
        }
        if (radius < 1 || radius > 32) {
            throw new IllegalArgumentException("radius must be between 1 and 32, got " + radius);
        }
        if (interval < 1) {
            throw new IllegalArgumentException("interval must be >= 1 second, got " + interval);
        }

        PotionSpec spec = null;
        switch (action) {
            case ADD -> {
                if (words.isEmpty()) {
                    throw new BrewValidationException(Code.EMPTY_REQUEST, "Missing potion. " + usage());
                }
                spec = PotionSpecParser.parse(words);
                if (target < 0) {
                    throw new BrewValidationException(Code.BAD_COUNT, "Missing target=<n>: how many " + spec.displayName() + " to carry. " + usage());
                }
                if (below < 0) {
                    below = target;
                }
            }
            case REMOVE -> {
                if (words.isEmpty()) {
                    throw new BrewValidationException(Code.EMPTY_REQUEST, "Missing potion to remove. " + usage());
                }
                spec = PotionSpecParser.parse(words);
            }
            default -> {
                if (!words.isEmpty()) {
                    throw new IllegalArgumentException("Unexpected argument '" + String.join(" ", words) + "'. " + usage());
                }
            }
        }
        return new Parsed(action, spec, below, target, hasPos, x, y, z, radius, interval, acquire);
    }

    private static int parseInt(String raw, String field) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + field + ": '" + raw + "'", e);
        }
    }

    public static String usage() {
        return "Usage: @potionkit add <potion> target=<n> [below=<n>] | remove <potion> | list | clear | check | "
                + "stock [at <x> <y> <z>] [radius=<r>] [acquire] | watch [interval=<s>] [acquire] | status | stop"
                + "  (e.g. @potionkit add splash healing II below=3 target=6)";
    }
}

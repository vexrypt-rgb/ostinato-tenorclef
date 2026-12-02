package adris.altoclef.tasks.husbandry;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java parser for the {@code @ranch} player command.
 * <p>
 * Supported forms:
 * <ul>
 *     <li>{@code @ranch add <species> <cap> [floor <n>] [lead <k> | tempt <k>] [nocull] [name <id>] [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @ranch lead <species> <count> [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @ranch maintain <species> <cap> [floor <n>] [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @ranch start [interval <seconds>] [chest <x> <y> <z>]}</li>
 *     <li>{@code @ranch cycle}</li>
 *     <li>{@code @ranch status}</li>
 *     <li>{@code @ranch stop}</li>
 *     <li>{@code @ranch clear}</li>
 * </ul>
 */
public final class RanchCommandParser {

    public enum Action {
        ADD_PEN,
        START,
        CYCLE,
        STATUS,
        STOP,
        CLEAR,
        ONE_SHOT_LEAD
    }

    public record PenSpec(String name,
                          AnimalSpecies species,
                          int targetAdults,
                          int minFloor,
                          int cullCap,
                          boolean cullEnabled,
                          int leadCount,
                          HusbandryRequest.TransportMode transportMode,
                          boolean hasSeed,
                          int seedX, int seedY, int seedZ,
                          boolean hasBox,
                          int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    }

    public record StartSpec(int intervalSec, boolean hasChest, int chestX, int chestY, int chestZ) {
    }

    public record ParsedCommand(Action action, PenSpec penSpec, StartSpec startSpec) {
    }

    private RanchCommandParser() {
    }

    public static ParsedCommand parseTokens(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new IllegalArgumentException(usage());
        }
        String sub = tokens.get(0).trim().toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "status" -> new ParsedCommand(Action.STATUS, null, null);
            case "stop", "cancel" -> new ParsedCommand(Action.STOP, null, null);
            case "clear", "reset" -> new ParsedCommand(Action.CLEAR, null, null);
            case "cycle", "once" -> new ParsedCommand(Action.CYCLE, null, null);
            case "start", "run" -> new ParsedCommand(Action.START, null, parseStart(tokens, 1));
            case "add", "maintain" -> new ParsedCommand(Action.ADD_PEN, parsePen(tokens, 1, true, false), null);
            case "lead" -> new ParsedCommand(Action.ONE_SHOT_LEAD, parsePen(tokens, 1, false, true), null);
            default -> throw new IllegalArgumentException("Unknown @ranch subcommand '" + tokens.get(0) + "'. " + usage());
        };
    }

    private static StartSpec parseStart(List<String> tokens, int idx) {
        int intervalSec = 60;
        boolean hasChest = false;
        int cx = 0, cy = 0, cz = 0;
        while (idx < tokens.size()) {
            String tok = tokens.get(idx).trim().toLowerCase(Locale.ROOT);
            if (tok.equals("interval")) {
                if (idx + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("'interval' requires seconds (5..3600)");
                }
                intervalSec = parseInt(tokens.get(idx + 1), "interval");
                if (intervalSec < 5 || intervalSec > 3600) {
                    throw new IllegalArgumentException("interval must be 5..3600 seconds, got " + intervalSec);
                }
                idx += 2;
            } else if (tok.equals("chest")) {
                if (idx + 3 >= tokens.size()) {
                    throw new IllegalArgumentException("'chest' requires 3 coordinates: chest <x> <y> <z>");
                }
                cx = parseInt(tokens.get(idx + 1), "chestX");
                cy = parseInt(tokens.get(idx + 2), "chestY");
                cz = parseInt(tokens.get(idx + 3), "chestZ");
                hasChest = true;
                idx += 4;
            } else {
                throw new IllegalArgumentException("Unexpected argument '" + tokens.get(idx) + "' for @ranch start. " + usage());
            }
        }
        return new StartSpec(intervalSec, hasChest, cx, cy, cz);
    }

    private static PenSpec parsePen(List<String> tokens, int idx, boolean defaultCull, boolean leadOnly) {
        if (idx >= tokens.size()) {
            throw new IllegalArgumentException("Missing species. " + usage());
        }
        AnimalSpecies species = AnimalSpecies.parse(tokens.get(idx));
        if (species == null) {
            throw new IllegalArgumentException(
                    "Unsupported species '" + tokens.get(idx) + "' (supported: " + AnimalSpecies.supportedNames() + ")");
        }
        idx++;
        if (idx >= tokens.size()) {
            throw new IllegalArgumentException("Missing count. " + usage());
        }
        int count = parsePositiveInt(tokens.get(idx++), leadOnly ? "lead count" : "target cap");
        if (!leadOnly && count < HusbandryRequest.MIN_BREEDING_STOCK) {
            throw new IllegalArgumentException(
                    "target cap must be >= " + HusbandryRequest.MIN_BREEDING_STOCK + ", got " + count);
        }

        String name = null;
        int floor = Math.max(HusbandryRequest.MIN_BREEDING_STOCK, count);
        boolean cullEnabled = defaultCull;
        int leadCount = leadOnly ? count : 0;
        HusbandryRequest.TransportMode transportMode = leadOnly
                ? HusbandryRequest.TransportMode.LEAD_ONLY
                : HusbandryRequest.TransportMode.NONE;
        boolean hasSeed = false;
        int sx = 0, sy = 0, sz = 0;
        boolean hasBox = false;
        int x0 = 0, y0 = 0, z0 = 0, x1 = 0, y1 = 0, z1 = 0;

        while (idx < tokens.size()) {
            String tok = tokens.get(idx).trim().toLowerCase(Locale.ROOT);
            if (tok.equals("floor")) {
                if (idx + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("'floor' requires an integer >= " + HusbandryRequest.MIN_BREEDING_STOCK);
                }
                floor = parseInt(tokens.get(idx + 1), "floor");
                if (floor < HusbandryRequest.MIN_BREEDING_STOCK) {
                    throw new IllegalArgumentException("floor must be >= " + HusbandryRequest.MIN_BREEDING_STOCK + ", got " + floor);
                }
                if (floor > count) {
                    throw new IllegalArgumentException("floor (" + floor + ") cannot exceed cap (" + count + ")");
                }
                idx += 2;
            } else if (tok.equals("lead") || tok.equals("tempt")) {
                if (idx + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("'" + tok + "' requires a positive integer");
                }
                leadCount = parsePositiveInt(tokens.get(idx + 1), tok + " count");
                transportMode = tok.equals("tempt")
                        ? HusbandryRequest.TransportMode.TEMPT_ONLY
                        : HusbandryRequest.TransportMode.LEAD_ONLY;
                idx += 2;
            } else if (tok.equals("nocull")) {
                cullEnabled = false;
                idx++;
            } else if (tok.equals("name") || tok.equals("id")) {
                if (idx + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("'" + tok + "' requires a pen identifier");
                }
                name = tokens.get(idx + 1).trim();
                idx += 2;
            } else if (tok.equals("at")) {
                if (hasBox) {
                    throw new IllegalArgumentException("Cannot specify both 'at' and 'box'");
                }
                if (idx + 3 >= tokens.size()) {
                    throw new IllegalArgumentException("'at' requires 3 integer coordinates");
                }
                sx = parseInt(tokens.get(idx + 1), "seedX");
                sy = parseInt(tokens.get(idx + 2), "seedY");
                sz = parseInt(tokens.get(idx + 3), "seedZ");
                hasSeed = true;
                idx += 4;
            } else if (tok.equals("box")) {
                if (hasSeed) {
                    throw new IllegalArgumentException("Cannot specify both 'at' and 'box'");
                }
                if (idx + 6 >= tokens.size()) {
                    throw new IllegalArgumentException("'box' requires 6 integer coordinates");
                }
                x0 = parseInt(tokens.get(idx + 1), "minX");
                y0 = parseInt(tokens.get(idx + 2), "minY");
                z0 = parseInt(tokens.get(idx + 3), "minZ");
                x1 = parseInt(tokens.get(idx + 4), "maxX");
                y1 = parseInt(tokens.get(idx + 5), "maxY");
                z1 = parseInt(tokens.get(idx + 6), "maxZ");
                hasBox = true;
                idx += 7;
            } else {
                throw new IllegalArgumentException("Unexpected argument '" + tokens.get(idx) + "'. " + usage());
            }
        }

        return new PenSpec(name, species, count, floor, Math.max(floor, count), cullEnabled,
                leadCount, transportMode, hasSeed, sx, sy, sz, hasBox, x0, y0, z0, x1, y1, z1);
    }

    private static int parseInt(String s, String label) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + label + ": '" + s + "'");
        }
    }

    private static int parsePositiveInt(String s, String label) {
        int v = parseInt(s, label);
        if (v < 1) {
            throw new IllegalArgumentException(label + " must be >= 1, got " + v);
        }
        return v;
    }

    public static String usage() {
        return "Usage: @ranch add <species> <cap> [floor <n>] [lead <k>] [at <x> <y> <z> | box ...] "
                + "| @ranch lead <species> <count> [at ...] | @ranch start [interval <sec>] [chest <x> <y> <z>] "
                + "| @ranch cycle | @ranch status | @ranch stop | @ranch clear";
    }
}

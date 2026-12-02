package adris.altoclef.tasks.husbandry;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java parser for the {@code @breed} player command (multi-species, transport, culling, maintain).
 * <p>
 * Supported forms:
 * <ul>
 *     <li>{@code @breed [cows|sheep|pigs|chickens] [to] <targetCount> [at <x> <y> <z> | box ...]}</li>
 *     <li>{@code @breed maintain <species> <cap> [floor <n>] [lead <k>] [at ... | box ...]}</li>
 *     <li>{@code @breed cull <species> <cap> [floor <n>] [at ... | box ...]}</li>
 *     <li>{@code @breed lead <species> <count> [at ... | box ...]}</li>
 *     <li>{@code @breed tempt <species> <count> [at ... | box ...]}</li>
 *     <li>{@code @breed status}</li>
 *     <li>{@code @breed stop}</li>
 * </ul>
 */
public final class HusbandryRequestParser {

    public enum Action {
        START,
        STATUS,
        STOP
    }

    public record ParsedCommand(Action action, HusbandryRequest request) {
    }

    private HusbandryRequestParser() {
    }

    public static ParsedCommand parseTokens(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new IllegalArgumentException(usage());
        }
        String first = tokens.get(0).trim().toLowerCase(Locale.ROOT);
        if (first.equals("status")) {
            return new ParsedCommand(Action.STATUS, null);
        }
        if (first.equals("stop") || first.equals("cancel")) {
            return new ParsedCommand(Action.STOP, null);
        }

        int idx = 0;
        HusbandryRequest.Mode mode = HusbandryRequest.Mode.GROW;
        HusbandryRequest.TransportMode transportMode = HusbandryRequest.TransportMode.NONE;

        if (first.equals("maintain")) {
            mode = HusbandryRequest.Mode.MAINTAIN;
            idx++;
        } else if (first.equals("cull")) {
            mode = HusbandryRequest.Mode.CULL;
            idx++;
        } else if (first.equals("lead")) {
            mode = HusbandryRequest.Mode.TRANSPORT;
            transportMode = HusbandryRequest.TransportMode.LEAD_ONLY;
            idx++;
        } else if (first.equals("tempt")) {
            mode = HusbandryRequest.Mode.TRANSPORT;
            transportMode = HusbandryRequest.TransportMode.TEMPT_ONLY;
            idx++;
        } else if (first.equals("bring")) {
            mode = HusbandryRequest.Mode.TRANSPORT;
            transportMode = HusbandryRequest.TransportMode.LEAD_OR_TEMPT;
            idx++;
        }

        if (idx >= tokens.size()) {
            throw new IllegalArgumentException("Missing species or count. " + usage());
        }

        AnimalSpecies species = AnimalSpecies.COW;
        String nextTok = tokens.get(idx).trim();
        if (!isInteger(nextTok)) {
            species = AnimalSpecies.parse(nextTok);
            if (species == null) {
                throw new IllegalArgumentException(
                        "Unsupported species '" + nextTok + "' (supported: " + AnimalSpecies.supportedNames() + "; " + usage() + ")");
            }
            idx++;
        }

        if (idx < tokens.size() && tokens.get(idx).equalsIgnoreCase("to")) {
            idx++;
        }

        if (idx >= tokens.size()) {
            throw new IllegalArgumentException("Missing target count. " + usage());
        }
        int primaryCount = parsePositiveInt(tokens.get(idx++), "target count");

        int floor = Math.max(HusbandryRequest.MIN_BREEDING_STOCK, primaryCount);
        boolean floorSpecified = false;
        int leadCount = mode == HusbandryRequest.Mode.TRANSPORT ? primaryCount : 0;
        boolean hasSeed = false;
        int seedX = 0, seedY = 0, seedZ = 0;
        boolean hasBox = false;
        int minX = 0, minY = 0, minZ = 0, maxX = 0, maxY = 0, maxZ = 0;

        while (idx < tokens.size()) {
            String tok = tokens.get(idx).trim().toLowerCase(Locale.ROOT);
            if (tok.equals("floor")) {
                if (mode != HusbandryRequest.Mode.MAINTAIN && mode != HusbandryRequest.Mode.CULL) {
                    throw new IllegalArgumentException("'floor' is only valid with maintain or cull");
                }
                if (idx + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("'floor' requires an integer >= " + HusbandryRequest.MIN_BREEDING_STOCK);
                }
                floor = parseInt(tokens.get(idx + 1), "floor");
                if (floor < HusbandryRequest.MIN_BREEDING_STOCK) {
                    throw new IllegalArgumentException(
                            "floor must be >= " + HusbandryRequest.MIN_BREEDING_STOCK + " (minimum breeding stock), got " + floor);
                }
                floorSpecified = true;
                idx += 2;
            } else if (tok.equals("lead") || tok.equals("tempt")) {
                if (mode != HusbandryRequest.Mode.MAINTAIN) {
                    throw new IllegalArgumentException("'" + tok + "' option is only valid with maintain");
                }
                if (idx + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("'" + tok + "' requires a positive integer count");
                }
                leadCount = parsePositiveInt(tokens.get(idx + 1), tok + " count");
                transportMode = tok.equals("tempt")
                        ? HusbandryRequest.TransportMode.TEMPT_ONLY
                        : HusbandryRequest.TransportMode.LEAD_ONLY;
                idx += 2;
            } else if (tok.equals("at")) {
                if (hasBox) {
                    throw new IllegalArgumentException("Cannot specify both 'at' and 'box'");
                }
                if (idx + 3 >= tokens.size()) {
                    throw new IllegalArgumentException("'at' requires 3 integer coordinates: at <x> <y> <z>");
                }
                seedX = parseInt(tokens.get(idx + 1), "seedX");
                seedY = parseInt(tokens.get(idx + 2), "seedY");
                seedZ = parseInt(tokens.get(idx + 3), "seedZ");
                hasSeed = true;
                idx += 4;
            } else if (tok.equals("box")) {
                if (hasSeed) {
                    throw new IllegalArgumentException("Cannot specify both 'at' and 'box'");
                }
                if (idx + 6 >= tokens.size()) {
                    throw new IllegalArgumentException(
                            "'box' requires 6 integer coordinates: box <minX> <minY> <minZ> <maxX> <maxY> <maxZ>");
                }
                minX = parseInt(tokens.get(idx + 1), "minX");
                minY = parseInt(tokens.get(idx + 2), "minY");
                minZ = parseInt(tokens.get(idx + 3), "minZ");
                maxX = parseInt(tokens.get(idx + 4), "maxX");
                maxY = parseInt(tokens.get(idx + 5), "maxY");
                maxZ = parseInt(tokens.get(idx + 6), "maxZ");
                hasBox = true;
                idx += 7;
            } else {
                throw new IllegalArgumentException("Unexpected argument '" + tokens.get(idx) + "'. " + usage());
            }
        }

        if ((mode == HusbandryRequest.Mode.MAINTAIN || mode == HusbandryRequest.Mode.CULL)) {
            if (primaryCount < HusbandryRequest.MIN_BREEDING_STOCK) {
                throw new IllegalArgumentException(
                        "cull/maintain cap must be >= " + HusbandryRequest.MIN_BREEDING_STOCK
                                + " (minimum breeding stock), got " + primaryCount);
            }
            if (floorSpecified && floor > primaryCount) {
                throw new IllegalArgumentException("floor (" + floor + ") cannot exceed cap (" + primaryCount + ")");
            }
        }

        HusbandryRequest req = switch (mode) {
            case GROW -> HusbandryRequest.grow(species, primaryCount);
            case MAINTAIN -> HusbandryRequest.maintain(species, primaryCount, floor, leadCount, transportMode);
            case CULL -> HusbandryRequest.cull(species, primaryCount, floor);
            case TRANSPORT -> HusbandryRequest.transport(species, primaryCount, transportMode);
        };

        if (hasBox) {
            req = req.withBox(minX, minY, minZ, maxX, maxY, maxZ);
        } else if (hasSeed) {
            req = req.withSeedPos(seedX, seedY, seedZ);
        }
        return new ParsedCommand(Action.START, req);
    }

    private static boolean isInteger(String s) {
        if (s == null || s.isEmpty()) return false;
        try {
            Integer.parseInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static int parseInt(String s, String label) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + label + ": '" + s + "'");
        }
    }

    private static int parsePositiveInt(String s, String label) {
        int val = parseInt(s, label);
        if (val < 1) {
            throw new IllegalArgumentException(label + " must be >= 1, got " + val);
        }
        return val;
    }

    public static String usage() {
        return "Usage: @breed [maintain|cull|lead|tempt] [cows|sheep|pigs|chickens] <count> [floor <n>] [at <x> <y> <z> | box ...] | @breed status | @breed stop";
    }
}

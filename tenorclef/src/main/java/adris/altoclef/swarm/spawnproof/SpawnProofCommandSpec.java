package adris.altoclef.swarm.spawnproof;

import java.util.Locale;

/**
 * Pure parser for {@code @swarm spawnproof ...} subcommands.
 * <pre>
 *   @swarm spawnproof                      (use #sel selection)
 *   @swarm spawnproof x1 y1 z1 x2 y2 z2    (explicit 3D selection box)
 *   @swarm spawnproof status [id]
 *   @swarm spawnproof report [id]
 *   @swarm spawnproof stop [id] | cancel [id]
 * </pre>
 */
public final class SpawnProofCommandSpec {

    public enum Action { START, STATUS, REPORT, STOP }

    public record Request(Action action, String jobId, SpawnProofBox explicitBox) {
    }

    private SpawnProofCommandSpec() {
    }

    public static Request parse(String[] tokens) {
        // tokens[0] is "spawnproof"
        if (tokens == null || tokens.length <= 1) {
            return new Request(Action.START, null, null);
        }
        String sub = tokens[1].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> {
                return new Request(Action.STATUS, tokens.length >= 3 ? tokens[2] : null, null);
            }
            case "report" -> {
                return new Request(Action.REPORT, tokens.length >= 3 ? tokens[2] : null, null);
            }
            case "stop", "cancel" -> {
                return new Request(Action.STOP, tokens.length >= 3 ? tokens[2] : null, null);
            }
            case "start", "light", "run" -> {
                if (tokens.length == 2) {
                    return new Request(Action.START, null, null);
                }
                if (tokens.length == 8) {
                    return new Request(Action.START, null, parseBox(tokens, 2));
                }
                throw new IllegalArgumentException(usage());
            }
            default -> {
                if (tokens.length == 7) {
                    return new Request(Action.START, null, parseBox(tokens, 1));
                }
                throw new IllegalArgumentException(usage());
            }
        }
    }

    private static SpawnProofBox parseBox(String[] tokens, int offset) {
        try {
            int x1 = Integer.parseInt(tokens[offset]);
            int y1 = Integer.parseInt(tokens[offset + 1]);
            int z1 = Integer.parseInt(tokens[offset + 2]);
            int x2 = Integer.parseInt(tokens[offset + 3]);
            int y2 = Integer.parseInt(tokens[offset + 4]);
            int z2 = Integer.parseInt(tokens[offset + 5]);
            return SpawnProofBox.of(x1, y1, z1, x2, y2, z2);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid coordinates; " + usage());
        }
    }

    public static String usage() {
        return "Usage: @swarm spawnproof [x1 y1 z1 x2 y2 z2] | status [id] | report [id] | stop [id]";
    }
}

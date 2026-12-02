package adris.altoclef.swarm.survey;

import java.util.Locale;

/**
 * Parses the player's {@code @swarm survey ...} words. Pure text in, request out, so the entry point is testable.
 * <pre>
 *   survey                                survey the area marked with Baritone's selection
 *   survey x1 z1 x2 z2                    survey the area between two block corners
 *   survey corridor [x1 z1 x2 z2 [hw]]    priority frontier survey along a planned corridor
 *   survey mode central|bidding           select central Scheduler (default) or bounded distributed bidding
 *   survey status [id]                    exact progress: observed / claimed / unknown / unreachable
 *   survey stop [id]                      call off the survey; what was observed stays observed
 * </pre>
 */
public final class SurveyCommandSpec {
    public enum Action { START, STATUS, STOP, CORRIDOR, MODE }

    /** @param corners {x1, z1, x2, z2} in blocks, or null to use the marked selection */
    public record Request(Action action, int[] corners, String surveyId, int halfWidth, String mode) {
        public Request(Action action, int[] corners, String surveyId) {
            this(action, corners, surveyId, 8, null);
        }
    }

    public static final String USAGE = "@swarm survey [x1 z1 x2 z2] | corridor [x1 z1 x2 z2 [hw]] | mode central|bidding | status [id] | stop [id]";

    private SurveyCommandSpec() {}

    /** @param words the tokens of the command; words[0] is "survey" */
    public static Request parse(String[] words) {
        if (words.length == 0 || !"survey".equalsIgnoreCase(words[0])) throw new IllegalArgumentException(USAGE);
        if (words.length == 1) return new Request(Action.START, null, null);
        String w1 = words[1].toLowerCase(Locale.ROOT);
        if (w1.equals("status") || w1.equals("stop")) {
            if (words.length > 3) throw new IllegalArgumentException(USAGE);
            String id = words.length == 3 ? words[2] : null;
            return new Request(w1.equals("status") ? Action.STATUS : Action.STOP, null, id);
        }
        if (w1.equals("mode")) {
            if (words.length != 3) throw new IllegalArgumentException(USAGE);
            String m = words[2].toLowerCase(Locale.ROOT);
            if (!m.equals("central") && !m.equals("bidding")) {
                throw new IllegalArgumentException("unknown survey mode '" + words[2] + "' (expected central or bidding)");
            }
            return new Request(Action.MODE, null, null, 0, m);
        }
        if (w1.equals("corridor")) {
            if (words.length == 2) return new Request(Action.CORRIDOR, null, null, 8, null);
            if (words.length != 6 && words.length != 7) throw new IllegalArgumentException(USAGE);
            int[] c = parseFourCoords(words, 2);
            int hw = 8;
            if (words.length == 7) {
                try {
                    hw = Math.max(0, Integer.parseInt(words[6]));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("not a corridor half-width: " + words[6] + " (" + USAGE + ")");
                }
            }
            return new Request(Action.CORRIDOR, c, null, hw, null);
        }
        if (words.length != 5) throw new IllegalArgumentException(USAGE);
        return new Request(Action.START, parseFourCoords(words, 1), null);
    }

    private static int[] parseFourCoords(String[] words, int offset) {
        int[] c = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                c[i] = Integer.parseInt(words[offset + i]);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("not a block coordinate: " + words[offset + i] + " (" + USAGE + ")");
            }
        }
        return c;
    }
}

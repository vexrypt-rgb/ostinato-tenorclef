package baritone.swarm.rts;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ostinato: Pure JDK ordering and pairing rules between blueprint cells, shared by the bot and the editor.
 * <ul>
 *   <li>{@link #prerequisites}: cells that must stand before a cell can be placed (the support under a repeater,
 *       comparator or door, the block a lever or button is attached to).</li>
 *   <li>{@link #companions}: cells placed together with a cell (the upper half of a door).</li>
 *   <li>{@link #derivedNeighbours}: cells whose state the game uses to compute a cell's neighbour-derived
 *       properties (stair shape, wall / fence / pane connections), so those are read only after the neighbours settle.</li>
 *   <li>{@link #pairProblem}: a door half or double-chest half that cannot exist as written; it is reported as
 *       unresolved instead of being built wrong.</li>
 * </ul>
 */
public final class BlueprintDependencies {

    private BlueprintDependencies() {}

    /** Keys of the cells (present in {@code bp}) that must be in place before {@code c} can be placed. */
    public static Set<Long> prerequisites(Blueprint bp, Blueprint.Cell c) {
        Set<Long> out = new LinkedHashSet<>();
        int[] off = BlockStateSpec.supportOffset(c.block(), c.properties());
        if (off != null) {
            Blueprint.Cell support = bp.at(c.x() + off[0], c.y() + off[1], c.z() + off[2]);
            if (support != null) {
                out.add(Blueprint.cellKey(support.x(), support.y(), support.z()));
            }
        }
        return out;
    }

    /** Cells that are placed together with {@code c} (the upper door half for a lower half); they must match too. */
    public static List<Blueprint.Cell> companions(Blueprint bp, Blueprint.Cell c) {
        List<Blueprint.Cell> out = new ArrayList<>();
        if (BlockStateSpec.isDoorLower(c.block(), c.properties()) && c.properties().containsKey("half")) {
            Blueprint.Cell upper = bp.at(c.x(), c.y() + 1, c.z());
            if (upper != null && upper.block().equals(c.block())
                    && BlockStateSpec.isDoorUpper(upper.block(), upper.properties())) {
                out.add(upper);
            }
        }
        return out;
    }

    /**
     * The cell {@code c} is built through: the lower half for an upper door half whose lower half is in {@code bp},
     * otherwise {@code c} itself.
     */
    public static Blueprint.Cell anchor(Blueprint bp, Blueprint.Cell c) {
        if (BlockStateSpec.isDoorUpper(c.block(), c.properties())) {
            Blueprint.Cell lower = bp.at(c.x(), c.y() - 1, c.z());
            if (lower != null && lower.block().equals(c.block())
                    && BlockStateSpec.isDoorLower(lower.block(), lower.properties())) {
                return lower;
            }
        }
        return c;
    }

    /** True when {@code c} states a neighbour-derived property, so it waits for its neighbours before it is judged. */
    public static boolean hasDerived(Blueprint.Cell c) {
        return !BlockStateSpec.propsOfKind(c.block(), c.properties(), BlockStateSpec.PropKind.DERIVED).isEmpty();
    }

    /** Keys of the six face neighbours of {@code c} that are cells of {@code bp}, when {@code c} states derived properties. */
    public static List<Long> derivedNeighbours(Blueprint bp, Blueprint.Cell c) {
        List<Long> out = new ArrayList<>();
        if (!hasDerived(c)) {
            return out;
        }
        int[][] d = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] o : d) {
            Blueprint.Cell n = bp.at(c.x() + o[0], c.y() + o[1], c.z() + o[2]);
            if (n != null) {
                out.add(Blueprint.cellKey(n.x(), n.y(), n.z()));
            }
        }
        return out;
    }

    /** Why {@code c} cannot exist as written together with the rest of {@code bp}, or null when it can. */
    public static String pairProblem(Blueprint bp, Blueprint.Cell c) {
        Map<String, String> p = c.properties();
        if (BlockStateSpec.isDoorUpper(c.block(), p)) {
            Blueprint.Cell lower = bp.at(c.x(), c.y() - 1, c.z());
            if (lower == null || !lower.block().equals(c.block())
                    || !"lower".equals(lower.properties().get("half"))) {
                return "upper door half at " + c.x() + "," + c.y() + "," + c.z()
                        + " has no lower half (half=lower) below it in the blueprint";
            }
            for (String k : new String[]{"facing", "hinge", "open"}) {
                String a = p.get(k), b = lower.properties().get(k);
                if (a != null && b != null && !a.equals(b)) {
                    return "door halves disagree on " + k + " (" + b + " below, " + a + " above)";
                }
            }
            return null;
        }
        int[] off = BlockStateSpec.chestPartnerOffset(c.block(), p);
        if (off != null) {
            Blueprint.Cell other = bp.at(c.x() + off[0], c.y() + off[1], c.z() + off[2]);
            String wantType = BlockStateSpec.chestPartnerType(p.get("type"));
            if (other == null || !other.block().equals(c.block())
                    || !wantType.equals(other.properties().get("type"))
                    || !p.get("facing").equals(other.properties().get("facing"))) {
                return "double chest half (type=" + p.get("type") + ") has no matching " + wantType
                        + " half facing " + p.get("facing") + " at "
                        + (c.x() + off[0]) + "," + (c.y() + off[1]) + "," + (c.z() + off[2]);
            }
        }
        return null;
    }
}

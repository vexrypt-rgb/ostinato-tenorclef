package baritone.swarm.rts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Ostinato: Pure JDK block-state specification parser, validator, and comparator shared by {@code center-app}
 * and the bot. Legacy name-only specs (no {@code [...]}) have empty properties and match by block type only.
 *
 * <p>Every explicit property of a supported block family has a {@link PropKind}, which says what the bot may do
 * about it as an ordinary player:
 * <ul>
 *   <li>{@link PropKind#PLACEMENT}: fixed when the block is placed (log axis, slab type, facing, half, hinge,
 *       lever face). A mismatch is repaired by breaking and re-placing with the right aim.</li>
 *   <li>{@link PropKind#ADJUST}: changed after placement with a plain right-click (repeater delay, comparator mode,
 *       door / trapdoor / gate {@code open}).</li>
 *   <li>{@link PropKind#DERIVED}: computed by the game from the neighbours (stair shape, wall / fence / pane
 *       connections, gate {@code in_wall}, double-chest {@code type}). Compared, never placed directly; it settles when the neighbours match.</li>
 *   <li>{@link PropKind#DYNAMIC}: runtime state driven by redstone or use ({@code powered}, {@code lit},
 *       {@code triggered}, {@code extended}, {@code locked}, {@code enabled}, barrel {@code open}). Preserved in files
 *       but never compared and never repaired, so a running circuit cannot start a repair loop.</li>
 * </ul>
 * Supported families: logs / pillars, slabs, stairs (straight and corner), doors, trapdoors, fence gates, chests
 * (single and double), barrels, furnaces, hoppers, dispensers / droppers, pistons, observers, repeaters, comparators,
 * levers, buttons, walls, fences and panes / bars. Waterlogged blocks are unsupported (dry only). Any other explicit
 * property, value or block family is preserved on import/save/reload and explicitly reported as unsupported so the
 * editor and bot never silently ignore it or mark it complete.
 */
public final class BlockStateSpec {

    public static final Set<String> VALID_AXES = Set.of("x", "y", "z");
    public static final Set<String> VALID_SLAB_HALVES = Set.of("bottom", "top");
    public static final Set<String> VALID_FACINGS = Set.of("north", "south", "east", "west");
    public static final Set<String> VALID_STAIR_HALVES = Set.of("bottom", "top");

    private static final Set<String> EXTRA_PILLAR_BLOCKS = Set.of(
            "bamboo_block", "stripped_bamboo_block",
            "basalt", "polished_basalt",
            "quartz_pillar", "purpur_pillar",
            "bone_block", "hay_block",
            "ochre_froglight", "verdant_froglight", "pearlescent_froglight",
            "deepslate", "muddy_mangrove_roots", "creaking_heart"
    );

    /** What the bot can do about one block-state property. */
    public enum PropKind {
        PLACEMENT,
        ADJUST,
        DERIVED,
        DYNAMIC
    }

    /** What an observed block still needs to match an expected cell, least invasive first (so ordinal = severity). */
    public enum Need {
        /** Matches (dynamic properties are ignored). */
        NONE,
        /** Only neighbour-derived properties differ: wait for the neighbours, never place. */
        DERIVED,
        /** Right block and placement, wrong adjustable property: right-click it. */
        ADJUST,
        /** Wrong block or a wrong placement property: break and place again. */
        PLACE
    }

    /** Block families with explicit-state support. */
    public enum Family {
        PILLAR, SLAB, STAIRS, DOOR, TRAPDOOR, FENCE_GATE, CHEST, BARREL, FURNACE, HOPPER, DISPENSER, PISTON,
        OBSERVER, REPEATER, COMPARATOR, LEVER, BUTTON, WALL, FENCE, PANE
    }

    private record PropDef(PropKind kind, Set<String> values) {}

    private static final Set<String> HORIZONTAL = Set.of("north", "south", "east", "west");
    private static final Set<String> SIX = Set.of("down", "up", "north", "south", "east", "west");
    private static final Set<String> HOPPER_FACING = Set.of("down", "north", "south", "east", "west");
    private static final Set<String> BOOL = Set.of("true", "false");
    private static final Set<String> DRY = Set.of("false");
    private static final Set<String> WALL_SIDE = Set.of("none", "low", "tall");

    private static final Map<Family, Map<String, PropDef>> MODEL = new EnumMap<>(Family.class);

    private static void def(Family f, String name, PropKind kind, Set<String> values) {
        MODEL.computeIfAbsent(f, k -> new LinkedHashMap<>()).put(name, new PropDef(kind, values));
    }

    static {
        def(Family.PILLAR, "axis", PropKind.PLACEMENT, VALID_AXES);

        def(Family.SLAB, "type", PropKind.PLACEMENT, VALID_SLAB_HALVES);
        def(Family.SLAB, "waterlogged", PropKind.PLACEMENT, DRY);

        def(Family.STAIRS, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.STAIRS, "half", PropKind.PLACEMENT, VALID_STAIR_HALVES);
        def(Family.STAIRS, "shape", PropKind.DERIVED,
                Set.of("straight", "inner_left", "inner_right", "outer_left", "outer_right"));
        def(Family.STAIRS, "waterlogged", PropKind.PLACEMENT, DRY);

        def(Family.DOOR, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.DOOR, "half", PropKind.PLACEMENT, Set.of("lower", "upper"));
        def(Family.DOOR, "hinge", PropKind.PLACEMENT, Set.of("left", "right"));
        def(Family.DOOR, "open", PropKind.ADJUST, BOOL);
        def(Family.DOOR, "powered", PropKind.DYNAMIC, BOOL);

        def(Family.TRAPDOOR, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.TRAPDOOR, "half", PropKind.PLACEMENT, VALID_STAIR_HALVES);
        def(Family.TRAPDOOR, "open", PropKind.ADJUST, BOOL);
        def(Family.TRAPDOOR, "powered", PropKind.DYNAMIC, BOOL);
        def(Family.TRAPDOOR, "waterlogged", PropKind.PLACEMENT, DRY);

        def(Family.FENCE_GATE, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.FENCE_GATE, "open", PropKind.ADJUST, BOOL);
        def(Family.FENCE_GATE, "in_wall", PropKind.DERIVED, BOOL);
        def(Family.FENCE_GATE, "powered", PropKind.DYNAMIC, BOOL);

        def(Family.CHEST, "facing", PropKind.PLACEMENT, HORIZONTAL);
        // merging into a double chest is decided by the neighbouring chest when the second half is placed
        def(Family.CHEST, "type", PropKind.DERIVED, Set.of("single", "left", "right"));
        def(Family.CHEST, "waterlogged", PropKind.PLACEMENT, DRY);

        def(Family.BARREL, "facing", PropKind.PLACEMENT, SIX);
        def(Family.BARREL, "open", PropKind.DYNAMIC, BOOL);

        def(Family.FURNACE, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.FURNACE, "lit", PropKind.DYNAMIC, BOOL);

        def(Family.HOPPER, "facing", PropKind.PLACEMENT, HOPPER_FACING);
        def(Family.HOPPER, "enabled", PropKind.DYNAMIC, BOOL);

        def(Family.DISPENSER, "facing", PropKind.PLACEMENT, SIX);
        def(Family.DISPENSER, "triggered", PropKind.DYNAMIC, BOOL);

        def(Family.PISTON, "facing", PropKind.PLACEMENT, SIX);
        def(Family.PISTON, "extended", PropKind.DYNAMIC, BOOL);

        def(Family.OBSERVER, "facing", PropKind.PLACEMENT, SIX);
        def(Family.OBSERVER, "powered", PropKind.DYNAMIC, BOOL);

        def(Family.REPEATER, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.REPEATER, "delay", PropKind.ADJUST, Set.of("1", "2", "3", "4"));
        def(Family.REPEATER, "locked", PropKind.DYNAMIC, BOOL);
        def(Family.REPEATER, "powered", PropKind.DYNAMIC, BOOL);

        def(Family.COMPARATOR, "facing", PropKind.PLACEMENT, HORIZONTAL);
        def(Family.COMPARATOR, "mode", PropKind.ADJUST, Set.of("compare", "subtract"));
        def(Family.COMPARATOR, "powered", PropKind.DYNAMIC, BOOL);

        for (Family f : new Family[]{Family.LEVER, Family.BUTTON}) {
            def(f, "face", PropKind.PLACEMENT, Set.of("floor", "wall", "ceiling"));
            def(f, "facing", PropKind.PLACEMENT, HORIZONTAL);
            def(f, "powered", PropKind.DYNAMIC, BOOL);
        }

        def(Family.WALL, "up", PropKind.DERIVED, BOOL);
        for (String side : new String[]{"north", "east", "south", "west"}) {
            def(Family.WALL, side, PropKind.DERIVED, WALL_SIDE);
            def(Family.FENCE, side, PropKind.DERIVED, BOOL);
            def(Family.PANE, side, PropKind.DERIVED, BOOL);
        }
        def(Family.WALL, "waterlogged", PropKind.PLACEMENT, DRY);
        def(Family.FENCE, "waterlogged", PropKind.PLACEMENT, DRY);
        def(Family.PANE, "waterlogged", PropKind.PLACEMENT, DRY);
    }

    public record Parsed(String block, Map<String, String> properties) {
        public Parsed {
            block = validateBlockId(block);
            properties = normalizeProperties(properties);
        }

        public boolean hasExplicitProperties() {
            return !properties.isEmpty();
        }

        public String spec() {
            return format(block, properties);
        }
    }

    private BlockStateSpec() {}

    /** Parses {@code cobblestone}, {@code minecraft:oak_log[axis=x]}, or {@code oak_stairs[facing=east,half=top]}. */
    public static Parsed parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("unknown block");
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("unknown block");
        }
        int open = trimmed.indexOf('[');
        String head;
        Map<String, String> props;
        if (open >= 0) {
            if (!trimmed.endsWith("]") || trimmed.indexOf('[', open + 1) >= 0) {
                throw new IllegalArgumentException("bad block state " + raw);
            }
            head = trimmed.substring(0, open);
            String body = trimmed.substring(open + 1, trimmed.length() - 1);
            props = parseProperties(body, raw);
        } else {
            if (trimmed.indexOf(']') >= 0) {
                throw new IllegalArgumentException("bad block state " + raw);
            }
            head = trimmed;
            props = Map.of();
        }
        String id = stripNamespace(head);
        return new Parsed(id, props);
    }

    public static Parsed of(String block, Map<String, String> properties) {
        Parsed base = parse(block);
        if (properties == null || properties.isEmpty()) {
            return base;
        }
        Map<String, String> merged = new TreeMap<>(base.properties());
        for (Map.Entry<String, String> e : properties.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                throw new IllegalArgumentException("null block property on " + block);
            }
            String k = validateToken(e.getKey().trim().toLowerCase(Locale.ROOT), "property key");
            String v = validateToken(e.getValue().trim().toLowerCase(Locale.ROOT), "property value");
            merged.put(k, v);
        }
        return new Parsed(base.block(), merged);
    }

    /** Formats a canonical block spec without spaces: {@code oak_log} or {@code oak_stairs[facing=east,half=top]}. */
    public static String format(String block, Map<String, String> properties) {
        String id = validateBlockId(block);
        if (properties == null || properties.isEmpty()) {
            return id;
        }
        Map<String, String> sorted = properties instanceof TreeMap ? properties : new TreeMap<>(properties);
        StringBuilder sb = new StringBuilder(id).append('[');
        boolean first = true;
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.append(']').toString();
    }

    /** Strips {@code minecraft:} (or any namespace) and optional {@code [properties]}. */
    public static String baseBlockId(String raw) {
        if (raw == null) {
            return "";
        }
        String id = raw.trim().toLowerCase(Locale.ROOT);
        int bracket = id.indexOf('[');
        if (bracket >= 0) {
            id = id.substring(0, bracket);
        }
        return stripNamespace(id);
    }

    public static boolean isPillarBlock(String block) {
        if (block == null) {
            return false;
        }
        return block.endsWith("_log") || block.endsWith("_wood")
                || block.endsWith("_stem") || block.endsWith("_hyphae")
                || EXTRA_PILLAR_BLOCKS.contains(block);
    }

    public static boolean isSlabBlock(String block) {
        return block != null && block.endsWith("_slab");
    }

    public static boolean isStairBlock(String block) {
        return block != null && block.endsWith("_stairs");
    }

    // ---- block families and property kinds --------------------------------------------------------------------

    /** The explicit-state family of {@code block}, or null when it has none (its explicit state is unsupported). */
    public static Family familyOf(String block) {
        String id = baseBlockId(block);
        if (id.isEmpty()) {
            return null;
        }
        if (isPillarBlock(id)) return Family.PILLAR;
        if (isSlabBlock(id)) return Family.SLAB;
        if (isStairBlock(id)) return Family.STAIRS;
        if (id.endsWith("_trapdoor")) return Family.TRAPDOOR;
        if (id.endsWith("_door")) return Family.DOOR;
        if (id.endsWith("_fence_gate")) return Family.FENCE_GATE;
        if (id.endsWith("_fence")) return Family.FENCE;
        if (id.endsWith("_wall")) return Family.WALL;
        if (id.endsWith("glass_pane") || id.equals("iron_bars") || id.endsWith("_bars")) return Family.PANE;
        if (id.equals("chest") || id.endsWith("_chest")) return Family.CHEST;
        if (id.equals("barrel")) return Family.BARREL;
        if (id.equals("furnace") || id.equals("blast_furnace") || id.equals("smoker")) return Family.FURNACE;
        if (id.equals("hopper")) return Family.HOPPER;
        if (id.equals("dispenser") || id.equals("dropper")) return Family.DISPENSER;
        if (id.equals("piston") || id.equals("sticky_piston")) return Family.PISTON;
        if (id.equals("observer")) return Family.OBSERVER;
        if (id.equals("repeater")) return Family.REPEATER;
        if (id.equals("comparator")) return Family.COMPARATOR;
        if (id.equals("lever")) return Family.LEVER;
        if (id.equals("stone_button") || id.equals("polished_blackstone_button") || id.endsWith("_button")) return Family.BUTTON;
        return null;
    }

    /** True when {@code block} has an explicit-state family (so its explicit properties can be supported). */
    public static boolean hasFamily(String block) {
        return familyOf(block) != null;
    }

    /**
     * Kind of {@code property} on {@code block}, or null when the block family does not model it. Iron doors and
     * trapdoors cannot be opened by hand, so their {@code open} is redstone-driven runtime state.
     */
    public static PropKind kindOf(String block, String property) {
        Family f = familyOf(block);
        if (f == null || property == null) {
            return null;
        }
        PropDef d = MODEL.get(f).get(property);
        if (d == null) {
            return null;
        }
        if ("open".equals(property) && (f == Family.DOOR || f == Family.TRAPDOOR) && isIronSet(baseBlockId(block))) {
            return PropKind.DYNAMIC;
        }
        return d.kind();
    }

    private static boolean isIronSet(String id) {
        return id.equals("iron_door") || id.equals("iron_trapdoor");
    }

    /**
     * Right-clicks needed to turn the adjustable properties of {@code have} into those of {@code want} (repeater
     * delay cycles 1 to 4 and back, comparator mode and {@code open} toggle). 0 when nothing adjustable differs.
     */
    public static int clicksToAdjust(String block, Map<String, String> have, Map<String, String> want) {
        if (want == null || want.isEmpty()) {
            return 0;
        }
        int clicks = 0;
        for (Map.Entry<String, String> e : want.entrySet()) {
            if (kindOf(block, e.getKey()) != PropKind.ADJUST) {
                continue;
            }
            String now = have == null ? null : have.get(e.getKey());
            if (e.getValue().equals(now)) {
                continue;
            }
            if ("delay".equals(e.getKey())) {
                int from = parseInt(now, 1), to = parseInt(e.getValue(), 1);
                clicks += ((to - from) % 4 + 4) % 4;
            } else {
                clicks += 1;
            }
        }
        return clicks;
    }

    private static int parseInt(String s, int fallback) {
        try {
            return s == null ? fallback : Integer.parseInt(s);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    /** Every property name the family of {@code block} models (for registry-coverage checks), or empty. */
    public static Set<String> modelledProperties(String block) {
        Family f = familyOf(block);
        return f == null ? Set.of() : Collections.unmodifiableSet(MODEL.get(f).keySet());
    }

    /** Allowed values of {@code property} on {@code block}, or empty when not modelled. */
    public static Set<String> allowedValues(String block, String property) {
        Family f = familyOf(block);
        if (f == null || property == null) {
            return Set.of();
        }
        PropDef d = MODEL.get(f).get(property);
        return d == null ? Set.of() : d.values();
    }

    /** The subset of {@code props} of the given kind (sorted). Unmodelled properties are never returned. */
    public static Map<String, String> propsOfKind(String block, Map<String, String> props, PropKind kind) {
        if (props == null || props.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (kindOf(block, e.getKey()) == kind) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return Collections.unmodifiableMap(out);
    }

    /** True when {@code props} carries a dynamic (runtime redstone / use) property that comparison ignores. */
    public static boolean hasDynamicProperties(String block, Map<String, String> props) {
        return !propsOfKind(block, props, PropKind.DYNAMIC).isEmpty();
    }

    // ---- support and pairing geometry (pure, used for ordering and for companion cells) -----------------------

    /** Offset {x,y,z} of the cell {@code block} is attached to or needs underneath it, or null when it needs none. */
    public static int[] supportOffset(String block, Map<String, String> props) {
        Family f = familyOf(block);
        if (f == null) {
            return null;
        }
        switch (f) {
            case REPEATER, COMPARATOR -> {
                return new int[]{0, -1, 0};
            }
            case DOOR -> {
                // the lower half rests on the ground and the upper half on the lower one: both look one cell down
                return new int[]{0, -1, 0};
            }
            case LEVER, BUTTON -> {
                String face = valueOf(props, "face");
                if ("floor".equals(face)) return new int[]{0, -1, 0};
                if ("ceiling".equals(face)) return new int[]{0, 1, 0};
                int[] away = horizontalStep(valueOf(props, "facing"));
                return away == null ? null : new int[]{-away[0], 0, -away[2]};
            }
            default -> {
                return null;
            }
        }
    }

    /** True for the upper half of a door: it is placed together with the lower half, never on its own. */
    public static boolean isDoorUpper(String block, Map<String, String> props) {
        return familyOf(block) == Family.DOOR && "upper".equals(valueOf(props, "half"));
    }

    /** True for the lower half of a door, whose placement also places the upper half. */
    public static boolean isDoorLower(String block, Map<String, String> props) {
        return familyOf(block) == Family.DOOR && !"upper".equals(valueOf(props, "half"));
    }

    /** Offset of the other half of a double chest, or null for a single chest / non-chest. */
    public static int[] chestPartnerOffset(String block, Map<String, String> props) {
        if (familyOf(block) != Family.CHEST) {
            return null;
        }
        String type = valueOf(props, "type");
        String facing = valueOf(props, "facing");
        if (facing == null || type == null || "single".equals(type)) {
            return null;
        }
        // 26.3 ChestBlock.getConnectedDirection: LEFT -> facing.getClockWise(), RIGHT -> facing.getCounterClockWise()
        String partner = "left".equals(type) ? clockWise(facing) : counterClockWise(facing);
        return partner == null ? null : horizontalStep(partner);
    }

    /** The {@code type} the other half of a double chest must have. */
    public static String chestPartnerType(String type) {
        return "left".equals(type) ? "right" : "right".equals(type) ? "left" : "single";
    }

    private static String clockWise(String facing) {
        return switch (facing) {
            case "north" -> "east";
            case "east" -> "south";
            case "south" -> "west";
            case "west" -> "north";
            default -> null;
        };
    }

    private static String counterClockWise(String facing) {
        return switch (facing) {
            case "north" -> "west";
            case "west" -> "south";
            case "south" -> "east";
            case "east" -> "north";
            default -> null;
        };
    }

    private static int[] horizontalStep(String dir) {
        if (dir == null) {
            return null;
        }
        return switch (dir) {
            case "north" -> new int[]{0, 0, -1};
            case "south" -> new int[]{0, 0, 1};
            case "east" -> new int[]{1, 0, 0};
            case "west" -> new int[]{-1, 0, 0};
            default -> null;
        };
    }

    private static String valueOf(Map<String, String> props, String key) {
        return props == null ? null : props.get(key);
    }

    // ---- support check -------------------------------------------------------------------------------------------

    /**
     * Returns empty list when this block + explicit properties are supported.
     * Legacy name-only specs (empty properties) are always supported.
     */
    public static List<String> unsupportedReasons(String block, Map<String, String> properties) {
        if (properties == null || properties.isEmpty()) {
            return List.of();
        }
        String id = baseBlockId(block);
        Family fam = familyOf(id);
        List<String> reasons = new ArrayList<>();
        if (fam == null) {
            // Any block family without a state model keeps its explicit state visibly unresolved.
            StringBuilder propsText = new StringBuilder();
            boolean first = true;
            for (Map.Entry<String, String> e : properties.entrySet()) {
                if (!first) {
                    propsText.append(',');
                }
                first = false;
                propsText.append(e.getKey()).append('=').append(e.getValue());
            }
            reasons.add("unsupported explicit state on " + id + ": " + propsText);
            return List.copyOf(reasons);
        }
        Map<String, PropDef> model = MODEL.get(fam);
        for (Map.Entry<String, String> e : properties.entrySet()) {
            String k = e.getKey(), v = e.getValue();
            PropDef d = model.get(k);
            if (d == null) {
                reasons.add("unsupported property " + k + "=" + v + " on " + id);
            } else if (!d.values().contains(v)) {
                if ("waterlogged".equals(k)) {
                    reasons.add("unsupported waterlogged=" + v + " on " + id);
                } else if (fam == Family.SLAB && "type".equals(k)) {
                    reasons.add("unsupported slab type=" + v + " on " + id + " (only bottom/top supported)");
                } else {
                    reasons.add("unsupported " + k + "=" + v + " on " + id);
                }
            }
        }
        return List.copyOf(reasons);
    }

    public static boolean isSupported(String block, Map<String, String> properties) {
        return unsupportedReasons(block, properties).isEmpty();
    }

    // ---- comparison ------------------------------------------------------------------------------------------------

    /**
     * What an observed block still needs to satisfy an expected cell. Unsupported explicit requirements and unloaded
     * cells are not this method's concern: callers check {@link #isSupported} first. Dynamic properties never count.
     */
    public static Need need(String expectedBlock, Map<String, String> expectedProps,
                            String actualBlock, Map<String, String> actualProps) {
        if (actualBlock == null || !baseBlockId(expectedBlock).equals(baseBlockId(actualBlock))) {
            return Need.PLACE;
        }
        if (expectedProps == null || expectedProps.isEmpty()) {
            return Need.NONE;
        }
        boolean adjust = false, derived = false;
        for (Map.Entry<String, String> e : expectedProps.entrySet()) {
            PropKind kind = kindOf(expectedBlock, e.getKey());
            if (kind == PropKind.DYNAMIC) {
                continue;
            }
            String have = actualProps == null ? null : actualProps.get(e.getKey());
            if (e.getValue().equals(have)) {
                continue;
            }
            if (kind == null || kind == PropKind.PLACEMENT) {
                return Need.PLACE;
            }
            if (kind == PropKind.ADJUST) {
                adjust = true;
            } else {
                derived = true;
            }
        }
        return adjust ? Need.ADJUST : derived ? Need.DERIVED : Need.NONE;
    }

    /**
     * Pure comparison of an expected cell against an observed block + properties.
     * Unsupported explicit requirements never match. Legacy name-only cells match by block type only. Dynamic
     * (runtime) properties are ignored.
     */
    public static boolean matches(String expectedBlock, Map<String, String> expectedProps,
                                  String actualBlock, Map<String, String> actualProps) {
        if (!isSupported(expectedBlock, expectedProps)) {
            return false;
        }
        if (actualBlock == null || !baseBlockId(expectedBlock).equals(baseBlockId(actualBlock))) {
            return false;
        }
        if (expectedProps == null || expectedProps.isEmpty()) {
            return true;
        }
        if (actualProps == null) {
            return false;
        }
        return need(expectedBlock, expectedProps, actualBlock, actualProps) == Need.NONE;
    }

    /** Describes mismatched explicit properties between expected and actual (when block types match). */
    public static String mismatchReason(Map<String, String> expectedProps, Map<String, String> actualProps) {
        return mismatchReason(null, expectedProps, actualProps);
    }

    /** As above, skipping dynamic properties and marking neighbour-derived ones, when the block is known. */
    public static String mismatchReason(String block, Map<String, String> expectedProps, Map<String, String> actualProps) {
        if (expectedProps == null || expectedProps.isEmpty()) {
            return "";
        }
        List<String> diffs = new ArrayList<>();
        for (Map.Entry<String, String> e : expectedProps.entrySet()) {
            PropKind kind = block == null ? null : kindOf(block, e.getKey());
            if (kind == PropKind.DYNAMIC) {
                continue;
            }
            String have = actualProps == null ? null : actualProps.get(e.getKey());
            if (!e.getValue().equals(have)) {
                diffs.add(e.getKey() + "=" + (have == null ? "?" : have) + " (want " + e.getValue() + ")"
                        + (kind == PropKind.DERIVED ? " [from neighbours]" : ""));
            }
        }
        return String.join(", ", diffs);
    }

    /** Subset of actual properties relevant to expectedProps (for concise status output). */
    public static Map<String, String> relevantActualProperties(Map<String, String> expectedProps,
                                                               Map<String, String> actualProps) {
        return relevantActualProperties(null, expectedProps, actualProps);
    }

    /** As above, leaving out dynamic properties when the block is known. */
    public static Map<String, String> relevantActualProperties(String block, Map<String, String> expectedProps,
                                                               Map<String, String> actualProps) {
        if (expectedProps == null || expectedProps.isEmpty() || actualProps == null || actualProps.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new TreeMap<>();
        for (String key : expectedProps.keySet()) {
            if (block != null && kindOf(block, key) == PropKind.DYNAMIC) {
                continue;
            }
            String v = actualProps.get(key);
            if (v != null) {
                out.put(key, v);
            }
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, String> parseProperties(String body, String raw) {
        if (body.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new TreeMap<>();
        for (String part : body.split(",", -1)) {
            if (part.isEmpty()) {
                throw new IllegalArgumentException("bad block state " + raw);
            }
            int eq = part.indexOf('=');
            if (eq <= 0 || eq >= part.length() - 1 || part.indexOf('=', eq + 1) >= 0) {
                throw new IllegalArgumentException("bad block property in " + raw);
            }
            String k = validateToken(part.substring(0, eq), "property key");
            String v = validateToken(part.substring(eq + 1), "property value");
            out.put(k, v);
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, String> normalizeProperties(Map<String, String> in) {
        if (in == null || in.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : in.entrySet()) {
            if (e.getKey() == null || e.getValue() == null) {
                throw new IllegalArgumentException("null block property");
            }
            String k = validateToken(e.getKey().trim().toLowerCase(Locale.ROOT), "property key");
            String v = validateToken(e.getValue().trim().toLowerCase(Locale.ROOT), "property value");
            out.put(k, v);
        }
        return Collections.unmodifiableMap(out);
    }

    private static String stripNamespace(String id) {
        if (id.startsWith("minecraft:")) {
            return id.substring("minecraft:".length());
        }
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    static String validateBlockId(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("unknown block");
        }
        String id = stripNamespace(raw.trim().toLowerCase(Locale.ROOT));
        if (id.isEmpty() || "air".equals(id) || "cave_air".equals(id) || "void_air".equals(id)) {
            throw new IllegalArgumentException("unknown block " + raw);
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!isTokenChar(c)) {
                throw new IllegalArgumentException("unknown block " + raw);
            }
        }
        return id;
    }

    private static String validateToken(String token, String kind) {
        if (token == null || token.isEmpty()) {
            throw new IllegalArgumentException("empty " + kind);
        }
        for (int i = 0; i < token.length(); i++) {
            if (!isTokenChar(token.charAt(i))) {
                throw new IllegalArgumentException("bad " + kind + " " + token);
            }
        }
        return token;
    }

    private static boolean isTokenChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }
}

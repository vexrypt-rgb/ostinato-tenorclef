package adris.altoclef.city;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Pure multi-version specification of the 7 Surface Town buildings and 7 Subterranean Backrooms tiles,
 * matching the bundled {@code .ost} schematic resources in {@code baritone.api.city.CityBuildingKind}.
 */
public final class CityDistrictSpec {

    public static final int BACKROOMS_TILE_SIZE = 12;
    public static final int BACKROOMS_TILE_HEIGHT = 6;

    public enum Cardinal {
        NORTH(0, -1),
        EAST(1, 0),
        SOUTH(0, 1),
        WEST(-1, 0);

        public final int dx;
        public final int dz;

        Cardinal(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        public Cardinal opposite() {
            return switch (this) {
                case NORTH -> SOUTH;
                case SOUTH -> NORTH;
                case EAST -> WEST;
                case WEST -> EAST;
            };
        }

        public Cardinal rotateCW(int turns) {
            int t = ((turns % 4) + 4) % 4;
            Cardinal cur = this;
            for (int i = 0; i < t; i++) {
                cur = switch (cur) {
                    case NORTH -> EAST;
                    case EAST -> SOUTH;
                    case SOUTH -> WEST;
                    case WEST -> NORTH;
                };
            }
            return cur;
        }
    }

    public enum Palette {
        SURVIVAL,
        AUTHENTIC;

        public static Palette parse(String raw) {
            if (raw == null || raw.isBlank()) return SURVIVAL;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "survival", "default", "standard" -> SURVIVAL;
                case "authentic", "liminal", "level0", "backrooms" -> AUTHENTIC;
                default -> throw new IllegalArgumentException("palette must be survival or authentic: " + raw);
            };
        }

        public String wire() { return name().toLowerCase(Locale.ROOT); }
    }

    public enum SchematicType {
        // Surface town buildings
        TOWN_HUB_WAREHOUSE("town_hub_warehouse", true, 15, 9, 15, 7, 0, 7, EnumSet.noneOf(Cardinal.class)),
        COTTAGE_HOUSE("cottage_house", true, 9, 7, 9, -1, -1, -1, EnumSet.noneOf(Cardinal.class)),
        BAKERY_MILL("bakery_mill", true, 11, 9, 11, -1, -1, -1, EnumSet.noneOf(Cardinal.class)),
        APOTHECARY_TOWER("apothecary_tower", true, 9, 12, 9, -1, -1, -1, EnumSet.noneOf(Cardinal.class)),
        BLACKSMITH_ARMORY("blacksmith_armory", true, 11, 7, 10, -1, -1, -1, EnumSet.noneOf(Cardinal.class)),
        BARN_PASTURE("barn_pasture", true, 13, 8, 15, -1, -1, -1, EnumSet.noneOf(Cardinal.class)),
        WATCHTOWER_GATE("watchtower_gate", true, 7, 13, 7, -1, -1, -1, EnumSet.noneOf(Cardinal.class)),

        // Subterranean Backrooms tiles (12x6x12)
        BR_CORRIDOR_STRAIGHT("br_corridor_straight", false, 12, 6, 12, -1, -1, -1,
                EnumSet.of(Cardinal.NORTH, Cardinal.SOUTH)),
        BR_CORRIDOR_CORNER("br_corridor_corner", false, 12, 6, 12, -1, -1, -1,
                EnumSet.of(Cardinal.NORTH, Cardinal.EAST)),
        BR_CORRIDOR_T("br_corridor_t", false, 12, 6, 12, -1, -1, -1,
                EnumSet.of(Cardinal.NORTH, Cardinal.EAST, Cardinal.WEST)),
        BR_CORRIDOR_CROSS("br_corridor_cross", false, 12, 6, 12, -1, -1, -1,
                EnumSet.of(Cardinal.NORTH, Cardinal.SOUTH, Cardinal.EAST, Cardinal.WEST)),
        BR_OPEN_PILLARS("br_open_pillars", false, 12, 6, 12, -1, -1, -1,
                EnumSet.of(Cardinal.NORTH, Cardinal.SOUTH, Cardinal.EAST, Cardinal.WEST)),
        BR_STAIRWELL_SHAFT("br_stairwell_shaft", false, 12, 6, 12, 5, 5, 5,
                EnumSet.of(Cardinal.NORTH, Cardinal.SOUTH, Cardinal.EAST, Cardinal.WEST)),
        BR_SUPPLY_OUTPOST("br_supply_outpost", false, 12, 6, 12, -1, -1, -1,
                EnumSet.of(Cardinal.NORTH, Cardinal.SOUTH));

        public final String id;
        public final boolean surface;
        public final int width;
        public final int height;
        public final int length;
        public final int stairwellX;
        public final int stairwellY;
        public final int stairwellZ;
        private final Set<Cardinal> baseOpenSockets;

        SchematicType(String id, boolean surface, int width, int height, int length,
                      int stairwellX, int stairwellY, int stairwellZ, Set<Cardinal> baseOpenSockets) {
            this.id = id;
            this.surface = surface;
            this.width = width;
            this.height = height;
            this.length = length;
            this.stairwellX = stairwellX;
            this.stairwellY = stairwellY;
            this.stairwellZ = stairwellZ;
            this.baseOpenSockets = baseOpenSockets;
        }

        public boolean hasStairwellAnchor() { return stairwellX >= 0; }

        public int rotatedWidth(int quarterTurns) {
            return (quarterTurns & 1) == 0 ? width : length;
        }

        public int rotatedLength(int quarterTurns) {
            return (quarterTurns & 1) == 0 ? length : width;
        }

        public EnumSet<Cardinal> openSockets(int quarterTurns) {
            EnumSet<Cardinal> out = EnumSet.noneOf(Cardinal.class);
            for (Cardinal c : baseOpenSockets) {
                out.add(c.rotateCW(quarterTurns));
            }
            return out;
        }
    }

    private CityDistrictSpec() {}
}

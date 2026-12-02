package baritone.api.city;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Curated library of custom `.ost` buildings (7 Surface Town buildings + 7 Subterranean Backrooms modules).
 * Each resource lives under {@code /baritone/city/schematics/<id>.ost}.
 */
public enum CityBuildingKind {
    // --- Surface Town Buildings (7 distinct architectural designs) ---
    TOWN_HUB_WAREHOUSE("town_hub_warehouse", Layer.SURFACE, 15, 9, 15, "Central Warehouse & Town Hall"),
    COTTAGE_HOUSE("cottage_house", Layer.SURFACE, 9, 7, 9, "Timber Residential Cottage"),
    BAKERY_MILL("bakery_mill", Layer.SURFACE, 11, 9, 11, "Bakery & Windmill"),
    APOTHECARY_TOWER("apothecary_tower", Layer.SURFACE, 9, 12, 9, "Apothecary Alchemist Tower"),
    BLACKSMITH_ARMORY("blacksmith_armory", Layer.SURFACE, 11, 7, 10, "Blacksmith Forge & Armory"),
    BARN_PASTURE("barn_pasture", Layer.SURFACE, 13, 8, 15, "Barn & Animal Pasture"),
    WATCHTOWER_GATE("watchtower_gate", Layer.SURFACE, 7, 13, 7, "Perimeter Watchtower"),

    // --- Subterranean Backrooms Procedural Modules (7 snap-together 12x6x12 tiles) ---
    BR_CORRIDOR_STRAIGHT("br_corridor_straight", Layer.BACKROOMS, 12, 6, 12, "Backrooms Straight Corridor"),
    BR_CORRIDOR_CORNER("br_corridor_corner", Layer.BACKROOMS, 12, 6, 12, "Backrooms Corner Corridor"),
    BR_CORRIDOR_T("br_corridor_t", Layer.BACKROOMS, 12, 6, 12, "Backrooms T-Junction"),
    BR_CORRIDOR_CROSS("br_corridor_cross", Layer.BACKROOMS, 12, 6, 12, "Backrooms 4-Way Cross"),
    BR_OPEN_PILLARS("br_open_pillars", Layer.BACKROOMS, 12, 6, 12, "Backrooms Level-0 Pillared Hall"),
    BR_STAIRWELL_SHAFT("br_stairwell_shaft", Layer.BACKROOMS, 12, 6, 12, "Backrooms Basement Stairwell"),
    BR_SUPPLY_OUTPOST("br_supply_outpost", Layer.BACKROOMS, 12, 6, 12, "Backrooms Supply Outpost");

    public enum Layer {
        SURFACE,
        BACKROOMS
    }

    public static final int BACKROOMS_TILE_SIZE = 12;
    public static final int BACKROOMS_TILE_HEIGHT = 6;

    private final String id;
    private final Layer layer;
    private final int width;
    private final int height;
    private final int length;
    private final String displayName;

    CityBuildingKind(String id, Layer layer, int width, int height, int length, String displayName) {
        this.id = id;
        this.layer = layer;
        this.width = width;
        this.height = height;
        this.length = length;
        this.displayName = displayName;
    }

    public String id() { return id; }
    public String fileName() { return id + ".ost"; }
    public String resourcePath() { return "/baritone/city/schematics/" + fileName(); }
    public Layer layer() { return layer; }
    public boolean isSurface() { return layer == Layer.SURFACE; }
    public boolean isBackrooms() { return layer == Layer.BACKROOMS; }
    public int width() { return width; }
    public int height() { return height; }
    public int length() { return length; }
    public String displayName() { return displayName; }

    public static List<CityBuildingKind> surfaceBuildings() {
        return Arrays.stream(values()).filter(CityBuildingKind::isSurface).toList();
    }

    public static List<CityBuildingKind> backroomsModules() {
        return Arrays.stream(values()).filter(CityBuildingKind::isBackrooms).toList();
    }

    public static CityBuildingKind byId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("building kind id is required");
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if (norm.endsWith(".ost")) {
            norm = norm.substring(0, norm.length() - 4);
        }
        for (CityBuildingKind k : values()) {
            if (k.id.equals(norm)) {
                return k;
            }
        }
        throw new IllegalArgumentException("unknown city schematic kind: " + raw);
    }
}

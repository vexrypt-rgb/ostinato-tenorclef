package baritone.swarm.center;

/**
 * Ostinato: the command-center layouts. Wall is the default. Map is the war-room. Editor is the 3D
 * Design/Live schematic view ({@code docs/schematic-editor.md}). Fights is the live combat-matrix scoreboard.
 */
public enum CenterLayout {
    WALL,
    MAP,
    EDITOR,
    FIGHTS,
    CITY;

    public static CenterLayout parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("layout is wall, map, editor, fights or city");
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "wall", "tiles" -> WALL;
            case "map", "war", "warroom" -> MAP;
            case "editor", "schematic", "studio" -> EDITOR;
            case "fights", "fight", "training", "combat" -> FIGHTS;
            case "city", "backrooms", "isocity", "town" -> CITY;
            default -> throw new IllegalArgumentException("layout is wall, map, editor, fights or city");
        };
    }

    public String wire() {
        return switch (this) {
            case WALL -> "wall";
            case MAP -> "map";
            case EDITOR -> "editor";
            case FIGHTS -> "fights";
            case CITY -> "city";
        };
    }

    public String label() {
        return switch (this) {
            case WALL -> "Wall";
            case MAP -> "War room";
            case EDITOR -> "Editor";
            case FIGHTS -> "Fights";
            case CITY -> "City";
        };
    }

    public String formId() {
        return "layout-" + wire();
    }
}

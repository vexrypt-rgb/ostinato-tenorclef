package baritone.swarm.center;

/**
 * Ostinato: the command-center layouts. Wall is the default. Map is the war-room. Editor is the 3D
 * Design/Live schematic view ({@code docs/schematic-editor.md}). Fights is the live combat-matrix scoreboard. Academy is
 * the combat academy: the fleet's training plan as a kit by format matrix ({@link baritone.swarm.center.app.AcademyView}).
 */
public enum CenterLayout {
    WALL,
    MAP,
    EDITOR,
    FIGHTS,
    CITY,
    ACADEMY;

    public static CenterLayout parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("layout is wall, map, editor, fights, city or academy");
        }
        return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "wall", "tiles" -> WALL;
            case "map", "war", "warroom" -> MAP;
            case "editor", "schematic", "studio" -> EDITOR;
            case "fights", "fight", "training", "combat" -> FIGHTS;
            case "city", "backrooms", "isocity", "town" -> CITY;
            case "academy", "dojo", "school", "curriculum" -> ACADEMY;
            default -> throw new IllegalArgumentException("layout is wall, map, editor, fights, city or academy");
        };
    }

    public String wire() {
        return switch (this) {
            case WALL -> "wall";
            case MAP -> "map";
            case EDITOR -> "editor";
            case FIGHTS -> "fights";
            case CITY -> "city";
            case ACADEMY -> "academy";
        };
    }

    public String label() {
        return switch (this) {
            case WALL -> "Wall";
            case MAP -> "War room";
            case EDITOR -> "Editor";
            case FIGHTS -> "Fights";
            case CITY -> "City";
            case ACADEMY -> "Academy";
        };
    }

    public String formId() {
        return "layout-" + wire();
    }
}

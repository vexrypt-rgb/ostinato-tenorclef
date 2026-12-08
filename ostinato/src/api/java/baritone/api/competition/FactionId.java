package baritone.api.competition;

import java.util.Locale;

/**
 * Faction identities for the 3-faction All-Obtainables Competition + Ender Dragon Manhunt.
 * Pure JDK (shared across Ostinato, TenorClef, and Command Center).
 */
public enum FactionId {
    CRIMSON("crimson", "Crimson", 0xE53935, "red", -100, 0, false),
    COBALT("cobalt", "Cobalt", 0x2979FF, "blue", 100, 0, false),
    GUILD("guild", "Architects' Guild", 0xFFB300, "gold", 0, 0, true);

    private final String teamName;
    private final String displayName;
    private final int rgb;
    private final String mcColorName;
    private final int defaultBaseX;
    private final int defaultBaseZ;
    private final boolean neutral;

    FactionId(String teamName, String displayName, int rgb, String mcColorName,
              int defaultBaseX, int defaultBaseZ, boolean neutral) {
        this.teamName = teamName;
        this.displayName = displayName;
        this.rgb = rgb;
        this.mcColorName = mcColorName;
        this.defaultBaseX = defaultBaseX;
        this.defaultBaseZ = defaultBaseZ;
        this.neutral = neutral;
    }

    public String teamName() {
        return teamName;
    }

    public String displayName() {
        return displayName;
    }

    public int rgb() {
        return rgb;
    }

    public String mcColorName() {
        return mcColorName;
    }

    public int defaultBaseX() {
        return defaultBaseX;
    }

    public int defaultBaseZ() {
        return defaultBaseZ;
    }

    public boolean isNeutral() {
        return neutral;
    }

    public FactionId rival() {
        return switch (this) {
            case CRIMSON -> COBALT;
            case COBALT -> CRIMSON;
            case GUILD -> null;
        };
    }

    public static FactionId fromTeamName(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        for (FactionId f : values()) {
            if (f.teamName.equals(low) || f.name().equalsIgnoreCase(low)) {
                return f;
            }
        }
        return null;
    }

    /** Infers faction from a bot name prefix (e.g. Crimson_1, Cobalt_3, Guild_2). */
    public static FactionId fromBotName(String botId) {
        if (botId == null || botId.isBlank()) {
            return null;
        }
        String low = botId.trim().toLowerCase(Locale.ROOT);
        if (low.startsWith("crimson")) {
            return CRIMSON;
        }
        if (low.startsWith("cobalt")) {
            return COBALT;
        }
        if (low.startsWith("guild") || low.startsWith("arch")) {
            return GUILD;
        }
        return null;
    }
}

package baritone.api.competition;

/**
 * Dynamic bot roles allocated by each team's Strategist or by the Neutral Architects' Guild.
 */
public enum TeamRole {
    VANGUARD_SPEEDRUNNER("V", "Vanguard/Speedrunner"),
    COLLECTOR("C", "Collector"),
    CRAFTER_ENCHANTER("E", "Crafter/Enchanter"),
    HUNTER_INTERCEPTOR("H", "Hunter/Interceptor"),
    EGG_ESCORT_DEFENDER("D", "Egg Escort/Defender"),
    GUILD_ARCHITECT("A", "Guild Architect"),
    GUILD_QUARRY("Q", "Guild Quarry");

    private final String badge;
    private final String displayName;

    TeamRole(String badge, String displayName) {
        this.badge = badge;
        this.displayName = displayName;
    }

    public String badge() {
        return badge;
    }

    public String displayName() {
        return displayName;
    }
}

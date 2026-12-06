package adris.altoclef.city;

/**
 * The 10 collaborative roles operating the Living City &amp; Subterranean Backrooms economy.
 */
public enum CityRole {
    SURFACE_BUILDER("B", "Surface Builder & Road Crew", 0x4EA1F3, 1),
    BACKROOMS_CREW("K", "Backrooms Excavator & Builder", 0xE6B84C, 2),
    COURIER("C", "Courier & Logistics", 0x5CC88A, 3),
    MINER("M", "Miner", 0x9AA4B2, 4),
    FARMER_RANCHER("F", "Farmer & Rancher", 0x7BC950, 5),
    SPAWNPROOF_UPKEEP("L", "Spawn-Proofer & Upkeep", 0xFFD966, 6),
    GUARD("G", "Guard & Watchman", 0xE55B5B, 7),
    ALCHEMIST("P", "Alchemist & Potion Maker", 0xB86CE6, 8),
    ARTISAN("A", "Baker, Armorer & Trader", 0xE58E4C, 9),
    SCOUT("S", "Corridor Scout", 0x4CD4D4, 10);

    public final String badge;
    public final String displayName;
    public final int colorRgb;
    public final int minPriority;

    CityRole(String badge, String displayName, int colorRgb, int minPriority) {
        this.badge = badge;
        this.displayName = displayName;
        this.colorRgb = colorRgb;
        this.minPriority = minPriority;
    }

    public boolean requiresKeepLight() {
        return this == SPAWNPROOF_UPKEEP;
    }
}

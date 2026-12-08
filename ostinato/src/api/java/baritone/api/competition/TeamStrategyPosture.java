package baritone.api.competition;

/**
 * Dynamic strategic postures selected and pivoted by each independent Team Strategist.
 */
public enum TeamStrategyPosture {
    DRAGON_BLITZ("Dragon Blitz", "Heavy early commit to Nether -> Stronghold -> Dragon Egg"),
    CRAFT_CHAIN_SWEEP("Craft-Chain Sweep", "Maximize unique-item points from local biomes, smelting, stonecutter, dyes, redstone & farming"),
    TECH_AND_KIT_FIRST("Tech & Kit First", "Invest in Diamond/Netherite, Enchanting, Silk Touch & Combat Kits to dominate PvP"),
    COUNTER_MANHUNT("Counter-Manhunt", "Raid rival gatherers, contest Stronghold/End, and ambush Dragon Egg carrier"),
    END_CITY_EXPRESS("End-City Express", "Rush Elytra + Shulker Boxes post-Dragon for rare-biome harvesting & air superiority");

    private final String label;
    private final String summary;

    TeamStrategyPosture(String label, String summary) {
        this.label = label;
        this.summary = summary;
    }

    public String label() {
        return label;
    }

    public String summary() {
        return summary;
    }
}

package baritone.training.race;

// Ostinato: map a block id path onto one of the seven every_block_item interaction families.

public final class InteractFamilies {

    private InteractFamilies() {}

    /**
     * Family for a registry path ({@code oak_door}, {@code minecraft:chest}). Trapdoors, trapped chests,
     * blast furnaces and smokers are not the named families, so they return empty.
     */
    public static String of(String raw) {
        String id = CollectableCatalog.normalize(raw);
        if (id.isEmpty()) {
            return "";
        }
        if (id.endsWith("_door") && !id.contains("trapdoor")) {
            return "door";
        }
        if (id.endsWith("_button") || id.equals("button")) {
            return "button";
        }
        if (id.equals("lever")) {
            return "lever";
        }
        if (id.equals("chest")) {
            return "chest";
        }
        if (id.equals("furnace")) {
            return "furnace";
        }
        if (id.equals("crafting_table") || id.equals("crafting")) {
            return "crafting";
        }
        if (id.endsWith("_bed") || id.equals("bed")) {
            return "bed";
        }
        return "";
    }
}

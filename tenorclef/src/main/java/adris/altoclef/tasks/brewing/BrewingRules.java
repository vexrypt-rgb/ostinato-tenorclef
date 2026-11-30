package adris.altoclef.tasks.brewing;

/** Fixed numbers of the vanilla 26.3 brewing stand. */
public final class BrewingRules {

    /** A stand has three bottle slots, so one brewing cycle transforms at most three bottles. */
    public static final int MAX_BOTTLES_PER_BATCH = 3;

    /** {@code data/minecraft/context_int_provider/brewing/uses_default.json}: one blaze powder fuels this many cycles. */
    public static final int FUEL_USES_PER_BLAZE_POWDER = 20;

    public static final String FUEL_ITEM_ID = "minecraft:blaze_powder";

    public static final String DRAGON_BREATH_ID = "minecraft:dragon_breath";
    public static final String GLASS_BOTTLE_ID = "minecraft:glass_bottle";

    private BrewingRules() {
    }

    public static boolean isFuel(BrewItemSnapshot stack) {
        return stack != null && stack.isItem(FUEL_ITEM_ID);
    }

    /**
     * What the stand leaves in the ingredient slot after it consumes {@code reagentId}: dragon's breath comes in a bottle,
     * and {@code BrewingStandBlockEntity.doBrew} puts that crafting remainder back into the emptied slot.
     * {@code null} for every other reagent.
     */
    public static String remainderOf(String reagentId) {
        return DRAGON_BREATH_ID.equals(BrewItemSnapshot.normalizeIdOrEmpty(reagentId)) ? GLASS_BOTTLE_ID : null;
    }

    /** True when {@code slot3} holds the empty container left behind by one of {@code reagents}. */
    public static boolean isReagentRemainder(java.util.Collection<String> reagents, BrewItemSnapshot slot3) {
        if (slot3 == null || slot3.isEmpty()) return false;
        for (String r : reagents) {
            String rem = remainderOf(r);
            if (rem != null && slot3.isItem(rem)) return true;
        }
        return false;
    }

    public static int ceilDiv(int num, int den) {
        return (num + den - 1) / den;
    }

    /** Item id without the {@code minecraft:} prefix, for messages. */
    public static String shortName(String itemId) {
        return itemId.startsWith("minecraft:") ? itemId.substring("minecraft:".length()) : itemId;
    }
}

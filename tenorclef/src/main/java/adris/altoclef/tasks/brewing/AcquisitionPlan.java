package adris.altoclef.tasks.brewing;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/**
 * What to go and get when the stand, the inventory and every nearby container still cannot cover a job (opt-in with
 * {@code acquire}). Each step says how many to hold in total, so a step that is already satisfied, or half done after an
 * interruption, costs nothing: the plan is recomputed from what is held, never from what was fetched earlier.
 * <p>
 * Order: fuel, then reagents (alphabetical), then water bottles (glass bottles first when there are none to fill).
 */
public final class AcquisitionPlan {

    public enum Kind {
        /** Obtain an item through the normal catalogue path (mine, craft, kill, trade). */
        ITEM,
        /** Fill held glass bottles from a water source. */
        FILL_WATER
    }

    /**
     * @param holdAtLeast total of {@code itemId} (or of exact water bottles for {@link Kind#FILL_WATER}) to hold afterwards
     * @param missing     how many that is beyond what was held when the plan was made
     */
    public record Step(Kind kind, String itemId, int holdAtLeast, int missing) {
        public String describe() {
            return kind == Kind.FILL_WATER
                    ? "fill water bottles to " + holdAtLeast
                    : "obtain " + BrewingRules.shortName(itemId) + " to " + holdAtLeast;
        }
    }

    private AcquisitionPlan() {
    }

    /**
     * @param deficit    what is still missing (already net of the inventory)
     * @param heldItems  how many of an item id the player holds right now
     * @param waterHeld  exact water bottles the player holds right now
     */
    public static List<Step> plan(SupplyNeeds deficit, ToIntFunction<String> heldItems, int waterHeld) {
        List<Step> steps = new ArrayList<>();
        if (deficit.blazePowder() > 0) {
            int held = heldItems.applyAsInt(BrewingRules.FUEL_ITEM_ID);
            steps.add(new Step(Kind.ITEM, BrewingRules.FUEL_ITEM_ID, held + deficit.blazePowder(), deficit.blazePowder()));
        }
        for (Map.Entry<String, Integer> e : deficit.reagents().entrySet()) {
            int held = heldItems.applyAsInt(e.getKey());
            steps.add(new Step(Kind.ITEM, e.getKey(), held + e.getValue(), e.getValue()));
        }
        if (deficit.waterBottles() > 0) {
            int glassHeld = heldItems.applyAsInt(BrewingRules.GLASS_BOTTLE_ID);
            int glassMissing = Math.max(0, deficit.waterBottles() - glassHeld);
            if (glassMissing > 0) {
                steps.add(new Step(Kind.ITEM, BrewingRules.GLASS_BOTTLE_ID, glassHeld + glassMissing, glassMissing));
            }
            steps.add(new Step(Kind.FILL_WATER, BrewingRules.GLASS_BOTTLE_ID, waterHeld + deficit.waterBottles(), deficit.waterBottles()));
        }
        return List.copyOf(steps);
    }
}

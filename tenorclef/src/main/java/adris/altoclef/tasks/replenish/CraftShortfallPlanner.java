package adris.altoclef.tasks.replenish;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure planner for the crafting leg of a worksite replenishment: given a recipe and the inputs the courier can reach
 * (inventory plus supplies in pickup range), decides how many whole crafts to run for a shortfall and exactly which
 * inputs are missing for the rest. Never rounds the number of crafts up past {@code ceil(need / outputPerCraft)}.
 */
public final class CraftShortfallPlanner {

    private CraftShortfallPlanner() {
    }

    /** {@code inputsPerCraft} counts one unit per occupied grid slot, keyed by catalogue or item id. */
    public record Recipe(String output, int outputPerCraft, Map<String, Integer> inputsPerCraft) {
        public Recipe {
            if (outputPerCraft < 1) {
                throw new IllegalArgumentException("outputPerCraft must be >= 1");
            }
            inputsPerCraft = Map.copyOf(inputsPerCraft);
        }
    }

    /**
     * @param wantedCrafts crafts needed for the whole request
     * @param crafts       crafts the available inputs allow right now ({@code <= wantedCrafts})
     * @param produced     items those crafts yield (may exceed the request by less than one craft)
     * @param missing      exact inputs still lacking for the remaining crafts (empty when complete)
     */
    public record Plan(int requested, int wantedCrafts, int crafts, int produced, Map<String, Integer> missing) {
        public boolean complete() {
            return missing.isEmpty() && crafts == wantedCrafts;
        }

        public String describeMissing() {
            if (missing.isEmpty()) {
                return "nothing";
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Integer> e : missing.entrySet()) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(e.getValue()).append(' ').append(e.getKey());
            }
            return sb.toString();
        }
    }

    public static Plan plan(Recipe recipe, int need, Map<String, Integer> available) {
        int requested = Math.max(0, need);
        int wanted = (requested + recipe.outputPerCraft() - 1) / recipe.outputPerCraft();
        int possible = Integer.MAX_VALUE;
        for (Map.Entry<String, Integer> in : recipe.inputsPerCraft().entrySet()) {
            int have = Math.max(0, available.getOrDefault(in.getKey(), 0));
            possible = Math.min(possible, have / Math.max(1, in.getValue()));
        }
        if (recipe.inputsPerCraft().isEmpty()) {
            possible = 0;
        }
        int crafts = Math.min(wanted, possible);
        Map<String, Integer> missing = new TreeMap<>();
        for (Map.Entry<String, Integer> in : recipe.inputsPerCraft().entrySet()) {
            int have = Math.max(0, available.getOrDefault(in.getKey(), 0));
            int lack = wanted * in.getValue() - have;
            if (lack > 0) {
                missing.put(in.getKey(), lack);
            }
        }
        return new Plan(requested, wanted, crafts, crafts * recipe.outputPerCraft(), new LinkedHashMap<>(missing));
    }
}

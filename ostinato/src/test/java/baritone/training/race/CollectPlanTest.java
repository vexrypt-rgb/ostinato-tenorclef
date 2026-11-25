package baritone.training.race;

// Ostinato: the giver route, tested without a world or a client.

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CollectPlanTest {

    @Test
    public void coloursShareOneJob() {
        assertEquals("wool", CollectPlan.story("white_wool"));
        assertEquals("wool", CollectPlan.story("minecraft:black_wool"));
        assertEquals("stained_glass", CollectPlan.story("red_stained_glass_pane"));
        assertEquals("glass", CollectPlan.story("glass_pane"));
        assertEquals("stone", CollectPlan.story("stone"));
        assertEquals(17, CollectPlan.jobIds("wool").size());
        assertTrue(CollectPlan.jobIds("wool").contains("light_blue_wool"));
        // Ostinato: moss carpet is a moss-block drop, not a wool-family drop.
        assertTrue(CollectPlan.jobIds("moss_block").contains("moss_carpet"));
        List<String> powdered = CollectPlan.jobIds("light_blue_concrete_powder");
        // Ostinato: a family job covers its own colours, but never a different family's colour.
        assertTrue(powdered.contains("light_blue_concrete_powder"));
        assertTrue(powdered.contains("concrete_powder"));
        assertFalse(CollectPlan.jobIds("wool").contains("light_blue_concrete_powder"));
    }

    @Test
    public void everyCatalogIdIsInExactlyOnePlace() {
        CollectableCatalog catalog = CollectableCatalog.of(
                List.of("coal", "raw_iron", "iron_ingot", "diamond", "diamond_sword", "white_wool", "black_wool",
                        "oak_planks", "stick", "oak_door", "bedrock", "air", "enchanting_table", "ancient_debris",
                        "netherite_scrap"),
                List.of("stone", "cobblestone", "coal_ore", "deepslate_coal_ore", "iron_ore", "diamond_ore",
                        "oak_log", "white_wool", "black_wool", "enchanting_table", "ancient_debris"));
        CollectPlan plan = CollectPlan.forCatalog(catalog, false);
        List<String> covered = new java.util.ArrayList<>();
        for (CollectPlan.Job job : plan.jobs()) {
            covered.addAll(job.ids);
        }
        covered.addAll(plan.gives());
        for (String id : catalog.items()) {
            assertTrue(id, covered.contains(id));
        }
        for (String id : catalog.blocks()) {
            assertTrue(id, covered.contains(id));
        }
        assertEquals(covered.size(), new java.util.LinkedHashSet<>(covered).size(), 0);
        assertTrue(plan.unplanned(catalog).isEmpty());
        // A give is a job the route did not take, so an id can be in a job and in the give list; a give
        // only runs when the job did not produce it.
        assertTrue(plan.gives().contains("coal") || covered.contains("coal"));
        assertTrue(plan.gives().contains("iron_ingot"));
        assertTrue(plan.gives().contains("diamond_sword"));
        assertTrue(plan.gives().contains("stick"));
        // One wool job covers both colours and the item form.
        int woolJobs = 0;
        for (CollectPlan.Job job : plan.jobs()) {
            if ("wool".equals(job.command())) {
                woolJobs++;
                assertEquals(new java.util.LinkedHashSet<>(List.of("white_wool", "black_wool")), new java.util.LinkedHashSet<>(job.ids));
                assertEquals(2, job.ids.size());
            }
        }
        assertEquals(1, woolJobs);
        for (String command : plan.commands()) {
            assertTrue(command, command.startsWith("#mine "));
            assertFalse(command, command.contains("  "));
        }
        // Ostinato: fixtures are seeded server-side by the harness, never fabricated by a client command.
        assertFalse(plan.gives().contains("stone"));
        assertFalse(plan.gives().contains("coal_ore"));
    }

    @Test
    public void miningOnlyHasNoGives() {
        CollectableCatalog catalog = CollectableCatalog.of(List.of("diamond", "stick"), List.of("stone", "diamond_ore"));
        CollectPlan plan = CollectPlan.forCatalog(catalog, true);
        assertTrue(plan.gives().isEmpty());
        assertTrue(plan.commands().stream().allMatch(c -> c.startsWith("#mine ")));
    }

    @Test
    public void registryPlanCoversTheRealCatalog() {
        CollectableCatalog catalog = CollectableCatalog.fromRegistry();
        CollectPlan plan = CollectPlan.forCatalog(catalog, false);
        assertTrue(plan.jobs().size() > 400);
        assertTrue(plan.gives().size() > 200);
        assertTrue(plan.unplanned(catalog).toString(), plan.unplanned(catalog).isEmpty());
        assertFalse(CollectPlan.story("white_wool").equals("white_concrete"));
        assertTrue(CollectPlan.story("white_concrete").equals("concrete"));
    }
}

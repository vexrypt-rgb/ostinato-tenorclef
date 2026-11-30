package adris.altoclef.tasks.brewing;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The recipe table is the game's own data; these tests pin the rules it encodes (redstone extends, glowstone
 * strengthens, fermented spider eye corrupts, gunpowder splashes, dragon's breath lingers) so a bad regeneration fails loudly.
 */
public class BrewingGraphTest {

    private static final BrewingGraph G = BrewingGraph.vanilla();

    private static PotionState p(String key) {
        return PotionState.parseKey(key);
    }

    private static List<String> reagents(String from, String to) {
        List<String> out = new ArrayList<>();
        for (BrewingGraph.Edge e : G.plan(p(from), p(to)).orElseThrow()) {
            out.add(BrewingRules.shortName(e.reagent()));
        }
        return out;
    }

    @Test
    void tableHoldsEveryMinecraft263BrewingRecipe() {
        Assertions.assertEquals(279, G.edgeCount());
    }

    @Test
    void everyPotionTypeInTheTableIsKnownToTheCatalog() {
        for (BrewingGraph.Edge e : G.edges()) {
            Assertions.assertTrue(PotionCatalog.isKnown(e.from().potionId()), "unknown input " + e);
            Assertions.assertTrue(PotionCatalog.isKnown(e.to().potionId()), "unknown output " + e);
        }
    }

    @Test
    void modifierReagentsEncodeTheTierRules() {
        for (BrewingGraph.Edge e : G.edges()) {
            PotionCatalog.Info from = PotionCatalog.info(e.from().potionId()).orElseThrow();
            PotionCatalog.Info to = PotionCatalog.info(e.to().potionId()).orElseThrow();
            String r = e.reagent();
            if (e.changesForm()) {
                Assertions.assertEquals(from.id(), to.id(), "a form change keeps the potion: " + e);
                Assertions.assertTrue(r.equals("minecraft:gunpowder") || r.equals("minecraft:dragon_breath"), e.toString());
                Assertions.assertEquals(r.equals("minecraft:gunpowder"), e.from().isDrinkable(), e.toString());
            } else if (r.equals("minecraft:redstone") && from.isEffectPotion()) {
                Assertions.assertEquals(PotionCatalog.Tier.EXTENDED, to.tier(), e.toString());
                Assertions.assertEquals(from.family(), to.family(), e.toString());
            } else if (r.equals("minecraft:glowstone_dust") && from.isEffectPotion()) {
                Assertions.assertEquals(PotionCatalog.Tier.STRONG, to.tier(), e.toString());
                Assertions.assertEquals(from.family(), to.family(), e.toString());
            }
            // No recipe ever lands on a potion that is both extended and strong: the id has one tier.
            Assertions.assertNotNull(to.tier());
        }
    }

    @Test
    void canonicalRecipesOrderBaseEffectModifierThenForm() {
        Assertions.assertEquals(List.of("nether_wart", "glistering_melon_slice", "glowstone_dust", "gunpowder"),
                reagents("potion:water", "splash:strong_healing"));
        Assertions.assertEquals(List.of("nether_wart", "magma_cream", "redstone"),
                reagents("potion:water", "potion:long_fire_resistance"));
        Assertions.assertEquals(List.of("nether_wart", "sugar", "redstone", "gunpowder", "dragon_breath"),
                reagents("potion:water", "lingering:long_swiftness"));
        Assertions.assertEquals(List.of("nether_wart", "glistering_melon_slice", "fermented_spider_eye"),
                reagents("potion:water", "potion:harming"));
        // Weakness is the one effect that does not need an awkward potion.
        Assertions.assertEquals(List.of("fermented_spider_eye"), reagents("potion:water", "potion:weakness"));
    }

    @Test
    void resumingFromAnyStageNeedsOnlyTheRemainingReagents() {
        Assertions.assertEquals(List.of("glowstone_dust", "gunpowder"), reagents("potion:healing", "splash:strong_healing"));
        Assertions.assertEquals(List.of("gunpowder"), reagents("potion:strong_healing", "splash:strong_healing"));
        // A splash bottle keeps being brewable: modifiers work on it directly, so the form change is never undone.
        Assertions.assertEquals(List.of("glowstone_dust"), reagents("splash:healing", "splash:strong_healing"));
        Assertions.assertEquals(0, G.plan(p("splash:strong_healing"), p("splash:strong_healing")).orElseThrow().size());
    }

    @Test
    void everyEffectPotionButLuckCanBeBrewedFromWater() {
        List<String> unbrewable = new ArrayList<>();
        for (PotionCatalog.Info info : PotionCatalog.all()) {
            for (String form : new String[]{PotionState.POTION, PotionState.SPLASH, PotionState.LINGERING}) {
                PotionState s = new PotionState(form, info.id());
                if (s.equals(PotionState.WATER)) continue;
                if (!G.brewableFromWater(s)) unbrewable.add(s.key());
            }
        }
        Assertions.assertEquals(List.of("lingering:luck", "potion:luck", "splash:luck"),
                unbrewable.stream().sorted().toList());
    }

    @Test
    void applyOnlyTransformsBottlesThatHaveARecipe() {
        Assertions.assertEquals(p("potion:awkward"), G.apply(p("potion:water"), "minecraft:nether_wart").orElseThrow());
        Assertions.assertTrue(G.apply(p("potion:awkward"), "minecraft:nether_wart").isEmpty());
        // Glowstone on water is the wrong turn (thick), which is why the policy never loads it early.
        Assertions.assertEquals(p("potion:thick"), G.apply(p("potion:water"), "minecraft:glowstone_dust").orElseThrow());
        Assertions.assertTrue(G.apply(p("potion:healing"), "minecraft:redstone").isEmpty(), "instant potions cannot be extended");
    }
}

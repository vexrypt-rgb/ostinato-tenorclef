package baritone.headless;

import com.mojang.brigadier.StringReader;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.inventory.SlotRanges;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Ostinato: every kit in the catalogue is made of items and slots this game version has, written as its commands parse them. */
public class KitCatalogueTest {

    private static HolderLookup.Provider lookup;

    @BeforeClass
    public static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        lookup = VanillaRegistries.createWorldLookup();
    }

    /** Every family at every tier and every armour: each item parses as the command's item argument, each slot exists. */
    @Test
    public void everyKitIsMadeOfRealItemsInRealSlots() throws Exception {
        List<KitCatalogue.Kit> all = KitCatalogue.expand("everything");
        int tiered = (int) KitCatalogue.families().stream().filter(KitCatalogue.Family::tiered).count();
        int flat = KitCatalogue.families().size() - tiered;
        assertEquals((tiered * KitCatalogue.TIERS.size() + flat) * KitCatalogue.ARMOURS.size(), all.size());
        ItemParser parser = new ItemParser(lookup);
        Set<String> seen = new HashSet<>();
        for (KitCatalogue.Kit k : all) {
            Set<String> slots = new HashSet<>();
            for (KitCatalogue.Item i : k.items()) {
                assertTrue(k.name() + ": two items in " + i.slot(), slots.add(i.slot()));
                assertNotNull(k.name() + ": slot " + i.slot(), SlotRanges.nameToIds(i.slot()));
                if (!seen.add(i.item())) continue;
                assertTrue(k.name() + ": no item " + i.id(), BuiltInRegistries.ITEM.containsKey(Identifier.withDefaultNamespace(i.id())));
                ItemInput in = parser.parse(new StringReader(i.item()));
                assertEquals(i.id(), BuiltInRegistries.ITEM.getKey(in.item().value()).getPath());
                // stack sizes are item components, bound only by a server's data load: the live kit check sees them
                assertTrue(k.name() + ": " + i.count() + " " + i.id(), i.count() >= 1 && i.count() <= (i.id().equals("ender_pearl") ? 16 : 64));
            }
            for (String c : k.commands()) assertTrue(c, c.contains("{p}"));
        }
        assertTrue("the potion kit's components parse", seen.stream().anyMatch(s -> s.contains("potion_contents")));
    }

    @Test
    public void namesDefaultsAndAliases() {
        KitCatalogue.Kit k = KitCatalogue.kit("sword");
        assertEquals("sword.diamond@iron", k.name());
        assertTrue(k.commands().contains("item replace entity {p} hotbar.0 with diamond_sword"));
        assertTrue(k.commands().contains("item replace entity {p} armor.feet with iron_boots"));
        assertEquals("sword.wooden@golden", KitCatalogue.kit("sword.wood@gold").name());
        assertEquals("mace@netherite", KitCatalogue.kit("mace@netherite").name());
        assertTrue(KitCatalogue.kit("mace").commands().contains("item replace entity {p} hotbar.1 with wind_charge 32"));
        KitCatalogue.Kit bare = KitCatalogue.kit("bare@none");
        assertEquals(List.of("clear {p}", "effect clear {p}", "effect give {p} instant_health 1 10", "effect give {p} saturation 1 10"),
                bare.commands());
        assertTrue(KitCatalogue.kit("shield.netherite").itemIds().contains("shield"));
        assertThrows(IllegalArgumentException.class, () -> KitCatalogue.kit("elytra"));
        assertThrows(IllegalArgumentException.class, () -> KitCatalogue.kit("mace.diamond"));
        assertThrows(IllegalArgumentException.class, () -> KitCatalogue.kit("sword.obsidian"));
        assertThrows(IllegalArgumentException.class, () -> KitCatalogue.kit("sword@wood"));
    }

    @Test
    public void patternsExpandWithoutRepeats() {
        assertEquals(7, KitCatalogue.expand("sword.*").size());
        assertEquals(8, KitCatalogue.expand("sword.diamond@*").size());
        assertEquals(KitCatalogue.families().size(), KitCatalogue.expand("*@netherite").size());
        List<KitCatalogue.Kit> union = KitCatalogue.expand("sword.*, sword.diamond, axe");
        assertEquals("the diamond sword once", 8, union.size());
        assertEquals("axe.diamond@iron", union.get(7).name());
        // every family is in "all"; the tiered ones at every tier
        List<KitCatalogue.Kit> all = KitCatalogue.expand("all");
        for (KitCatalogue.Family f : KitCatalogue.families()) {
            assertTrue(f.name(), all.stream().anyMatch(k -> k.family().equals(f.name())));
        }
        assertFalse("no elytra", all.stream().anyMatch(k -> k.itemIds().contains("elytra")));
    }

    /**
     * The ranked kits (PvPTiers' published testing kits): every item, enchantment and potion parses as the command's item
     * argument, every slot exists once, the counts are the published ones, and each kit fits a player's 36 slots.
     */
    @Test
    public void rankedKitsAreThePublishedKitsAndFit() throws Exception {
        List<KitCatalogue.Kit> ranked = KitCatalogue.expand("ranked");
        assertEquals(List.of("ranked:pot", "ranked:nethpot", "ranked:smp", "ranked:mace", "ranked:crystal.lt", "ranked:crystal.ht"),
                ranked.stream().map(KitCatalogue.Kit::name).toList());
        ItemParser parser = new ItemParser(lookup);
        for (KitCatalogue.Kit k : ranked) {
            Set<String> slots = new HashSet<>();
            int main = 0;
            for (KitCatalogue.Item i : k.items()) {
                assertTrue(k.name() + ": two items in " + i.slot(), slots.add(i.slot()));
                assertNotNull(k.name() + ": slot " + i.slot(), SlotRanges.nameToIds(i.slot()));
                ItemInput in = parser.parse(new StringReader(i.item()));
                assertEquals(i.item(), i.id(), BuiltInRegistries.ITEM.getKey(in.item().value()).getPath());
                assertTrue(k.name() + ": " + i.count() + " " + i.id(), i.count() >= 1 && i.count() <= (i.id().equals("ender_pearl") ? 16 : 64));
                if (i.slot().startsWith("hotbar.") || i.slot().startsWith("inventory.")) main++;
            }
            assertTrue(k.name() + ": " + main + " stacks", main <= 36);
            assertTrue(k.name() + ": four armour pieces", slots.containsAll(List.of("armor.head", "armor.chest", "armor.legs", "armor.feet")));
        }
        assertEquals(24, count(KitCatalogue.kit("ranked:pot"), "strong_healing"));
        assertEquals("pot fills every slot", 36, mainStacks(KitCatalogue.kit("ranked:pot")));
        assertEquals("smp fills every slot", 36, mainStacks(KitCatalogue.kit("ranked:smp")));
        assertEquals(15, count(KitCatalogue.kit("ranked:nethpot"), "strong_healing"));
        assertEquals("3 totems", 3, count(KitCatalogue.kit("ranked:nethpot"), "totem_of_undying"));
        assertEquals("11 sets", 11, count(KitCatalogue.kit("ranked:smp"), "strong_strength"));
        assertEquals("3 stacks of pearls", 48, count(KitCatalogue.kit("ranked:smp"), "ender_pearl"));
        assertEquals(14, count(KitCatalogue.kit("ranked:crystal.lt"), "totem_of_undying"));
        assertEquals(8, count(KitCatalogue.kit("ranked:crystal.ht"), "totem_of_undying"));
        assertEquals("at most 64 anchors", 64, count(KitCatalogue.kit("ranked:crystal.lt"), "respawn_anchor"));
        assertEquals("one blast protection piece", 1, count(KitCatalogue.kit("ranked:crystal.lt"), "blast_protection"));
        assertFalse("no elytra in the mace kit", KitCatalogue.kit("ranked:mace").itemIds().contains("elytra"));
        assertTrue(KitCatalogue.kit("ranked:smp").commands().contains(
                "item replace entity {p} armor.feet with netherite_boots[enchantments={protection:4,unbreaking:3,mending:1,feather_falling:4}]"));
        assertEquals(1, KitCatalogue.expand("ranked:pot").size());
        assertEquals("ranked kits are not in everything", 0, KitCatalogue.expand("everything").stream().filter(k -> k.name().startsWith("ranked:")).count());
        assertThrows(IllegalArgumentException.class, () -> KitCatalogue.kit("ranked:pot@iron"));
        assertThrows(IllegalArgumentException.class, () -> KitCatalogue.kit("ranked:uhc"));
    }

    /** How many of the kit's items (summing counts) contain {@code what} in their item text. */
    private static int count(KitCatalogue.Kit k, String what) {
        int n = 0;
        for (KitCatalogue.Item i : k.items()) if (i.item().contains(what)) n += i.count();
        return n;
    }

    private static int mainStacks(KitCatalogue.Kit k) {
        return (int) k.items().stream().filter(i -> i.slot().startsWith("hotbar.") || i.slot().startsWith("inventory.")).count();
    }
}

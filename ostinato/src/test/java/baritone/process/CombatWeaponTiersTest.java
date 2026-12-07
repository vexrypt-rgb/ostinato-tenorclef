package baritone.process;

import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * Ostinato: the combat code's weapon tier lists hold every sword, axe and spear the game has. A tier missing from a list
 * is a weapon the bot never draws: the academy's curriculum-1 found copper swords fighting barehanded (0 of 4 decided).
 */
public class CombatWeaponTiersTest {

    @BeforeClass
    public static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static List<String> registry(String suffix) {
        List<String> out = new ArrayList<>();
        for (Item i : BuiltInRegistries.ITEM) {
            String id = BuiltInRegistries.ITEM.getKey(i).getPath();
            if (id.endsWith(suffix) && !id.contains("pickaxe")) out.add(id);
        }
        out.sort(null);
        return out;
    }

    private static List<String> ids(Item[] tiers) {
        List<String> out = new ArrayList<>();
        for (Item i : tiers) out.add(BuiltInRegistries.ITEM.getKey(i).getPath());
        out.sort(null);
        return out;
    }

    @Test
    public void everySwordAxeAndSpearIsATier() {
        assertEquals(registry("_sword"), ids(CombatInventory.SWORDS));
        assertEquals(registry("_axe"), ids(CombatInventory.AXES));
        assertEquals(registry("_spear"), ids(CombatInventory.SPEARS));
    }

    @Test
    public void tiersHaveNoRepeats() {
        for (Item[] tiers : List.of(CombatInventory.SWORDS, CombatInventory.AXES, CombatInventory.SPEARS)) {
            assertEquals(tiers.length, Arrays.stream(tiers).distinct().count());
        }
    }
}

package baritone.process;

import baritone.headless.HeadlessChunkStore;
import baritone.headless.HeadlessLevel;
import baritone.headless.HeadlessPlayer;
import baritone.headless.HeadlessRegistries;
import baritone.headless.HeadlessRuntime;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.assertEquals;

/**
 * Ostinato: the crystal and anchor forecast ({@link CombatGeometry#blast}) follows vanilla's order for a player: the
 * difficulty scales the explosion (Player.hurtServer; explosion, player_explosion and bad_respawn_point all scale
 * "always"), then armour (CombatRules.getDamageAfterAbsorb), then Resistance and the armour's damage_protection
 * (LivingEntity.getDamageAfterMagicAbsorb: Protection 1 a level, Blast Protection 2). Before, it stopped after armour
 * and read Normal: a crystal 3 blocks from a Protection IV netherite player on Easy was forecast at 36.4 and lands 2.5.
 * The numbers below are worked by hand from those vanilla formulas, not from the code under test.
 */
public class CombatBlastForecastTest {

    private static RegistryAccess.Frozen access;

    @BeforeClass
    public static void boot() {
        HeadlessRuntime.ensureBootstrapped();
        access = HeadlessRuntime.sharedRegistries();
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(net.minecraft.data.registries.VanillaRegistries.createWorldLookup());
        }
    }

    /** A player in open air at the origin of an empty chunk, with netherite's armour and toughness and the given enchantments. */
    private static HeadlessPlayer player(Difficulty difficulty, boolean enchanted) {
        HeadlessChunkStore store = new HeadlessChunkStore();
        store.setDimension(-64, 384);
        store.createEmptyChunk(0, 0);
        HeadlessLevel level = HeadlessLevel.create(store, access);
        level.setDifficulty(difficulty, false);
        HeadlessPlayer p = new HeadlessPlayer(level, new GameProfile(UUID.randomUUID(), "P"));
        p.setPos(8.5, 0, 8.5);
        p.getAttribute(Attributes.ARMOR).setBaseValue(20); // netherite: 3 + 8 + 6 + 3
        p.getAttribute(Attributes.ARMOR_TOUGHNESS).setBaseValue(12);
        if (enchanted) {
            var ench = net.minecraft.data.registries.VanillaRegistries.createWorldLookup().lookupOrThrow(Registries.ENCHANTMENT);
            for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                ItemStack st = new ItemStack(Items.NETHERITE_CHESTPLATE);
                st.enchant(ench.getOrThrow(slot == EquipmentSlot.LEGS ? Enchantments.BLAST_PROTECTION : Enchantments.PROTECTION), 4);
                p.setItemSlot(slot, st);
            }
        }
        return p;
    }

    // impact 0.75 at 3 of 12: (0.5625 + 0.75) / 2 * 7 * 12 + 1 = 56.125 raw
    private static final Vec3 THREE_AWAY = new Vec3(8.5, 0, 11.5);

    @Test
    public void normalWithoutEnchantmentsIsArmourAlone() {
        // armour: 20 - 56.125 / (2 + 12 / 4) = 8.775 -> 35.1%: 56.125 * 0.649 = 36.425
        assertEquals(36.425f, CombatGeometry.blast(player(Difficulty.NORMAL, false), THREE_AWAY, 12), 0.01f);
    }

    @Test
    public void easyHalvesTheBlastBeforeArmour() {
        // Easy: 56.125 / 2 + 1 = 29.0625; armour 20 - 5.8125 = 14.1875 -> 56.75%: 12.570
        assertEquals(12.570f, CombatGeometry.blast(player(Difficulty.EASY, false), THREE_AWAY, 12), 0.01f);
        // Hard: 84.1875; armour 20 - 16.8375 = 3.1625, floored at 4 (4 / 25 = 16%) -> 70.718
        assertEquals(70.718f, CombatGeometry.blast(player(Difficulty.HARD, false), THREE_AWAY, 12), 0.01f);
        assertEquals("peaceful hurts nobody", 0f, CombatGeometry.blast(player(Difficulty.PEACEFUL, false), THREE_AWAY, 12), 0f);
    }

    @Test
    public void protectionAndBlastProtectionTakeTheirShareAfterArmour() {
        // Protection IV x3 (12) + Blast Protection IV (8) = 20 points, the cap: 80% off the armoured 36.425 -> 7.285
        HeadlessPlayer normal = player(Difficulty.NORMAL, true);
        assertEquals(20f, CombatGeometry.explosionProtection(normal), 0f);
        assertEquals(7.285f, CombatGeometry.blast(normal, THREE_AWAY, 12), 0.01f);
        // the ranked crystal kits on the academy's Easy server: 12.570 * 0.2
        assertEquals(2.514f, CombatGeometry.blast(player(Difficulty.EASY, true), THREE_AWAY, 12), 0.01f);
    }
}

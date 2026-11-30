package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static adris.altoclef.tasks.brewing.BrewHarness.bottle;
import static adris.altoclef.tasks.brewing.BrewHarness.item;
import static adris.altoclef.tasks.brewing.BrewHarness.state;

/** Combat-kit replenishment: thresholds, exact missing batch, persistence, command grammar. */
public class CombatKitTest {

    private static final String WART = "minecraft:nether_wart";
    private static final String MELON = "minecraft:glistering_melon_slice";
    private static final String GLOWSTONE = "minecraft:glowstone_dust";
    private static final String GUNPOWDER = "minecraft:gunpowder";
    private static final String BLAZE = "minecraft:blaze_powder";

    private static CombatPotionKit.Entry entry(String potion, int below, int target) {
        return new CombatPotionKit.Entry(PotionSpecParser.parse(potion), below, target);
    }

    private static Map<PotionState, Integer> held(Object... keysAndCounts) {
        Map<PotionState, Integer> m = new HashMap<>();
        for (int i = 0; i < keysAndCounts.length; i += 2) {
            m.put(state((String) keysAndCounts[i]), (Integer) keysAndCounts[i + 1]);
        }
        return m;
    }

    @Test
    void triggersOnlyBelowTheThresholdAndBrewsExactlyUpToTheTarget() {
        CombatPotionKit kit = new CombatPotionKit(List.of(
                entry("splash healing II", 3, 6),
                entry("splash fire resistance", 2, 4)));

        // 2 healing (< 3) triggers: 4 missing. 2 fire res is not < 2, so it is left alone though under target.
        CombatKitPolicy.Report r = CombatKitPolicy.evaluate(kit, held("splash:strong_healing", 2, "splash:fire_resistance", 2));
        Assertions.assertTrue(r.needsBrewing());
        Assertions.assertEquals(4, r.totalMissing());
        Assertions.assertEquals(1, r.orders().size());
        BrewOrder o = r.orders().get(0);
        Assertions.assertEquals("splash:strong_healing", o.spec().key());
        Assertions.assertTrue(o.absolute(), "absolute: restart-safe, ends holding the target");
        Assertions.assertEquals(6, o.count());

        // Exactly at the threshold does not trigger.
        Assertions.assertFalse(CombatKitPolicy.evaluate(kit, held("splash:strong_healing", 3, "splash:fire_resistance", 2)).needsBrewing());
        // Both below.
        Assertions.assertEquals(2, CombatKitPolicy.evaluate(kit, held()).orders().size());
        Assertions.assertEquals(10, CombatKitPolicy.evaluate(kit, held()).totalMissing());
    }

    @Test
    void exactFormAndTypeCountsOnlyThePotionConfigured() {
        CombatPotionKit kit = new CombatPotionKit(List.of(entry("splash healing II", 3, 3)));
        // Drinkable strong healing, splash plain healing and lingering strong healing are different potions.
        CombatKitPolicy.Report r = CombatKitPolicy.evaluate(kit,
                held("potion:strong_healing", 3, "splash:healing", 3, "lingering:strong_healing", 3));
        Assertions.assertEquals(3, r.statuses().get(0).missing());
    }

    @Test
    void restockedIsCheckedAgainstTheFreshInventoryNotTheTimer() {
        CombatPotionKit kit = new CombatPotionKit(List.of(entry("splash healing II", 3, 6)));
        CombatKitPolicy.Report before = CombatKitPolicy.evaluate(kit, held("splash:strong_healing", 1));
        Assertions.assertFalse(CombatKitPolicy.restocked(kit, before, held("splash:strong_healing", 5)));
        Assertions.assertTrue(CombatKitPolicy.restocked(kit, before, held("splash:strong_healing", 6)));
    }

    /** Pass case 3, pure part: the kit's absolute order brews exactly the missing count and stops. */
    @Test
    void theMissingBatchIsBrewedAndNothingMore() {
        CombatPotionKit kit = new CombatPotionKit(List.of(entry("splash healing II", 3, 3)));
        CombatKitPolicy.Report r = CombatKitPolicy.evaluate(kit, held("splash:strong_healing", 1));
        BrewJob job = BrewJob.of(r.orders());

        List<BrewItemSnapshot> inv = new ArrayList<>();
        inv.add(bottle(state("splash:strong_healing")));                                 // the one already held
        inv.add(PotionState.WATER.toSnapshot());
        inv.add(PotionState.WATER.toSnapshot());
        inv.add(item(WART, 3));
        inv.add(item(MELON, 3));
        inv.add(item(GLOWSTONE, 3));
        inv.add(item(GUNPOWDER, 3));
        inv.add(item(BLAZE, 1));
        BrewHarness h = new BrewHarness(job, new int[]{3}, BrewHarness.emptyStand(inv, 0));
        Assertions.assertEquals(BrewingPolicy.DecisionKind.COMPLETE, h.run(120).kind());
        Assertions.assertEquals(3, h.countState(state("splash:strong_healing")), "exactly the target, not more");
        Assertions.assertEquals(0, h.countState(PotionState.WATER), "only the 2 missing potions were brewed from 2 bottles");
        Assertions.assertEquals(1, h.loads(WART), "one batch: one of each reagent");
        Assertions.assertEquals(1, h.loads(GLOWSTONE));
        Assertions.assertEquals(1, h.loads(GUNPOWDER));

        // Stopped cleanly: with the kit satisfied, a second evaluation is a no-op.
        Map<PotionState, Integer> now = held("splash:strong_healing", h.countState(state("splash:strong_healing")));
        Assertions.assertFalse(CombatKitPolicy.evaluate(kit, now).needsBrewing());
        Assertions.assertTrue(CombatKitPolicy.restocked(kit, r, now));
    }

    @Test
    void anEntryNoRecipeCanMakeIsRejectedWhenConfigured() {
        BrewValidationException e = Assertions.assertThrows(BrewValidationException.class, () -> entry("splash luck", 1, 3));
        Assertions.assertEquals(Code.NOT_BREWABLE, e.code());
        Assertions.assertThrows(BrewValidationException.class, () -> entry("extended strong healing", 1, 3));
        Assertions.assertThrows(BrewValidationException.class, () -> entry("splash healing II", 4, 3));
        Assertions.assertThrows(BrewValidationException.class, () -> entry("splash healing II", 0, 3));
        Assertions.assertThrows(BrewValidationException.class, () -> entry("splash healing II", 1, 28));
    }

    @Test
    void replacingAnEntryKeepsOnePerPotion() {
        CombatPotionKit kit = new CombatPotionKit(List.of(entry("splash healing II", 3, 6)))
                .with(entry("splash healing II", 2, 9))
                .with(entry("lingering swiftness", 1, 2));
        Assertions.assertEquals(2, kit.entries().size());
        Assertions.assertEquals(9, kit.entries().get(0).target());
        Assertions.assertEquals(1, kit.without(PotionSpecParser.parse("splash healing II")).entries().size());
        Assertions.assertTrue(kit.entries().get(0).isThrowable());
        Assertions.assertFalse(entry("healing", 1, 2).isThrowable());
    }

    @Test
    void storeRoundTripsAndSkipsLinesThatNoLongerParse(@TempDir Path dir) throws IOException {
        CombatKitStore store = new CombatKitStore(dir.resolve("kit.properties"));
        Assertions.assertTrue(store.load().isEmpty());
        CombatPotionKit kit = new CombatPotionKit(List.of(entry("splash healing II", 3, 6), entry("lingering extended swiftness", 1, 2)));
        store.save(kit);
        CombatPotionKit back = store.load();
        Assertions.assertEquals(kit.describe(), back.describe());
        Assertions.assertEquals("splash:strong_healing", back.entries().get(0).spec().key());

        java.nio.file.Files.writeString(dir.resolve("kit.properties"),
                "entry.0=splash:strong_healing|3|6\nentry.1=splash:luck|1|2\nentry.2=garbage\nentry.3=potion:healing|9|3\n");
        CombatPotionKit partial = store.load();
        Assertions.assertEquals(1, partial.entries().size());
        Assertions.assertEquals(3, store.skippedLines().size(), store.skippedLines().toString());
    }

    @Test
    void commandGrammar() {
        KitCommandParser.Parsed add = KitCommandParser.parse(List.of("add", "splash", "healing", "II", "below=3", "target=6"));
        Assertions.assertEquals(KitCommandParser.Action.ADD, add.action());
        Assertions.assertEquals("splash:strong_healing", add.spec().key());
        Assertions.assertEquals(3, add.below());
        Assertions.assertEquals(6, add.target());

        KitCommandParser.Parsed spoken = KitCommandParser.parse(List.of("add", "extended", "fire_resistance", "below", "2", "target", "4"));
        Assertions.assertEquals("potion:long_fire_resistance", spoken.spec().key());
        Assertions.assertEquals(2, spoken.below());

        KitCommandParser.Parsed defaults = KitCommandParser.parse(List.of("add", "splash", "healing", "II", "target=4"));
        Assertions.assertEquals(4, defaults.below(), "below defaults to the target");

        KitCommandParser.Parsed stock = KitCommandParser.parse(List.of("stock", "at", "1", "2", "3", "radius=5"));
        Assertions.assertEquals(KitCommandParser.Action.STOCK, stock.action());
        Assertions.assertTrue(stock.hasPos());
        Assertions.assertEquals(5, stock.radius());
        Assertions.assertFalse(stock.acquire());
        Assertions.assertTrue(KitCommandParser.parse(List.of("stock", "acquire")).acquire());
        Assertions.assertTrue(KitCommandParser.parse(List.of("watch", "gather", "interval=5")).acquire());
        Assertions.assertEquals(KitCommandParser.Action.WATCH, KitCommandParser.parse(List.of("watch", "interval=30")).action());
        Assertions.assertEquals(30, KitCommandParser.parse(List.of("watch", "interval=30")).intervalSeconds());

        Assertions.assertThrows(IllegalArgumentException.class, () -> KitCommandParser.parse(List.of("add", "splash", "healing", "II")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> KitCommandParser.parse(List.of("add", "extended", "strong", "healing", "target=3")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> KitCommandParser.parse(List.of("frobnicate")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> KitCommandParser.parse(List.of("list", "extra")));
    }
}

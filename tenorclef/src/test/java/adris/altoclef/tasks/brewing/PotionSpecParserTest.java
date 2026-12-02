package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;

/** Wording to exact potion type, and the upfront legality gate. */
public class PotionSpecParserTest {

    private static String key(String text) {
        return PotionSpecParser.parse(text).key();
    }

    private static Code rejects(String text) {
        BrewValidationException e = Assertions.assertThrows(BrewValidationException.class, () -> PotionSpecParser.parse(text), text);
        return e.code();
    }

    @Test
    void resolvesNaturalNamesTiersAndForms() {
        Assertions.assertEquals("splash:strong_healing", key("Splash Potion of Healing II"));
        Assertions.assertEquals("splash:strong_healing", key("splash strong healing"));
        Assertions.assertEquals("potion:long_fire_resistance", key("extended fire resistance"));
        Assertions.assertEquals("potion:long_fire_resistance", key("Fire Resistance 8:00"));
        Assertions.assertEquals("potion:fire_resistance", key("Fire Resistance 3:00"));
        Assertions.assertEquals("lingering:strong_swiftness", key("lingering swiftness II"));
        Assertions.assertEquals("potion:strong_slowness", key("slowness IV"));
        Assertions.assertEquals("potion:healing", key("healing"));
        Assertions.assertEquals("potion:healing", key("ordinary potion of healing"));
        Assertions.assertEquals("potion:long_night_vision", key("long night vision"));
        Assertions.assertEquals("potion:long_water_breathing", key("prolonged water_breathing"));
        Assertions.assertEquals("potion:strong_turtle_master", key("strong turtle master"));
        Assertions.assertEquals("potion:strong_turtle_master", key("strong turtle master 0:20"));
        Assertions.assertEquals("potion:long_turtle_master", key("turtle master IV 0:40"));
        Assertions.assertEquals("potion:long_fire_resistance", key("extended fire resistance I"));
        Assertions.assertEquals("potion:long_slowness", key("extended slowness I"));
        Assertions.assertEquals("potion:strong_harming", key("harming II"));
        Assertions.assertEquals("potion:awkward", key("awkward potion"));
    }

    @Test
    void resolvesRegistryStyleIds() {
        Assertions.assertEquals("splash:strong_healing", key("splash_potion{strong_healing}"));
        Assertions.assertEquals("potion:long_night_vision", key("minecraft:potion[minecraft:long_night_vision]"));
        Assertions.assertEquals("lingering:regeneration", key("lingering_potion{potion=minecraft:regeneration}"));
        Assertions.assertEquals("potion:strong_healing", key("minecraft:strong_healing"));
        Assertions.assertEquals("potion:long_fire_resistance", key("long_fire_resistance"));
    }

    @Test
    void rejectsExtendedAndStrongTogetherWhateverTheWordingOrPotion() {
        Assertions.assertEquals(Code.EXTENDED_AND_STRONG, rejects("extended strong healing"));
        Assertions.assertEquals(Code.EXTENDED_AND_STRONG, rejects("strong extended swiftness"));
        Assertions.assertEquals(Code.EXTENDED_AND_STRONG, rejects("splash long strong regeneration"));
        // Even for a potion that has neither tier, the combination itself is the first thing named.
        Assertions.assertEquals(Code.EXTENDED_AND_STRONG, rejects("extended strong fire resistance"));
    }

    @Test
    void rejectsTiersThatDoNotExistForThatEffect() {
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("extended healing"));       // instant: nothing to lengthen
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("splash extended harming"));
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("strong fire resistance")); // glowstone does nothing here
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("strong night vision"));
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("strong weakness"));
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("extended luck"));
        Assertions.assertEquals(Code.NO_SUCH_TIER, rejects("strong awkward"));
        BrewValidationException e = Assertions.assertThrows(BrewValidationException.class, () -> PotionSpecParser.parse("extended healing"));
        Assertions.assertTrue(e.getMessage().contains("instant"), e.getMessage());
    }

    @Test
    void rejectsImpossibleDurationsLevelsAndFormsWithTheValidChoices() {
        Assertions.assertEquals(Code.BAD_DURATION, rejects("fire resistance 5:00"));
        Assertions.assertEquals(Code.BAD_DURATION, rejects("healing 3:00"));
        Assertions.assertEquals(Code.BAD_LEVEL, rejects("fire resistance II"));
        Assertions.assertEquals(Code.BAD_LEVEL, rejects("healing III"));
        Assertions.assertEquals(Code.CONTRADICTORY_TIER, rejects("extended fire resistance 3:00"));
        Assertions.assertEquals(Code.CONTRADICTORY_TIER, rejects("strong healing I"));
        Assertions.assertEquals(Code.CONFLICTING_FORMS, rejects("splash lingering healing"));
        Assertions.assertEquals(Code.UNKNOWN_POTION, rejects("fnord"));
        Assertions.assertEquals(Code.UNKNOWN_POTION, rejects("potion{not_a_potion}"));
        Assertions.assertEquals(Code.EMPTY_REQUEST, rejects("  "));
        BrewValidationException e = Assertions.assertThrows(BrewValidationException.class, () -> PotionSpecParser.parse("fire resistance 5:00"));
        Assertions.assertTrue(e.getMessage().contains("8:00") && e.getMessage().contains("3:00"), e.getMessage());
    }

    @Test
    void jobsRejectPotionsNoRecipeReaches() {
        BrewValidationException luck = Assertions.assertThrows(BrewValidationException.class,
                () -> BrewJob.of(List.of(BrewOrder.of(PotionSpecParser.parse("splash luck"), 3))));
        Assertions.assertEquals(Code.NOT_BREWABLE, luck.code());
        BrewValidationException water = Assertions.assertThrows(BrewValidationException.class,
                () -> BrewJob.of(List.of(BrewOrder.of(PotionSpecParser.parse("water"), 3))));
        Assertions.assertEquals(Code.NOT_A_PRODUCT, water.code());
        BrewValidationException dup = Assertions.assertThrows(BrewValidationException.class,
                () -> BrewJob.of(List.of(BrewOrder.of(PotionSpecParser.parse("healing"), 3), BrewOrder.of(PotionSpecParser.parse("healing"), 3))));
        Assertions.assertEquals(Code.CONTRADICTORY_TIER, dup.code());
        Assertions.assertThrows(BrewValidationException.class, () -> BrewOrder.of(PotionSpecParser.parse("healing"), 0));
    }

    @Test
    void displayNamesMatchTheGameTooltips() {
        Assertions.assertEquals("Splash Potion of Healing II", PotionSpecParser.parse("splash healing II").displayName());
        Assertions.assertEquals("Potion of Fire Resistance (8:00)", PotionSpecParser.parse("extended fire resistance").displayName());
        Assertions.assertEquals("Potion of Fire Resistance (3:00)", PotionSpecParser.parse("fire resistance").displayName());
        Assertions.assertEquals("Potion of Healing", PotionSpecParser.parse("healing").displayName());
        Assertions.assertEquals("Lingering Potion of Turtle Master VI",
                PotionSpecParser.parse("lingering strong turtle master").displayName());
    }
}

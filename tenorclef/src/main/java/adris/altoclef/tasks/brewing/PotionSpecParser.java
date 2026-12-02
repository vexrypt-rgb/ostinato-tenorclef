package adris.altoclef.tasks.brewing;

import adris.altoclef.tasks.brewing.BrewValidationException.Code;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns player wording into one exact {@link PotionSpec} and rejects anything MC 26.3 cannot produce, naming the rule:
 * <pre>
 *   splash healing II            Splash Potion of Healing II
 *   extended fire resistance     Potion of Fire Resistance (8:00)
 *   fire resistance 8:00         the same, by duration
 *   lingering strong swiftness   Lingering Potion of Swiftness II
 *   splash_potion{strong_healing}, minecraft:long_night_vision
 * </pre>
 * A bare number is never read as a tier, so it stays free to mean "how many".
 */
public final class PotionSpecParser {

    private static final Pattern BRACKET = Pattern.compile(
            "^(?:minecraft:)?(splash_potion|lingering_potion|potion)\\s*[\\[{(]\\s*(?:potion\\s*=\\s*)?\"?(?:minecraft:)?([a-z_]+)\"?\\s*[\\]})]$");
    private static final Pattern DURATION = Pattern.compile("^(\\d{1,2}):(\\d{2})$");
    private static final Pattern ROMAN = Pattern.compile("^(i|ii|iii|iv|v|vi)$");
    private static final Set<String> NOISE = Set.of("of", "the", "a", "an", "potion", "potions", "ordinary", "normal",
            "plain", "regular", "base", "tier", "level", "bottle");
    private static final Set<String> EXTENDED_WORDS = Set.of("extended", "extend", "long", "prolonged", "longer");
    private static final Set<String> STRONG_WORDS = Set.of("strong", "stronger", "upgraded", "enhanced", "amplified");

    private PotionSpecParser() {
    }

    public static PotionSpec parse(List<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            throw new BrewValidationException(Code.EMPTY_REQUEST, "Missing potion name");
        }
        return parse(String.join(" ", tokens));
    }

    public static PotionSpec parse(String text) {
        if (text == null || text.isBlank()) {
            throw new BrewValidationException(Code.EMPTY_REQUEST, "Missing potion name");
        }
        String raw = text.trim().toLowerCase(Locale.ROOT);

        Matcher bracket = BRACKET.matcher(raw);
        if (bracket.matches()) {
            return exact(bracket.group(1), bracket.group(2), text);
        }

        String form = PotionState.POTION;
        boolean formSet = false;
        EnumSet<PotionCatalog.Tier> tiers = EnumSet.noneOf(PotionCatalog.Tier.class);
        Integer durationTicks = null;
        String numeral = null;
        List<String> nameWords = new ArrayList<>();

        for (String word : raw.replace("minecraft:", "").split("[\\s_,\\-]+")) {
            if (word.isEmpty()) continue;
            if (word.equals("splash") || word.equals("lingering")) {
                String f = word.equals("splash") ? PotionState.SPLASH : PotionState.LINGERING;
                if (formSet && !form.equals(f)) {
                    throw new BrewValidationException(Code.CONFLICTING_FORMS,
                            "'" + text.trim() + "' asks for both splash and lingering; a bottle is one or the other");
                }
                form = f;
                formSet = true;
            } else if (EXTENDED_WORDS.contains(word)) {
                tiers.add(PotionCatalog.Tier.EXTENDED);
            } else if (STRONG_WORDS.contains(word)) {
                tiers.add(PotionCatalog.Tier.STRONG);
            } else if (NOISE.contains(word)) {
                continue;
            } else if (DURATION.matcher(word).matches()) {
                Matcher d = DURATION.matcher(word);
                d.matches();
                durationTicks = (Integer.parseInt(d.group(1)) * 60 + Integer.parseInt(d.group(2))) * 20;
            } else if (ROMAN.matcher(word).matches()) {
                numeral = word.toUpperCase(Locale.ROOT);
            } else {
                nameWords.add(word);
            }
        }

        if (nameWords.isEmpty()) {
            throw new BrewValidationException(Code.UNKNOWN_POTION,
                    "No potion type in '" + text.trim() + "' (try healing, fire_resistance, swiftness ...)");
        }
        String family = resolveFamily(nameWords, text);

        // Mutual exclusion is a property of the words alone: no potion type is both extended and strong.
        if (tiers.contains(PotionCatalog.Tier.EXTENDED) && tiers.contains(PotionCatalog.Tier.STRONG)) {
            throw new BrewValidationException(Code.EXTENDED_AND_STRONG,
                    "'" + text.trim() + "' asks for extended and strong together: redstone lengthens a potion and glowstone "
                            + "strengthens it, but no 26.3 potion type has both");
        }

        // Duration and level words are tier constraints; intersect them with any explicit tier word so valid
        // combinations like "extended fire resistance I" or "strong turtle master 0:20" resolve cleanly while
        // genuine contradictions like "extended fire resistance 3:00" or "strong healing I" are rejected.
        EnumSet<PotionCatalog.Tier> allowed = tiers.isEmpty()
                ? EnumSet.copyOf(PotionCatalog.tiersOf(family))
                : EnumSet.copyOf(tiers);
        if (durationTicks != null) {
            EnumSet<PotionCatalog.Tier> byDur = tiersByDuration(family, durationTicks);
            allowed.retainAll(byDur);
            if (allowed.isEmpty()) {
                throw new BrewValidationException(Code.CONTRADICTORY_TIER,
                        "'" + text.trim() + "' names conflicting tiers for " + family);
            }
        }
        if (numeral != null) {
            EnumSet<PotionCatalog.Tier> byNum = tiersByNumeral(family, numeral);
            allowed.retainAll(byNum);
            if (allowed.isEmpty()) {
                throw new BrewValidationException(Code.CONTRADICTORY_TIER,
                        "'" + text.trim() + "' names conflicting tiers for " + family);
            }
        }
        PotionCatalog.Tier tier = allowed.contains(PotionCatalog.Tier.BASE)
                ? PotionCatalog.Tier.BASE
                : allowed.iterator().next();

        Optional<String> id = PotionCatalog.idFor(family, tier);
        if (id.isEmpty()) {
            throw new BrewValidationException(Code.NO_SUCH_TIER, noTierMessage(family, tier));
        }
        return new PotionSpec(new PotionState(form, id.get()));
    }

    private static PotionSpec exact(String formWord, String potionId, String original) {
        String form = switch (formWord) {
            case "splash_potion" -> PotionState.SPLASH;
            case "lingering_potion" -> PotionState.LINGERING;
            default -> PotionState.POTION;
        };
        String id = "minecraft:" + potionId;
        if (!PotionCatalog.isKnown(id)) {
            throw new BrewValidationException(Code.UNKNOWN_POTION, "Unknown potion type '" + potionId + "' in '" + original.trim() + "'");
        }
        return new PotionSpec(new PotionState(form, id));
    }

    private static String resolveFamily(List<String> nameWords, String original) {
        String joined = String.join("_", nameWords);
        Optional<String> direct = PotionCatalog.familyForAlias(joined);
        if (direct.isPresent()) return direct.get();
        throw unknown(joined, original);
    }

    private static BrewValidationException unknown(String name, String original) {
        return new BrewValidationException(Code.UNKNOWN_POTION,
                "Unknown potion '" + name + "' in '" + original.trim() + "'. Known types: "
                        + String.join(", ", PotionCatalog.families()));
    }

    private static EnumSet<PotionCatalog.Tier> tiersByDuration(String family, int ticks) {
        EnumSet<PotionCatalog.Tier> matched = EnumSet.noneOf(PotionCatalog.Tier.class);
        List<String> offered = new ArrayList<>();
        for (PotionCatalog.Tier t : PotionCatalog.tiersOf(family)) {
            PotionCatalog.Info info = PotionCatalog.info(PotionCatalog.idFor(family, t).orElseThrow()).orElseThrow();
            if (info.durationTicks() == ticks && info.durationTicks() > 0) {
                matched.add(t);
            }
            if (info.durationTicks() > 0) offered.add(info.durationText() + " (" + t.word() + ")");
        }
        if (!matched.isEmpty()) {
            return matched;
        }
        int sec = ticks / 20;
        String asked = (sec / 60) + ":" + String.format(Locale.ROOT, "%02d", sec % 60);
        throw new BrewValidationException(Code.BAD_DURATION,
                "No " + family + " potion lasts " + asked + (offered.isEmpty()
                        ? " (it is an instant or effect-less potion)" : "; available durations: " + String.join(", ", offered)));
    }

    private static EnumSet<PotionCatalog.Tier> tiersByNumeral(String family, String numeral) {
        EnumSet<PotionCatalog.Tier> matched = EnumSet.noneOf(PotionCatalog.Tier.class);
        List<String> offered = new ArrayList<>();
        for (PotionCatalog.Tier t : PotionCatalog.tiersOf(family)) {
            PotionCatalog.Info info = PotionCatalog.info(PotionCatalog.idFor(family, t).orElseThrow()).orElseThrow();
            if (info.levelLabel().equals(numeral)) {
                matched.add(t);
            }
            offered.add(info.levelLabel() + " (" + t.word() + ")");
        }
        if (!matched.isEmpty()) {
            return matched;
        }
        throw new BrewValidationException(Code.BAD_LEVEL,
                family + " has no level " + numeral + "; available levels: " + String.join(", ", offered));
    }

    private static String noTierMessage(String family, PotionCatalog.Tier tier) {
        List<PotionCatalog.Tier> have = PotionCatalog.tiersOf(family);
        boolean instant = PotionCatalog.info("minecraft:" + family).map(PotionCatalog.Info::isInstant).orElse(false);
        boolean plain = PotionCatalog.info("minecraft:" + family).map(i -> !i.isEffectPotion()).orElse(false);
        StringBuilder sb = new StringBuilder();
        if (plain) {
            sb.append(family).append(" is a plain bottle and has no ").append(tier.word()).append(" variant");
            return sb.toString();
        }
        sb.append(family).append(" has no ").append(tier.word()).append(" variant");
        if (tier == PotionCatalog.Tier.EXTENDED && instant) {
            sb.append(" (it is an instant effect, so redstone cannot lengthen it)");
        } else if (tier == PotionCatalog.Tier.EXTENDED) {
            sb.append(" (redstone does not extend it in 26.3)");
        } else if (tier == PotionCatalog.Tier.STRONG) {
            sb.append(" (glowstone does not strengthen it in 26.3)");
        }
        sb.append("; available: ").append(have.stream().map(PotionCatalog.Tier::word).toList());
        return sb.toString();
    }
}

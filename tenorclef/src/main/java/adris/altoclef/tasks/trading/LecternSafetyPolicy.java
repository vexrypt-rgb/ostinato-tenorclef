package adris.altoclef.tasks.trading;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Decides whether a lectern may be broken and replaced to reroll one specific villager.
 * <p>
 * A client cannot read a villager's job-site memory, so ownership is inferred geometrically and
 * deliberately conservatively: the lectern must be the clear nearest lectern to the target villager,
 * the target must be the clear nearest villager to the lectern, the lectern must not hold a book, and
 * the target must be an unlocked novice librarian. Anything ambiguous is refused, so a workstation that
 * may belong to a locked/traded villager (or to an unrelated build) is never touched.
 * Pure Java (no Minecraft runtime dependency).
 */
public final class LecternSafetyPolicy {

    /** Sanity bound only: ownership comes from the nearest-lectern / nearest-villager margins below (villagers idle several blocks from their lectern). */
    public static final double MAX_LECTERN_DISTANCE = 6.0;
    /** The next-nearest lectern to the villager must be at least this much farther than the chosen one. */
    public static final double LECTERN_AMBIGUITY_MARGIN = 2.0;
    /** The next-nearest villager to the lectern must be at least this much farther than the target. */
    public static final double VILLAGER_AMBIGUITY_MARGIN = 0.75;

    private LecternSafetyPolicy() {
    }

    public record Point(double x, double y, double z) {
        double distanceTo(double ox, double oy, double oz) {
            double dx = x - ox;
            double dy = y - oy;
            double dz = z - oz;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    /** A lectern block seen in the world; coordinates are block coordinates. */
    public record Lectern(int x, int y, int z, boolean hasBook) {
        Point center() {
            return new Point(x + 0.5, y + 0.5, z + 0.5);
        }
    }

    /** Another villager that could hold a claim on a lectern. */
    public record Neighbor(String id, String label, Point position, boolean locked) {
    }

    public record Verdict(boolean safe, int x, int y, int z, String reason) {
        public static Verdict safe(Lectern lectern) {
            return new Verdict(true, lectern.x(), lectern.y(), lectern.z(), "lectern " + lectern.x() + "," + lectern.y() + ","
                    + lectern.z() + " is the unambiguous workstation of the target villager");
        }

        public static Verdict unsafe(String reason) {
            return new Verdict(false, 0, 0, 0, reason);
        }
    }

    public static Verdict evaluate(MerchantRecord target,
                                   Point targetPosition,
                                   List<Lectern> lecterns,
                                   List<Neighbor> others) {
        if (!target.isLibrarian()) {
            return Verdict.unsafe(target.label() + " is not a librarian (" + target.profession() + ")");
        }
        if (!target.isInspected() || target.xp() == MerchantRecord.XP_UNKNOWN) {
            return Verdict.unsafe(target.label() + " has not been inspected, so its trade lock state is unknown");
        }
        if (target.isLocked()) {
            return Verdict.unsafe(target.label() + " is locked/traded: " + target.lockSummary());
        }
        if (lecterns == null || lecterns.isEmpty()) {
            return Verdict.unsafe("no lectern known near " + target.label());
        }
        List<Lectern> byDistance = new ArrayList<>(lecterns);
        byDistance.sort(Comparator.comparingDouble(l -> l.center().distanceTo(targetPosition.x(), targetPosition.y(), targetPosition.z())));
        Lectern chosen = byDistance.get(0);
        double chosenDist = chosen.center().distanceTo(targetPosition.x(), targetPosition.y(), targetPosition.z());
        if (chosenDist > MAX_LECTERN_DISTANCE) {
            return Verdict.unsafe("nearest lectern is " + fmt(chosenDist) + " blocks from " + target.label()
                    + " (limit " + fmt(MAX_LECTERN_DISTANCE) + ")");
        }
        if (byDistance.size() > 1) {
            Lectern second = byDistance.get(1);
            double secondDist = second.center().distanceTo(targetPosition.x(), targetPosition.y(), targetPosition.z());
            if (secondDist - chosenDist < LECTERN_AMBIGUITY_MARGIN) {
                return Verdict.unsafe("another lectern at " + second.x() + "," + second.y() + "," + second.z()
                        + " is nearly as close to " + target.label() + " (ambiguous workstation)");
            }
        }
        if (chosen.hasBook()) {
            return Verdict.unsafe("lectern at " + chosen.x() + "," + chosen.y() + "," + chosen.z()
                    + " holds a book; refusing to break a configured lectern");
        }
        if (others != null) {
            Point lc = chosen.center();
            for (Neighbor other : others) {
                if (other.id().equals(target.id())) {
                    continue;
                }
                double d = lc.distanceTo(other.position().x(), other.position().y(), other.position().z());
                if (d - chosenDist < VILLAGER_AMBIGUITY_MARGIN) {
                    return Verdict.unsafe("villager " + other.label() + (other.locked() ? " (locked)" : "")
                            + " is " + fmt(d) + " blocks from lectern " + chosen.x() + "," + chosen.y() + "," + chosen.z()
                            + " versus " + fmt(chosenDist) + " for " + target.label() + " (workstation may be theirs)");
                }
            }
        }
        return Verdict.safe(chosen);
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}

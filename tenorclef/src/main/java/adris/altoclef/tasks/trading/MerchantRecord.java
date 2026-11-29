package adris.altoclef.tasks.trading;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Everything the survey knows about one merchant, as visible to an ordinary client: the entity scan
 * (profession, level, distance) and the last merchant-screen inspection (offers, trader XP).
 * Pure Java (no Minecraft runtime dependency); mutated only by {@link VillagerTradePlanner}.
 */
public final class MerchantRecord {

    public static final int XP_UNKNOWN = -1;
    public static final String PROFESSION_LIBRARIAN = "minecraft:librarian";

    private final String id;
    private final String label;
    private double distance;
    private String profession;
    private int level = 1;
    private int xp = XP_UNKNOWN;

    private boolean inspected;
    private boolean stale;
    private long inspectedTick = -1L;
    private List<TradeOfferSnapshot> offers = Collections.emptyList();
    private boolean workstationAccess;

    private boolean unreachable;
    private String unreachableReason = "";
    private int tradeAttempts;
    private boolean restockExpired;
    private int inspections;

    private LecternSafetyPolicy.Verdict rerollVerdict;
    private int rerollsDone;

    MerchantRecord(String id, String label, double distance, String profession, int level) {
        this.id = id;
        this.label = label == null || label.isBlank() ? id : label;
        this.distance = distance;
        this.profession = normalizeProfession(profession);
        this.level = Math.max(1, level);
    }

    static String normalizeProfession(String raw) {
        if (raw == null || raw.isBlank()) {
            return "minecraft:none";
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.indexOf(':') < 0 ? "minecraft:" + s : s;
    }

    public String id() {
        return id;
    }

    /** Short human-readable tag for reports, e.g. {@code librarian#41}. */
    public String label() {
        return label;
    }

    public double distance() {
        return distance;
    }

    public String profession() {
        return profession;
    }

    public int level() {
        return level;
    }

    /** Trader XP read off the merchant screen, or {@link #XP_UNKNOWN} when never inspected. */
    public int xp() {
        return xp;
    }

    public boolean isInspected() {
        return inspected;
    }

    /** True when the cached offers must not be trusted (just traded, rerolled, or restock recheck due). */
    public boolean isStale() {
        return stale || !inspected;
    }

    public long inspectedTick() {
        return inspectedTick;
    }

    public List<TradeOfferSnapshot> offers() {
        return offers;
    }

    public boolean hasWorkstationAccess() {
        return workstationAccess;
    }

    public boolean isUnreachable() {
        return unreachable;
    }

    public String unreachableReason() {
        return unreachableReason;
    }

    public int tradeAttempts() {
        return tradeAttempts;
    }

    public boolean isRestockExpired() {
        return restockExpired;
    }

    public int inspections() {
        return inspections;
    }

    public int rerollsDone() {
        return rerollsDone;
    }

    public LecternSafetyPolicy.Verdict rerollVerdict() {
        return rerollVerdict;
    }

    /** Merchants with no trades to offer (unemployed / nitwit) are skipped by the survey. */
    public boolean hasNoTradeProfession() {
        return "minecraft:none".equals(profession) || "minecraft:nitwit".equals(profession);
    }

    public boolean isLibrarian() {
        return PROFESSION_LIBRARIAN.equals(profession);
    }

    /**
     * A villager can still lose its profession only while it is level 1 with 0 trader XP. XP is only
     * known after a screen inspection, so an uninspected villager is never treated as unlocked.
     */
    public boolean isLocked() {
        return level > 1 || (xp != XP_UNKNOWN && xp > 0);
    }

    public boolean isUnlockedNoviceLibrarian() {
        return isLibrarian() && inspected && xp == 0 && level <= 1;
    }

    /** One-line description of why this merchant's rerolling was or was not allowed. */
    public String lockSummary() {
        if (level > 1) {
            return "level " + level + " (locked)";
        }
        if (xp == XP_UNKNOWN) {
            return "xp unknown";
        }
        return xp > 0 ? "xp " + xp + " (locked, already traded)" : "unlocked novice";
    }

    void updateEntity(double distance, String profession, int level) {
        this.distance = distance;
        this.profession = normalizeProfession(profession);
        this.level = Math.max(1, level);
    }

    void applyInspection(List<TradeOfferSnapshot> offers, int xp, int level, boolean workstationAccess, long tick) {
        this.offers = offers == null ? Collections.emptyList() : List.copyOf(offers);
        this.xp = xp;
        if (level > 0) {
            this.level = level;
        }
        this.workstationAccess = workstationAccess;
        this.inspected = true;
        this.stale = false;
        this.inspectedTick = tick;
        this.inspections++;
    }

    void markStale() {
        this.stale = true;
    }

    void markUnreachable(String reason) {
        this.unreachable = true;
        this.unreachableReason = reason == null ? "" : reason;
    }

    void clearUnreachable() {
        this.unreachable = false;
        this.unreachableReason = "";
    }

    void incrementTradeAttempts() {
        tradeAttempts++;
    }

    void resetTradeAttempts() {
        tradeAttempts = 0;
    }

    void markRestockExpired() {
        restockExpired = true;
    }

    void setRerollVerdict(LecternSafetyPolicy.Verdict verdict) {
        this.rerollVerdict = verdict;
    }

    void applyRerollDone() {
        rerollsDone++;
        offers = Collections.emptyList();
        inspected = false;
        stale = true;
        xp = XP_UNKNOWN;
        restockExpired = false;
    }

    @Override
    public String toString() {
        return label + "[" + profession + " L" + level + " xp=" + (xp == XP_UNKNOWN ? "?" : xp) + "]";
    }
}

package adris.altoclef.competition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-JDK Vanilla Advancement Lockout board shared across all 3 competing factions
 * ({@code crimson}, {@code cobalt}, {@code guild}).
 *
 * <p>First faction whose bot legitimately unlocks a vanilla MC 26.3 advancement
 * (synced from real {@code ClientboundUpdateAdvancementsPacket}) claims it exclusively —
 * locking out the other two factions from scoring that advancement.
 */
public final class AdvancementLockoutBoard {

    public static final int TASK_POINTS = 5;
    public static final int GOAL_POINTS = 12;
    public static final int CHALLENGE_POINTS = 25;

    public record Claim(
            String advancementId,
            String title,
            String frameType, // TASK, GOAL, CHALLENGE
            int points,
            String faction,
            String botId,
            long claimedAtMs) {}

    private final Map<String, Claim> claims = new LinkedHashMap<>();
    private final Map<String, Integer> bonusPointsByFaction = new LinkedHashMap<>();
    private final Map<String, Integer> claimCountByFaction = new LinkedHashMap<>();

    public AdvancementLockoutBoard() {
        for (String f : List.of("crimson", "cobalt", "guild")) {
            bonusPointsByFaction.put(f, 0);
            claimCountByFaction.put(f, 0);
        }
    }

    public static int pointsForFrame(String frameType) {
        if (frameType == null) return TASK_POINTS;
        return switch (frameType.trim().toUpperCase(Locale.ROOT)) {
            case "CHALLENGE" -> CHALLENGE_POINTS;
            case "GOAL" -> GOAL_POINTS;
            default -> TASK_POINTS;
        };
    }

    /**
     * Attempts to claim a vanilla advancement lockout for {@code faction}.
     *
     * @param advId  vanilla advancement path (e.g. {@code story/enter_the_nether})
     * @param meta   {@code "<TYPE>|<Title>"} from {@code ClientboundUpdateAdvancementsPacket}
     * @return the newly recorded {@link Claim} if this faction was FIRST, or {@code null} if already locked out
     */
    public synchronized Claim tryClaim(String advId, String meta, String faction, String botId, long nowMs) {
        if (advId == null || advId.isBlank() || faction == null || faction.isBlank()) {
            return null;
        }
        String normId = advId.trim().toLowerCase(Locale.ROOT);
        if (normId.startsWith("recipes/") || claims.containsKey(normId)) {
            return null;
        }
        String frame = "TASK";
        String title = normId;
        if (meta != null && !meta.isBlank()) {
            int sep = meta.indexOf('|');
            if (sep > 0) {
                frame = meta.substring(0, sep).trim().toUpperCase(Locale.ROOT);
                title = meta.substring(sep + 1).trim();
            } else {
                title = meta.trim();
            }
        }
        int pts = pointsForFrame(frame);
        String normFaction = faction.trim().toLowerCase(Locale.ROOT);
        Claim claim = new Claim(normId, title, frame, pts, normFaction, botId == null ? "" : botId, nowMs);
        claims.put(normId, claim);
        bonusPointsByFaction.merge(normFaction, pts, Integer::sum);
        claimCountByFaction.merge(normFaction, 1, Integer::sum);
        return claim;
    }

    public synchronized int bonusPointsFor(String faction) {
        if (faction == null) return 0;
        return bonusPointsByFaction.getOrDefault(faction.trim().toLowerCase(Locale.ROOT), 0);
    }

    public synchronized int claimCountFor(String faction) {
        if (faction == null) return 0;
        return claimCountByFaction.getOrDefault(faction.trim().toLowerCase(Locale.ROOT), 0);
    }

    public synchronized int totalClaimed() {
        return claims.size();
    }

    public synchronized boolean isClaimed(String advId) {
        return advId != null && claims.containsKey(advId.trim().toLowerCase(Locale.ROOT));
    }

    public synchronized List<Claim> recentClaims(int limit) {
        List<Claim> all = new ArrayList<>(claims.values());
        Collections.reverse(all);
        if (limit > 0 && all.size() > limit) {
            return List.copyOf(all.subList(0, limit));
        }
        return List.copyOf(all);
    }
}

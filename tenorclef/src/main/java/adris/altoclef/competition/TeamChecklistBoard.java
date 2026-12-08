package adris.altoclef.competition;

//#if MC >= 260000
//$$ import baritone.api.competition.FactionId;
//$$ import baritone.api.competition.SurvivalManifest;
//#endif

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Shared per-team survival item/block checklist with claim leases, TTL expiry, and retry/backoff.
 * Tracks every unique manifest item collected by a team and computes the exact weighted score
 * (1 pt per standard item + 10% Dragon Egg bonus ONLY when secured in the team's Home Vault).
 */
public final class TeamChecklistBoard {

    public static final long DEFAULT_LEASE_MS = 90_000L;
    public static final long INITIAL_BACKOFF_MS = 30_000L;
    public static final long MAX_BACKOFF_MS = 300_000L;

    public record ClaimLease(String itemId, String botId, long claimedAtMs, long expiresAtMs) {
        public boolean isExpired(long nowMs) {
            return nowMs >= expiresAtMs;
        }
    }

    private final String factionName;
    private final List<String> orderedTargets;
    private final Set<String> manifestSet;
    private final int dragonEggWeight;
    private final Set<String> collected = new LinkedHashSet<>();
    private final Map<String, ClaimLease> leases = new LinkedHashMap<>();
    private final Map<String, Long> backoffUntil = new LinkedHashMap<>();
    private final Map<String, Integer> failCounts = new LinkedHashMap<>();
    private final List<String> recentClaims = new ArrayList<>();

    public TeamChecklistBoard(String factionName, List<String> orderedManifestIds, int dragonEggWeight) {
        this.factionName = factionName;
        this.orderedTargets = List.copyOf(orderedManifestIds);
        this.manifestSet = Set.copyOf(orderedManifestIds);
        this.dragonEggWeight = Math.max(1, dragonEggWeight);
    }

    public String factionName() {
        return factionName;
    }

    public int totalManifestItems() {
        return manifestSet.size();
    }

    public int dragonEggWeight() {
        return dragonEggWeight;
    }

    /** Records an item collected by a team bot; returns true if this is a brand-new unique item for the team. */
    public synchronized boolean markCollected(String rawItemId, String botId, long nowMs) {
        String id = normalize(rawItemId);
        if (id.isEmpty() || !manifestSet.contains(id)) {
            return false;
        }
        leases.remove(id);
        backoffUntil.remove(id);
        failCounts.remove(id);
        if (collected.add(id)) {
            recentClaims.add(0, botId + " +" + id);
            while (recentClaims.size() > 24) {
                recentClaims.remove(recentClaims.size() - 1);
            }
            return true;
        }
        return false;
    }

    /** Claims the next best uncollected, unleased, non-backed-off item matching {@code domainFilter} (or any if null). */
    public synchronized String claimNext(String botId, java.util.function.Predicate<String> filter, long nowMs) {
        evictExpiredLeases(nowMs);
        // If bot already holds a valid lease for an uncollected item, keep it
        for (ClaimLease lease : leases.values()) {
            if (lease.botId().equals(botId) && !collected.contains(lease.itemId())
                    && (filter == null || filter.test(lease.itemId()))) {
                return lease.itemId();
            }
        }
        for (String itemId : orderedTargets) {
            if ("dragon_egg".equals(itemId) || collected.contains(itemId)) {
                continue;
            }
            if (filter != null && !filter.test(itemId)) {
                continue;
            }
            if (leases.containsKey(itemId)) {
                continue;
            }
            Long waitUntil = backoffUntil.get(itemId);
            if (waitUntil != null && nowMs < waitUntil) {
                continue;
            }
            leases.put(itemId, new ClaimLease(itemId, botId, nowMs, nowMs + DEFAULT_LEASE_MS));
            return itemId;
        }
        return null;
    }

    /** Releases a bot's claim and applies exponential retry backoff when an acquisition attempt stalls/fails. */
    public synchronized void releaseWithBackoff(String itemId, String botId, long nowMs) {
        String id = normalize(itemId);
        ClaimLease existing = leases.get(id);
        if (existing != null && existing.botId().equals(botId)) {
            leases.remove(id);
        }
        int fails = failCounts.merge(id, 1, Integer::sum);
        long delay = Math.min(MAX_BACKOFF_MS, INITIAL_BACKOFF_MS * (1L << Math.min(4, fails - 1)));
        backoffUntil.put(id, nowMs + delay);
    }

    public synchronized void releaseAllForBot(String botId) {
        leases.values().removeIf(l -> l.botId().equals(botId));
    }

    public synchronized void evictExpiredLeases(long nowMs) {
        leases.values().removeIf(l -> l.isExpired(nowMs));
    }

    public synchronized int uniqueCount() {
        return collected.size();
    }

    public synchronized boolean hasCollected(String rawItemId) {
        return collected.contains(normalize(rawItemId));
    }

    public synchronized boolean isCollected(String rawItemId) {
        return hasCollected(rawItemId);
    }

    public synchronized boolean containsInManifest(String rawItemId) {
        return manifestSet.contains(normalize(rawItemId));
    }

    public synchronized Set<String> collectedSnapshot() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(collected));
    }

    public synchronized List<String> recentClaimsSnapshot() {
        return List.copyOf(recentClaims);
    }

    public synchronized int activeLeaseCount() {
        return leases.size();
    }

    /** Exact weighted score: 1 pt per unique standard item + dragonEggWeight ONLY if secured in Vault. */
    public synchronized int weightedScore(boolean dragonEggSecuredInVault) {
        int standard = 0;
        for (String id : collected) {
            if (!"dragon_egg".equals(id)) {
                standard++;
            }
        }
        return standard + (dragonEggSecuredInVault ? dragonEggWeight : 0);
    }

    private static String normalize(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (t.startsWith("minecraft:")) {
            t = t.substring("minecraft:".length());
        }
        return t;
    }

    /** Helper to sort manifest IDs using cost map (cheapest craft/gather chains first, End/rare later). */
    public static List<String> sortByCost(Collection<String> manifestIds, Map<String, Double> costMap) {
        List<String> list = new ArrayList<>(manifestIds);
        list.sort(Comparator.<String>comparingDouble(id -> costMap.getOrDefault(id, 500.0))
                .thenComparing(Comparator.naturalOrder()));
        return list;
    }
}

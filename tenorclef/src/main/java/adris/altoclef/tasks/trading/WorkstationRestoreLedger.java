package adris.altoclef.tasks.trading;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Process-wide record of lecterns this bot has broken for a reroll and not yet put back.
 * <p>
 * A reroll briefly removes a block the world owner cares about. If the task is cancelled before the lectern is
 * replaced, the entry stays here so the next villager task (or the cancel hook itself) can finish the
 * restoration instead of silently leaving a villager without its workstation. Pure Java (no Minecraft types).
 */
public final class WorkstationRestoreLedger {

    public record Entry(String worldKey, int x, int y, int z, String block, String merchantId, String facing) {
        public Entry(String worldKey, int x, int y, int z, String block, String merchantId) {
            this(worldKey, x, y, z, block, merchantId, "");
        }

        String key() {
            return worldKey + "@" + x + "," + y + "," + z;
        }
    }

    private static final Map<String, Entry> PENDING = new LinkedHashMap<>();

    private WorkstationRestoreLedger() {
    }

    public static synchronized void markBroken(Entry entry) {
        PENDING.put(entry.key(), entry);
    }

    public static synchronized void markRestored(String worldKey, int x, int y, int z) {
        PENDING.remove(new Entry(worldKey, x, y, z, "", "").key());
    }

    public static synchronized List<Entry> pendingFor(String worldKey) {
        List<Entry> result = new ArrayList<>();
        for (Entry e : PENDING.values()) {
            if (e.worldKey().equals(worldKey)) {
                result.add(e);
            }
        }
        return result;
    }

    public static synchronized boolean isEmpty() {
        return PENDING.isEmpty();
    }

    /** Test hook. */
    public static synchronized void clear() {
        PENDING.clear();
    }
}

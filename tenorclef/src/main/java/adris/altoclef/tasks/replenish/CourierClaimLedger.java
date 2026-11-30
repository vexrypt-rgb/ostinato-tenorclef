package adris.altoclef.tasks.replenish;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Shared in-flight ledger for several replenishment couriers (TenorClef policy, pure JDK).
 * <p>
 * Every courier that works the same {@code item / source chest / destination chest} reserves its share of the
 * destination deficit here before it walks anywhere, so two couriers never fetch the full deficit twice. The
 * ledger also tracks pending source withdrawals (so the source reserve is never promised twice) and short
 * visit locks on chests.
 * <p>
 * Reservations are priority-ordered by creation time: a courier may deliver at most
 * {@code freshDeficit - (undelivered reservations of OLDER couriers)}, so the sum of deliveries can never exceed the
 * deficit, and a human topping the chest up in transit only trims the younger courier.
 * <p>
 * Failover: a claim is live only while its courier heartbeats ({@code heartbeatTtlMs}) <b>and</b> keeps making progress
 * ({@code stallTtlMs}); a disconnected or wedged courier therefore loses its reservation and a peer re-derives the
 * verified deficit from a fresh chest count. Items already in the lost courier's inventory are not counted as
 * delivered.
 * <p>
 * {@link Store} makes the whole thing usable from several client processes ({@link FileStore}) or from several
 * tasks in one JVM ({@link MemoryStore}); all mutation happens inside {@link Store#transact}.
 */
public final class CourierClaimLedger {

    public static final long DEFAULT_HEARTBEAT_TTL_MS = 15_000L;
    public static final long DEFAULT_STALL_TTL_MS = 90_000L;
    /** How long an observation "the source is at its reserve" lets peers skip walking there to check. */
    public static final long SOURCE_DRY_TTL_MS = 20_000L;

    public record Claim(String id,
                        String courier,
                        String itemId,
                        String srcKey,
                        String dstKey,
                        int destQty,
                        int srcQty,
                        int carried,
                        long createdMs,
                        long heartbeatMs,
                        long progressMs) {

        Claim with(int destQty, int srcQty, int carried, long heartbeatMs, long progressMs) {
            return new Claim(id, courier, itemId, srcKey, dstKey, destQty, srcQty, carried, createdMs, heartbeatMs, progressMs);
        }
    }

    public record ChestLock(String chestKey, String courier, long heartbeatMs) {
    }

    public record DryMark(String itemId, String srcKey, String observer, long observedMs) {
    }

    /** Mutable ledger contents, only touched inside {@link Store#transact}. */
    public static final class State {
        final Map<String, Claim> claims = new LinkedHashMap<>();
        final Map<String, ChestLock> locks = new LinkedHashMap<>();
        /** "item|srcKey" -> who saw the source at or below its reserve, and when. */
        final Map<String, DryMark> dry = new LinkedHashMap<>();
        long idSeq = 0L;
        int expiredClaims = 0;
        int expiredLocks = 0;
    }

    public interface Store {
        <R> R transact(Function<State, R> fn);
    }

    /** What a courier is granted when it claims a destination deficit. */
    public record Grant(String claimId, int granted, int othersInFlight, long earliestPeerExpiryMs) {
        public boolean isEmpty() {
            return claimId == null || granted <= 0;
        }
    }

    public record Stats(int expiredClaims, int expiredLocks, int liveClaims) {
    }

    private final Store store;
    private final long heartbeatTtlMs;
    private final long stallTtlMs;

    public CourierClaimLedger(Store store) {
        this(store, DEFAULT_HEARTBEAT_TTL_MS, DEFAULT_STALL_TTL_MS);
    }

    public CourierClaimLedger(Store store, long heartbeatTtlMs, long stallTtlMs) {
        this.store = store;
        this.heartbeatTtlMs = Math.max(500L, heartbeatTtlMs);
        this.stallTtlMs = Math.max(this.heartbeatTtlMs, stallTtlMs);
    }

    public long heartbeatTtlMs() {
        return heartbeatTtlMs;
    }

    // ------------------------------------------------------------------ claims

    /**
     * Reserves up to {@code verifiedDeficit} (freshly observed destination deficit) minus what live peers already have
     * in flight to the same destination. Replaces any earlier claim this courier held for the same route.
     */
    public Grant claim(String courier, String itemId, String srcKey, String dstKey, int verifiedDeficit, long now) {
        return store.transact(s -> {
            purge(s, now);
            s.claims.values().removeIf(c -> c.courier().equals(courier) && c.itemId().equals(itemId)
                    && c.srcKey().equals(srcKey) && c.dstKey().equals(dstKey));
            int others = 0;
            long earliest = Long.MAX_VALUE;
            for (Claim c : s.claims.values()) {
                if (c.itemId().equals(itemId) && c.dstKey().equals(dstKey) && c.destQty() > 0) {
                    others += c.destQty();
                    earliest = Math.min(earliest, expiryOf(c));
                }
            }
            int granted = Math.max(0, verifiedDeficit - others);
            if (granted <= 0) {
                return new Grant(null, 0, others, earliest);
            }
            String id = "k" + (++s.idSeq);
            s.claims.put(id, new Claim(id, courier, itemId, srcKey, dstKey, granted, 0, 0, now, now, now));
            return new Grant(id, granted, others, earliest);
        });
    }

    /**
     * Largest amount the claim may deposit right now: the freshly observed deficit minus undelivered reservations of
     * OLDER live peers on the same destination. Returns -1 when the claim is gone (expired or released).
     */
    public int destAllowance(String claimId, int freshDeficit, long now) {
        return store.transact(s -> {
            purge(s, now);
            Claim me = s.claims.get(claimId);
            if (me == null) {
                return -1;
            }
            int older = 0;
            for (Claim c : s.claims.values()) {
                if (c != me && c.itemId().equals(me.itemId()) && c.dstKey().equals(me.dstKey()) && isOlder(c, me)) {
                    older += c.destQty();
                }
            }
            return Math.max(0, freshDeficit - older);
        });
    }

    /**
     * At an open source chest: how many items this claim may withdraw, given the live surplus above the reserve and the
     * pending (promised, not yet withdrawn) amounts of OLDER claims on the same source. Records it as pending.
     * Returns -1 when the claim is gone.
     */
    public int reserveSource(String claimId, int freshSurplus, long now) {
        return store.transact(s -> {
            purge(s, now);
            Claim me = s.claims.get(claimId);
            if (me == null) {
                return -1;
            }
            int older = 0;
            for (Claim c : s.claims.values()) {
                if (c != me && c.itemId().equals(me.itemId()) && c.srcKey().equals(me.srcKey()) && isOlder(c, me)) {
                    older += c.srcQty();
                }
            }
            int stillNeeded = Math.max(0, me.destQty() - me.carried());
            int allowed = Math.min(stillNeeded, Math.max(0, freshSurplus - older));
            s.claims.put(claimId, me.with(me.destQty(), allowed, me.carried(), me.heartbeatMs(), now));
            return allowed;
        });
    }

    public void recordWithdrawn(String claimId, int n, long now) {
        update(claimId, now, (c) -> c.with(c.destQty(), Math.max(0, c.srcQty() - n), c.carried() + Math.max(0, n), now, now));
    }

    public void recordCrafted(String claimId, int n, long now) {
        update(claimId, now, (c) -> c.with(c.destQty(), c.srcQty(), c.carried() + Math.max(0, n), now, now));
    }

    public void recordDelivered(String claimId, int n, long now) {
        update(claimId, now, (c) -> c.with(Math.max(0, c.destQty() - Math.max(0, n)), c.srcQty(),
                Math.max(0, c.carried() - Math.max(0, n)), now, now));
    }

    /** Drops the not-yet-withdrawn source promise (e.g. source ran dry) while keeping the destination reservation. */
    public void clearSourcePromise(String claimId, long now) {
        update(claimId, now, (c) -> c.with(c.destQty(), 0, c.carried(), now, now));
    }

    /** Marks progress (phase change, finished visit) without changing quantities. */
    public void touchProgress(String claimId, long now) {
        update(claimId, now, (c) -> c.with(c.destQty(), c.srcQty(), c.carried(), now, now));
    }

    public void release(String claimId) {
        if (claimId == null) {
            return;
        }
        store.transact(s -> s.claims.remove(claimId));
    }

    public boolean isLive(String claimId, long now) {
        if (claimId == null) {
            return false;
        }
        return store.transact(s -> {
            purge(s, now);
            return s.claims.containsKey(claimId);
        });
    }

    /** Refreshes the heartbeat of every claim and lock held by {@code courier}. */
    public void heartbeat(String courier, long now) {
        store.transact(s -> {
            purge(s, now);
            for (Map.Entry<String, Claim> e : new ArrayList<>(s.claims.entrySet())) {
                Claim c = e.getValue();
                if (c.courier().equals(courier)) {
                    s.claims.put(e.getKey(), c.with(c.destQty(), c.srcQty(), c.carried(), now, c.progressMs()));
                }
            }
            for (Map.Entry<String, ChestLock> e : new ArrayList<>(s.locks.entrySet())) {
                if (e.getValue().courier().equals(courier)) {
                    s.locks.put(e.getKey(), new ChestLock(e.getKey(), courier, now));
                }
            }
            return null;
        });
    }

    public void releaseAll(String courier) {
        store.transact(s -> {
            s.claims.values().removeIf(c -> c.courier().equals(courier));
            s.locks.values().removeIf(l -> l.courier().equals(courier));
            return null;
        });
    }

    // ------------------------------------------------------------------ chest visit locks

    /** Short exclusive visit lock so a source count is read and withdrawn from by one courier at a time. */
    public boolean tryLockChest(String chestKey, String courier, long now) {
        return store.transact(s -> {
            purge(s, now);
            ChestLock held = s.locks.get(chestKey);
            if (held != null && !held.courier().equals(courier)) {
                return false;
            }
            s.locks.put(chestKey, new ChestLock(chestKey, courier, now));
            return true;
        });
    }

    public void unlockChest(String chestKey, String courier) {
        store.transact(s -> {
            ChestLock held = s.locks.get(chestKey);
            if (held != null && held.courier().equals(courier)) {
                s.locks.remove(chestKey);
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ source-dry observations

    /** A courier saw the source at or below its reserve (just now, at an open screen or after draining it). */
    public void markSourceDry(String itemId, String srcKey, String observer, long now) {
        store.transact(s -> s.dry.put(itemId + "|" + srcKey, new DryMark(itemId, srcKey, observer, now)));
    }

    /** A courier saw surplus above the reserve (or someone returned stock): the observation no longer holds. */
    public void clearSourceDry(String itemId, String srcKey) {
        store.transact(s -> s.dry.remove(itemId + "|" + srcKey));
    }

    /** True while a recent observation (by anyone) says the source has nothing above its reserve. */
    public boolean isSourceDry(String itemId, String srcKey, long now) {
        return store.transact(s -> {
            purge(s, now);
            return s.dry.containsKey(itemId + "|" + srcKey);
        });
    }

    /**
     * True while a recent observation by ANOTHER courier says the source is dry. A courier never trusts its own old
     * observation to skip its own re-check after a backoff: it already waited, and a human may have restocked.
     */
    public boolean isSourceDryByPeer(String itemId, String srcKey, String self, long now) {
        return store.transact(s -> {
            purge(s, now);
            DryMark m = s.dry.get(itemId + "|" + srcKey);
            return m != null && !m.observer().equals(self);
        });
    }

    // ------------------------------------------------------------------ introspection

    public Stats stats(long now) {
        return store.transact(s -> {
            purge(s, now);
            return new Stats(s.expiredClaims, s.expiredLocks, s.claims.size());
        });
    }

    public List<Claim> liveClaims(long now) {
        return store.transact(s -> {
            purge(s, now);
            return new ArrayList<>(s.claims.values());
        });
    }

    /** Sum of destination quantities reserved by live claims on a destination. */
    public int inFlightToDestination(String itemId, String dstKey, long now) {
        return store.transact(s -> {
            purge(s, now);
            int sum = 0;
            for (Claim c : s.claims.values()) {
                if (c.itemId().equals(itemId) && c.dstKey().equals(dstKey)) {
                    sum += c.destQty();
                }
            }
            return sum;
        });
    }

    // ------------------------------------------------------------------ internals

    private interface ClaimEdit {
        Claim apply(Claim c);
    }

    private void update(String claimId, long now, ClaimEdit edit) {
        if (claimId == null) {
            return;
        }
        store.transact(s -> {
            purge(s, now);
            Claim c = s.claims.get(claimId);
            if (c != null) {
                s.claims.put(claimId, edit.apply(c));
            }
            return null;
        });
    }

    private static boolean isOlder(Claim a, Claim than) {
        if (a.createdMs() != than.createdMs()) {
            return a.createdMs() < than.createdMs();
        }
        return a.id().compareTo(than.id()) < 0;
    }

    /** Moment the claim stops being live unless refreshed. */
    public long expiryOf(Claim c) {
        return Math.min(c.heartbeatMs() + heartbeatTtlMs, c.progressMs() + stallTtlMs);
    }

    private void purge(State s, long now) {
        Iterator<Claim> it = s.claims.values().iterator();
        while (it.hasNext()) {
            Claim c = it.next();
            if (now >= expiryOf(c)) {
                it.remove();
                s.expiredClaims++;
            }
        }
        s.dry.values().removeIf(m -> now - m.observedMs() >= SOURCE_DRY_TTL_MS || m.observedMs() > now);
        Iterator<ChestLock> lit = s.locks.values().iterator();
        while (lit.hasNext()) {
            ChestLock l = lit.next();
            if (now >= l.heartbeatMs() + heartbeatTtlMs) {
                lit.remove();
                s.expiredLocks++;
            }
        }
    }

    // ------------------------------------------------------------------ stores

    /** In-JVM store (unit tests, several courier tasks inside one process). */
    public static final class MemoryStore implements Store {
        private final State state = new State();

        @Override
        public synchronized <R> R transact(Function<State, R> fn) {
            return fn.apply(state);
        }
    }

    /**
     * File-backed store shared by several client processes on the same machine. Each transaction takes an exclusive
     * OS lock on {@code <file>.lock}, reads the file, applies the change and replaces the file atomically.
     */
    public static final class FileStore implements Store {
        private final Path file;
        private final Path lockFile;

        public FileStore(Path file) {
            this.file = file;
            this.lockFile = file.resolveSibling(file.getFileName() + ".lock");
        }

        @Override
        public synchronized <R> R transact(Function<State, R> fn) {
            try {
                Path dir = file.toAbsolutePath().getParent();
                if (dir != null) {
                    Files.createDirectories(dir);
                }
                try (FileChannel ch = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                     FileLock ignored = ch.lock()) {
                    State s = read();
                    R result = fn.apply(s);
                    write(s);
                    return result;
                }
            } catch (IOException e) {
                throw new IllegalStateException("courier ledger I/O failed: " + e.getMessage(), e);
            }
        }

        private State read() throws IOException {
            State s = new State();
            if (!Files.isRegularFile(file)) {
                return s;
            }
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String[] p = line.split("\\|", -1);
                try {
                    if (p[0].equals("H") && p.length >= 4) {
                        s.idSeq = Long.parseLong(p[1]);
                        s.expiredClaims = Integer.parseInt(p[2]);
                        s.expiredLocks = Integer.parseInt(p[3]);
                    } else if (p[0].equals("C") && p.length >= 12) {
                        s.claims.put(p[1], new Claim(p[1], p[2], p[3], p[4], p[5],
                                Integer.parseInt(p[6]), Integer.parseInt(p[7]), Integer.parseInt(p[8]),
                                Long.parseLong(p[9]), Long.parseLong(p[10]), Long.parseLong(p[11])));
                    } else if (p[0].equals("D") && p.length >= 5) {
                        s.dry.put(p[1] + "|" + p[2], new DryMark(p[1], p[2], p[3], Long.parseLong(p[4])));
                    } else if (p[0].equals("L") && p.length >= 4) {
                        s.locks.put(p[1], new ChestLock(p[1], p[2], Long.parseLong(p[3])));
                    }
                } catch (NumberFormatException ignoredBadLine) {
                    // A torn or hand-edited line is dropped; the owning courier re-claims on its next tick.
                }
            }
            return s;
        }

        private void write(State s) throws IOException {
            List<String> lines = new ArrayList<>();
            lines.add("H|" + s.idSeq + "|" + s.expiredClaims + "|" + s.expiredLocks);
            List<Claim> sorted = new ArrayList<>(s.claims.values());
            sorted.sort(Comparator.comparing(Claim::id));
            for (Claim c : sorted) {
                lines.add("C|" + c.id() + "|" + clean(c.courier()) + "|" + clean(c.itemId()) + "|" + clean(c.srcKey())
                        + "|" + clean(c.dstKey()) + "|" + c.destQty() + "|" + c.srcQty() + "|" + c.carried()
                        + "|" + c.createdMs() + "|" + c.heartbeatMs() + "|" + c.progressMs());
            }
            for (DryMark d : s.dry.values()) {
                lines.add("D|" + clean(d.itemId()) + "|" + clean(d.srcKey()) + "|" + clean(d.observer()) + "|" + d.observedMs());
            }
            for (ChestLock l : s.locks.values()) {
                lines.add("L|" + clean(l.chestKey()) + "|" + clean(l.courier()) + "|" + l.heartbeatMs());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(tmp, lines, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }

        private static String clean(String raw) {
            return raw == null ? "" : raw.replace('|', '_').replace('\n', '_').replace('\r', '_');
        }
    }
}

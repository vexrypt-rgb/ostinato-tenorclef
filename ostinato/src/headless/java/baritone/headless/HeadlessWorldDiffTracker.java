package baritone.headless;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded, pure-Java world voxel &amp; block-diff aggregator fed strictly by headless bots' own
 * client-visible {@link HeadlessChunkStore} decoded packets (never reading server internals).
 *
 * <p>Stores at most {@link #MAX_SECTIONS} active 16x16x16 sections (LRU-evicted) and a ring buffer of
 * {@link #MAX_DIFFS} block diffs with monotonic sequence numbers, keeping JVM memory bounded under
 * continuous chunk loading and expansion.
 */
public final class HeadlessWorldDiffTracker implements HeadlessChunkStore.WorldDiffListener {

    public static final int MAX_SECTIONS = 512;
    public static final int MAX_DIFFS = 32_768;
    public static final int DEFAULT_MIN_Y = -64;
    public static final int DEFAULT_MAX_Y = 160;

    private static final short AIR_ID = 0;

    private static final class Section {
        final int sx;
        final int sy;
        final int sz;
        final short[] blocks = new short[4096];
        int nonAirCount;
        long touchedSeq;

        Section(int sx, int sy, int sz) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
        }
    }

    private record DiffEntry(long seq, int x, int y, int z, short blockId) {}

    private final int maxSections;
    private final int maxDiffs;
    private final Map<String, Short> nameToId = new HashMap<>();
    private final List<String> idToName = new ArrayList<>();
    private final LinkedHashMap<Long, Section> sections;
    private final DiffEntry[] diffRing;
    private long seq;
    private long evictedSections;
    private volatile boolean focusSet;
    private volatile int focusSx;
    private volatile int focusSy;
    private volatile int focusSz;

    /** Pins section retention &amp; snapshot ordering around the active city origin (Surface + Backrooms band). */
    public synchronized void setFocus(int worldX, int worldY, int worldZ) {
        this.focusSx = worldX >> 4;
        this.focusSy = worldY >> 4;
        this.focusSz = worldZ >> 4;
        this.focusSet = true;
    }

    /** Pins focus on first bot spawn before {@code @city start} runs so outer underground chunks never evict spawn. */
    public synchronized void setFocusIfUnset(int worldX, int worldY, int worldZ) {
        if (!this.focusSet) {
            setFocus(worldX, worldY, worldZ);
        }
    }

    private int sectionDistSq(int sx, int sy, int sz) {
        int dx = sx - focusSx;
        int dy = sy - focusSy;
        int dz = sz - focusSz;
        return dx * dx + dz * dz + dy * dy * 4;
    }

    public HeadlessWorldDiffTracker() {
        this(MAX_SECTIONS, MAX_DIFFS);
    }

    public HeadlessWorldDiffTracker(int maxSections, int maxDiffs) {
        this.maxSections = Math.max(16, maxSections);
        this.maxDiffs = Math.max(256, maxDiffs);
        this.sections = new LinkedHashMap<>(Math.min(256, this.maxSections), 0.75f, true);
        this.diffRing = new DiffEntry[this.maxDiffs];
        this.idToName.add("air");
        this.nameToId.put("air", AIR_ID);
    }

    public synchronized long currentSeq() {
        return seq;
    }

    public synchronized int sectionCount() {
        return sections.size();
    }

    public synchronized long evictedSections() {
        return evictedSections;
    }

    @Override
    public void onChunkLoaded(int cx, int cz, int minSection, PalettedContainer<BlockState>[] chunkSections) {
        if (chunkSections == null) {
            return;
        }
        for (int i = 0; i < chunkSections.length; i++) {
            PalettedContainer<BlockState> pc = chunkSections[i];
            if (pc == null || pc == HeadlessChunkStore.EMPTY_AIR_SECTION) {
                continue;
            }
            int sy = minSection + i;
            int worldY0 = sy << 4;
            if (worldY0 + 15 < DEFAULT_MIN_Y || worldY0 > DEFAULT_MAX_Y) {
                continue;
            }
            if (focusSet) {
                int dx = Math.abs(cx - focusSx);
                int dz = Math.abs(cz - focusSz);
                int dy = sy - focusSy;
                if (dx > 6 || dz > 6 || dy < -2 || dy > 2) {
                    continue;
                }
            }
            ingestSection(cx, sy, cz, pc);
        }
    }

    private void ingestSection(int sx, int sy, int sz, PalettedContainer<BlockState> pc) {
        // Pre-scan outside lock to avoid holding lock on empty sections
        short[] scratch = new short[4096];
        int nonAir = 0;
        synchronized (this) {
            for (int ly = 0; ly < 16; ly++) {
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        BlockState st = pc.get(lx, ly, lz);
                        if (st == null || st.isAir() || st.is(Blocks.VOID_AIR)) {
                            continue;
                        }
                        short id = internBlock(blockNameOf(st));
                        if (id != AIR_ID) {
                            scratch[(ly << 8) | (lz << 4) | lx] = id;
                            nonAir++;
                        }
                    }
                }
            }
            if (nonAir == 0) {
                return;
            }
            long key = sectionKey(sx, sy, sz);
            Section existing = sections.get(key);
            if (existing == null) {
                if (focusSet && sections.size() >= maxSections) {
                    int incDist = sectionDistSq(sx, sy, sz);
                    long farthestKey = -1L;
                    int farthestDist = -1;
                    for (Map.Entry<Long, Section> e : sections.entrySet()) {
                        Section cand = e.getValue();
                        int d = sectionDistSq(cand.sx, cand.sy, cand.sz);
                        if (d > farthestDist) {
                            farthestDist = d;
                            farthestKey = e.getKey();
                        }
                    }
                    if (incDist >= farthestDist) {
                        return; // Keep closer city/Backrooms sections instead of churning outer chunks
                    }
                    if (farthestKey != -1L) {
                        sections.remove(farthestKey);
                        evictedSections++;
                    }
                }
                existing = new Section(sx, sy, sz);
                putSectionWithLru(key, existing);
            }
            int wx0 = sx << 4;
            int wy0 = sy << 4;
            int wz0 = sz << 4;
            for (int idx = 0; idx < 4096; idx++) {
                short next = scratch[idx];
                if (existing.blocks[idx] != next) {
                    existing.blocks[idx] = next;
                    int ly = (idx >> 8) & 15;
                    int lz = (idx >> 4) & 15;
                    int lx = idx & 15;
                    recordDiff(wx0 + lx, wy0 + ly, wz0 + lz, next);
                }
            }
            existing.nonAirCount = nonAir;
            existing.touchedSeq = seq;
        }
    }

    @Override
    public void onBlockChanged(int x, int y, int z, BlockState state) {
        if (y < DEFAULT_MIN_Y || y > DEFAULT_MAX_Y) {
            return;
        }
        String name = (state == null || state.isAir() || state.is(Blocks.VOID_AIR))
                ? "air"
                : blockNameOf(state);
        recordBlockName(x, y, z, name);
    }

    /** Pure-Java entry point (also used by tests) to record one client-visible block change. */
    public synchronized void recordBlockName(int x, int y, int z, String blockName) {
        short id = internBlock(blockName);
        int sx = x >> 4;
        int sy = y >> 4;
        int sz = z >> 4;
        long key = sectionKey(sx, sy, sz);
        Section sec = sections.get(key);
        if (sec == null) {
            if (id == AIR_ID) {
                return;
            }
            sec = new Section(sx, sy, sz);
            putSectionWithLru(key, sec);
        }
        int idx = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
        short prev = sec.blocks[idx];
        if (prev == id) {
            return;
        }
        if (prev == AIR_ID && id != AIR_ID) {
            sec.nonAirCount++;
        } else if (prev != AIR_ID && id == AIR_ID) {
            sec.nonAirCount = Math.max(0, sec.nonAirCount - 1);
        }
        sec.blocks[idx] = id;
        recordDiff(x, y, z, id);
        sec.touchedSeq = seq;
        if (sec.nonAirCount == 0) {
            sections.remove(key);
        }
    }

    /** Full bounded snapshot JSON for {@code GET /center/world/snapshot}. */
    public synchronized JsonObject snapshotJson(int maxSectionsOut) {
        int cap = maxSectionsOut <= 0 ? maxSections : Math.min(maxSectionsOut, maxSections);
        JsonObject root = new JsonObject();
        root.addProperty("seq", seq);
        root.addProperty("sectionCount", sections.size());
        root.addProperty("evictedSections", evictedSections);
        JsonArray pal = new JsonArray();
        for (String name : idToName) {
            pal.add(name);
        }
        root.add("palette", pal);

        JsonArray secArr = new JsonArray();
        // Emit sections closest to focus (or most recently touched when focus is unset) up to cap
        List<Section> list = new ArrayList<>(sections.values());
        if (focusSet) {
            list.sort((a, b) -> {
                int da = sectionDistSq(a.sx, a.sy, a.sz);
                int db = sectionDistSq(b.sx, b.sy, b.sz);
                if (da != db) return Integer.compare(da, db);
                return Long.compare(b.touchedSeq, a.touchedSeq);
            });
        } else {
            list.sort((a, b) -> Long.compare(b.touchedSeq, a.touchedSeq));
        }
        int limit = Math.min(cap, list.size());
        for (int i = 0; i < limit; i++) {
            Section s = list.get(i);
            if (s.nonAirCount == 0) {
                continue;
            }
            JsonObject so = new JsonObject();
            so.addProperty("sx", s.sx);
            so.addProperty("sy", s.sy);
            so.addProperty("sz", s.sz);
            // Compact flat int triples [localIdx, blockId, ...] for non-air blocks only
            JsonArray cells = new JsonArray();
            for (int idx = 0; idx < 4096; idx++) {
                short id = s.blocks[idx];
                if (id != AIR_ID) {
                    cells.add(idx);
                    cells.add(id);
                }
            }
            so.add("c", cells);
            secArr.add(so);
        }
        root.add("sections", secArr);
        return root;
    }

    /** Incremental block diffs since {@code sinceSeq} for {@code GET /center/world/diffs?since=<seq>}. */
    public synchronized JsonObject diffsJson(long sinceSeq, int maxEntries) {
        int cap = maxEntries <= 0 ? 4096 : Math.min(maxEntries, maxDiffs);
        JsonObject root = new JsonObject();
        root.addProperty("seq", seq);
        long oldest = Math.max(1L, seq - maxDiffs + 1);
        boolean resetRequired = sinceSeq > 0 && sinceSeq < oldest - 1;
        root.addProperty("reset", resetRequired);
        JsonArray pal = new JsonArray();
        for (String name : idToName) {
            pal.add(name);
        }
        root.add("palette", pal);

        JsonArray diffs = new JsonArray();
        if (!resetRequired && sinceSeq < seq) {
            long start = Math.max(sinceSeq + 1, oldest);
            long end = Math.min(seq, start + cap - 1);
            for (long s = start; s <= end; s++) {
                DiffEntry d = diffRing[(int) ((s - 1) % maxDiffs)];
                if (d != null && d.seq == s) {
                    diffs.add(d.x);
                    diffs.add(d.y);
                    diffs.add(d.z);
                    diffs.add(d.blockId);
                }
            }
            root.addProperty("nextSeq", end);
        } else {
            root.addProperty("nextSeq", seq);
        }
        root.add("diffs", diffs);
        return root;
    }

    private void putSectionWithLru(long key, Section sec) {
        sections.put(key, sec);
        while (sections.size() > maxSections) {
            Iterator<Map.Entry<Long, Section>> it = sections.entrySet().iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
                evictedSections++;
            } else {
                break;
            }
        }
    }

    private void recordDiff(int x, int y, int z, short blockId) {
        seq++;
        diffRing[(int) ((seq - 1) % maxDiffs)] = new DiffEntry(seq, x, y, z, blockId);
    }

    private short internBlock(String rawName) {
        if (rawName == null || rawName.isBlank() || "air".equals(rawName) || "cave_air".equals(rawName) || "void_air".equals(rawName)) {
            return AIR_ID;
        }
        String norm = rawName.startsWith("minecraft:") ? rawName.substring("minecraft:".length()) : rawName;
        Short existing = nameToId.get(norm);
        if (existing != null) {
            return existing;
        }
        if (idToName.size() >= Short.MAX_VALUE) {
            return internBlock("stone");
        }
        short id = (short) idToName.size();
        idToName.add(norm);
        nameToId.put(norm, id);
        return id;
    }

    private static String blockNameOf(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
    }

    private static long sectionKey(int sx, int sy, int sz) {
        return (((long) (sx & 0x3FFFFF)) << 42)
                | (((long) (sy & 0xFFFFF)) << 22)
                | (sz & 0x3FFFFFL);
    }
}

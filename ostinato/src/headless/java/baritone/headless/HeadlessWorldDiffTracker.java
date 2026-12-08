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

    public static final int MAX_SECTIONS = 16_384;
    public static final int MAX_DIFFS = 65_536;
    public static final int DEFAULT_MIN_Y = -64;
    public static final int DEFAULT_MAX_Y = 256;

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
            // Keep surface + shallow caves + towers (Y=32..191) across the ENTIRE world wherever any bot roams
            // (never drop chunks horizontally by distance from spawn!), skipping deep underground stone Y<32.
            if (focusSet && (sy < 2 || sy > 11)) {
                continue;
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
            boolean wasNew = (existing == null);
            if (wasNew) {
                existing = new Section(sx, sy, sz);
                putSectionWithLru(key, existing);
            }
            if (wasNew) {
                System.arraycopy(scratch, 0, existing.blocks, 0, 4096);
                seq++;
            } else {
                int changed = 0;
                for (int idx = 0; idx < 4096; idx++) {
                    if (existing.blocks[idx] != scratch[idx]) {
                        changed++;
                    }
                }
                if (changed > 0) {
                    if (changed <= 128) {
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
                    } else {
                        System.arraycopy(scratch, 0, existing.blocks, 0, 4096);
                        seq++;
                    }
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

    /** Full bounded snapshot JSON for {@code GET /center/world/snapshot} (direct tests). */
    public synchronized JsonObject snapshotJson(int maxSectionsOut) {
        return com.google.gson.JsonParser.parseString(snapshotJsonString(maxSectionsOut, null, null, null)).getAsJsonObject();
    }

    public synchronized String snapshotJsonString(int maxSectionsOut) {
        return snapshotJsonString(maxSectionsOut, null, null, null);
    }

    public synchronized String snapshotJsonString(int maxSectionsOut, Integer camWorldX, Integer camWorldY, Integer camWorldZ) {
        return snapshotJsonString(maxSectionsOut, camWorldX, camWorldY, camWorldZ, List.of());
    }

    /**
     * Zero-Gson streaming JSON serializer for {@code GET /center/world/snapshot}.
     * Combines camera-centered surface sections around {@code (camX, camY, camZ)} WITH live 3x3 chunk
     * islands around every active bot in {@code botSectionAnchors} so far-out bots always render terrain
     * under their feet even when the camera is zoomed out at spawn.
     */
    public synchronized String snapshotJsonString(int maxSectionsOut, Integer camWorldX, Integer camWorldY, Integer camWorldZ,
                                                  List<int[]> botSectionAnchors) {
        int cap = maxSectionsOut <= 0 ? maxSections : Math.min(maxSectionsOut, maxSections);
        boolean[] opaque = new boolean[idToName.size()];
        boolean[] water = new boolean[idToName.size()];
        for (int i = 1; i < idToName.size(); i++) {
            String n = idToName.get(i);
            if ("water".equals(n)) {
                water[i] = true;
            } else if (!isNonOpaqueBlock(n)) {
                opaque[i] = true;
            }
        }
        final boolean hasAnchor = (camWorldX != null && camWorldZ != null) || focusSet;
        final int anchorSx = camWorldX != null ? (camWorldX >> 4) : focusSx;
        final int anchorSy = camWorldY != null ? (camWorldY >> 4) : (focusSet ? focusSy : 4);
        final int anchorSz = camWorldZ != null ? (camWorldZ >> 4) : focusSz;

        // 1. Reserve up to 45% of snapshot slots round-robin for active bots' live surface islands,
        // prioritizing the FARTHEST bots from the camera first (near-camera bots are already covered by step 2).
        List<Section> selected = new ArrayList<>(Math.min(cap, sections.size()));
        java.util.HashSet<Long> seenKeys = new java.util.HashSet<>();
        if (botSectionAnchors != null && !botSectionAnchors.isEmpty()) {
            List<int[]> sortedAnchors = new ArrayList<>(botSectionAnchors);
            sortedAnchors.sort((a, b) -> {
                if (a == null || a.length < 3) return 1;
                if (b == null || b.length < 3) return -1;
                int da = (a[0] - anchorSx) * (a[0] - anchorSx) + (a[2] - anchorSz) * (a[2] - anchorSz);
                int db = (b[0] - anchorSx) * (b[0] - anchorSx) + (b[2] - anchorSz) * (b[2] - anchorSz);
                return Integer.compare(db, da); // farthest bots first!
            });
            int botBudget = Math.min(cap * 45 / 100, Math.max(64, sortedAnchors.size() * 10));
            int[][] ringOffsets = {
                    {0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1},
                    {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
            };
            outer:
            for (int[] off : ringOffsets) {
                for (int dy : new int[]{0, 1, -1}) {
                    for (int[] a : sortedAnchors) {
                        if (selected.size() >= botBudget) break outer;
                        if (a == null || a.length < 3) continue;
                        int sx = a[0] + off[0];
                        int sy = a[1] + dy;
                        int sz = a[2] + off[1];
                        long k = sectionKey(sx, sy, sz);
                        if (!seenKeys.contains(k)) {
                            Section s = sections.get(k);
                            if (s != null && s.nonAirCount > 0) {
                                seenKeys.add(k);
                                selected.add(s);
                            }
                        }
                    }
                }
            }
        }

        // 2. Fill remaining slots with surface-band sections closest to camera focus
        List<Section> remaining = new ArrayList<>(sections.size());
        for (Map.Entry<Long, Section> e : sections.entrySet()) {
            if (!seenKeys.contains(e.getKey()) && e.getValue().nonAirCount > 0) {
                remaining.add(e.getValue());
            }
        }
        if (hasAnchor) {
            remaining.sort((a, b) -> {
                int aBand = (a.sy >= anchorSy - 1 && a.sy <= anchorSy + 1) ? 0 : 1;
                int bBand = (b.sy >= anchorSy - 1 && b.sy <= anchorSy + 1) ? 0 : 1;
                if (aBand != bBand) return Integer.compare(aBand, bBand);
                int dxa = a.sx - anchorSx, dza = a.sz - anchorSz;
                int dxb = b.sx - anchorSx, dzb = b.sz - anchorSz;
                int ha = dxa * dxa + dza * dza;
                int hb = dxb * dxb + dzb * dzb;
                if (ha != hb) return Integer.compare(ha, hb);
                int dya = a.sy - anchorSy, dyb = b.sy - anchorSy;
                int da = ha + dya * dya * 4;
                int db = hb + dyb * dyb * 4;
                if (da != db) return Integer.compare(da, db);
                return Long.compare(b.touchedSeq, a.touchedSeq);
            });
        } else {
            remaining.sort((a, b) -> Long.compare(b.touchedSeq, a.touchedSeq));
        }
        for (Section s : remaining) {
            if (selected.size() >= cap) break;
            selected.add(s);
        }
        List<Section> list = selected;

        StringBuilder sb = new StringBuilder(65536);
        sb.append("{\"seq\":").append(seq)
                .append(",\"sectionCount\":").append(sections.size())
                .append(",\"evictedSections\":").append(evictedSections)
                .append(",\"palette\":[");
        for (int i = 0; i < idToName.size(); i++) {
            if (i > 0) sb.append(',');
            appendJsonString(sb, idToName.get(i));
        }
        sb.append("],\"sections\":[");
        int limit = Math.min(cap, list.size());
        int emittedSections = 0;
        for (int i = 0; i < limit; i++) {
            Section s = list.get(i);
            if (s.nonAirCount == 0) {
                continue;
            }
            short[] b = s.blocks;
            Section sPx = sections.get(sectionKey(s.sx + 1, s.sy, s.sz));
            Section sNx = sections.get(sectionKey(s.sx - 1, s.sy, s.sz));
            Section sPy = sections.get(sectionKey(s.sx, s.sy + 1, s.sz));
            Section sNy = sections.get(sectionKey(s.sx, s.sy - 1, s.sz));
            Section sPz = sections.get(sectionKey(s.sx, s.sy, s.sz + 1));
            Section sNz = sections.get(sectionKey(s.sx, s.sy, s.sz - 1));
            short[] bPx = sPx != null ? sPx.blocks : null;
            short[] bNx = sNx != null ? sNx.blocks : null;
            short[] bPy = sPy != null ? sPy.blocks : null;
            short[] bNy = sNy != null ? sNy.blocks : null;
            short[] bPz = sPz != null ? sPz.blocks : null;
            short[] bNz = sNz != null ? sNz.blocks : null;

            int secStartLen = sb.length();
            if (emittedSections > 0) sb.append(',');
            sb.append("{\"sx\":").append(s.sx)
                    .append(",\"sy\":").append(s.sy)
                    .append(",\"sz\":").append(s.sz)
                    .append(",\"c\":[");
            boolean firstCell = true;
            for (int ly = 0; ly < 16; ly++) {
                int yOff = ly << 8;
                for (int lz = 0; lz < 16; lz++) {
                    int zOff = lz << 4;
                    int yzOff = yOff | zOff;
                    for (int lx = 0; lx < 16; lx++) {
                        int idx = yzOff | lx;
                        short id = b[idx];
                        if (id == AIR_ID) {
                            continue;
                        }
                        if (opaque[id] || water[id]) {
                            short nPx = lx < 15 ? b[idx + 1] : (bPx != null ? bPx[yzOff] : 0);
                            short nNx = lx > 0 ? b[idx - 1] : (bNx != null ? bNx[yzOff | 15] : 0);
                            short nPz = lz < 15 ? b[idx + 16] : (bPz != null ? bPz[yOff | lx] : 0);
                            short nNz = lz > 0 ? b[idx - 16] : (bNz != null ? bNz[yOff | (15 << 4) | lx] : 0);
                            short nPy = ly < 15 ? b[idx + 256] : (bPy != null ? bPy[zOff | lx] : 0);
                            short nNy = ly > 0 ? b[idx - 256] : (bNy != null ? bNy[(15 << 8) | zOff | lx] : 0);
                            if (opaque[id]) {
                                if (opaque[nPx] && opaque[nNx] && opaque[nPz] && opaque[nNz]
                                        && opaque[nPy] && opaque[nNy]) {
                                    continue;
                                }
                            } else {
                                if ((water[nPx] || opaque[nPx]) && (water[nNx] || opaque[nNx])
                                        && (water[nPz] || opaque[nPz]) && (water[nNz] || opaque[nNz])
                                        && (water[nPy] || opaque[nPy]) && (water[nNy] || opaque[nNy])) {
                                    continue;
                                }
                            }
                        }
                        if (!firstCell) sb.append(',');
                        firstCell = false;
                        sb.append(idx).append(',').append(id);
                    }
                }
            }
            if (firstCell) {
                sb.setLength(secStartLen); // Entirely buried underground section: omit cleanly
            } else {
                sb.append("]}");
                emittedSections++;
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static boolean isNonOpaqueBlock(String n) {
        return n.contains("glass") || n.contains("fence") || n.contains("torch")
                || n.contains("lantern") || n.contains("ladder") || n.contains("slab")
                || n.contains("stairs") || n.contains("trapdoor") || n.contains("door")
                || n.contains("grass") || n.contains("flower")
                || n.equals("water") || n.equals("ice") || n.contains("carpet")
                || n.contains("rail") || n.contains("sign") || n.contains("vine")
                || n.contains("bush") || n.contains("fern") || n.contains("snow");
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') sb.append('\\');
            sb.append(c);
        }
        sb.append('"');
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

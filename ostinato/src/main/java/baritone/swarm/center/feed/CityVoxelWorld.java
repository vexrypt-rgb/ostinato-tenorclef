package baritone.swarm.center.feed;

import baritone.swarm.center.app.BlockColors;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JDK bounded 3D voxel world model for Command Center's {@code --layout city} isometric renderer.
 * Consumes strictly pure-Java snapshots and incremental block diffs streamed from headless bots'
 * client-visible loaded chunks (never Minecraft classes, never server internals).
 *
 * <p>Uses a bounded LRU section table ({@link #maxSections}) so memory stays flat under continuous
 * chunk updates across arbitrarily long runs.
 */
public final class CityVoxelWorld {

    public static final int DEFAULT_MAX_SECTIONS = 2400;
    private static final short AIR_ID = 0;

    public record Voxel(int x, int y, int z, int rgb, String block, byte faceMask, byte topAo) {
        public Voxel(int x, int y, int z, int rgb, String block) {
            this(x, y, z, rgb, block, (byte) 0x3F, (byte) 0);
        }
    }

    private static final class Section {
        final int sx;
        final int sy;
        final int sz;
        final short[] blocks = new short[4096];
        int nonAirCount;
        boolean meshDirty = true;
        List<Voxel> cachedMesh = List.of();

        Section(int sx, int sy, int sz) {
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
        }
    }

    private final int maxSections;
    private final Map<String, Short> nameToId = new HashMap<>();
    private final List<String> idToName = new ArrayList<>();
    private final List<Integer> idToRgb = new ArrayList<>();
    private final LinkedHashMap<Long, Section> sections;
    private long seq;
    private long mutationVersion;
    private long evictedSections;
    private int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
    private int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
    private int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;

    public CityVoxelWorld() {
        this(DEFAULT_MAX_SECTIONS);
    }

    public CityVoxelWorld(int maxSections) {
        this.maxSections = Math.max(16, maxSections);
        this.sections = new LinkedHashMap<>(Math.min(256, this.maxSections), 0.75f, true);
        this.idToName.add("air");
        this.idToRgb.add(0);
        this.nameToId.put("air", AIR_ID);
    }

    public synchronized long seq() { return seq; }
    public synchronized long mutationVersion() { return mutationVersion; }
    public synchronized int sectionCount() { return sections.size(); }
    public synchronized long evictedSections() { return evictedSections; }

    public synchronized int voxelCount() {
        int sum = 0;
        for (Section s : sections.values()) {
            sum += s.nonAirCount;
        }
        return sum;
    }

    public synchronized int[] bounds() {
        if (sections.isEmpty() || minX > maxX) {
            return new int[]{0, 64, 0, 0, 64, 0};
        }
        return new int[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    public synchronized void clear() {
        sections.clear();
        seq = 0L;
        mutationVersion++;
        minX = minY = minZ = Integer.MAX_VALUE;
        maxX = maxY = maxZ = Integer.MIN_VALUE;
    }

    /** Sets one voxel directly by block name (also used by demo mode &amp; unit tests). */
    public synchronized void setBlock(int x, int y, int z, String blockName) {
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
            expandBounds(x, y, z);
        } else if (prev != AIR_ID && id == AIR_ID) {
            sec.nonAirCount = Math.max(0, sec.nonAirCount - 1);
        }
        sec.blocks[idx] = id;
        sec.meshDirty = true;
        mutationVersion++;
        int lx = x & 15, ly = y & 15, lz = z & 15;
        if (lx == 0) markDirty(sx - 1, sy, sz);
        else if (lx == 15) markDirty(sx + 1, sy, sz);
        if (ly == 0) markDirty(sx, sy - 1, sz);
        else if (ly == 15) markDirty(sx, sy + 1, sz);
        if (lz == 0) markDirty(sx, sy, sz - 1);
        else if (lz == 15) markDirty(sx, sy, sz + 1);
        if (sec.nonAirCount == 0) {
            sections.remove(key);
        }
    }

    private void markDirty(int sx, int sy, int sz) {
        Section nb = sections.get(sectionKey(sx, sy, sz));
        if (nb != null) {
            nb.meshDirty = true;
        }
    }

    public synchronized String blockAt(int x, int y, int z) {
        Section sec = sections.get(sectionKey(x >> 4, y >> 4, z >> 4));
        if (sec == null) {
            return "air";
        }
        short id = sec.blocks[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
        return (id >= 0 && id < idToName.size()) ? idToName.get(id) : "air";
    }

    /** Ingests a JSON response from {@code GET /center/world/snapshot} (replaces world). */
    public void ingestSnapshotJson(String rawJson) {
        applySnapshotJson(rawJson, true);
    }

    /**
     * Merges a camera-centered {@code GET /center/world/snapshot?cx=&cy=&cz=} into the existing
     * LRU section cache without clearing already-loaded chunks elsewhere in the world.
     * Parses JSON outside the monitor lock so the Swing EDT never stalls on paint.
     */
    public void mergeSnapshotJson(String rawJson) {
        applySnapshotJson(rawJson, false);
    }

    private void applySnapshotJson(String rawJson, boolean replaceAll) {
        if (rawJson == null || rawJson.isBlank()) {
            return;
        }
        Map<String, Object> root = Json.object(rawJson);
        List<String> remotePalette = Json.strs(root, "palette");
        if (remotePalette.isEmpty()) {
            return;
        }
        List<Map<String, Object>> secObjs = Json.objs(root, "sections");
        long nextSeq = Json.num(root, "seq", 0L);

        synchronized (this) {
            short[] palMap = new short[remotePalette.size()];
            for (int i = 0; i < remotePalette.size(); i++) {
                palMap[i] = internBlock(remotePalette.get(i));
            }
            if (replaceAll) {
                sections.clear();
                minX = minY = minZ = Integer.MAX_VALUE;
                maxX = maxY = maxZ = Integer.MIN_VALUE;
            }
            boolean anyChanged = replaceAll;
            for (Map<String, Object> secObj : secObjs) {
                int sx = Json.i32(secObj, "sx", 0);
                int sy = Json.i32(secObj, "sy", 0);
                int sz = Json.i32(secObj, "sz", 0);
                List<Object> cells = listOf(secObj.get("c"));
                if (cells.isEmpty()) {
                    continue;
                }
                Section sec = new Section(sx, sy, sz);
                int wx0 = sx << 4;
                int wy0 = sy << 4;
                int wz0 = sz << 4;
                int count = 0;
                for (int i = 0; i + 1 < cells.size(); i += 2) {
                    int localIdx = toInt(cells.get(i));
                    int remoteId = toInt(cells.get(i + 1));
                    if (localIdx < 0 || localIdx >= 4096 || remoteId <= 0 || remoteId >= palMap.length) {
                        continue;
                    }
                    short localId = palMap[remoteId];
                    if (localId == AIR_ID) {
                        continue;
                    }
                    if (sec.blocks[localIdx] == AIR_ID) {
                        count++;
                    }
                    sec.blocks[localIdx] = localId;
                }
                if (count > 0) {
                    long key = sectionKey(sx, sy, sz);
                    Section prev = sections.get(key);
                    if (prev != null && prev.nonAirCount == count && java.util.Arrays.equals(prev.blocks, sec.blocks)) {
                        continue; // Identical section: skip invalidating cached meshes
                    }
                    sec.nonAirCount = count;
                    sec.meshDirty = true;
                    putSectionWithLru(key, sec);
                    markDirty(sx - 1, sy, sz);
                    markDirty(sx + 1, sy, sz);
                    markDirty(sx, sy - 1, sz);
                    markDirty(sx, sy + 1, sz);
                    markDirty(sx, sy, sz - 1);
                    markDirty(sx, sy, sz + 1);
                    expandBounds(wx0, wy0, wz0);
                    expandBounds(wx0 + 15, wy0 + 15, wz0 + 15);
                    anyChanged = true;
                }
            }
            if (nextSeq > this.seq || replaceAll) {
                this.seq = nextSeq;
            }
            if (anyChanged) {
                this.mutationVersion++;
            }
        }
    }

    /**
     * Ingests a JSON response from {@code GET /center/world/diffs?since=<seq>}.
     * Returns {@code true} if the server signaled {@code reset=true} (caller should request full snapshot).
     */
    public synchronized boolean ingestDiffsJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return false;
        }
        Map<String, Object> root = Json.object(rawJson);
        if (Json.bool(root, "reset", false)) {
            return true;
        }
        List<String> remotePalette = Json.strs(root, "palette");
        List<Object> diffs = listOf(root.get("diffs"));
        for (int i = 0; i + 3 < diffs.size(); i += 4) {
            int x = toInt(diffs.get(i));
            int y = toInt(diffs.get(i + 1));
            int z = toInt(diffs.get(i + 2));
            int remoteId = toInt(diffs.get(i + 3));
            String name = (remoteId >= 0 && remoteId < remotePalette.size()) ? remotePalette.get(remoteId) : "air";
            setBlock(x, y, z, name);
        }
        long nextSeq = Json.num(root, "nextSeq", this.seq);
        if (nextSeq > this.seq) {
            this.seq = nextSeq;
        }
        return false;
    }

    /**
     * Collects exposed non-air voxels within {@code [minYClip, maxYClip]} (culling completely occluded interior
     * voxels so CPU software isometric rendering stays smooth at 60 FPS even for large towns &amp; Backrooms).
     */
    public synchronized List<Voxel> visibleVoxels(int minYBound, int maxYBound, int maxVoxels) {
        return visibleVoxels(minYBound, maxYBound, maxVoxels, 0, 0);
    }

    public synchronized List<Voxel> visibleVoxels(int minYBound, int maxYBound, int maxVoxels,
                                                  int focusWorldX, int focusWorldZ) {
        return visibleVoxels(minYBound, maxYBound, maxVoxels, focusWorldX, (minYBound + maxYBound) / 2, focusWorldZ);
    }

    public synchronized List<Voxel> visibleVoxels(int minYBound, int maxYBound, int maxVoxels,
                                                  int focusWorldX, int focusWorldY, int focusWorldZ) {
        return visibleVoxels(minYBound, maxYBound, maxVoxels, focusWorldX, focusWorldY, focusWorldZ, List.of());
    }

    public synchronized List<Voxel> visibleVoxels(int minYBound, int maxYBound, int maxVoxels,
                                                  int focusWorldX, int focusWorldY, int focusWorldZ,
                                                  List<int[]> botSectionAnchors) {
        int cap = maxVoxels <= 0 ? 40_000 : maxVoxels;
        int focusSx = focusWorldX >> 4;
        int focusSy = focusWorldY >> 4;
        int focusSz = focusWorldZ >> 4;
        List<Voxel> out = new ArrayList<>(Math.min(cap, 16384));
        boolean surfaceBand = minYBound >= 44;

        // 1. Reserve up to 30% of voxel budget for immediate surface islands around every active bot
        //    so far-away bots ALWAYS have live terrain rendered under their feet even when zoomed out.
        java.util.HashSet<Long> emittedKeys = new java.util.HashSet<>();
        if (botSectionAnchors != null && !botSectionAnchors.isEmpty()) {
            int botVoxelCap = cap * 30 / 100;
            int[][] nearOffsets = {{0, 0}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            botLoop:
            for (int[] off : nearOffsets) {
                for (int[] a : botSectionAnchors) {
                    if (out.size() >= botVoxelCap) break botLoop;
                    if (a == null || a.length < 3) continue;
                    int bsx = a[0] + off[0];
                    int bsz = a[2] + off[1];
                    for (int dy : new int[]{0, -1, 1}) {
                        int bsy = a[1] + dy;
                        int wy0 = bsy << 4;
                        if (wy0 + 15 < minYBound || wy0 > maxYBound) continue;
                        long key = sectionKey(bsx, bsy, bsz);
                        if (!emittedKeys.add(key)) continue;
                        Section s = sections.get(key);
                        if (s == null || s.nonAirCount == 0) continue;
                        appendSectionVoxels(s, minYBound, maxYBound, botVoxelCap, out);
                        if (out.size() >= botVoxelCap) break botLoop;
                    }
                }
            }
        }

        // 2. Fill the rest of the voxel budget closest to the camera focus (including sea level sy=3 + surface sy=4..5)
        List<Section> snap = new ArrayList<>(sections.size());
        for (Map.Entry<Long, Section> e : sections.entrySet()) {
            if (!emittedKeys.contains(e.getKey()) && e.getValue().nonAirCount > 0) {
                snap.add(e.getValue());
            }
        }
        snap.sort((a, b) -> {
            if (surfaceBand) {
                int aTier = (a.sy >= focusSy - 1 && a.sy <= focusSy + 1) ? 0 : 1;
                int bTier = (b.sy >= focusSy - 1 && b.sy <= focusSy + 1) ? 0 : 1;
                if (aTier != bTier) return Integer.compare(aTier, bTier);
                int ha = (a.sx - focusSx) * (a.sx - focusSx) + (a.sz - focusSz) * (a.sz - focusSz);
                int hb = (b.sx - focusSx) * (b.sx - focusSx) + (b.sz - focusSz) * (b.sz - focusSz);
                if (ha != hb) return Integer.compare(ha, hb);
                return Integer.compare(b.sy, a.sy);
            }
            int da = (a.sx - focusSx) * (a.sx - focusSx) + (a.sz - focusSz) * (a.sz - focusSz) + (a.sy - focusSy) * (a.sy - focusSy) * 2;
            int db = (b.sx - focusSx) * (b.sx - focusSx) + (b.sz - focusSz) * (b.sz - focusSz) + (b.sy - focusSy) * (b.sy - focusSy) * 2;
            if (da != db) return Integer.compare(da, db);
            return Integer.compare(b.sy, a.sy);
        });
        for (Section s : snap) {
            int wy0 = s.sy << 4;
            if (wy0 + 15 < minYBound || wy0 > maxYBound) continue;
            appendSectionVoxels(s, minYBound, maxYBound, cap, out);
            if (out.size() >= cap) {
                return out;
            }
        }
        return out;
    }

    private void appendSectionVoxels(Section s, int minYBound, int maxYBound, int cap, List<Voxel> out) {
        int wy0 = s.sy << 4;
        boolean fullyInsideY = wy0 >= minYBound && (wy0 + 15) < maxYBound;
        if (fullyInsideY) {
            List<Voxel> mesh = getOrBuildSectionMesh(s);
            for (int i = 0, n = mesh.size(); i < n; i++) {
                out.add(mesh.get(i));
                if (out.size() >= cap) {
                    return;
                }
            }
            return;
        }
        int wx0 = s.sx << 4;
        int wz0 = s.sz << 4;
        for (int ly = 0; ly < 16; ly++) {
            int wy = wy0 + ly;
            if (wy < minYBound || wy > maxYBound) continue;
            for (int lz = 0; lz < 16; lz++) {
                int wz = wz0 + lz;
                for (int lx = 0; lx < 16; lx++) {
                    int idx = (ly << 8) | (lz << 4) | lx;
                    short id = s.blocks[idx];
                    if (id == AIR_ID) continue;
                    int wx = wx0 + lx;
                    int mask = exposedFaceMask(id, wx, wy, wz, maxYBound);
                    if (mask == 0) {
                        continue;
                    }
                    byte ao = (mask & 1) != 0 ? topAmbientOcclusion(wx, wy, wz) : 0;
                    out.add(new Voxel(wx, wy, wz, idToRgb.get(id), idToName.get(id), (byte) mask, ao));
                    if (out.size() >= cap) {
                        return;
                    }
                }
            }
        }
    }

    private List<Voxel> getOrBuildSectionMesh(Section s) {
        if (!s.meshDirty) {
            return s.cachedMesh;
        }
        int wx0 = s.sx << 4;
        int wy0 = s.sy << 4;
        int wz0 = s.sz << 4;
        List<Voxel> mesh = new ArrayList<>(Math.min(s.nonAirCount, 512));
        for (int ly = 0; ly < 16; ly++) {
            int wy = wy0 + ly;
            for (int lz = 0; lz < 16; lz++) {
                int wz = wz0 + lz;
                for (int lx = 0; lx < 16; lx++) {
                    short id = s.blocks[(ly << 8) | (lz << 4) | lx];
                    if (id == AIR_ID) continue;
                    int wx = wx0 + lx;
                    int mask = exposedFaceMask(id, wx, wy, wz, Integer.MAX_VALUE);
                    if (mask == 0) continue;
                    byte ao = (mask & 1) != 0 ? topAmbientOcclusion(wx, wy, wz) : 0;
                    mesh.add(new Voxel(wx, wy, wz, idToRgb.get(id), idToName.get(id), (byte) mask, ao));
                }
            }
        }
        s.cachedMesh = mesh;
        s.meshDirty = false;
        return mesh;
    }

    /** Bitmask of exposed faces: bit0=+Y, bit1=-Y, bit2=+X, bit3=-X, bit4=+Z, bit5=-Z. */
    private int exposedFaceMask(short selfId, int x, int y, int z, int maxYBound) {
        boolean selfWater = "water".equals(idToName.get(selfId));
        int mask = 0;
        if (y == maxYBound || !occludesNeighbor(selfWater, x, y + 1, z)) mask |= 1;
        if (!occludesNeighbor(selfWater, x, y - 1, z)) mask |= 2;
        if (!occludesNeighbor(selfWater, x + 1, y, z)) mask |= 4;
        if (!occludesNeighbor(selfWater, x - 1, y, z)) mask |= 8;
        if (!occludesNeighbor(selfWater, x, y, z + 1)) mask |= 16;
        if (!occludesNeighbor(selfWater, x, y, z - 1)) mask |= 32;
        return mask;
    }

    private boolean occludesNeighbor(boolean selfWater, int x, int y, int z) {
        Section sec = sections.get(sectionKey(x >> 4, y >> 4, z >> 4));
        if (sec == null) return false;
        short id = sec.blocks[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
        if (id == AIR_ID) return false;
        String n = idToName.get(id);
        if (selfWater && "water".equals(n)) {
            return true; // Cull interior water-to-water faces so rivers render only their clean surface
        }
        return !n.contains("glass") && !n.contains("fence") && !n.contains("torch")
                && !n.contains("lantern") && !n.contains("ladder") && !n.contains("slab")
                && !n.contains("stairs") && !n.contains("trapdoor") && !n.equals("water");
    }

    private byte topAmbientOcclusion(int x, int y, int z) {
        int occ = 0;
        if (isOpaqueSolid(x + 1, y + 1, z)) occ++;
        if (isOpaqueSolid(x - 1, y + 1, z)) occ++;
        if (isOpaqueSolid(x, y + 1, z + 1)) occ++;
        if (isOpaqueSolid(x, y + 1, z - 1)) occ++;
        return (byte) occ;
    }

    private boolean isOpaqueSolid(int x, int y, int z) {
        Section sec = sections.get(sectionKey(x >> 4, y >> 4, z >> 4));
        if (sec == null) return false;
        short id = sec.blocks[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
        if (id == AIR_ID) return false;
        String n = idToName.get(id);
        return !n.contains("glass") && !n.contains("fence") && !n.contains("torch")
                && !n.contains("lantern") && !n.contains("ladder") && !n.contains("slab")
                && !n.contains("stairs") && !n.contains("trapdoor") && !n.equals("water");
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

    private void expandBounds(int x, int y, int z) {
        if (x < minX) minX = x;
        if (x > maxX) maxX = x;
        if (y < minY) minY = y;
        if (y > maxY) maxY = y;
        if (z < minZ) minZ = z;
        if (z > maxZ) maxZ = z;
    }

    private short internBlock(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return AIR_ID;
        }
        String norm = rawName.startsWith("minecraft:") ? rawName.substring("minecraft:".length()) : rawName;
        int br = norm.indexOf('[');
        if (br > 0) norm = norm.substring(0, br);
        if (isIgnoredFoliageOrAir(norm)) {
            return AIR_ID;
        }
        Short existing = nameToId.get(norm);
        if (existing != null) {
            return existing;
        }
        short id = (short) idToName.size();
        idToName.add(norm);
        int rgb = BlockColors.color(norm);
        idToRgb.add(rgb == 0 ? BlockColors.OTHER : rgb);
        nameToId.put(norm, id);
        return id;
    }

    /** Filters air and tiny non-solid ground clutter so grass/flowers don't render as solid opaque cubes. */
    private static boolean isIgnoredFoliageOrAir(String norm) {
        return switch (norm) {
            case "air", "cave_air", "void_air", "light", "barrier",
                 "short_grass", "tall_grass", "fern", "large_fern", "leaf_litter",
                 "wildflowers", "dandelion", "poppy", "blue_orchid", "allium",
                 "azure_bluet", "red_tulip", "orange_tulip", "white_tulip", "pink_tulip",
                 "oxeye_daisy", "cornflower", "lily_of_the_valley", "pink_petals",
                 "dead_bush", "bush", "firefly_bush", "vine", "glow_lichen",
                 "seagrass", "tall_seagrass", "kelp", "kelp_plant", "sugar_cane",
                 "sweet_berry_bush", "rose_bush", "lilac", "peony", "sunflower",
                 "hanging_roots", "moss_carpet", "snow" -> true;
            default -> false;
        };
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listOf(Object raw) {
        return raw instanceof List<?> l ? (List<Object>) l : List.of();
    }

    private static int toInt(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }

    private static long sectionKey(int sx, int sy, int sz) {
        return (((long) (sx & 0x3FFFFF)) << 42)
                | (((long) (sy & 0xFFFFF)) << 22)
                | (sz & 0x3FFFFFL);
    }
}

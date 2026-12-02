package baritone.swarm.center.app;

import baritone.swarm.rts.BlockStateSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Ostinato: the studio {@code ost1} text schematic, with no Minecraft types. Air is omitted. A block id is the
 * name after a {@code minecraft:} prefix ({@code [a-z0-9_]+}), optionally followed by {@code [key=value,...]}
 * explicit block-state properties. Legacy name-only lines have empty properties. The same cell listed twice keeps
 * the later block.
 */
public final class OstSchematic {

    public static final int MAX_EDGE = 512;
    public static final int MAX_CELLS = 20_000;

    public record Cell(int x, int y, int z, String block, Map<String, String> properties) {
        public Cell {
            BlockStateSpec.Parsed parsed = BlockStateSpec.of(block, properties);
            block = parsed.block();
            properties = parsed.properties();
        }

        public Cell(int x, int y, int z, String block) {
            this(x, y, z, block, Map.of());
        }

        public boolean hasExplicitProperties() {
            return !properties.isEmpty();
        }

        public String spec() {
            return BlockStateSpec.format(block, properties);
        }
    }

    private final int sx;
    private final int sy;
    private final int sz;
    private final List<Cell> cells;
    private final Map<String, int[]> anchors;
    private final Map<String, String> sockets;
    private final Map<String, String> meta;

    private OstSchematic(int sx, int sy, int sz, List<Cell> cells) {
        this(sx, sy, sz, cells, Map.of(), Map.of(), Map.of());
    }

    private OstSchematic(int sx, int sy, int sz, List<Cell> cells,
                         Map<String, int[]> anchors,
                         Map<String, String> sockets,
                         Map<String, String> meta) {
        this.sx = sx;
        this.sy = sy;
        this.sz = sz;
        this.cells = List.copyOf(cells);
        Map<String, int[]> aCopy = new LinkedHashMap<>();
        if (anchors != null) {
            for (Map.Entry<String, int[]> e : anchors.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null && e.getValue().length == 3) {
                    aCopy.put(e.getKey().trim(), e.getValue().clone());
                }
            }
        }
        this.anchors = java.util.Collections.unmodifiableMap(aCopy);
        this.sockets = sockets == null || sockets.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(sockets));
        this.meta = meta == null || meta.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(meta));
    }

    public int width() { return sx; }
    public int height() { return sy; }
    public int length() { return sz; }
    public List<Cell> cells() { return cells; }
    public Map<String, int[]> anchors() { return anchors; }
    public Map<String, String> sockets() { return sockets; }
    public Map<String, String> meta() { return meta; }

    public int[] anchor(String role) {
        int[] a = anchors.get(role);
        return a == null ? null : a.clone();
    }

    public OstSchematic withMetadata(Map<String, int[]> newAnchors,
                                     Map<String, String> newSockets,
                                     Map<String, String> newMeta) {
        return new OstSchematic(sx, sy, sz, cells, newAnchors, newSockets, newMeta);
    }

    public OstSchematic withSize(int width, int height, int length) {
        if (width < sx || height < sy || length < sz || width > MAX_EDGE || height > MAX_EDGE || length > MAX_EDGE) {
            throw new IllegalArgumentException("target size out of range");
        }
        return new OstSchematic(width, height, length, cells, anchors, sockets, meta);
    }

    /**
     * Rotates the schematic clockwise around the Y axis by {@code quarterTurns} (each 90 degrees:
     * {@code (x, y, z) -> (sz - 1 - z, y, x)}), updating facing/axis properties, anchor coordinates,
     * and cardinal sockets ({@code north -> east -> south -> west}).
     */
    public OstSchematic rotateCW(int quarterTurns) {
        int turns = ((quarterTurns % 4) + 4) % 4;
        if (turns == 0) {
            return this;
        }
        OstSchematic cur = this;
        for (int t = 0; t < turns; t++) {
            int newSx = cur.sz;
            int newSy = cur.sy;
            int newSz = cur.sx;
            List<Cell> rotCells = new ArrayList<>(cur.cells.size());
            for (Cell c : cur.cells) {
                int rx = cur.sz - 1 - c.z();
                int rz = c.x();
                Map<String, String> rotProps = rotatePropsCW(c.properties());
                rotCells.add(new Cell(rx, c.y(), rz, c.block(), rotProps));
            }
            Map<String, int[]> rotAnchors = new LinkedHashMap<>();
            for (Map.Entry<String, int[]> e : cur.anchors.entrySet()) {
                int[] v = e.getValue();
                rotAnchors.put(e.getKey(), new int[]{cur.sz - 1 - v[2], v[1], v[0]});
            }
            Map<String, String> rotSockets = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : cur.sockets.entrySet()) {
                rotSockets.put(rotateDirCW(e.getKey()), e.getValue());
            }
            cur = new OstSchematic(newSx, newSy, newSz, rotCells, rotAnchors, rotSockets, cur.meta);
        }
        return cur;
    }

    private static Map<String, String> rotatePropsCW(Map<String, String> props) {
        if (props == null || props.isEmpty()) {
            return Map.of();
        }
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, String> e : props.entrySet()) {
            String k = e.getKey();
            String v = e.getValue();
            if ("facing".equals(k)) {
                out.put(k, rotateDirCW(v));
            } else if ("axis".equals(k)) {
                out.put(k, "x".equals(v) ? "z" : ("z".equals(v) ? "x" : v));
            } else if ("north".equals(k) || "south".equals(k) || "east".equals(k) || "west".equals(k)) {
                out.put(rotateDirCW(k), v);
            } else {
                out.put(k, v);
            }
        }
        return out;
    }

    private static String rotateDirCW(String dir) {
        return switch (dir) {
            case "north" -> "east";
            case "east" -> "south";
            case "south" -> "west";
            case "west" -> "north";
            default -> dir;
        };
    }

    public Map<String, Integer> materials() {
        Map<String, Integer> out = new TreeMap<>();
        for (Cell c : cells) {
            out.merge(c.block, 1, Integer::sum);
        }
        return out;
    }

    /**
     * One mark per non-air cell, in world XZ, placed at {@code (ox, oy, oz)}. {@code layer} is a schematic-local Y;
     * null draws every layer. Each mark is {@code {worldX, worldZ, rgb}} and rgb 0 means the block has no map color.
     */
    public List<int[]> ghost(int ox, int oy, int oz, Integer layer) {
        List<int[]> out = new ArrayList<>();
        for (Cell c : cells) {
            if (layer != null && c.y != layer) {
                continue;
            }
            // Ostinato: 4th element carries world Y for the 3D isometric view; 2D callers read indices 0..2.
            if (oy < -64) {
                continue;
            }
            out.add(new int[]{ox + c.x, oz + c.z, BlockColors.color(c.block), oy + c.y});
        }
        return out;
    }

    public String write() {
        StringBuilder sb = new StringBuilder();
        sb.append("ost1\n").append(sx).append(' ').append(sy).append(' ').append(sz).append('\n');
        for (Map.Entry<String, String> e : meta.entrySet()) {
            sb.append("# meta ").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        for (Map.Entry<String, String> e : sockets.entrySet()) {
            sb.append("# socket ").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        for (Map.Entry<String, int[]> e : anchors.entrySet()) {
            int[] v = e.getValue();
            sb.append("# anchor ").append(e.getKey()).append('=')
                    .append(v[0]).append(',').append(v[1]).append(',').append(v[2]).append('\n');
        }
        for (Cell c : cells) {
            sb.append(c.x).append(' ').append(c.y).append(' ').append(c.z).append(' ').append(c.spec()).append('\n');
        }
        return sb.toString();
    }

    /**
     * Build from local, non-air cells (coordinates >= 0). Size is the tight volume around them,
     * or 1x1x1 when empty.
     */
    public static OstSchematic of(List<Cell> in) {
        if (in == null || in.isEmpty()) {
            return new OstSchematic(1, 1, 1, List.of());
        }
        Map<Long, Cell> at = new LinkedHashMap<>();
        int sx = 1, sy = 1, sz = 1;
        for (Cell raw : in) {
            if (raw == null) {
                continue;
            }
            int x = raw.x(), y = raw.y(), z = raw.z();
            if (x < 0 || y < 0 || z < 0) {
                throw new IllegalArgumentException("block outside the volume: " + x + " " + y + " " + z);
            }
            Cell norm = new Cell(x, y, z, raw.block(), raw.properties());
            at.put(key(x, y, z), norm);
            if (at.size() > MAX_CELLS) {
                throw new IllegalArgumentException("schematic has more than " + MAX_CELLS + " blocks");
            }
            sx = Math.max(sx, x + 1);
            sy = Math.max(sy, y + 1);
            sz = Math.max(sz, z + 1);
        }
        if (sx > MAX_EDGE || sy > MAX_EDGE || sz > MAX_EDGE) {
            throw new IllegalArgumentException("schematic size out of range");
        }
        return new OstSchematic(sx, sy, sz, new ArrayList<>(at.values()));
    }

    public static OstSchematic read(String text) {
        if (text == null) {
            throw new IllegalArgumentException("not an ostinato schematic");
        }
        String[] lines = text.split("\\R");
        int i = 0;
        while (i < lines.length && lines[i].isBlank()) {
            i++;
        }
        if (i >= lines.length || !lines[i].trim().equals("ost1")) {
            throw new IllegalArgumentException("not an ostinato schematic");
        }
        i++;
        if (i >= lines.length) {
            throw new IllegalArgumentException("missing size");
        }
        String[] dim = lines[i++].trim().split(" ");
        if (dim.length != 3) {
            throw new IllegalArgumentException("size wants three numbers");
        }
        int sx = Integer.parseInt(dim[0]);
        int sy = Integer.parseInt(dim[1]);
        int sz = Integer.parseInt(dim[2]);
        if (sx < 1 || sy < 1 || sz < 1 || sx > MAX_EDGE || sy > MAX_EDGE || sz > MAX_EDGE) {
            throw new IllegalArgumentException("schematic size out of range");
        }
        Map<Long, Cell> at = new LinkedHashMap<>();
        Map<String, int[]> anchors = new LinkedHashMap<>();
        Map<String, String> sockets = new LinkedHashMap<>();
        Map<String, String> meta = new LinkedHashMap<>();
        for (; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                parseHeaderComment(line, sx, sy, sz, anchors, sockets, meta);
                continue;
            }
            String[] p = line.split(" ");
            if (p.length != 4) {
                throw new IllegalArgumentException("bad block line: " + line);
            }
            int x = Integer.parseInt(p[0]);
            int y = Integer.parseInt(p[1]);
            int z = Integer.parseInt(p[2]);
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                throw new IllegalArgumentException("block outside the volume: " + line);
            }
            BlockStateSpec.Parsed spec = BlockStateSpec.parse(p[3]);
            at.put(key(x, y, z), new Cell(x, y, z, spec.block(), spec.properties()));
            if (at.size() > MAX_CELLS) {
                throw new IllegalArgumentException("schematic has more than " + MAX_CELLS + " blocks");
            }
        }
        return new OstSchematic(sx, sy, sz, new ArrayList<>(at.values()), anchors, sockets, meta);
    }

    private static void parseHeaderComment(String line, int sx, int sy, int sz,
                                           Map<String, int[]> anchors,
                                           Map<String, String> sockets,
                                           Map<String, String> meta) {
        if (line.startsWith("# anchor ")) {
            String rest = line.substring("# anchor ".length()).trim();
            int eq = rest.indexOf('=');
            if (eq > 0 && eq < rest.length() - 1) {
                String role = rest.substring(0, eq).trim();
                String[] c = rest.substring(eq + 1).trim().split(",");
                if (c.length == 3) {
                    int ax = Integer.parseInt(c[0].trim());
                    int ay = Integer.parseInt(c[1].trim());
                    int az = Integer.parseInt(c[2].trim());
                    if (ax < 0 || ay < 0 || az < 0 || ax >= sx || ay >= sy || az >= sz) {
                        throw new IllegalArgumentException("anchor outside volume: " + line);
                    }
                    anchors.put(role, new int[]{ax, ay, az});
                }
            }
        } else if (line.startsWith("# socket ")) {
            String rest = line.substring("# socket ".length()).trim();
            int eq = rest.indexOf('=');
            if (eq > 0 && eq < rest.length() - 1) {
                sockets.put(rest.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT),
                        rest.substring(eq + 1).trim().toLowerCase(java.util.Locale.ROOT));
            }
        } else if (line.startsWith("# meta ")) {
            String rest = line.substring("# meta ".length()).trim();
            int eq = rest.indexOf('=');
            if (eq > 0 && eq < rest.length() - 1) {
                meta.put(rest.substring(0, eq).trim().toLowerCase(java.util.Locale.ROOT),
                        rest.substring(eq + 1).trim());
            }
        }
    }

    static String blockName(String raw) {
        return BlockStateSpec.parse(raw).block();
    }

    private static long key(int x, int y, int z) {
        return (((long) x) << 42) | (((long) y) << 21) | z;
    }
}

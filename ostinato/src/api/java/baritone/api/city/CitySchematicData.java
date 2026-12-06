package baritone.api.city;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-JDK {@code ost1} schematic representation exposed via {@code baritone.api.city} so Ostinato,
 * {@code center-app}, and TenorClef can read, rotate, palette-remap, anchor-resolve, and emit
 * world-anchored {@code #blueprint live} files without cross-module internal imports.
 */
public final class CitySchematicData {

    public static final int MAX_EDGE = 512;
    public static final int MAX_CELLS = 20_000;

    public record Cell(int x, int y, int z, String block, Map<String, String> properties) {
        public Cell {
            if (block == null || block.isBlank()) {
                throw new IllegalArgumentException("block is required");
            }
            block = stripNamespace(block);
            properties = properties == null || properties.isEmpty()
                    ? Map.of()
                    : Collections.unmodifiableMap(new TreeMap<>(properties));
        }

        public Cell(int x, int y, int z, String block) {
            this(x, y, z, block, Map.of());
        }

        public String spec() {
            if (properties.isEmpty()) {
                return block;
            }
            StringBuilder sb = new StringBuilder(block).append('[');
            boolean first = true;
            for (Map.Entry<String, String> e : properties.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            sb.append(']');
            return sb.toString();
        }
    }

    private final int width;
    private final int height;
    private final int length;
    private final List<Cell> cells;
    private final Map<String, int[]> anchors;
    private final Map<String, String> sockets;
    private final Map<String, String> meta;

    public CitySchematicData(int width, int height, int length, List<Cell> cells,
                             Map<String, int[]> anchors,
                             Map<String, String> sockets,
                             Map<String, String> meta) {
        if (width < 1 || height < 1 || length < 1 || width > MAX_EDGE || height > MAX_EDGE || length > MAX_EDGE) {
            throw new IllegalArgumentException("schematic size out of range: " + width + "x" + height + "x" + length);
        }
        if (cells.size() > MAX_CELLS) {
            throw new IllegalArgumentException("schematic exceeds MAX_CELLS (" + MAX_CELLS + "): " + cells.size());
        }
        this.width = width;
        this.height = height;
        this.length = length;
        this.cells = List.copyOf(cells);
        Map<String, int[]> aCopy = new LinkedHashMap<>();
        if (anchors != null) {
            for (Map.Entry<String, int[]> e : anchors.entrySet()) {
                int[] v = e.getValue();
                if (v == null || v.length != 3 || v[0] < 0 || v[1] < 0 || v[2] < 0
                        || v[0] >= width || v[1] >= height || v[2] >= length) {
                    throw new IllegalArgumentException("anchor outside volume: " + e.getKey());
                }
                aCopy.put(e.getKey(), v.clone());
            }
        }
        this.anchors = Collections.unmodifiableMap(aCopy);
        this.sockets = sockets == null || sockets.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(sockets));
        this.meta = meta == null || meta.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(meta));
    }

    public int width() { return width; }
    public int height() { return height; }
    public int length() { return length; }
    public List<Cell> cells() { return cells; }
    public Map<String, int[]> anchors() { return anchors; }
    public Map<String, String> sockets() { return sockets; }
    public Map<String, String> meta() { return meta; }

    public int[] anchor(String role) {
        int[] v = anchors.get(role);
        return v == null ? null : v.clone();
    }

    public Map<String, Integer> materials() {
        Map<String, Integer> out = new TreeMap<>();
        for (Cell c : cells) {
            out.merge(c.block(), 1, Integer::sum);
        }
        return out;
    }

    /** Returns a copy remapped for the given palette (only alters Backrooms palette blocks). */
    public CitySchematicData withPalette(CityPalette palette, boolean backrooms) {
        if (!backrooms || palette == null || palette == CityPalette.SURVIVAL) {
            return this;
        }
        List<Cell> mapped = new ArrayList<>(cells.size());
        for (Cell c : cells) {
            mapped.add(new Cell(c.x(), c.y(), c.z(), palette.mapBackroomsBlock(c.block()), c.properties()));
        }
        Map<String, String> newMeta = new LinkedHashMap<>(meta);
        newMeta.put("palette", palette.wire());
        return new CitySchematicData(width, height, length, mapped, anchors, sockets, newMeta);
    }

    /** Clockwise 90-degree Y-axis rotation: {@code (x, y, z) -> (length - 1 - z, y, x)}. */
    public CitySchematicData rotateCW(int quarterTurns) {
        int turns = ((quarterTurns % 4) + 4) % 4;
        if (turns == 0) {
            return this;
        }
        CitySchematicData cur = this;
        for (int t = 0; t < turns; t++) {
            int nW = cur.length;
            int nH = cur.height;
            int nL = cur.width;
            List<Cell> rotCells = new ArrayList<>(cur.cells.size());
            for (Cell c : cur.cells) {
                int rx = cur.length - 1 - c.z();
                int rz = c.x();
                rotCells.add(new Cell(rx, c.y(), rz, c.block(), rotatePropsCW(c.properties())));
            }
            Map<String, int[]> rotAnchors = new LinkedHashMap<>();
            for (Map.Entry<String, int[]> e : cur.anchors.entrySet()) {
                int[] v = e.getValue();
                rotAnchors.put(e.getKey(), new int[]{cur.length - 1 - v[2], v[1], v[0]});
            }
            Map<String, String> rotSockets = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : cur.sockets.entrySet()) {
                rotSockets.put(rotateDirCW(e.getKey()), e.getValue());
            }
            cur = new CitySchematicData(nW, nH, nL, rotCells, rotAnchors, rotSockets, cur.meta);
        }
        return cur;
    }

    /** Formats as a portable {@code ost1} schematic string. */
    public String writeOst1() {
        return writeOst1(null, 0, 0, 0, 0);
    }

    /**
     * Formats as a world-anchored {@code #blueprint live} {@code ost1} file with origin/version header
     * when {@code blueprintName != null}.
     */
    public String writeOst1(String blueprintName, int originX, int originY, int originZ, long version) {
        StringBuilder sb = new StringBuilder();
        sb.append("ost1\n");
        sb.append(width).append(' ').append(height).append(' ').append(length).append('\n');
        if (blueprintName != null && !blueprintName.isBlank()) {
            sb.append("# blueprint ").append(blueprintName)
                    .append(" origin ").append(originX).append(' ').append(originY).append(' ').append(originZ)
                    .append(" version ").append(version).append('\n');
        }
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
            sb.append(c.x()).append(' ').append(c.y()).append(' ').append(c.z()).append(' ').append(c.spec()).append('\n');
        }
        return sb.toString();
    }

    public static CitySchematicData readOst1(String text) {
        if (text == null) {
            throw new IllegalArgumentException("null schematic text");
        }
        String[] lines = text.split("\\R");
        int i = 0;
        while (i < lines.length && lines[i].isBlank()) {
            i++;
        }
        if (i >= lines.length || !"ost1".equals(lines[i].trim())) {
            throw new IllegalArgumentException("not an ost1 schematic");
        }
        i++;
        if (i >= lines.length) {
            throw new IllegalArgumentException("missing schematic dimensions");
        }
        String[] dim = lines[i++].trim().split("\\s+");
        if (dim.length != 3) {
            throw new IllegalArgumentException("dimensions require 3 integers");
        }
        int sx = Integer.parseInt(dim[0]);
        int sy = Integer.parseInt(dim[1]);
        int sz = Integer.parseInt(dim[2]);
        Map<Long, Cell> cells = new LinkedHashMap<>();
        Map<String, int[]> anchors = new LinkedHashMap<>();
        Map<String, String> sockets = new LinkedHashMap<>();
        Map<String, String> meta = new LinkedHashMap<>();

        for (; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("#")) {
                if (line.startsWith("# anchor ")) {
                    String rest = line.substring("# anchor ".length()).trim();
                    int eq = rest.indexOf('=');
                    if (eq > 0 && eq < rest.length() - 1) {
                        String role = rest.substring(0, eq).trim();
                        String[] c = rest.substring(eq + 1).trim().split(",");
                        if (c.length == 3) {
                            anchors.put(role, new int[]{
                                    Integer.parseInt(c[0].trim()),
                                    Integer.parseInt(c[1].trim()),
                                    Integer.parseInt(c[2].trim())
                            });
                        }
                    }
                } else if (line.startsWith("# socket ")) {
                    String rest = line.substring("# socket ".length()).trim();
                    int eq = rest.indexOf('=');
                    if (eq > 0 && eq < rest.length() - 1) {
                        sockets.put(rest.substring(0, eq).trim().toLowerCase(Locale.ROOT),
                                rest.substring(eq + 1).trim().toLowerCase(Locale.ROOT));
                    }
                } else if (line.startsWith("# meta ")) {
                    String rest = line.substring("# meta ".length()).trim();
                    int eq = rest.indexOf('=');
                    if (eq > 0 && eq < rest.length() - 1) {
                        meta.put(rest.substring(0, eq).trim().toLowerCase(Locale.ROOT),
                                rest.substring(eq + 1).trim());
                    }
                }
                continue;
            }
            String[] p = line.split("\\s+");
            if (p.length != 4) {
                throw new IllegalArgumentException("bad cell line: " + line);
            }
            int x = Integer.parseInt(p[0]);
            int y = Integer.parseInt(p[1]);
            int z = Integer.parseInt(p[2]);
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                throw new IllegalArgumentException("cell out of bounds: " + line);
            }
            Cell parsed = parseSpecCell(x, y, z, p[3]);
            cells.put((((long) x) << 42) | (((long) y) << 21) | z, parsed);
            if (cells.size() > MAX_CELLS) {
                throw new IllegalArgumentException("schematic exceeds MAX_CELLS: " + MAX_CELLS);
            }
        }
        return new CitySchematicData(sx, sy, sz, new ArrayList<>(cells.values()), anchors, sockets, meta);
    }

    private static Cell parseSpecCell(int x, int y, int z, String spec) {
        int bStart = spec.indexOf('[');
        if (bStart < 0) {
            return new Cell(x, y, z, spec, Map.of());
        }
        int bEnd = spec.lastIndexOf(']');
        if (bEnd <= bStart) {
            throw new IllegalArgumentException("malformed block spec: " + spec);
        }
        String block = spec.substring(0, bStart);
        String body = spec.substring(bStart + 1, bEnd);
        Map<String, String> props = new TreeMap<>();
        if (!body.isBlank()) {
            for (String pair : body.split(",")) {
                int eq = pair.indexOf('=');
                if (eq <= 0 || eq >= pair.length() - 1) {
                    throw new IllegalArgumentException("malformed property in spec: " + spec);
                }
                props.put(pair.substring(0, eq).trim().toLowerCase(Locale.ROOT),
                        pair.substring(eq + 1).trim().toLowerCase(Locale.ROOT));
            }
        }
        return new Cell(x, y, z, block, props);
    }

    private static String stripNamespace(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        if (s.startsWith("minecraft:")) {
            s = s.substring("minecraft:".length());
        }
        return s;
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

    public static String rotateDirCW(String dir) {
        return switch (dir) {
            case "north" -> "east";
            case "east" -> "south";
            case "south" -> "west";
            case "west" -> "north";
            default -> dir;
        };
    }

    public static String oppositeDir(String dir) {
        return switch (dir) {
            case "north" -> "south";
            case "south" -> "north";
            case "east" -> "west";
            case "west" -> "east";
            case "up" -> "down";
            case "down" -> "up";
            default -> dir;
        };
    }
}

package adris.altoclef.competition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Autonomous terrain-adaptive master-builder planner for the Neutral Architects' Guild (6 bots at {@code (0, 0)}).
 *
 * <p>Uses a distinct Medieval Citadel architectural style (Deepslate Bricks / Cobbled Deepslate + Stone Bricks
 * + Spruce + Copper + Lanterns) — visually distinct from both competing teams and from the original city schematics.
 */
public final class ArchitectsGuildPlanner {

    public static final int SANCTUARY_HALF_EXTENT = 56;

    @FunctionalInterface
    public interface SurfaceProbe {
        int groundY(int x, int z, int fallbackY);
    }

    public record VoxelCell(int x, int y, int z, String blockId) {}

    public static final class GuildStructure {
        public final String id;
        public final String title;
        public final int originX, originY, originZ;
        public final int minX, minY, minZ, maxX, maxY, maxZ;
        public final List<VoxelCell> cells;
        public int placedCount;
        public boolean completed;

        public GuildStructure(String id, String title, int originX, int originY, int originZ, List<VoxelCell> cells) {
            this.id = id;
            this.title = title;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.cells = List.copyOf(cells);
            int x1 = originX, y1 = originY, z1 = originZ, x2 = originX, y2 = originY, z2 = originZ;
            for (VoxelCell c : cells) {
                if (c.x() < x1) x1 = c.x();
                if (c.y() < y1) y1 = c.y();
                if (c.z() < z1) z1 = c.z();
                if (c.x() > x2) x2 = c.x();
                if (c.y() > y2) y2 = c.y();
                if (c.z() > z2) z2 = c.z();
            }
            this.minX = x1; this.minY = y1; this.minZ = z1;
            this.maxX = x2; this.maxY = y2; this.maxZ = z2;
        }
    }

    private final int originX;
    private final int originY;
    private final int originZ;
    private final List<GuildStructure> structures = new ArrayList<>();
    private final Map<String, String> botStructureAssignments = new LinkedHashMap<>();

    public ArchitectsGuildPlanner(int originX, int originY, int originZ, SurfaceProbe probe) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        SurfaceProbe sp = probe != null ? probe : (x, z, fb) -> fb;

        // 1. Central Citadel Plaza & Copper Obelisk Monument at (0, 0)
        int plazaY = sp.groundY(originX, originZ, originY);
        structures.add(buildCentralPlaza("guild_plaza", "Citadel Plaza & Monument", originX, plazaY, originZ));

        // 2. Grand Architects' Guildhall at (0, -22)
        int hallY = sp.groundY(originX, originZ - 22, originY);
        structures.add(buildGuildhall("guild_hall", "Grand Guildhall", originX, hallY, originZ - 22));

        // 3. Medieval Citadel Clocktower at (0, +20)
        int towerY = sp.groundY(originX, originZ + 20, originY);
        structures.add(buildClocktower("guild_clocktower", "Citadel Clocktower", originX, towerY, originZ + 20));

        // 4. West Stone Arch Bridge & Gatehouse (-24, 0) facing Crimson
        int westY = sp.groundY(originX - 24, originZ, originY);
        structures.add(buildArchBridge("guild_bridge_west", "West Arch Gatehouse", originX - 24, westY, originZ));

        // 5. East Stone Arch Bridge & Gatehouse (+24, 0) facing Cobalt
        int eastY = sp.groundY(originX + 24, originZ, originY);
        structures.add(buildArchBridge("guild_bridge_east", "East Arch Gatehouse", originX + 24, eastY, originZ));

        // 6. Artisans' Timber Workshop (-18, -16)
        int workY = sp.groundY(originX - 18, originZ - 16, originY);
        structures.add(buildWorkshop("guild_workshop_nw", "Artisans' Workshop", originX - 18, workY, originZ - 16));
    }

    public List<GuildStructure> structures() {
        return Collections.unmodifiableList(structures);
    }

    public int completedCount() {
        int n = 0;
        for (GuildStructure s : structures) {
            if (s.completed) n++;
        }
        return n;
    }

    public synchronized GuildStructure assignStructureForBot(String botId) {
        String existing = botStructureAssignments.get(botId);
        if (existing != null) {
            for (GuildStructure s : structures) {
                if (s.id.equals(existing) && !s.completed) {
                    return s;
                }
            }
        }
        // Distribute the 6 Guild bots across unfinished structures (spreading load across the Citadel)
        int bestLoad = Integer.MAX_VALUE;
        GuildStructure best = null;
        for (GuildStructure s : structures) {
            if (s.completed) continue;
            int load = 0;
            for (String assignedId : botStructureAssignments.values()) {
                if (s.id.equals(assignedId)) load++;
            }
            if (load < bestLoad) {
                bestLoad = load;
                best = s;
            }
        }
        if (best != null) {
            botStructureAssignments.put(botId, best.id);
        }
        return best;
    }

    public static boolean isInsideSanctuary(int x, int z) {
        return Math.abs(x) <= SANCTUARY_HALF_EXTENT && Math.abs(z) <= SANCTUARY_HALF_EXTENT;
    }

    // ---- Custom Procedural Medieval Citadel Blueprints (Deepslate + Stone Brick + Spruce + Copper + Lanterns) ----

    private static GuildStructure buildCentralPlaza(String id, String title, int ox, int oy, int oz) {
        List<VoxelCell> c = new ArrayList<>();
        // 11x11 checkered plaza floor (stone_bricks + cobbled_deepslate + copper trim)
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                boolean border = Math.abs(dx) == 5 || Math.abs(dz) == 5;
                String mat = border ? "cobbled_deepslate" : (((dx + dz) & 1) == 0 ? "stone_bricks" : "polished_deepslate");
                c.add(new VoxelCell(ox + dx, oy, oz + dz, mat));
            }
        }
        // Four corner lantern pillars
        for (int sx : new int[]{-5, 5}) {
            for (int sz : new int[]{-5, 5}) {
                c.add(new VoxelCell(ox + sx, oy + 1, oz + sz, "deepslate_bricks"));
                c.add(new VoxelCell(ox + sx, oy + 2, oz + sz, "deepslate_bricks"));
                c.add(new VoxelCell(ox + sx, oy + 3, oz + sz, "cut_copper"));
                c.add(new VoxelCell(ox + sx, oy + 4, oz + sz, "lantern"));
            }
        }
        // Central spire monument
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                c.add(new VoxelCell(ox + dx, oy + 1, oz + dz, "deepslate_bricks"));
            }
        }
        for (int dy = 2; dy <= 5; dy++) {
            c.add(new VoxelCell(ox, oy + dy, oz, dy % 2 == 0 ? "stone_bricks" : "cut_copper"));
        }
        c.add(new VoxelCell(ox, oy + 6, oz, "lantern"));
        return new GuildStructure(id, title, ox, oy, oz, c);
    }

    private static GuildStructure buildGuildhall(String id, String title, int ox, int oy, int oz) {
        List<VoxelCell> c = new ArrayList<>();
        // 11x9 foundation & floor
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                c.add(new VoxelCell(ox + dx, oy, oz + dz,
                        (Math.abs(dx) == 5 || Math.abs(dz) == 4) ? "cobbled_deepslate" : "spruce_planks"));
            }
        }
        // Walls (height 5) with Spruce timber corner columns, Stone Brick infill, South doorway
        for (int dy = 1; dy <= 5; dy++) {
            for (int dx = -5; dx <= 5; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    boolean wall = Math.abs(dx) == 5 || Math.abs(dz) == 4;
                    if (!wall) continue;
                    boolean door = dz == 4 && Math.abs(dx) <= 1 && dy <= 3;
                    boolean window = dy == 3 && ((Math.abs(dx) == 5 && Math.abs(dz) <= 1) || (dz == -4 && Math.abs(dx) == 2));
                    if (door || window) continue;
                    boolean corner = Math.abs(dx) == 5 && Math.abs(dz) == 4;
                    String mat = corner ? "spruce_log" : (dy == 1 ? "deepslate_bricks" : "stone_bricks");
                    c.add(new VoxelCell(ox + dx, oy + dy, oz + dz, mat));
                }
            }
        }
        // Pitched Copper & Spruce roof
        for (int step = 0; step <= 4; step++) {
            int y = oy + 6 + step;
            for (int dx = -5; dx <= 5; dx++) {
                c.add(new VoxelCell(ox + dx, y, oz - 4 + step, step == 4 ? "cut_copper" : "spruce_planks"));
                if (step < 4) {
                    c.add(new VoxelCell(ox + dx, y, oz + 4 - step, "spruce_planks"));
                }
            }
        }
        // Entrance lanterns
        c.add(new VoxelCell(ox - 2, oy + 4, oz + 5, "lantern"));
        c.add(new VoxelCell(ox + 2, oy + 4, oz + 5, "lantern"));
        return new GuildStructure(id, title, ox, oy, oz, c);
    }

    private static GuildStructure buildClocktower(String id, String title, int ox, int oy, int oz) {
        List<VoxelCell> c = new ArrayList<>();
        // 5x5 tower base up to height 14
        for (int dy = 0; dy <= 14; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    boolean edge = Math.abs(dx) == 2 || Math.abs(dz) == 2;
                    if (dy == 0) {
                        c.add(new VoxelCell(ox + dx, oy, oz + dz, "cobbled_deepslate"));
                        continue;
                    }
                    if (!edge) continue;
                    // Ground door facing North (toward plaza)
                    if (dz == -2 && dx == 0 && dy <= 2) continue;
                    // Belfry openings near top (dy 11..12)
                    if ((dy == 11 || dy == 12) && (dx == 0 || dz == 0)) continue;
                    boolean corner = Math.abs(dx) == 2 && Math.abs(dz) == 2;
                    String mat = corner ? "deepslate_bricks" : (dy >= 10 ? "cut_copper" : "stone_bricks");
                    c.add(new VoxelCell(ox + dx, oy + dy, oz + dz, mat));
                }
            }
        }
        // Spire cap + beacon lantern
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                c.add(new VoxelCell(ox + dx, oy + 15, oz + dz, "cut_copper"));
            }
        }
        c.add(new VoxelCell(ox, oy + 16, oz, "cut_copper"));
        c.add(new VoxelCell(ox, oy + 17, oz, "lantern"));
        return new GuildStructure(id, title, ox, oy, oz, c);
    }

    private static GuildStructure buildArchBridge(String id, String title, int ox, int oy, int oz) {
        List<VoxelCell> c = new ArrayList<>();
        // East-West 11-block arched bridge deck (width 5) + twin gatehouse pillars
        for (int dx = -5; dx <= 5; dx++) {
            int archLift = (Math.abs(dx) <= 2) ? 2 : (Math.abs(dx) <= 4 ? 1 : 0);
            for (int dz = -2; dz <= 2; dz++) {
                String mat = Math.abs(dz) == 2 ? "deepslate_bricks" : "stone_bricks";
                c.add(new VoxelCell(ox + dx, oy + archLift, oz + dz, mat));
                if (Math.abs(dz) == 2) {
                    c.add(new VoxelCell(ox + dx, oy + archLift + 1, oz + dz, "spruce_planks"));
                }
            }
        }
        // Central gatehouse arch & lanterns
        for (int sz : new int[]{-2, 2}) {
            for (int dy = 3; dy <= 6; dy++) {
                c.add(new VoxelCell(ox, oy + dy, oz + sz, "deepslate_bricks"));
            }
            c.add(new VoxelCell(ox, oy + 7, oz + sz, "lantern"));
        }
        for (int dz = -1; dz <= 1; dz++) {
            c.add(new VoxelCell(ox, oy + 6, oz + dz, "cut_copper"));
        }
        return new GuildStructure(id, title, ox, oy, oz, c);
    }

    private static GuildStructure buildWorkshop(String id, String title, int ox, int oy, int oz) {
        List<VoxelCell> c = new ArrayList<>();
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                c.add(new VoxelCell(ox + dx, oy, oz + dz, "spruce_planks"));
            }
        }
        for (int dy = 1; dy <= 4; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    boolean wall = Math.abs(dx) == 3 || Math.abs(dz) == 3;
                    if (!wall) continue;
                    if (dz == 3 && dx == 0 && dy <= 2) continue;
                    boolean corner = Math.abs(dx) == 3 && Math.abs(dz) == 3;
                    c.add(new VoxelCell(ox + dx, oy + dy, oz + dz, corner ? "spruce_log" : "stone_bricks"));
                }
            }
        }
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                c.add(new VoxelCell(ox + dx, oy + 5, oz + dz,
                        (Math.abs(dx) == 3 || Math.abs(dz) == 3) ? "cobbled_deepslate" : "cut_copper"));
            }
        }
        c.add(new VoxelCell(ox, oy + 6, oz, "lantern"));
        return new GuildStructure(id, title, ox, oy, oz, c);
    }
}

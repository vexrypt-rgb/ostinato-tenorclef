package adris.altoclef.competition;

import java.util.ArrayList;
import java.util.List;

/**
 * Generates each competitive team's Home Base, Vault Chests, Trophy Display Wall, and
 * dedicated Dragon Egg Pedestal:
 * <ul>
 *   <li><b>Team Crimson</b> at {@code (-100, y, 0)} — Brick / Cobblestone / Acacia / Red Wool accent</li>
 *   <li><b>Team Cobalt</b> at {@code (+100, y, 0)} — Stone Brick / Deepslate / Spruce / Blue Wool accent</li>
 * </ul>
 */
public final class FactionBasePlanner {

    public record BaseSpec(
            String faction,
            int baseX, int baseY, int baseZ,
            int pedestalX, int pedestalY, int pedestalZ,
            int vaultX, int vaultY, int vaultZ,
            List<ArchitectsGuildPlanner.VoxelCell> cells) {}

    private FactionBasePlanner() {
    }

    public static BaseSpec createBase(String faction, int baseX, int baseY, int baseZ) {
        boolean crimson = "crimson".equalsIgnoreCase(faction);
        String floor = crimson ? "cobblestone" : "stone_bricks";
        String trim = crimson ? "acacia_planks" : "spruce_planks";
        String bannerBlock = crimson ? "red_wool" : "blue_wool";
        String pillar = crimson ? "oak_log" : "spruce_log";

        List<ArchitectsGuildPlanner.VoxelCell> cells = new ArrayList<>();
        // 9x9 Home Vault & Trophy Platform
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                boolean border = Math.abs(dx) == 4 || Math.abs(dz) == 4;
                cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + dx, baseY, baseZ + dz, border ? trim : floor));
            }
        }
        // Four faction-colored corner watch-pillars with torches
        for (int sx : new int[]{-4, 4}) {
            for (int sz : new int[]{-4, 4}) {
                cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + sx, baseY + 1, baseZ + sz, pillar));
                cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + sx, baseY + 2, baseZ + sz, pillar));
                cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + sx, baseY + 3, baseZ + sz, bannerBlock));
                cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + sx, baseY + 4, baseZ + sz, "torch"));
            }
        }
        // Back Trophy Display Wall (north edge z - 4)
        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = 1; dy <= 3; dy++) {
                String mat = (dy == 3) ? bannerBlock : floor;
                cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + dx, baseY + dy, baseZ - 4, mat));
            }
        }
        // Vault Chests + Crafting Table + Furnace along Trophy Wall
        cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX - 2, baseY + 1, baseZ - 3, "chest"));
        cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX - 1, baseY + 1, baseZ - 3, "chest"));
        cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + 1, baseY + 1, baseZ - 3, "crafting_table"));
        cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX + 2, baseY + 1, baseZ - 3, "furnace"));

        // Dedicated Center Dragon Egg Pedestal at (baseX, baseY + 1, baseZ)
        cells.add(new ArchitectsGuildPlanner.VoxelCell(baseX, baseY + 1, baseZ, trim));

        return new BaseSpec(
                faction,
                baseX, baseY, baseZ,
                baseX, baseY + 2, baseZ,
                baseX - 2, baseY + 1, baseZ - 3,
                List.copyOf(cells));
    }
}

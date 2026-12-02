/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.behavior;

import baritone.Baritone;
import baritone.api.utils.IPlayerContext;
import baritone.swarm.center.feed.CenterFeed;
import baritone.swarm.center.host.CenterFeedService;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.swarm.rts.RegionBaseline;
import baritone.swarm.rts.RegionBaseline.Entry;
import baritone.swarm.rts.RegionBaseline.Origin;
import baritone.swarm.rts.RegionBaseline.PolicyMode;
import baritone.swarm.rts.RegionBaseline.Report;
import baritone.swarm.rts.RegionBaseline.Selection;
import baritone.swarm.rts.RegionBaseline.Verdict;
import baritone.swarm.rts.RegionSupplyPlan;
import baritone.swarm.rts.RoleOrder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Ostinato: the player's side of region upkeep ({@code #baseline}). Saves, edits, checks and repairs a
 * {@link RegionBaseline} using only what an ordinary client can see: loaded chunks and block states.
 * <p>
 * Nothing here ticks or scans in the background. Every call reads exactly the saved region (capped at
 * {@value RegionBaseline#MAX_EDGE} blocks an edge and {@value RegionBaseline#MAX_CELLS} managed cells), and a repair
 * is handed to {@link BlueprintBehavior}'s scoped, settle-verified, retry-bounded, cancellable repair session.
 */
public final class RegionUpkeep {

    private final Baritone baritone;
    private final IPlayerContext ctx;

    public RegionUpkeep(Baritone baritone) {
        this.baritone = baritone;
        this.ctx = baritone.getPlayerContext();
    }

    /** What the player pointed at: individual cells and/or boxes (x1,y1,z1,x2,y2,z2), all inside the baseline. */
    public record Picks(List<int[]> cells, List<int[]> boxes) {
        public Picks {
            cells = cells == null ? List.of() : List.copyOf(cells);
            boxes = boxes == null ? List.of() : List.copyOf(boxes);
        }

        public boolean isEmpty() {
            return cells.isEmpty() && boxes.isEmpty();
        }

        Selection selection() {
            java.util.Set<Long> keys = new java.util.LinkedHashSet<>();
            for (int[] c : cells) {
                keys.add(Blueprint.cellKey(c[0], c[1], c[2]));
            }
            return new Selection(keys, boxes);
        }
    }

    /** Policy configuration patch parsed from {@code #baseline policy <name> ...}. */
    public record PolicyPatch(PolicyMode mode,
                              Integer cap,
                              List<String> families,
                              int[] supplyChest,
                              boolean clearSupply,
                              Boolean autoUpkeep,
                              Integer intervalTicks,
                              List<int[]> addZones,
                              boolean clear) {
        public PolicyPatch {
            families = families == null ? null : List.copyOf(families);
            supplyChest = supplyChest == null ? null : supplyChest.clone();
            addZones = addZones == null ? List.of() : List.copyOf(addZones);
        }

        public boolean isQueryOnly() {
            return mode == null && cap == null && families == null && supplyChest == null && !clearSupply
                    && autoUpkeep == null && intervalTicks == null && addZones.isEmpty() && !clear;
        }
    }

    public static Path dir() {
        Path game = Minecraft.getInstance().gameDirectory.toPath();
        return CenterFeedService.dir(Baritone.settings(), game).resolve("baselines");
    }

    // ---- identity ------------------------------------------------------------------------------------------------

    /** The save folder for singleplayer, the server address for multiplayer. No whitespace, stable across restarts. */
    public String worldId() {
        Minecraft mc = ctx.minecraft();
        if (mc.hasSingleplayerServer()) {
            Path root = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            Path leaf = root.getFileName();
            return "sp:" + (leaf == null ? "world" : leaf.toString().replaceAll("\\s", "_"));
        }
        var server = mc.getCurrentServer();
        if (server == null) {
            throw new IllegalArgumentException("not connected to a world");
        }
        return (server.isRealm() ? "realm:" : "mp:") + server.ip.trim().toLowerCase(Locale.ROOT).replaceAll("\\s", "_");
    }

    public String dimensionId() {
        ClientLevel w = ctx.minecraft().level;
        if (w == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
        return w.dimension().identifier().toString();
    }

    private void requireWorld() {
        if (ctx.world() == null || ctx.player() == null) {
            throw new IllegalArgumentException("world is not loaded");
        }
    }

    // ---- files ---------------------------------------------------------------------------------------------------

    public RegionBaseline load(String name) {
        Path file = dir().resolve(RegionBaseline.fileName(name));
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("no baseline named " + RegionBaseline.safeName(name)
                    + "; baseline save <name> [region] first");
        }
        try {
            return RegionBaseline.read(Files.readString(file));
        } catch (IOException e) {
            throw new IllegalArgumentException("could not read baseline: " + e.getMessage());
        }
    }

    /** Loads {@code name} and refuses it unless it belongs to the world and dimension the player is in. */
    private RegionBaseline loadHere(String name) {
        requireWorld();
        RegionBaseline b = load(name);
        if (!b.sameWorld(worldId(), dimensionId())) {
            throw new IllegalArgumentException("baseline " + b.name() + " belongs to " + b.world() + " "
                    + b.dimension() + ", not this world (" + worldId() + " " + dimensionId() + "); nothing was touched");
        }
        return b;
    }

    RegionBaseline loadHerePublic(String name) {
        return loadHere(name);
    }

    private void store(RegionBaseline b) {
        try {
            CenterFeed.writeAtomic(dir().resolve(RegionBaseline.fileName(b.name())), b.write());
        } catch (IOException e) {
            throw new IllegalArgumentException("could not save baseline: " + e.getMessage());
        }
    }

    public List<String> list() {
        List<String> out = new ArrayList<>();
        Path d = dir();
        if (!Files.isDirectory(d)) {
            return out;
        }
        try (Stream<Path> s = Files.list(d)) {
            s.filter(p -> p.getFileName().toString().endsWith(".baseline")).sorted().forEach(p -> {
                try {
                    RegionBaseline b = RegionBaseline.read(Files.readString(p));
                    out.add(b.name() + " " + RoleOrder.boxText(b.box()) + " " + b.size() + " cells, " + b.policySummary()
                            + ", " + b.world() + " " + b.dimension());
                } catch (IOException | RuntimeException e) {
                    out.add(p.getFileName() + " (unreadable: " + e.getMessage() + ")");
                }
            });
        } catch (IOException ignored) {
            // empty listing
        }
        return out;
    }

    // ---- observation ---------------------------------------------------------------------------------------------

    private BlueprintRepairSession.WorldReader reader() {
        return (x, y, z) -> BlueprintStateHelper.observe(ctx.world(), new BlockPos(x, y, z));
    }

    BlueprintRepairSession.WorldReader readerPublic() {
        return reader();
    }

    /** Counts every non-equipment item in the player's inventory by normalized item id. */
    static Map<String, Integer> playerInventoryCounts(LocalPlayer player) {
        Map<String, Integer> out = new TreeMap<>();
        if (player == null) {
            return out;
        }
        for (ItemStack s : player.getInventory().getNonEquipmentItems()) {
            if (!s.isEmpty()) {
                String id = BuiltInRegistries.ITEM.getKey(s.getItem()).getPath();
                out.merge(RegionSupplyPlan.normalizeId(id), s.getCount(), Integer::sum);
            }
        }
        return out;
    }

    /** Contents that must never be overwritten or cleared: anything with a block entity (chests, barrels, furnaces...). */
    static boolean isProtected(String blockId) {
        Block b = BlueprintStateHelper.lookupBlock(blockId);
        return b != null && b.defaultBlockState().hasBlockEntity();
    }

    /** Static masonry the baseline manages: full, light-blocking blocks (and stairs/slabs), no fluids, no containers. */
    private static boolean isStaticMasonry(BlockState s) {
        return s.canOcclude() && s.getFluidState().isEmpty() && !s.hasBlockEntity();
    }

    // ---- commands ------------------------------------------------------------------------------------------------

    /**
     * Snapshots the region from the loaded world. Refuses when any cell is in an unloaded chunk, so a baseline never
     * silently omits part of the wall. Containers are recorded as explicit exclusions, other non-masonry (plants,
     * glass, fluids) is simply not managed. A baseline of the same name is replaced.
     */
    public String save(String name, int[] box) {
        requireWorld();
        RegionBaseline b = new RegionBaseline(name, worldId(), dimensionId(), box, System.currentTimeMillis());
        int[] r = b.box();
        List<String> unloaded = new ArrayList<>();
        int skipped = 0;
        int containers = 0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = r[0]; x <= r[3]; x++) {
            for (int y = r[1]; y <= r[4]; y++) {
                for (int z = r[2]; z <= r[5]; z++) {
                    pos.set(x, y, z);
                    if (!ctx.world().getChunkSource().hasChunk(x >> 4, z >> 4)) {
                        if (unloaded.size() < 3) {
                            unloaded.add(x + "," + y + "," + z);
                        }
                        skipped = -1;
                        continue;
                    }
                    BlockState s = ctx.world().getBlockState(pos);
                    if (s.isAir()) {
                        continue;
                    }
                    if (s.hasBlockEntity()) {
                        b.exclude(x, y, z, "container or block entity");
                        containers++;
                        continue;
                    }
                    if (!isStaticMasonry(s)) {
                        if (skipped >= 0) {
                            skipped++;
                        }
                        continue;
                    }
                    BlueprintRepairSession.CellObservation o = BlueprintStateHelper.observeState(s);
                    b.capture(new Entry(x, y, z, o.block(), RegionBaseline.structuralProperties(o.block(), o.properties()),
                            Origin.SNAPSHOT));
                }
            }
        }
        if (skipped < 0) {
            throw new IllegalArgumentException("part of " + RoleOrder.boxText(r) + " is not loaded (e.g. "
                    + String.join(" ", unloaded) + "); stand near it so the whole region is loaded, then save again");
        }
        if (b.size() == 0) {
            throw new IllegalArgumentException("no static masonry found in " + RoleOrder.boxText(r));
        }
        store(b);
        notifyConfigChanged(b.name());
        return b.name() + ": saved " + b.size() + " cells in " + RoleOrder.boxText(r) + " (" + b.world() + " "
                + b.dimension() + ")" + (containers > 0 ? ", " + containers + " containers left unmanaged" : "")
                + (skipped > 0 ? ", " + skipped + " non-masonry cells ignored" : "");
    }

    /** Accepts the current in-world state of the selected cells as the approved one (a doorway reads as air). */
    public String accept(String name, Picks picks) {
        RegionBaseline b = loadHere(name);
        int accepted = 0, unchanged = 0, unloaded = 0, refused = 0;
        for (int[] c : cellsOf(b, picks)) {
            BlueprintRepairSession.CellObservation o = BlueprintStateHelper.observe(ctx.world(), new BlockPos(c[0], c[1], c[2]));
            if (!o.loaded()) {
                unloaded++;
            } else if (!o.isAir() && isProtected(o.block())) {
                refused++; // a container is never baselined; exclude it instead
            } else if (b.accept(c[0], c[1], c[2], o.isAir() ? "air" : o.block(),
                    o.isAir() ? Map.of() : RegionBaseline.structuralProperties(o.block(), o.properties()))) {
                accepted++;
            } else {
                unchanged++;
            }
        }
        store(b);
        notifyConfigChanged(b.name());
        return b.name() + ": accepted " + accepted + " cells as the approved state"
                + (unchanged > 0 ? ", " + unchanged + " already approved" : "")
                + (unloaded > 0 ? ", " + unloaded + " not loaded (skipped)" : "")
                + (refused > 0 ? ", " + refused + " containers refused (use exclude)" : "");
    }

    /** Marks the selected cells unmanaged: never compared, restored or reported. */
    public String exclude(String name, Picks picks, String reason) {
        RegionBaseline b = loadHere(name);
        int n = 0;
        for (int[] c : cellsOf(b, picks)) {
            if (b.exclude(c[0], c[1], c[2], reason)) {
                n++;
            }
        }
        store(b);
        notifyConfigChanged(b.name());
        return b.name() + ": " + n + " cells are now unmanaged (" + b.exclusions().size() + " in all)";
    }

    public String policy(String name, int[] zone, boolean clear) {
        return configurePolicy(name, new PolicyPatch(null, null, null, null, false, null, null,
                zone == null ? List.of() : List.of(zone), clear));
    }

    /** Configures per-region standing repair policy, safety cap, approved families, supply chest, zones, and auto-upkeep. */
    public String configurePolicy(String name, PolicyPatch patch) {
        RegionBaseline b = loadHere(name);
        if (patch != null && !patch.isQueryOnly()) {
            if (patch.clear()) {
                b.clearZones();
                b.setPolicyMode(PolicyMode.MANUAL_REVIEW_ONLY);
                b.setMaxBlocksPerCycle(0);
                b.setApprovedFamilies(List.of());
                b.setAutoUpkeep(false);
            }
            for (int[] z : patch.addZones()) {
                b.addZone(z);
            }
            if (patch.mode() != null) {
                b.setPolicyMode(patch.mode());
            }
            if (patch.cap() != null) {
                b.setMaxBlocksPerCycle(patch.cap());
            }
            if (patch.families() != null) {
                b.setApprovedFamilies(patch.families());
            }
            if (patch.clearSupply()) {
                b.setSupplyChest(null);
            } else if (patch.supplyChest() != null) {
                validateSupplyChestIfLoaded(patch.supplyChest());
                b.setSupplyChest(patch.supplyChest());
            }
            if (patch.intervalTicks() != null) {
                b.setCheckIntervalTicks(patch.intervalTicks());
            }
            if (patch.autoUpkeep() != null) {
                b.setAutoUpkeep(patch.autoUpkeep());
            } else if (patch.mode() != null && patch.mode() != PolicyMode.MANUAL_REVIEW_ONLY) {
                b.setAutoUpkeep(true);
            }
            store(b);
            notifyConfigChanged(b.name());
            if (b.autoUpkeep() && baritone.getRegionUpkeepBehavior() != null) {
                baritone.getRegionUpkeepBehavior().resume(b.name());
            }
        }
        return b.name() + ": policy " + b.policySummary();
    }

    /** Designates, queries, or clears the supply chest for baseline {@code name}. */
    public String supply(String name, int[] chestPos, boolean clear) {
        RegionBaseline b = loadHere(name);
        if (clear) {
            b.setSupplyChest(null);
            store(b);
            notifyConfigChanged(b.name());
            return b.name() + ": supply chest cleared";
        }
        if (chestPos != null) {
            validateSupplyChestIfLoaded(chestPos);
            b.setSupplyChest(chestPos);
            store(b);
            notifyConfigChanged(b.name());
        }
        int[] cur = b.supplyChest();
        if (cur == null) {
            return b.name() + ": no supply chest configured";
        }
        return b.name() + ": supply chest at " + cur[0] + "," + cur[1] + "," + cur[2];
    }

    /** Enables or disables scheduled background upkeep for baseline {@code name}. */
    public String watch(String name, boolean enable) {
        RegionBaseline b = loadHere(name);
        b.setAutoUpkeep(enable);
        store(b);
        notifyConfigChanged(b.name());
        if (enable && baritone.getRegionUpkeepBehavior() != null) {
            baritone.getRegionUpkeepBehavior().resume(b.name());
        }
        return b.name() + ": auto-upkeep " + (enable ? "on (every " + b.checkIntervalTicks() + " ticks)" : "off");
    }

    /** Clears cap-exceeded / shortage / retry pause on {@code name} (or all baselines if {@code name} is null). */
    public String resume(String name) {
        if (name != null && !name.isBlank()) {
            RegionBaseline b = loadHere(name);
            if (baritone.getRegionUpkeepBehavior() != null) {
                baritone.getRegionUpkeepBehavior().resume(b.name());
            }
            return b.name() + ": resumed (" + b.policySummary() + ")";
        }
        if (baritone.getRegionUpkeepBehavior() != null) {
            baritone.getRegionUpkeepBehavior().resume(null);
        }
        return "resumed scheduled upkeep";
    }

    /** Human-readable status of upkeep policy, active cycle, pause state, and last deficit for {@code name}. */
    public String status(String name) {
        RegionUpkeepBehavior beh = baritone.getRegionUpkeepBehavior();
        if (name == null || name.isBlank()) {
            if (beh == null) {
                return "idle";
            }
            return "phase=" + beh.phase()
                    + (beh.activeBaseline() != null ? " active=" + beh.activeBaseline() : "")
                    + (beh.isGloballyPaused() ? " (paused)" : "");
        }
        RegionBaseline b = loadHere(name);
        StringBuilder sb = new StringBuilder(b.name()).append(": ").append(b.policySummary());
        if (beh != null) {
            if (b.name().equals(beh.activeBaseline()) && beh.isBusy()) {
                sb.append(" | active=").append(beh.phase());
            }
            if (beh.isPausedForReview(b.name())) {
                sb.append(" | PAUSED_FOR_REVIEW");
            }
            String st = beh.lastStatus(b.name());
            if (!st.isEmpty()) {
                sb.append(" | ").append(st);
            }
        }
        return sb.toString();
    }

    private void validateSupplyChestIfLoaded(int[] pos) {
        BlockPos bp = new BlockPos(pos[0], pos[1], pos[2]);
        if (ctx.world().getChunkSource().hasChunk(bp.getX() >> 4, bp.getZ() >> 4)) {
            BlockState s = ctx.world().getBlockState(bp);
            if (!s.hasBlockEntity()) {
                throw new IllegalArgumentException("no supply container at " + bp.toShortString()
                        + " (found " + BlueprintStateHelper.observeState(s).block() + ")");
            }
        }
    }

    private void notifyConfigChanged(String baselineName) {
        if (baritone.getRegionUpkeepBehavior() != null) {
            baritone.getRegionUpkeepBehavior().clearBaselinePause(baselineName);
        }
    }

    /** The diff of the saved region against what is loaded now; authorizes only the baseline's standing policy/zones. */
    public Report check(String name) {
        return loadHere(name).diff(reader(), RegionUpkeep::isProtected, Selection.NONE);
    }

    public String checkText(String name) {
        RegionBaseline b = loadHere(name);
        Report r = b.diff(reader(), RegionUpkeep::isProtected, Selection.NONE);
        StringBuilder sb = new StringBuilder(b.name()).append(": ").append(r.summary());
        if (r.capExceeded()) {
            sb.append("\n  paused: ").append(r.capCandidateCount())
                    .append(" missing blocks exceed policy cap (").append(r.capLimit())
                    .append("); review diffs, accept deliberate edits, or run #baseline repair ")
                    .append(b.name()).append(" confirm");
        }
        append(sb, "review", r.of(Verdict.REVIEW), 8);
        append(sb, "restore (standing policy)", r.of(Verdict.RESTORE), 4);
        if (r.restore() > 0) {
            Blueprint bp = b.restoreBlueprint(r, RegionBaseline.repairBlueprintName(b.name()));
            Map<String, Integer> bom = RegionSupplyPlan.billOfMaterials(bp);
            sb.append("\n  materials needed: ").append(RegionSupplyPlan.formatBom(bom));
        }
        if (r.unknown() > 0) {
            sb.append("\n  unknown: ").append(r.unknown()).append(" cells in unloaded chunks stay unknown until revisited");
        }
        return sb.toString();
    }

    /**
     * Restores the differences authorized by {@code picks} or by the baseline's standing policy/zones, withdrawing
     * exact missing blocks from the designated supply chest when configured, then hands those cells to the
     * settle-verified repair session. Everything else (accepted edits, unmanaged cells, unloaded cells,
     * out-of-policy/unclassified differences, containers) is left alone and reported.
     */
    public String repair(String name, Picks picks) {
        return repair(name, picks, false);
    }

    public String repair(String name, Picks picks, boolean confirm) {
        RegionBaseline b = loadHere(name);
        Selection sel = picks == null ? Selection.NONE : picks.selection();
        Report r = b.diff(reader(), RegionUpkeep::isProtected, sel, confirm);
        StringBuilder sb = new StringBuilder(b.name()).append(": ").append(r.summary());
        append(sb, "review", r.of(Verdict.REVIEW), 8);
        if (r.unknown() > 0) {
            sb.append("\n  unknown: ").append(r.unknown()).append(" cells in unloaded chunks were left alone");
        }
        if (r.capExceeded() && !confirm) {
            return sb.append("\n  repair paused for player review: ").append(r.capCandidateCount())
                    .append(" missing blocks exceed policy cap (").append(r.capLimit())
                    .append("); accept deliberate edits or run #baseline repair ").append(b.name()).append(" confirm")
                    .toString();
        }
        if (r.restore() == 0) {
            return sb.append("\n  nothing authorized to restore").toString();
        }
        Blueprint bp = b.restoreBlueprint(r, RegionBaseline.repairBlueprintName(b.name()));
        Map<String, Integer> bom = RegionSupplyPlan.billOfMaterials(bp);
        RegionSupplyPlan.Shortfall invShort = ctx.player().getAbilities().instabuild
                ? new RegionSupplyPlan.Shortfall(Map.of(), bom, Map.of(), Map.of(), false)
                : RegionSupplyPlan.inventoryShortfall(bom, playerInventoryCounts(ctx.player()));
        if (!invShort.isEmpty()) {
            if (b.hasSupplyChest() && baritone.getRegionUpkeepBehavior() != null) {
                notifyConfigChanged(b.name());
                String supplyMsg = baritone.getRegionUpkeepBehavior().startSupplyAndRepair(b, bp, bom, sel, confirm);
                return sb.append("\n  ").append(supplyMsg).toString();
            }
            return sb.append("\n  repair not started, short of materials: ").append(invShort.describe()).toString();
        }
        // Everything in the saved region except the authorized cells is off limits to the builder and pathfinder:
        // approved masonry, accepted openings and unclassified differences must survive the repair untouched.
        int[] region = b.box();
        if (baritone.getRegionUpkeepBehavior() != null) {
            baritone.getRegionUpkeepBehavior().trackDirectRepair(b, bom);
        }
        String started = baritone.getBlueprintBehavior().repairCells(bp, (x, y, z) ->
                x >= region[0] && x <= region[3] && y >= region[1] && y <= region[4] && z >= region[2] && z <= region[5]
                        && bp.at(x, y, z) == null, region);
        return sb.append("\n  ").append(started).toString();
    }

    // ---- selection helpers ---------------------------------------------------------------------------------------

    /** The distinct cells of {@code picks}, clipped to the baseline region; an explicit cell outside it is an error. */
    private static List<int[]> cellsOf(RegionBaseline b, Picks picks) {
        int[] r = b.box();
        List<int[]> out = new ArrayList<>();
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int[] c : picks.cells()) {
            if (!b.contains(c[0], c[1], c[2])) {
                throw new IllegalArgumentException("cell " + c[0] + "," + c[1] + "," + c[2]
                        + " is outside the baseline region " + RoleOrder.boxText(r));
            }
            if (seen.add(Blueprint.cellKey(c[0], c[1], c[2]))) {
                out.add(c);
            }
        }
        for (int[] box : picks.boxes()) {
            for (int x = Math.max(box[0], r[0]); x <= Math.min(box[3], r[3]); x++) {
                for (int y = Math.max(box[1], r[1]); y <= Math.min(box[4], r[4]); y++) {
                    for (int z = Math.max(box[2], r[2]); z <= Math.min(box[5], r[5]); z++) {
                        if (seen.add(Blueprint.cellKey(x, y, z))) {
                            out.add(new int[]{x, y, z});
                        }
                    }
                }
            }
        }
        return out;
    }

    private static void append(StringBuilder sb, String label, List<RegionBaseline.Finding> list, int limit) {
        if (list.isEmpty()) {
            return;
        }
        sb.append("\n  ").append(label).append(':');
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            RegionBaseline.Finding f = list.get(i);
            sb.append("\n    ").append(f.x()).append(',').append(f.y()).append(',').append(f.z()).append(' ')
                    .append(f.expected()).append(" was ").append(f.actual()).append(" (").append(f.reason()).append(')');
        }
        if (list.size() > limit) {
            sb.append("\n    ... and ").append(list.size() - limit).append(" more");
        }
    }
}

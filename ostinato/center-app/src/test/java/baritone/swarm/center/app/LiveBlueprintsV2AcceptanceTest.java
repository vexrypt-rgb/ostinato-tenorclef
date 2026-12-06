package baritone.swarm.center.app;

import baritone.swarm.center.CenterLayout;
import baritone.swarm.center.channel.CenterRequest;
import baritone.swarm.rts.BlockStateSpec;
import baritone.swarm.rts.BlockStateSpec.Need;
import baritone.swarm.rts.BlockStateSpec.PropKind;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintDependencies;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.swarm.rts.BlueprintRepairSession.Action;
import baritone.swarm.rts.BlueprintRepairSession.ActionKind;
import baritone.swarm.rts.BlueprintRepairSession.CellObservation;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;

import static org.junit.Assert.*;

/**
 * Ostinato: acceptance and edge-case tests for Wave 2 live blueprints, a contraption room with doors, trapdoors, a
 * double chest, corner stairs, pistons, an observer, repeaters with delays, a comparator, a lever, a button, a
 * furnace, a hopper, a fence, a wall and a pane.
 *
 * <p>The world here is a small simulator that follows the rules the real game follows and the repair session must
 * respect: placement fixes the placement properties and gives every other property its vanilla default (a fresh repeater
 * has delay 1), a plain click steps repeater delay / comparator mode / open, neighbour-derived properties settle only
 * once the neighbours are right, and a running circuit flips powered / lit / extended every few ticks.
 * <ul>
 *   <li>Pass case: import -&gt; save -&gt; reload -&gt; verify (&gt;= 8 wrong cells highlighted) -&gt; repair -&gt; independent
 *       verification of every static property, with no repair loop on the toggling redstone states.</li>
 *   <li>Edge cases: legacy and Phase 2.1 files, truly unsupported properties, a live edit in the middle of a repair.</li>
 * </ul>
 */
public class LiveBlueprintsV2AcceptanceTest {

    private static final int OX = 10, OY = -60, OZ = 20;

    // ---- the fixture -------------------------------------------------------------------------------------------------

    static List<OstSchematic.Cell> contraptionRoom() {
        List<OstSchematic.Cell> cells = new ArrayList<>();
        for (int x = 0; x < 8; x++) {
            for (int z = 0; z < 7; z++) {
                cells.add(new OstSchematic.Cell(x, 0, z, "stone_bricks")); // legacy name-only floor
            }
        }
        cells.add(new OstSchematic.Cell(5, 1, 0, "stone_bricks"));   // under the trapdoor
        cells.add(new OstSchematic.Cell(7, 1, 2, "stone_bricks"));   // the lever hangs on this
        // doors: lower and upper halves
        cells.add(new OstSchematic.Cell(1, 1, 0, "oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]"));
        cells.add(new OstSchematic.Cell(1, 2, 0, "oak_door[facing=south,half=upper,hinge=left,open=false,powered=false]"));
        cells.add(new OstSchematic.Cell(3, 1, 0, "spruce_door[facing=south,half=lower,hinge=right,open=true,powered=false]"));
        cells.add(new OstSchematic.Cell(3, 2, 0, "spruce_door[facing=south,half=upper,hinge=right,open=true,powered=false]"));
        cells.add(new OstSchematic.Cell(5, 2, 0, "oak_trapdoor[facing=north,half=top,open=true,powered=false,waterlogged=false]"));
        // double chest
        cells.add(new OstSchematic.Cell(1, 1, 3, "chest[facing=north,type=left,waterlogged=false]"));
        cells.add(new OstSchematic.Cell(2, 1, 3, "chest[facing=north,type=right,waterlogged=false]"));
        // corner stairs
        cells.add(new OstSchematic.Cell(4, 1, 3, "oak_stairs[facing=north,half=bottom,shape=inner_right,waterlogged=false]"));
        cells.add(new OstSchematic.Cell(4, 1, 4, "oak_stairs[facing=east,half=bottom,shape=straight,waterlogged=false]"));
        // pistons and observer
        cells.add(new OstSchematic.Cell(1, 1, 5, "piston[extended=false,facing=up]"));
        cells.add(new OstSchematic.Cell(2, 1, 5, "sticky_piston[extended=false,facing=east]"));
        cells.add(new OstSchematic.Cell(3, 1, 5, "observer[facing=north,powered=false]"));
        // repeaters with specific delays, a comparator
        cells.add(new OstSchematic.Cell(5, 1, 3, "repeater[delay=3,facing=east,locked=false,powered=false]"));
        cells.add(new OstSchematic.Cell(5, 1, 5, "repeater[delay=2,facing=west,locked=false,powered=false]"));
        cells.add(new OstSchematic.Cell(6, 1, 4, "comparator[facing=north,mode=subtract,powered=false]"));
        // lever, button, furnace, hopper
        cells.add(new OstSchematic.Cell(6, 1, 2, "lever[face=wall,facing=west,powered=false]"));
        cells.add(new OstSchematic.Cell(7, 1, 5, "stone_button[face=floor,facing=north,powered=false]"));
        cells.add(new OstSchematic.Cell(6, 1, 6, "furnace[facing=south,lit=true]"));
        cells.add(new OstSchematic.Cell(5, 1, 6, "hopper[enabled=true,facing=down]"));
        // connected blocks
        cells.add(new OstSchematic.Cell(0, 1, 2, "oak_fence[east=false,north=false,south=true,waterlogged=false,west=false]"));
        cells.add(new OstSchematic.Cell(0, 1, 3, "oak_fence[east=false,north=true,south=true,waterlogged=false,west=false]"));
        cells.add(new OstSchematic.Cell(0, 1, 4, "oak_fence[east=false,north=true,south=false,waterlogged=false,west=false]"));
        cells.add(new OstSchematic.Cell(0, 1, 6, "glass_pane[east=false,north=false,south=false,waterlogged=false,west=false]"));
        return cells;
    }

    /** The cells (world coordinates) the fixture pre-places wrong. */
    static final int[][] WRONG = {
            {1, 1, 0}, {1, 2, 0},   // door A faces the wrong way (both halves)
            {3, 1, 0}, {3, 2, 0},   // door B hinge on the wrong side
            {5, 2, 0},              // trapdoor closed, wanted open
            {1, 1, 3}, {2, 1, 3},   // double chest faces east, wanted north
            {4, 1, 3},              // corner stair faces south
            {1, 1, 5},              // piston faces down
            {3, 1, 5},              // observer faces south
            {5, 1, 3},              // repeater delay 1, wanted 3
            {5, 1, 5},              // repeater faces east, wanted west
            {6, 1, 4},              // comparator in compare mode, wanted subtract
            {6, 1, 2},              // lever on the floor, wanted on the wall
            {6, 1, 6},              // furnace faces north, wanted south
    };

    // ---- the simulated world -----------------------------------------------------------------------------------------

    static final class Sim {
        final Blueprint bp;
        final Map<Long, CellObservation> world = new HashMap<>();
        final Set<Long> stuckDerived = new HashSet<>();
        int builderStarts, adjustRuns, adjustClicks, placements;
        long tick;
        boolean noise = true;

        Sim(Blueprint bp) {
            this.bp = bp;
        }

        CellObservation read(int x, int y, int z) {
            return world.getOrDefault(Blueprint.cellKey(x, y, z), CellObservation.air());
        }

        void put(int x, int y, int z, String spec) {
            BlockStateSpec.Parsed p = BlockStateSpec.parse(spec);
            world.put(Blueprint.cellKey(x, y, z), CellObservation.of(p.block(), p.properties()));
        }

        void remove(int x, int y, int z) {
            world.put(Blueprint.cellKey(x, y, z), CellObservation.air());
        }

        void fillExact(int[][] except) {
            Set<Long> skip = new HashSet<>();
            if (except != null) {
                for (int[] c : except) {
                    skip.add(Blueprint.cellKey(OX + c[0], OY + c[1], OZ + c[2]));
                }
            }
            for (Blueprint.Cell c : bp.cells()) {
                if (!skip.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                    world.put(Blueprint.cellKey(c.x(), c.y(), c.z()), CellObservation.of(c.block(), fullState(c)));
                }
            }
        }

        /** What the game reports for a block placed from {@code c}: states it was asked for, defaults elsewhere. */
        Map<String, String> fullState(Blueprint.Cell c) {
            Map<String, String> out = new TreeMap<>();
            for (String name : BlockStateSpec.modelledProperties(c.block())) {
                String want = c.properties().get(name);
                out.put(name, want != null ? want : defaultValue(c.block(), name));
            }
            return out;
        }

        static String defaultValue(String block, String name) {
            return switch (name) {
                case "delay" -> "1";
                case "mode" -> "compare";
                case "shape" -> "straight";
                case "type" -> BlockStateSpec.familyOf(block) == BlockStateSpec.Family.CHEST ? "single" : "bottom";
                case "facing" -> "north";
                case "half" -> BlockStateSpec.familyOf(block) == BlockStateSpec.Family.DOOR ? "lower"
                        : BlockStateSpec.familyOf(block) == BlockStateSpec.Family.TRAPDOOR ? "bottom" : "bottom";
                case "hinge" -> "left";
                case "face" -> "floor";
                case "axis" -> "y";
                case "up", "north", "east", "south", "west" -> BlockStateSpec.familyOf(block) == BlockStateSpec.Family.WALL ? "none" : "false";
                default -> "false";
            };
        }

        /** The builder: breaks and places the cells that need placing, in one go, support first. */
        void build(Set<Long> targets, Set<Long> replace) {
            builderStarts++;
            List<Blueprint.Cell> order = new ArrayList<>();
            for (Blueprint.Cell c : bp.cells()) {
                if (targets.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                    order.add(c);
                }
            }
            // supports first
            order.sort((a, b) -> Integer.compare(a.y(), b.y()));
            for (Blueprint.Cell c : order) {
                if (replace.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                    remove(c.x(), c.y(), c.z()); // the builder breaks the block before it places the new one
                }
            }
            for (Blueprint.Cell c : order) {
                long key = Blueprint.cellKey(c.x(), c.y(), c.z());
                CellObservation now = read(c.x(), c.y(), c.z());
                boolean forced = replace.contains(key);
                Need need = now.isAir() ? Need.PLACE
                        : BlockStateSpec.need(c.block(), c.properties(), now.block(), now.properties());
                if (need != Need.PLACE && !forced) {
                    continue; // the builder leaves adjusted / derived / matching cells alone
                }
                if (!supportStands(c)) {
                    continue; // nothing to hang it on: ordinary placement is refused
                }
                place(c);
            }
        }

        private boolean supportStands(Blueprint.Cell c) {
            int[] off = BlockStateSpec.supportOffset(c.block(), c.properties());
            return off == null || !read(c.x() + off[0], c.y() + off[1], c.z() + off[2]).isAir();
        }

        private void place(Blueprint.Cell c) {
            placements++;
            if (BlockStateSpec.isDoorUpper(c.block(), c.properties())) {
                return; // comes with the lower half
            }
            Map<String, String> st = fullState(c);
            // derived values start from the game's neighbour-less default
            for (String name : BlockStateSpec.propsOfKind(c.block(), c.properties(), PropKind.DERIVED).keySet()) {
                st.put(name, defaultValue(c.block(), name));
            }
            for (String name : BlockStateSpec.propsOfKind(c.block(), c.properties(), PropKind.ADJUST).keySet()) {
                st.put(name, defaultValue(c.block(), name)); // a fresh repeater has delay 1, a door is closed
            }
            world.put(Blueprint.cellKey(c.x(), c.y(), c.z()), CellObservation.of(c.block(), st));
            if (BlockStateSpec.isDoorLower(c.block(), c.properties())) {
                Blueprint.Cell up = bp.at(c.x(), c.y() + 1, c.z());
                if (up != null) {
                    Map<String, String> ust = fullState(up);
                    ust.put("open", "false");
                    world.put(Blueprint.cellKey(up.x(), up.y(), up.z()), CellObservation.of(up.block(), ust));
                }
            }
            int[] partner = BlockStateSpec.chestPartnerOffset(c.block(), c.properties());
            if (partner != null) {
                long pk = Blueprint.cellKey(c.x() + partner[0], c.y() + partner[1], c.z() + partner[2]);
                CellObservation other = world.getOrDefault(pk, CellObservation.air());
                if (other.block().equals(c.block()) && c.properties().get("facing").equals(other.properties().get("facing"))
                        && "single".equals(other.properties().get("type"))) {
                    Map<String, String> merged = new TreeMap<>(st);
                    merged.put("type", c.properties().get("type"));
                    world.put(Blueprint.cellKey(c.x(), c.y(), c.z()), CellObservation.of(c.block(), merged));
                    Map<String, String> ot = new TreeMap<>(other.properties());
                    ot.put("type", BlockStateSpec.chestPartnerType(c.properties().get("type")));
                    world.put(pk, CellObservation.of(other.block(), ot));
                }
            }
        }

        /** A plain right-click: repeater delay cycles, comparator mode and open toggle. */
        void adjust(Set<Long> keys) {
            adjustRuns++;
            for (Blueprint.Cell c : bp.cells()) {
                if (!keys.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                    continue;
                }
                CellObservation now = read(c.x(), c.y(), c.z());
                if (!now.block().equals(c.block())) {
                    continue;
                }
                Map<String, String> p = new TreeMap<>(now.properties());
                Map<String, String> want = BlockStateSpec.propsOfKind(c.block(), c.properties(), PropKind.ADJUST);
                int clicks = BlockStateSpec.clicksToAdjust(c.block(), p, want);
                adjustClicks += clicks;
                for (Map.Entry<String, String> e : want.entrySet()) {
                    p.put(e.getKey(), e.getValue());
                }
                world.put(Blueprint.cellKey(c.x(), c.y(), c.z()), CellObservation.of(c.block(), p));
                if (BlockStateSpec.isDoorLower(c.block(), c.properties())) {
                    Blueprint.Cell up = bp.at(c.x(), c.y() + 1, c.z());
                    CellObservation uo = up == null ? null : read(up.x(), up.y() + 0, up.z());
                    if (uo != null && uo.block().equals(up.block())) {
                        Map<String, String> up2 = new TreeMap<>(uo.properties());
                        up2.put("open", want.getOrDefault("open", up2.get("open")));
                        world.put(Blueprint.cellKey(up.x(), up.y(), up.z()), CellObservation.of(up.block(), up2));
                    }
                }
            }
        }

        /** The game's neighbour updates: derived properties become what the blueprint expects once the neighbours are right. */
        void settle() {
            for (Blueprint.Cell c : bp.cells()) {
                CellObservation now = read(c.x(), c.y(), c.z());
                if (!now.block().equals(c.block())) {
                    continue;
                }
                Map<String, String> derived = BlockStateSpec.propsOfKind(c.block(), c.properties(), PropKind.DERIVED);
                if (derived.isEmpty() || BlockStateSpec.familyOf(c.block()) == BlockStateSpec.Family.CHEST) {
                    continue; // double chests merge when the second half is placed, not by a neighbour update
                }
                if (stuckDerived.contains(Blueprint.cellKey(c.x(), c.y(), c.z()))) {
                    continue;
                }
                boolean neighboursRight = true;
                for (long nk : BlueprintDependencies.derivedNeighbours(bp, c)) {
                    for (Blueprint.Cell n : bp.cells()) {
                        if (Blueprint.cellKey(n.x(), n.y(), n.z()) == nk) {
                            CellObservation no = read(n.x(), n.y(), n.z());
                            if (no.isAir() || BlockStateSpec.need(n.block(), n.properties(), no.block(), no.properties()) == Need.PLACE) {
                                neighboursRight = false;
                            }
                        }
                    }
                }
                Map<String, String> p = new TreeMap<>(now.properties());
                for (Map.Entry<String, String> e : derived.entrySet()) {
                    p.put(e.getKey(), neighboursRight ? e.getValue() : defaultValue(c.block(), e.getKey()));
                }
                world.put(Blueprint.cellKey(c.x(), c.y(), c.z()), CellObservation.of(c.block(), p));
            }
        }

        /** A running circuit: every runtime property flips every few ticks. */
        void redstoneNoise() {
            if (!noise || ++tick % 3 != 0) {
                return;
            }
            for (Map.Entry<Long, CellObservation> e : new ArrayList<>(world.entrySet())) {
                CellObservation o = e.getValue();
                if (o.isAir()) {
                    continue;
                }
                Map<String, String> p = new TreeMap<>(o.properties());
                boolean changed = false;
                for (String name : new ArrayList<>(p.keySet())) {
                    if (BlockStateSpec.kindOf(o.block(), name) == PropKind.DYNAMIC) {
                        p.put(name, "true".equals(p.get(name)) ? "false" : "true");
                        changed = true;
                    }
                }
                if (changed) {
                    e.setValue(CellObservation.of(o.block(), p));
                }
            }
        }
    }

    /** What happened when a session ran against the simulator. */
    record Run(int ticks) {}

    private static Run drive(BlueprintRepairSession s, Sim sim, int maxTicks, BiConsumer<Integer, Action> onAction) {
        boolean builderActive = false, adjusterActive = false;
        int builderLeft = 0, adjustLeft = 0, t = 0;
        for (; t < maxTicks && s.isActive(); t++) {
            sim.redstoneNoise();
            sim.settle();
            Action a = s.tick(sim::read, builderActive, false, adjusterActive);
            if (onAction != null) {
                onAction.accept(t, a);
            }
            switch (a.kind()) {
                case START_BUILDER -> {
                    sim.build(a.targetCells(), a.replaceCells());
                    builderActive = true;
                    builderLeft = 2;
                    adjusterActive = false;
                }
                case ADJUST -> {
                    sim.adjust(a.targetCells());
                    adjusterActive = true;
                    adjustLeft = 2;
                }
                case STOP_BUILDER -> builderActive = false;
                case NONE -> { }
            }
            if (builderActive && --builderLeft <= 0) {
                builderActive = false;
            }
            if (adjusterActive && --adjustLeft <= 0) {
                adjusterActive = false;
            }
        }
        return new Run(t);
    }

    private static Blueprint roomBlueprint() {
        return SchemImport.toBlueprint("room", OstSchematic.of(contraptionRoom()), new int[]{OX, OY, OZ});
    }

    private static Sim preplacedWrong(Blueprint bp) {
        Sim w = new Sim(bp);
        w.fillExact(WRONG);
        w.put(OX + 1, OY + 1, OZ, "oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]");
        w.put(OX + 1, OY + 2, OZ, "oak_door[facing=north,half=upper,hinge=left,open=false,powered=false]");
        w.put(OX + 3, OY + 1, OZ, "spruce_door[facing=south,half=lower,hinge=left,open=true,powered=false]");
        w.put(OX + 3, OY + 2, OZ, "spruce_door[facing=south,half=upper,hinge=left,open=true,powered=false]");
        w.put(OX + 5, OY + 2, OZ, "oak_trapdoor[facing=north,half=top,open=false,powered=false,waterlogged=false]");
        w.put(OX + 1, OY + 1, OZ + 3, "chest[facing=east,type=left,waterlogged=false]");
        w.put(OX + 2, OY + 1, OZ + 3, "chest[facing=east,type=right,waterlogged=false]");
        w.put(OX + 4, OY + 1, OZ + 3, "oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]");
        w.put(OX + 1, OY + 1, OZ + 5, "piston[extended=false,facing=down]");
        w.put(OX + 3, OY + 1, OZ + 5, "observer[facing=south,powered=false]");
        w.put(OX + 5, OY + 1, OZ + 3, "repeater[delay=1,facing=east,locked=false,powered=false]");
        w.put(OX + 5, OY + 1, OZ + 5, "repeater[delay=2,facing=east,locked=false,powered=false]");
        w.put(OX + 6, OY + 1, OZ + 4, "comparator[facing=north,mode=compare,powered=false]");
        w.put(OX + 6, OY + 1, OZ + 2, "lever[face=floor,facing=west,powered=false]");
        w.put(OX + 6, OY + 1, OZ + 6, "furnace[facing=north,lit=false]");
        return w;
    }

    private static Set<Long> keys(List<Blueprint.Discrepancy> ds) {
        Set<Long> out = new LinkedHashSet<>();
        for (Blueprint.Discrepancy d : ds) {
            out.add(Blueprint.cellKey(d.x(), d.y(), d.z()));
        }
        return out;
    }

    // ---- pass case -----------------------------------------------------------------------------------------------------

    @Test
    public void passCaseContraptionRoomImportSaveReloadVerifyHighlightRepairAndReverify() throws Exception {
        Path dir = Files.createTempDirectory("room-pass");
        List<OstSchematic.Cell> fixture = contraptionRoom();
        Path schemPath = dir.resolve("room.schem");
        Files.write(schemPath, SchemImport.writeSchem(8, 3, 7, fixture));

        // 1. Import -> Save -> Reload through the normal EditorView entry point
        UiHarness ui = UiHarness.threeBots();
        ui.shell.setPrefsDir(dir);
        ui.shell.show(CenterLayout.EDITOR);
        ui.refresh();
        EditorView ed = ui.shell.editor();
        ui.type("ed:name", "room");
        ui.type("ed:origin", OX + "," + OY + "," + OZ);
        ui.type("ed:path", schemPath.toString());
        ui.click("ed:import");
        assertEquals(fixture.size(), ed.blueprint().size());
        assertTrue("every family is supported: " + ed.unsupportedDiscrepancies(), ed.unsupportedDiscrepancies().isEmpty());

        ui.click("ed:save");
        assertTrue(Files.isRegularFile(dir.resolve("blueprints").resolve("room.ost")));
        ui.click("ed:clear");
        assertEquals(0, ed.blueprint().size());
        ui.type("ed:path", "");
        ui.click("ed:load");
        Blueprint reloaded = ed.blueprint();
        assertEquals(fixture.size(), reloaded.size());
        assertEquals("oak_door[facing=south,half=lower,hinge=left,open=false,powered=false]", reloaded.at(OX + 1, OY + 1, OZ).spec());
        assertEquals("repeater[delay=3,facing=east,locked=false,powered=false]", reloaded.at(OX + 5, OY + 1, OZ + 3).spec());
        assertEquals("chest[facing=north,type=left,waterlogged=false]", reloaded.at(OX + 1, OY + 1, OZ + 3).spec());
        assertEquals("oak_stairs[facing=north,half=bottom,shape=inner_right,waterlogged=false]", reloaded.at(OX + 4, OY + 1, OZ + 3).spec());
        assertEquals("furnace[facing=south,lit=true]", reloaded.at(OX + 6, OY + 1, OZ + 6).spec());
        // the saved file is the same canonical text a second save produces
        assertEquals(reloaded.write(), Blueprint.read("room", reloaded.write()).write());

        // 2. Live verify against a world with wrong cells
        Sim world = preplacedWrong(reloaded);
        ui.click("ed:verify");
        assertTrue(lines(ui).stream().anyMatch(l -> l.contains("blueprint verify room")));
        BlueprintRepairSession.Comparison before = BlueprintRepairSession.compare(reloaded, world::read);
        assertTrue("at least 8 wrong cells, got " + before.discrepancies().size(), before.wrongState().size() >= 8);
        assertEquals(WRONG.length, before.discrepancies().size());
        assertEquals(WRONG.length, before.wrongState().size());
        assertFalse(before.allMatched());
        assertTrue(before.transientIgnored() > 0);
        // a door whose halves face the wrong way is reported with the property, not the runtime state
        Blueprint.Discrepancy doorDiff = before.wrongState().stream()
                .filter(d -> d.x() == OX + 1 && d.y() == OY + 1 && d.z() == OZ).findFirst().orElseThrow();
        assertTrue(doorDiff.reason(), doorDiff.reason().contains("facing=north (want south)"));
        assertFalse(doorDiff.reason().contains("powered"));
        Blueprint.Discrepancy repDiff = before.wrongState().stream()
                .filter(d -> d.x() == OX + 5 && d.y() == OY + 1 && d.z() == OZ + 3).findFirst().orElseThrow();
        assertTrue(repDiff.reason(), repDiff.reason().contains("delay=1 (want 3)"));

        Path statusFile = dir.resolve("blueprints").resolve("room.status");
        Files.writeString(statusFile, Blueprint.writeStatus(reloaded.version(), before.matched(), reloaded.size(),
                BlueprintRepairSession.summaryNote(before, false, null), before.discrepancies()));
        ed.readStatus();
        assertEquals(WRONG.length, ed.wrongStateDiscrepancies().size());
        assertEquals(WRONG.length, ed.canvas().discrepancies().size());
        assertTrue(ui.text("ed:diff:summary").contains(WRONG.length + " wrong-state"));
        assertFalse(ui.text("ed:status").contains("done"));

        // 3. Repair from the editor: the scoped command names exactly the highlighted cells
        ui.click("ed:repair");
        String repairCmd = lines(ui).get(lines(ui).size() - 1);
        assertTrue(repairCmd, repairCmd.contains("blueprint repair room cells="));
        assertEquals(WRONG.length, repairCmd.substring(repairCmd.indexOf("cells=") + 6).trim().split(";").length);

        // 4. The repair session: sequenced, bounded, settle-verified
        BlueprintRepairSession session = new BlueprintRepairSession(reloaded, keys(before.wrongState()), false, world::read);
        List<Action> starts = new ArrayList<>();
        Run run = drive(session, world, 400, (t, a) -> {
            if (a.kind() == ActionKind.START_BUILDER || a.kind() == ActionKind.ADJUST) {
                starts.add(a);
            }
        });
        assertEquals("session ended: " + session.statusNote(), BlueprintRepairSession.SessionState.SUCCEEDED, session.state());
        assertTrue("finished well inside the budget, took " + run.ticks(), run.ticks() < 200);
        assertEquals(session.statusNote(), 0, session.failedKeys().size());
        // the upper door halves are repaired through the lower halves: 13 anchors for the 15 wrong cells
        assertEquals(13, session.confirmedKeys().size());
        // bounded: a handful of builder starts and one adjust pass, never a loop on the toggling redstone states
        assertTrue("builder starts " + world.builderStarts, world.builderStarts <= 8);
        assertTrue("adjust runs " + world.adjustRuns, world.adjustRuns >= 1 && world.adjustRuns <= 3);
        // repeater 1 -> 3 (2 clicks), comparator (1), trapdoor (1), and the two blocks that were placed again and
        // came back with vanilla defaults: door B opens (1) and the turned repeater goes 1 -> 2 (1). No wasted click.
        assertEquals(6, world.adjustClicks);

        // 5. Independent verification: every static property matches, with the circuit still toggling
        for (int i = 0; i < 40; i++) {
            world.redstoneNoise();
            world.settle();
            BlueprintRepairSession.Comparison after = BlueprintRepairSession.compare(reloaded, world::read);
            assertTrue("tick " + i + ": " + after.discrepancies(), after.allMatched());
        }
        CellObservation rep = world.read(OX + 5, OY + 1, OZ + 3);
        assertEquals("3", rep.properties().get("delay"));
        CellObservation rep2 = world.read(OX + 5, OY + 1, OZ + 5);
        assertEquals("west", rep2.properties().get("facing"));
        assertEquals("2", rep2.properties().get("delay"));
        assertEquals("north", world.read(OX + 1, OY + 1, OZ + 3).properties().get("facing"));
        assertEquals("left", world.read(OX + 1, OY + 1, OZ + 3).properties().get("type"));
        assertEquals("right", world.read(OX + 2, OY + 1, OZ + 3).properties().get("type"));
        assertEquals("south", world.read(OX + 1, OY + 1, OZ).properties().get("facing"));
        assertEquals("right", world.read(OX + 3, OY + 1, OZ).properties().get("hinge"));
        assertEquals("inner_right", world.read(OX + 4, OY + 1, OZ + 3).properties().get("shape"));

        Files.writeString(statusFile, Blueprint.writeStatus(reloaded.version(), BlueprintRepairSession.compare(reloaded, world::read).matched(),
                reloaded.size(), "done", List.of()));
        ed.readStatus();
        assertEquals(fixture.size(), ed.placed().size());
        assertTrue(ed.discrepancies().isEmpty());
    }

    @Test
    public void repairedCircuitDoesNotStartARepairLoopWhileRedstoneKeepsToggling() {
        Blueprint bp = roomBlueprint();
        Sim world = new Sim(bp);
        world.fillExact(null);
        // an exact room whose circuit is running: no discrepancy, and a repair has nothing to do
        for (int i = 0; i < 100; i++) {
            world.redstoneNoise();
            BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp, world::read);
            assertTrue("tick " + i + ": " + cmp.discrepancies(), cmp.allMatched());
        }
        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, world::read);
        assertEquals(BlueprintRepairSession.SessionState.SUCCEEDED, s.state());
        assertEquals(Action.NONE.kind(), s.tick(world::read, false, false).kind());
        assertEquals(0, world.builderStarts);
    }

    // ---- sequencing ------------------------------------------------------------------------------------------------------

    @Test
    public void supportBlocksAreBuiltBeforeTheComponentsAttachedToThem() {
        Blueprint bp = roomBlueprint();
        Sim world = new Sim(bp);
        world.fillExact(null);
        // the lever, the block it hangs on and the button's floor tile are all missing
        world.remove(OX + 6, OY + 1, OZ + 2);
        world.remove(OX + 7, OY + 1, OZ + 2);
        world.remove(OX + 7, OY, OZ + 5);
        world.remove(OX + 7, OY + 1, OZ + 5);
        long lever = Blueprint.cellKey(OX + 6, OY + 1, OZ + 2), hang = Blueprint.cellKey(OX + 7, OY + 1, OZ + 2);
        long floor = Blueprint.cellKey(OX + 7, OY, OZ + 5), button = Blueprint.cellKey(OX + 7, OY + 1, OZ + 5);

        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, world::read);
        Action first = s.tick(world::read, false, false);
        assertEquals(ActionKind.START_BUILDER, first.kind());
        assertTrue(first.targetCells().contains(hang));
        assertTrue(first.targetCells().contains(floor));
        assertFalse("lever must wait for the block it hangs on", first.targetCells().contains(lever));
        assertFalse("button must wait for its floor", first.targetCells().contains(button));

        List<Action> all = new ArrayList<>();
        drive(s, world, 200, (t, a) -> all.add(a));
        assertEquals(BlueprintRepairSession.SessionState.SUCCEEDED, s.state());
        assertTrue(BlueprintRepairSession.compare(bp, world::read).allMatched());
        // the lever's start came after the hanging block was confirmed
        int leverStart = -1, hangStart = -1;
        List<Action> starts = all.stream().filter(a -> a.kind() == ActionKind.START_BUILDER).toList();
        for (int i = 0; i < starts.size(); i++) {
            if (starts.get(i).targetCells().contains(hang) && hangStart < 0) hangStart = i;
            if (starts.get(i).targetCells().contains(lever) && leverStart < 0) leverStart = i;
        }
        assertTrue("hang " + hangStart + " lever " + leverStart, hangStart >= 0 && leverStart > hangStart);
    }

    @Test
    public void unmergedDoubleChestIsReplacedOnceAndThenMerges() {
        Blueprint bp = roomBlueprint();
        Sim world = new Sim(bp);
        world.fillExact(null);
        // two single chests side by side where the blueprint has a double chest
        world.put(OX + 1, OY + 1, OZ + 3, "chest[facing=north,type=single,waterlogged=false]");
        world.put(OX + 2, OY + 1, OZ + 3, "chest[facing=north,type=single,waterlogged=false]");
        BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp, world::read);
        assertEquals(2, cmp.wrongState().size());
        BlueprintRepairSession s = new BlueprintRepairSession(bp, keys(cmp.wrongState()), false, world::read);
        Set<Long> replaced = new LinkedHashSet<>();
        drive(s, world, 200, (t, a) -> replaced.addAll(a.replaceCells()));
        assertEquals(BlueprintRepairSession.SessionState.SUCCEEDED, s.state());
        assertEquals("both halves are broken and placed again", 2, replaced.size());
        assertTrue(BlueprintRepairSession.compare(bp, world::read).allMatched());
        assertEquals("left", world.read(OX + 1, OY + 1, OZ + 3).properties().get("type"));
    }

    @Test
    public void derivedPropertyThatNeverSettlesFailsVisiblyAndBounded() {
        Blueprint bp = roomBlueprint();
        Sim world = new Sim(bp);
        world.fillExact(null);
        long stair = Blueprint.cellKey(OX + 4, OY + 1, OZ + 3);
        world.stuckDerived.add(stair);
        world.put(OX + 4, OY + 1, OZ + 3, "oak_stairs[facing=north,half=bottom,shape=straight,waterlogged=false]");
        BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp, world::read);
        assertEquals(1, cmp.wrongState().size());
        assertTrue(cmp.wrongState().get(0).reason(), cmp.wrongState().get(0).reason().contains("[from neighbours]"));
        BlueprintRepairSession s = new BlueprintRepairSession(bp, Set.of(stair), false, world::read);
        Run run = drive(s, world, 300, null);
        assertFalse(s.isActive());
        assertTrue("bounded, took " + run.ticks(), run.ticks() < 60);
        assertEquals(BlueprintRepairSession.SessionState.FAILED, s.state());
        assertEquals(0, world.builderStarts);   // nothing was placed over a property the game derives
        assertEquals(Blueprint.DiscrepancyKind.REPAIR_FAILED, s.failedDiscrepancies().get(0).kind());
        assertTrue(s.failedDiscrepancies().get(0).reason(), s.failedDiscrepancies().get(0).reason().contains("did not settle"));
    }

    @Test
    public void adjustWorkNeverStartsWhileCellsStillNeedPlacing() {
        Blueprint bp = roomBlueprint();
        Sim world = preplacedWrong(bp);
        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, world::read);
        // tick 1 must hand the placement work to the builder, not the adjuster
        Action first = s.tick(world::read, false, false);
        assertEquals(ActionKind.START_BUILDER, first.kind());
        // trapdoor, repeater delay and comparator mode are adjust-only: not part of the builder's cells
        assertFalse(first.targetCells().contains(Blueprint.cellKey(OX + 5, OY + 2, OZ)));
        assertFalse(first.targetCells().contains(Blueprint.cellKey(OX + 5, OY + 1, OZ + 3)));
        assertFalse(first.targetCells().contains(Blueprint.cellKey(OX + 6, OY + 1, OZ + 4)));
        // an upper door half is repaired through its lower half
        assertTrue(first.targetCells().contains(Blueprint.cellKey(OX + 1, OY + 1, OZ)));
        assertFalse(first.targetCells().contains(Blueprint.cellKey(OX + 1, OY + 2, OZ)));
    }

    // ---- edge case 1: legacy and Phase 2.1 files -----------------------------------------------------------------------------

    @Test
    public void legacyAndPhase21FilesStillLoadAndVerifyCleanly() {
        String legacy = "ost1\n4 1 1\n# blueprint legacy origin 10 -60 20 version 4\n"
                + "0 0 0 oak_log\n1 0 0 oak_slab\n2 0 0 oak_stairs\n3 0 0 oak_door\n";
        Blueprint bp = Blueprint.read("legacy", legacy);
        assertEquals(4, bp.size());
        assertFalse(bp.write().contains("["));
        Sim world = new Sim(bp);
        world.put(10, -60, 20, "oak_log[axis=x]");
        world.put(11, -60, 20, "oak_slab[type=top,waterlogged=false]");
        world.put(12, -60, 20, "oak_stairs[facing=west,half=top,shape=inner_left,waterlogged=false]");
        world.put(13, -60, 20, "oak_door[facing=east,half=lower,hinge=right,open=true,powered=true]");
        BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp, world::read);
        assertTrue(cmp.discrepancies().toString(), cmp.allMatched());

        // a Phase 2.1 file: explicit logs, slabs and straight stairs, complete with the extra properties it wrote
        String phase21 = "ost1\n5 1 1\n# blueprint p21 origin 10 -60 20 version 9\n"
                + "0 0 0 oak_log[axis=y]\n1 0 0 oak_slab[type=bottom,waterlogged=false]\n"
                + "2 0 0 oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]\n"
                + "3 0 0 oak_stairs[facing=north,half=bottom]\n4 0 0 oak_log[axis=z]\n";
        Blueprint p = Blueprint.read("p21", phase21);
        assertEquals(5, p.size());
        // parse + canonical write + parse keeps every explicit property, shape=straight and waterlogged=false included
        assertEquals(p.cells(), Blueprint.read("p21", p.write()).cells());
        assertTrue(p.write().contains("oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]"));
        Sim w2 = new Sim(p);
        w2.put(10, -60, 20, "oak_log[axis=y]");
        w2.put(11, -60, 20, "oak_slab[type=bottom,waterlogged=false]");
        w2.put(12, -60, 20, "oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]");
        w2.put(13, -60, 20, "oak_stairs[facing=north,half=bottom,shape=outer_left,waterlogged=false]");
        w2.put(14, -60, 20, "oak_log[axis=z]");
        assertTrue(BlueprintRepairSession.compare(p, w2::read).allMatched());
        // and one wrong Phase 2.1 cell is still a wrong-state cell the old way
        w2.put(10, -60, 20, "oak_log[axis=x]");
        assertEquals(1, BlueprintRepairSession.compare(p, w2::read).wrongState().size());
    }

    // ---- edge case 2: truly unsupported stays unresolved ---------------------------------------------------------------------------

    @Test
    public void trulyUnsupportedPropertiesAndOrphanHalvesStayVisiblyUnresolved() {
        Blueprint bp = new Blueprint("odd");
        bp.paint(0, -60, 0, "oak_door[facing=north,half=lower,hinge=left,open=false,sparkle=yes]"); // unknown property
        bp.paint(1, -60, 0, "repeater[delay=7,facing=east]");                                       // value out of range
        bp.paint(2, -60, 0, "oak_trapdoor[facing=north,half=top,open=false,waterlogged=true]");     // wet
        bp.paint(3, -60, 0, "oak_door[facing=north,half=upper,hinge=left,open=false]");              // no lower half below
        bp.paint(4, -60, 0, "chest[facing=north,type=left]");                                        // no partner
        bp.paint(5, -60, 0, "oak_sign[rotation=3]");                                                 // no family
        bp.paint(6, -60, 0, "repeater[delay=2,facing=east]");                                        // fine
        Sim world = new Sim(bp);
        for (Blueprint.Cell c : bp.cells()) {
            world.put(c.x(), c.y(), c.z(), c.spec());           // the world holds exactly what the file says
        }
        BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp, world::read);
        assertEquals(6, cmp.unsupported().size());
        assertEquals(1, cmp.matched().size());
        assertFalse(cmp.allMatched());
        assertNotEquals("done", BlueprintRepairSession.summaryNote(cmp, false, null));
        assertTrue(cmp.unsupported().stream().anyMatch(d -> d.reason().contains("no lower half")));
        assertTrue(cmp.unsupported().stream().anyMatch(d -> d.reason().contains("no matching right half")));
        // a repair neither builds them nor reports success for them
        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, world::read);
        assertEquals(BlueprintRepairSession.SessionState.PARTIAL, s.state());
        assertTrue(s.pendingKeys().isEmpty());
        assertEquals(6, BlueprintRepairSession.unsupportedCells(bp).size());
    }

    // ---- edge case 3: a live edit in the middle of a repair -----------------------------------------------------------------------

    @Test
    public void liveEditMidRepairInvalidatesStaleTargetsImmediately() {
        Blueprint bp = roomBlueprint();
        Sim world = preplacedWrong(bp);
        BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp, world::read);
        BlueprintRepairSession s = new BlueprintRepairSession(bp, keys(cmp.wrongState()), false, world::read, null, 3, 3);
        Action first = s.tick(world::read, false, false);
        assertEquals(ActionKind.START_BUILDER, first.kind());

        // the owner erases an active-batch cell (piston) and a queued batch-2 cell (observer),
        // and turns door A around while the bot is working
        long piston = Blueprint.cellKey(OX + 1, OY + 1, OZ + 5);
        long observer = Blueprint.cellKey(OX + 3, OY + 1, OZ + 5);
        long doorA = Blueprint.cellKey(OX + 1, OY + 1, OZ);
        assertTrue(first.targetCells().contains(piston));
        assertTrue(s.pendingKeys().contains(observer));
        assertTrue(bp.erase(OX + 1, OY + 1, OZ + 5));
        assertTrue(bp.erase(OX + 3, OY + 1, OZ + 5));
        assertTrue(bp.paint(OX + 1, OY + 1, OZ, "oak_door[facing=east,half=lower,hinge=left,open=false,powered=false]"));
        assertTrue(bp.paint(OX + 1, OY + 2, OZ, "oak_door[facing=east,half=upper,hinge=left,open=false,powered=false]"));
        assertTrue(s.reconcile(bp));
        assertFalse("erased active-batch cell is dropped at once", s.pendingKeys().contains(piston));
        assertFalse("erased queued-batch cell is dropped at once", s.pendingKeys().contains(observer));
        assertTrue("changed cell is queued again with its new state", s.pendingKeys().contains(doorA));

        // the next tick narrows the builder to the surviving targets; erased cells are never restored
        Action narrowed = s.tick(world::read, true, false);
        assertEquals(ActionKind.START_BUILDER, narrowed.kind());
        assertFalse(narrowed.targetCells().contains(piston));
        assertFalse(narrowed.targetCells().contains(observer));
        assertTrue(narrowed.targetCells().contains(doorA));
        world.build(narrowed.targetCells(), narrowed.replaceCells());
        drive(s, world, 400, null);
        assertEquals(BlueprintRepairSession.SessionState.SUCCEEDED, s.state());
        assertEquals("the erased active-batch cell is left exactly as it was found", "down",
                world.read(OX + 1, OY + 1, OZ + 5).properties().get("facing"));
        assertEquals("the erased queued-batch cell is left exactly as it was found", "south",
                world.read(OX + 3, OY + 1, OZ + 5).properties().get("facing"));
        assertEquals("the new door facing is what was built", "east", world.read(OX + 1, OY + 1, OZ).properties().get("facing"));
        assertTrue(BlueprintRepairSession.compare(bp, world::read).allMatched());
    }

    @Test
    public void liveEditToAnUnsupportedStateDropsTheTargetAndSurfacesIt() {
        Blueprint bp = roomBlueprint();
        Sim world = preplacedWrong(bp);
        BlueprintRepairSession s = new BlueprintRepairSession(bp, Set.of(Blueprint.cellKey(OX + 5, OY + 1, OZ + 5)), false, world::read);
        assertEquals(ActionKind.START_BUILDER, s.tick(world::read, false, false).kind());
        bp.paint(OX + 5, OY + 1, OZ + 5, "repeater[delay=9,facing=west]");
        assertTrue(s.reconcile(bp));
        assertTrue(s.pendingKeys().isEmpty());
        assertFalse(s.isActive());
        assertEquals(BlueprintRepairSession.SessionState.PARTIAL, s.state());
    }

    // ---- bounds -------------------------------------------------------------------------------------------------------------------

    @Test
    public void adjustRetriesAreBoundedWhenAClickNeverTakes() {
        Blueprint bp = new Blueprint("rep");
        bp.paint(0, 64, 0, "stone");
        bp.paint(0, 65, 0, "repeater[delay=4,facing=north]");
        Sim world = new Sim(bp);
        world.put(0, 64, 0, "stone");
        world.put(0, 65, 0, "repeater[delay=1,facing=north]");
        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, world::read, null, 2, 3);
        int adjusts = 0;
        for (int i = 0; i < 100 && s.isActive(); i++) {
            Action a = s.tick(world::read, false, false, false);
            if (a.kind() == ActionKind.ADJUST) {
                adjusts++; // the click never changes the world
            }
        }
        assertFalse(s.isActive());
        assertEquals(BlueprintRepairSession.SessionState.FAILED, s.state());
        assertTrue("adjust passes: " + adjusts, adjusts <= 3);
        assertEquals(Blueprint.DiscrepancyKind.REPAIR_FAILED, s.failedDiscrepancies().get(0).kind());
    }

    @Test
    public void aNeighbourUpdateThatUndoesAConfirmedCellIsCaughtBeforeSuccess() {
        Blueprint bp = new Blueprint("pop");
        bp.paint(0, 64, 0, "stone");
        bp.paint(0, 65, 0, "lever[face=floor,facing=north]");
        bp.paint(5, 64, 0, "stone");
        bp.paint(5, 65, 0, "repeater[delay=3,facing=north]"); // takes longer: it needs two clicks after it is placed
        Sim world = new Sim(bp);
        world.put(0, 64, 0, "stone");
        long lever = Blueprint.cellKey(0, 65, 0);
        BlueprintRepairSession s = new BlueprintRepairSession(bp, null, false, world::read, null, 2, 3);
        boolean[] popped = {false};
        drive(s, world, 200, (t, a) -> {
            if (!popped[0] && s.confirmedKeys().contains(lever) && s.isActive()) {
                // the lever is confirmed, the repair is still busy elsewhere, then the lever pops off its support
                world.remove(0, 65, 0);
                popped[0] = true;
            }
        });
        assertTrue("the lever was confirmed before the repair ended", popped[0]);
        assertEquals(BlueprintRepairSession.SessionState.SUCCEEDED, s.state());
        assertTrue("the lever was placed again: " + BlueprintRepairSession.compare(bp, world::read).discrepancies(),
                BlueprintRepairSession.compare(bp, world::read).allMatched());
    }

    private static List<String> lines(UiHarness ui) {
        List<String> out = new ArrayList<>();
        for (CenterRequest r : ui.sent()) {
            out.add(ui.port.lineFor(r));
        }
        return out;
    }
}

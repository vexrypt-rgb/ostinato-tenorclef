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

import baritone.api.schematic.ISchematic;
import baritone.api.schematic.IStaticSchematic;
import baritone.swarm.center.app.OstSchematic;
import baritone.swarm.center.app.SchemImport;
import baritone.swarm.rts.BlockStateSpec;
import baritone.swarm.rts.BlockStateSpec.Family;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.utils.schematic.format.DefaultSchematicFormats;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.Assert.*;

/**
 * Ostinato: Wave 2 block-state families against the real Minecraft 26.3 registry: the pure model covers every
 * vanilla property of every block it claims, the builder's desired state enforces only placement properties,
 * placement validity, the simulated look order, and Sponge / Litematica state fidelity for the new families.
 */
public class BlueprintFamiliesStateTest {

    @BeforeClass
    public static void bootstrapMinecraftRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static <T extends Comparable<T>> List<String> valueNames(Property<T> p) {
        List<String> out = new ArrayList<>();
        for (T v : p.getPossibleValues()) {
            out.add(p.getName(v));
        }
        return out;
    }

    // ---- the model against vanilla ---------------------------------------------------------------------------------------

    @Test
    public void modelCoversEveryVanillaPropertyAndValueOfEverySupportedFamily() {
        Map<Family, Set<String>> seen = new EnumMap<>(Family.class);
        Map<Family, Set<String>> members = new EnumMap<>(Family.class);
        Map<Family, Set<String>> modelled = new EnumMap<>(Family.class);
        for (Block b : BuiltInRegistries.BLOCK) {
            String id = BlueprintStateHelper.idOf(b);
            Family f = BlockStateSpec.familyOf(id);
            if (f == null) {
                continue;
            }
            if (f == Family.PILLAR && (b.getStateDefinition().getProperty("axis") == null || b.getStateDefinition().getProperties().size() != 1)) {
                continue; // stems (no axis) and creaking_heart (extra properties) share a suffix or name with the log family: Phase 2.1 leaves those unsupported
            }
            members.computeIfAbsent(f, k -> new TreeSet<>()).add(id);
            modelled.computeIfAbsent(f, k -> new TreeSet<>()).addAll(BlockStateSpec.modelledProperties(id));
            for (Property<?> p : b.getStateDefinition().getProperties()) {
                assertNotNull(id + "." + p.getName() + " is a vanilla property the model does not classify",
                        BlockStateSpec.kindOf(id, p.getName()));
                seen.computeIfAbsent(f, k -> new TreeSet<>()).add(p.getName());
                for (String value : valueNames(p)) {
                    boolean allowed = BlockStateSpec.allowedValues(id, p.getName()).contains(value)
                            || ("waterlogged".equals(p.getName()) && "true".equals(value))   // wet: unsupported on purpose
                            || (f == Family.SLAB && "type".equals(p.getName()) && "double".equals(value)); // unsupported on purpose
                    assertTrue(id + "." + p.getName() + "=" + value + " is neither modelled nor deliberately unsupported", allowed);
                    if ("waterlogged".equals(p.getName()) && "true".equals(value)) {
                        assertFalse(BlockStateSpec.isSupported(id, Map.of("waterlogged", "true")));
                    }
                }
            }
        }
        for (Family f : new Family[]{Family.DOOR, Family.TRAPDOOR, Family.FENCE_GATE, Family.CHEST, Family.BARREL,
                Family.FURNACE, Family.HOPPER, Family.DISPENSER, Family.PISTON, Family.OBSERVER, Family.REPEATER,
                Family.COMPARATOR, Family.LEVER, Family.BUTTON, Family.WALL, Family.FENCE, Family.PANE, Family.STAIRS,
                Family.SLAB, Family.PILLAR}) {
            assertNotNull("no vanilla block in family " + f, members.get(f));
            // every modelled property is a real vanilla property of some member (catches a typo such as "hing")
            for (String name : modelled.get(f)) {
                assertTrue(f + " models " + name + " but no vanilla block has it", seen.get(f).contains(name));
            }
        }
        // spot-check what the name rules pull in
        assertTrue(members.get(Family.DOOR).containsAll(Set.of("oak_door", "iron_door")));
        assertTrue(members.get(Family.CHEST).containsAll(Set.of("chest", "trapped_chest", "ender_chest")));
        assertTrue(members.get(Family.PISTON).equals(Set.of("piston", "sticky_piston")));
        assertTrue(members.get(Family.PANE).contains("iron_bars"));
        assertTrue(members.get(Family.BUTTON).containsAll(Set.of("stone_button", "oak_button")));
        assertFalse("piston_head has a different state and is not a placeable family member",
                members.get(Family.PISTON).contains("piston_head"));
        System.out.println("[families] " + members);
    }

    @Test
    public void everyModelledStateOfEveryFamilyBlockPassesRegistryValidationWhenDry() {
        int checked = 0;
        for (Block b : BuiltInRegistries.BLOCK) {
            String id = BlueprintStateHelper.idOf(b);
            Family f = BlockStateSpec.familyOf(id);
            if (f == null || (f == Family.PILLAR && (b.getStateDefinition().getProperty("axis") == null || b.getStateDefinition().getProperties().size() != 1))) {
                continue;
            }
            BlockState any = b.defaultBlockState();
            Map<String, String> props = new TreeMap<>();
            for (Property<?> p : b.getStateDefinition().getProperties()) {
                props.put(p.getName(), BlueprintStateHelper.valueOf(any, p.getName()));
            }
            // the full property set vanilla writes into a schematic palette entry
            assertNull(id + props, BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, id, props)));
            checked++;
        }
        assertTrue("checked " + checked, checked > 150);
        // a property the registry does not have, or a value it does not accept
        assertNotNull(BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, "oak_door", Map.of("delay", "2"))));
        assertNotNull(BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, "repeater", Map.of("delay", "9"))));
        assertNotNull(BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, "oak_trapdoor", Map.of("waterlogged", "true"))));
        assertNotNull(BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, "oak_sign", Map.of("rotation", "3"))));
        assertNotNull(BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, "no_such_block", Map.of())));
        // legacy name-only is always accepted
        assertNull(BlueprintStateHelper.validateAgainstRegistry(new Blueprint.Cell(0, 0, 0, "oak_door")));
    }

    // ---- what the builder is told to build ------------------------------------------------------------------------------------

    private static Blueprint doorBlueprint() {
        Blueprint bp = new Blueprint("doors");
        bp.paint(0, 64, 0, "oak_door[facing=north,half=lower,hinge=left,open=true,powered=false]");
        bp.paint(0, 65, 0, "oak_door[facing=north,half=upper,hinge=left,open=true,powered=false]");
        return bp;
    }

    @Test
    public void desiredStateEnforcesOnlyPlacementPropertiesAndTakesTheRestAsFound() {
        ISchematic schem = BlueprintStateHelper.toSchematic(doorBlueprint(), null);
        BlockState air = Blocks.AIR.defaultBlockState();

        BlockState fresh = schem.desiredState(0, 0, 0, air, List.of());
        assertEquals(Blocks.OAK_DOOR, fresh.getBlock());
        assertEquals("north", BlueprintStateHelper.valueOf(fresh, "facing"));
        assertEquals("left", BlueprintStateHelper.valueOf(fresh, "hinge"));
        assertEquals("lower", BlueprintStateHelper.valueOf(fresh, "half"));
        assertEquals("open is clicked afterwards, not part of placement", "false", BlueprintStateHelper.valueOf(fresh, "open"));

        // an existing right door, open and powered by a circuit: nothing for the builder to break
        BlockState openPowered = Blocks.OAK_DOOR.defaultBlockState();
        openPowered = with(openPowered, "facing", "north", "hinge", "left", "half", "lower", "open", "true", "powered", "true");
        assertEquals(openPowered, schem.desiredState(0, 0, 0, openPowered, List.of()));
        // a door facing the wrong way is a different desired state, so the builder breaks it
        BlockState wrong = with(openPowered, "facing", "east");
        BlockState want = schem.desiredState(0, 0, 0, wrong, List.of());
        assertNotEquals(wrong, want);
        assertEquals("north", BlueprintStateHelper.valueOf(want, "facing"));

        // the upper half comes with the lower half
        assertEquals(air, schem.desiredState(0, 1, 0, air, List.of()));
        BlockState upper = with(Blocks.OAK_DOOR.defaultBlockState(), "half", "upper");
        assertEquals(upper, schem.desiredState(0, 1, 0, upper, List.of()));
        assertTrue("anything else standing there is cleared", schem.desiredState(0, 1, 0, Blocks.STONE.defaultBlockState(), List.of()).isAir());
    }

    @Test
    public void desiredStateForRepeatersLeavesDelayToTheRightClick() {
        Blueprint bp = new Blueprint("rep");
        bp.paint(0, 64, 0, "repeater[delay=4,facing=east,locked=false,powered=false]");
        ISchematic schem = BlueprintStateHelper.toSchematic(bp, null);
        BlockState delay2 = with(Blocks.REPEATER.defaultBlockState(), "facing", "east", "delay", "2", "powered", "true", "locked", "true");
        assertEquals("a right-facing repeater with another delay is not broken", delay2, schem.desiredState(0, 0, 0, delay2, List.of()));
        BlockState turned = with(delay2, "facing", "west");
        assertNotEquals(turned, schem.desiredState(0, 0, 0, turned, List.of()));
        assertEquals("east", BlueprintStateHelper.valueOf(schem.desiredState(0, 0, 0, Blocks.AIR.defaultBlockState(), List.of()), "facing"));
    }

    @Test
    public void doubleChestHalvesAreBrokenOnlyWhenAskedTo() {
        Blueprint bp = new Blueprint("chests");
        bp.paint(0, 64, 0, "chest[facing=north,type=left]");
        bp.paint(1, 64, 0, "chest[facing=north,type=right]");
        long left = Blueprint.cellKey(0, 64, 0);
        BlockState single = with(Blocks.CHEST.defaultBlockState(), "facing", "north", "type", "single");
        ISchematic plain = BlueprintStateHelper.toSchematic(bp, null, Set.of());
        assertEquals("type is merged by the second half, not enforced on the first", single, plain.desiredState(0, 0, 0, single, List.of()));
        ISchematic forced = BlueprintStateHelper.toSchematic(bp, null, Set.of(left));
        assertNotEquals("a replace request makes the builder break the unmerged half", single, forced.desiredState(0, 0, 0, single, List.of()));
        assertEquals("north", BlueprintStateHelper.valueOf(forced.desiredState(0, 0, 0, single, List.of()), "facing"));
        assertEquals(single, forced.desiredState(1, 0, 0, single, List.of()));
    }

    @Test
    public void unsupportedCellsAndOrphanHalvesAreNeverBuilt() {
        Blueprint bp = new Blueprint("odd");
        bp.paint(0, 64, 0, "oak_door[facing=north,half=lower,hinge=left,sparkle=yes]");
        bp.paint(1, 65, 0, "oak_door[facing=north,half=upper,hinge=left]");          // nothing below it
        bp.paint(2, 64, 0, "chest[facing=north,type=left]");                          // no partner
        bp.paint(3, 64, 0, "oak_trapdoor[facing=north,half=top,waterlogged=true]");   // wet
        bp.paint(4, 64, 0, "repeater[delay=2,facing=east]");                          // fine
        ISchematic schem = BlueprintStateHelper.toSchematic(bp, null);
        BlockState air = Blocks.AIR.defaultBlockState();
        assertFalse(schem.inSchematic(0, 0, 0, air));
        assertFalse(schem.inSchematic(1, 1, 0, air));
        assertFalse(schem.inSchematic(2, 0, 0, air));
        assertFalse(schem.inSchematic(3, 0, 0, air));
        assertTrue(schem.inSchematic(4, 0, 0, air));
    }

    @Test
    public void scopedBuildOfALowerDoorHalfManagesTheUpperHalfToo() {
        ISchematic scoped = BlueprintStateHelper.toSchematic(doorBlueprint(), Set.of(Blueprint.cellKey(0, 64, 0)));
        assertTrue(scoped.inSchematic(0, 0, 0, Blocks.AIR.defaultBlockState()));
        assertTrue("the upper cell is cleared / left alone together with the lower half",
                scoped.inSchematic(0, 1, 0, Blocks.AIR.defaultBlockState()));
    }

    // ---- placement validity ------------------------------------------------------------------------------------------------------

    private static BlueprintStateHelper.BlueprintSchematic live(Blueprint bp) {
        return BlueprintStateHelper.toSchematic(bp, null, Set.of());
    }

    @Test
    public void placementValidComparesOnlyWhatAClickDecides() {
        Blueprint bp = doorBlueprint();
        BlueprintStateHelper.BlueprintSchematic s = live(bp);
        BlockPos pos = new BlockPos(0, 64, 0);
        BlockState desired = s.desiredState(0, 0, 0, Blocks.AIR.defaultBlockState(), List.of());
        BlockState click = with(Blocks.OAK_DOOR.defaultBlockState(), "facing", "north", "hinge", "left", "half", "lower");
        assertTrue("open=true is clicked later, so a closed fresh door is a valid placement", s.placementValid(click, desired, pos, null));
        assertTrue(s.placementValid(with(click, "powered", "true", "open", "true"), desired, pos, null));
        assertFalse(s.placementValid(with(click, "facing", "south"), desired, pos, null));
        assertFalse(s.placementValid(with(click, "hinge", "right"), desired, pos, null));
        assertFalse(s.placementValid(Blocks.SPRUCE_DOOR.defaultBlockState(), desired, pos, null));
        assertFalse(s.placementValid(null, desired, pos, null));

        // legacy name-only: any state of the block is a valid click
        Blueprint legacy = new Blueprint("legacy");
        legacy.paint(0, 64, 0, "oak_door");
        BlueprintStateHelper.BlueprintSchematic ls = live(legacy);
        BlockState ld = ls.desiredState(0, 0, 0, Blocks.AIR.defaultBlockState(), List.of());
        assertTrue(ls.placementValid(with(click, "facing", "west", "hinge", "right"), ld, pos, null));
    }

    @Test
    public void secondChestHalfMustMergeWhenTheFirstOneStands() {
        Blueprint bp = new Blueprint("chests");
        bp.paint(0, 64, 0, "chest[facing=north,type=left]");
        bp.paint(1, 64, 0, "chest[facing=north,type=right]");
        BlueprintStateHelper.BlueprintSchematic s = live(bp);
        BlockState single = with(Blocks.CHEST.defaultBlockState(), "facing", "north", "type", "single");
        BlockState right = with(single, "type", "right");
        BlockState desiredRight = s.desiredState(1, 0, 0, Blocks.AIR.defaultBlockState(), List.of());
        BlockPos second = new BlockPos(1, 64, 0);

        BlockGetter firstAbsent = world(Map.of());
        assertTrue("with no first half yet, a single chest is the right first step", s.placementValid(single, desiredRight, second, firstAbsent));
        BlockGetter firstStands = world(Map.of(new BlockPos(0, 64, 0), single));
        assertFalse("with the first half standing, a click that does not merge is refused", s.placementValid(single, desiredRight, second, firstStands));
        assertTrue(s.placementValid(right, desiredRight, second, firstStands));
        // the wrong facing is refused either way
        assertFalse(s.placementValid(with(right, "facing", "south"), desiredRight, second, firstStands));
    }

    private static BlockGetter world(Map<BlockPos, BlockState> states) {
        return new BlockGetter() {
            @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
            @Override public BlockState getBlockState(BlockPos pos) { return states.getOrDefault(pos, Blocks.AIR.defaultBlockState()); }
            @Override public FluidState getFluidState(BlockPos pos) { return Blocks.AIR.defaultBlockState().getFluidState(); }
            @Override public int getHeight() { return 384; }
            @Override public int getMinY() { return -64; }
        };
    }

    // ---- the look order used to simulate a click ---------------------------------------------------------------------------------

    @Test
    public void lookOrderMatchesVanillaForEveryCompassAndPitch() {
        // canonical cases
        assertEquals(Direction.SOUTH, BlueprintStateHelper.orderedByNearest(0f, 0f)[0]);
        assertEquals(Direction.WEST, BlueprintStateHelper.orderedByNearest(90f, 0f)[0]);
        assertEquals(Direction.NORTH, BlueprintStateHelper.orderedByNearest(180f, 0f)[0]);
        assertEquals(Direction.EAST, BlueprintStateHelper.orderedByNearest(-90f, 0f)[0]);
        assertEquals(Direction.UP, BlueprintStateHelper.orderedByNearest(37f, -80f)[0]);
        assertEquals(Direction.DOWN, BlueprintStateHelper.orderedByNearest(37f, 80f)[0]);
        Direction[] order = BlueprintStateHelper.orderedByNearest(20f, 30f);
        assertEquals(6, new HashSet<>(List.of(order)).size());
        assertEquals(order[0], order[5].getOpposite());
        assertEquals(order[1], order[4].getOpposite());
        assertEquals(order[2], order[3].getOpposite());

        // and against vanilla's own Direction.orderedByNearest(Entity) where an entity can be built without a level
        Marker marker;
        try {
            // an entity needs a level to construct; vanilla's look order only reads its two angles, so skip the constructor
            java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            marker = (Marker) ((sun.misc.Unsafe) f.get(null)).allocateInstance(Marker.class);
            marker.setYRot(10f);
            marker.setXRot(5f);
            assertEquals(10f, marker.getYRot(), 0f);
        } catch (Throwable t) {
            Assume.assumeNoException("cannot build a bare entity in this test JVM", t);
            return;
        }
        int compared = 0;
        for (float yaw = -180f; yaw <= 180f; yaw += 7.5f) {
            for (float pitch = -90f; pitch <= 90f; pitch += 7.5f) {
                marker.setYRot(yaw);
                marker.setXRot(pitch);
                Direction[] vanilla = Direction.orderedByNearest(marker);
                Direction[] ours = BlueprintStateHelper.orderedByNearest(yaw, pitch);
                assertArrayEquals("yaw " + yaw + " pitch " + pitch, vanilla, ours);
                assertEquals(Direction.fromYRot(yaw), Direction.fromYRot(yaw));
                compared++;
            }
        }
        assertTrue(compared > 1000);
    }

    // ---- Sponge / Litematica fidelity for the new families ---------------------------------------------------------------------------

    @Test
    public void directSpongeAndLitematicaReadersPreserveWave2States() throws Exception {
        List<OstSchematic.Cell> cells = List.of(
                new OstSchematic.Cell(0, 0, 0, "oak_door[facing=south,half=lower,hinge=right,open=true,powered=false]"),
                new OstSchematic.Cell(1, 0, 0, "repeater[delay=3,facing=west,locked=false,powered=false]"),
                new OstSchematic.Cell(2, 0, 0, "comparator[facing=north,mode=subtract,powered=false]"),
                new OstSchematic.Cell(3, 0, 0, "chest[facing=east,type=single,waterlogged=false]"),
                new OstSchematic.Cell(4, 0, 0, "sticky_piston[extended=false,facing=down]"),
                new OstSchematic.Cell(5, 0, 0, "observer[facing=up,powered=false]"),
                new OstSchematic.Cell(6, 0, 0, "oak_trapdoor[facing=north,half=top,open=true,powered=false,waterlogged=false]"),
                new OstSchematic.Cell(7, 0, 0, "oak_stairs[facing=east,half=bottom,shape=inner_left,waterlogged=false]"),
                new OstSchematic.Cell(8, 0, 0, "lever[face=wall,facing=east,powered=false]"),
                new OstSchematic.Cell(9, 0, 0, "furnace[facing=west,lit=true]"),
                new OstSchematic.Cell(10, 0, 0, "cobblestone_wall[east=low,north=none,south=tall,up=true,waterlogged=false,west=none]"),
                new OstSchematic.Cell(11, 0, 0, "oak_fence[east=true,north=false,south=false,waterlogged=false,west=true]"),
                new OstSchematic.Cell(12, 0, 0, "glass_pane[east=false,north=true,south=true,waterlogged=false,west=false]"));
        Blueprint bp = SchemImport.toBlueprint("w2", OstSchematic.of(cells), new int[]{0, 64, 0});

        for (IStaticSchematic parsed : List.of(
                DefaultSchematicFormats.SPONGE.parse(new ByteArrayInputStream(SchemImport.writeSchem(13, 1, 1, cells))),
                DefaultSchematicFormats.LITEMATICA.parse(new ByteArrayInputStream(SchemImport.writeLitematic(13, 1, 1, cells))))) {
            assertEquals("3", BlueprintStateHelper.valueOf(parsed.getDirect(1, 0, 0), "delay"));
            assertEquals("west", BlueprintStateHelper.valueOf(parsed.getDirect(1, 0, 0), "facing"));
            assertEquals("subtract", BlueprintStateHelper.valueOf(parsed.getDirect(2, 0, 0), "mode"));
            assertEquals("single", BlueprintStateHelper.valueOf(parsed.getDirect(3, 0, 0), "type"));
            assertEquals("east", BlueprintStateHelper.valueOf(parsed.getDirect(3, 0, 0), "facing"));
            assertEquals("right", BlueprintStateHelper.valueOf(parsed.getDirect(0, 0, 0), "hinge"));
            assertEquals("inner_left", BlueprintStateHelper.valueOf(parsed.getDirect(7, 0, 0), "shape"));
            // observing the parsed vanilla states feeds straight back into the comparison
            BlueprintRepairSession.Comparison cmp = BlueprintRepairSession.compare(bp,
                    (x, y, z) -> BlueprintStateHelper.observeState(parsed.getDirect(x, y - 64, z)),
                    BlueprintStateHelper::validateAgainstRegistry);
            assertTrue(cmp.discrepancies().toString(), cmp.allMatched());
            assertEquals(13, cmp.matched().size());
        }
    }

    @Test
    public void canPlaceBlockItemAsCoversTheNewFamiliesAndRefusesWetStates() {
        assertTrue(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.OAK_DOOR,
                with(Blocks.OAK_DOOR.defaultBlockState(), "facing", "east", "hinge", "right")));
        assertTrue(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.REPEATER,
                with(Blocks.REPEATER.defaultBlockState(), "delay", "4", "facing", "south")));
        assertTrue(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.CHEST,
                with(Blocks.CHEST.defaultBlockState(), "facing", "west", "type", "right")));
        assertTrue(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.COBBLESTONE_WALL, Blocks.COBBLESTONE_WALL.defaultBlockState()));
        assertFalse(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.OAK_TRAPDOOR,
                with(Blocks.OAK_TRAPDOOR.defaultBlockState(), "waterlogged", "true")));
        assertFalse(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.OAK_DOOR, Blocks.SPRUCE_DOOR.defaultBlockState()));
        assertFalse(BlueprintStateHelper.canPlaceBlockItemAs(Blocks.STONE, Blocks.STONE.defaultBlockState()));
        assertTrue(BlueprintStateHelper.isSimulatedFamily(Blocks.PISTON));
        assertTrue(BlueprintStateHelper.isSimulatedFamily(Blocks.STONE_BUTTON));
        assertFalse(BlueprintStateHelper.isSimulatedFamily(Blocks.OAK_STAIRS));
        assertFalse(BlueprintStateHelper.isSimulatedFamily(Blocks.OAK_FENCE));
        assertFalse(BlueprintStateHelper.isSimulatedFamily(Blocks.STONE));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------------------------------

    /** {@code state} with property/value pairs applied by name. */
    private static BlockState with(BlockState state, String... pairs) {
        BlockState out = state;
        for (int i = 0; i < pairs.length; i += 2) {
            out = BlueprintStateHelper.applyProperties(out, Map.of(pairs[i], pairs[i + 1]));
        }
        return out;
    }
}

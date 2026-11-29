package baritone.swarm.rts;

import baritone.swarm.rts.BlockStateSpec.Family;
import baritone.swarm.rts.BlockStateSpec.Need;
import baritone.swarm.rts.BlockStateSpec.PropKind;
import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.*;

/**
 * Ostinato: the Wave 2 block-state model. Every supported family classifies each of its properties as placement,
 * adjust, derived or dynamic; comparison ignores dynamic state and says what an observed block still needs.
 */
public class BlockStateSpecFamiliesTest {

    private static Map<String, String> props(String spec) {
        return BlockStateSpec.parse(spec).properties();
    }

    private static Need need(String expected, String actual) {
        BlockStateSpec.Parsed e = BlockStateSpec.parse(expected), a = BlockStateSpec.parse(actual);
        return BlockStateSpec.need(e.block(), e.properties(), a.block(), a.properties());
    }

    @Test
    public void familiesAreRecognisedByBlockName() {
        assertEquals(Family.DOOR, BlockStateSpec.familyOf("oak_door"));
        assertEquals(Family.DOOR, BlockStateSpec.familyOf("minecraft:iron_door"));
        assertEquals(Family.TRAPDOOR, BlockStateSpec.familyOf("spruce_trapdoor"));
        assertEquals(Family.FENCE_GATE, BlockStateSpec.familyOf("oak_fence_gate"));
        assertEquals(Family.FENCE, BlockStateSpec.familyOf("oak_fence"));
        assertEquals(Family.FENCE, BlockStateSpec.familyOf("nether_brick_fence"));
        assertEquals(Family.WALL, BlockStateSpec.familyOf("cobblestone_wall"));
        assertEquals(Family.PANE, BlockStateSpec.familyOf("glass_pane"));
        assertEquals(Family.PANE, BlockStateSpec.familyOf("red_stained_glass_pane"));
        assertEquals(Family.PANE, BlockStateSpec.familyOf("iron_bars"));
        assertEquals(Family.CHEST, BlockStateSpec.familyOf("chest"));
        assertEquals(Family.CHEST, BlockStateSpec.familyOf("trapped_chest"));
        assertEquals(Family.FURNACE, BlockStateSpec.familyOf("smoker"));
        assertEquals(Family.PISTON, BlockStateSpec.familyOf("sticky_piston"));
        assertEquals(Family.OBSERVER, BlockStateSpec.familyOf("observer"));
        assertEquals(Family.REPEATER, BlockStateSpec.familyOf("repeater"));
        assertEquals(Family.COMPARATOR, BlockStateSpec.familyOf("comparator"));
        assertEquals(Family.LEVER, BlockStateSpec.familyOf("lever"));
        assertEquals(Family.BUTTON, BlockStateSpec.familyOf("stone_button"));
        assertEquals(Family.BUTTON, BlockStateSpec.familyOf("oak_button"));
        assertEquals(Family.STAIRS, BlockStateSpec.familyOf("oak_stairs"));
        // look-alikes are not in a family: wall signs, torches, a bare "door" suffix without a wood
        assertNull(BlockStateSpec.familyOf("oak_wall_sign"));
        assertNull(BlockStateSpec.familyOf("redstone_wall_torch"));
        assertNull(BlockStateSpec.familyOf("stone"));
        assertNull(BlockStateSpec.familyOf("oak_sign"));
    }

    @Test
    public void everyPropertyHasAKind() {
        assertEquals(PropKind.PLACEMENT, BlockStateSpec.kindOf("oak_door", "facing"));
        assertEquals(PropKind.PLACEMENT, BlockStateSpec.kindOf("oak_door", "hinge"));
        assertEquals(PropKind.ADJUST, BlockStateSpec.kindOf("oak_door", "open"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("oak_door", "powered"));
        assertEquals(PropKind.ADJUST, BlockStateSpec.kindOf("repeater", "delay"));
        assertEquals(PropKind.PLACEMENT, BlockStateSpec.kindOf("repeater", "facing"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("repeater", "locked"));
        assertEquals(PropKind.ADJUST, BlockStateSpec.kindOf("comparator", "mode"));
        assertEquals(PropKind.DERIVED, BlockStateSpec.kindOf("oak_stairs", "shape"));
        assertEquals(PropKind.PLACEMENT, BlockStateSpec.kindOf("oak_stairs", "half"));
        assertEquals(PropKind.DERIVED, BlockStateSpec.kindOf("chest", "type"));
        assertEquals(PropKind.DERIVED, BlockStateSpec.kindOf("cobblestone_wall", "north"));
        assertEquals(PropKind.DERIVED, BlockStateSpec.kindOf("oak_fence", "east"));
        assertEquals(PropKind.DERIVED, BlockStateSpec.kindOf("glass_pane", "west"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("furnace", "lit"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("piston", "extended"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("observer", "powered"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("hopper", "enabled"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("dropper", "triggered"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("barrel", "open"));
        assertEquals(PropKind.PLACEMENT, BlockStateSpec.kindOf("lever", "face"));
        assertNull(BlockStateSpec.kindOf("oak_door", "sparkle"));
        // iron doors cannot be opened by hand: their open is redstone state
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("iron_door", "open"));
        assertEquals(PropKind.DYNAMIC, BlockStateSpec.kindOf("iron_trapdoor", "open"));
        assertEquals(PropKind.ADJUST, BlockStateSpec.kindOf("oak_trapdoor", "open"));
    }

    @Test
    public void realisticFullStatePalettesAreSupported() {
        // the property sets vanilla writes into a .schem palette
        for (String spec : new String[]{
                "oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]",
                "oak_trapdoor[facing=east,half=top,open=true,powered=false,waterlogged=false]",
                "chest[facing=north,type=left,waterlogged=false]",
                "repeater[delay=3,facing=east,locked=false,powered=false]",
                "comparator[facing=south,mode=subtract,powered=false]",
                "piston[extended=false,facing=up]",
                "sticky_piston[extended=true,facing=down]",
                "observer[facing=west,powered=true]",
                "furnace[facing=south,lit=true]",
                "hopper[enabled=true,facing=down]",
                "dropper[facing=up,triggered=false]",
                "barrel[facing=up,open=false]",
                "lever[face=wall,facing=north,powered=false]",
                "stone_button[face=floor,facing=east,powered=true]",
                "oak_stairs[facing=east,half=bottom,shape=inner_left,waterlogged=false]",
                "cobblestone_wall[east=low,north=none,south=tall,up=true,waterlogged=false,west=none]",
                "oak_fence[east=true,north=false,south=false,waterlogged=false,west=true]",
                "glass_pane[east=false,north=true,south=true,waterlogged=false,west=false]",
                "oak_fence_gate[facing=north,in_wall=false,open=false,powered=false]"}) {
            BlockStateSpec.Parsed p = BlockStateSpec.parse(spec);
            assertTrue(spec + " -> " + BlockStateSpec.unsupportedReasons(p.block(), p.properties()),
                    BlockStateSpec.isSupported(p.block(), p.properties()));
        }
    }

    @Test
    public void trulyUnsupportedStaysUnsupported() {
        for (String spec : new String[]{
                "oak_door[facing=north,half=lower,hinge=left,open=false,sparkle=yes]", // unknown property
                "repeater[delay=5,facing=east]",                                        // value out of range
                "oak_door[half=middle]",
                "oak_stairs[facing=east,half=top,waterlogged=true]",                    // wet blocks are out of reach
                "oak_trapdoor[facing=east,half=top,waterlogged=true]",
                "chest[facing=north,type=left,waterlogged=true]",
                "oak_slab[type=double]",
                "oak_sign[rotation=4]",                                                 // no state model for the family
                "end_rod[facing=up]",
                "piston[facing=up,type=sticky]"}) {
            BlockStateSpec.Parsed p = BlockStateSpec.parse(spec);
            assertFalse(spec, BlockStateSpec.isSupported(p.block(), p.properties()));
            assertFalse(spec, BlockStateSpec.unsupportedReasons(p.block(), p.properties()).isEmpty());
        }
        // legacy name-only is always fine
        assertTrue(BlockStateSpec.isSupported("end_rod", Map.of()));
        assertTrue(BlockStateSpec.isSupported("oak_door", Map.of()));
    }

    @Test
    public void needSaysWhatARepairMustDo() {
        String door = "oak_door[facing=north,half=lower,hinge=left,open=false]";
        assertEquals(Need.NONE, need(door, "oak_door[facing=north,half=lower,hinge=left,open=false,powered=false]"));
        assertEquals(Need.PLACE, need(door, "oak_door[facing=south,half=lower,hinge=left,open=false]"));
        assertEquals(Need.PLACE, need(door, "oak_door[facing=north,half=lower,hinge=right,open=false]"));
        assertEquals(Need.ADJUST, need(door, "oak_door[facing=north,half=lower,hinge=left,open=true]"));
        assertEquals(Need.PLACE, need(door, "spruce_door[facing=north,half=lower,hinge=left,open=false]"));
        BlockStateSpec.Parsed d = BlockStateSpec.parse(door);
        assertEquals(Need.PLACE, BlockStateSpec.need(d.block(), d.properties(), "air", Map.of()));
        // placement beats adjust when both differ
        assertEquals(Need.PLACE, need(door, "oak_door[facing=east,half=lower,hinge=left,open=true]"));

        assertEquals(Need.ADJUST, need("repeater[facing=east,delay=3]", "repeater[facing=east,delay=1,locked=false,powered=false]"));
        assertEquals(Need.PLACE, need("repeater[facing=east,delay=3]", "repeater[facing=west,delay=3]"));
        assertEquals(Need.ADJUST, need("comparator[facing=north,mode=subtract]", "comparator[facing=north,mode=compare]"));

        assertEquals(Need.DERIVED, need("oak_stairs[facing=east,half=bottom,shape=inner_left]",
                "oak_stairs[facing=east,half=bottom,shape=straight]"));
        assertEquals(Need.PLACE, need("oak_stairs[facing=east,half=bottom,shape=inner_left]",
                "oak_stairs[facing=west,half=bottom,shape=inner_left]"));
        assertEquals(Need.DERIVED, need("chest[facing=north,type=left]", "chest[facing=north,type=single]"));
        assertEquals(Need.PLACE, need("chest[facing=north,type=left]", "chest[facing=south,type=left]"));
    }

    @Test
    public void dynamicStateNeverCountsSoALiveCircuitCannotLoopARepair() {
        String piston = "piston[facing=up,extended=false]";
        assertEquals(Need.NONE, need(piston, "piston[facing=up,extended=true]"));
        assertEquals(Need.NONE, need("furnace[facing=south,lit=false]", "furnace[facing=south,lit=true]"));
        assertEquals(Need.NONE, need("observer[facing=north,powered=false]", "observer[facing=north,powered=true]"));
        assertEquals(Need.NONE, need("repeater[facing=east,delay=2,locked=false,powered=false]",
                "repeater[facing=east,delay=2,locked=true,powered=true]"));
        assertEquals(Need.NONE, need("iron_door[facing=north,half=lower,hinge=left,open=false]",
                "iron_door[facing=north,half=lower,hinge=left,open=true,powered=true]"));
        BlockStateSpec.Parsed p = BlockStateSpec.parse("lever[face=wall,facing=north,powered=true]");
        assertTrue(BlockStateSpec.matches(p.block(), p.properties(), "lever", props("lever[face=wall,facing=north,powered=false]")));
        assertTrue(BlockStateSpec.hasDynamicProperties(p.block(), p.properties()));
        assertFalse(BlockStateSpec.hasDynamicProperties("lever", Map.of("face", "wall")));
        // the mismatch text never mentions a dynamic property
        String why = BlockStateSpec.mismatchReason("lever", props("lever[face=wall,facing=north,powered=true]"),
                props("lever[face=floor,facing=north,powered=false]"));
        assertTrue(why, why.contains("face=floor (want wall)"));
        assertFalse(why, why.contains("powered"));
    }

    @Test
    public void legacyAndPhase21BehaviourIsUnchanged() {
        // name-only matches any state
        assertTrue(BlockStateSpec.matches("oak_stairs", Map.of(), "oak_stairs", props("oak_stairs[facing=west,half=top,shape=inner_left]")));
        assertTrue(BlockStateSpec.matches("oak_log", Map.of(), "oak_log", props("oak_log[axis=x]")));
        // Phase 2.1 explicit cells compare as before
        BlockStateSpec.Parsed log = BlockStateSpec.parse("oak_log[axis=y]");
        assertFalse(BlockStateSpec.matches(log.block(), log.properties(), "oak_log", props("oak_log[axis=x]")));
        BlockStateSpec.Parsed slab = BlockStateSpec.parse("oak_slab[type=top,waterlogged=false]");
        assertTrue(BlockStateSpec.matches(slab.block(), slab.properties(), "oak_slab", props("oak_slab[type=top,waterlogged=false]")));
        assertFalse(BlockStateSpec.matches(slab.block(), slab.properties(), "oak_slab", props("oak_slab[type=bottom,waterlogged=false]")));
        BlockStateSpec.Parsed stair = BlockStateSpec.parse("oak_stairs[facing=east,half=top,shape=straight]");
        assertTrue(BlockStateSpec.matches(stair.block(), stair.properties(), "oak_stairs",
                props("oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]")));
        assertFalse(BlockStateSpec.matches(stair.block(), stair.properties(), "oak_stairs",
                props("oak_stairs[facing=east,half=top,shape=outer_left]")));
    }

    @Test
    public void adjustClicksFollowVanillaCycles() {
        assertEquals(0, BlockStateSpec.clicksToAdjust("repeater", Map.of("delay", "3"), Map.of("delay", "3")));
        assertEquals(2, BlockStateSpec.clicksToAdjust("repeater", Map.of("delay", "1"), Map.of("delay", "3")));
        assertEquals(3, BlockStateSpec.clicksToAdjust("repeater", Map.of("delay", "1"), Map.of("delay", "4")));
        assertEquals(1, BlockStateSpec.clicksToAdjust("repeater", Map.of("delay", "4"), Map.of("delay", "1"))); // wraps
        assertEquals(3, BlockStateSpec.clicksToAdjust("repeater", Map.of("delay", "2"), Map.of("delay", "1")));
        assertEquals(1, BlockStateSpec.clicksToAdjust("comparator", Map.of("mode", "compare"), Map.of("mode", "subtract")));
        assertEquals(1, BlockStateSpec.clicksToAdjust("oak_door", Map.of("open", "false"), Map.of("open", "true")));
        assertEquals(0, BlockStateSpec.clicksToAdjust("oak_door", Map.of("open", "true"), Map.of("open", "true")));
        // placement and dynamic properties are never click work
        assertEquals(0, BlockStateSpec.clicksToAdjust("repeater", Map.of("facing", "north"), Map.of("facing", "south", "powered", "true")));
    }

    @Test
    public void supportAndPartnerGeometry() {
        assertArrayEquals(new int[]{0, -1, 0}, BlockStateSpec.supportOffset("repeater", props("repeater[facing=north]")));
        assertArrayEquals(new int[]{0, -1, 0}, BlockStateSpec.supportOffset("oak_door", props("oak_door[half=lower]")));
        assertArrayEquals(new int[]{0, -1, 0}, BlockStateSpec.supportOffset("stone_button", props("stone_button[face=floor,facing=north]")));
        assertArrayEquals(new int[]{0, 1, 0}, BlockStateSpec.supportOffset("lever", props("lever[face=ceiling,facing=north]")));
        // a wall lever facing north hangs on the block to its south
        assertArrayEquals(new int[]{0, 0, 1}, BlockStateSpec.supportOffset("lever", props("lever[face=wall,facing=north]")));
        assertArrayEquals(new int[]{-1, 0, 0}, BlockStateSpec.supportOffset("lever", props("lever[face=wall,facing=east]")));
        assertNull(BlockStateSpec.supportOffset("piston", props("piston[facing=up]")));
        assertNull(BlockStateSpec.supportOffset("oak_trapdoor", props("oak_trapdoor[facing=north]")));

        // 26.3 ChestBlock.getConnectedDirection: LEFT -> clockwise of facing, RIGHT -> counter-clockwise
        assertArrayEquals(new int[]{1, 0, 0}, BlockStateSpec.chestPartnerOffset("chest", props("chest[facing=north,type=left]")));
        assertArrayEquals(new int[]{-1, 0, 0}, BlockStateSpec.chestPartnerOffset("chest", props("chest[facing=north,type=right]")));
        assertArrayEquals(new int[]{0, 0, 1}, BlockStateSpec.chestPartnerOffset("chest", props("chest[facing=east,type=left]")));
        assertArrayEquals(new int[]{0, 0, -1}, BlockStateSpec.chestPartnerOffset("chest", props("chest[facing=east,type=right]")));
        assertNull(BlockStateSpec.chestPartnerOffset("chest", props("chest[facing=east,type=single]")));
        assertEquals("right", BlockStateSpec.chestPartnerType("left"));
        assertEquals("left", BlockStateSpec.chestPartnerType("right"));

        assertTrue(BlockStateSpec.isDoorUpper("oak_door", props("oak_door[half=upper]")));
        assertTrue(BlockStateSpec.isDoorLower("oak_door", props("oak_door[half=lower]")));
        assertFalse(BlockStateSpec.isDoorUpper("oak_trapdoor", props("oak_trapdoor[half=top]")));
    }
}

/*
 * Ostinato: PlayerSim against vanilla 26.3's movement code on the same worlds and keys (see PlayerSimVanillaDiff).
 */
package baritone.headless;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static baritone.headless.PlayerSimVanillaDiff.Keys;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static baritone.headless.PlayerSimVanillaDiff.concat;
import static baritone.headless.PlayerSimVanillaDiff.flat;
import static baritone.headless.PlayerSimVanillaDiff.repeat;

public class PlayerSimVanillaDiffTest {

    private static net.minecraft.core.RegistryAccess.Frozen access;

    static net.minecraft.core.RegistryAccess.Frozen access() {
        return access;
    }

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
        try (VanillaDatapackResourceManager datapack = VanillaDatapackResourceManager.fromClasspath()) {
            var layered = net.minecraft.server.RegistryLayer.createRegistryAccess();
            var loading = layered.getAccessForLoading(net.minecraft.server.RegistryLayer.RELOADABLE);
            var staticTags = net.minecraft.tags.TagLoader.loadTagsForExistingRegistries(datapack, loading);
            var lookups = net.minecraft.tags.TagLoader.buildUpdatedLookups(loading, staticTags);
            var reloadable = net.minecraft.resources.RegistryDataLoader.load(
                    datapack, lookups, net.minecraft.resources.RegistryDataLoader.SYNCHRONIZED_REGISTRIES, Runnable::run).join();
            staticTags.forEach(net.minecraft.core.Registry.PendingTags::apply);
            access = layered.replaceFrom(net.minecraft.server.RegistryLayer.RELOADABLE, reloadable).compositeAccess();
        }
        if (!Items.DIRT.builtInRegistryHolder().areComponentsBound()) {
            HeadlessRegistries.bindDefaultComponents(access);
        }
    }

    static final Vec3 START = new Vec3(0.5, -60.0, 0.5);

    static List<PlayerSimVanillaDiff.Result> all() {
        List<PlayerSimVanillaDiff.Result> out = new ArrayList<>();
        var stone = Blocks.STONE.defaultBlockState();
        out.add(PlayerSimVanillaDiff.run("walk", access, flat(stone), START, repeat(40, new Keys(1, 0, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sprint", access, flat(stone), START, repeat(40, new Keys(1, 0, true, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sprint-jump", access, flat(stone), START, repeat(60, new Keys(1, 0, true, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("jump in place", access, flat(stone), START, repeat(40, new Keys(0, 0, false, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("diagonal sprint", access, flat(stone), START, repeat(40, new Keys(1, 1, true, false, 30f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("strafe", access, flat(stone), START, repeat(30, new Keys(0, -1, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("back", access, flat(stone), START, repeat(30, new Keys(-1, 0, false, false, 0f)), 1e-9));
        List<Keys> turning = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            turning.add(new Keys(1, 0, true, i % 12 < 6, i * 7.5f));
        }
        out.add(PlayerSimVanillaDiff.run("turning sprint-hop", access, flat(stone), START, turning, 1e-9));
        out.add(PlayerSimVanillaDiff.run("stop and coast", access, flat(stone), START,
                concat(repeat(15, new Keys(1, 0, true, false, 0f)), repeat(25, new Keys(0, 0, false, false, 0f))), 1e-9));

        // a wall across the path at z=6, two high: walk into it, then a sprint at it 40 degrees off
        var wall = flat(stone);
        for (int x = -30; x <= 30; x++) {
            wall.setBlockState(new BlockPos(x, -60, 6), stone);
            wall.setBlockState(new BlockPos(x, -59, 6), stone);
        }
        out.add(PlayerSimVanillaDiff.run("walk into wall", access, wall, START, repeat(40, new Keys(1, 0, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sprint at wall 40deg", access, wall, START, repeat(40, new Keys(1, 0, true, false, -40f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sprint at wall 5deg", access, wall, START, repeat(40, new Keys(1, 0, true, false, 5f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sprint into wall head-on", access, wall, START, repeat(30, new Keys(1, 0, true, false, 0f)), 1e-9));

        // a bottom slab step at z=4, then a full block step at z=8 (too high: blocked)
        var steps = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = 4; z <= 7; z++) {
                steps.setBlockState(new BlockPos(x, -60, z), Blocks.STONE_SLAB.defaultBlockState());
            }
            steps.setBlockState(new BlockPos(x, -60, 8), stone);
        }
        out.add(PlayerSimVanillaDiff.run("step up a slab", access, steps, START, repeat(50, new Keys(1, 0, false, false, 0f)), 1e-9));

        // the floor ends at z=5; a drop of 5 to a lower floor
        var ledge = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = 6; z <= 100; z++) {
                ledge.setBlockState(new BlockPos(x, -61, z), Blocks.AIR.defaultBlockState());
                ledge.setBlockState(new BlockPos(x, -66, z), stone);
            }
        }
        out.add(PlayerSimVanillaDiff.run("walk off a ledge", access, ledge, START, repeat(50, new Keys(1, 0, true, false, 0f)), 1e-9));

        out.add(PlayerSimVanillaDiff.run("sprint on ice", access, flat(Blocks.ICE.defaultBlockState()), START,
                concat(repeat(30, new Keys(1, 0, true, false, 0f)), repeat(30, new Keys(0, 0, false, false, 0f))), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sprint-jump on blue ice", access, flat(Blocks.BLUE_ICE.defaultBlockState()), START,
                repeat(50, new Keys(1, 0, true, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("walk on soul sand", access, flat(Blocks.SOUL_SAND.defaultBlockState()), new Vec3(0.5, -60.125, 0.5),
                repeat(40, new Keys(1, 0, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("jump on honey", access, flat(Blocks.HONEY_BLOCK.defaultBlockState()), new Vec3(0.5, -60.0625, 0.5),
                repeat(40, new Keys(1, 0, false, true, 0f)), 1e-9));

        // slime floor: walk, and fall onto it from 6 blocks
        var slime = flat(Blocks.SLIME_BLOCK.defaultBlockState());
        out.add(PlayerSimVanillaDiff.run("walk on slime", access, slime, START, repeat(40, new Keys(1, 0, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("fall onto slime", access, slime, new Vec3(0.5, -54.0, 0.5), repeat(60, new Keys(0, 0, false, false, 0f)), 1e-9));

        // a low ceiling (two-high corridor): jumping hits it
        var low = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = -30; z <= 100; z++) {
                low.setBlockState(new BlockPos(x, -58, z), stone);
            }
        }
        out.add(PlayerSimVanillaDiff.run("jump under a ceiling", access, low, START, repeat(40, new Keys(1, 0, true, true, 0f)), 1e-9));

        // a ladder on a wall at z=3, facing the player (north side of the wall is z=2's south face)
        var ladder = flat(stone);
        for (int y = -60; y <= -50; y++) {
            ladder.setBlockState(new BlockPos(0, y, 3), stone);
            ladder.setBlockState(new BlockPos(0, y, 2), Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.NORTH));
        }
        out.add(PlayerSimVanillaDiff.run("climb a ladder", access, ladder, START, repeat(60, new Keys(1, 0, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("jump-climb a ladder", access, ladder, START, repeat(60, new Keys(1, 0, false, true, 0f)), 1e-9));
        // sneak: on the flat, then up to the ledge's edge (Player.maybeBackOffFromEdge holds it there)
        out.add(PlayerSimVanillaDiff.run("sneak walk", access, flat(stone), START, repeat(40, new Keys(1, 0, false, false, 0f, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sneak to a ledge edge", access, ledge, START,
                repeat(80, new Keys(1, 0, false, false, 0f, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("sneak diagonal at a ledge", access, ledge, START,
                repeat(80, new Keys(1, 1, false, false, 25f, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("walk, sneak, walk", access, flat(stone), START,
                concat(repeat(10, new Keys(1, 0, false, false, 0f)), repeat(10, new Keys(1, 0, false, false, 0f, true, 0f)),
                        repeat(10, new Keys(1, 0, false, false, 0f))), 1e-9));
        out.add(PlayerSimVanillaDiff.run("climb, then hold sneak", access, ladder, START,
                concat(repeat(25, new Keys(1, 0, false, false, 0f)), repeat(30, new Keys(0, 0, false, false, 0f, true, 0f))), 1e-9));

        // effects, given to the vanilla body; the sim reads them back through SimAttributes as the headless bot does
        out.add(PlayerSimVanillaDiff.run("sprint-jump, Speed II", access, flat(stone), START, repeat(60, new Keys(1, 0, true, true, 0f)), 1e-9,
                p -> p.addEffect(new MobEffectInstance(MobEffects.SPEED, 1000, 1))));
        out.add(PlayerSimVanillaDiff.run("sprint, Speed I + Slowness I", access, flat(stone), START, repeat(40, new Keys(1, 0, true, false, 10f)), 1e-9,
                p -> {
                    p.addEffect(new MobEffectInstance(MobEffects.SPEED, 1000, 0));
                    p.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 1000, 0));
                }));
        out.add(PlayerSimVanillaDiff.run("walk, Slowness III", access, flat(stone), START, repeat(40, new Keys(1, 0, false, false, 0f)), 1e-9,
                p -> p.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, 1000, 2))));
        out.add(PlayerSimVanillaDiff.run("jump, Jump Boost II", access, flat(stone), START, repeat(60, new Keys(0, 0, false, true, 0f)), 1e-9,
                p -> p.addEffect(new MobEffectInstance(MobEffects.JUMP_BOOST, 1000, 1))));
        out.add(PlayerSimVanillaDiff.run("sprint on ice, Speed II", access, flat(Blocks.ICE.defaultBlockState()), START,
                repeat(40, new Keys(1, 0, true, false, 0f)), 1e-9, p -> p.addEffect(new MobEffectInstance(MobEffects.SPEED, 1000, 1))));

        // a still pool four deep from z=-30 to z=9, its floor at y=-61; at z=10 a bank one block over the surface
        var pool = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = -30; z <= 9; z++) {
                for (int y = -60; y <= -57; y++) {
                    pool.setBlockState(new BlockPos(x, y, z), Blocks.WATER.defaultBlockState());
                }
            }
            for (int z = 10; z <= 100; z++) {
                for (int y = -60; y <= -56; y++) {
                    pool.setBlockState(new BlockPos(x, y, z), stone);
                }
            }
        }
        out.add(PlayerSimVanillaDiff.run("water: walk on the bottom", access, pool, START, repeat(40, new Keys(1, 0, false, false, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("water: rise holding jump", access, pool, START, repeat(60, new Keys(0, 0, false, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("water: swim to the bank, jump out", access, pool, START, repeat(120, new Keys(1, 0, false, true, 0f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("water: sprint-swim down", access, pool, new Vec3(0.5, -58.5, -20.5),
                repeat(60, new Keys(1, 0, true, false, 0f, false, 30f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("water: sprint-swim up", access, pool, new Vec3(0.5, -60.0, -20.5),
                repeat(60, new Keys(1, 0, true, false, 0f, false, -40f)), 1e-9));
        out.add(PlayerSimVanillaDiff.run("water: sink holding sneak", access, pool, new Vec3(0.5, -58.0, -20.5),
                repeat(40, new Keys(0, 0, false, false, 0f, true, 0f)), 1e-9));

        // negative control: the sim faces 0.5 degrees off; the comparison must notice
        out.add(PlayerSimVanillaDiff.run("CONTROL sim yaw +0.5deg", access, flat(stone), START, repeat(40, new Keys(1, 0, true, false, 0f)), 1e-9, 0.5f));
        return out;
    }

    /**
     * Every scenario bit-exact for its whole run (no tick where position, velocity or onGround differ), each one
     * moving the body more than a block so the agreement is not two bodies standing still, and the negative control
     * caught on its first tick.
     */
    @Test
    public void playerSimMatchesVanilla() {
        StringBuilder sb = new StringBuilder("PLAYERSIM-VS-VANILLA\n");
        List<PlayerSimVanillaDiff.Result> results = all();
        for (var r : results) {
            sb.append(r).append('\n');
        }
        System.out.println(sb);
        for (var r : results) {
            if (r.name().startsWith("CONTROL")) {
                assertEquals(r.toString(), 0, r.firstDivergence());
                continue;
            }
            assertEquals(r.toString(), -1, r.firstDivergence());
            assertTrue(r.toString(), r.exact(0.0));
            assertTrue(r.toString(), r.travelled() > 1.0);
        }
    }
}

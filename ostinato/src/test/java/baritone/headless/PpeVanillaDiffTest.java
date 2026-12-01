/*
 * Ostinato: the predictive physics engine's player body against vanilla 26.3's own movement code, through the headless
 * host (HeadlessPredictivePhysics -> TerrainCapture over HeadlessLevel's chunk views -> Predictor). Same truth body
 * and worlds as PlayerSimVanillaDiff.
 */
package baritone.headless;

import baritone.api.physics.BodyState;
import baritone.api.physics.PredictionRequest;
import baritone.api.physics.PredictionResult;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

import static baritone.headless.PlayerSimVanillaDiff.flat;

public class PpeVanillaDiffTest {

    @BeforeClass
    public static void bootstrap() {
        PlayerSimVanillaDiffTest.bootstrap();
    }

    record Row(String name, int ticks, int first, double maxPos, double maxVel, String detail, String status) {
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%-30s ticks=%3d first=%4s maxPos=%.3e maxVel=%.3e %s %s", name, ticks,
                    first < 0 ? "-" : String.valueOf(first), maxPos, maxVel, status, detail == null ? "" : detail);
        }
    }

    /**
     * Vanilla moves the truth body tick by tick under constant keys; the engine is asked, for every horizon h, where
     * the body captured at tick 0 is after h ticks of the same keys. Each answer is compared with vanilla's tick h.
     */
    static Row run(String name, HeadlessChunkStore store, Vec3 start, int ticks, PredictionRequest.Input in, Consumer<Player> effects) {
        return run(name, store, start, ticks, in, effects, false);
    }

    /** {@code crouchedBefore}: the body held sneak on the tick before the capture. */
    static Row run(String name, HeadlessChunkStore store, Vec3 start, int ticks, PredictionRequest.Input in, Consumer<Player> effects,
                   boolean crouchedBefore) {
        return run(name, store, start, ticks, in, effects, crouchedBefore, 0f);
    }

    static Row run(String name, HeadlessChunkStore store, Vec3 start, int ticks, PredictionRequest.Input in, Consumer<Player> effects,
                   boolean crouchedBefore, float ppeYawError) {
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        PlayerSimVanillaDiff.TruthPlayer truth = new PlayerSimVanillaDiff.TruthPlayer(level, new GameProfile(UUID.randomUUID(), "Truth"));
        truth.setId(1);
        truth.setPos(start);
        truth.setDeltaMovement(0, -0.0784000015258789, 0);
        truth.setOnGround(true);
        truth.setYRot(in.yaw);
        truth.setXRot(Float.isNaN(in.pitch) ? 0f : in.pitch);
        truth.setOldPosAndRot();
        if (effects != null) {
            effects.accept(truth);
        }
        truth.sneak = crouchedBefore;
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> truth, null);
        ppe.tick();
        BodyState body = ppe.capture(truth);
        List<Vec3> pos = new ArrayList<>(), vel = new ArrayList<>();
        List<Boolean> ground = new ArrayList<>();
        boolean crouching = crouchedBefore;
        for (int t = 0; t < ticks; t++) {
            float[] k = baritone.pathing.kinematic.PlayerSim.keyInput((int) in.forward, (int) in.strafe, false, crouching);
            truth.inX = k[0];
            truth.inZ = k[1];
            truth.jump = in.jump;
            truth.sneak = in.sneak;
            crouching = in.sneak;
            // LocalPlayer.aiStep's sprint rule, on last tick's collision: stops on a head-on hit, not a glancing one
            truth.setSprinting(in.sprint && in.forward > 0 && !(truth.horizontalCollision && !truth.minorHorizontalCollision));
            level.asClient(() -> {
                truth.commonTick();
                truth.tick();
            });
            pos.add(truth.position());
            vel.add(truth.getDeltaMovement());
            ground.add(truth.onGround());
        }
        int first = -1;
        String detail = null, status = "";
        double maxPos = 0, maxVel = 0;
        for (int h = 1; h <= ticks; h++) {
            PredictionRequest.Input asked = ppeYawError == 0f ? in
                    : new PredictionRequest.Input(in.forward, in.strafe, in.jump, in.sprint, in.sneak, in.yaw + ppeYawError, in.pitch);
            PredictionResult r = ppe.predict(PredictionRequest.trajectory(body, h).input(asked)
                    .fidelity(PredictionRequest.Fidelity.SCREENING).consumer("diff").build());
            if (!r.ok()) {
                status = "h=" + h + " " + r.status + " " + r.failure;
                if (first < 0) first = h;
                break;
            }
            Vec3 p = pos.get(h - 1), v = vel.get(h - 1);
            double dp = Math.max(Math.abs(p.x - r.x), Math.max(Math.abs(p.y - r.y), Math.abs(p.z - r.z)));
            double dv = Math.max(Math.abs(v.x - r.vx), Math.max(Math.abs(v.y - r.vy), Math.abs(v.z - r.vz)));
            maxPos = Math.max(maxPos, dp);
            maxVel = Math.max(maxVel, dv);
            if (first < 0 && (dp > 1e-9 || dv > 1e-9 || ground.get(h - 1) != r.onGround)) {
                first = h;
                detail = String.format(Locale.ROOT, "h=%d vanilla p=(%.9f,%.9f,%.9f) v=(%.9f,%.9f,%.9f) g=%b | ppe p=(%.9f,%.9f,%.9f) v=(%.9f,%.9f,%.9f) g=%b %s",
                        h, p.x, p.y, p.z, v.x, v.y, v.z, ground.get(h - 1), r.x, r.y, r.z, r.vx, r.vy, r.vz, r.onGround, r.confidence);
            }
            status = r.status + "/" + r.confidence;
        }
        return new Row(name, ticks, first, maxPos, maxVel, detail, status);
    }

    static PredictionRequest.Input keys(int forward, int strafe, boolean jump, boolean sprint, boolean sneak, float yaw) {
        return new PredictionRequest.Input(forward, strafe, jump, sprint, sneak, yaw, 0f);
    }

    static List<Row> all() {
        var stone = Blocks.STONE.defaultBlockState();
        Vec3 start = PlayerSimVanillaDiffTest.START;
        List<Row> out = new ArrayList<>();
        out.add(run("walk", flat(stone), start, 40, keys(1, 0, false, false, false, 0f), null));
        out.add(run("sprint", flat(stone), start, 40, keys(1, 0, false, true, false, 0f), null));
        out.add(run("sprint-jump", flat(stone), start, 40, keys(1, 0, true, true, false, 0f), null));
        out.add(run("jump in place", flat(stone), start, 30, keys(0, 0, true, false, false, 0f), null));
        out.add(run("diagonal sprint", flat(stone), start, 40, keys(1, 1, false, true, false, 30f), null));
        out.add(run("strafe", flat(stone), start, 30, keys(0, -1, false, false, false, 0f), null));
        out.add(run("sneak walk", flat(stone), start, 30, keys(1, 0, false, false, true, 0f), null));
        out.add(run("sneak walk, already crouched", flat(stone), start, 30, keys(1, 0, false, false, true, 0f), null, true));
        out.add(run("release sneak, walk", flat(stone), start, 30, keys(1, 0, false, false, false, 0f), null, true));
        var wall = flat(stone);
        for (int x = -30; x <= 30; x++) {
            wall.setBlockState(new BlockPos(x, -60, 6), stone);
            wall.setBlockState(new BlockPos(x, -59, 6), stone);
        }
        out.add(run("sprint at wall 40deg", wall, start, 40, keys(1, 0, false, true, false, -40f), null));
        out.add(run("sprint into wall head-on", wall, start, 30, keys(1, 0, false, true, false, 0f), null));
        out.add(run("sprint at wall 5deg", wall, start, 30, keys(1, 0, false, true, false, 5f), null));
        var steps = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = 4; z <= 7; z++) {
                steps.setBlockState(new BlockPos(x, -60, z), Blocks.STONE_SLAB.defaultBlockState());
            }
        }
        out.add(run("step up a slab", steps, start, 30, keys(1, 0, false, false, false, 0f), null));
        var ledge = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = 6; z <= 100; z++) {
                ledge.setBlockState(new BlockPos(x, -61, z), Blocks.AIR.defaultBlockState());
                ledge.setBlockState(new BlockPos(x, -66, z), stone);
            }
        }
        out.add(run("walk off a ledge", ledge, start, 40, keys(1, 0, false, true, false, 0f), null));
        out.add(run("sneak at a ledge", ledge, start, 60, keys(1, 0, false, false, true, 0f), null));
        out.add(run("sprint on ice", flat(Blocks.ICE.defaultBlockState()), start, 40, keys(1, 0, false, true, false, 0f), null));
        out.add(run("walk on soul sand", flat(Blocks.SOUL_SAND.defaultBlockState()), new Vec3(0.5, -60.125, 0.5), 30,
                keys(1, 0, false, false, false, 0f), null));
        out.add(run("fall onto slime", flat(Blocks.SLIME_BLOCK.defaultBlockState()), new Vec3(0.5, -54.0, 0.5), 50,
                keys(0, 0, false, false, false, 0f), null));
        out.add(run("sprint-jump, Speed II", flat(stone), start, 40, keys(1, 0, true, true, false, 0f),
                p -> p.addEffect(new MobEffectInstance(MobEffects.SPEED, 1000, 1))));
        out.add(run("jump, Jump Boost II", flat(stone), start, 30, keys(0, 0, true, false, false, 0f),
                p -> p.addEffect(new MobEffectInstance(MobEffects.JUMP_BOOST, 1000, 1))));
        var pool = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int z = -30; z <= 30; z++) {
                for (int y = -60; y <= -57; y++) {
                    pool.setBlockState(new BlockPos(x, y, z), Blocks.WATER.defaultBlockState());
                }
            }
        }
        out.add(run("water: walk on the bottom", pool, start, 30, keys(1, 0, false, false, false, 0f), null));
        out.add(run("water: rise holding jump", pool, start, 40, keys(0, 0, true, false, false, 0f), null));
        // negative control: the engine is told the body faces half a degree away from where vanilla walks it
        out.add(run("CONTROL ppe yaw +0.5deg", flat(stone), start, 20, keys(1, 0, false, true, false, 0f), null, false, 0.5f));
        return out;
    }

    /** Every horizon of every scenario answered OK and bit-exact; the control caught at the first horizon. */
    @Test
    public void ppeMatchesVanilla() {
        StringBuilder sb = new StringBuilder("PPE-VS-VANILLA\n");
        List<Row> rows = all();
        for (Row r : rows) {
            sb.append(r).append('\n');
        }
        System.out.println(sb);
        for (Row r : rows) {
            if (r.name().startsWith("CONTROL")) {
                org.junit.Assert.assertEquals(r.toString(), 1, r.first());
                continue;
            }
            org.junit.Assert.assertEquals(r.toString(), -1, r.first());
            org.junit.Assert.assertTrue(r.toString(), r.maxPos() == 0.0 && r.maxVel() == 0.0);
            org.junit.Assert.assertTrue(r.toString(), r.status().startsWith("OK/"));
        }
    }
}

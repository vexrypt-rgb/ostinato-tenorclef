/*
 * Ostinato: the predictive physics engine's projectile and TNT bodies against vanilla 26.3's own entity ticks, through the
 * headless host. The server is authoritative for these bodies, so the vanilla entity ticks in the level's server view.
 */
package baritone.headless;

import baritone.api.physics.BodyState;
import baritone.api.physics.PredictionRequest;
import baritone.api.physics.PredictionResult;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static baritone.headless.PlayerSimVanillaDiff.flat;

public class PpeProjectileVanillaDiffTest {

    @BeforeClass
    public static void bootstrap() {
        PlayerSimVanillaDiffTest.bootstrap();
    }

    /** {@code rest}: for an arrow vanilla stuck, whether the engine's hit tick and resting position are vanilla's (null otherwise). */
    record Row(String name, int ticks, int compared, int first, double maxPos, double maxVel, String detail, String status, Boolean rest) {
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%-34s ticks=%3d compared=%3d first=%4s maxPos=%.3e maxVel=%.3e %s %s", name, ticks, compared,
                    first < 0 ? "-" : String.valueOf(first), maxPos, maxVel, status, detail == null ? "" : detail);
        }
    }

    /**
     * Vanilla ticks the entity; the engine, asked for horizon h from the body captured at tick 0, is compared with tick h
     * while the entity is still flying (an arrow that sticks stops moving in vanilla and ends the engine's path with a hit).
     */
    static Row run(String name, HeadlessChunkStore store, int ticks, Function<HeadlessLevel, Entity> spawn, boolean tnt) {
        return run(name, store, ticks, spawn, tnt, null);
    }

    /** {@code tamper}: a change to the captured body only (a negative control: the engine must then disagree). */
    static Row run(String name, HeadlessChunkStore store, int ticks, Function<HeadlessLevel, Entity> spawn, boolean tnt,
                   java.util.function.UnaryOperator<BodyState> tamper) {
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        Entity e = spawn.apply(level);
        e.setId(11);
        e.setOldPosAndRot();
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> null, null);
        ppe.tick();
        BodyState body = ppe.capture(e);
        if (tamper != null) body = tamper.apply(body);
        List<Vec3> pos = new ArrayList<>(), vel = new ArrayList<>();
        List<Boolean> flying = new ArrayList<>();
        for (int t = 0; t < ticks; t++) {
            e.commonTick();
            e.tick();
            pos.add(e.position());
            vel.add(e.getDeltaMovement());
            flying.add(!(e instanceof Arrow a) || !isInGround(a));
        }
        int first = -1, compared = 0;
        String detail = null, status = "";
        double maxPos = 0, maxVel = 0;
        for (int h = 1; h <= ticks; h++) {
            if (!flying.get(h - 1)) break;
            PredictionRequest.Builder b = tnt ? PredictionRequest.trajectory(body, h) : PredictionRequest.projectile(body, h);
            PredictionResult r = ppe.predict(b.fidelity(PredictionRequest.Fidelity.SCREENING).consumer("diff").build());
            if (r.status != PredictionResult.Status.OK) {
                // the engine stops where its snapshot ends (PARTIAL) rather than guess: the comparison ends there too
                status = "stopped h=" + h + " " + r.status + " " + r.assumptionSet();
                if (r.status != PredictionResult.Status.PARTIAL && first < 0) first = h;
                break;
            }
            if (r.hit != null && r.hit.tick < h) break; // the engine says it stopped; vanilla says it still flies: caught below
            compared++;
            Vec3 p = pos.get(h - 1), v = vel.get(h - 1);
            double dp = Math.max(Math.abs(p.x - r.x), Math.max(Math.abs(p.y - r.y), Math.abs(p.z - r.z)));
            double dv = Math.max(Math.abs(v.x - r.vx), Math.max(Math.abs(v.y - r.vy), Math.abs(v.z - r.vz)));
            maxPos = Math.max(maxPos, dp);
            maxVel = Math.max(maxVel, dv);
            if (first < 0 && (dp > 0 || dv > 0)) {
                first = h;
                detail = String.format(Locale.ROOT, "h=%d vanilla p=(%.9f,%.9f,%.9f) v=(%.9f,%.9f,%.9f) | ppe p=(%.9f,%.9f,%.9f) v=(%.9f,%.9f,%.9f) %s",
                        h, p.x, p.y, p.z, v.x, v.y, v.z, r.x, r.y, r.z, r.vx, r.vy, r.vz, r.confidence);
            }
            status = r.status + "/" + r.confidence;
        }
        // where vanilla stuck the arrow, and where the engine says it hits
        int stuck = flying.indexOf(false);
        Boolean rest = null;
        if (stuck >= 0) {
            PredictionResult r = ppe.predict(PredictionRequest.projectile(body, stuck + 5)
                    .fidelity(PredictionRequest.Fidelity.SCREENING).consumer("diff").build());
            Vec3 p = pos.get(stuck);
            status += r.hit == null ? " | no hit predicted" : String.format(Locale.ROOT,
                    " | vanilla stuck t=%d (%.9f,%.9f,%.9f) engine hit t=%d (%.9f,%.9f,%.9f) end (%.9f,%.9f,%.9f)",
                    stuck + 1, p.x, p.y, p.z, r.hit.tick, r.hit.x, r.hit.y, r.hit.z, r.x, r.y, r.z);
            rest = r.hit != null && r.hit.tick == stuck + 1 && r.x == p.x && r.y == p.y && r.z == p.z;
        }
        return new Row(name, ticks, compared, first, maxPos, maxVel, detail, status, rest);
    }

    private static boolean isInGround(Arrow a) {
        try {
            var m = net.minecraft.world.entity.projectile.arrow.AbstractArrow.class.getDeclaredMethod("isInGround");
            m.setAccessible(true);
            return (boolean) m.invoke(a);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static List<Row> all() {
        var stone = Blocks.STONE.defaultBlockState();
        List<Row> out = new ArrayList<>();
        out.add(run("arrow, level shot", flat(stone), 60, level -> {
            Arrow a = new Arrow(level, 0.5, -58.4, 0.5, new ItemStack(Items.ARROW), null);
            a.setDeltaMovement(0, 0, 3.0);
            return a;
        }, false));
        out.add(run("arrow, 30deg up, crosswise", flat(stone), 80, level -> {
            Arrow a = new Arrow(level, 0.5, -58.4, 0.5, new ItemStack(Items.ARROW), null);
            a.setDeltaMovement(0.9, 1.5, 2.2);
            return a;
        }, false));
        var wall = flat(stone);
        for (int x = -30; x <= 30; x++) {
            for (int y = -60; y <= -50; y++) {
                wall.setBlockState(new BlockPos(x, y, 18), stone);
            }
        }
        out.add(run("arrow into a wall", wall, 40, level -> {
            Arrow a = new Arrow(level, 0.5, -58.4, 0.5, new ItemStack(Items.ARROW), null);
            a.setDeltaMovement(0.4, 0.3, 2.4);
            return a;
        }, false));
        out.add(run("arrow, lobbed onto the floor", flat(stone), 60, level -> {
            Arrow a = new Arrow(level, 0.5, -58.4, 0.5, new ItemStack(Items.ARROW), null);
            a.setDeltaMovement(-0.3, 0.7, 0.9);
            return a;
        }, false));
        out.add(run("snowball, lobbed", flat(stone), 60, level -> {
            Snowball s = new Snowball(level, 0.5, -58.4, 0.5, new ItemStack(Items.SNOWBALL));
            s.setDeltaMovement(0.3, 0.8, 1.1);
            return s;
        }, false));
        out.add(run("tnt, popped up and sliding", flat(stone), 70, level -> {
            PrimedTnt t = new PrimedTnt(level, 0.5, -60.0, 0.5, null);
            t.setFuse(200);
            t.setDeltaMovement(0.12, 0.2, -0.08);
            return t;
        }, true));
        var pit = flat(stone);
        for (int x = -3; x <= 3; x++) {
            for (int z = -3; z <= 3; z++) {
                pit.setBlockState(new BlockPos(x, -61, z), Blocks.AIR.defaultBlockState());
                pit.setBlockState(new BlockPos(x, -62, z), Blocks.AIR.defaultBlockState());
                pit.setBlockState(new BlockPos(x, -64, z), stone);
            }
        }
        out.add(run("tnt, into a pit", pit, 60, level -> {
            PrimedTnt t = new PrimedTnt(level, 0.5, -60.0, 0.5, null);
            t.setFuse(200);
            t.setDeltaMovement(0.02, 0.2, -0.02);
            return t;
        }, true));
        // negative control: the engine's snowball is thrown 1e-6 faster sideways than vanilla's
        out.add(run("CONTROL snowball vx +1e-6", flat(stone), 30, level -> {
            Snowball s = new Snowball(level, 0.5, -58.4, 0.5, new ItemStack(Items.SNOWBALL));
            s.setDeltaMovement(0.3, 0.8, 1.1);
            return s;
        }, false, b -> b.toBuilder().vel(b.vx + 1e-6, b.vy, b.vz).build()));
        return out;
    }

    /**
     * Every compared horizon bit-exact (the comparison ends where vanilla's arrow sticks or the engine's snapshot ends,
     * PARTIAL, as it should rather than guess), at least 5 horizons each, a stuck arrow's hit tick and resting place
     * vanilla's, and the control caught at its first horizon.
     */
    @Test
    public void projectilesMatchVanilla() {
        StringBuilder sb = new StringBuilder("PPE-PROJECTILES-VS-VANILLA\n");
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
            org.junit.Assert.assertTrue(r.toString(), r.compared() >= 5);
            if (r.rest() != null) org.junit.Assert.assertTrue(r.toString(), r.rest());
        }
    }
}

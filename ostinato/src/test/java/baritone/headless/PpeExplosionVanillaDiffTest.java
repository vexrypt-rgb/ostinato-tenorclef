/*
 * Ostinato: the predictive physics engine's explosion exposure and knockback against vanilla 26.3's own
 * ServerExplosion.getSeenPercent and hurtEntities arithmetic, on a headless level, through the headless host.
 */
package baritone.headless;

import baritone.api.physics.BodyState;
import baritone.api.physics.PredictionRequest;
import baritone.api.physics.PredictionResult;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class PpeExplosionVanillaDiffTest {

    @BeforeClass
    public static void bootstrap() {
        PlayerSimVanillaDiffTest.bootstrap();
    }

    /**
     * A blast of power 4 at (0.5, -60, 0.5) on a stone floor, with a wall at z = 3 (x -1..1, two high) and a slab
     * roof over x = 4..6. Targets stand in the open, behind the wall, half behind it, under the roof and on the edge.
     */
    @Test
    public void exposureAndKnockbackMatchVanilla() {
        var stone = Blocks.STONE.defaultBlockState();
        HeadlessChunkStore store = PlayerSimVanillaDiff.flat(stone);
        for (int x = -1; x <= 1; x++) {
            store.setBlockState(new BlockPos(x, -60, 3), stone);
            store.setBlockState(new BlockPos(x, -59, 3), stone);
        }
        for (int x = 4; x <= 6; x++) {
            for (int z = -1; z <= 1; z++) {
                store.setBlockState(new BlockPos(x, -58, z), Blocks.STONE_SLAB.defaultBlockState());
            }
        }
        HeadlessLevel level = HeadlessLevel.create(store, PlayerSimVanillaDiffTest.access());
        HeadlessPredictivePhysics ppe = new HeadlessPredictivePhysics(() -> level, () -> null, (e) ->
                new baritone.api.utils.HealthEstimate(e.getHealth(), e.getAbsorptionAmount(), e.getMaxHealth(), 1, 0, "synced"));
        ppe.tick();
        Vec3 center = new Vec3(0.5, -60.0, 0.5);
        float power = 4.0f;
        double[][] spots = {
                {0.5, -60, -3.5}, {3.5, -60, 0.5}, {0.5, -60, 4.5}, {1.6, -60, 4.5}, {2.3, -60, 4.1},
                {5.5, -60, 0.5}, {0.5, -60, 7.9}, {-6.0, -60, -2.0}, {0.5, -59.0, 2.2}, {8.9, -60, 0.5},
                {-1.7, -60, 4.2}, {2.1, -60, 4.6}, {1.9, -60, 3.9}, {-2.2, -60, 4.0}, {0.5, -58.6, 4.5}, {5.5, -59.0, -2.2}};
        List<Player> players = new ArrayList<>();
        List<BodyState> bodies = new ArrayList<>();
        for (int i = 0; i < spots.length; i++) {
            PlayerSimVanillaDiff.TruthPlayer p = new PlayerSimVanillaDiff.TruthPlayer(level, new GameProfile(UUID.randomUUID(), "T" + i));
            p.setId(100 + i);
            p.setPos(spots[i][0], spots[i][1], spots[i][2]);
            players.add(p);
            bodies.add(ppe.capture(p));
        }
        PredictionResult r = ppe.predict(PredictionRequest.explosion(center.x, center.y, center.z, power, false).targets(bodies)
                .fidelity(PredictionRequest.Fidelity.SCREENING).consumer("diff").build());
        assertTrue(String.valueOf(r), r.ok());
        assertNotNull(r.explosion);
        StringBuilder sb = new StringBuilder("PPE-EXPLOSION-VS-VANILLA\n");
        int partlyCovered = 0;
        float doubleRadius = power * 2.0f;
        for (int i = 0; i < players.size(); i++) {
            Player p = players.get(i);
            // ServerExplosion.hurtEntities, for a player with no knockback resistance and the default calculator
            double dist = Math.sqrt(p.distanceToSqr(center)) / doubleRadius;
            PredictionResult.Exposure e = findTarget(r, i);
            if (dist > 1.0) {
                sb.append(String.format(Locale.ROOT, "%-22s out of reach (dist %.3f) engine=%s%n", spotName(spots[i]), dist, e == null ? "none" : "listed"));
                continue;
            }
            float exposure = ServerExplosion.getSeenPercent(center, p);
            Vec3 direction = p.getEyePosition().subtract(center).normalize();
            Vec3 knockback = direction.scale((1.0 - dist) * exposure * 1.0F * (1.0 - 0.0));
            sb.append(String.format(Locale.ROOT, "%-22s vanilla exposure=%.6f kb=(%.9f,%.9f,%.9f) | engine exposure=%s kb=%s%n", spotName(spots[i]),
                    exposure, knockback.x, knockback.y, knockback.z, e == null ? "-" : String.format(Locale.ROOT, "%.6f", e.exposure),
                    e == null ? "-" : String.format(Locale.ROOT, "(%.9f,%.9f,%.9f)", e.kx, e.ky, e.kz)));
            assertNotNull(spotName(spots[i]), e);
            assertEquals(spotName(spots[i]) + " exposure", exposure, e.exposure, 0.0f);
            assertEquals(spotName(spots[i]) + " kx", knockback.x, e.kx, 0.0);
            assertEquals(spotName(spots[i]) + " ky", knockback.y, e.ky, 0.0);
            assertEquals(spotName(spots[i]) + " kz", knockback.z, e.kz, 0.0);
            if (exposure > 0f && exposure < 1f) partlyCovered++;
        }
        System.out.println(sb);
        assertTrue("some targets partly behind cover, so the ray count is exercised", partlyCovered >= 2);
    }

    private static PredictionResult.Exposure findTarget(PredictionResult r, int i) {
        return i < r.explosion.targets.size() ? r.explosion.targets.get(i) : null;
    }

    private static String spotName(double[] s) {
        return String.format(Locale.ROOT, "(%.1f,%.1f,%.1f)", s[0], s[1], s[2]);
    }
}

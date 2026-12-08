package baritone.process;

import baritone.headless.HeadlessChunkStore;
import baritone.headless.HeadlessLevel;
import baritone.headless.HeadlessPlayer;
import baritone.headless.HeadlessRuntime;
import com.mojang.authlib.GameProfile;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Ostinato: the fight log notes our own effects whenever they change, so Strength and Regeneration uptime can be read
 * from it (combat theory P1, N2: in the pot kits Strength II doubles a hit).
 */
public class PvpRecorderEffectsTest {

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
    }

    private static HeadlessPlayer player(HeadlessLevel level, String name) {
        return new HeadlessPlayer(level, new GameProfile(UUID.nameUUIDFromBytes(name.getBytes()), name));
    }

    @Test
    public void effectChangesAreNoted() throws IOException {
        Path dir = Files.createTempDirectory("pvp-effects");
        HeadlessLevel level = HeadlessLevel.create(new HeadlessChunkStore(), HeadlessRuntime.sharedRegistries());
        HeadlessPlayer me = player(level, "Me"), foe = player(level, "Foe");
        PvpRecorder r = new PvpRecorder(dir, "Me");
        r.begin(me, foe, "t");
        r.tick(me, foe, 2.0, "s", "strafe", 0);
        me.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 600, 1));
        r.tick(me, foe, 2.0, "s", "strafe", 0);
        r.tick(me, foe, 2.0, "s", "strafe", 0);
        me.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100, 1));
        r.tick(me, foe, 2.0, "s", "strafe", 0);
        me.removeAllEffects();
        r.tick(me, foe, 2.0, "s", "strafe", 0);
        r.end(me, "lost");
        List<String> notes = new ArrayList<>();
        try (var files = Files.list(dir)) {
            Path f = files.filter(p -> p.toString().endsWith(".log.gz")).findFirst().orElseThrow();
            try (var in = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(f))))) {
                for (String l; (l = in.readLine()) != null; ) if (l.contains(" eff ")) notes.add(l);
            }
        }
        assertEquals(notes.toString(), List.of("@2 eff strength:1", "@4 eff regeneration:1 strength:1", "@5 eff -"), notes);
        assertTrue(PvpRecorder.effects(me).isEmpty());
    }
}

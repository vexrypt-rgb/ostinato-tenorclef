package baritone.headless;

import net.minecraft.world.level.Level;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class HeadlessDimensionAndTeamsTest {

    @BeforeClass
    public static void bootstrap() {
        HeadlessRuntime.ensureBootstrapped();
    }

    @Test
    public void neutralTeamAndSanctuaryProtectFromPvp() {
        HeadlessTeams teams = new HeadlessTeams();
        teams.apply("crimson",
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                List.of("Crimson_1", "Crimson_2"), (byte) 0);
        teams.apply("cobalt",
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                List.of("Cobalt_1"), (byte) 0);
        teams.apply("guild",
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD,
                List.of("Guild_1"), (byte) 0);
        teams.setNeutralTeams(List.of("guild"));
        teams.setSanctuaryBounds(-56, -56, 56, 56);

        // Same team -> protected
        assertTrue(teams.isProtectedFromPvp("Crimson_1", "Crimson_2", 'o', -100, 0, -95, 0));
        // Rival team outside sanctuary -> NOT protected (valid PvP target!)
        assertFalse(teams.isProtectedFromPvp("Crimson_1", "Cobalt_1", 'o', -100, 0, 100, 0));
        // Neutral Guild -> always protected, even outside sanctuary or in other dimensions
        assertTrue(teams.isProtectedFromPvp("Crimson_1", "Guild_1", 'o', -100, 0, -90, 0));
        assertTrue(teams.isProtectedFromPvp("Guild_1", "Cobalt_1", 'o', 90, 0, 100, 0));
        assertTrue(teams.isProtectedFromPvp("Crimson_1", "Guild_1", 'e', 0, 0, 10, 10));
        // Sanctuary bounds protect rivals in Overworld, NOT in Nether/End
        assertTrue(teams.isProtectedFromPvp("Crimson_1", "Cobalt_1", 'o', 0, 0, 10, 10));
        assertFalse(teams.isProtectedFromPvp("Crimson_1", "Cobalt_1", 'n', 0, 0, 10, 10));
        assertFalse(teams.isProtectedFromPvp("Crimson_1", "Cobalt_1", 'e', 0, 0, 10, 10));
    }

    @Test
    public void headlessLevelUpdatesDimensionAndBounds() {
        HeadlessChunkStore store = new HeadlessChunkStore();
        HeadlessLevel level = HeadlessLevel.create(store, HeadlessRuntime.sharedRegistries(), "minecraft:overworld");
        assertEquals(Level.OVERWORLD, level.dimension());
        assertEquals(-64, level.getMinY());
        assertEquals(384, level.getHeight());

        level.setDimension("minecraft:the_nether", 0, 256);
        assertEquals(Level.NETHER, level.dimension());
        assertEquals(0, level.getMinY());
        assertEquals(256, level.getHeight());

        level.setDimension("minecraft:the_end", 0, 256);
        assertEquals(Level.END, level.dimension());
        assertEquals(0, level.getMinY());
        assertEquals(256, level.getHeight());
        assertNotNull(level.clockManager());
        assertTrue(level.getOverworldClockTime() >= 0L);
    }
}

package baritone.headless.inprocess;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** The in-process arena's server.properties: arena defaults, then the file, then the caller, and a closed network. */
public class ArenaServerPropertiesTest {

    @BeforeClass
    public static void boot() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    public void fileOverridesDefaultsAndCallerOverridesFile() {
        Map<String, String> file = new LinkedHashMap<>();
        file.put("difficulty", "hard");
        file.put("view-distance", "10");
        Map<String, String> caller = Map.of("view-distance", "4", "motd", "arena");
        Map<String, String> m = ArenaServer.merged(file, caller);
        assertEquals("hard", m.get("difficulty"));
        assertEquals("4", m.get("view-distance"));
        assertEquals("arena", m.get("motd"));
        assertEquals("minecraft:flat", m.get("level-type"));
        assertEquals("false", m.get("online-mode"));
        assertEquals("-1", m.get("max-tick-time"));
        assertEquals("0", m.get("pause-when-empty-seconds"));
    }

    @Test
    public void nothingCanOpenTheArenaToTheNetwork() {
        Map<String, String> asked = new LinkedHashMap<>();
        asked.put("server-ip", "0.0.0.0");
        asked.put("server-port", "25565");
        asked.put("enable-rcon", "true");
        asked.put("enable-query", "true");
        asked.put("management-server-enabled", "true");
        Map<String, String> m = ArenaServer.merged(asked, asked);
        assertEquals("127.0.0.1", m.get("server-ip"));
        assertEquals("0", m.get("server-port"));
        assertEquals("false", m.get("enable-rcon"));
        assertEquals("false", m.get("enable-query"));
        assertEquals("false", m.get("management-server-enabled"));
    }

    @Test
    public void noOverridesIsDefaultsPlusTheFile() {
        Map<String, String> m = ArenaServer.merged(Map.of("difficulty", "peaceful"), null);
        assertEquals("peaceful", m.get("difficulty"));
        assertEquals(ArenaServer.ARENA_DEFAULTS.get("view-distance"), m.get("view-distance"));
    }

    @Test
    public void onlyTheWallClockHostHasARealTimeTickBudget() {
        assertEquals(true, baritone.headless.ArenaHost.WALL.realTime());
    }
}

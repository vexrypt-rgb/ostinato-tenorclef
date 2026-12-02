package adris.altoclef.swarm.spawnproof;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SpawnProofCommandSpecTest {

    @Test
    void parsesDefaultStartAndSubcommands() {
        var r0 = SpawnProofCommandSpec.parse(new String[]{"spawnproof"});
        assertEquals(SpawnProofCommandSpec.Action.START, r0.action());
        assertNull(r0.explicitBox());

        var r1 = SpawnProofCommandSpec.parse(new String[]{"spawnproof", "status", "sp1"});
        assertEquals(SpawnProofCommandSpec.Action.STATUS, r1.action());
        assertEquals("sp1", r1.jobId());

        var r2 = SpawnProofCommandSpec.parse(new String[]{"spawnproof", "report"});
        assertEquals(SpawnProofCommandSpec.Action.REPORT, r2.action());
        assertNull(r2.jobId());

        var r3 = SpawnProofCommandSpec.parse(new String[]{"spawnproof", "cancel", "sp2"});
        assertEquals(SpawnProofCommandSpec.Action.STOP, r3.action());
        assertEquals("sp2", r3.jobId());
    }

    @Test
    void parsesExplicit3DBox() {
        var r = SpawnProofCommandSpec.parse(new String[]{"spawnproof", "10", "64", "20", "53", "68", "44"});
        assertEquals(SpawnProofCommandSpec.Action.START, r.action());
        assertEquals(SpawnProofBox.of(10, 64, 20, 53, 68, 44), r.explicitBox());

        var r2 = SpawnProofCommandSpec.parse(new String[]{"spawnproof", "start", "53", "68", "44", "10", "64", "20"});
        assertEquals(SpawnProofCommandSpec.Action.START, r2.action());
        assertEquals(SpawnProofBox.of(10, 64, 20, 53, 68, 44), r2.explicitBox());
    }

    @Test
    void rejectsMalformedArgs() {
        assertThrows(IllegalArgumentException.class,
                () -> SpawnProofCommandSpec.parse(new String[]{"spawnproof", "10", "20", "30"}));
        assertThrows(IllegalArgumentException.class,
                () -> SpawnProofCommandSpec.parse(new String[]{"spawnproof", "a", "b", "c", "d", "e", "f"}));
    }
}

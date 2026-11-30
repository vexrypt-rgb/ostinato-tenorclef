package baritone.training;

// Ostinato: deterministic walks through the fixed-seed race layouts. No packets, no world generation;
// only the same TURN_LEFT/WALK/MINE/PLACE/USE/BREAK/CRAFT actions the harness records for every circuit.

import java.util.Set;

/**
 * Scripts the four race layouts so their checklist steps can be scored without a game client. The layouts are
 * authored in {@link TrainingWorld}; this class only drives a legal route through them and returns what the
 * world actually credited. A step is never granted here.
 */
public final class RaceWorldScript {

    public static final String COLLECT = "collect-yard";
    public static final String ENCHANT = "enchant-race";
    public static final String NETHERITE = "netherite-race";
    public static final String INTERACT = "interact-race";

    private RaceWorldScript() {}

    /** What a layout credited, in ticks, with the path failures the harness would report. */
    public static final class Outcome {
        public final Set<String> steps;
        public final int ticks;
        public final int failures;

        Outcome(Set<String> steps, int ticks, int failures) {
            this.steps = steps;
            this.ticks = ticks;
            this.failures = failures;
        }

        public int size() {
            return steps.size();
        }
    }

    public static Outcome run(String circuitId) {
        TrainingWorld world = TrainingWorld.create(circuitId);
        switch (circuitId) {
            case COLLECT -> { }
            case ENCHANT -> enchant(world);
            case NETHERITE -> netherite(world);
            case INTERACT -> interact(world);
            default -> throw new IllegalArgumentException(circuitId);
        }
        return new Outcome(world.raceSteps(), world.ticks, world.pathFailures);
    }

    /** Ostinato: a break is six ticks in this harness, so one MINE decision does not break a block. */
    private static void mineFacing(TrainingWorld w) {
        byte target = w.front();
        for (int i = 0; i < 12 && w.front() == target; i++) {
            act(w, "MINE");
        }
    }

    private static void enchant(TrainingWorld w) {
        walkTo(w, 4, 3);
        face(w, 2); // north, table at z=2
        act(w, "USE"); // enchanting_table
        for (int i = 0; i < 15; i++) {
            act(w, "PLACE"); // bookshelves
        }
        walkTo(w, 5, 4);
        face(w, 3); // east, lapis at x=6
        mineFacing(w);
        for (int z = 6; z <= 8; z++) {
            walkTo(w, 4, z - 1);
            face(w, 0); // south, stone at z+1
            mineFacing(w); // three breaks = 30 levels in this layout
        }
        walkTo(w, 4, 3);
        face(w, 2);
        act(w, "CRAFT"); // one enchant
    }

    private static void netherite(TrainingWorld w) {
        for (int z = 6; z <= 9; z++) {
            face(w, 0);
            mineFacing(w); // four debris
            walkTo(w, 4, z);
        }
        walkTo(w, 4, 5);
        face(w, 2); // north, smithing table at z=4
        for (int i = 0; i < 4; i++) {
            act(w, "CRAFT"); // scrap, ingot, template, upgrade
        }
    }

    private static void interact(TrainingWorld w) {
        for (int z = 5; z <= 11; z++) {
            walkTo(w, 4, z - 1);
            face(w, 0);
            act(w, "USE");
            act(w, "BREAK");
            act(w, "PLACE");
        }
    }

    private static void face(TrainingWorld w, int want) {
        for (int i = 0; i < 4 && w.yaw != want; i++) {
            act(w, "TURN_LEFT");
        }
    }

    /** Flat layouts, so a greedy x-then-z walk cannot fall into a pit. */
    private static void walkTo(TrainingWorld w, int tx, int tz) {
        for (int guard = 0; guard < 40 && (w.x != tx || w.z != tz); guard++) {
            int bx = w.x;
            int bz = w.z;
            if (w.x != tx) {
                face(w, w.x < tx ? 3 : 1);
            } else {
                face(w, w.z < tz ? 0 : 2);
            }
            act(w, "WALK");
            if (w.x == bx && w.z == bz) {
                break;
            }
        }
    }

    private static void act(TrainingWorld w, String action) {
        w.act(action);
    }
}

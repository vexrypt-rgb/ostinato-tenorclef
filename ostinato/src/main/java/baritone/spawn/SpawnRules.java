/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.spawn;

/**
 * The ordinary hostile ground-spawn eligibility predicate, verified against Minecraft Java 26.3 bytecode
 * ({@code minecraft-merged.jar}, read with {@code javap -c}).
 * <p>
 * Scope: mobs registered with {@code Monster.checkMonsterSpawnRules} and {@code SpawnPlacementTypes.ON_GROUND}
 * (zombie, zombie villager, skeleton, creeper, spider, witch, enderman and the like), natural spawning, overworld.
 * A cell (the mob's feet cell {@code P}) is eligible when ALL of these hold:
 * <ol>
 *   <li>{@code P.below()} passes {@code BlockState.isValidSpawn}: default is a sturdy UP face and light emission
 *       below 14 (so a bottom slab, glass, leaves, soul-fire-lit blocks are NOT valid floors).</li>
 *   <li>{@code P} and {@code P.above()} both pass {@code NaturalSpawner.isValidEmptySpawnBlock}: not a full collision
 *       block, not a redstone signal source, no fluid, not tagged {@code prevent_mob_spawning_inside} (rails), and not
 *       a block dangerous to the type (fire, wither rose, sweet berry bush, cactus, powder snow).</li>
 *   <li>The mob's spawn box at {@code P} is collision free.</li>
 *   <li>{@code Monster.isDarkEnoughToSpawn}: sky light at P must not exceed a {@code nextInt(32)} roll, the block
 *       light must not exceed {@code dimensionType.monsterSpawnBlockLightLimit()} (overworld {@code 0}), and the raw
 *       brightness must not exceed a {@code monster_spawn_light_level} roll (overworld uniform 0..7).</li>
 * </ol>
 * Rules 1-3 are evaluated by vanilla's own methods in {@code SpawnWorldProbe}. Rule 4 is the only part encoded here:
 * with the overworld limit of 0, any block light above 0 makes a cell deterministically safe, and block light 0 is
 * treated as eligible whatever the sky light (sky-lit cells spawn at night, so no daylight reading certifies a cell).
 * <p>
 * NOT covered: spawners (they bypass the floor check), slimes (slime chunks and swamps), husk/stray/parched and other
 * sky-visible surface spawns ({@code checkSurfaceMonstersSpawnRules}), drowned, phantoms, nether and end rules,
 * world-generation and structure spawns, patrols, and the player-distance, difficulty and mob-cap gates.
 */
public final class SpawnRules {

    /** {@code monster_spawn_block_light_limit} of the overworld and overworld_caves dimension types. */
    public static final int MONSTER_BLOCK_LIGHT_LIMIT = 0;
    /** Block light of a torch. */
    public static final int TORCH_LIGHT = 14;
    /** Light 1 is enough to stop a spawn; a torch reaches 13 steps through open air before dropping to 0. */
    public static final int REACH = TORCH_LIGHT - MONSTER_BLOCK_LIGHT_LIMIT - 1;

    public static final String SCOPE = "ordinary darkness-based hostile ground spawns on Minecraft Java 26.3 "
            + "(Monster.checkMonsterSpawnRules + ON_GROUND, overworld block-light limit "
            + MONSTER_BLOCK_LIGHT_LIMIT + "); this does NOT certify safety from spawners, slimes, husk/stray/parched "
            + "surface spawns, drowned, phantoms, or other special-rule mobs";

    public enum Kind {
        /** Something needed to decide is missing: an unloaded chunk or an unreadable light value. */
        UNKNOWN,
        /** Not a standing surface at all (no floor to stand on, or no room for a body). */
        NOT_A_SURFACE,
        /** A real standing surface where vanilla would never spawn an ordinary hostile. */
        NOT_SPAWNABLE,
        /** Spawn-eligible geometry with block light above the limit: safe. */
        SAFE_LIT,
        /** Spawn-eligible geometry with block light at or below the limit: a mob can spawn here. */
        ELIGIBLE_DARK
    }

    public enum Reason {
        NONE,
        UNLOADED,
        LIGHT_UNREADABLE,
        LIGHT_UNSETTLED,
        NO_WALKABLE_FLOOR,
        NO_BODY_ROOM,
        FLOOR_NOT_SPAWNABLE,
        CELL_BLOCKED_FOR_SPAWN,
        SPAWN_BOX_COLLIDES
    }

    public record Verdict(Kind kind, Reason reason) {
    }

    private SpawnRules() {
    }

    /** True when a player body can stand with feet in {@code feet}: walkable floor, room for body and head. */
    public static boolean standable(SpawnCell floor, SpawnCell feet, SpawnCell head) {
        return floor.loaded() && feet.loaded() && head.loaded()
                && floor.supportsWalk() && feet.passableBody() && head.passableBody();
    }

    public static Verdict classify(SpawnCell floor, SpawnCell feet, SpawnCell head) {
        if (!floor.loaded() || !feet.loaded() || !head.loaded()) {
            return new Verdict(Kind.UNKNOWN, Reason.UNLOADED);
        }
        if (!floor.supportsWalk()) {
            return new Verdict(Kind.NOT_A_SURFACE, Reason.NO_WALKABLE_FLOOR);
        }
        // A cell vanilla's own checks accept (a ladder's cell, a carpeted cell) is a spawn spot even though a player
        // cannot walk through it freely, so the "no body room" pre-filter must never discard one.
        boolean vanillaAccepts = feet.emptyForSpawn() && head.emptyForSpawn() && feet.mobFits();
        if (!vanillaAccepts && (!feet.passableBody() || !head.passableBody())) {
            return new Verdict(Kind.NOT_A_SURFACE, Reason.NO_BODY_ROOM);
        }
        if (!floor.spawnFloor()) {
            return new Verdict(Kind.NOT_SPAWNABLE, Reason.FLOOR_NOT_SPAWNABLE);
        }
        if (!feet.emptyForSpawn() || !head.emptyForSpawn()) {
            return new Verdict(Kind.NOT_SPAWNABLE, Reason.CELL_BLOCKED_FOR_SPAWN);
        }
        if (!feet.mobFits()) {
            return new Verdict(Kind.NOT_SPAWNABLE, Reason.SPAWN_BOX_COLLIDES);
        }
        if (feet.blockLight() < 0) {
            return new Verdict(Kind.UNKNOWN, Reason.LIGHT_UNREADABLE);
        }
        return feet.blockLight() > MONSTER_BLOCK_LIGHT_LIMIT
                ? new Verdict(Kind.SAFE_LIT, Reason.NONE)
                : new Verdict(Kind.ELIGIBLE_DARK, Reason.NONE);
    }
}

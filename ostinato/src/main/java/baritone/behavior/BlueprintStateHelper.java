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

package baritone.behavior;

import baritone.utils.Clamp;

import baritone.api.schematic.AbstractSchematic;
import baritone.api.schematic.ISchematic;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.pathing.movement.MovementHelper;
import baritone.swarm.rts.BlockStateSpec;
import baritone.swarm.rts.BlueprintDependencies;
import baritone.swarm.rts.Blueprint;
import baritone.swarm.rts.BlueprintRepairSession;
import baritone.utils.BlockStateInterface;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Ostinato: Bridges pure {@link Blueprint} / {@link BlockStateSpec} definitions with Minecraft 26.3
 * {@link BlockState}s, ordinary placement face prediction, and feasible stand-position selection.
 */
public final class BlueprintStateHelper {

    private BlueprintStateHelper() {}

    public static Block lookupBlock(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        Optional<? extends Holder.Reference<Block>> h = BuiltInRegistries.BLOCK.get(Identifier.withDefaultNamespace(id));
        return h.map(Holder.Reference::value).orElse(null);
    }

    /** Client-visible world observation at {@code pos}; returns unloaded when chunk is not present. */
    public static BlueprintRepairSession.CellObservation observe(Level world, BlockPos pos) {
        // 26.3: Level.hasChunk is true for every chunk on a client, so ask the chunk source (a missing chunk reads as air)
        if (world == null || pos == null || !world.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return BlueprintRepairSession.CellObservation.unloaded();
        }
        return observeState(world.getBlockState(pos));
    }

    public static BlueprintRepairSession.CellObservation observeState(BlockState state) {
        if (state == null || state.isAir()) {
            return BlueprintRepairSession.CellObservation.air();
        }
        Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String id = "minecraft".equals(key.getNamespace()) ? key.getPath() : key.getPath();
        Map<String, String> props = new LinkedHashMap<>();
        for (Property<?> p : state.getProperties()) {
            props.put(p.getName(), valueName(state, p));
        }
        return BlueprintRepairSession.CellObservation.of(id, props);
    }

    /**
     * Validates a blueprint cell against Minecraft's live block-state registry.
     * Returns null if supported, or a human-readable unsupported reason if not.
     */
    public static String validateAgainstRegistry(Blueprint.Cell cell) {
        if (cell == null) {
            return "null cell";
        }
        Block block = lookupBlock(cell.block());
        if (block == null) {
            return "unknown block " + cell.block();
        }
        if (!cell.hasExplicitProperties()) {
            return null; // legacy name-only always supported
        }
        List<String> pureReasons = BlockStateSpec.unsupportedReasons(cell.block(), cell.properties());
        if (!pureReasons.isEmpty()) {
            return String.join("; ", pureReasons);
        }
        for (Map.Entry<String, String> e : cell.properties().entrySet()) {
            Property<?> prop = block.getStateDefinition().getProperty(e.getKey());
            if (prop == null) {
                return "block " + cell.block() + " has no property " + e.getKey();
            }
            if (prop.getValue(e.getValue()).isEmpty()) {
                return "invalid value " + e.getKey() + "=" + e.getValue() + " for " + cell.block();
            }
        }
        return null;
    }

    /** Registry id (path) of {@code block}. */
    public static String idOf(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).getPath();
    }

    /**
     * True for the families whose placed state depends on where the player stands and aims or on the neighbours, so
     * the exact vanilla {@code getStateForPlacement} is simulated instead of a hand-written prediction: doors,
     * trapdoors, fence gates, chests, barrels, furnaces, hoppers, droppers / dispensers, pistons, observers,
     * repeaters, comparators, levers and buttons.
     */
    public static boolean isSimulatedFamily(Block block) {
        if (block == null) {
            return false;
        }
        BlockStateSpec.Family f = BlockStateSpec.familyOf(idOf(block));
        if (f == null) {
            return false;
        }
        return switch (f) {
            case DOOR, TRAPDOOR, FENCE_GATE, CHEST, BARREL, FURNACE, HOPPER, DISPENSER, PISTON, OBSERVER,
                 REPEATER, COMPARATOR, LEVER, BUTTON -> true;
            default -> false;
        };
    }

    /** Applies explicit properties from {@code properties} onto {@code base}. */
    public static BlockState applyProperties(BlockState base, Map<String, String> properties) {
        if (base == null || properties == null || properties.isEmpty()) {
            return base;
        }
        BlockState state = base;
        Block block = base.getBlock();
        for (Map.Entry<String, String> e : properties.entrySet()) {
            Property<?> prop = block.getStateDefinition().getProperty(e.getKey());
            if (prop != null) {
                state = setPropertyValue(state, prop, e.getValue());
            }
        }
        return state;
    }

    /**
     * Builds a state-aware {@link ISchematic} for {@code bp}, optionally scoped to {@code scopeKeys}.
     * Unsupported cells are excluded so the builder never places or falsely completes them.
     * Legacy name-only cells preserve any existing orientation of the same block type.
     */
    public static ISchematic toSchematic(Blueprint bp, Set<Long> scopeKeys) {
        return toSchematic(bp, scopeKeys, Set.of());
    }

    /**
     * As {@link #toSchematic(Blueprint, Set)}; cells in {@code replaceKeys} are asked to be broken and placed again
     * even though their block looks right (double-chest halves that did not merge).
     */
    public static BlueprintSchematic toSchematic(Blueprint bp, Set<Long> scopeKeys, Set<Long> replaceKeys) {
        int[] o = bp.origin();
        if (o == null || bp.size() == 0) {
            return new BlueprintSchematic(0, 0, 0, new int[]{0, 0, 0}, new Blueprint.Cell[0][0][0], new Block[0][0][0], Set.of());
        }
        int sx = 1, sy = 1, sz = 1;
        for (Blueprint.Cell c : bp.cells()) {
            sx = Math.max(sx, c.x() - o[0] + 1);
            sy = Math.max(sy, c.y() - o[1] + 1);
            sz = Math.max(sz, c.z() - o[2] + 1);
        }
        Blueprint.Cell[][][] cells = new Blueprint.Cell[sx][sz][sy];
        Block[][][] blocks = new Block[sx][sz][sy];
        for (Blueprint.Cell c : bp.cells()) {
            long k = Blueprint.cellKey(c.x(), c.y(), c.z());
            if (scopeKeys != null && !scopeKeys.contains(k)) {
                continue;
            }
            include(bp, c, o, cells, blocks);
            // placing a lower door half places the upper one: the upper cell must be managed with it
            for (Blueprint.Cell comp : BlueprintDependencies.companions(bp, c)) {
                include(bp, comp, o, cells, blocks);
            }
        }
        return new BlueprintSchematic(sx, sy, sz, o, cells, blocks, replaceKeys == null ? Set.of() : replaceKeys);
    }

    private static void include(Blueprint bp, Blueprint.Cell c, int[] o, Blueprint.Cell[][][] cells, Block[][][] blocks) {
        if (validateAgainstRegistry(c) != null || !BlueprintRepairSession.cellProblems(bp, c).isEmpty()) {
            return; // never build unsupported explicit state cells
        }
        Block block = lookupBlock(c.block());
        if (block == null) {
            return;
        }
        int lx = c.x() - o[0];
        int ly = c.y() - o[1];
        int lz = c.z() - o[2];
        cells[lx][lz][ly] = c;
        blocks[lx][lz][ly] = block;
    }

    /**
     * True when holding {@code itemBlock} in inventory can be placed via ordinary clicks as {@code desired}.
     * Fixes inventory availability checks for logs, slabs, and stairs whose default placement state differs
     * from the desired axis/type/facing/half.
     */
    public static boolean canPlaceBlockItemAs(Block itemBlock, BlockState desired) {
        if (itemBlock == null || desired == null || itemBlock != desired.getBlock()) {
            return false;
        }
        if (itemBlock instanceof RotatedPillarBlock || desired.hasProperty(RotatedPillarBlock.AXIS)) {
            return true;
        }
        if (itemBlock instanceof SlabBlock) {
            return desired.hasProperty(SlabBlock.TYPE) && desired.getValue(SlabBlock.TYPE) != SlabType.DOUBLE
                    && (!desired.hasProperty(SlabBlock.WATERLOGGED) || !desired.getValue(SlabBlock.WATERLOGGED));
        }
        if (itemBlock instanceof StairBlock) {
            return !desired.hasProperty(StairBlock.WATERLOGGED) || !desired.getValue(StairBlock.WATERLOGGED);
        }
        BlockStateSpec.Family family = BlockStateSpec.familyOf(idOf(itemBlock));
        if (family != null && family != BlockStateSpec.Family.PILLAR) {
            // doors, chests, repeaters, walls...: the item places its own block; only a waterlogged cell is out of reach
            Property<?> wet = itemBlock.getStateDefinition().getProperty("waterlogged");
            return wet == null || !Boolean.TRUE.equals(desired.getValue(wet));
        }
        return false;
    }

    /**
     * Predicts the exact vanilla {@link BlockState} produced by ordinary placement of {@code block} when right-clicking
     * {@code clickedFace} at vertical hit fraction {@code hitFracY} while looking at {@code playerYaw}, without
     * mutating the player entity. Returns null for blocks outside this supported orientation set.
     */
    public static BlockState predictPlacementState(Block block, Direction clickedFace, double hitFracY, float playerYaw) {
        if (block == null || clickedFace == null) {
            return null;
        }
        BlockState def = block.defaultBlockState();
        if (block instanceof RotatedPillarBlock || def.hasProperty(RotatedPillarBlock.AXIS)) {
            return def.setValue(RotatedPillarBlock.AXIS, clickedFace.getAxis());
        }
        if (block instanceof SlabBlock) {
            SlabType type = (clickedFace == Direction.DOWN || (clickedFace != Direction.UP && hitFracY > 0.5))
                    ? SlabType.TOP
                    : SlabType.BOTTOM;
            BlockState s = def.setValue(SlabBlock.TYPE, type);
            if (s.hasProperty(SlabBlock.WATERLOGGED)) {
                s = s.setValue(SlabBlock.WATERLOGGED, false);
            }
            return s;
        }
        if (block instanceof StairBlock) {
            Direction facing = horizontalFacingFromYaw(playerYaw);
            Half half = (clickedFace == Direction.DOWN || (clickedFace != Direction.UP && hitFracY > 0.5))
                    ? Half.TOP
                    : Half.BOTTOM;
            BlockState s = def.setValue(StairBlock.FACING, facing).setValue(StairBlock.HALF, half);
            if (s.hasProperty(StairBlock.WATERLOGGED)) {
                s = s.setValue(StairBlock.WATERLOGGED, false);
            }
            return s;
        }
        return null;
    }

    /** Exact vanilla horizontal facing derived from a player yaw (in degrees). */
    public static Direction horizontalFacingFromYaw(float yaw) {
        return Direction.fromYRot(yaw);
    }

    /**
     * Pure yaw-margin check (degrees away from the 45-degree diagonal boundary) so stair placements pick stands
     * that will not flip facing under tiny aim jitter.
     */
    public static double facingYawMarginDegrees(float yaw, Direction targetFacing) {
        if (targetFacing == null || !targetFacing.getAxis().isHorizontal()) {
            return 0.0;
        }
        float centerYaw = targetFacing.toYRot();
        double diff = Math.abs(Mth.wrapDegrees(yaw - centerYaw));
        return 45.0 - diff;
    }

    /** True when {@code desired} needs orientation-aware face/stand selection beyond generic adjacent placement. */
    public static boolean needsOrientedStand(BlockState desired) {
        if (desired == null) {
            return false;
        }
        Block b = desired.getBlock();
        if (b instanceof StairBlock) {
            return true;
        }
        if (b instanceof SlabBlock && desired.hasProperty(SlabBlock.TYPE)
                && desired.getValue(SlabBlock.TYPE) == SlabType.TOP) {
            return true;
        }
        if ((b instanceof RotatedPillarBlock || desired.hasProperty(RotatedPillarBlock.AXIS))
                && desired.hasProperty(RotatedPillarBlock.AXIS)
                && desired.getValue(RotatedPillarBlock.AXIS) != Direction.Axis.Y) {
            return true;
        }
        return false;
    }

    /**
     * Computes feasible walkable stand positions around {@code targetPos} from which an ordinary click on an existing
     * support face will produce {@code desired}'s required orientation (log axis, slab top/bottom, stair facing+half).
     */
    public static List<BlockPos> feasibleOrientationStands(IPlayerContext ctx, BlockStateInterface bsi,
                                                           BlockPos targetPos, BlockState desired) {
        return feasibleOrientationStands(ctx, bsi, targetPos, desired, null);
    }

    /**
     * As above; for the simulated families (doors, chests, repeaters, pistons...) {@code simulated} tells whether a
     * state an ordinary click would produce satisfies the cell, and every candidate click is judged by simulating the
     * exact vanilla placement from that stand's eye.
     */
    public static List<BlockPos> feasibleOrientationStands(IPlayerContext ctx, BlockStateInterface bsi,
                                                           BlockPos targetPos, BlockState desired,
                                                           Predicate<BlockState> simulated) {
        boolean sim = simulated != null && desired != null && isSimulatedFamily(desired.getBlock());
        if (ctx == null || bsi == null || targetPos == null || !(needsOrientedStand(desired) || sim)) {
            return List.of();
        }
        Block block = desired.getBlock();
        double reach = ctx.playerController().getBlockReachDistance();
        double maxDistSqr = (reach - 0.15) * (reach - 0.15);
        double eyeH = ctx.entity().getEyeHeight(Pose.CROUCHING);

        // Collect all currently solid support faces and candidate click points that can produce `desired`.
        record ClickCandidate(BlockPos support, Direction clickedFace, Vec3 point, double hitFracY) {}
        List<ClickCandidate> candidates = new ArrayList<>();
        for (Direction against : Direction.values()) {
            BlockPos supportPos = targetPos.relative(against);
            BlockState supportState = bsi.get0(supportPos);
            if (MovementHelper.isReplaceable(supportPos.getX(), supportPos.getY(), supportPos.getZ(), supportState, bsi)) {
                continue;
            }
            VoxelShape shape = supportState.getShape(ctx.world(), supportPos);
            if (shape.isEmpty()) {
                continue;
            }
            Direction clickedFace = against.getOpposite();
            if (!faceCanProduce(block, desired, clickedFace)) {
                continue;
            }
            AABB aabb = shape.bounds();
            for (double[] mult : clickMultipliersFor(against)) {
                double px = supportPos.getX() + aabb.minX * mult[0] + aabb.maxX * (1.0 - mult[0]);
                double py = supportPos.getY() + aabb.minY * mult[1] + aabb.maxY * (1.0 - mult[1]);
                double pz = supportPos.getZ() + aabb.minZ * mult[2] + aabb.maxZ * (1.0 - mult[2]);
                double hitFracY = py - targetPos.getY();
                if (!faceAndHitCanProduce(block, desired, clickedFace, hitFracY)) {
                    continue;
                }
                candidates.add(new ClickCandidate(supportPos, clickedFace, new Vec3(px, py, pz), hitFracY));
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        List<BlockPos> clearStands = new ArrayList<>();
        List<BlockPos> adjacentStands = new ArrayList<>();
        Direction wantFacing = (block instanceof StairBlock && desired.hasProperty(StairBlock.FACING))
                ? desired.getValue(StairBlock.FACING) : null;
        BlockPos currentFeet = ctx.playerFeet();
        boolean bodyIntersectsTarget = !desired.getCollisionShape(ctx.world(), targetPos).isEmpty()
                && !ctx.world().isUnobstructed(null, desired.getCollisionShape(ctx.world(), targetPos)
                .move(targetPos.getX(), targetPos.getY(), targetPos.getZ()));
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue; // never stand inside the target cell
                    }
                    int sx = targetPos.getX() + dx;
                    int sy = targetPos.getY() + dy;
                    int sz = targetPos.getZ() + dz;
                    if (sx == targetPos.getX() && sz == targetPos.getZ() && sy == targetPos.getY() - 1) {
                        continue; // head would intersect target
                    }
                    if (bodyIntersectsTarget && currentFeet != null
                            && sx == currentFeet.getX() && sy == currentFeet.getY() && sz == currentFeet.getZ()) {
                        continue; // current stand overlaps target hitbox: force stepping out
                    }
                    if (!MovementHelper.canWalkOn(bsi, sx, sy - 1, sz)) {
                        continue;
                    }
                    if (!MovementHelper.canWalkThrough(bsi, sx, sy, sz)
                            || !MovementHelper.canWalkThrough(bsi, sx, sy + 1, sz)) {
                        continue;
                    }
                    BlockPos floorPos = new BlockPos(sx, sy - 1, sz);
                    VoxelShape floorShape = bsi.get0(floorPos).getCollisionShape(ctx.world(), floorPos);
                    double floorTop = floorShape.isEmpty() ? sy : (sy - 1) + floorShape.max(Direction.Axis.Y);
                    Vec3 eye = new Vec3(sx + 0.5, floorTop + eyeH, sz + 0.5);
                    boolean ok = false;
                    for (ClickCandidate cand : candidates) {
                        if (eye.distanceToSqr(cand.point) > maxDistSqr) {
                            continue;
                        }
                        // Face must point toward the player's eye (front-facing).
                        double dot = (eye.x - cand.point.x) * cand.clickedFace.getStepX()
                                + (eye.y - cand.point.y) * cand.clickedFace.getStepY()
                                + (eye.z - cand.point.z) * cand.clickedFace.getStepZ();
                        if (dot <= 0.05) {
                            continue;
                        }
                        if (wantFacing != null) {
                            Rotation rot = RotationUtils.calcRotationFromVec3d(eye, cand.point, new Rotation(0, 0));
                            if (horizontalFacingFromYaw(rot.getYaw()) != wantFacing) {
                                continue;
                            }
                            if (facingYawMarginDegrees(rot.getYaw(), wantFacing) < 4.0) {
                                continue;
                            }
                        }
                        // Verify unobstructed vanilla raytrace from this stand's eye to the exact support face!
                        Vec3 rayDir = cand.point.subtract(eye);
                        double len = rayDir.length();
                        if (len < 1e-4) {
                            continue;
                        }
                        Vec3 rayEnd = eye.add(rayDir.scale(Math.min(reach, len + 0.25) / len));
                        BlockHitResult hit = ctx.world().clip(new ClipContext(
                                eye, rayEnd, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, ctx.entity()));
                        if (hit.getType() != HitResult.Type.BLOCK
                                || !hit.getBlockPos().equals(cand.support)
                                || hit.getDirection() != cand.clickedFace) {
                            continue;
                        }
                        // For slabs/stairs, confirm the actual clipped hit Y stays on the required half.
                        double clippedFracY = hit.getLocation().y - targetPos.getY();
                        if (!faceAndHitCanProduce(block, desired, cand.clickedFace, clippedFracY)) {
                            continue;
                        }
                        if (sim) {
                            Rotation aim = RotationUtils.calcRotationFromVec3d(eye, cand.point, new Rotation(0, 0));
                            // the state must hold with the aim a few degrees off, or a stand on a facing boundary flips
                            boolean robust = true;
                            for (float[] d : new float[][]{{0, 0}, {4, 0}, {-4, 0}, {0, 4}, {0, -4}}) {
                                BlockState got = simulatePlacement(ctx.world(), ctx.player(), block, hit,
                                        aim.getYaw() + d[0], Clamp.clamp(aim.getPitch() + d[1], -90f, 90f), true);
                                if (got == null || !simulated.test(got)) {
                                    robust = false;
                                    break;
                                }
                            }
                            if (!robust) {
                                continue;
                            }
                        }
                        ok = true;
                        break;
                    }
                    if (ok) {
                        BlockPos pos = new BlockPos(sx, sy, sz);
                        // Prefer stands >=2 horizontal blocks away (or different Y) so the player hitbox
                        // never clips into the target cell edge upon arrival.
                        if (Math.abs(dx) >= 2 || Math.abs(dz) >= 2 || dy != 0) {
                            clearStands.add(pos);
                        } else {
                            adjacentStands.add(pos);
                        }
                    }
                }
            }
        }
        return clearStands.isEmpty() ? adjacentStands : clearStands;
    }

    private static boolean faceCanProduce(Block block, BlockState desired, Direction clickedFace) {
        if (block instanceof RotatedPillarBlock || desired.hasProperty(RotatedPillarBlock.AXIS)) {
            return clickedFace.getAxis() == desired.getValue(RotatedPillarBlock.AXIS);
        }
        if (block instanceof SlabBlock && desired.hasProperty(SlabBlock.TYPE)) {
            SlabType want = desired.getValue(SlabBlock.TYPE);
            if (want == SlabType.TOP) {
                return clickedFace != Direction.UP;
            }
            if (want == SlabType.BOTTOM) {
                return clickedFace != Direction.DOWN;
            }
            return false;
        }
        if (block instanceof StairBlock && desired.hasProperty(StairBlock.HALF)) {
            Half want = desired.getValue(StairBlock.HALF);
            if (want == Half.TOP) {
                return clickedFace != Direction.UP;
            }
            return clickedFace != Direction.DOWN;
        }
        return true;
    }

    private static boolean faceAndHitCanProduce(Block block, BlockState desired, Direction clickedFace, double hitFracY) {
        if (block instanceof SlabBlock && desired.hasProperty(SlabBlock.TYPE)) {
            SlabType want = desired.getValue(SlabBlock.TYPE);
            SlabType got = (clickedFace == Direction.DOWN || (clickedFace != Direction.UP && hitFracY > 0.5))
                    ? SlabType.TOP : SlabType.BOTTOM;
            return got == want;
        }
        if (block instanceof StairBlock && desired.hasProperty(StairBlock.HALF)) {
            Half want = desired.getValue(StairBlock.HALF);
            Half got = (clickedFace == Direction.DOWN || (clickedFace != Direction.UP && hitFracY > 0.5))
                    ? Half.TOP : Half.BOTTOM;
            return got == want;
        }
        return faceCanProduce(block, desired, clickedFace);
    }

    private static double[][] clickMultipliersFor(Direction against) {
        return switch (against) {
            case UP -> new double[][]{{0.5, 1, 0.5}, {0.1, 1, 0.5}, {0.9, 1, 0.5}, {0.5, 1, 0.1}, {0.5, 1, 0.9}};
            case DOWN -> new double[][]{{0.5, 0, 0.5}, {0.1, 0, 0.5}, {0.9, 0, 0.5}, {0.5, 0, 0.1}, {0.5, 0, 0.9}};
            case NORTH, SOUTH, EAST, WEST -> {
                double x = against.getStepX() == 0 ? 0.5 : (1 + against.getStepX()) / 2.0;
                double z = against.getStepZ() == 0 ? 0.5 : (1 + against.getStepZ()) / 2.0;
                yield new double[][]{{x, 0.25, z}, {x, 0.75, z}};
            }
        };
    }

    private static <T extends Comparable<T>> BlockState setPropertyValue(BlockState state, Property<T> prop, String val) {
        Optional<T> parsed = prop.getValue(val);
        return parsed.map(t -> state.setValue(prop, t)).orElse(state);
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, Property<T> prop) {
        return prop.getName(state.getValue(prop));
    }

    /** State-aware schematic backed by {@link Blueprint.Cell} entries (air omitted, legacy name-only preserved). */
    /**
     * Ostinato: a schematic that wants exactly {@code cells} to be air and has no opinion about anything else, so
     * the builder takes down scaffolding without touching its neighbours. Lowest corner in {@code originOut}.
     */
    public static ISchematic clearSchematic(List<int[]> cells, int[] originOut) {
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
        for (int[] c : cells) {
            x0 = Math.min(x0, c[0]); y0 = Math.min(y0, c[1]); z0 = Math.min(z0, c[2]);
            x1 = Math.max(x1, c[0]); y1 = Math.max(y1, c[1]); z1 = Math.max(z1, c[2]);
        }
        originOut[0] = x0; originOut[1] = y0; originOut[2] = z0;
        boolean[][][] mark = new boolean[x1 - x0 + 1][z1 - z0 + 1][y1 - y0 + 1];
        for (int[] c : cells) {
            mark[c[0] - x0][c[2] - z0][c[1] - y0] = true;
        }
        return new ClearSchematic(x1 - x0 + 1, y1 - y0 + 1, z1 - z0 + 1, mark);
    }

    static final class ClearSchematic extends AbstractSchematic {
        private final boolean[][][] mark;

        ClearSchematic(int sx, int sy, int sz, boolean[][][] mark) {
            super(sx, sy, sz);
            this.mark = mark;
        }

        @Override
        public boolean inSchematic(int x, int y, int z, BlockState currentState) {
            return super.inSchematic(x, y, z, currentState) && mark[x][z][y];
        }

        @Override
        public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
            return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        }
    }

    /**
     * The schematic a live blueprint build runs on. Only PLACEMENT properties a cell states are enforced on the
     * builder; adjustable, neighbour-derived and runtime properties are taken from whatever is there so the builder
     * never breaks a block over a repeater delay, a stair shape or a lit furnace.
     */
    public static final class BlueprintSchematic extends AbstractSchematic {
        private final int[] origin;
        private final Blueprint.Cell[][][] cells;
        private final Block[][][] blocks;
        private final Set<Long> replaceKeys;

        BlueprintSchematic(int sx, int sy, int sz, int[] origin, Blueprint.Cell[][][] cells, Block[][][] blocks,
                           Set<Long> replaceKeys) {
            super(sx, sy, sz);
            this.origin = origin;
            this.cells = cells;
            this.blocks = blocks;
            this.replaceKeys = replaceKeys;
        }

        @Override
        public boolean inSchematic(int x, int y, int z, BlockState currentState) {
            if (!super.inSchematic(x, y, z, currentState)) {
                return false;
            }
            return cells[x][z][y] != null && blocks[x][z][y] != null;
        }

        /** The blueprint cell at schematic-local coordinates, or null. */
        public Blueprint.Cell cellAt(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= widthX() || y >= heightY() || z >= lengthZ()) {
                return null;
            }
            return cells[x][z][y];
        }

        /** The blueprint cell at world position {@code pos}, or null. */
        public Blueprint.Cell cellAtWorld(BlockPos pos) {
            return cellAt(pos.getX() - origin[0], pos.getY() - origin[1], pos.getZ() - origin[2]);
        }

        @Override
        public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
            Blueprint.Cell cell = cells[x][z][y];
            Block block = blocks[x][z][y];
            if (cell == null || block == null) {
                return current;
            }
            if (!cell.hasExplicitProperties()) {
                // Legacy name-only cell: any state of the right block type matches!
                if (current != null && current.getBlock() == block) {
                    return current;
                }
                return block.defaultBlockState();
            }
            if (BlockStateSpec.isDoorUpper(cell.block(), cell.properties())) {
                // the upper half comes with the lower half: leave air or the right half alone, clear anything else
                if (current == null || current.isAir()
                        || (current.getBlock() == block && "upper".equals(valueOf(current, "half")))) {
                    return current == null ? block.defaultBlockState() : current;
                }
                return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }
            BlockState base = (current != null && current.getBlock() == block) ? current : block.defaultBlockState();
            BlockState out = base;
            for (Map.Entry<String, String> e : cell.properties().entrySet()) {
                if (BlockStateSpec.kindOf(cell.block(), e.getKey()) != BlockStateSpec.PropKind.PLACEMENT) {
                    continue; // adjusted, derived or runtime: tolerated as found
                }
                Property<?> prop = block.getStateDefinition().getProperty(e.getKey());
                if (prop != null) {
                    out = setPropertyValue(out, prop, e.getValue());
                }
            }
            if (replaceKeys.contains(Blueprint.cellKey(cell.x(), cell.y(), cell.z()))) {
                out = differentDerived(out, cell);
            }
            return out;
        }

        /** A state that differs from {@code state} in a tolerated (derived) property, so the builder breaks the block. */
        private static BlockState differentDerived(BlockState state, Blueprint.Cell cell) {
            for (String name : BlockStateSpec.propsOfKind(cell.block(), cell.properties(), BlockStateSpec.PropKind.DERIVED).keySet()) {
                Property<?> prop = state.getBlock().getStateDefinition().getProperty(name);
                if (prop == null) {
                    continue;
                }
                BlockState other = otherValue(state, prop);
                if (other != null) {
                    return other;
                }
            }
            return state;
        }

        /**
         * True when {@code predicted} (the state an ordinary click would produce) satisfies the cell at
         * {@code worldPos}: the right block, every placement property the cell states, and, for the second half of a
         * double chest, the merged {@code type} the cell asks for.
         */
        public boolean placementValid(BlockState predicted, BlockState desired, BlockPos worldPos, BlockGetter world) {
            if (predicted == null || desired == null || predicted.getBlock() != desired.getBlock()) {
                return false;
            }
            Blueprint.Cell cell = cellAtWorld(worldPos);
            if (cell == null) {
                return predicted.equals(desired);
            }
            if (!cell.hasExplicitProperties()) {
                return true; // legacy: any state of the block
            }
            for (Map.Entry<String, String> e : cell.properties().entrySet()) {
                if (BlockStateSpec.kindOf(cell.block(), e.getKey()) != BlockStateSpec.PropKind.PLACEMENT) {
                    continue;
                }
                if (!e.getValue().equals(valueOf(predicted, e.getKey()))) {
                    return false;
                }
            }
            String wantType = cell.properties().get("type");
            int[] partner = BlockStateSpec.chestPartnerOffset(cell.block(), cell.properties());
            if (partner != null && wantType != null && world != null) {
                BlockState other = world.getBlockState(worldPos.offset(partner[0], partner[1], partner[2]));
                if (other.getBlock() == predicted.getBlock()
                        && cell.properties().get("facing").equals(valueOf(other, "facing"))
                        && "single".equals(valueOf(other, "type"))) {
                    // the first half already stands: this click must merge into it
                    return wantType.equals(valueOf(predicted, "type"));
                }
            }
            return true;
        }

        /** {@link #placementValid} as a predicate for one target cell (the stand search tests many predicted states). */
        public Predicate<BlockState> placementTest(BlockState desired, BlockPos worldPos, BlockGetter world) {
            return predicted -> placementValid(predicted, desired, worldPos, world);
        }
    }

    /** Value name of the property called {@code name} on {@code state}, or null when it has none. */
    public static String valueOf(BlockState state, String name) {
        Property<?> p = state.getBlock().getStateDefinition().getProperty(name);
        return p == null ? null : valueName(state, p);
    }

    private static <T extends Comparable<T>> BlockState otherValue(BlockState state, Property<T> prop) {
        T now = state.getValue(prop);
        for (T v : prop.getPossibleValues()) {
            if (!v.equals(now)) {
                return state.setValue(prop, v);
            }
        }
        return null;
    }

    // ---- exact placement simulation ----------------------------------------------------------------------------

    /**
     * Vanilla {@code Block.getStateForPlacement} for an ordinary click, at an arbitrary look and sneak state and without
     * touching the live player: the look-dependent queries of {@link BlockPlaceContext} are answered from
     * {@code yaw}/{@code pitch}/{@code sneaking}. Returns null when the block cannot be placed there.
     */
    public static BlockState simulatePlacement(Level level, Player player, Block block, BlockHitResult hit,
                                               float yaw, float pitch, boolean sneaking) {
        if (level == null || block == null || hit == null) {
            return null;
        }
        ItemStack stack = new ItemStack(block.asItem());
        SimPlaceContext sim = new SimPlaceContext(level, player, stack, hit, yaw, pitch, sneaking);
        if (!sim.canPlace()) {
            return null;
        }
        return block.getStateForPlacement(sim);
    }

    /** {@code Direction.orderedByNearest} for a look given as yaw and pitch (degrees). */
    public static Direction[] orderedByNearest(float yaw, float pitch) {
        float pitchRad = pitch * ((float) Math.PI / 180F);
        float yawRad = -yaw * ((float) Math.PI / 180F);
        float sinP = Mth.sin((double) pitchRad);
        float cosP = Mth.cos((double) pitchRad);
        float sinY = Mth.sin((double) yawRad);
        float cosY = Mth.cos((double) yawRad);
        boolean east = sinY > 0.0F;
        boolean up = sinP < 0.0F;
        boolean south = cosY > 0.0F;
        float ax = east ? sinY : -sinY;
        float ay = up ? -sinP : sinP;
        float az = south ? cosY : -cosY;
        float bx = ax * cosP;
        float bz = az * cosP;
        Direction dx = east ? Direction.EAST : Direction.WEST;
        Direction dy = up ? Direction.UP : Direction.DOWN;
        Direction dz = south ? Direction.SOUTH : Direction.NORTH;
        if (ax > az) {
            if (ay > bx) {
                return lookArray(dy, dx, dz);
            }
            return bz > ay ? lookArray(dx, dz, dy) : lookArray(dx, dy, dz);
        }
        if (ay > bz) {
            return lookArray(dy, dz, dx);
        }
        return bx > ay ? lookArray(dz, dx, dy) : lookArray(dz, dy, dx);
    }

    private static Direction[] lookArray(Direction a, Direction b, Direction c) {
        return new Direction[]{a, b, c, c.getOpposite(), b.getOpposite(), a.getOpposite()};
    }

    private static final class SimPlaceContext extends BlockPlaceContext {
        private final float yaw;
        private final float pitch;
        private final boolean sneaking;

        SimPlaceContext(Level level, Player player, ItemStack stack, BlockHitResult hit, float yaw, float pitch,
                        boolean sneaking) {
            super(level, player, InteractionHand.MAIN_HAND, stack, hit);
            this.yaw = yaw;
            this.pitch = pitch;
            this.sneaking = sneaking;
        }

        @Override
        public Direction getHorizontalDirection() {
            return Direction.fromYRot(yaw);
        }

        @Override
        public boolean isSecondaryUseActive() {
            return sneaking;
        }

        @Override
        public float getRotation() {
            return yaw;
        }

        @Override
        public Direction getNearestLookingDirection() {
            return orderedByNearest(yaw, pitch)[0];
        }

        @Override
        public Direction getNearestLookingVerticalDirection() {
            return pitch < 0.0F ? Direction.UP : Direction.DOWN;
        }

        @Override
        public Direction[] getNearestLookingDirections() {
            Direction[] order = orderedByNearest(yaw, pitch);
            if (this.replaceClicked) {
                return order;
            }
            Direction clicked = getClickedFace();
            int i = 0;
            while (i < order.length && order[i] != clicked.getOpposite()) {
                i++;
            }
            if (i > 0 && i < order.length) {
                System.arraycopy(order, 0, order, 1, i);
                order[0] = clicked.getOpposite();
            }
            return order;
        }
    }
}

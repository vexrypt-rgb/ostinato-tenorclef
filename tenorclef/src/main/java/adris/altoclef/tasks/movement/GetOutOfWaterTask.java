package adris.altoclef.tasks.movement;

import adris.altoclef.util.baritone.BaritoneQueries;
import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.helpers.StorageHelper;
import adris.altoclef.util.time.TimerGame;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.pathing.goals.GoalXZ;
import baritone.api.utils.input.Input;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.util.math.BlockPos;

/**
 * Escape water to dry footing. Critical: {@link #isEqual} must treat all
 * instances as equal so parents that return {@code new GetOutOfWaterTask()}
 * every tick do not forceCancel pathing (S102 spd≈0 thrash / water-bob stall).
 */
public class GetOutOfWaterTask extends CustomBaritoneGoalTask {

    private boolean startedShimmying = false;
    private final TimerGame shimmyTaskTimer = new TimerGame(5);
    private BlockPos shoreTarget = null;
    private long noPathSwimSinceMs = 0L;

    @Override
    protected void onStart() {
        // Intentionally do not call super.onStart() forceCancel here via a no-op
        // override of cancel — CustomBaritoneGoalTask.onStart cancels pathing.
        // With isEqual fixed, onStart runs once per escape attempt, which is correct.
        adris.altoclef.util.WaterEscapeTrace.event("escape task start");
        super.onStart();
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();

        // Always hold JUMP while eyes are underwater or air is below full so the bot floats at the surface
        // WITHOUT cancelling its own EscapeFromWaterGoal A* path 4x/sec! Only force-cancel on critical air (<60).
        boolean eyesUnder = mod.getPlayer().isSubmergedInWater();
        int air = mod.getPlayer().getAir();
        if (eyesUnder || air < mod.getPlayer().getMaxAir()) {
            mod.getInputControls().hold(Input.JUMP);
        }
        if (eyesUnder && air < 60) {
            mod.getClientBaritone().getPathingBehavior().forceCancel();
            mod.getClientBaritone().getCustomGoalProcess().onLostControl();
            return null;
        }

        // Open-ocean fallback: if Baritone has no path while floating in water for >2.5s, swim straight toward
        // the nearest dry shoreline (or back toward spawn) instead of bobbing motionless in place forever.
        boolean inWater = mod.getPlayer().isTouchingWater();
        boolean pathing = mod.getClientBaritone().getPathingBehavior().isPathing();
        if (inWater && !pathing) {
            long now = System.currentTimeMillis();
            if (noPathSwimSinceMs == 0L) {
                noPathSwimSinceMs = now;
            } else if (now - noPathSwimSinceMs >= 2500L) {
                if (shoreTarget == null || Math.hypot(mod.getPlayer().getX() - shoreTarget.getX(), mod.getPlayer().getZ() - shoreTarget.getZ()) <= 3.0) {
                    shoreTarget = findNearestDryShore(mod);
                }
                BlockPos swimTarget = shoreTarget != null ? shoreTarget : new BlockPos(0, 64, 0);
                LookHelper.lookAt(mod, swimTarget);
                mod.getInputControls().hold(Input.MOVE_FORWARD);
                mod.getInputControls().hold(Input.JUMP);
            }
        } else {
            noPathSwimSinceMs = 0L;
        }

        // get on the surface while swimming toward dry footing
        if (air < mod.getPlayer().getMaxAir() || eyesUnder) {
            return super.onTick();
        }

        BlockPos stepPos = mod.getPlayer().getSteppingPos();
        boolean hasBlockBelow = false;
        for (int i = 0; i < 3; i++) {
            if (mod.getWorld().getBlockState(stepPos.down(i)).getBlock() != Blocks.WATER) {
                hasBlockBelow = true;
            }
        }
        boolean hasAirAbove = mod.getWorld().getBlockState(mod.getPlayer().getBlockPos().up(2)).getBlock().equals(Blocks.AIR);

        if (hasAirAbove && hasBlockBelow && StorageHelper.getNumberOfThrowawayBlocks(mod) > 0) {
            mod.getInputControls().tryPress(Input.JUMP);
            if (mod.getPlayer().isOnGround()) {

                if (!startedShimmying) {
                    startedShimmying = true;
                    shimmyTaskTimer.reset();
                }
                return new SafeRandomShimmyTask();
            }

            mod.getSlotHandler().forceEquipItem(mod.getClientBaritoneSettings().acceptableThrowawayItems.value.toArray(new Item[0]));
            LookHelper.lookAt(mod, stepPos.down());
            mod.getInputControls().tryPress(Input.CLICK_RIGHT);
        }

        return super.onTick();
    }

    @Override
    protected void onStop(Task interruptTask) {
        adris.altoclef.util.WaterEscapeTrace.event("escape task stop finished=" + isFinished() + " interrupt="
                + (interruptTask == null ? "-" : interruptTask.getClass().getSimpleName()));
        super.onStop(interruptTask);
    }

    @Override
    protected Goal newGoal(AltoClef mod) {
        shoreTarget = findNearestDryShore(mod);
        if (shoreTarget != null) {
            return new GoalNear(shoreTarget, 1);
        }
        // Open ocean (>96 blocks from loaded dry shore): head back toward world center (0, 0)
        int px = mod.getPlayer() != null ? mod.getPlayer().getBlockX() : 0;
        int pz = mod.getPlayer() != null ? mod.getPlayer().getBlockZ() : 0;
        double len = Math.hypot(px, pz);
        if (len > 32.0) {
            int gx = px - (int) Math.round((px / len) * 64.0);
            int gz = pz - (int) Math.round((pz / len) * 64.0);
            shoreTarget = new BlockPos(gx, 64, gz);
            return new GoalXZ(gx, gz);
        }
        return new EscapeFromWaterGoal();
    }

    private static BlockPos findNearestDryShore(AltoClef mod) {
        if (mod == null || mod.getPlayer() == null || mod.getWorld() == null) return null;
        int ox = mod.getPlayer().getBlockX();
        int oy = mod.getPlayer().getBlockY();
        int oz = mod.getPlayer().getBlockZ();
        // Support BOTH surface oceans (y~62) AND underground cave aquifers (y=-50..55)!
        int minY = Math.max(-58, oy - 2);
        int maxY = Math.min(120, oy + 12);
        for (int r = 4; r <= 96; r += 4) {
            int steps = Math.max(12, Math.min(32, r));
            for (int i = 0; i < steps; i++) {
                double ang = (2.0 * Math.PI * i) / steps;
                int tx = ox + (int) Math.round(Math.cos(ang) * r);
                int tz = oz + (int) Math.round(Math.sin(ang) * r);
                BlockPos probe = new BlockPos(tx, 64, tz);
                if (!mod.getChunkTracker().isChunkLoaded(probe)) continue;
                for (int y = minY; y <= maxY; y++) {
                    BlockPos floor = new BlockPos(tx, y - 1, tz);
                    BlockPos feet = new BlockPos(tx, y, tz);
                    BlockPos head = new BlockPos(tx, y + 1, tz);
                    if (WorldHelper.isSolidBlock(floor)
                            && !EscapeFromWaterGoal.isWater(tx, y - 1, tz)
                            && !EscapeFromWaterGoal.isWater(tx, y, tz)
                            && !EscapeFromWaterGoal.isWater(tx, y + 1, tz)
                            && !WorldHelper.isSolidBlock(feet)
                            && !WorldHelper.isSolidBlock(head)) {
                        return feet;
                    }
                }
            }
        }
        return null;
    }

    @Override
    protected boolean isEqual(Task other) {
        // MUST be true for any GetOutOfWaterTask. Returning false caused
        // CollectWaterBucket / T2Solve S102 to restart this task every tick,
        // force-cancelling Baritone so spd stayed ≈0 while bobbing.
        return other instanceof GetOutOfWaterTask;
    }

    @Override
    protected String toDebugString() {
        return "get out of water";
    }

    /**
     * S183 — the escape must not end while the bot is merely BOBBING.
     *
     * <p>The original test was {@code !isTouchingWater() && isOnGround()}, sampled once. A bot
     * bobbing in water clears the surface for a tick at a time, so that instantaneous sample
     * reports "escaped" on every bob — while the bot is still standing in the water. The
     * parent then resumes, the bot sinks, and S102 rebuilds the escape. Run AD/AE:
     * {@code S102 escape water spd=0.000} at one fixed position for 40+ seconds.
     *
     * <p>Require the dry state to HOLD. Measured by wall clock rather than a tick counter so
     * the check is idempotent — {@code isFinished()} is polled more than once per tick by the
     * task chain, and a counter would advance 2–3× faster than real time (the same trap
     * documented on {@code HolePillar.risenEnough}).
     */
    private long drySinceMs;

    /** How long the bot must be continuously dry-and-grounded before the escape counts. */
    private static final long DRY_CONFIRM_MS = 750L;

    @Override
    public boolean isFinished() {
        AltoClef mod = AltoClef.getInstance();
        if (mod.getPlayer() == null) return true;
        boolean dry = !mod.getPlayer().isTouchingWater() && mod.getPlayer().isOnGround();
        if (!dry) {
            drySinceMs = 0;
            return false;
        }
        long now = System.currentTimeMillis();
        if (drySinceMs == 0) drySinceMs = now;
        long dryFor = now - drySinceMs;
        if (dryFor < DRY_CONFIRM_MS) return false;
        // Observable: a fix with no log line is an unvalidatable fix. This fires ONCE per
        // escape (the task is then finished), so it cannot flood.
        Debug.logMessage("TESRUN2 S183 water escape confirmed dry for " + dryFor
                + "ms at " + mod.getPlayer().getBlockX() + ","
                + mod.getPlayer().getBlockY() + "," + mod.getPlayer().getBlockZ());
        drySinceMs = 0;
        return true;
    }

    private static class EscapeFromWaterGoal implements Goal {

        private static boolean isWater(int x, int y, int z) {
            var w = adris.altoclef.headless.BotClientBridge.world();
            if (w == null) return false;
            return BaritoneQueries.get().isWater(w.getBlockState(new BlockPos(x, y, z)));
        }

        private static boolean isWaterAdjacent(int x, int y, int z) {
            return isWater(x + 1, y, z) || isWater(x - 1, y, z) || isWater(x, y, z + 1) || isWater(x, y, z - 1)
                    || isWater(x + 1, y, z - 1) || isWater(x + 1, y, z + 1) || isWater(x - 1, y, z - 1)
                    || isWater(x - 1, y, z + 1);
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return !isWater(x, y, z) && !isWaterAdjacent(x, y, z);
        }

        @Override
        public double heuristic(int x, int y, int z) {
            // Prefer dry land; mild penalty for water-adjacent so we step inland.
            // (Previously flat water=1 gave almost no escape gradient.)
            if (isWater(x, y, z)) {
                return 8;
            } else if (isWaterAdjacent(x, y, z)) {
                return 2;
            }
            return 0;
        }
    }
}

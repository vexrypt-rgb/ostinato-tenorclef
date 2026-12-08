package adris.altoclef.tasks.construction.compound;

import adris.altoclef.multiversion.blockpos.BlockPosVer;
import adris.altoclef.multiversion.ScreenVer;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.tasks.InteractWithBlockTask;
import adris.altoclef.tasks.construction.ClearLiquidTask;
import adris.altoclef.tasks.construction.DestroyBlockTask;
import adris.altoclef.tasks.construction.PlaceObsidianBucketTask;
import adris.altoclef.tasks.movement.GetWithinRangeOfBlockTask;
import adris.altoclef.tasks.movement.PickupDroppedItemTask;
import adris.altoclef.tasks.movement.TimeoutWanderTask;
import adris.altoclef.tasks.speedrun.beatgame.BeatMinecraftTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.ItemTarget;
import adris.altoclef.util.helpers.StorageHelper;
import adris.altoclef.tasks.speedrun.testrun2.T2Codes;
import adris.altoclef.util.helpers.WorldHelper;
import adris.altoclef.util.progresscheck.MovementProgressChecker;
import adris.altoclef.util.time.TimerGame;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3i;

import java.util.*;

/**
 * Build a nether portal by casting each piece with water + lava.
 * <p>
 * Currently the most reliable portal building method.
 */
public class ConstructNetherPortalBucketTask extends Task {

    // Order here matters
    private static final Vec3i[] PORTAL_FRAME = new Vec3i[]{
            // Left side
            new Vec3i(0, 0, -1),
            new Vec3i(0, 1, -1),
            new Vec3i(0, 2, -1),
            // Right side
            new Vec3i(0, 0, 2),
            new Vec3i(0, 1, 2),
            new Vec3i(0, 2, 2),
            // Top
            new Vec3i(0, 3, 0),
            new Vec3i(0, 3, 1),
            // Bottom
            new Vec3i(0, -1, 0),
            new Vec3i(0, -1, 1)
    };

    private static final Vec3i[] PORTAL_INTERIOR = new Vec3i[]{
            //Inside
            new Vec3i(0, 0, 0),
            new Vec3i(0, 1, 0),
            new Vec3i(0, 2, 0),
            new Vec3i(0, 0, 1),
            new Vec3i(0, 1, 1),
            new Vec3i(0, 2, 1),
            //Outside 1
            new Vec3i(1, 0, 0),
            new Vec3i(1, 1, 0),
            new Vec3i(1, 2, 0),
            new Vec3i(1, 0, 1),
            new Vec3i(1, 1, 1),
            new Vec3i(1, 2, 1),
            //Outside 2
            new Vec3i(-1, 0, 0),
            new Vec3i(-1, 1, 0),
            new Vec3i(-1, 2, 0),
            new Vec3i(-1, 0, 1),
            new Vec3i(-1, 1, 1),
            new Vec3i(-1, 2, 1)
    };

    // The "portalable" region includes the portal (1 x 6 x 4 structure) and an outer buffer for its construction and water bullshit.
    // The "portal origin relative to region" corresponds to the portal origin with respect to the "portalable" region (see _portalOrigin).
    // This can only really be explained visually, sorry!
    private static final int LAVA_GAP = 6;
    private static final Vec3i PORTALABLE_REGION_SIZE = new Vec3i(4, 6, 6);
    private static final Vec3i PORTAL_ORIGIN_RELATIVE_TO_REGION = new Vec3i(1, 0, 2);
    private final TimerGame lavaSearchTimer = new TimerGame(5);
    private final TimerGame lavaStallTimer = new TimerGame(40);
    private BlockPos lavaStallAnchor = null;
    private int lavaRelocateCount;
    // S337: s336o relocated 20 blocks every 40s for 10+ min across an ocean with no lava in view;
    // each hop re-searched the same empty water. Grow the hop with repeated stalls (in water, faster).
    // S338: s337o stalled beside a y=10 lava lake and the relocation wander walked into it.
    // Underground, climb to the surface instead of wandering among the lava.
    private Task relocateLava(AltoClef mod, BlockPos here) {
        lavaRelocateCount++;
        boolean wet = mod.getPlayer().isTouchingWater();
        if (here.getY() < 45) {
            Debug.logWarning("[S338] relocate #" + lavaRelocateCount + " underground y=" + here.getY() + " - surfacing instead of wandering");
            lavaRelocate = new adris.altoclef.tasks.speedrun.testrun2.SurfaceBailTask();
            return lavaRelocate;
        }
        float hop = Math.min(200, 20 + 30 * lavaRelocateCount * (wet ? 2 : 1));
        Debug.logWarning("[S337] relocate #" + lavaRelocateCount + " hop=" + hop + " wet=" + wet);
        lavaRelocate = new TimeoutWanderTask(hop);
        return lavaRelocate;
    }
    private Task lavaRelocate;
    private Task lowHpClimb;
    private Task lakeWander;
    private final MovementProgressChecker progressChecker = new MovementProgressChecker();
    private final TimeoutWanderTask wanderTask = new TimeoutWanderTask(5);
    // Stored here to cache liquid blacklists
    private final Task collectLavaTask = TaskCatalogue.getItemTask(Items.LAVA_BUCKET, 1);
    private final Task collectWaterTask = TaskCatalogue.getItemTask(Items.WATER_BUCKET, 1);
    private final TimerGame refreshTimer = new TimerGame(11);
    // Stall recovery while crafting/collecting the 2nd bucket (or first if EarlyOverworld skipped)
    private final TimerGame bucketAcquireTimer = new TimerGame(75);
    private boolean bucketAcquireTiming = false;
    private final TimerGame noFluidProgressTimer = new TimerGame(90);
    private final TimerGame secondBucketIronLogTimer = new TimerGame(15);
    // S208: 2nd-bucket iron stall (fix21: stood in 1-deep water 30s+ at unreachable ore at y-12).
    private final TimerGame secondBucketIronStallTimer = new TimerGame(25);
    // S216b: static - onStart ran every few seconds and kept resetting a per-instance timer (deepgate: 33 min gated).
    private static long deepLakeFirstSeenMs = 0;
    /** The world the clock above was started in; a different world starts the surface-first wait over. */
    private static java.lang.ref.WeakReference<Object> deepLakeWorld = new java.lang.ref.WeakReference<>(null);
    private static final int MID_LAKE_Y = 25;
    private int secondBucketIronLast = -1;
    // S305 (Ostinato): walking toward ore is progress; S208 only fires when the player is also stationary.
    private net.minecraft.util.math.Vec3d secondBucketIronLastPos = null;
    private Task secondBucketRelocate;
    // S297 (Ostinato): wall-clock cap so a stuck relocate wander cannot hold Construct idle (testrun-040808: 5+ min idle after S208).
    private long secondBucketRelocateStartMs = 0;
    /** Set when Construct gives up so EarlyOverworld can tear down goToNether and re-acquire. */
    public boolean abortedForReacquire = false;
    private BlockPos portalOrigin = null;
    private final List<BlockPos> unportalableLakes = new ArrayList<>();
    // S306 (Ostinato): lake that produced portalOrigin, so an unreachable frame blacklists it (testrun-080204: same y=43 lake re-picked every 5s for 2+ min).
    private BlockPos portalLakePos = null;
    // Ostinato: S308. S216 defers a lake, then TimeoutWanderTask(60) leaves render distance and the
    // scanner forgets it. testrun-090756: y=33 surface=64 at 09:29:58, only surface=0 left by 09:31.
    // Pin the best open surface (by top Y) and walk back once its wait elapses.
    private BlockPos pinnedLake = null;
    private int pinnedLakeTopY = Integer.MIN_VALUE;
    private int pinnedLakeSurface = 0;
    private long pinnedLakeSeenMs = 0;
    private java.lang.ref.WeakReference<Object> pinnedWorld = new java.lang.ref.WeakReference<>(null);
    private Task getToLakeTask = null;
    private long getToLakeStartMs = 0L;
    private BlockPos currentDestroyTarget = null;

    private boolean firstSearch = false;

    @Override
    protected void onStart() {
        currentDestroyTarget = null;
        firstSearch = true;
        lavaSearchTimer.reset();
        refreshTimer.reset();
        bucketAcquireTiming = false;
        bucketAcquireTimer.reset();
        noFluidProgressTimer.reset();
        abortedForReacquire = false;

        AltoClef mod = AltoClef.getInstance();
        mod.getBehaviour().push();

        // Avoid breaking portal frame if we're obsidian.
        // Also avoid placing on the lava + water
        // Also avoid breaking the cast frame
        mod.getBehaviour().avoidBlockBreaking(block -> {
            if (portalOrigin != null) {
                // Don't break frame
                for (Vec3i framePosRelative : PORTAL_FRAME) {
                    BlockPos framePos = portalOrigin.add(framePosRelative);
                    if (block.equals(framePos)) {
                        return mod.getWorld().getBlockState(framePos).getBlock() == Blocks.OBSIDIAN;
                    }
                }
            }
            return false;
        });

        // Protect some used items
        mod.getBehaviour().addProtectedItems(Items.WATER_BUCKET, Items.LAVA_BUCKET, Items.FLINT_AND_STEEL, Items.FIRE_CHARGE);

        progressChecker.reset();
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();

        if (portalOrigin != null) {
            if (mod.getWorld().getBlockState(portalOrigin.up()).getBlock() == Blocks.NETHER_PORTAL) {
                setDebugState("Done constructing nether portal.");
                mod.getBlockScanner().addBlock(Blocks.NETHER_PORTAL, portalOrigin.up());
                return null;
            }
        }
        if (mod.getClientBaritone().getPathingBehavior().isPathing()) {
            progressChecker.reset();
        }
        if (wanderTask.isActive() && !wanderTask.isFinished()) {
            setDebugState("Trying again.");
            progressChecker.reset();
            return wanderTask;
        }

        if (!progressChecker.check(mod)) {
            mod.getClientBaritone().getPathingBehavior().forceCancel();
            if (portalOrigin != null && currentDestroyTarget != null) {
                mod.getBlockScanner().requestBlockUnreachable(portalOrigin);
                mod.getBlockScanner().requestBlockUnreachable(currentDestroyTarget);
                if (mod.getBlockScanner().isUnreachable(portalOrigin) && mod.getBlockScanner().isUnreachable(currentDestroyTarget)) {
                    portalOrigin = null;
                    currentDestroyTarget = null;
                }
                return wanderTask;
            }
        }
        if (refreshTimer.elapsed()) {
            // NEVER refresh while a container/craft screen is open - double-clicking every
            // inventory slot desyncs the handler and causes "Ignoring click in mismatching container".
            if (adris.altoclef.headless.BotClientBridge.currentScreenOrNull() == null && !mod.getControllerExtras().isBreakingBlock()) {
                Debug.logMessage("Duct tape: Refreshing inventory again just in case");
                mod.getSlotHandler().refreshInventory();
            }
            refreshTimer.reset();
        }

        //If too far, reset.
        if (portalOrigin != null && !portalOrigin.isWithinDistance(mod.getPlayer().getPos(), 2000)) {
            portalOrigin = null;
            currentDestroyTarget = null;
        }

        if (currentDestroyTarget != null) {
            if (!WorldHelper.isSolidBlock(currentDestroyTarget)) {
                currentDestroyTarget = null;
            } else {
                return new DestroyBlockTask(currentDestroyTarget);
            }
        }
        // Get flint & steel if we don't have one
        if (!mod.getItemStorage().hasItem(Items.FLINT_AND_STEEL) && !mod.getItemStorage().hasItem(Items.FIRE_CHARGE)) {
            setDebugState("Getting flint & steel");
            progressChecker.reset();
            return TaskCatalogue.getItemTask(Items.FLINT_AND_STEEL, 1);
        }
        // Bucket gate: EarlyOverworld crafts 1 empty intentionally. Do NOT stall for 2 empties
        // before water/lava ? scoop water with the first, craft the 2nd at the lava lake.
        int emptyBuckets = mod.getItemStorage().getItemCount(Items.BUCKET);
        int waterBuckets = mod.getItemStorage().getItemCount(Items.WATER_BUCKET);
        int lavaBuckets = mod.getItemStorage().getItemCount(Items.LAVA_BUCKET);
        int bucketCount = emptyBuckets + waterBuckets + lavaBuckets;
        if (bucketCount < 1) {
            setDebugState("Getting first bucket");
            progressChecker.reset();
            if (!bucketAcquireTiming) {
                bucketAcquireTiming = true;
                bucketAcquireTimer.reset();
                Debug.logMessage("Construct: acquiring first bucket (have 0)");
            } else if (bucketAcquireTimer.elapsed()) {
                Debug.logMessage("Construct: first bucket acquire stalled - close screens + wander retry");
                StorageHelper.closeScreen();
                bucketAcquireTimer.reset();
                return wanderTask;
            }
            if (mod.getEntityTracker().itemDropped(Items.WATER_BUCKET, Items.LAVA_BUCKET, Items.BUCKET)) {
                return new PickupDroppedItemTask(new ItemTarget(new Item[]{Items.WATER_BUCKET, Items.LAVA_BUCKET, Items.BUCKET}, 1), true);
            }
            return TaskCatalogue.getItemTask(Items.BUCKET, 1);
        }
        bucketAcquireTiming = false;

        // Complementary fluid when we already hold lava XOR water with no empty to scoop.
        if (lavaBuckets > 0 && waterBuckets == 0 && emptyBuckets == 0) {
            // S342: s341o held 2 lava + 0 empty with iron=3 for 25 min: the water-bucket task waded in, the
            // parent's water-bail (exempt only with an empty bucket, S283) pulled it out, x100. Craft the
            // empty bucket on land first so the scoop runs under the S283 exemption.
            if (mod.getItemStorage().getItemCount(Items.IRON_INGOT) >= 3) {
                setDebugState("S342 crafting empty bucket for water (have lava)");
                progressChecker.reset();
                return TaskCatalogue.getItemTask(Items.BUCKET, 1);
            }
            setDebugState("Getting water (have lava)");
            progressChecker.reset();
            return TaskCatalogue.getItemTask(Items.WATER_BUCKET, 1);
        }
        // Need 2nd bucket for lava scoop while holding water ? mine iron if short, else craft at lake.
        if (waterBuckets > 0 && lavaBuckets == 0 && emptyBuckets == 0 && portalOrigin != null) {
            int iron = mod.getItemStorage().getItemCount(Items.IRON_INGOT);
            if (iron < 3) {
                setDebugState("Mining iron for 2nd bucket at lava");
                if (secondBucketRelocate != null && secondBucketRelocate.isActive() && !secondBucketRelocate.isFinished()
                        && System.currentTimeMillis() - secondBucketRelocateStartMs < 20_000) {
                    return secondBucketRelocate;
                }
                secondBucketRelocate = null;
                // S297: raw iron (26.x ore drop) counts as progress so smelting is not interrupted every 25s.
                int ironProgress = iron + mod.getItemStorage().getItemCount(Items.RAW_IRON);
                net.minecraft.util.math.Vec3d s305Pos = mod.getPlayer().getPos();
                boolean s305Moved = secondBucketIronLastPos == null || s305Pos.distanceTo(secondBucketIronLastPos) > 4;
                if (ironProgress != secondBucketIronLast || s305Moved) {
                    secondBucketIronLastPos = s305Pos;
                    secondBucketIronLast = ironProgress;
                    secondBucketIronStallTimer.reset();
                } else if (secondBucketIronStallTimer.elapsed()) {
                    secondBucketIronStallTimer.reset();
                    Debug.logWarning("[S208] 2nd-bucket iron stalled 25s at iron=" + iron + " - relocating");
                    secondBucketRelocate = new TimeoutWanderTask(12);
                    secondBucketRelocateStartMs = System.currentTimeMillis();
                    return secondBucketRelocate;
                }
                progressChecker.reset();
                if (secondBucketIronLogTimer.elapsed()) {
                    Debug.logMessage("Construct: need iron for 2nd bucket (iron=" + iron + " raw=" + mod.getItemStorage().getItemCount(Items.RAW_IRON) + " empty=" + emptyBuckets
                            + " water=" + waterBuckets + " lava=" + lavaBuckets + ")");
                    secondBucketIronLogTimer.reset();
                }
                return TaskCatalogue.getItemTask(Items.IRON_INGOT, 3);
            }
        }

        // No water/lava and no portal site yet for too long ? abort so EarlyOverworld hard-resets Construct.
        boolean hasFluid = waterBuckets > 0 || lavaBuckets > 0;
        // S302: with an empty bucket the water search below IS the progress; aborting restarts it.
        if (!hasFluid && portalOrigin == null && emptyBuckets == 0) {
            if (noFluidProgressTimer.elapsed()) {
                Debug.logMessage("Construct: no water/lava progress - aborting for EarlyOverworld reacquire"
                        + " (empty=" + emptyBuckets + " water=" + waterBuckets + " lava=" + lavaBuckets + ")");
                StorageHelper.closeScreen();
                abortedForReacquire = true;
                hardResetBuildState();
                noFluidProgressTimer.reset();
                return wanderTask;
            }
        } else {
            noFluidProgressTimer.reset();
        }

        if (lavaRelocate != null && lavaRelocate.isActive() && !lavaRelocate.isFinished()) {
            setDebugState("S211 relocating after lava stall");
            return lavaRelocate;
        }
        boolean needsToLookForPortal = portalOrigin == null;
        if (needsToLookForPortal) {
            progressChecker.reset();
            // Get water before searching, just for convenience.
            if (!mod.getItemStorage().hasItem(Items.WATER_BUCKET)) {
                setDebugState("Getting water");
                progressChecker.reset();
                return collectWaterTask;
            }

            boolean foundSpot = false;

            if (firstSearch || lavaSearchTimer.elapsed()) {
                firstSearch = false;
                lavaSearchTimer.reset();
                Debug.logMessage("(Searching for lava lake with portalable spot nearby...)");
                BlockPos lavaPos = findLavaLake(mod, mod.getPlayer().getBlockPos());
                if (lavaPos != null && mod.getPlayer().getBlockPos().getSquaredDistance(lavaPos) > 32 * 32) {
                    // Ostinato: S308. Region scan from out of range blacklists a good lake
                    // (unloaded chunks read as air). Close in; the tick below keeps walking.
                    boolean needNew = true;
                    if (lakeWander instanceof GetWithinRangeOfBlockTask near && near.blockPos.equals(lavaPos)) {
                        try { needNew = lakeWander.isFinished(); }
                        catch (NullPointerException npe) { needNew = false; }
                    }
                    if (needNew) {
                        Debug.logMessage("[S308] closing distance to lava " + lavaPos.toShortString());
                        lakeWander = new GetWithinRangeOfBlockTask(lavaPos, 24);
                    }
                    return lakeWander;
                }
                if (lavaPos != null) {
                    // We have a lava lake, set our portal origin!
                    BlockPos foundPortalRegion = getPortalableRegion(mod, lavaPos, mod.getPlayer().getBlockPos(), new Vec3i(-1, 0, 0), PORTALABLE_REGION_SIZE, 48);
                    if (foundPortalRegion == null) {
                        Debug.logWarning("Failed to find portalable region nearby. Consider increasing the search timeout range");
                        // S229: remember it, or the next search re-picks the same lake forever
                        // (chainlog: 14 bail/wander cycles over the ocean around one y=6 lake).
                        unportalableLakes.add(lavaPos);
                        // Ostinato: S308. Drop the pin too, or we walk back onto a lake we just rejected.
                        if (pinnedLake != null && BlockPosVer.isWithinDistance(pinnedLake, lavaPos, 16)) pinnedLake = null;
                    } else {
                        BlockPos candidateOrigin = foundPortalRegion.add(PORTAL_ORIGIN_RELATIVE_TO_REGION);
                        // Reject portal sites sitting directly underneath an ocean floor (e.g. y=48 under y=62 water),
                        // otherwise the bot floats endlessly at y=61 trying to dive down to portalOrigin.
                        boolean underOcean = candidateOrigin.getY() < 60
                                && mod.getWorld().getBlockState(new BlockPos(candidateOrigin.getX(), 62, candidateOrigin.getZ())).getBlock() == Blocks.WATER;
                        if (underOcean) {
                            Debug.logWarning("Skipping ocean-floor portal site at " + candidateOrigin.toShortString());
                            unportalableLakes.add(lavaPos);
                            if (pinnedLake != null && BlockPosVer.isWithinDistance(pinnedLake, lavaPos, 16)) pinnedLake = null;
                        } else {
                            portalOrigin = candidateOrigin;
                            portalLakePos = lavaPos;
                            foundSpot = true;

                            getToLakeTask = new GetWithinRangeOfBlockTask(portalOrigin, 7);
                            getToLakeStartMs = System.currentTimeMillis();
                            return getToLakeTask;
                        }
                    }
                } else {
                    Debug.logMessage("(lava lake not found)");
                }
            }

            if (!foundSpot) {
                setDebugState("(timeout: Looking for lava lake)");
                // Ostinato: S308. Wait elapsed but the pin unloaded (or we are still far). Walk
                // back before the 60-block wander. Do not call getPortalableRegion from out of range:
                // unloaded chunks look like air and the lake gets blacklisted.
                if (pinnedLake != null && pinWaitElapsed() && pinnedWorld.get() == mod.getWorld()
                        && (mod.getPlayer().getBlockPos().getSquaredDistance(pinnedLake) > 32 * 32
                        || !mod.getChunkTracker().isChunkLoaded(pinnedLake))) {
                    setDebugState("[S308] walking back to pinned lava " + pinnedLake.toShortString());
                    boolean needNew = true;
                    if (lakeWander instanceof GetWithinRangeOfBlockTask near && near.blockPos.equals(pinnedLake)) {
                        try { needNew = lakeWander.isFinished(); }
                        catch (NullPointerException npe) { needNew = false; }
                    }
                    if (needNew) {
                        Debug.logMessage("[S308] walking back to pinned lava " + pinnedLake.toShortString()
                                + " topY=" + pinnedLakeTopY);
                        lakeWander = new GetWithinRangeOfBlockTask(pinnedLake, 24);
                    }
                    return lakeWander;
                }
                // S318: a fresh TimeoutWanderTask every tick restarted the wander before it went
                // anywhere; s314t jittered around -485,64,690 for 10 minutes. Reuse one.
                boolean wanderDone;
                try { wanderDone = lakeWander == null || lakeWander.isFinished(); }
                catch (NullPointerException npe) { wanderDone = false; } // not started yet: no origin
                if (wanderDone) lakeWander = new TimeoutWanderTask(60);
                return lakeWander;
            }
        }

        if (BeatMinecraftTask.isTaskRunning(mod, getToLakeTask)) {
            if (System.currentTimeMillis() - getToLakeStartMs < 35_000L) {
                return getToLakeTask;
            }
            Debug.logWarning("getToLakeTask stalled 35s trying to reach "
                    + (portalOrigin != null ? portalOrigin.toShortString() : "portal") + " - blacklisting lake and relocating");
            if (portalLakePos != null) {
                unportalableLakes.add(portalLakePos);
                mod.getBlockScanner().requestBlockUnreachable(portalLakePos, 0);
            }
            if (portalOrigin != null) {
                unportalableLakes.add(portalOrigin);
            }
            getToLakeTask = null;
            portalOrigin = null;
            portalLakePos = null;
            mod.getClientBaritone().getPathingBehavior().forceCancel();
            return relocateLava(mod, mod.getPlayer().getBlockPos());
        }

        // We have a portal, now build it.
        for (Vec3i framePosRelative : PORTAL_FRAME) {
            BlockPos framePos = portalOrigin.add(framePosRelative);
            Block frameBlock = mod.getWorld().getBlockState(framePos).getBlock();
            if (frameBlock == Blocks.OBSIDIAN) {
                // Already satisfied, clear water above if need be.
                BlockPos waterCheck = framePos.up();
                if (mod.getWorld().getBlockState(waterCheck).getBlock() == Blocks.WATER && WorldHelper.isSourceBlock(waterCheck, true)) {
                    setDebugState("Clearing water from cast");
                    return new ClearLiquidTask(waterCheck);
                }
                continue;
            }

            // S211 fix: holding lava is progress. Without this the anchor survives a whole compact
            // build (bot stays within 10 blocks) and fires ~40s in, blacklisting a lake mid-frame
            // (pathbench portal rep1: 8 frame blocks placed, then relocated and timed out).
            if (mod.getItemStorage().hasItem(Items.LAVA_BUCKET)) lavaStallAnchor = null;
            // Get lava early so placing it is faster
            if (!mod.getItemStorage().hasItem(Items.LAVA_BUCKET) && frameBlock != Blocks.LAVA) {
                // S211: run ironregate bobbed in water at 222,66,208 for 80s on "Collecting lava"
                // (progressChecker is reset here, so nothing ever noticed). If we stay within a
                // few blocks for 40s without a lava bucket, abandon this site and relocate.
                BlockPos here = mod.getPlayer().getBlockPos();
                // S331: s329o dug into a spider dungeon chasing cave lava and died there. A spawner near an
                // underground lava hunt means a mob room: blacklist this lava and pick a site elsewhere.
                if (here.getY() < 55 && mod.getBlockScanner().getNearestBlock(WorldHelper.toVec3d(here), Blocks.SPAWNER)
                        .filter(s -> BlockPosVer.isWithinDistance(s, here, 14)).isPresent()) {
                    int marked = 0;
                    for (BlockPos lp : mod.getBlockScanner().getKnownLocations(Blocks.LAVA)) {
                        if (BlockPosVer.isWithinDistance(lp, here, 24)) { mod.getBlockScanner().requestBlockUnreachable(lp, 0); marked++; }
                    }
                    Debug.logWarning("[S331] spawner near lava hunt @" + here.toShortString() + " - blacklisted " + marked + " lava, relocating");
                    lavaStallAnchor = null;
                    portalOrigin = null;
                    currentDestroyTarget = null;
                    return relocateLava(mod, here);
                }
                // S314: s310t swung between 232,61,193 (lava target) and 233,61,188 (failed water bail)
                // 5 blocks apart, resetting a 4-block anchor, until a drowned killed it. Use 10.
                if (lavaStallAnchor == null || !BlockPosVer.isWithinDistance(lavaStallAnchor, here, 10)) {
                    lavaStallAnchor = here;
                    lavaStallTimer.reset();
                } else if (lavaStallTimer.elapsed()) {
                    Debug.logWarning("[S211] lava collect stalled 40s @" + here.toShortString() + " - relocating portal site");
                    // S319: s316t relocated 34 times but the wander came back to the same unreachable
                    // lava around 520,60,-185 for 37 minutes. Blacklist lava near the stall so the
                    // next pick is elsewhere.
                    int marked = 0;
                    for (BlockPos lp : mod.getBlockScanner().getKnownLocations(Blocks.LAVA)) {
                        if (BlockPosVer.isWithinDistance(lp, here, 24)) { mod.getBlockScanner().requestBlockUnreachable(lp, 0); marked++; }
                    }
                    Debug.logWarning("[S319] blacklisted " + marked + " lava blocks near stall");
                    lavaStallAnchor = null;
                    portalOrigin = null;
                    currentDestroyTarget = null;
                    return relocateLava(mod, here);
                }
                // S315: s311t chased cave lava down to y=30 at 9.5hp with no food; a skeleton and an
                // 8-block drop killed it. Don't hunt lava underground while hurt - climb out first.
                if (mod.getPlayer().getHealth() <= 12 && mod.getPlayer().getBlockY() < 55) {
                    if (!(lowHpClimb != null && !lowHpClimb.isFinished())) {
                        Debug.logWarning("[S315] hp=" + mod.getPlayer().getHealth() + " y=" + mod.getPlayer().getBlockY() + " - no cave lava while hurt, climbing out");
                        lowHpClimb = new adris.altoclef.tasks.speedrun.testrun2.SurfaceBailTask();
                    }
                    setDebugState("S315 climbing out before lava");
                    progressChecker.reset();
                    return lowHpClimb;
                }
                setDebugState("Collecting lava");
                progressChecker.reset();
                return collectLavaTask;
            }

            // We need to place obsidian here.
            if (mod.getBlockScanner().isUnreachable(framePos)) {
                Debug.logMessage("Portal frame unreachable, picking a new lava lake spot");
                if (portalLakePos != null) unportalableLakes.add(portalLakePos);
                unportalableLakes.add(portalOrigin);
                portalOrigin = null;
                currentDestroyTarget = null;
                return wanderTask;
            }
            return new PlaceObsidianBucketTask(framePos);
        }

        // Now, clear the inside.
        for (Vec3i offs : PORTAL_INTERIOR) {
            BlockPos p = portalOrigin.add(offs);
            var w = adris.altoclef.headless.BotClientBridge.world();
            assert w != null;
            if (!w.getBlockState(p).isAir()) {
                setDebugState("Clearing inside of portal");
                currentDestroyTarget = p;
                return null;
                //return new DestroyBlockTask(p);
            }
        }

        setDebugState("Flinting and Steeling");
        // Flint and steel it baby
        return new InteractWithBlockTask(new ItemTarget(new Item[]{Items.FLINT_AND_STEEL, Items.FIRE_CHARGE}, 1), Direction.UP, portalOrigin.down(), true);
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef.getInstance().getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof ConstructNetherPortalBucketTask;
    }

    @Override
    protected String toDebugString() {
        return "Construct Nether Portal";
    }

    public boolean consumeAbortedForReacquire() {
        if (abortedForReacquire) {
            abortedForReacquire = false;
            return true;
        }
        return false;
    }

    /** Clear portal site + timers so EarlyOverworld retry is not an identical instant loop. */
    public void hardResetBuildState() {
        portalOrigin = null;
        currentDestroyTarget = null;
        getToLakeTask = null;
        firstSearch = true;
        bucketAcquireTiming = false;
        bucketAcquireTimer.reset();
        noFluidProgressTimer.reset();
        lavaSearchTimer.reset();
        refreshTimer.reset();
        progressChecker.reset();
        // Keep abortedForReacquire so EarlyOverworld can observe + consume it
        Debug.logMessage("Construct: hardResetBuildState (portalOrigin cleared)");
    }

    /**
     * Prefer a lava lake near the surface.
     *
     * S165: the nearest lake is often a deep one, and a deep lake means a 1x1 shaft straight
     * down through the dark with no way back up. Two runs lost their entire kit that way —
     * run Q dug 175,187 from y=71 to y=28 and was slain by a zombie at the bottom; run R was
     * shot by a skeleton at y=34. Both had already reached PORTAL.
     *
     * Deep lakes are still allowed, just last: a bare ruined portal is not always available,
     * and a bucket portal is still the most reliable build. Only the ORDER changes.
     */
    private static final int SAFE_LAKE_Y = 40;

    private BlockPos findLavaLake(AltoClef mod, BlockPos playerPos) {
        HashSet<BlockPos> alreadyExplored = new HashSet<>();
        double nearestSqDistance = Double.POSITIVE_INFINITY;
        BlockPos nearestLake = null;
        double deepestFallbackSq = Double.POSITIVE_INFINITY;
        BlockPos deepestFallback = null;
        double midSq = Double.POSITIVE_INFINITY;
        BlockPos midLake = null;
        int deepestArea = 0;
        List<BlockPos> lavas = mod.getBlockScanner().getKnownLocations(Blocks.LAVA);

        if (!lavas.isEmpty()) {
            for (BlockPos pos : lavas) {
                if (alreadyExplored.contains(pos)) continue;
                if (unportalableLakes.stream().anyMatch(b -> BlockPosVer.isWithinDistance(b, pos, 16))) continue;
                double sqDist = playerPos.getSquaredDistance(pos);
                // S165: was Math.max(...), which skipped any candidate that could not beat
                // BOTH trackers at once. With two trackers that prunes a perfectly good deep
                // fallback the moment a surface lake is found - and vice versa. Skip only
                // when it can beat neither.
                if (sqDist >= nearestSqDistance && sqDist >= deepestFallbackSq) continue;
                int depth = getNumberOfBlocksAdjacent(alreadyExplored, pos);
                if (depth == 0) continue;
                // S300: depth floods up/down too, so a lavafall column or a deep stacked lake
                // scored as a "lake" and the cast stalled (S211) beside it. Require an open,
                // standable top surface: horizontal still sources with air above.
                // Ostinato: S308. Classify by that open top, not the scanner block. A y=-55
                // block in the same pool was deferring a lake whose air-above surface sits higher.
                LavaSurface surf = openLavaSurface(pos);
                int surface = surf.area;
                Debug.logMessage("Found with depth " + depth + " surface=" + surface
                        + (surf.top != null ? " topY=" + surf.top.getY() : ""));
                if (depth < 12 || surface < 6 || surf.top == null) continue;
                BlockPos lakeAt = surf.top;
                int topY = lakeAt.getY();
                considerPin(mod, lakeAt, surface);
                double lakeDist = playerPos.getSquaredDistance(lakeAt);
                if (topY >= SAFE_LAKE_Y) {
                    if (lakeDist < nearestSqDistance) {
                        nearestSqDistance = lakeDist;
                        nearestLake = lakeAt;
                    }
                } else if (lakeDist < deepestFallbackSq) {
                    deepestFallbackSq = lakeDist;
                    deepestFallback = lakeAt;
                    deepestArea = surface;
                }
                if (topY < SAFE_LAKE_Y && topY >= MID_LAKE_Y && lakeDist < midSq) {
                    midSq = lakeDist;
                    midLake = lakeAt;
                }
            }
        }
        if (nearestLake != null) {
            Debug.logMessage("T2 [" + T2Codes.S165_SURFACE_LAKE + "] lava lake at y="
                    + nearestLake.getY() + " (surface, safe)");
            deepTarget = null;
            return nearestLake;
        }
        // Ostinato: S308. The lake we pinned may have left the scanner while we looked for
        // something higher. Once its own wait is up and we are close enough to judge the
        // portal spot, use it instead of starting the search over.
        BlockPos pinnedReady = readyPin(mod);
        if (pinnedReady != null) {
            Debug.logMessage("[S308] accepting pinned lava " + pinnedReady.toShortString()
                    + " topY=" + pinnedLakeTopY + " area=" + pinnedLakeSurface);
            deepTarget = null;
            return pinnedReady;
        }
        if (deepLakeWorld.get() != mod.getWorld()) {
            // Static so it survives this task being rebuilt, which also made it survive into the next world.
            deepLakeWorld = new java.lang.ref.WeakReference<>(mod.getWorld());
            deepLakeFirstSeenMs = 0;
        }
        if (deepestFallback != null && deepLakeFirstSeenMs == 0) deepLakeFirstSeenMs = System.currentTimeMillis();
        // S248: s249t wandered 2 min "Looking for lava lake" past lakes at y=33-34. Only the
        // very deep ones (y~9) earned the 3 min wait; a mid-depth lake is fine after 45s.
        if (midLake != null && System.currentTimeMillis() - deepLakeFirstSeenMs >= 45_000) {
            Debug.logMessage("T2 [S248] mid-depth lava lake at y=" + midLake.getY() + " accepted");
            deepTarget = null;
            return midLake;
        }
        // S300: y<0 deepslate lakes (y=-55 in 055030) stalled S211 every time; wait 6 min for those.
        // Ostinato: S310. A wide open top at y>=12 is a cavern pool (testrun-102039: area 64 at
        // y=17). The 3-minute surface wander walked into a skeleton and dropped the run to iron.
        long deepWaitMs = deepestFallback == null ? LavaLakeWait.DEEP_MS
                : LavaLakeWait.waitMs(deepestFallback.getY(), deepestArea);
        if (deepestFallback != null && System.currentTimeMillis() - deepLakeFirstSeenMs < deepWaitMs) {
            // S216: a deep lake (helmcap: y=9) cost 35min - a dark shaft then a stuck pillar-out. Keep
            // exploring the surface for up to 3 min before accepting one.
            Debug.logMessage("T2 [S216] deep lava lake at y=" + deepestFallback.getY() + " ignored, surface search first");
            deepTarget = null;
            return null;
        }
        if (deepestFallback != null) {
            Debug.logMessage("T2 [" + T2Codes.S165_SURFACE_LAKE + "] only a deep lava lake at y="
                    + deepestFallback.getY() + " - expect a long dark shaft");
        }
        deepTarget = deepestFallback;
        return deepestFallback;
    }

    /** S256: the deep lake the portal build committed to (null if none). Pit solvers stand aside near it. */
    public static volatile BlockPos deepTarget;

    /** S300: count still lava sources on the top layer (air above) connected horizontally to start's top. */
    static int lavaSurfaceArea(BlockPos start) {
        return openLavaSurface(start).area;
    }

    /** Open lava surface: the top still-source with air above, plus how many such sources sit beside it. */
    private static final class LavaSurface {
        final BlockPos top;
        final int area;
        LavaSurface(BlockPos top, int area) { this.top = top; this.area = area; }
        static final LavaSurface NONE = new LavaSurface(null, 0);
    }

    // Ostinato: S308. Climb the column (was 24) so a deep scanned block is judged by its open top.
    private static LavaSurface openLavaSurface(BlockPos start) {
        var world = adris.altoclef.headless.BotClientBridge.world();
        if (world == null) return LavaSurface.NONE;
        BlockPos top = start;
        for (int i = 0; i < 128 && world.getBlockState(top.up()).getBlock() == Blocks.LAVA; i++) top = top.up();
        if (!world.getBlockState(top.up()).isAir()) return LavaSurface.NONE;
        HashSet<BlockPos> seen = new HashSet<>();
        ArrayDeque<BlockPos> q = new ArrayDeque<>();
        q.add(top);
        int n = 0;
        while (!q.isEmpty() && n < 64) {
            BlockPos b = q.poll();
            if (!seen.add(b)) continue;
            if (b.getManhattanDistance(top) > 12) continue;
            BlockState st = world.getBlockState(b);
            if (st.getBlock() != Blocks.LAVA || !st.getFluidState().isStill()) continue;
            if (!world.getBlockState(b.up()).isAir()) continue;
            n++;
            q.add(b.north()); q.add(b.south()); q.add(b.east()); q.add(b.west());
        }
        if (n == 0) return LavaSurface.NONE;
        return new LavaSurface(top.toImmutable(), n);
    }

    /** Ostinato: S308. Keep the highest open lava surface we have seen in this world. */
    private void considerPin(AltoClef mod, BlockPos top, int area) {
        if (top == null || area < 6) return;
        if (pinnedWorld.get() != mod.getWorld()) {
            pinnedWorld = new java.lang.ref.WeakReference<>(mod.getWorld());
            pinnedLake = null;
            pinnedLakeTopY = Integer.MIN_VALUE;
            pinnedLakeSurface = 0;
            pinnedLakeSeenMs = 0;
        }
        if (unportalableLakes.stream().anyMatch(b -> BlockPosVer.isWithinDistance(b, top, 16))) return;
        int topY = top.getY();
        boolean better = pinnedLake == null || topY > pinnedLakeTopY
                || (topY == pinnedLakeTopY && area > pinnedLakeSurface);
        if (!better) return;
        boolean same = pinnedLake != null && pinnedLake.equals(top);
        pinnedLake = top.toImmutable();
        pinnedLakeTopY = topY;
        pinnedLakeSurface = area;
        if (!same) {
            pinnedLakeSeenMs = System.currentTimeMillis();
            Debug.logMessage("[S308] pinning open lava at " + pinnedLake.toShortString() + " area=" + area);
        }
    }

    private long pinWaitMs(int topY) {
        // Ostinato: S310. Same clock as the search, so the pin does not walk back early
        // or hold a wide cavern pool for the old 3 minutes.
        return LavaLakeWait.waitMs(topY, pinnedLakeSurface);
    }

    private boolean pinWaitElapsed() {
        return pinnedLake != null && System.currentTimeMillis() - pinnedLakeSeenMs >= pinWaitMs(pinnedLakeTopY);
    }

    /** Pin is usable only once we are close enough that the portal-region scan sees real blocks. */
    private BlockPos readyPin(AltoClef mod) {
        if (pinnedLake == null || pinnedWorld.get() != mod.getWorld()) {
            if (pinnedWorld.get() != mod.getWorld()) pinnedLake = null;
            return null;
        }
        if (!pinWaitElapsed()) return null;
        if (unportalableLakes.stream().anyMatch(b -> BlockPosVer.isWithinDistance(b, pinnedLake, 16))) {
            pinnedLake = null;
            return null;
        }
        if (!mod.getChunkTracker().isChunkLoaded(pinnedLake)) return null;
        if (mod.getPlayer().getBlockPos().getSquaredDistance(pinnedLake) > 32 * 32) return null;
        return pinnedLake;
    }

    private int getNumberOfBlocksAdjacent(HashSet<BlockPos> alreadyExplored, BlockPos start) {
        Queue<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);

        int bonus = 0;

        while (!queue.isEmpty()) {
            BlockPos origin = queue.poll();
            if (alreadyExplored.contains(origin)) continue;
            alreadyExplored.add(origin);

            // Base case: We hit a non-full lava block.
            var world = adris.altoclef.headless.BotClientBridge.world();
            assert world != null;
            BlockState s = world.getBlockState(origin);
            if (s.getBlock() != Blocks.LAVA) {
                continue;
            } else {
                // We may not be a full lava block
                if (!s.getFluidState().isStill()) continue;
                int level = s.getFluidState().getLevel();
                //Debug.logMessage("TEST LEVEL: " + level + ", " + height);
                // Only accept FULL SOURCE BLOCKS
                if (level != 8) continue;
            }

            queue.addAll(List.of(origin.north(), origin.south(), origin.east(), origin.west(), origin.up(), origin.down()));

            bonus++;
        }

        return bonus;
    }

    // Get a region that a portal can fit into
    private BlockPos getPortalableRegion(AltoClef mod, BlockPos lava, BlockPos playerPos, Vec3i sizeOffset, Vec3i sizeAllocation, int timeoutRange) {
        Vec3i[] directions = new Vec3i[]{new Vec3i(1, 0, 0), new Vec3i(-1, 0, 0), new Vec3i(0, 0, 1), new Vec3i(0, 0, -1)};

        double minDistanceToPlayer = Double.POSITIVE_INFINITY;
        BlockPos bestPos = null;

        for (Vec3i direction : directions) {

            // Inch along
            for (int offs = 1; offs < timeoutRange; ++offs) {

                Vec3i offset = new Vec3i(direction.getX() * offs, direction.getY() * offs, direction.getZ() * offs);

                boolean found = true;
                boolean solidFound = false;
                // check for collision with lava in box
                // We have an extra buffer to make sure we never break a block NEXT to lava.
                moveAlongLine:
                for (int dx = -1; dx < sizeAllocation.getX() + 1; ++dx) {
                    for (int dz = -1; dz < sizeAllocation.getZ() + 1; ++dz) {
                        for (int dy = -1; dy < sizeAllocation.getY(); ++dy) {
                            BlockPos toCheck = lava.add(offset).add(sizeOffset).add(dx,dy,dz);
                            var world = adris.altoclef.headless.BotClientBridge.world();
                            assert world != null;
                            BlockState state = world.getBlockState(toCheck);
                            if (state.getBlock() == Blocks.LAVA || state.getBlock() == Blocks.WATER || state.getBlock() == Blocks.BEDROCK) {
                                found = false;
                                break moveAlongLine;
                            }
                            // Also check for at least 1 solid block for us to place on...
                            if (dy <= 1 && !solidFound && WorldHelper.isSolidBlock(toCheck)) {
                                solidFound = true;
                            }
                        }
                    }
                }
                // Casting water spreads up to 7 blocks; with a 1-block gap it ran into the lake and
                // turned it to obsidian (pathbench portal pool1 rep0: 15/25 pool blocks solid, then
                // 6 lava left < lake minimum, timeout). Keep lava at least LAVA_GAP blocks away.
                if (found) {
                    lavaGap:
                    for (int dx = -LAVA_GAP; dx < sizeAllocation.getX() + LAVA_GAP; ++dx) {
                        for (int dz = -LAVA_GAP; dz < sizeAllocation.getZ() + LAVA_GAP; ++dz) {
                            for (int dy = -1; dy <= 1; ++dy) {
                                BlockPos toCheck = lava.add(offset).add(sizeOffset).add(dx, dy, dz);
                                var world = adris.altoclef.headless.BotClientBridge.world();
                                if (world != null && world.getBlockState(toCheck).getBlock() == Blocks.LAVA) {
                                    found = false;
                                    break lavaGap;
                                }
                            }
                        }
                    }
                }
                // Check for solid ground at least somewhere
                if (!solidFound) {
                    // S229: was `break` - a cave lake has open air beside it, so one floorless box
                    // abandoned the whole direction and deep lakes never got a region.
                    continue;
                }

                if (found) {
                    BlockPos foundBoxCorner = lava.add(offset).add(sizeOffset);
                    double sqDistance = foundBoxCorner.getSquaredDistance(playerPos);
                    if (sqDistance < minDistanceToPlayer) {
                        minDistanceToPlayer = sqDistance;
                        bestPos = foundBoxCorner;
                    }
                    break;
                }
            }

        }

        return bestPos;
    }
}

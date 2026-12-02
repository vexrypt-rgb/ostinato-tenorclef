package adris.altoclef.tasks.husbandry;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.tasksystem.TaskResult;
import adris.altoclef.util.helpers.LookHelper;
import adris.altoclef.util.helpers.StorageHelper;
import adris.altoclef.util.helpers.WorldHelper;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.utils.input.Input;
//#if MC < 260000
import net.minecraft.block.BlockState;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
//#else
//$$ import net.minecraft.world.level.block.state.BlockState;
//$$ import net.minecraft.world.level.block.FenceGateBlock;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//#endif
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Multi-species TenorClef husbandry task executing {@link PenHusbandrySession}:
 * <ul>
 *     <li>Supports cows, sheep, pigs, and chickens with their MC 26.3 breed/tempt items.</li>
 *     <li>Transports wild/outside animals into a designated pen via leads or tempt items with safe
 *         gate opening/closing and zero-escape enclosure verification.</li>
 *     <li>Performs controlled culling of excess unmarked adults down to the configured floor using
 *         sweep-safe weapons (never swords), never touching babies or named/leashed animals.</li>
 *     <li>Runs cooldown-paced breeding without overshoot and freezes immediately if a pen is unloaded
 *         or counts are uncertain.</li>
 * </ul>
 */
public final class PenHusbandryTask extends Task {

    private static final double MAX_OBSERVATION_RANGE = 32.0;
    private static final double OUTSIDE_SEARCH_RADIUS = 24.0;
    private static final double LEAD_PACE_MAX_DIST = 4.8;
    private static final int INTERACT_COOLDOWN_TICKS = 6;
    private static final int GATE_TOGGLE_COOLDOWN_TICKS = 8;
    private static final int EXTERIOR_CULL_TEMPT_FALLBACK_TICKS = 60;

    private final HusbandryRequest request;
    private final PenBounds pen;
    private final PenHusbandrySession session;
    private final BlockPos primaryGate;
    private final BlockPos gateExterior;
    private final BlockPos gateInterior;
    private final BlockPos deepInterior;

    private boolean behaviourPushed = false;
    private boolean cancelRequested = false;
    private boolean suspending = false;
    private long lastInteractTick = -100L;
    private long lastGateToggleTick = -100L;
    private long lastAttackTick = -100L;
    private BlockPos activeMoveGoal = null;
    private long activeMoveGoalSetTick = -100L;
    private int cullUnreachableTicks = 0;
    private boolean cullEnteredPen = false;

    public PenHusbandryTask(HusbandryRequest request, PenBounds pen) {
        this(request, pen, null);
    }

    public PenHusbandryTask(HusbandryRequest request, PenBounds pen, Map<Integer, Long> sharedCooldowns) {
        this.request = Objects.requireNonNull(request, "request");
        this.pen = Objects.requireNonNull(pen, "pen");
        this.session = new PenHusbandrySession(request, pen, sharedCooldowns);
        this.primaryGate = pickPrimaryGate(pen);
        this.gateInterior = computeGateInterior(pen, primaryGate);
        this.gateExterior = computeGateExterior(pen, primaryGate, gateInterior);
        this.deepInterior = computeDeepInterior(pen, primaryGate);
    }

    public HusbandryRequest getRequest() {
        return request;
    }

    public PenBounds getPen() {
        return pen;
    }

    public PenHusbandrySession getSession() {
        return session;
    }

    public HusbandryOutcome getOutcome() {
        return session.outcome();
    }

    public String getStatusLine() {
        return request.describe() + " @ pen" + pen.describe()
                + " [" + session.phase() + ", " + session.outcome() + "]";
    }

    public void requestCancel() {
        cancelRequested = true;
    }

    @Override
    public boolean isFinished() {
        return session.isTerminal();
    }

    @Override
    public void reset() {
        super.reset();
        activeMoveGoal = null;
        activeMoveGoalSetTick = -100L;
        lastInteractTick = -100L;
        lastGateToggleTick = -100L;
        lastAttackTick = -100L;
        cullUnreachableTicks = 0;
    }

    @Override
    public void interrupt(Task interruptTask) {
        suspending = true;
        session.recordInterrupt();
        try {
            super.interrupt(interruptTask);
        } finally {
            suspending = false;
        }
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null && !behaviourPushed) {
            mod.getBehaviour().push();
            behaviourPushed = true;
            mod.getBehaviour().addProtectedItems(HusbandrySpeciesHelper.breedItems(request.animalSpecies()));
            mod.getBehaviour().addProtectedItems(Items.LEAD);
            mod.getBehaviour().avoidBlockBreaking(pos ->
                    pen.isProtectedPerimeter(pos.getX(), pos.getY(), pos.getZ()));
            mod.getBehaviour().avoidBlockPlacing(pos ->
                    pen.isProtectedPlacement(pos.getX(), pos.getY(), pos.getZ()));
            // Block Baritone from walking through ANY fence gate EXCEPT our primary gate during explicit crossing.
            mod.getBehaviour().avoidWalkingThrough(pos -> {
                boolean gate = pen.isGate(pos.getX(), pos.getY(), pos.getZ()) || isFenceGate(mod, pos);
                if (!gate) {
                    return false;
                }
                if (primaryGate != null && primaryGate.equals(pos) && isGatePassageAllowed()) {
                    return false;
                }
                return true;
            });
        }
    }

    private boolean isGatePassageAllowed() {
        return session.isGateCrossingAllowed() || cullEnteredPen;
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef mod = AltoClef.getInstance();
        if (mod != null) {
            releaseDirectWalk();
            cancelPathingIfSafe(mod);
            if (behaviourPushed) {
                mod.getBehaviour().pop();
                behaviourPushed = false;
            }
        }
        activeMoveGoal = null;
        if (cancelRequested && !session.isTerminal()) {
            session.cancel("cancelled by user");
        } else if (!suspending && interruptTask == null && !session.isTerminal()) {
            session.cancel("stopped");
        }
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getWorld() == null || mod.getPlayer() == null) {
            return null;
        }

        if (cancelRequested) {
            session.cancel("cancelled by user");
            releaseDirectWalk();
            cancelPathingIfSafe(mod);
            return null;
        }

        if (session.isTerminal()) {
            releaseDirectWalk();
            syncTerminalTaskResult();
            return null;
        }

        long tick = currentGameTick(mod);
        List<Entity> liveContained = new ArrayList<>();
        List<Entity> liveOutside = new ArrayList<>();
        AnimalObservation.PenObservation snap = capturePenObservation(mod, tick, liveContained, liveOutside);
        PenHusbandrySession.Decision decision = session.evaluate(snap);

        // Clear direct walk override before handling non-doorway/non-cull actions.
        if (decision.kind() != PenHusbandrySession.ActionKind.PULL_INTO_PEN
                && decision.kind() != PenHusbandrySession.ActionKind.EXIT_PEN
                && decision.kind() != PenHusbandrySession.ActionKind.CULL_ANIMAL
                && decision.kind() != PenHusbandrySession.ActionKind.SETTLE_AFTER_DETACH) {
            releaseDirectWalk();
        }

        switch (decision.kind()) {
            case COMPLETE -> {
                cullEnteredPen = false;
                cancelPathingIfSafe(mod);
                HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());
                setDebugState("Complete: " + decision.detail());
                syncTerminalTaskResult();
                return null;
            }
            case FAIL -> {
                cullEnteredPen = false;
                cancelPathingIfSafe(mod);
                HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());
                syncTerminalTaskResult();
                return null;
            }
            case APPROACH_PEN -> {
                setDebugState("Approaching pen: " + decision.detail());
                BlockPos vantage = chooseExteriorVantage(mod, pen.centerX(), pen.centerZ());
                pathToBlock(mod, vantage, 2, tick);
                return null;
            }
            case FREEZE_WAIT -> {
                cancelPathingIfSafe(mod);
                setDebugState("Frozen: " + decision.detail());
                return null;
            }
            case OPEN_GATE -> {
                tickToggleGate(mod, true, tick, decision.detail());
                return null;
            }
            case CLOSE_GATE -> {
                cullEnteredPen = false;
                tickToggleGate(mod, false, tick, decision.detail());
                return null;
            }
            case ATTACH_LEAD -> {
                tickAttachLead(mod, decision.targetEntityId(), liveOutside, snap.leadCount(), tick);
                return null;
            }
            case LEAD_TO_GATE -> {
                tickLeadToGate(mod, decision.targetEntityId(), decision.useTempt(), liveContained, liveOutside, tick);
                return null;
            }
            case PULL_INTO_PEN -> {
                tickPullIntoPen(mod, decision.targetEntityId(), decision.useTempt(), liveContained, liveOutside, tick);
                return null;
            }
            case DETACH_LEAD -> {
                tickDetachLead(mod, decision.targetEntityId(), liveContained, liveOutside, tick);
                return null;
            }
            case SETTLE_AFTER_DETACH -> {
                tickSettleAfterDetach(mod, tick);
                return null;
            }
            case EXIT_PEN -> {
                tickExitPen(mod, tick);
                return null;
            }
            case VERIFY_ENCLOSED -> {
                cancelPathingIfSafe(mod);
                HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());
                setDebugState(decision.detail());
                return null;
            }
            case CULL_ANIMAL -> {
                tickCullAnimal(mod, decision.targetEntityId(), liveContained, snap, tick);
                return null;
            }
            case VERIFY_CULL_DROPS -> {
                cancelPathingIfSafe(mod);
                setDebugState(decision.detail());
                return null;
            }
            case WAIT_FEED_CONFIRM -> {
                cancelPathingIfSafe(mod);
                setDebugState(decision.detail());
                return null;
            }
            case WAIT_FOR_BIRTH, WAIT_COOLDOWN -> {
                cancelPathingIfSafe(mod);
                HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());
                setDebugState(decision.detail() + " (" + (decision.waitRemainingTicks() / 20L) + "s)");
                return null;
            }
            case FEED_ANIMAL -> {
                tickFeedAnimal(mod, decision.targetEntityId(), liveContained, snap.feedCount(), tick);
                return null;
            }
        }
        return null;
    }

    // ---- Gate & Transport Execution ----

    private void tickToggleGate(AltoClef mod, boolean wantOpen, long tick, String detail) {
        if (primaryGate == null) {
            return;
        }
        boolean isOpen = HusbandrySpeciesHelper.isFenceGateOpen(mod, primaryGate);
        if (isOpen == wantOpen) {
            cancelPathingIfSafe(mod);
            return;
        }

        double distSq = mod.getPlayer().getPos().squaredDistanceTo(
                primaryGate.getX() + 0.5, primaryGate.getY() + 0.5, primaryGate.getZ() + 0.5);
        if (distSq > 3.2 * 3.2) {
            BlockPos approach = isPlayerInsidePen(mod) ? gateInterior : gateExterior;
            setDebugState((wantOpen ? "Approaching gate to open: " : "Approaching gate to close: ") + detail);
            pathToBlock(mod, approach, 1, tick);
            return;
        }

        // If closing the gate, make sure player's bounding box is not standing INSIDE the gate block column!
        if (!wantOpen && mod.getPlayer().getBlockPos().equals(primaryGate)) {
            BlockPos stepTarget = isPlayerInsidePen(mod) ? gateInterior : gateExterior;
            stepDirectlyToward(mod, Vec3d.ofBottomCenter(stepTarget));
            return;
        }

        cancelPathingIfSafe(mod);
        releaseDirectWalk();
        // Ensure empty/non-block hand so we toggle the gate cleanly without placing blocks or tying leads.
        if (mod.getPlayer().getMainHandStack().isOf(Items.LEAD)) {
            mod.getSlotHandler().forceDeequip(st -> st.isOf(Items.LEAD));
        }
        Vec3d gateCenter = Vec3d.ofCenter(primaryGate);
        LookHelper.lookAt(mod, gateCenter);
        if (tick - lastGateToggleTick < GATE_TOGGLE_COOLDOWN_TICKS) {
            return;
        }
        lastGateToggleTick = tick;
        setDebugState((wantOpen ? "Opening" : "Closing") + " pen gate @ " + primaryGate.toShortString());
        BlockHitResult bhr = new BlockHitResult(gateCenter, Direction.UP, primaryGate, false);
        BotClientBridge.interactBlock(Hand.MAIN_HAND, bhr);
        mod.getPlayer().swingHand(Hand.MAIN_HAND);
    }

    private void tickAttachLead(AltoClef mod, int targetId, List<Entity> liveOutside, int leadsNow, long tick) {
        Entity target = findEntityById(targetId, liveOutside);
        if (target == null) {
            setDebugState("Outside " + request.animalSpecies().id() + " #" + targetId + " out of view");
            return;
        }
        if (!StorageHelper.isPlayerInventoryOpen()) {
            StorageHelper.closeScreen();
        }
        // Ensure NOT sneaking (in MC 26.3 sneaking while right-clicking ties mobs together!).
        BotClientBridge.setInputOverride(Input.SNEAK, false);

        double reach = Math.min(3.0, mod.getModSettings().getEntityReachRange());
        boolean inRange = mod.getControllerExtras().inRange(target)
                && target.squaredDistanceTo(mod.getPlayer()) <= reach * reach;
        if (!inRange) {
            setDebugState("Approaching outside " + request.animalSpecies().id() + " #" + targetId);
            pathToBlock(mod, target.getBlockPos(), 2, tick);
            return;
        }
        cancelPathingIfSafe(mod);
        LookHelper.lookAt(mod, target.getEyePos());
        if (tick - lastInteractTick < INTERACT_COOLDOWN_TICKS) {
            return;
        }
        if (!mod.getSlotHandler().forceEquipItem(Items.LEAD)) {
            setDebugState("Equipping lead for " + request.animalSpecies().id() + " #" + targetId);
            return;
        }
        lastInteractTick = tick;
        session.recordLeadAttachAttempt(leadsNow);
        setDebugState("Attaching lead to " + request.animalSpecies().id() + " #" + targetId);
        mod.getController().interactEntity(mod.getPlayer(), target, Hand.MAIN_HAND);
        mod.getPlayer().swingHand(Hand.MAIN_HAND);
    }

    private void tickLeadToGate(AltoClef mod,
                                int targetId,
                                boolean useTempt,
                                List<Entity> liveContained,
                                List<Entity> liveOutside,
                                long tick) {
        Entity target = findEntityById(targetId, liveOutside);
        if (target == null) target = findEntityById(targetId, liveContained);
        if (target == null || gateExterior == null) {
            return;
        }
        if (useTempt) {
            HusbandrySpeciesHelper.equipFeed(mod, request.animalSpecies());
        } else if (mod.getPlayer().getMainHandStack().isOf(Items.LEAD)) {
            mod.getSlotHandler().forceDeequip(st -> st.isOf(Items.LEAD));
        }

        // Pace movement so the lead never snaps and tempted animals stay in follow range!
        double animalDist = Math.sqrt(target.squaredDistanceTo(mod.getPlayer()));
        double maxLag = useTempt ? 4.5 : LEAD_PACE_MAX_DIST;
        if (animalDist > maxLag) {
            cancelPathingIfSafe(mod);
            LookHelper.lookAt(mod, target.getEyePos());
            setDebugState("Waiting for " + (useTempt ? "tempted " : "leashed ")
                    + request.animalSpecies().id() + " #" + targetId + " to catch up");
            return;
        }
        setDebugState((useTempt ? "Tempting " : "Leading ") + request.animalSpecies().id()
                + " #" + targetId + " to gate @ " + gateExterior.toShortString());
        pathToBlock(mod, gateExterior, 1, tick);
    }

    private void tickPullIntoPen(AltoClef mod,
                                 int targetId,
                                 boolean useTempt,
                                 List<Entity> liveContained,
                                 List<Entity> liveOutside,
                                 long tick) {
        Entity target = findEntityById(targetId, liveContained);
        if (target == null) target = findEntityById(targetId, liveOutside);
        if (useTempt) {
            HusbandrySpeciesHelper.equipFeed(mod, request.animalSpecies());
        }

        // Walk straight through the open gate doorway to deepInterior so the animal is pulled fully inside!
        BlockPos dest = isPlayerInsidePen(mod) ? deepInterior : gateInterior;
        if (dest == null) dest = new BlockPos((int) Math.floor(pen.centerX()), pen.minY(), (int) Math.floor(pen.centerZ()));

        // Once inside an EMPTY pen, briefly hold tempt feed (if available) to guide the leashed animal straight through the open gate.
        // Never hold tempt feed if another animal is already inside (avoid luring existing animals toward the open doorway!).
        if (isPlayerInsidePen(mod) && (useTempt || liveContained.isEmpty())
                && HusbandrySpeciesHelper.countFeed(mod, request.animalSpecies()) > 0) {
            HusbandrySpeciesHelper.equipFeed(mod, request.animalSpecies());
        } else if (!useTempt) {
            HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());
        }

        double distSq = mod.getPlayer().getPos().squaredDistanceTo(dest.getX() + 0.5, dest.getY(), dest.getZ() + 0.5);
        if (distSq > 0.7 * 0.7) {
            cancelPathingIfSafe(mod);
            setDebugState("Stepping through open gate into pen interior");
            stepDirectlyToward(mod, new Vec3d(dest.getX() + 0.5, dest.getY() + 0.5, dest.getZ() + 0.5));
        } else {
            releaseDirectWalk();
            cancelPathingIfSafe(mod);
            if (target != null) {
                LookHelper.lookAt(mod, target.getEyePos());
            }
            setDebugState("Waiting for " + request.animalSpecies().id() + " #" + targetId + " to enter pen");
        }
    }

    private void tickDetachLead(AltoClef mod,
                                int targetId,
                                List<Entity> liveContained,
                                List<Entity> liveOutside,
                                long tick) {
        Entity target = findEntityById(targetId, liveContained);
        if (target == null) target = findEntityById(targetId, liveOutside);
        if (target == null) {
            return;
        }
        BotClientBridge.setInputOverride(Input.SNEAK, false);
        // Empty / non-lead / non-feed hand when detaching.
        if (mod.getPlayer().getMainHandStack().isOf(Items.LEAD)) {
            mod.getSlotHandler().forceDeequip(st -> st.isOf(Items.LEAD));
        }
        HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());

        double reach = Math.min(3.0, mod.getModSettings().getEntityReachRange());
        if (target.squaredDistanceTo(mod.getPlayer()) > reach * reach) {
            stepDirectlyToward(mod, target.getPos());
            return;
        }
        releaseDirectWalk();
        cancelPathingIfSafe(mod);
        LookHelper.lookAt(mod, target.getEyePos());
        if (tick - lastInteractTick < INTERACT_COOLDOWN_TICKS) {
            return;
        }
        lastInteractTick = tick;
        setDebugState("Detaching lead from " + request.animalSpecies().id() + " #" + targetId);
        mod.getController().interactEntity(mod.getPlayer(), target, Hand.MAIN_HAND);
        mod.getPlayer().swingHand(Hand.MAIN_HAND);
    }

    private void tickSettleAfterDetach(AltoClef mod, long tick) {
        // Step briefly toward any dropped lead item inside the pen to pick it up before exiting!
        ItemEntity droppedLead = null;
        double bestDistSq = 16.0;
        for (Entity e : BotClientBridge.entities()) {
            if (!e.isAlive() || !(e instanceof ItemEntity ie)) continue;
            if (!pen.containsPoint(e.getX(), e.getY(), e.getZ())) continue;
            //#if MC >= 260000
            //$$ boolean isLead = ie.getItem().is(Items.LEAD);
            //#else
            boolean isLead = ie.getStack().isOf(Items.LEAD);
            //#endif
            if (!isLead) continue;
            double d2 = e.squaredDistanceTo(mod.getPlayer());
            if (d2 < bestDistSq) {
                bestDistSq = d2;
                droppedLead = ie;
            }
        }
        if (droppedLead != null && bestDistSq > 0.6 * 0.6) {
            stepDirectlyToward(mod, droppedLead.getPos());
            setDebugState("Collecting dropped lead inside pen");
        } else {
            releaseDirectWalk();
            cancelPathingIfSafe(mod);
            setDebugState("Settling inside pen after lead detach");
        }
    }

    private void tickExitPen(AltoClef mod, long tick) {
        HusbandrySpeciesHelper.deequipFeed(mod, request.animalSpecies());
        if (gateExterior == null) {
            releaseDirectWalk();
            return;
        }
        // Step straight through the open gate to gateExterior (short doorway step, zero lag!).
        Vec3d target = new Vec3d(gateExterior.getX() + 0.5, gateExterior.getY() + 0.5, gateExterior.getZ() + 0.5);
        double distToGateCenterSq = primaryGate == null ? 0.0
                : mod.getPlayer().getPos().squaredDistanceTo(primaryGate.getX() + 0.5, primaryGate.getY(), primaryGate.getZ() + 0.5);
        // If we are deep in the pen and not lined up with the gate yet, align with gateInterior first!
        if (gateInterior != null && distToGateCenterSq > 2.2 * 2.2) {
            double distIntSq = mod.getPlayer().getPos().squaredDistanceTo(
                    gateInterior.getX() + 0.5, gateInterior.getY(), gateInterior.getZ() + 0.5);
            if (distIntSq > 0.7 * 0.7) {
                cancelPathingIfSafe(mod);
                stepDirectlyToward(mod, new Vec3d(gateInterior.getX() + 0.5, gateInterior.getY() + 0.5, gateInterior.getZ() + 0.5));
                setDebugState("Aligning with pen gate interior to exit");
                return;
            }
        }
        cancelPathingIfSafe(mod);
        stepDirectlyToward(mod, target);
        setDebugState("Stepping out of pen gate to close");
    }

    // ---- Controlled Culling Execution ----

    private void tickCullAnimal(AltoClef mod,
                                int targetId,
                                List<Entity> liveContained,
                                AnimalObservation.PenObservation snap,
                                long tick) {
        Entity target = findEntityById(targetId, liveContained);
        if (target == null) {
            setDebugState("Cull target #" + targetId + " not visible; recounting");
            return;
        }
        // Final runtime safety guard right before approaching/swinging!
        if (!target.isAlive()
                || HusbandrySpeciesHelper.isBaby(target)
                || HusbandrySpeciesHelper.isNamed(target)
                || HusbandrySpeciesHelper.isLeashedToPlayer(target, mod)
                || HusbandrySpeciesHelper.isLeashedToOther(target, mod)
                || !pen.containsPoint(target.getX(), target.getY(), target.getZ())) {
            cancelPathingIfSafe(mod);
            setDebugState("Safety guard: refusing to attack protected entity #" + targetId);
            return;
        }

        double reach = Math.min(3.0, mod.getModSettings().getEntityReachRange());
        double distSq = target.squaredDistanceTo(mod.getPlayer());
        boolean inRange = mod.getControllerExtras().inRange(target) && distSq <= reach * reach;

        if (!inRange) {
            cullUnreachableTicks++;
            boolean inside = isPlayerInsidePen(mod);
            if (inside) {
                setDebugState("Approaching cull target #" + targetId + " inside pen");
                pathToBlock(mod, target.getBlockPos(), 2, tick);
            } else {
                // Prefer exterior perimeter reach so the gate stays closed!
                // If we have species tempt feed and target hasn't come to the fence yet, briefly hold feed to lure it.
                if (cullUnreachableTicks > 20 && cullUnreachableTicks <= EXTERIOR_CULL_TEMPT_FALLBACK_TICKS
                        && snap.feedCount() > 0) {
                    HusbandrySpeciesHelper.equipFeed(mod, request.animalSpecies());
                } else {
                    HusbandrySpeciesHelper.equipSafeCullWeapon(mod, request.animalSpecies());
                }
                BlockPos standPos = chooseExteriorVantage(mod, target.getX(), target.getZ());
                setDebugState("Moving along pen perimeter to cull unmarked adult #" + targetId);
                double standDistSq = mod.getPlayer().getPos().squaredDistanceTo(
                        standPos.getX() + 0.5, standPos.getY(), standPos.getZ() + 0.5);
                if (standDistSq <= 1.2 * 1.2) {
                    // Press up against the exterior fence post so full 3.0-block entity reach covers the pen without opening the gate.
                    cancelPathingIfSafe(mod);
                    stepDirectlyToward(mod, target.getPos());
                } else {
                    releaseDirectWalk();
                    pathToBlock(mod, standPos, 0, tick);
                    if (!mod.getClientBaritone().getPathingBehavior().isPathing()) {
                        LookHelper.lookAt(mod, target.getEyePos());
                    }
                }
            }
            return;
        }

        cullUnreachableTicks = 0;
        releaseDirectWalk();
        cancelPathingIfSafe(mod);
        // Equip sweep-safe weapon (axe or bare hand — NEVER a sword!).
        HusbandrySpeciesHelper.equipSafeCullWeapon(mod, request.animalSpecies());
        if (HusbandrySpeciesHelper.isSword(mod.getPlayer().getMainHandStack())) {
            setDebugState("De-equipping sword to prevent sweep damage");
            return;
        }
        LookHelper.lookAt(mod, target.getEyePos());

        float cooldown = mod.getPlayer().getAttackCooldownProgress(0.5f);
        if (cooldown < 0.92f || (tick - lastAttackTick) < 6L) {
            setDebugState("Waiting attack cooldown for cull target #" + targetId);
            return;
        }
        lastAttackTick = tick;
        setDebugState("Culling unmarked adult " + request.animalSpecies().id() + " #" + targetId);
        BotClientBridge.attackEntity(target);
        mod.getPlayer().swingHand(Hand.MAIN_HAND);
    }

    // ---- Multi-Species Breeding Execution ----

    private void tickFeedAnimal(AltoClef mod,
                                int targetId,
                                List<Entity> liveContained,
                                int feedCountNow,
                                long tick) {
        Entity target = findEntityById(targetId, liveContained);
        if (target == null) {
            setDebugState("Target " + request.animalSpecies().id() + " #" + targetId + " temporarily out of view");
            return;
        }
        if (!StorageHelper.isPlayerInventoryOpen()) {
            StorageHelper.closeScreen();
        }
        HusbandrySpeciesHelper.equipFeed(mod, request.animalSpecies());

        double reach = Math.min(3.0, mod.getModSettings().getEntityReachRange());
        double distSq = target.squaredDistanceTo(mod.getPlayer());
        boolean inRange = mod.getControllerExtras().inRange(target) && distSq <= reach * reach;

        if (!inRange) {
            setDebugState("Approaching " + request.animalSpecies().id() + " #" + targetId + " along pen perimeter");
            boolean inside = isPlayerInsidePen(mod);
            BlockPos standPos = inside
                    ? target.getBlockPos()
                    : chooseExteriorVantage(mod, target.getX(), target.getZ());
            pathToBlock(mod, standPos, inside ? 2 : 0, tick);
            if (!mod.getClientBaritone().getPathingBehavior().isPathing()) {
                LookHelper.lookAt(mod, target.getEyePos());
            }
            return;
        }

        cancelPathingIfSafe(mod);
        LookHelper.lookAt(mod, target.getEyePos());

        if (tick - lastInteractTick < INTERACT_COOLDOWN_TICKS) {
            setDebugState("Preparing to feed " + request.animalSpecies().id() + " #" + targetId);
            return;
        }

        if (!HusbandrySpeciesHelper.equipFeed(mod, request.animalSpecies())) {
            setDebugState("Equipping feed for " + request.animalSpecies().id() + " #" + targetId);
            return;
        }

        lastInteractTick = tick;
        session.recordFeedAttempt(targetId, feedCountNow, tick);
        setDebugState("Feeding " + request.animalSpecies().id() + " #" + targetId);
        mod.getController().interactEntity(mod.getPlayer(), target, Hand.MAIN_HAND);
    }

    // ---- Client-Visible Snapshot Capture ----

    private AnimalObservation.PenObservation capturePenObservation(AltoClef mod,
                                                                   long tick,
                                                                   List<Entity> outContained,
                                                                   List<Entity> outOutside) {
        boolean allLoaded = true;
        for (long chunkKey : pen.requiredChunkKeys()) {
            int cx = PenBounds.unpackX(chunkKey);
            int cz = PenBounds.unpackZ(chunkKey);
            BlockPos probe = new BlockPos(cx * 16 + 8, pen.minY(), cz * 16 + 8);
            if (!mod.getChunkTracker().isChunkLoaded(probe)) {
                allLoaded = false;
                break;
            }
        }

        double dx = mod.getPlayer().getX() - pen.centerX();
        double dy = mod.getPlayer().getY() - pen.centerY();
        double dz = mod.getPlayer().getZ() - pen.centerZ();
        boolean inObsRange = (dx * dx + dy * dy + dz * dz) <= MAX_OBSERVATION_RANGE * MAX_OBSERVATION_RANGE;
        boolean playerInside = isPlayerInsidePen(mod);
        boolean hasGate = primaryGate != null;
        boolean gateOpen = hasGate && allLoaded && HusbandrySpeciesHelper.isFenceGateOpen(mod, primaryGate);

        List<AnimalObservation> contained = new ArrayList<>();
        List<AnimalObservation> outside = new ArrayList<>();
        AnimalSpecies species = request.animalSpecies();
        double outsideMaxSq = OUTSIDE_SEARCH_RADIUS * OUTSIDE_SEARCH_RADIUS;

        if (allLoaded && inObsRange) {
            for (Entity entity : BotClientBridge.entities()) {
                if (!HusbandrySpeciesHelper.matchesSpecies(entity, species) || !entity.isAlive()) {
                    continue;
                }
                boolean inside = pen.containsPoint(entity.getX(), entity.getY(), entity.getZ());
                boolean leashedToPlayer = HusbandrySpeciesHelper.isLeashedToPlayer(entity, mod);
                if (!inside && !leashedToPlayer) {
                    double edx = entity.getX() - pen.centerX();
                    double edy = entity.getY() - pen.centerY();
                    double edz = entity.getZ() - pen.centerZ();
                    if (edx * edx + edy * edy + edz * edz > outsideMaxSq) {
                        continue;
                    }
                }
                AnimalObservation obs = new AnimalObservation(
                        entity.getId(),
                        entity.getUuid(),
                        species,
                        entity.getX(),
                        entity.getY(),
                        entity.getZ(),
                        HusbandrySpeciesHelper.isBaby(entity),
                        entity.isAlive(),
                        HusbandrySpeciesHelper.isNamed(entity),
                        leashedToPlayer,
                        HusbandrySpeciesHelper.isLeashedToOther(entity, mod),
                        inside);
                if (inside) {
                    contained.add(obs);
                    outContained.add(entity);
                } else {
                    outside.add(obs);
                    outOutside.add(entity);
                }
            }
        }

        int feedCount = HusbandrySpeciesHelper.countFeed(mod, species);
        int leadCount = mod.getItemStorage().getItemCount(Items.LEAD);
        int observedDrops = (allLoaded && inObsRange)
                ? HusbandrySpeciesHelper.countObservedDrops(mod, species, pen)
                : 0;

        return new AnimalObservation.PenObservation(
                tick, allLoaded, inObsRange, playerInside, hasGate, gateOpen,
                feedCount, leadCount, observedDrops, contained, outside);
    }

    // ---- Geometry & Movement Helpers ----

    private boolean isPlayerInsidePen(AltoClef mod) {
        if (mod == null || mod.getPlayer() == null) return false;
        BlockPos p = mod.getPlayer().getBlockPos();
        return pen.containsBlockColumn(p.getX(), p.getZ())
                && p.getY() >= pen.minY() - 1 && p.getY() <= pen.maxY() + 2;
    }

    private static BlockPos pickPrimaryGate(PenBounds pen) {
        for (PenBounds.BlockKey gk : pen.gateBlocks()) {
            return new BlockPos(gk.x(), gk.y(), gk.z());
        }
        return null;
    }

    private static BlockPos computeGateInterior(PenBounds pen, BlockPos gate) {
        if (gate == null) return null;
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            int nx = gate.getX() + d[0];
            int nz = gate.getZ() + d[1];
            if (pen.containsBlockColumn(nx, nz)) {
                return new BlockPos(nx, gate.getY(), nz);
            }
        }
        return new BlockPos((int) Math.floor(pen.centerX()), pen.minY(), (int) Math.floor(pen.centerZ()));
    }

    private static BlockPos computeGateExterior(PenBounds pen, BlockPos gate, BlockPos interior) {
        if (gate == null || interior == null) return null;
        int dx = gate.getX() - interior.getX();
        int dz = gate.getZ() - interior.getZ();
        return new BlockPos(gate.getX() + dx, gate.getY(), gate.getZ() + dz);
    }

    /**
     * Picks an interior drop-off block straight inward along the gate's entry axis so leashed/tempted
     * animals are pulled squarely through the center of the doorway instead of diagonally into a fence corner.
     */
    private static BlockPos computeDeepInterior(PenBounds pen, BlockPos gate) {
        int cx = (int) Math.floor(pen.centerX());
        int cz = (int) Math.floor(pen.centerZ());
        if (gate == null) {
            return new BlockPos(cx, pen.minY(), cz);
        }
        BlockPos gateInt = computeGateInterior(pen, gate);
        if (gateInt != null) {
            int dx = Integer.signum(gateInt.getX() - gate.getX());
            int dz = Integer.signum(gateInt.getZ() - gate.getZ());
            if (dx != 0 || dz != 0) {
                BlockPos furthest = gateInt;
                for (int step = 1; step <= 8; step++) {
                    int nx = gateInt.getX() + dx * step;
                    int nz = gateInt.getZ() + dz * step;
                    if (pen.containsBlockColumn(nx, nz)) {
                        furthest = new BlockPos(nx, pen.minY(), nz);
                    } else {
                        break;
                    }
                }
                return furthest;
            }
        }
        return new BlockPos(cx, pen.minY(), cz);
    }

    private BlockPos chooseExteriorVantage(AltoClef mod, double targetX, double targetZ) {
        BlockPos best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        int y = pen.minY();

        for (int x = pen.minX() - 2; x <= pen.maxX() + 2; x++) {
            for (int z = pen.minZ() - 2; z <= pen.maxZ() + 2; z++) {
                if (pen.containsBlockColumn(x, z)) continue;
                if (pen.isProtectedPerimeter(x, y, z)) continue;

                boolean adjacentToPerimeter =
                        pen.isProtectedPerimeter(x + 1, y, z)
                                || pen.isProtectedPerimeter(x - 1, y, z)
                                || pen.isProtectedPerimeter(x, y, z + 1)
                                || pen.isProtectedPerimeter(x, y, z - 1);
                if (!adjacentToPerimeter) continue;

                boolean adjacentToGate =
                        pen.isGate(x + 1, y, z) || pen.isGate(x - 1, y, z)
                                || pen.isGate(x, y, z + 1) || pen.isGate(x, y, z - 1);

                BlockPos cand = findStandableY(mod, x, y, z);
                if (cand == null) continue;

                double ddx = (cand.getX() + 0.5) - targetX;
                double ddz = (cand.getZ() + 0.5) - targetZ;
                double score = ddx * ddx + ddz * ddz + (adjacentToGate ? 4.0 : 0.0);
                if (score < bestDistSq) {
                    bestDistSq = score;
                    best = cand;
                }
            }
        }
        if (best != null) {
            return best;
        }
        return gateExterior != null
                ? gateExterior
                : new BlockPos(pen.minX() - 2, pen.minY(), (pen.minZ() + pen.maxZ()) / 2);
    }

    private static BlockPos findStandableY(AltoClef mod, int x, int baseY, int z) {
        int[] offsets = {0, 1, -1};
        for (int dy : offsets) {
            BlockPos feet = new BlockPos(x, baseY + dy, z);
            if (!mod.getChunkTracker().isChunkLoaded(feet)) continue;
            BlockState feetState = mod.getWorld().getBlockState(feet);
            BlockState headState = mod.getWorld().getBlockState(feet.up());
            BlockState belowState = mod.getWorld().getBlockState(feet.down());
            if (PenDetector.isFenceOrWall(feetState) || PenDetector.isFenceOrWall(headState)) continue;
            if (!isAirOrNonSolid(feet, feetState) || !isAirOrNonSolid(feet.up(), headState)) continue;
            if (!isAirOrNonSolid(feet.down(), belowState) && !PenDetector.isFenceOrWall(belowState)) {
                return feet;
            }
        }
        return null;
    }

    private static boolean isAirOrNonSolid(BlockPos pos, BlockState state) {
        if (state == null || state.isAir()) return true;
        return !WorldHelper.isSolidBlock(pos);
    }

    private void stepDirectlyToward(AltoClef mod, Vec3d target) {
        LookHelper.lookAt(mod, new Vec3d(target.x, mod.getPlayer().getEyeY(), target.z));
        BotClientBridge.setInputOverride(Input.SPRINT, false);
        BotClientBridge.setInputOverride(Input.SNEAK, false);
        BotClientBridge.setInputOverride(Input.MOVE_FORWARD, true);
    }

    private static void releaseDirectWalk() {
        BotClientBridge.setInputOverride(Input.MOVE_FORWARD, false);
        BotClientBridge.setInputOverride(Input.SNEAK, false);
    }

    private void pathToBlock(AltoClef mod, BlockPos goalPos, int range, long tick) {
        if (goalPos == null) return;
        double distSq = mod.getPlayer().getBlockPos().getSquaredDistance(goalPos);
        if (distSq <= (double) range * range + 0.25) {
            cancelPathingIfSafe(mod);
            return;
        }
        boolean goalChanged = activeMoveGoal == null || !activeMoveGoal.equals(goalPos);
        boolean active = mod.getClientBaritone().getCustomGoalProcess().isActive();
        if (!active || (goalChanged && tick - activeMoveGoalSetTick >= 10L)) {
            activeMoveGoal = goalPos.toImmutable();
            activeMoveGoalSetTick = tick;
            if (range <= 0) {
                mod.getClientBaritone().getCustomGoalProcess().setGoalAndPath(new GoalBlock(goalPos));
            } else {
                mod.getClientBaritone().getCustomGoalProcess().setGoalAndPath(new GoalNear(goalPos, range));
            }
        }
    }

    private static void cancelPathingIfSafe(AltoClef mod) {
        if (mod.getClientBaritone().getPathingBehavior().isPathing()
                && mod.getClientBaritone().getPathingBehavior().isSafeToCancel()) {
            mod.getClientBaritone().getPathingBehavior().cancelEverything();
        }
    }

    private static Entity findEntityById(int id, List<Entity> entities) {
        for (Entity e : entities) {
            if (e.getId() == id && e.isAlive()) {
                return e;
            }
        }
        return null;
    }

    private static boolean isFenceGate(AltoClef mod, BlockPos pos) {
        if (mod == null || mod.getWorld() == null || !mod.getChunkTracker().isChunkLoaded(pos)) {
            return false;
        }
        return mod.getWorld().getBlockState(pos).getBlock() instanceof FenceGateBlock;
    }

    private static long currentGameTick(AltoClef mod) {
        return mod.getWorld() != null ? mod.getWorld().getTime() : 0L;
    }

    private void syncTerminalTaskResult() {
        HusbandryOutcome out = session.outcome();
        if (out.isSuccess()) {
            if (getExplicitResult() != TaskResult.SUCCESS) {
                Debug.logMessage("HUSBANDRY COMPLETE: " + out);
                succeed();
            }
        } else if (out.isFailure()) {
            if (getExplicitResult() != TaskResult.FAILURE) {
                FailureReason reason = out.failureReason() != null ? out.failureReason() : FailureReason.UNKNOWN;
                Debug.logWarning("HUSBANDRY FAILED: " + out);
                setDebugState("Husbandry failed: " + out.detail());
                fail(reason, out.detail(), false);
            }
        }
    }

    @Override
    protected boolean isEqual(Task other) {
        if (other instanceof PenHusbandryTask task) {
            return request.equals(task.request) && pen.equals(task.pen);
        }
        return false;
    }

    @Override
    protected String toDebugString() {
        return "Husbandry " + request.describe() + " in pen " + pen.describe();
    }
}

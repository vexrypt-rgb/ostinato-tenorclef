package baritone.training.race;

// Ostinato: live every_block_item interact checklist. Walks a seeded yard and credits a step only
// when the world or a matching screen actually changes. Clicks go through ControlInput (look, use, attack);
// no packets, no processRightClickBlock.

import baritone.Baritone;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.utils.BaritoneProcessHelper;
import baritone.utils.player.ControlInput;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class RaceChecklistProcess extends BaritoneProcessHelper {

    public static final String NAME = "RaceChecklist";
    private static final int STEP_BUDGET = 600;
    private static final int SCAN = 24;
    private static RaceChecklistProcess INSTANCE;

    private final RaceProgress progress;
    private final List<String> families = new ArrayList<>();
    private final Set<String> done = new LinkedHashSet<>();
    private boolean running;
    private long ticks;
    private int familyIndex;
    private int actionIndex;
    private int stepTicks;
    private Phase phase = Phase.SEEK;
    private BlockPos target;
    private BlockPos pad;
    private boolean snapshotFamily;
    private boolean snapshotFlag;

    private enum Phase { SEEK, APPROACH, AIM, ACT, OBSERVE, CLOSE, NEXT, DONE }

    private RaceChecklistProcess(Baritone baritone) {
        super(baritone);
        CollectableCatalog catalog = CollectableCatalog.fromRegistry();
        this.progress = RaceProgress.start(catalog);
        this.families.addAll(RaceStages.INTERACT_FAMILIES);
    }

    public static RaceChecklistProcess instance() {
        return INSTANCE;
    }

    public static RaceChecklistProcess start(IBaritone baritone) {
        if (!(baritone instanceof Baritone concrete)) {
            throw new IllegalArgumentException("Baritone expected");
        }
        RaceCollectProcess collect = RaceCollectProcess.instance();
        if (collect != null && collect.running()) {
            throw new IllegalStateException("stop the collector before starting the checklist");
        }
        RaceChecklistProcess runner = INSTANCE;
        if (runner == null || !runner.running && runner.finished()) {
            runner = new RaceChecklistProcess(concrete);
            INSTANCE = runner;
        }
        runner.running = true;
        runner.phase = Phase.SEEK;
        runner.stepTicks = 0;
        runner.logDirect("every_block_item checklist: " + runner.families.size()
                + " families, " + runner.done.size() + " steps already done");
        return runner;
    }

    public RaceProgress progress() {
        return progress;
    }

    public RaceScore score() {
        progress.setTimeTicks(ticks);
        return progress.score();
    }

    public boolean running() {
        return running;
    }

    public boolean finished() {
        return !running && done.size() >= RaceStages.steps(RaceStages.INTERACT).size();
    }

    public int stepsDone() {
        return done.size();
    }

    public int stepsTotal() {
        return RaceStages.steps(RaceStages.INTERACT).size();
    }

    public void stop() {
        running = false;
        ControlInput.releaseAttack();
        if (ctx.player() != null && ctx.minecraft() != null && ctx.minecraft().gui.screen() != null) {
            ctx.player().closeContainer();
        }
    }

    @Override
    public boolean isActive() {
        return running;
    }

    @Override
    public boolean isTemporary() {
        return true;
    }

    @Override
    public double priority() {
        return 1.84;
    }

    @Override
    public String displayName0() {
        return NAME + " " + done.size() + "/" + stepsTotal();
    }

    @Override
    public void onLostControl() {
        // Ostinato: temporary; stop() owns cleanup.
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (!running || ctx.player() == null || ctx.world() == null) {
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        ticks++;
        stepTicks++;
        if (familyIndex >= families.size()) {
            finish();
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        String family = families.get(familyIndex);
        String[] actions = InteractObserver.actions(family);
        if (actionIndex >= actions.length) {
            familyIndex++;
            actionIndex = 0;
            phase = Phase.SEEK;
            target = pad = null;
            stepTicks = 0;
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        String action = actions[actionIndex];
        String step = InteractObserver.step(family, action);
        if (done.contains(step)) {
            actionIndex++;
            phase = Phase.SEEK;
            stepTicks = 0;
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        if (stepTicks > STEP_BUDGET) {
            progress.addFailures(1);
            logDirect("every_block_item checklist: timeout " + step);
            actionIndex++;
            phase = Phase.SEEK;
            target = null;
            stepTicks = 0;
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        return drive(family, action, step, calcFailed);
    }

    private PathingCommand drive(String family, String action, String step, boolean calcFailed) {
        if (phase == Phase.SEEK) {
            if ("place".equals(action) && pad != null) {
                target = pad;
            } else {
                target = find(family);
                if (target != null) {
                    pad = target;
                }
            }
            if (target == null) {
                if (stepTicks % 40 == 1) {
                    logDirect("every_block_item checklist: no " + family + " in range for " + step);
                }
                return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
            }
            phase = Phase.APPROACH;
        }
        if (target == null) {
            phase = Phase.SEEK;
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        if (phase == Phase.APPROACH) {
            if (calcFailed) {
                logDirect("every_block_item checklist: path failed for " + step);
            }
            if (!closeEnough()) {
                return new PathingCommand(new GoalNear(target, 2), PathingCommandType.SET_GOAL_AND_PATH);
            }
            snapshot();
            phase = Phase.AIM;
        }
        if (phase == Phase.AIM || phase == Phase.ACT) {
            aim();
            if (!aimed()) {
                return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
            }
            phase = Phase.ACT;
            act(action, family);
            phase = Phase.OBSERVE;
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        if (phase == Phase.OBSERVE) {
            if ("break".equals(action) && !air(target)) {
                act(action, family);
                return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
            }
            ControlInput.releaseAttack();
            if (observed(family, action)) {
                progress.complete(RaceStages.INTERACT, step);
                done.add(step);
                logDirect("every_block_item checklist: done " + step + " (" + done.size() + "/" + stepsTotal() + ")");
                phase = Phase.CLOSE;
            }
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        if (phase == Phase.CLOSE) {
            if (ctx.minecraft() != null && ctx.minecraft().gui.screen() != null) {
                ctx.player().closeContainer();
                return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
            }
            phase = Phase.NEXT;
        }
        actionIndex++;
        phase = Phase.SEEK;
        if (!"place".equals(action)) {
            // keep pad; after break the pad is the hole we fill on place
        }
        if ("place".equals(action) || "break".equals(action) && air(target)) {
            // pad stays
        }
        stepTicks = 0;
        return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
    }

    private void finish() {
        logDirect("every_block_item checklist finished " + done.size() + "/" + stepsTotal() + " " + score().summary());
        stop();
    }

    private boolean closeEnough() {
        BetterBlockPos feet = ctx.playerFeet();
        return feet.distSqr(target) <= 12.0;
    }

    private void aim() {
        BlockPos lookAt = "place".equals(currentAction()) && air(target) ? target.below() : target;
        Vec3 dest = Vec3.atCenterOf(lookAt);
        if ("place".equals(currentAction()) && air(target)) {
            dest = Vec3.atCenterOf(lookAt).add(0, 0.5, 0);
        }
        Rotation rot = RotationUtils.calcRotationFromVec3d(ctx.playerHead(), dest,
                new Rotation(ctx.player().getYRot(), ctx.player().getXRot()));
        ControlInput.look(rot.getYaw(), rot.getPitch());
    }

    private boolean aimed() {
        BlockPos want = "place".equals(currentAction()) && air(target) ? target.below() : target;
        return ctx.getSelectedBlock().orElse(null) != null && want.equals(ctx.getSelectedBlock().orElse(null));
    }

    private String currentAction() {
        if (familyIndex >= families.size()) {
            return "";
        }
        String[] actions = InteractObserver.actions(families.get(familyIndex));
        return actionIndex < actions.length ? actions[actionIndex] : "";
    }

    private void snapshot() {
        BlockState state = ctx.world().getBlockState(target);
        snapshotFamily = familyOf(state).equals(families.get(familyIndex));
        snapshotFlag = flag(state);
    }

    private void act(String action, String family) {
        var hit = ctx.objectMouseOver();
        BlockHitResult blockHit = hit instanceof BlockHitResult bh && bh.getType() == HitResult.Type.BLOCK ? bh : null;
        switch (action) {
            case "use" -> {
                if (blockHit != null) {
                    ControlInput.useBlock(blockHit);
                }
            }
            case "break" -> {
                ControlInput.breakBlock(target);
                ControlInput.holdAttack(true);
            }
            case "place" -> {
                selectItem(family);
                if (blockHit != null) {
                    ControlInput.useBlock(blockHit);
                }
            }
            default -> { }
        }
    }

    private boolean observed(String family, String action) {
        BlockState state = ctx.world().getBlockState(target);
        boolean nowFamily = familyOf(state).equals(family);
        boolean nowAir = air(target);
        return switch (action) {
            case "use" -> InteractObserver.used(family, flag(state) != snapshotFlag, matchingScreen(family),
                    ctx.player().isSleeping());
            case "break" -> InteractObserver.broken(snapshotFamily, nowAir);
            case "place" -> InteractObserver.placed(!snapshotFamily || wasAirPad(), nowFamily);
            default -> false;
        };
    }

    private boolean wasAirPad() {
        return pad != null && air(pad) || !snapshotFamily;
    }

    private boolean matchingScreen(String family) {
        if (ctx.player() == null) {
            return false;
        }
        var menu = ctx.player().containerMenu;
        var screen = ctx.minecraft() == null ? null : ctx.minecraft().gui.screen();
        boolean open = screen instanceof AbstractContainerScreen;
        return switch (family) {
            case "chest" -> open && menu instanceof ChestMenu;
            case "furnace" -> open && menu instanceof FurnaceMenu;
            case "crafting" -> open && menu instanceof CraftingMenu;
            default -> false;
        };
    }

    private boolean flag(BlockState state) {
        if (state.hasProperty(BlockStateProperties.OPEN) && Boolean.TRUE.equals(state.getValue(BlockStateProperties.OPEN))) {
            return true;
        }
        return state.hasProperty(BlockStateProperties.POWERED) && Boolean.TRUE.equals(state.getValue(BlockStateProperties.POWERED));
    }

    private boolean air(BlockPos pos) {
        return pos != null && ctx.world().getBlockState(pos).isAir();
    }

    private void selectItem(String family) {
        Item item = itemOf(family);
        var inv = ctx.player().getInventory();
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).is(item)) {
                ControlInput.selectSlot(ctx, i);
                return;
            }
        }
    }

    private static Item itemOf(String family) {
        String path = switch (family) {
            case "door" -> "oak_door";
            case "button" -> "oak_button";
            case "lever" -> "lever";
            case "chest" -> "chest";
            case "furnace" -> "furnace";
            case "crafting" -> "crafting_table";
            case "bed" -> "red_bed";
            default -> "air";
        };
        return BuiltInRegistries.ITEM.getValue(Identifier.withDefaultNamespace(path));
    }

    private BlockPos find(String family) {
        BetterBlockPos feet = ctx.playerFeet();
        BlockPos best = null;
        for (BlockPos cursor : BlockPos.betweenClosed(feet.offset(-SCAN, -4, -SCAN), feet.offset(SCAN, 4, SCAN))) {
            BlockState state = ctx.world().getBlockState(cursor);
            if (!family.equals(familyOf(state))) {
                continue;
            }
            if (state.getBlock() instanceof DoorBlock && state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER) {
                continue;
            }
            if (best == null || cursor.getY() < best.getY()
                    || cursor.getY() == best.getY() && cursor.distSqr(feet) < best.distSqr(feet)) {
                best = cursor.immutable();
            }
        }
        return best;
    }

    static String familyOf(BlockState state) {
        var block = state.getBlock();
        if (block instanceof DoorBlock) {
            return "door";
        }
        if (block instanceof ButtonBlock) {
            return "button";
        }
        if (block instanceof LeverBlock) {
            return "lever";
        }
        if (block == Blocks.CHEST) {
            return "chest";
        }
        if (block == Blocks.FURNACE) {
            return "furnace";
        }
        if (block == Blocks.CRAFTING_TABLE) {
            return "crafting";
        }
        if (block instanceof BedBlock) {
            return "bed";
        }
        return "";
    }
}

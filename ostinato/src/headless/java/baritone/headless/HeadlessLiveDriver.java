package baritone.headless;

import baritone.Baritone;
import baritone.altoclef.AltoClefSettings;
import baritone.api.Settings;
import baritone.api.context.BotContext;
import baritone.api.context.BotContextScope;
import baritone.api.pathing.goals.Goal;
import baritone.api.pathing.goals.GoalBlock;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.pathing.goals.GoalXZ;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.RayTraceUtils;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.api.utils.input.Input;
import baritone.api.utils.interfaces.IGoalRenderPos;
import baritone.pathing.kinematic.PlayerSim;
import baritone.pathing.path.PathExecutor;
import baritone.swarm.center.feed.BotFeed;
import net.minecraft.util.Mth;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

// Ostinato: tick-owned bridge between the protocol body, path executor and PlayerSim intents.
final class HeadlessLiveDriver implements HeadlessMovement.Driver {
    private static final boolean BOT_TRACE = Boolean.getBoolean("ostinato.botTrace");
    private final HeadlessBot bot;
    private final HeadlessPlayer player;
    private final HeadlessLevel level;
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet legitSeen = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private final HeadlessPlayerController controller;
    private final HeadlessPlayerContext context;
    private final HeadlessInputOverrideHandler input = new HeadlessInputOverrideHandler();
    private final HeadlessLookBehavior look;
    private final HeadlessBaritone host;
    private final HeadlessCombat combat;
    /** Ostinato: PvpProcess on this bot (the client's own process), and its hands. */
    private final HeadlessPvp pvp;
    /** Ostinato: the predictive physics engine, hosted by this bot (see HeadlessPredictivePhysics). */
    private final HeadlessPredictivePhysics physics;
    private final HeadlessCraft craft;
    private volatile BlockPos mining;
    private int miningTicks;
    private int miningNoHitTicks;
    private volatile String miningStatus = "idle";
    private volatile BlockPos placing;
    private int placeWait;
    private int placeOccludedTicks;
    private int placeAttempts;
    private boolean placeAimed;
    private volatile String placeStatus = "idle";
    /** When true, tickPlaceCommand keeps the already selected hotbar block instead of a throwaway. */
    private boolean placeHeldItem;
    /** Optional target block name for schematic placement (enables auto-approach &amp; matching hotbar selection). */
    private String placeWantBlock = "";
    /** When true, schematic placement requires an exact match for {@link #placeWantBlock} (no architectural fallback). */
    private boolean strictPlaceWant;
    private int agentRightClickCooldown;
    private boolean agentUsingItem;
    private int agentUsingTicks;
    private int agentUsingSlot = -1;
    private boolean agentClickRightBeforePath;
    // Ostinato: stay crouched across a partial-path A* wait and while hanging off a
    // placed 1-wide block. Clearing sneak on SUCCESS drops the bot into the gap.
    private boolean bridgeHold;
    // Ostinato: look packet is written after tickUse. Remember a re-aim so the next
    // tick can click it; Movement.update() would otherwise overwrite the look first
    // and we would re-aim forever without sending UseItemOn.
    private Rotation pendingPlaceLook;
    private Set<BlockPos> pendingPlaceWant;
    // Ostinato: last-sent body, set in sync() before tickUse. Place uses this AABB.
    private HeadlessMovement movement;
    /** The sim's y at the previous sync, for the fall distance. */
    private double lastSyncY = Double.NaN;
    /** Local vanilla air-supply mirror (decremented every tick eyes are in water, restored +4/tick when clear). */
    private int localAirSupply = 300;
    // Ostinato: one UseItemOn per dest until the prediction is rejected or the movement advances.
    private BlockPos sentPlaceDest;
    // Ostinato: the click is chosen before physics and sent after it, so UseItemOn
    // and the position packet share the post-sim pose (the vanilla client order).
    private BlockHitResult armedPlace;
    private long lastHoldPlaceLogMs;


    /** Down from the target first (click the top of the floor), then the four sides, then the ceiling. */
    private static final Direction[] SUPPORT_ORDER = {
            Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP
    };

    HeadlessLiveDriver(HeadlessBot bot, HeadlessPlayer player, HeadlessLevel level) {
        this.bot = bot;
        this.player = player;
        this.level = level;
        controller = new HeadlessPlayerController(bot, player, level);
        context = new HeadlessPlayerContext(player, level, controller);
        look = new HeadlessLookBehavior(player);
        // Ostinato parity: apply settings only to the current BotContext (never mutating another bot's Settings).
        applyClientBotSettings();
        if (BOT_TRACE) Baritone.settings().kinematicTrace.value = true; // Ostinato parity diagnostics only
        host = new HeadlessBaritone(context, new HeadlessBlockStateInterface(bot.chunks()), input, look);
        BotContext ctx = BotContextScope.currentOrNull();
        if (ctx != null) {
            ctx.setBaritone(host);
        }
        combat = new HeadlessCombat(bot, player, controller, host, bot.entities());
        HeadlessCombatInput combatInput = new HeadlessCombatInput(bot, player, level, controller, input);
        context.setCombat(combatInput, new HeadlessCombatWorld(bot));
        pvp = new HeadlessPvp(bot, host, combatInput);
        host.setPvpProcess(pvp::process);
        physics = new HeadlessPredictivePhysics(() -> level, () -> player, host.getHealthEstimator());
        bot.chunks().setChangeListener(physics);
        host.setPredictivePhysics(physics);
        craft = new HeadlessCraft(bot, player, controller, host, this);
        host.setInventorySupplier(bot::inventory);
        host.setBuilderDriver(new HeadlessBaritone.BuilderDriver() {
            @Override
            public void startExactPlace(BlockPos pos, String blockId) {
                placeExact(pos.getX(), pos.getY(), pos.getZ(), blockId);
            }

            @Override
            public void startMineAt(BlockPos pos) {
                mineAt(pos.getX(), pos.getY(), pos.getZ());
            }

            @Override
            public void cancelBuilderOps() {
                if (placing != null || mining != null) {
                    placing = null;
                    mining = null;
                    placeWantBlock = "";
                    strictPlaceWant = false;
                    placeStatus = "idle";
                    miningStatus = "idle";
                    host.getPathingBehavior().cancelEverything();
                    input.clearAllKeys();
                }
            }

            @Override
            public boolean isBuilderBusy() {
                return placing != null || mining != null;
            }
        });
    }

    /**
     * Ostinato parity: mirror of TenorClef AltoClef.initializeBaritoneSettings on the real client bot, so planning
     * and execution choices start from the same settings. TenorClef-only hooks (end portal walking, bucket
     * placement) live in its own mixins and have no setting here.
     */
    static void applyClientBotSettings() {
        Settings s = Baritone.settings();
        s.freeLook.value = false;
        s.overshootTraverse.value = false;
        s.allowOvershootDiagonalDescend.value = true;
        s.allowInventory.value = true;
        // Ostinato: preserve per-bot allowParkour overrides when a BotContext is bound
        // (Settings.allowParkour already defaults to false on fresh BotContext instances).
        if (!BotContextScope.isBound()) {
            s.allowParkour.value = false;
        }
        s.sprintJump.value = false;
        s.kinematicTravel.value = !"false".equals(System.getProperty("tenorclef.kinematic"));
        s.allowParkourAscend.value = false;
        s.allowParkourPlace.value = false;
        // Ostinato: the client bot never parkours, but the protocol bot's gate course needs it; opt in per run
        // with -Dostinato.allowParkour=true. Defaults stay the client bot's.
        if (Boolean.getBoolean("ostinato.allowParkour")) {
            s.allowParkour.value = true;
        }
        s.allowDiagonalDescend.value = false;
        s.costHeuristic.value = 4.5;
        s.allowDiagonalAscend.value = false;
        s.blocksToAvoid.value = new java.util.LinkedList<>(java.util.List.of(Blocks.FLOWERING_AZALEA, Blocks.AZALEA,
                Blocks.POWDER_SNOW, Blocks.BIG_DRIPLEAF, Blocks.BIG_DRIPLEAF_STEM, Blocks.CAVE_VINES,
                Blocks.CAVE_VINES_PLANT, Blocks.TWISTING_VINES, Blocks.TWISTING_VINES_PLANT, Blocks.SWEET_BERRY_BUSH,
                Blocks.WARPED_ROOTS, Blocks.VINE, Blocks.SHORT_GRASS, Blocks.FERN, Blocks.TALL_GRASS, Blocks.LARGE_FERN,
                Blocks.SMALL_AMETHYST_BUD, Blocks.MEDIUM_AMETHYST_BUD, Blocks.LARGE_AMETHYST_BUD,
                Blocks.AMETHYST_CLUSTER, Blocks.SCULK, Blocks.SCULK_VEIN));
        s.blocksToAvoidBreaking.value.add(Blocks.NETHER_PORTAL);
        s.blocksToDisallowBreaking.value.add(Blocks.NETHER_PORTAL);
        java.util.List<Item> throwaways = new java.util.ArrayList<>(s.acceptableThrowawayItems.value);
        for (Item plank : java.util.List.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS, Items.SPRUCE_PLANKS, Items.DARK_OAK_PLANKS)) {
            if (!throwaways.contains(plank)) {
                throwaways.add(plank);
            }
        }
        s.acceptableThrowawayItems.value = throwaways;
        s.fadePath.value = true;
        s.mineScanDroppedItems.value = false;
        s.mineDropLoiterDurationMSThanksLouca.value = 0L;
        s.randomLooking.value = 0.0;
        s.randomLooking113.value = 0.0;
        s.failureTimeoutMS.reset();
        s.planAheadFailureTimeoutMS.reset();
        s.movementTimeoutTicks.reset();
    }

    /** True while a goal is queued, a mine is waiting on a break, or a place command is in progress. */
    boolean controlsMovement() {
        return host.getPathingBehavior().isPathing() || mining != null || placing != null
                || combat.active() || craft.active();
    }

    HeadlessBaritone baritone() {
        return host;
    }

    HeadlessPlayerController controller() {
        return controller;
    }

    HeadlessPlayer player() {
        return player;
    }

    HeadlessPlayerContext context() {
        return context;
    }

    HeadlessLookBehavior look() {
        return look;
    }

    void gotoBlock(int x, int y, int z) {
        cancel();
        host.getPathingBehavior().gotoGoal(new GoalBlock(x, y, z));
    }

    void gotoXZ(int x, int z) {
        cancel();
        host.getPathingBehavior().gotoGoal(new GoalXZ(x, z));
    }

    long lastPathMs() {
        return host.getPathingBehavior().lastSearchMs();
    }

    String processName() {
        if (mining != null) {
            return "Mine";
        }
        if (placing != null) {
            return "Place";
        }
        if (combat.active()) {
            return "Combat";
        }
        if (craft.active()) {
            return "Craft";
        }
        if (host.getPathingBehavior().isPathing()) {
            return "Goto";
        }
        return "idle";
    }

    BotFeed.Route pathRouteSnapshot() {
        HeadlessPathingBehavior pb = host.getPathingBehavior();
        Goal goal = pb.getGoal();
        var cur = pb.getCurrent();
        String state = pb.planning() ? "calculating" : (cur != null ? "pathing" : "idle");
        int[] goalPos = null;
        double dist = -1;
        if (goal instanceof IGoalRenderPos g) {
            BlockPos gp = g.getGoalPos();
            goalPos = new int[]{gp.getX(), gp.getY(), gp.getZ()};
            dist = Math.sqrt(gp.distSqr(player.blockPosition()));
        } else if (goal instanceof GoalXZ gxz) {
            goalPos = new int[]{gxz.getX(), player.getBlockY(), gxz.getZ()};
            double dx = gxz.getX() - player.getX();
            double dz = gxz.getZ() - player.getZ();
            dist = Math.sqrt(dx * dx + dz * dz);
        }
        java.util.List<int[]> nodes = new java.util.ArrayList<>();
        int posIdx = 0;
        int len = 0;
        if (cur != null && cur.getPath() != null) {
            posIdx = cur.getPosition();
            var all = cur.getPath().positions();
            len = all.size();
            for (int i = Math.max(0, posIdx); i < len && nodes.size() < BotFeed.MAX_NODES; i++) {
                BetterBlockPos n = all.get(i);
                nodes.add(new int[]{n.x, n.y, n.z});
            }
        }
        return new BotFeed.Route(state, goal == null ? "" : goal.toString(), goalPos, dist, posIdx, len, nodes);
    }

    /**
     * Ostinato: {@code #pvp}. The client's own PvpProcess on this bot: {@code name} fights that player, "@players" every
     * other player in range, "@hostiles" mobs, "@stop" ends it. The fight mirror (remote entities interpolated and
     * ticked, own timers) is on for as long as a fight runs.
     */
    void pvp(String name) {
        cancel();
        if ("@stop".equals(name)) {
            bot.entities().setMirror(false);
            return;
        }
        bot.entities().setMirror(true);
        if ("@hostiles".equals(name)) {
            pvp.startHostiles();
        } else if ("@mobs".equals(name)) {
            pvp.startSurvivalMobs();
        } else {
            pvp.start("@players".equals(name) ? null : name);
        }
    }

    HeadlessPvp pvpGlue() {
        return pvp;
    }

    boolean pvpActive() {
        return pvp.active();
    }

    // Ostinato: fight matching monsters (or a type like "zombie") until none remain.
    void kill(String typeFilter) {
        cancel();
        combat.start(typeFilter);
    }

    void container(HeadlessCommands.Parsed parsed) {
        switch (parsed.kind()) {
            case CRAFT -> {
                var item = HeadlessRecipes.resolve(parsed.text());
                if (item == null) {
                    throw new IllegalArgumentException("unknown item " + parsed.text());
                }
                cancelMovement();
                craft.startCraft(item, parsed.x());
            }
            case SMELT -> {
                var item = HeadlessRecipes.resolve(parsed.text());
                if (item == null) {
                    throw new IllegalArgumentException("unknown item " + parsed.text());
                }
                cancelMovement();
                craft.startSmelt(item, Items.COAL, parsed.x());
            }
            case CHEST -> {
                var item = HeadlessRecipes.resolve(parsed.text());
                if (item == null) {
                    throw new IllegalArgumentException("unknown item " + parsed.text());
                }
                cancelMovement();
                craft.startChest(parsed.y() == 0, item, parsed.x());
            }
            case DROP -> {
                var item = HeadlessRecipes.resolve(parsed.text());
                if (item == null) {
                    throw new IllegalArgumentException("unknown item " + parsed.text());
                }
                cancelMovement();
                craft.startDrop(item, parsed.x());
            }
            case PICKUP -> {
                var item = parsed.text().isEmpty() ? null : HeadlessRecipes.resolve(parsed.text());
                if (!parsed.text().isEmpty() && item == null) {
                    throw new IllegalArgumentException("unknown item " + parsed.text());
                }
                cancelMovement();
                craft.startPickup(item);
            }
            case EQUIP -> {
                var item = parsed.text().isEmpty() ? null : HeadlessRecipes.resolve(parsed.text());
                if (!parsed.text().isEmpty() && item == null) {
                    throw new IllegalArgumentException("unknown item " + parsed.text());
                }
                cancelMovement();
                craft.startEquip(item);
            }
            default -> throw new IllegalArgumentException("not a container command: " + parsed.kind());
        }
        System.out.println("[HeadlessCraft] " + parsed.kind().name().toLowerCase() + " " + parsed.text());
    }

    void requestGoto(BlockPos pos) {
        host.getPathingBehavior().gotoGoal(new GoalGetToBlock(pos));
    }

    // Ostinato: stand on the block itself. Used for item pickup, where GoalGetToBlock
    // succeeds from an adjacent tile that is still outside vanilla pickup range.
    void requestStandOn(BlockPos pos) {
        if (host.getPathingBehavior().isPathing() || host.getPathingBehavior().planning()) {
            return;
        }
        host.getPathingBehavior().gotoGoal(new GoalBlock(pos.getX(), pos.getY(), pos.getZ()));
    }

    void requestPlace(BlockPos pos) {
        mining = null;
        miningStatus = "idle";
        placing = pos;
        placeWait = 0;
        placeAttempts = 0;
        placeAimed = false;
        placeHeldItem = true;
        placeStatus = "placing " + placing;
    }

    boolean isPlacing() {
        return placing != null;
    }

    void cancel() {
        craft.cancel();
        combat.cancel();
        pvp.cancel();
        mining = null;
        miningStatus = "idle";
        placing = null;
        placeStatus = "idle";
        placeAimed = false;
        placeAttempts = 0;
        placeHeldItem = false;
        placeWantBlock = "";
        strictPlaceWant = false;
        agentUsingItem = false;
        pendingPlaceLook = null;
        pendingPlaceWant = null;
        sentPlaceDest = null;
        host.getPathingBehavior().cancelEverything();
        host.getPathingBehavior().noteCancelled();
        controller.resetBlockRemoving();
        controller.abandonPlace();
        input.clearAllKeys();
    }

    /** Stop pathing, mining, placing and combat, but leave a running craft/smelt/chest task. */
    private void cancelMovement() {
        combat.cancel();
        pvp.cancel();
        mining = null;
        miningStatus = "idle";
        placing = null;
        placeStatus = "idle";
        placeAimed = false;
        placeAttempts = 0;
        placeHeldItem = false;
        placeWantBlock = "";
        strictPlaceWant = false;
        agentUsingItem = false;
        pendingPlaceLook = null;
        pendingPlaceWant = null;
        sentPlaceDest = null;
        host.getPathingBehavior().cancelEverything();
        host.getPathingBehavior().noteCancelled();
        controller.resetBlockRemoving();
        input.clearAllKeys();
    }

    /**
     * Ostinato: place one throwaway (or {@code wantBlock} with auto-approach) into {@code (x, y, z)} against an
     * adjacent sturdy face. The first owned tick only aims, so the look packet is on the wire before UseItemOn.
     */
    void place(int x, int y, int z) {
        place(x, y, z, "");
    }

    void place(int x, int y, int z, String wantBlock) {
        placeInternal(x, y, z, wantBlock, false);
    }

    void placeExact(int x, int y, int z, String wantBlock) {
        placeInternal(x, y, z, wantBlock, true);
    }

    private void placeInternal(int x, int y, int z, String wantBlock, boolean strict) {
        if (placing != null && placing.getX() == x && placing.getY() == y && placing.getZ() == z) {
            return; // Keep active approach/aim/click in flight rather than restarting every poll
        }
        cancel();
        placing = new BlockPos(x, y, z);
        placeWait = 0;
        placeOccludedTicks = 0;
        placeAttempts = 0;
        placeAimed = false;
        placeWantBlock = wantBlock == null ? "" : wantBlock.trim();
        strictPlaceWant = strict;
        placeStatus = "placing " + placing;
    }

    // Ostinato: a bounded nearest-loaded-block operation, respecting legitMine line-of-sight when enabled.
    void mine(String block) {
        cancel();
        String id = block.contains(":") ? block : "minecraft:" + block;
        BlockPos feet = player.blockPosition();
        java.util.List<BlockPos> candidates = new java.util.ArrayList<>();
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        int minY = level.getMinY();
        int maxY = minY + level.getHeight() - 1;
        for (int x = feet.getX() - 64; x <= feet.getX() + 64; x++) {
            for (int z = feet.getZ() - 64; z <= feet.getZ() + 64; z++) {
                if (!level.isLoaded(probe.set(x, feet.getY(), z))) continue;
                for (int y = Math.max(minY, feet.getY() - 8);
                     y <= Math.min(maxY, feet.getY() + 8); y++) {
                    probe.set(x, y, z);
                    var state = level.getBlockState(probe);
                    if (state.isAir() || !BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(id)
                            || state.getDestroySpeed(level, probe) < 0) continue;
                    candidates.add(probe.immutable());
                }
            }
        }
        if (Baritone.settings().legitMine.value || baritone.legit.LegitTargets.active()) {
            Vec3 eye = player.getEyePosition(1.0F);
            candidates = baritone.legit.LegitTargets.select(
                    candidates, legitSeen, new HeadlessSeenView(bot.chunks()), eye.x, eye.y, eye.z, true);
        }
        double best = Double.POSITIVE_INFINITY;
        BlockPos bestPos = null;
        for (BlockPos cand : candidates) {
            double dx = cand.getX() - feet.getX();
            double dy = cand.getY() - feet.getY();
            double dz = cand.getZ() - feet.getZ();
            // Prefer ground-level trunk bases over high canopy logs
            double yPenalty = dy > 3 ? (dy - 3) * 16.0 : 0.0;
            double distance = dx * dx + dy * dy * 2.0 + dz * dz + yPenalty;
            if (distance < best) {
                best = distance;
                bestPos = cand;
            }
        }
        if (bestPos == null) throw new IllegalArgumentException("No breakable loaded " + id + " within 64 horizontal / 8 vertical blocks");
        mining = bestPos;
        miningTicks = 0;
        miningNoHitTicks = 0;
        miningStatus = "approaching " + mining;
        host.getPathingBehavior().gotoGoal(new GoalGetToBlock(mining));
    }

    /** Vanilla targeted block break at (x, y, z) for clearing plot obstacles or excavating Backrooms rooms. */
    void mineAt(int x, int y, int z) {
        cancel();
        BlockPos target = new BlockPos(x, y, z);
        if (!level.isLoaded(target)) {
            return;
        }
        var state = level.getBlockState(target);
        if (state.isAir() || state.getDestroySpeed(level, target) < 0) {
            return;
        }
        mining = target;
        miningTicks = 0;
        miningNoHitTicks = 0;
        miningStatus = "approaching " + mining;
        host.getPathingBehavior().gotoGoal(new GoalGetToBlock(mining));
    }

    @Override
    public HeadlessMovement.Step tick(HeadlessBot bot, HeadlessMovement movement) {
        // Ostinato: activeAgent.onTick() ran earlier in HeadlessBot.tickOnce() and may have called
        // look.updateTarget(...). Snapshot that pending quantized look before sync(movement) copies
        // the previous tick's movement yaw/pitch back onto player.
        boolean agentLookUpdated = look.isUpdated();
        float agentYaw = player.getYRot();
        float agentPitch = player.getXRot();
        sync(movement);
        if (agentLookUpdated) {
            look.restoreRawPose(agentYaw, agentPitch);
        }
        controller.tickPendingPlace();
        controller.syncHeldItem();
        bot.applyAttributeUpdates(player);
        // Ostinato: during #pvp / @mobs fights, pvpTickBody runs the full vanilla HeadlessSelfMirror.tick(player).
        // Outside combat, advance only the O(1) timers (zero physics/collision/entity-push overhead across 22 bots).
        boolean pvpOn = pvp.active();
        if (!pvpOn) {
            player.tickAttackStrength();
            player.tickCount++;
            player.getCooldowns().tick();
            if (player.hurtTime > 0) {
                player.hurtTime--;
            }
        }
        if (combat.active()) {
            combat.tick();
        }
        if (pvpOn) {
            pvpTick(movement);
        }
        if (craft.active()) {
            craft.tick();
        }
        boolean owns = host.getPathingBehavior().isPathing() || mining != null || placing != null
                || combat.active() || pvpOn || craft.active();
        // Snapshot TenorClef's CLICK_RIGHT before PathExecutor.tick() calls input.clearAllKeys(),
        // so FoodChain / consumable item use can eat cleanly without PathExecutor swapping to a pickaxe.
        agentClickRightBeforePath = down(Input.CLICK_RIGHT);
        if (agentUsingItem && agentUsingSlot >= 0 && agentUsingSlot != player.getInventory().getSelectedSlot()) {
            player.stopUsingItem();
            agentUsingItem = false;
            agentUsingTicks = 0;
            agentUsingSlot = -1;
        }
        ItemStack preHeld = player.getMainHandItem();
        boolean holdingEdibleWhilePaused = AltoClefSettings.getInstance().isInteractionPaused()
                && !pvpOn && !combat.active()
                && !preHeld.isEmpty()
                && preHeld.has(net.minecraft.core.component.DataComponents.FOOD)
                && preHeld.getUseDuration(player) > 0
                && player.getFoodData().getFoodLevel() < 20;
        boolean eatingFoodPaused = holdingEdibleWhilePaused
                && (agentClickRightBeforePath || agentUsingItem);
        if (eatingFoodPaused) {
            controller.resetBlockRemoving();
            if (!agentUsingItem) {
                controller.processRightClick(player, level, InteractionHand.MAIN_HAND);
                agentUsingItem = true;
                agentUsingTicks = 0;
                agentUsingSlot = player.getInventory().getSelectedSlot();
            } else if (++agentUsingTicks >= 36) {
                player.stopUsingItem();
                agentUsingItem = false;
                agentUsingTicks = 0;
                agentUsingSlot = -1;
            }
            boolean tread = movement.sim().inWater() && (movement.sim().eyesInWater() || player.getAirSupply() < 240);
            return new HeadlessMovement.Step(1, player.getYRot(), player.getXRot(),
                    0, 0, false, tread, false, "eat");
        }
        if (!owns) {
            if (agentRightClickCooldown > 0) {
                agentRightClickCooldown--;
            }
            Rotation desiredLook = new Rotation(player.getYRot(), player.getXRot());
            boolean lookUpdated = look.consumeUpdated();
            if (down(Input.CLICK_LEFT)) {
                boolean restoredSentLook = false;
                if (!movement.lookMatchesLastSent(desiredLook.getYaw(), desiredLook.getPitch())
                        && !Float.isNaN(movement.lastSentYaw())) {
                    look.restoreRawPose(movement.lastSentYaw(), movement.lastSentPitch());
                    restoredSentLook = true;
                }
                tickAttack();
                if (restoredSentLook) {
                    look.restoreRawPose(desiredLook.getYaw(), desiredLook.getPitch());
                }
            } else {
                controller.resetBlockRemoving();
                if (down(Input.CLICK_RIGHT)) {
                    if (agentUsingItem) {
                        if (!player.isUsingItem() || ++agentUsingTicks > 40) {
                            agentUsingItem = false;
                            agentUsingTicks = 0;
                        }
                    } else if (agentRightClickCooldown <= 0) {
                        boolean lookReady = movement.lookMatchesLastSent(desiredLook.getYaw(), desiredLook.getPitch())
                                || Float.isNaN(movement.lastSentYaw());
                        if (lookReady) {
                            HitResult hit = context.objectMouseOver();
                            if (hit instanceof BlockHitResult bhit && hit.getType() == HitResult.Type.BLOCK) {
                                BlockState clicked = level.getBlockState(bhit.getBlockPos());
                                boolean interactive = !player.isShiftKeyDown()
                                        && HeadlessPlayerController.isInteractiveBlock(clicked.getBlock());
                                InteractionResult res = controller.processRightClickBlock(
                                        player, level, InteractionHand.MAIN_HAND, bhit);
                                agentRightClickCooldown = 4;
                                if (!interactive && res == InteractionResult.PASS && !player.getMainHandItem().isEmpty()) {
                                    controller.processRightClick(player, level, InteractionHand.MAIN_HAND);
                                    if (player.isUsingItem()) {
                                        agentUsingItem = true;
                                        agentUsingTicks = 0;
                                    }
                                }
                            } else if (!player.getMainHandItem().isEmpty()) {
                                controller.processRightClick(player, level, InteractionHand.MAIN_HAND);
                                agentRightClickCooldown = 4;
                                if (player.isUsingItem()) {
                                    agentUsingItem = true;
                                    agentUsingTicks = 0;
                                }
                            }
                        }
                    }
                } else if (agentUsingItem) {
                    controller.releaseUseItem();
                    player.stopUsingItem();
                    agentUsingItem = false;
                    agentUsingTicks = 0;
                }
            }
            if (input.hasForcedInput() || lookUpdated) {
                boolean treadWater = movement.sim().inWater() && (movement.sim().eyesInWater() || player.getAirSupply() < 180);
                return new HeadlessMovement.Step(1, desiredLook.getYaw(), desiredLook.getPitch(),
                        key(Input.MOVE_FORWARD) - key(Input.MOVE_BACK),
                        key(Input.MOVE_LEFT) - key(Input.MOVE_RIGHT),
                        down(Input.SPRINT), down(Input.JUMP) || treadWater, down(Input.SNEAK) && !treadWater, "agent");
            }
            if (movement.sim().inWater()) {
                // Tread water when idle so headless bots never sink and drown between commands.
                return new HeadlessMovement.Step(1, desiredLook.getYaw(), desiredLook.getPitch(),
                        0, 0, false, true, false, "float");
            }
            return null;
        }
        try {
            boolean sprintBefore = player.isSprinting();
            host.getPathingBehavior().tick();
            if (BOT_TRACE) {
                // Ostinato parity diagnostics (-Dostinato.botTrace=true): what the executor did this tick.
                var cur = host.getPathingBehavior().getCurrent();
                String pos = "-", mv = "-", drv = "-";
                if (cur instanceof PathExecutor pe) {
                    pos = String.valueOf(pe.getPosition());
                    int i = pe.getPosition();
                    mv = i < pe.getPath().movements().size() ? pe.getPath().movements().get(i).getClass().getSimpleName() : "end";
                    drv = String.valueOf(pe.getLastDriver());
                }
                System.out.println(String.format(java.util.Locale.ROOT,
                        "[BotTrace] sim=%.6f,%.6f,%.6f pathPos=%s move=%s driver=%s sprintBefore=%b sprintAfterExec=%b simSprint=%b fwd=%b sprintKey=%b jump=%b",
                        movement.sim().x, movement.sim().y, movement.sim().z, pos, mv, drv, sprintBefore, player.isSprinting(),
                        movement.sim().sprinting, down(Input.MOVE_FORWARD), down(Input.SPRINT), down(Input.JUMP)));
            }
            // Ostinato parity: PathExecutor stops sprint with player.setSprinting(false) before a movement that must
            // not sprint (LocalPlayer.setSprinting on the real client; aiStep then travels without sprint and
            // sendPosition sends STOP_SPRINTING). sync() only copies sim -> player, so carry that stop back to the sim.
            // Without it the bot sprint-jumped (+0.2 boost) into a ladder and NCP kicked it (notes section 25).
            if (!player.isSprinting() && movement.sim().sprinting) {
                movement.sim().sprinting = false;
            }
            // Ostinato: vanilla/Baritone apply look at tick HEAD, place in handleKeybinds
            // against that look (already on the wire from last tick's sendChanges, or the
            // pre-place Rot), then may update look again before PosRot. Pathing.tick()
            // writes a new look immediately; placing against it in the same tick is
            // Grim RotationPlace (UseItemOn before the rotation packet). Snapshot the
            // desired look, restore last-sent look for attack/place, then re-apply.
            Rotation desiredLook = new Rotation(player.getYRot(), player.getXRot());
            boolean restoredSentLook = false;
            if (!movement.lookMatchesLastSent(desiredLook.getYaw(), desiredLook.getPitch())
                    && !Float.isNaN(movement.lastSentYaw())) {
                look.restoreRawPose(movement.lastSentYaw(), movement.lastSentPitch());
                restoredSentLook = true;
            }
            if (mining != null) tickMining();
            else if (placing != null) {
                tickPlaceCommand();
                // While approaching target via Baritone pathing (e.g. MovementPillar/MovementDownward), let pathing break/pillar!
                if (placing != null && host.getPathingBehavior().isPathing()) {
                    boolean breaking = tickAttack();
                    tickUse(breaking);
                }
            }
            else if (combat.active() || pvpOn || craft.active()) {
                // Look is already on the player; do not left-click blocks during combat or container use.
            } else {
                boolean breaking = tickAttack();
                tickUse(breaking);
            }
            // Ostinato: a place aim taken this tick must go out on this tick's
            // movement packet. Step used to keep the pre-tickUse look, so the
            // rotation never landed and canSendPlace waited forever.
            if (pendingPlaceLook != null) {
                desiredLook = new Rotation(player.getYRot(), player.getXRot());
                look.updateTarget(pendingPlaceLook, true);
                desiredLook = new Rotation(player.getYRot(), player.getXRot());
            } else if (armedPlace != null && restoredSentLook) {
                // Keep the already-on-wire look through flushPlaceAfterPhysics() so MovementPillar's
                // per-tick rising-eye pitch nudge does not trigger hold look-not-on-wire at jump apex.
                desiredLook = new Rotation(player.getYRot(), player.getXRot());
            } else if ((placing != null || mining != null) && !host.getPathingBehavior().isPathing()) {
                desiredLook = new Rotation(player.getYRot(), player.getXRot());
            } else if (restoredSentLook) {
                look.restoreRawPose(desiredLook.getYaw(), desiredLook.getPitch());
            }
            holdSneakIfHanging(movement);
            // Respect Baritone's MovementSwim jump/sneak controls faithfully — never override SNEAK
            // with JUMP when swimming under a cave ceiling or roof lip (that pins bots to the roof).
            boolean jumpInput = down(Input.JUMP);
            boolean sneakInput = down(Input.SNEAK);
            if (movement.sim().inWater() && (movement.sim().eyesInWater() || player.getAirSupply() < 220)) {
                BlockPos overhead1 = player.blockPosition().above(1);
                BlockPos overhead2 = player.blockPosition().above(2);
                boolean openAbove = level.getBlockState(overhead1).getCollisionShape(level, overhead1).isEmpty()
                        && level.getBlockState(overhead2).getCollisionShape(level, overhead2).isEmpty();
                if (openAbove) {
                    // Keep head above water surface while swimming horizontally so bots never sink and drown!
                    sneakInput = false;
                    jumpInput = true;
                }
            }
            String why = placing != null ? "place" : craft.active() ? "craft" : combat.active() ? "combat" : pvpOn ? "pvp" : "pathing";
            return new HeadlessMovement.Step(1, desiredLook.getYaw(), desiredLook.getPitch(),
                    key(Input.MOVE_FORWARD) - key(Input.MOVE_BACK), key(Input.MOVE_LEFT) - key(Input.MOVE_RIGHT),
                    down(Input.SPRINT), jumpInput, sneakInput, why);
        } catch (RuntimeException e) {
            cancel();
            System.err.println("[HeadlessPathing] cancelled after executor error: " + e);
            e.printStackTrace(System.err);
            return new HeadlessMovement.Step(1, player.getYRot(), player.getXRot(), 0, 0, false, false, false, "path error");
        }
    }

    /**
     * Ostinato: path-executor right click. Aim at the intended toPlace support face and
     * only click when the raytrace actually hits it. A nearer wall must never win just
     * because it is first on the crosshair. Left click wins, matching the client place helper.
     *
     * Ostinato: Movement Traverse ATTEMPTING can leave the look on the air cell
     * (almost straight down) without ever setting CLICK_RIGHT. When toPlace is
     * non-empty, aim the nearest support face that actually exists and click on
     * the following tick, after the look packet has gone out. Re-apply that look
     * before the click so this tick's movement update cannot wipe it.
     */
    private void tickUse(boolean activelyBreaking) {
        if (activelyBreaking) {
            pendingPlaceLook = null;
            pendingPlaceWant = null;
            return;
        }
        // While MovementPillar is walking to block center (dist > 0.17), never overwrite its centering yaw.
        if (isActiveMovementPillar() && down(Input.MOVE_FORWARD)) {
            pendingPlaceLook = null;
            pendingPlaceWant = null;
            return;
        }
        Set<BlockPos> want = intendedPlaces();
        if (down(Input.CLICK_LEFT) && want.isEmpty()) {
            pendingPlaceLook = null;
            pendingPlaceWant = null;
            return;
        }
        releaseSentPlaceIfLayerAdvanced(want);
        if (isActiveMovementPillar() && !want.isEmpty()) {
            // While standing inside the pillar cell on the ground, MovementPillar already aims down and jumps;
            // skip arming UseItemOn until the body clears the cell so we don't spam aabb-intersect holds.
            boolean allIntersect = true;
            AABB body = player.getBoundingBox();
            for (BlockPos cell : want) {
                if (!body.intersects(new AABB(cell))) {
                    allIntersect = false;
                    break;
                }
            }
            if (allIntersect) {
                pendingPlaceLook = null;
                pendingPlaceWant = null;
                return;
            }
        }
        if (pendingPlaceLook != null && pendingPlaceWant != null) {
            look.updateTarget(pendingPlaceLook, true);
            HitResult pendingHit = context.objectMouseOver();
            Set<BlockPos> pendingWant = pendingPlaceWant;
            if (placesInto(pendingHit, pendingWant) && pendingHit instanceof BlockHitResult block
                    && pendingHit.getType() == HitResult.Type.BLOCK) {
                // Ostinato: keep the pending look until flush sends. The apex check
                // runs after physics, on the pose the position packet will carry.
                armPlace(block);
                return;
            }
            pendingPlaceLook = null;
            pendingPlaceWant = null;
        }
        HitResult hit = context.objectMouseOver();
        if (!want.isEmpty()) {
            if (placesInto(hit, want) && hit instanceof BlockHitResult block
                    && hit.getType() == HitResult.Type.BLOCK) {
                armPlace(block);
                return;
            }
            Optional<Rotation> aim = aimAtPlace(want);
            if (aim.isEmpty()) {
                return;
            }
            look.updateTarget(aim.get(), true);
            pendingPlaceLook = aim.get();
            pendingPlaceWant = Set.copyOf(want);
            return;
        }
        // Ostinato: MovementPillar holds CLICK_RIGHT for the whole jump after the
        // block exists (or after toPlace becomes empty). The real client clicks
        // once per layer, at the jump apex (about 0.249 above the dest top, the
        // *.7508 tick). Clicking at the first tick the box clears (about 0.001
        // above the top) is two ticks early and Grim reports Simulation
        // 0.075444 then 0.076891. A bare CLICK_RIGHT here would also spam
        // UseItemOn every tick on the top of the block we just placed.
        boolean wantAgentRight = down(Input.CLICK_RIGHT) || agentClickRightBeforePath;
        if (!wantAgentRight) {
            if (agentUsingItem) {
                controller.releaseUseItem();
                player.stopUsingItem();
                agentUsingItem = false;
                agentUsingTicks = 0;
            }
            return;
        }
        if (placing == null && want.isEmpty()) {
            // Allow TenorClef FoodChain / shield / consumable use while pathing (including BlockItem foods like sweet berries).
            ItemStack held = player.getMainHandItem();
            boolean isFood = !held.isEmpty() && held.has(net.minecraft.core.component.DataComponents.FOOD);
            if (!held.isEmpty() && (isFood || !(held.getItem() instanceof BlockItem)) && held.getUseDuration(player) > 0) {
                if (agentUsingItem) {
                    if (!player.isUsingItem() || ++agentUsingTicks > 40) {
                        agentUsingItem = false;
                        agentUsingTicks = 0;
                    }
                } else {
                    controller.processRightClick(player, level, InteractionHand.MAIN_HAND);
                    if (player.isUsingItem()) {
                        agentUsingItem = true;
                        agentUsingTicks = 0;
                    }
                }
            }
            return;
        }
        if (!down(Input.CLICK_RIGHT)) {
            return;
        }
        if (!(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK) {
            return;
        }
        if (placing == null && !placesInto(block, want)) {
            return;
        }
        armPlace(block);
    }

    private void armPlace(BlockHitResult block) {
        armedPlace = block;
    }

    /** Send the armed click against the post-sim body, before the position packet. */
    @Override
    public void flushPlaceAfterPhysics() {
        BlockHitResult block = armedPlace;
        armedPlace = null;
        if (block == null || !canSendPlace(block)) {
            return;
        }
        pendingPlaceLook = null;
        pendingPlaceWant = null;
        clickPlace(block);
    }

    private void clickPlace(BlockHitResult block) {
        if (!canSendPlace(block)) {
            return;
        }
        BlockPos dest = placeDest(block);
        if (placing == null && dest != null
                && !(player.getMainHandItem().getItem() instanceof BlockItem)
                && !(player.getOffhandItem().getItem() instanceof BlockItem)) {
            host.selectThrowawayForLocation(true, dest.getX(), dest.getY(), dest.getZ());
        }
        logPlaceGate("send UseItemOn", dest);
        if (controller.processRightClickBlock(player, level, InteractionHand.MAIN_HAND, block) == InteractionResult.SUCCESS) {
            markSentPlace(dest);
            return;
        }
        if (controller.processRightClickBlock(player, level, InteractionHand.OFF_HAND, block) == InteractionResult.SUCCESS) {
            markSentPlace(dest);
        }
    }

    private void tickPlaceCommand() {
        BlockPos target = placing;
        if (controller.placeConfirmed(target) && level.isLoaded(target) && !level.getBlockState(target).canBeReplaced()) {
            finishPlace("placed " + target.toShortString());
            return;
        }
        boolean schematicMode = placeWantBlock != null && !placeWantBlock.isEmpty();
        int maxWait = schematicMode ? 140 : 80;
        if (++placeWait > maxWait || (controller.placeRejected(target) && placeAttempts >= 4)) {
            finishPlace(controller.placeRejected(target) ? "rejected " + target.toShortString() : "timed out " + target.toShortString());
            return;
        }
        if (!level.isLoaded(target)) {
            finishPlace("target not loaded " + target.toShortString());
            return;
        }
        BlockState cell = level.getBlockState(target);
        if (!cell.canBeReplaced()) {
            finishPlace(isThrowawayBlock(cell) ? "already placed " + target.toShortString() : "cell occupied " + target.toShortString());
            return;
        }
        BlockPos support = findSupport(target);
        if (support == null) {
            finishPlace("no adjacent support " + target.toShortString());
            return;
        }
        Direction face = faceToward(support, target);
        Vec3 hit = Vec3.atCenterOf(support).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
        double reach = controller.getBlockReachDistance();
        boolean insideTarget = player.getBoundingBox().intersects(
                target.getX(), target.getY(), target.getZ(),
                target.getX() + 1.0, target.getY() + 1.0, target.getZ() + 1.0);
        if (schematicMode) {
            if (!selectHotbarBlockForSchematic(placeWantBlock)) {
                finishPlace("no building block " + target.toShortString());
                return;
            }
            if (alreadyHolding(target)) {
                finishPlace("already placed " + target.toShortString());
                return;
            }
            if (controller.awaitingPlace()) {
                placeStatus = "waiting " + target.toShortString();
                return;
            }
            if (!insideTarget) {
                HitResult currentHit = context.objectMouseOver();
                if (placesInto(currentHit, target) && currentHit instanceof BlockHitResult at) {
                    if (host.getPathingBehavior().isPathing()) {
                        host.getPathingBehavior().cancelEverything();
                        input.clearAllKeys();
                    }
                    if (canSendPlace(at)) {
                        logPlaceGate("send UseItemOn", target);
                        InteractionResult result = controller.processRightClickBlock(player, level, InteractionHand.MAIN_HAND, at);
                        if (result != InteractionResult.SUCCESS) {
                            controller.processRightClickBlock(player, level, InteractionHand.OFF_HAND, at);
                        }
                        markSentPlace(target);
                        placeAttempts++;
                        placeStatus = "clicked " + target.toShortString();
                    } else {
                        // Already aimed on valid support face: hold steady for 1 tick until look packet lands on wire
                        placeStatus = "waiting-look " + target.toShortString();
                    }
                    return;
                }
                Optional<Rotation> visibleAim = aimAtPlace(Set.of(target));
                if (visibleAim.isPresent()) {
                    placeOccludedTicks = 0;
                    if (host.getPathingBehavior().isPathing()) {
                        host.getPathingBehavior().cancelEverything();
                        input.clearAllKeys();
                    }
                    Rotation rot = visibleAim.get();
                    look.updateTarget(rot, true);
                    placeAimed = true;
                    placeStatus = "aiming " + target.toShortString();
                    return;
                }
            }
            // Out of reach, inside target cell, or support face occluded behind a wall/floor -> walk adjacent via vanilla pathing
            if (!host.getPathingBehavior().isPathing() && !host.getPathingBehavior().planning()) {
                if (++placeOccludedTicks > 35) {
                    finishPlace("occluded " + target.toShortString());
                    return;
                }
                if (insideTarget) {
                    int dir = (placeWait / 20) % 4;
                    BlockPos stand = switch (dir) {
                        case 0 -> target.offset(2, 0, 0);
                        case 1 -> target.offset(-2, 0, 0);
                        case 2 -> target.offset(0, 0, 2);
                        default -> target.offset(0, 0, -2);
                    };
                    host.getPathingBehavior().gotoGoal(new baritone.api.pathing.goals.GoalNear(stand, 1));
                } else {
                    // GoalGetToBlock walks directly adjacent to target (around walls, through doorways, up/down floors)
                    host.getPathingBehavior().gotoGoal(new GoalGetToBlock(target));
                }
            }
            placeStatus = "approaching " + target.toShortString();
            return;
        }
        if (player.getEyePosition().distanceToSqr(hit) > (reach - 0.25) * (reach - 0.25) || insideTarget) {
            finishPlace("out of reach " + target.toShortString());
            return;
        }
        if (placeHeldItem) {
            if (!(player.getMainHandItem().getItem() instanceof BlockItem)) {
                finishPlace("no held block " + target.toShortString());
                return;
            }
        } else if (!host.selectThrowawayForLocation(true, target.getX(), target.getY(), target.getZ())) {
            finishPlace("no throwaway " + target.toShortString());
            return;
        }
        if (alreadyHolding(target)) {
            finishPlace("already placed " + target.toShortString());
            return;
        }
        Rotation rotation = RotationUtils.calcRotationFromVec3d(player.getEyePosition(), hit,
                new Rotation(player.getYRot(), player.getXRot()));
        look.updateTarget(rotation, true);
        // Ostinato: the server is still on last tick's look until this tick's PosRot lands.
        if (!placeAimed) {
            placeAimed = true;
            placeStatus = "aiming " + target.toShortString();
            return;
        }
        if (controller.awaitingPlace()) {
            placeStatus = "waiting " + target.toShortString();
            return;
        }
        // Ostinato: click only the raytrace that actually hits this support face. A wall
        // closer along the look must not be clicked, and we do not invent a hit the ray missed.
        HitResult traced = context.objectMouseOver();
        if (!placesInto(traced, target)) {
            placeStatus = "aiming " + target.toShortString();
            return;
        }
        BlockHitResult at = (BlockHitResult) traced;
        if (!canSendPlace(at)) {
            placeStatus = "waiting " + target.toShortString();
            return;
        }
        logPlaceGate("send UseItemOn", target);
        InteractionResult result = controller.processRightClickBlock(player, level, InteractionHand.MAIN_HAND, at);
        if (result != InteractionResult.SUCCESS) {
            controller.processRightClickBlock(player, level, InteractionHand.OFF_HAND, at);
        }
        markSentPlace(target);
        placeAttempts++;
        placeStatus = "clicked " + target.toShortString();
    }

    private boolean selectHotbarBlockForSchematic(String wantBlock) {
        String want = wantBlock.startsWith("minecraft:") ? wantBlock.substring("minecraft:".length()) : wantBlock;
        var inv = player.getInventory();
        int woodFallback = -1;
        for (int slot = 0; slot < 9; slot++) {
            var stack = inv.getItem(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            if (id.equals(want)) {
                inv.setSelectedSlot(slot);
                controller.syncHeldItem();
                return true;
            }
            if (!strictPlaceWant && woodFallback < 0 && isArchitecturalBlockId(id)) {
                woodFallback = slot;
            }
        }
        // Swap exact desired block from main backpack (slots 9..35) into hotbar via vanilla ContainerClick SWAP
        HeadlessInventory hi = bot.inventory();
        if (hi != null && !hi.isMenuOpen()) {
            int exactSrc = hi.findSlot(stack -> !stack.isEmpty() && stack.getItem() instanceof BlockItem
                    && BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath().equals(want), true);
            if (exactSrc >= 0) {
                int dest = pickSwapHotbarSlot(inv);
                hi.click(exactSrc, dest, net.minecraft.world.inventory.ContainerInput.SWAP);
                inv.setSelectedSlot(dest);
                controller.syncHeldItem();
                return true;
            }
        }
        if (strictPlaceWant) {
            return false;
        }
        if (woodFallback >= 0) {
            inv.setSelectedSlot(woodFallback);
            controller.syncHeldItem();
            return true;
        }
        if (hi != null && !hi.isMenuOpen()) {
            int src = hi.findSlot(stack -> !stack.isEmpty() && stack.getItem() instanceof BlockItem
                    && isArchitecturalBlockId(BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath()), true);
            if (src >= 0) {
                int dest = pickSwapHotbarSlot(inv);
                hi.click(src, dest, net.minecraft.world.inventory.ContainerInput.SWAP);
                inv.setSelectedSlot(dest);
                controller.syncHeldItem();
                return true;
            }
        }
        return false;
    }

    private static int pickSwapHotbarSlot(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            if (inv.getItem(i).isEmpty()) {
                return i;
            }
        }
        return 8;
    }

    private static boolean isArchitecturalBlockId(String id) {
        return id.endsWith("_planks") || id.endsWith("_log") || id.equals("stone_bricks")
                || id.equals("cobblestone") || id.equals("sandstone") || id.equals("smooth_sandstone")
                || id.endsWith("_bricks") || id.endsWith("_slab") || id.endsWith("_stairs")
                || id.equals("cobbled_deepslate") || id.equals("polished_deepslate")
                || id.equals("cut_copper") || id.equals("lantern") || id.equals("stone") || id.equals("dirt");
    }

    private BlockPos findSupport(BlockPos target) {
        for (Direction towardSupport : SUPPORT_ORDER) {
            BlockPos support = target.relative(towardSupport);
            if (!level.isLoaded(support)) {
                continue;
            }
            if (AltoClefSettings.getInstance().shouldAvoidPlacingAt(support.getX(), support.getY(), support.getZ())) {
                continue;
            }
            Direction face = towardSupport.getOpposite();
            BlockState state = level.getBlockState(support);
            if (state.isFaceSturdy(level, support, face)) {
                return support;
            }
        }
        return null;
    }

    private static Direction faceToward(BlockPos support, BlockPos target) {
        for (Direction face : Direction.values()) {
            if (support.relative(face).equals(target)) {
                return face;
            }
        }
        return Direction.UP;
    }

    // Ostinato: cells the path executor (or the operator place command) wants this click to fill.
    Set<BlockPos> intendedPlaces() {
        if (placing != null && !host.getPathingBehavior().isPathing()) {
            return Set.of(placing);
        }
        var exec = host.getPathingBehavior().getCurrent();
        if (exec instanceof PathExecutor path) {
            // Ostinato: only the current movement's toPlace. PathExecutor.toPlace() is
            // every remaining cell, so a later pillar block is clicked as soon as the
            // ray hits the block we just placed (mid-first-jump, often with the wrong
            // look). The real client only right-clicks the current MovementPillar.
            // That early UseItemOn is Grim RotationPlace / Simulation 0.075.
            int i = path.getPosition();
            var moves = path.getPath().movements();
            if (i >= 0 && i < moves.size()) {
                var movement = (baritone.pathing.movement.Movement) moves.get(i);
                // Never arm/aim toPlace while the movement is still PREPPING (breaking overhead/obstructing blocks),
                // otherwise tickUse() overwrites the upward break look with a straight-down pillar look and deadlocks.
                if (movement.currentStatus() != baritone.api.pathing.movement.MovementStatus.RUNNING
                        || !movement.toBreak(host.bsi()).isEmpty()) {
                    return Set.of();
                }
                return Set.copyOf(movement.toPlace(host.bsi()));
            }
        }
        return Set.of();
    }

    private boolean isActiveMovementPillar() {
        var exec = host.getPathingBehavior().getCurrent();
        if (exec instanceof PathExecutor path) {
            int i = path.getPosition();
            var moves = path.getPath().movements();
            if (i >= 0 && i < moves.size()) {
                return moves.get(i) instanceof baritone.pathing.movement.movements.MovementPillar;
            }
        }
        return false;
    }

    /** True when this hit would place into one of the intended cells, not merely whatever the crosshair sees first. */
    boolean placesInto(HitResult hit, BlockPos want) {
        return placesInto(hit, Set.of(want));
    }

    boolean placesInto(HitResult hit, Set<BlockPos> want) {
        if (want.isEmpty() || !(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos pos = block.getBlockPos();
        // Ostinato: PathExecutor.toPlace is a HashSet of BetterBlockPos, whose hashCode
        // is not BlockPos.hashCode. Set.contains(pos.relative(...)) therefore misses
        // the intended cell even when the ray is already on the support face.
        if (wantHas(want, pos.relative(block.getDirection()))) {
            return true;
        }
        return wantHas(want, pos) && level.getBlockState(pos).canBeReplaced();
    }

    private static boolean wantHas(Set<BlockPos> want, BlockPos pos) {
        for (BlockPos w : want) {
            if (w.getX() == pos.getX() && w.getY() == pos.getY() && w.getZ() == pos.getZ()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Ostinato: rotation onto a ray-traceable support face that places into {@code want}.
     * Prefers the face whose yaw is closest to the current look so a 1-wide bridge stays
     * on the previous block instead of snapping at a side wall.
     */
    Optional<Rotation> aimAtPlace(Set<BlockPos> want) {
        boolean sneaking = player.isShiftKeyDown();
        double reach = controller.getBlockReachDistance();
        Vec3 eye = sneaking ? RayTraceUtils.inferSneakingEyePosition(player) : player.getEyePosition(1.0F);
        Rotation current = new Rotation(player.getYRot(), player.getXRot());
        Rotation best = null;
        double bestDestDist = Double.MAX_VALUE;
        double bestYaw = Double.MAX_VALUE;
        // Ostinato: only a dest with a real support in the current world, and the
        // closest such dest first. Future toPlace cells over air have no support yet;
        // aiming at them looks nearly straight down and never becomes a click.
        for (BlockPos dest : want) {
            BlockState cell = level.getBlockState(dest);
            if (!cell.isAir() && !cell.canBeReplaced()) {
                continue;
            }
            double destDist = player.position().distanceToSqr(Vec3.atCenterOf(dest));
            for (Direction towardSupport : SUPPORT_ORDER) {
                BlockPos support = dest.relative(towardSupport);
                if (!level.isLoaded(support)) {
                    continue;
                }
                Direction face = towardSupport.getOpposite();
                BlockState state = level.getBlockState(support);
                if (!state.isFaceSturdy(level, support, face)) {
                    continue;
                }
                // Ostinato: the geometric face center is often hidden under the top of the
                // support (the player stands on it). Try the center, then the closest visible
                // point on the face, so a sneak-bridge hang can still see the vertical face.
                for (Vec3 at : facePoints(support, face, eye)) {
                    if (eye.distanceToSqr(at) > reach * reach) {
                        continue;
                    }
                    Rotation rot = RotationUtils.calcRotationFromVec3d(eye, at, current);
                    HitResult traced = RayTraceUtils.rayTraceTowards(player, rot, reach, sneaking);
                    if (!placesInto(traced, dest)) {
                        continue;
                    }
                    double err = Math.abs(Mth.wrapDegrees(rot.getYaw() - current.getYaw()));
                    if (destDist < bestDestDist - 1.0E-6
                            || (Math.abs(destDist - bestDestDist) < 1.0E-6 && err < bestYaw)) {
                        bestDestDist = destDist;
                        bestYaw = err;
                        best = rot;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Ostinato: a partial sneak-bridge path ends by clearing keys, then A* runs for the rest.
     * Releasing sneak while the box still hangs over the next air cell walks off the 1-wide
     * line (the last live gate drifted after three correct places). Hold sneak until the
     * player is fully supported again, or a jump is requested.
     */
    private void holdSneakIfHanging(HeadlessMovement movement) {
        if (down(Input.JUMP)) {
            bridgeHold = false;
            return;
        }
        PlayerSim sim = movement.sim();
        boolean hanging = sim.onGround && hanging(sim);
        // Ostinato parity: an A* wait alone is no reason to crouch. The real client bot never sneaks while it plans on
        // firm ground; the bot's sneak pulse before every command left NoCheatPlus applying a sneak speed limit to the
        // sprint start that followed (setback, then a setback loop on the ladder; notes section 27). Only a body that
        // actually hangs over an edge keeps sneak through the wait.
        if (!intendedPlaces().isEmpty() || host.getPathingBehavior().planning() && hanging) {
            bridgeHold = true;
        }
        if (!bridgeHold) {
            return;
        }
        if (!hanging && intendedPlaces().isEmpty()) {
            bridgeHold = false;
            return;
        }
        input.setInputForceState(Input.SNEAK, true);
    }

    private static boolean hanging(PlayerSim sim) {
        double step = 0.05;
        return sim.wouldWalkOff(step, 0.0) || sim.wouldWalkOff(-step, 0.0)
                || sim.wouldWalkOff(0.0, step) || sim.wouldWalkOff(0.0, -step);
    }

    private static Vec3[] facePoints(BlockPos support, Direction face, Vec3 eye) {
        double cx = support.getX() + 0.5 + face.getStepX() * 0.5;
        double cy = support.getY() + 0.5 + face.getStepY() * 0.5;
        double cz = support.getZ() + 0.5 + face.getStepZ() * 0.5;
        // Closest point on the face, inset so clip classifies the face not an adjacent one.
        double ix = face.getAxis() == Direction.Axis.X ? cx : Math.max(support.getX() + 0.05, Math.min(support.getX() + 0.95, eye.x));
        double iy = face.getAxis() == Direction.Axis.Y ? cy : Math.max(support.getY() + 0.05, Math.min(support.getY() + 0.95, eye.y));
        double iz = face.getAxis() == Direction.Axis.Z ? cz : Math.max(support.getZ() + 0.05, Math.min(support.getZ() + 0.95, eye.z));
        return new Vec3[]{new Vec3(cx, cy, cz), new Vec3(ix, iy, iz)};
    }

    private boolean alreadyHolding(BlockPos target) {


        BlockState cell = level.getBlockState(target);
        ItemStack main = player.getMainHandItem();
        if (main.getItem() instanceof BlockItem block && cell.is(block.getBlock())) {
            return true;
        }
        ItemStack off = player.getInventory().getItem(Inventory.SLOT_OFFHAND);
        return off.getItem() instanceof BlockItem block && cell.is(block.getBlock());
    }

    private static boolean isThrowawayBlock(BlockState state) {
        Item item = state.getBlock().asItem();
        return Baritone.settings().acceptableThrowawayItems.value.contains(item);
    }

    private void finishPlace(String result) {
        placing = null;
        placeAimed = false;
        strictPlaceWant = false;
        placeWantBlock = "";
        placeStatus = result;
        input.clearAllKeys();
        System.out.println("[HeadlessPlace] " + result);
    }

    void noteWorldChange() {
        controller.pollPlace();
    }

    void noteAck() {
        controller.pollPlace();
    }

    boolean absorbServerBlockUpdate(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
        return controller.absorbServerBlockUpdate(pos, state);
    }

    private void tickMining() {
        if (!level.isLoaded(mining)) {
            finishMining("target chunk unloaded");
        } else if (level.getBlockState(mining).isAir()) {
            finishMining("server-confirmed air at " + mining);
        } else if (++miningTicks > 360) {
            finishMining("timed out awaiting approach/break confirmation");
        } else if (!host.getPathingBehavior().isPathing() && !host.getPathingBehavior().planning()) {
            input.clearAllKeys();
            var rotation = RotationUtils.reachable(context, mining, controller.getBlockReachDistance());
            if (rotation.isEmpty()) {
                finishMining("target unreachable from path endpoint");
                return;
            }
            look.updateTarget(rotation.get(), true);
            miningStatus = "breaking / waiting for server at " + mining;
            HitResult hit = context.objectMouseOver();
            if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                    && block.getBlockPos().equals(mining)) {
                miningNoHitTicks = 0;
                controller.onPlayerDamageBlock(mining, block.getDirection());
            } else if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                    && ++miningNoHitTicks > 8) {
                // Break obstructing foliage/leaves blocking LOS to the log, or bail after 40 ticks
                String hitId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(block.getBlockPos()).getBlock()).getPath();
                if (hitId.endsWith("_leaves") || hitId.contains("grass") || hitId.equals("dirt")) {
                    controller.onPlayerDamageBlock(block.getBlockPos(), block.getDirection());
                } else if (miningNoHitTicks > 40) {
                    finishMining("obstructed by " + hitId + " at " + mining);
                }
            } else if (++miningNoHitTicks > 40) {
                finishMining("no line of sight to " + mining);
            }
        } else {
            boolean breaking = tickAttack();
            tickUse(breaking);
        }
    }

    private boolean tickAttack() {
        HitResult hit = down(Input.CLICK_LEFT) ? context.objectMouseOver() : null;
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
            // Ostinato: the real client sends no PlayerAction during a 5-block pillar.
            // MovementPillar can set CLICK_LEFT on a just-placed throwaway at src, and
            // tickAttack would START/STOP destroy (Grim FastBreak). Only dig cells the
            // path actually listed as toBreak.
            if (ignorePathingBreak(block.getBlockPos())) {
                controller.resetBlockRemoving();
                return false;
            }
            controller.onPlayerDamageBlock(block.getBlockPos(), block.getDirection());
            return true;
        } else {
            controller.resetBlockRemoving();
            return false;
        }
    }

    /** True when this left-click is not aimed at a path toBreak cell (allowing replaceable/instant-break cover like snow/grass). */
    private boolean ignorePathingBreak(BlockPos pos) {
        var exec = host.getPathingBehavior().getCurrent();
        if (!(exec instanceof PathExecutor path)) {
            return false;
        }
        if (wantHas(path.toBreak(), pos)) {
            return false;
        }
        BlockState st = level.getBlockState(pos);
        return !(st.canBeReplaced() || st.getDestroySpeed(level, pos) == 0.0f);
    }

    private void finishMining(String result) {
        cancel();
        miningStatus = result;
        System.out.println("[HeadlessMine] " + result);
    }

    /**
     * Ostinato: one tick of the fight. The process decides (its look, its keys) against the look on the wire; its look
     * is stepped; then the tick's actions go out BEFORE the movement packet, picked and sent against the stepped look the
     * packet carries, the order of vanilla's handleKeybinds and sendPosition within one tick.
     */
    private void pvpTick(HeadlessMovement movement) {
        try {
            pvpTickBody(movement);
        } catch (RuntimeException e) {
            // a fault in the fight must not take the bot's tick (and its movement packet) with it
            pvpError = e.toString();
            System.err.println("[HeadlessPvp] cancelled after fight error: " + e);
            e.printStackTrace(System.err);
            pvp.cancel();
            input.clearAllKeys();
        }
    }

    /** The last fault that ended a fight, or null. */
    String pvpError() {
        return pvpError;
    }

    private volatile String pvpError;

    private void pvpTickBody(HeadlessMovement movement) {
        float sentYaw = movement.lastSentYaw(), sentPitch = movement.lastSentPitch();
        if (Float.isNaN(sentYaw)) {
            sentYaw = player.getYRot();
            sentPitch = player.getXRot();
        }
        HeadlessSelfMirror.tick(player);
        syncFluidState(movement);
        pvp.tick(sentYaw, sentPitch);
        // The keys go out against the look this tick's movement packet carries: vanilla turns the mouse between ticks
        // (Minecraft.runTick: the tick loop, then MouseHandler.handleAccumulatedMovement), so handleKeybinds' pick and
        // its UseItem rotation and the sendPosition that follows all read one rotation. Acting against the previous
        // tick's look sent a UseItem whose rotation no movement packet carried (Grim BadPacketsJ, Phase 5 smoke run).
        float desiredYaw = player.getYRot(), desiredPitch = player.getXRot();
        player.setYRot(movement.wireYaw(desiredYaw));
        player.setXRot(Mth.wrapDegrees(desiredPitch));
        Vec3 before = player.getDeltaMovement();
        try {
            pvp.flush();
        } finally {
            player.setYRot(desiredYaw);
            player.setXRot(desiredPitch);
        }
        // Player.attack on a knockback hit scales the attacker's own velocity by (0.6, 1, 0.6) and stops its sprint (the
        // sprint stop is carried below with the pathing flow). The sim owns the velocity: it travels from the slowed one
        // this tick, as aiStep does after handleKeybinds. Handed over as a pending velocity it landed a tick late, over
        // the next tick's (Grim Simulation, predicted = 0.6 x sent, Phase 5 debug1).
        Vec3 after = player.getDeltaMovement();
        if (!after.equals(before)) {
            movement.setVelocityThisTick(after);
        }
    }

    private boolean down(Input key) { return input.isInputForcedDown(key); }
    private int key(Input key) { return down(key) ? 1 : 0; }

    @Override
    public float[] pollAnalog() { return input.pollAnalog(); }

    // Ostinato: entity tick is never called; copy the authoritative sim body before AND after execution.
    void sync(HeadlessMovement movement) {
        this.movement = movement;
        PlayerSim sim = movement.sim();
        player.setPos(sim.x, sim.y, sim.z);
        player.setDeltaMovement(sim.vx, sim.vy, sim.vz);
        player.setOnGround(sim.onGround);
        player.horizontalCollision = sim.collidedH;
        player.setYRot(movement.yaw());
        player.setXRot(movement.pitch());
        // Ostinato: the client's Entity.checkFallDamage keeps fallDistance: zero on the ground or in water, otherwise the
        // downward travel so far. Nothing moves this body through entity physics, so it is kept here from the sim. The
        // crit chain (CombatMelee: fallDistance > 0) and the mace smash read it.
        double dy = Double.isNaN(lastSyncY) ? 0.0 : sim.y - lastSyncY;
        if (sim.onGround || sim.inWater()) {
            player.fallDistance = 0;
        } else if (dy < 0) {
            player.fallDistance += (float) -dy;
        }
        lastSyncY = sim.y;
        player.setSprinting(sim.sprinting);
        player.setSwimming(sim.swimming);
        player.setShiftKeyDown(movement.shift());
        player.setPose(sim.swimming ? Pose.SWIMMING : movement.shift() ? Pose.CROUCHING : Pose.STANDING);
        if (sim.eyesInWater()) {
            localAirSupply = Math.max(0, localAirSupply - 1);
        } else {
            localAirSupply = Math.min(300, localAirSupply + 4);
        }
        player.setAirSupply(Math.min(bot.lastAirSupply(), localAirSupply));
        syncFluidState(movement);
    }

    private void syncFluidState(HeadlessMovement movement) {
        PlayerSim sim = movement.sim();
        boolean inLava = level.getFluidState(BlockPos.containing(sim.x, sim.y + 0.1, sim.z)).is(net.minecraft.tags.FluidTags.LAVA)
                || level.getFluidState(BlockPos.containing(sim.x, sim.y + 0.9, sim.z)).is(net.minecraft.tags.FluidTags.LAVA);
        boolean eyesInLava = level.getFluidState(BlockPos.containing(sim.x, sim.y + player.getEyeHeight() - 0.11, sim.z)).is(net.minecraft.tags.FluidTags.LAVA);
        player.syncFluidState(sim.inWater(), sim.eyesInWater(), inLava, eyesInLava);
    }

    @Override
    public void afterTick(HeadlessMovement movement) { sync(movement); }

    @Override
    public void afterPackets(HeadlessBot bot) {
        // Ostinato: the swing goes out at the head of the next tick (HeadlessCombat.tick), before the movement packet.
    }

    String status() {
        return "pathing=" + host.getPathingBehavior().status() + " mining=" + miningStatus
                + " destroy(start/stop/abort)=" + controller.startPackets() + "/" + controller.stopPackets()
                + "/" + controller.abortPackets() + " confirmed=" + controller.lastBreakAcked()
                + " place=" + placeStatus + " throwaway=" + host.hasGenericThrowaway()
                + " placePackets=" + controller.placePackets()
                + " placeAcked=" + controller.lastPlaceAcked()
                + " placeFailed=" + controller.lastPlaceFailed()
                + " combat=" + combat.status() + " combatHits=" + combat.hits()
                + " pvp=" + pvp.status()
                + " craft=" + craft.status();
    }

    /**
     * Ostinato: Paper rejects a place whose block would intersect the player's
     * bounding box, and Grim RotationPlace / Simulation can cancel a place whose
     * look is not already on the wire. Beside-the-feet places, and a place made
     * while still on the ground, send once the box clears the cell. An airborne
     * pillar cell under the body waits for the jump apex
     * (feet about 0.249 above the dest top, the client's *.7508 tick). Sending
     * at the first clear tick (about 0.001 above) is what Grim reports as
     * Simulation 0.075444 then 0.076891. The click is flushed after travel,
     * so this body is the pose the position packet will carry.
     */
    private boolean canSendPlace(BlockHitResult hit) {
        BlockPos dest = placeDest(hit);
        if (dest == null) {
            return false;
        }
        if (movement == null || !movement.lookMatchesLastSent(player.getYRot(), player.getXRot())) {
            logPlaceGate("hold look-not-on-wire", dest);
            return false;
        }
        AABB feet = player.getBoundingBox();
        AABB cell = new AABB(dest);
        if (feet.intersects(cell)) {
            logPlaceGate("hold aabb-intersect", dest);
            return false;
        }
        if (!pillarApexReady(dest, feet)) {
            logPlaceGate("hold pillar-apex", dest);
            return false;
        }
        if (controller.awaitingPlace()) {
            return false;
        }
        if (sentPlaceDest != null && sentPlaceDest.getX() == dest.getX()
                && sentPlaceDest.getY() == dest.getY() && sentPlaceDest.getZ() == dest.getZ()
                && !controller.placeRejected(dest)
                && level.isLoaded(dest) && !level.getBlockState(dest).canBeReplaced()) {
            return false;
        }
        return true;
    }

    /**
     * Ostinato: an airborne dest in the column under the body is a pillar. The
     * client clicks when the feet are about 0.249 above that cell's top and
     * vertical velocity is still near zero (the apex), not on the first tick
     * the box clears the cell and not on the next tick when vy is about
     * -0.075444. A sneak bridge also occupies that column once the body edges
     * over the cell, but the feet stay on the ground at the dest top, so the
     * apex window must not apply while onGround. The first pillar layer is
     * the same: the client clicks it on the ground.
     */
    private boolean pillarApexReady(BlockPos dest, AABB feet) {
        if (player.onGround()) {
            return true;
        }
        if (dest.getX() != Mth.floor(player.getX()) || dest.getZ() != Mth.floor(player.getZ())) {
            return true;
        }
        if (dest.getY() >= Mth.floor(feet.minY)) {
            return true;
        }
        double above = feet.minY - (dest.getY() + 1.0);
        // Open-air apex is above=0.252, next falling tick is above=0.177 (after-travel vy=-0.152),
        // and under a 3-high cave ceiling head-bonk is above=0.200. Requiring above >= 0.08 avoids
        // the 0.001 first-clear tick while allowing every clean apex/post-apex placement.
        return above >= 0.08 && above <= 0.35;
    }

    private BlockPos placeDest(BlockHitResult hit) {
        BlockPos clicked = hit.getBlockPos();
        if (!level.isLoaded(clicked)) {
            return null;
        }
        BlockState clickedState = level.getBlockState(clicked);
        return clickedState.canBeReplaced() ? clicked : clicked.relative(hit.getDirection());
    }

    private void markSentPlace(BlockPos dest) {
        if (dest == null) {
            return;
        }
        BlockPos last = controller.lastPlaced();
        if ((last != null && last.equals(dest) && (controller.awaitingPlace() || controller.placeConfirmed(dest)))
                || (level.isLoaded(dest) && !level.getBlockState(dest).canBeReplaced())) {
            sentPlaceDest = dest.immutable();
        }
    }

    private void releaseSentPlaceIfLayerAdvanced(Set<BlockPos> want) {
        if (sentPlaceDest == null) {
            return;
        }
        if (controller.placeRejected(sentPlaceDest)) {
            sentPlaceDest = null;
            return;
        }
        if (!controller.awaitingPlace() && level.isLoaded(sentPlaceDest)
                && level.getBlockState(sentPlaceDest).canBeReplaced()) {
            sentPlaceDest = null;
            return;
        }
        if (!want.isEmpty() && !wantHas(want, sentPlaceDest)) {
            sentPlaceDest = null;
        }
    }

    private void logPlaceGate(String reason, BlockPos dest) {
        if (dest == null) {
            return;
        }
        AABB feet = player.getBoundingBox();
        AABB cell = new AABB(dest);
        String last = (movement == null || Double.isNaN(movement.lastSentY()))
                ? "n/a"
                : String.format(Locale.ROOT, "x=%.6f y=%.6f z=%.6f",
                        movement.lastSentX(), movement.lastSentY(), movement.lastSentZ());
        boolean lookOnWire = movement != null
                && movement.lookMatchesLastSent(player.getYRot(), player.getXRot());
        String line = String.format(Locale.ROOT,
                "%s dest=%s y=%.6f aabb=[%.4f,%.4f,%.4f -> %.4f,%.4f,%.4f] cell=[%.1f,%.1f,%.1f -> %.1f,%.1f,%.1f] intersects=%s lastSent=%s lookOnWire=%s",
                reason, dest.toShortString(), player.getY(),
                feet.minX, feet.minY, feet.minZ, feet.maxX, feet.maxY, feet.maxZ,
                cell.minX, cell.minY, cell.minZ, cell.maxX, cell.maxY, cell.maxZ,
                feet.intersects(cell), last, lookOnWire);
        boolean isHold = reason != null && reason.startsWith("hold");
        long now = System.currentTimeMillis();
        if (!isHold || now - lastHoldPlaceLogMs >= 5000L) {
            if (isHold) {
                lastHoldPlaceLogMs = now;
            }
            System.out.println("[HeadlessPlace] " + line);
        }
        baritone.utils.PacketLog.note(line);
    }

    HeadlessPredictivePhysics physics() {
        return physics;
    }

    void close() {
        cancel();
        bot.chunks().setChangeListener(null);
        physics.close();
        host.getPathingBehavior().close();
        movement = null;
        sentPlaceDest = null;
    }
}

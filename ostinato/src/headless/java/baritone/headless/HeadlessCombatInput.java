/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * The headless hands of the fight modules (ICombatInput). Controls only: every call is a key or mouse input, and what
 * goes out is what a vanilla client's Minecraft.handleKeybinds sends for that input, in that order, and nothing else.
 * No packet a keyboard and mouse could not have caused; no reach beyond the crosshair's.
 * <p>
 * Written against the decompiled 26.3 client (net.minecraft.client.Minecraft, MultiPlayerGameMode, LocalPlayer), not
 * from memory. The correspondences, each checked by HeadlessCombatInputTest:
 * <ul>
 * <li>tick order (Minecraft.tick): rightClickDelay--, MultiPlayerGameMode.tick (the carried-slot packet), pick, then
 * handleKeybinds, then missTime--. {@link #beginTick} is the first three, {@link #flush} the rest. The movement packet
 * follows, so every action here precedes it, as it does on the client.</li>
 * <li>handleKeybinds: a hotbar key sets the slot (the packet follows with the next action or the next tick); while an
 * item is in use a released use key releases it and attack and use clicks are swallowed; otherwise attack clicks run
 * startAttack and use clicks startUseItem; a held use key starts a use every fourth tick.</li>
 * <li>startAttack: refused for 10 ticks after a miss (missTime); a piercing weapon (spear) sends STAB and nothing else;
 * otherwise an entity under the crosshair is attacked (Attack, then the local Player.attack and charge reset), a block is
 * dug, nothing is a miss (charge reset, missTime 10); then a local swing and a Punch.</li>
 * <li>startUseItem: rightClickDelay = 4; for each hand: Interact on an entity under the crosshair, UseItemOn on a block,
 * then UseItem; the first Success ends it.</li>
 * <li>releasing a use sends RELEASE_USE_ITEM without a sequence number; closing the inventory sends ContainerClose.</li>
 * </ul>
 * Not modelled: creative-mode extras, riding (isHandsBusy is false), spectator, the first-person hand animation.
 */
package baritone.headless;

import baritone.api.combat.ICombatInput;
import baritone.api.utils.IInputOverrideHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundAttackPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.AttackRange;
import net.minecraft.world.item.component.PiercingWeapon;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public final class HeadlessCombatInput implements ICombatInput {

    private final HeadlessBot bot;
    private final HeadlessPlayer player;
    private final HeadlessLevel level;
    private final HeadlessPlayerController controller;
    private final IInputOverrideHandler keys;

    // what this tick's modules asked for; cleared by flush()
    private boolean attackPulse, usePulse;
    private int hotbar = -1;
    private boolean useHeld;
    /** The attack key as it was last tick, so the tick it goes down is a click. */
    private boolean attackDown;
    /** MultiPlayerGameMode.destroyDelay. */
    private int destroyDelay;

    /** Minecraft.hitResult: picked once at the head of the tick. */
    private HitResult hit;

    /** Minecraft.missTime and Minecraft.rightClickDelay. */
    private int missTime, rightClickDelay;

    private boolean inventoryOpen;
    private Object screen;

    // counters for the parity report
    public int attacks, misses, digs, stabs, interacts, blockUses, itemUses, releases, sideEffectErrors;

    HeadlessCombatInput(HeadlessBot bot, HeadlessPlayer player, HeadlessLevel level, HeadlessPlayerController controller,
                        IInputOverrideHandler keys) {
        this.bot = bot;
        this.player = player;
        this.level = level;
        this.controller = controller;
        this.keys = keys;
    }

    HeadlessPlayerController controller() {
        return controller;
    }

    // ------------------------------------------------------------------ the head of the tick

    /**
     * Minecraft.tick up to handleKeybinds: rightClickDelay--, the carried-slot packet (MultiPlayerGameMode.tick), and the
     * crosshair pick from the look already on the wire.
     */
    void beginTick(float sentYaw, float sentPitch) {
        if (rightClickDelay > 0) {
            rightClickDelay--;
        }
        controller.syncHeldItem();
        float yaw = player.getYRot(), pitch = player.getXRot();
        player.setYRot(sentYaw);
        player.setXRot(sentPitch);
        try {
            hit = raycastHitResult(1.0f);
        } finally {
            player.setYRot(yaw);
            player.setXRot(pitch);
        }
    }

    /** LocalPlayer.raycastHitResult. */
    private HitResult raycastHitResult(float a) {
        ItemStack active = player.getActiveItem();
        AttackRange itemAttackRange = active.get(DataComponents.ATTACK_RANGE);
        double blockRange = player.blockInteractionRange();
        HitResult result = null;
        if (itemAttackRange != null) {
            result = itemAttackRange.getClosesetHit(player, a, EntitySelector.CAN_BE_PICKED);
            if (result instanceof BlockHitResult) {
                result = filterHitResult(result, player.getEyePosition(a), blockRange);
            }
        }
        if (result == null || result.getType() == HitResult.Type.MISS) {
            result = pick(player, blockRange, player.entityInteractionRange(), a);
        }
        return result;
    }

    /** LocalPlayer.pick. */
    private static HitResult pick(Entity camera, double blockRange, double entityRange, float a) {
        double maxDistance = Math.max(blockRange, entityRange);
        double maxDistanceSq = Mth.square(maxDistance);
        Vec3 from = camera.getEyePosition(a);
        HitResult blockHit = camera.pick(maxDistance, a, false);
        double blockDistanceSq = blockHit.getLocation().distanceToSqr(from);
        if (blockHit.getType() != HitResult.Type.MISS) {
            maxDistanceSq = blockDistanceSq;
            maxDistance = Math.sqrt(blockDistanceSq);
        }
        Vec3 direction = camera.getViewVector(a);
        Vec3 to = from.add(direction.x * maxDistance, direction.y * maxDistance, direction.z * maxDistance);
        AABB box = camera.getBoundingBox().expandTowards(direction.scale(maxDistance)).inflate(1.0, 1.0, 1.0);
        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(camera, from, to, box, EntitySelector.CAN_BE_PICKED, maxDistanceSq);
        return entityHit != null && entityHit.getLocation().distanceToSqr(from) < blockDistanceSq
                ? filterHitResult(entityHit, from, entityRange)
                : filterHitResult(blockHit, from, blockRange);
    }

    /** LocalPlayer.filterHitResult: a hit beyond the range is a miss. */
    private static HitResult filterHitResult(HitResult hitResult, Vec3 from, double maxRange) {
        Vec3 location = hitResult.getLocation();
        if (!location.closerThan(from, maxRange)) {
            Direction direction = Direction.getApproximateNearest(location.x - from.x, location.y - from.y, location.z - from.z);
            return BlockHitResult.miss(location, direction, BlockPos.containing(location));
        }
        return hitResult;
    }

    // ------------------------------------------------------------------ handleKeybinds

    /** The fight's part of Minecraft.handleKeybinds, then missTime--. Call after the fight modules ran, before the movement packet. */
    void flush() {
        try {
            if (inventoryOpen) {
                // a screen releases every key (KeyMapping.releaseAll on setScreen) and handleKeybinds does not run
                keys.clearAllKeys();
                useHeld = false;
                return;
            }
            // Minecraft.pick, before handleKeybinds: the crosshair of the look this tick sends (the mouse turned between
            // the ticks, not after this one's keys)
            hit = raycastHitResult(1.0f);
            if (hotbar >= 0) {
                player.getInventory().setSelectedSlot(hotbar); // the slot key; the packet follows with the next action or tick
            }
            // a held attack key (Input.CLICK_LEFT) is down, and the tick it goes down is a click (KeyMapping.click), as
            // the client's ControlInput.holdAttack sets keyAttack down and clicks it on the first tick it owns it
            boolean held = keys.isInputForcedDown(baritone.api.utils.input.Input.CLICK_LEFT);
            boolean pressed = held && !attackDown;
            attackDown = held;
            boolean startedAttack = false;
            if (player.isUsingItem()) {
                if (!useHeld) {
                    releaseUsingItem();
                }
                // while an item is in use the attack and use clicks are swallowed
            } else {
                if (attackPulse || pressed) {
                    startedAttack = startAttack();
                }
                if (usePulse) {
                    startUseItem();
                }
            }
            if (useHeld && rightClickDelay == 0 && !player.isUsingItem()) {
                startUseItem();
            }
            continueAttack(!startedAttack && (held || attackPulse));
            if (missTime > 0) {
                missTime--;
            }
        } finally {
            attackPulse = usePulse = false;
            hotbar = -1;
        }
    }

    /**
     * Minecraft.continueAttack: with the attack key held, keep digging the block under the crosshair
     * (MultiPlayerGameMode.continueDestroyBlock, a Punch each tick it is still mining); with it up, the miss lockout ends
     * and a dig in progress is aborted (stopDestroyBlock).
     */
    private void continueAttack(boolean down) {
        if (!down) {
            missTime = 0;
        }
        if (missTime > 0 || player.isUsingItem() || player.getMainHandItem().has(DataComponents.PIERCING_WEAPON)) {
            return;
        }
        if (down && hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            if (!level.getBlockState(pos).isAir()) {
                if (destroyDelay > 0) { // MultiPlayerGameMode.destroyDelay: 5 ticks after a block breaks, still "mining"
                    destroyDelay--;
                    controller.punch();
                    swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                    return;
                }
                boolean was = controller.destroying();
                controller.onPlayerDamageBlock(pos, blockHit.getDirection());
                if (was && !controller.destroying()) {
                    destroyDelay = 5; // the STOP went out this tick
                }
                swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
                digs++;
            }
        } else {
            controller.resetBlockRemoving();
        }
    }

    private void swing(InteractionHand hand, SwingAnimation animation) {
        level.asClient(() -> player.swing(hand, animation, false));
    }

    /** Minecraft.startAttack. */
    private boolean startAttack() {
        if (missTime > 0 || hit == null) {
            return false;
        }
        ItemStack held = player.getItemInHand(InteractionHand.MAIN_HAND);
        if (!held.isItemEnabled(level.enabledFeatures()) || player.cannotAttackWithItem(held, 0)) {
            return false;
        }
        SwingAnimation animation = held.getAttackAnimation();
        boolean endAttack = false;
        PiercingWeapon piercing = held.get(DataComponents.PIERCING_WEAPON);
        if (piercing != null) {
            piercingAttack(animation, piercing);
            return true;
        }
        boolean miss = false;
        switch (hit.getType()) {
            case ENTITY -> {
                AttackRange range = held.get(DataComponents.ATTACK_RANGE);
                if (range == null || range.isInRange(player, hit.getLocation())) {
                    attack(((EntityHitResult) hit).getEntity());
                }
            }
            case BLOCK -> {
                BlockHitResult blockHit = (BlockHitResult) hit;
                BlockPos pos = blockHit.getBlockPos();
                if (!level.getBlockState(pos).isAir()) {
                    controller.clickBlock(pos, blockHit.getDirection()); // MultiPlayerGameMode.startDestroyBlock
                    digs++;
                    endAttack = level.getBlockState(pos).isAir();
                } else {
                    miss = true;
                }
            }
            default -> miss = true;
        }
        if (miss) {
            if (!player.getAbilities().instabuild) { // MultiPlayerGameMode.hasMissTime
                missTime = 10;
            }
            player.resetAttackStrengthTicker();
            misses++;
        }
        swing(InteractionHand.MAIN_HAND, animation);
        bot.send(ServerboundPunchPacket.INSTANCE);
        return endAttack;
    }

    /** MultiPlayerGameMode.attack. */
    private void attack(Entity entity) {
        controller.syncHeldItem();
        bot.send(new ServerboundAttackPacket(entity.getId()));
        boolean sprintHit = player.isSprinting() && player.getAttackStrengthScale(0.5f) > 0.9f;
        net.minecraft.world.phys.Vec3 before = player.getDeltaMovement();
        try {
            level.asClient(() -> player.attack(entity)); // the client's own side effects of an attack (sprint, slowdown)
        } catch (RuntimeException e) {
            sideEffectErrors++;
            if (sideEffectErrors <= 3) {
                System.err.println("[HeadlessCombat] " + player.getGameProfile().name() + " attack side effects failed: " + e);
                e.printStackTrace(System.err);
            }
        }
        if (sprintHit && player.getDeltaMovement().equals(before) && before.horizontalDistanceSqr() > 1.0E-8) {
            // Player.attack slows a sprint hit's attacker (causeExtraKnockback); a velocity left as it was is a skipped slow-down
            System.out.println("[HeadlessCombat] " + player.getGameProfile().name() + " sprint hit kept velocity " + before
                    + " sprinting=" + player.isSprinting() + " target=" + entity.getId());
        }
        player.resetAttackStrengthTicker();
        attacks++;
    }

    /** MultiPlayerGameMode.piercingAttack: STAB, and no Attack and no Punch. */
    private void piercingAttack(SwingAnimation animation, PiercingWeapon weapon) {
        controller.syncHeldItem();
        controller.sendUnsequenced(ServerboundPlayerActionPacket.Action.STAB, BlockPos.ZERO, Direction.DOWN);
        try {
            level.asClient(() -> {
                player.onAttack();
                player.postPiercingAttack();
            });
        } catch (RuntimeException e) {
            sideEffectErrors++;
        }
        swing(InteractionHand.MAIN_HAND, animation);
        try {
            weapon.makeSound(player);
        } catch (RuntimeException ignored) {
        }
        stabs++;
    }

    /** Minecraft.startUseItem. */
    private void startUseItem() {
        if (!controller.hasBrokenBlock()) { // MultiPlayerGameMode.isDestroying
            return;
        }
        rightClickDelay = 4;
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack held = player.getItemInHand(hand);
            if (!held.isItemEnabled(level.enabledFeatures())) {
                return;
            }
            SwingAnimation animation = held.getInteractAnimation();
            if (hit != null) {
                switch (hit.getType()) {
                    case ENTITY -> {
                        EntityHitResult entityHit = (EntityHitResult) hit;
                        Entity entity = entityHit.getEntity();
                        if (!level.getWorldBorder().isWithinBounds(entity.blockPosition())) {
                            return;
                        }
                        if (player.isWithinEntityInteractionRange(entity, 0.0)
                                && interact(entity, entityHit, hand) instanceof InteractionResult.Success success) {
                            if (success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
                                swing(hand, animation);
                            }
                            return;
                        }
                    }
                    case BLOCK -> {
                        BlockHitResult blockHit = (BlockHitResult) hit;
                        InteractionResult result = useItemOn(hand, blockHit);
                        if (result instanceof InteractionResult.Success success) {
                            if (success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
                                swing(hand, animation);
                            }
                            return;
                        }
                        if (result instanceof InteractionResult.Fail) {
                            return;
                        }
                    }
                    default -> {
                    }
                }
            }
            if (!held.isEmpty() && useItem(hand) instanceof InteractionResult.Success success) {
                if (success.swingSource() == InteractionResult.SwingSource.PREDICTED) {
                    swing(hand, animation);
                }
                return;
            }
        }
    }

    /** MultiPlayerGameMode.interact: Interact with the hit location relative to the entity, then the local interactOn. */
    private InteractionResult interact(Entity entity, EntityHitResult entityHit, InteractionHand hand) {
        controller.syncHeldItem();
        Vec3 location = entityHit.getLocation().subtract(entity.getX(), entity.getY(), entity.getZ());
        bot.send(new ServerboundInteractPacket(entity.getId(), hand, location, player.isShiftKeyDown()));
        interacts++;
        InteractionResult[] result = {InteractionResult.PASS};
        try {
            level.asClient(() -> result[0] = player.interactOn(entity, hand, location));
        } catch (RuntimeException e) {
            sideEffectErrors++;
        }
        return result[0];
    }

    /**
     * MultiPlayerGameMode.useItemOn: UseItemOn always goes out (the controller sends it, and predicts a placed block as
     * the client does); a block the packet did not place is then interacted with locally as performUseItemOn does.
     */
    private InteractionResult useItemOn(InteractionHand hand, BlockHitResult blockHit) {
        if (!level.getWorldBorder().isWithinBounds(blockHit.getBlockPos())) {
            return InteractionResult.FAIL;
        }
        InteractionResult placed = controller.processRightClickBlock(player, level, hand, blockHit);
        blockUses++;
        if (placed.consumesAction()) {
            return placed;
        }
        InteractionResult[] result = {InteractionResult.PASS};
        try {
            level.asClient(() -> result[0] = performUseItemOn(hand, blockHit));
        } catch (RuntimeException e) {
            sideEffectErrors++;
        }
        return result[0];
    }

    /** MultiPlayerGameMode.performUseItemOn, less the placement the controller already predicted. */
    private InteractionResult performUseItemOn(InteractionHand hand, BlockHitResult blockHit) {
        BlockPos pos = blockHit.getBlockPos();
        ItemStack itemStack = player.getItemInHand(hand);
        boolean haveSomethingInOurHands = !player.getMainHandItem().isEmpty() || !player.getOffhandItem().isEmpty();
        boolean suppressUsingBlock = player.isSecondaryUseActive() && haveSomethingInOurHands;
        if (!suppressUsingBlock) {
            var blockState = level.getBlockState(pos);
            InteractionResult itemUse = blockState.useItemOn(itemStack, level, player, hand, blockHit);
            if (itemUse.consumesAction()) {
                return itemUse;
            }
            if (itemUse instanceof InteractionResult.TryEmptyHandInteraction && hand == InteractionHand.MAIN_HAND) {
                InteractionResult use = blockState.useWithoutItem(level, player, blockHit);
                if (use.consumesAction()) {
                    return use;
                }
            }
        }
        if (!itemStack.isEmpty() && !player.getCooldowns().isOnCooldown(itemStack) && !(itemStack.getItem() instanceof net.minecraft.world.item.BlockItem)) {
            InteractionResult result = itemStack.useOn(new UseOnContext(player, hand, blockHit));
            if (result instanceof InteractionResult.Success success) {
                ItemStack resultStack = success.heldItemTransformedTo() != null ? success.heldItemTransformedTo() : player.getItemInHand(hand);
                if (resultStack != itemStack) {
                    player.setItemInHand(hand, resultStack);
                }
            }
            return result;
        }
        return InteractionResult.PASS;
    }

    /**
     * MultiPlayerGameMode.useItem: the carried slot, then UseItem with the current look and the next sequence number
     * (sent whether or not the item can be used: vanilla builds the packet in every branch), then the item's own use
     * on a client-side view, unless it is on cooldown.
     */
    private InteractionResult useItem(InteractionHand hand) {
        controller.syncHeldItem();
        controller.useHeldItem(hand, player.getYRot(), player.getXRot());
        itemUses++;
        ItemStack itemStack = player.getItemInHand(hand);
        if (player.getCooldowns().isOnCooldown(itemStack)) {
            return InteractionResult.PASS;
        }
        InteractionResult[] result = {InteractionResult.PASS};
        try {
            level.asClient(() -> {
                result[0] = itemStack.use(level, player, hand);
                ItemStack now = result[0] instanceof InteractionResult.Success success && success.heldItemTransformedTo() != null
                        ? success.heldItemTransformedTo() : player.getItemInHand(hand);
                if (now != itemStack) {
                    player.setItemInHand(hand, now);
                }
            });
        } catch (RuntimeException e) {
            sideEffectErrors++;
        }
        return result[0];
    }

    /** MultiPlayerGameMode.releaseUsingItem: the carried slot, RELEASE_USE_ITEM without a sequence, then the local release. */
    private void releaseUsingItem() {
        controller.releaseUseItem();
        player.releaseUsingItem();
        releases++;
    }

    // ------------------------------------------------------------------ ICombatInput

    @Override
    public void pressUse() {
        usePulse = true;
    }

    @Override
    public void pressAttack() {
        attackPulse = true;
    }

    /** A press not yet through {@link #flush}, which handles it (or, with the inventory open, drops it). */
    @Override
    public boolean clickPending() {
        return attackPulse || usePulse;
    }

    /** {@link #flush} handles this tick's presses after the fight ran and before the movement packet. */
    @Override
    public boolean clicksBeforeMove() {
        return true;
    }

    @Override
    public void selectHotbar(int slot) {
        hotbar = slot;
    }

    @Override
    public void holdUse(boolean down) {
        useHeld = down;
    }

    @Override
    public boolean useHeld() {
        return useHeld;
    }

    @Override
    public Entity crosshairEntity() {
        return hit instanceof EntityHitResult e ? e.getEntity() : null;
    }

    @Override
    public boolean crosshairOnBlock(BlockPos pos) {
        return hit instanceof BlockHitResult b && b.getBlockPos().equals(pos);
    }

    @Override
    public boolean screenOpen() {
        return inventoryOpen;
    }

    @Override
    public String screenName() {
        return inventoryOpen ? "InventoryScreen" : null;
    }

    @Override
    public boolean inventoryScreenOpen() {
        return inventoryOpen;
    }

    /** Minecraft.setScreen(new InventoryScreen(player)): no packet in survival, every key released. */
    @Override
    public Object openInventory(Player me) {
        if (inventoryOpen) {
            return null;
        }
        inventoryOpen = true;
        screen = new Object();
        keys.clearAllKeys();
        useHeld = false;
        return screen;
    }

    @Override
    public boolean screenIs(Object handle) {
        return inventoryOpen && handle != null && handle == screen;
    }

    /** AbstractContainerScreen.onClose, then LocalPlayer.closeContainer: ContainerClose for the open menu, then the local close. */
    @Override
    public void closeScreen() {
        if (!inventoryOpen) {
            return;
        }
        bot.send(new ServerboundContainerClosePacket(player.containerMenu.containerId));
        player.closeContainerLocal();
        inventoryOpen = false;
        screen = null;
    }

    /** Resets everything (a fight ended, or the bot respawned). Closes an open inventory the way closing it would. */
    void reset() {
        if (inventoryOpen) {
            closeScreen();
        }
        attackPulse = usePulse = useHeld = attackDown = false;
        destroyDelay = 0;
        hotbar = -1;
        hit = null;
        rightClickDelay = 0;
        missTime = 0;
    }
}

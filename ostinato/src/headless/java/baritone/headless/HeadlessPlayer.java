/*
 * Ostinato: fully headless 26.3 protocol bot (Phase 3). New file, replaces no Baritone code.
 *
 * The bot's own body: a plain common-side Player over the bot's protocol-owned Level. It is not a
 * LocalPlayer (there is no client), and it is never ticked by the game: the bot steps a PlayerSim and
 * copies the result in here before writing the movement packet, so every reader (Baritone movements,
 * reach checks, collisions) sees the authoritative body for this tick.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.component.UseEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;

public final class HeadlessPlayer extends Player {

    private GameType gameType = GameType.SURVIVAL;
    private boolean headlessInLava;
    private boolean headlessEyesInLava;

    public HeadlessPlayer(Level level, GameProfile profile) {
        super(level, profile);
    }

    /**
     * Ostinato: Entity.tick() never runs on this headless body, so vanilla's wasTouchingWater /
     * wasEyeInWater / fluidHeight map would otherwise stay false forever, blinding WorldSurvivalChain
     * (drowning escape + lava escape) and water-aware TenorClef tasks.
     */
    public void syncFluidState(boolean inWater, boolean eyesInWater, boolean inLava, boolean eyesInLava) {
        this.wasTouchingWater = inWater;
        this.wasEyeInWater = eyesInWater;
        this.headlessInLava = inLava;
        this.headlessEyesInLava = eyesInLava;
    }

    @Override
    public boolean isInWater() {
        return this.wasTouchingWater;
    }

    @Override
    public boolean isUnderWater() {
        return this.wasEyeInWater && this.wasTouchingWater;
    }

    @Override
    public boolean isEyeInFluid(net.minecraft.tags.TagKey<net.minecraft.world.level.material.Fluid> tag) {
        if (tag == net.minecraft.tags.FluidTags.WATER) {
            return this.wasEyeInWater;
        }
        if (tag == net.minecraft.tags.FluidTags.LAVA) {
            return this.headlessEyesInLava;
        }
        return super.isEyeInFluid(tag);
    }

    @Override
    public boolean isInLava() {
        return this.headlessInLava;
    }

    // ------------------------------------------------------------------ LocalPlayer's item use

    /**
     * LocalPlayer.startedUsingItem: a client knows it is using an item from the moment it starts, not when the server's
     * entity flag comes back a round trip later. LivingEntity.isUsingItem reads that flag, so a body without this
     * override moved at full speed for the first ticks of every bite and shield raise (Grim NoSlow, Phase 5).
     */
    private boolean startedUsingItem;
    private InteractionHand usingItemHand;

    @Override
    public void startUsingItem(InteractionHand hand) {
        if (!getItemInHand(hand).isEmpty() && !isUsingItem()) {
            asClient(() -> super.startUsingItem(hand));
            startedUsingItem = true;
            usingItemHand = hand;
        }
    }

    @Override
    public boolean isUsingItem() {
        return startedUsingItem;
    }

    @Override
    public void stopUsingItem() {
        asClient(super::stopUsingItem);
        startedUsingItem = false;
    }

    @Override
    public InteractionHand getUsedItemHand() {
        return usingItemHand != null ? usingItemHand : InteractionHand.MAIN_HAND;
    }

    /** LocalPlayer.onSyncedDataUpdated: the server's use flag starts or stops the local use when they disagree. */
    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> accessor) {
        super.onSyncedDataUpdated(accessor);
        if (DATA_LIVING_ENTITY_FLAGS.equals(accessor)) {
            byte flags = entityData.get(DATA_LIVING_ENTITY_FLAGS);
            boolean serverUsing = (flags & 1) > 0;
            InteractionHand serverHand = (flags & 2) > 0 ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            if (serverUsing && !startedUsingItem) {
                startUsingItem(serverHand);
            } else if (!serverUsing && startedUsingItem) {
                stopUsingItem();
            }
        }
    }

    /** The client's side of LivingEntity's use bookkeeping (its server side sets entity flags on a ServerLevel). */
    private void asClient(Runnable task) {
        if (level() instanceof HeadlessLevel headless) {
            headless.asClient(task);
        } else {
            task.run();
        }
    }

    /** LocalPlayer.isSlowDueToUsingItem: in use, and the item's use effects do not allow a sprint. */
    public boolean isSlowDueToUsingItem() {
        return isUsingItem() && !useItem.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT).canSprint();
    }

    /** LocalPlayer.itemUseSpeedMultiplier: what modifyInput scales the keys by while an item is in use. */
    public float itemUseSpeedMultiplier() {
        return useItem.getOrDefault(DataComponents.USE_EFFECTS, UseEffects.DEFAULT).speedMultiplier();
    }

    @Override
    public GameType gameMode() {
        return gameType;
    }

    public void setGameType(GameType gameType) {
        this.gameType = gameType;
    }

    /** Player.closeContainer is protected; LocalPlayer widens it, and so does this: the menu goes back to the inventory menu. */
    /**
     * Ostinato: the state a new LocalPlayer from ClientPacketListener.handleRespawn starts with (no KEEP flags), for
     * the parts of this reused body a fight reads: no effects (and their attribute modifiers), no motion, no fall,
     * no use in progress, no sprint or sneak, an empty attack charge, the hurt and death timers at zero (the
     * invulnerability timer is the server's and private here). Health,
     * food, inventory and attributes come from the server's packets that follow, as they do for vanilla.
     */
    public void respawnReset() {
        removeAllEffects();
        setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        resetFallDistance();
        stopUsingItem();
        setSprinting(false);
        setShiftKeyDown(false);
        resetAttackStrengthTicker();
        hurtTime = 0;
        hurtDuration = 0;
        deathTime = 0;
        dead = false;
        setYRot(-180.0f);
        setXRot(0.0f);
        setHealth(getMaxHealth());
    }

    public void closeContainerLocal() {
        closeContainer();
    }

    /** Ostinato: the entity is never ticked, so the attack-strength ticker must be advanced by the bot. */
    public void tickAttackStrength() {
        this.attackStrengthTicker++;
    }

    /**
     * Ostinato: applies entity data the server sent about this player (absorption, the use-item flags, ...) except the
     * shared flags (sprinting, sneaking, swimming bits) and the pose, which PlayerSim owns and sync() writes each tick.
     */
    /** The sprint bit of a shared-flags value in {@code values} (Entity.FLAG_SPRINTING), or null when they carry none. */
    public static Boolean sprintBit(java.util.List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> values) {
        for (var v : values) {
            if (v.id() == DATA_SHARED_FLAGS_ID.id() && v.value() instanceof Byte flags) {
                return (flags & (1 << 3)) != 0;
            }
        }
        return null;
    }

    public void applyServerData(java.util.List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> values) {
        java.util.List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> keep = new java.util.ArrayList<>(values.size());
        for (var v : values) {
            if (v.id() == DATA_SHARED_FLAGS_ID.id() && v.value() instanceof Byte flags) {
                // Mirror only bit 0 (FLAG_ONFIRE) from server; PlayerSim owns sprinting/sneaking/swimming bits.
                setSharedFlagOnFire((flags & 1) != 0);
            } else if (v.id() != DATA_SHARED_FLAGS_ID.id() && v.id() != DATA_POSE.id()) {
                keep.add(v);
            }
        }
        if (!keep.isEmpty()) {
            getEntityData().assignValues(keep);
        }
    }

    // Ostinato: the entity is never ticked, so vanilla dimensions/eyeHeight stay at the
    // standing value after setPose. playerHead(), objectMouseOver and placement rays
    // must see the current pose; otherwise a sneak-bridge look at a face center misses
    // and READY_TO_PLACE / isLookingAt never fire.
    @Override
    public void setPose(Pose pose) {
        Pose previous = getPose();
        super.setPose(pose);
        if (previous != pose) {
            refreshDimensions();
        }
    }
}

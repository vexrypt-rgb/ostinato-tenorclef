
/*
 * Ostinato: fully headless 26.3 protocol bot. New file, replaces no Baritone code.
 *
 * Tracks nearby entities from play packets so combat can look, walk in, and swing.
 * No client world entity getter exists headlessly.
 */
package baritone.headless;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
import net.minecraft.network.protocol.game.ClientboundDamageEventPacket;
import net.minecraft.network.protocol.game.ClientboundHurtAnimationPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.network.protocol.game.VecDeltaCodec;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.PositionPath;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class HeadlessEntityTracker {

    /** Vanilla living-entity death event. */
    private static final byte DEATH_EVENT = 3;

    public static final class Tracked {
        public final int id;
        public final UUID uuid;
        public final EntityType<?> type;
        public final VecDeltaCodec codec = new VecDeltaCodec();
        public double x, y, z;
        // Ostinato: the position before the latest move packet. Until the server's ping after that packet comes
        // back, Grim still allows (and only allows) the hitbox anywhere between the two, so a hit has to land in both.
        public double px, py, pz;
        private boolean placed;
        public double vx, vy, vz;
        public float yaw, pitch;
        public boolean onGround;
        public boolean alive = true;
        boolean tickFailed;
        /** Mirror mode: the entity object is driven by vanilla's own methods only (never snapped, never discarded here). */
        boolean vanilla;
        public float health = -1f;
        Entity entity;

        Tracked(int id, UUID uuid, EntityType<?> type, double x, double y, double z, float yaw, float pitch) {
            this.id = id;
            this.uuid = uuid;
            this.type = type;
            setPos(x, y, z);
            this.yaw = yaw;
            this.pitch = pitch;
        }

        void setPos(double x, double y, double z) {
            setServerPos(x, y, z);
            syncEntity();
        }

        /** The server's position, without moving the entity object (the mirror interpolates that one instead). */
        void setServerPos(double x, double y, double z) {
            this.px = placed ? this.x : x;
            this.py = placed ? this.y : y;
            this.pz = placed ? this.z : z;
            placed = true;
            this.x = x;
            this.y = y;
            this.z = z;
            codec.setBase(new Vec3(x, y, z));
        }

        void syncEntity() {
            Entity e = this.entity;
            if (e != null && !vanilla) {
                e.setPosRaw(x, y, z);
                e.setBoundingBox(e.getDimensions(e.getPose()).makeBoundingBox(x, y, z));
                e.setYRot(yaw);
                e.setXRot(pitch);
                e.setDeltaMovement(vx, vy, vz);
                e.setOnGround(onGround);
                if (!alive && !e.isRemoved()) {
                    e.discard();
                }
            }
        }

        public AABB box() {
            EntityDimensions dimensions = type.getDimensions();
            return dimensions.makeBoundingBox(x, y, z);
        }

        public AABB previousBox() {
            return type.getDimensions().makeBoundingBox(px, py, pz);
        }

        /** Ostinato: aim between the last two known eye positions, so the crosshair is in both boxes. */
        public Vec3 aimPoint() {
            return new Vec3((x + px) / 2, (y + py) / 2 + type.getDimensions().eyeHeight(), (z + pz) / 2);
        }

        public Vec3 position() {
            return new Vec3(x, y, z);
        }

        public Vec3 eye() {
            return new Vec3(x, y + type.getDimensions().eyeHeight(), z);
        }

        public String typeId() {
            return BuiltInRegistries.ENTITY_TYPE.getKey(type).getPath();
        }
    }

    private final Map<Integer, Tracked> entities = new ConcurrentHashMap<>();
    private volatile Level boundLevel;
    /** Names, game modes and latency of the players on the server. Without it remote players are named {@code player-<id>}. */
    private volatile HeadlessTabList tabList;
    /**
     * Ostinato: the fight mirror. Off (the default) remote entities are snapped to each server position and never ticked,
     * which is all pathing and mining bots read. On, they move and tick as a vanilla client's remote entities do: moves
     * and teleports are interpolated, and each tick runs the entity's own tick (hurt flash, swing, use-item ticks).
     */
    private volatile boolean mirror;

    public void setTabList(HeadlessTabList tabList) {
        this.tabList = tabList;
    }

    public void setMirror(boolean on) {
        this.mirror = on;
        for (Tracked tracked : entities.values()) {
            tracked.vanilla = on;
        }
    }

    /** Players the server added before sending their tab-list entry: a vanilla client skips them. */
    public int skippedPlayers() {
        return skippedPlayers;
    }

    private int skippedPlayers;
    private int damageFallbacks;

    /** Damage events whose source the level could not resolve (the flash was set from a plain hurt instead). Should be 0. */
    public int damageFallbacks() {
        return damageFallbacks;
    }

    /** The three events ClientPacketListener.handleEntityEvent keeps for itself: a guardian beam, a totem pop, a sniffer. */
    private static boolean isSoundOrParticleOnlyEvent(byte id) {
        return id == 21 || id == 35 || id == 63;
    }

    /**
     * ClientPacketListener.handleTeleportEntity and setValuesFromPositionPacket for an entity this client does not own:
     * the new values are the packet's applied over the entity's current ones (relative flags honoured); within 64 blocks
     * they are interpolated to, beyond that the entity is placed.
     */
    private void teleportLikeTheClient(Tracked tracked, ClientboundTeleportEntityPacket teleport) {
        Entity e = tracked.entity;
        PositionMoveRotation current = PositionMoveRotation.of(e);
        PositionMoveRotation next = PositionMoveRotation.calculateAbsolute(current, teleport.change(), teleport.relatives());
        boolean tooBig = current.position().distanceToSqr(next.position()) > 4096.0;
        tracked.setServerPos(next.position().x, next.position().y, next.position().z);
        tracked.vx = next.deltaMovement().x;
        tracked.vy = next.deltaMovement().y;
        tracked.vz = next.deltaMovement().z;
        tracked.yaw = next.yRot();
        tracked.pitch = next.xRot();
        tracked.onGround = teleport.onGround();
        if (!tooBig) {
            e.moveOrInterpolateTo(next.position(), next.yRot(), next.xRot());
            e.setDeltaMovement(next.deltaMovement());
        } else {
            e.setPos(next.position());
            e.setDeltaMovement(next.deltaMovement());
            e.setYRot(next.yRot());
            e.setXRot(next.xRot());
            PositionMoveRotation oldNow = new PositionMoveRotation(e.oldPosition(), Vec3.ZERO, e.yRotO, e.xRotO);
            PositionMoveRotation old = PositionMoveRotation.calculateAbsolute(oldNow, teleport.change(), teleport.relatives());
            e.setOldPosAndRot(old.position(), old.yRot(), old.xRot());
        }
        e.setOnGround(teleport.onGround());
    }

    public boolean mirror() {
        return mirror;
    }

    private int tickErrors;

    public int tickErrors() {
        return tickErrors;
    }

    /**
     * One client tick of every remote living entity when the mirror is on, plus always ticking
     * {@link net.minecraft.world.entity.boss.enderdragon.EnderDragon} so its multi-part hitboxes
     * ({@code head}, {@code getSubEntities()}) stay updated in survival End fights.
     */
    public void tick() {
        Level level = boundLevel;
        if (level == null) {
            return;
        }
        boolean fullMirror = mirror;
        Runnable body = () -> {
            for (Tracked tracked : entities.values()) {
                Entity e = tracked.entity;
                if (e == null || e.isRemoved() || tracked.tickFailed || !(e instanceof net.minecraft.world.entity.LivingEntity)) {
                    continue;
                }
                if (!fullMirror && !(e instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon)) {
                    continue;
                }
                try {
                    // ClientLevel.tickNonPassenger: commonTick() (invulnerableTime, old pos, interpolation, tickCount), then tick()
                    e.commonTick();
                    e.tick();
                } catch (RuntimeException ex) {
                    tracked.tickFailed = true;
                    tickErrors++;
                }
            }
        };
        if (level instanceof HeadlessLevel hl) {
            hl.asClient(body);
        } else {
            body.run();
        }
    }

    public void bindLevel(Level level) {
        this.boundLevel = level;
        if (level != null) {
            for (Tracked tracked : entities.values()) {
                if (tracked.entity == null) {
                    tracked.entity = createEntity(level, tracked);
                    tracked.syncEntity();
                }
            }
        }
    }

    public Iterable<Entity> commonEntities() {
        List<Entity> out = new ArrayList<>(entities.size());
        for (Tracked tracked : entities.values()) {
            if ((tracked.alive || tracked.vanilla) && tracked.entity != null) {
                out.add(tracked.entity);
            }
        }
        return out;
    }

    public Entity commonEntity(int id) {
        Tracked tracked = entities.get(id);
        return tracked == null ? null : tracked.entity;
    }

    private Entity createEntity(Level level, Tracked tracked) {
        if (level == null || tracked == null) {
            return null;
        }
        // A client builds its entities in a client level, and 26.3 picks an entity's interpolation in its constructor
        // (SteppedInterpolationHandler.create: interpolate on a client level, only track on a server one). Built outside
        // the client view (added before the mirror was on, or bound later), a fight's foe snapped to every move.
        if (level instanceof HeadlessLevel hl && !hl.isClientSide()) {
            Entity[] made = new Entity[1];
            hl.asClient(() -> made[0] = createEntity(level, tracked));
            return made[0];
        }
        try {
            Entity e;
            if ("player".equals(tracked.typeId())) {
                HeadlessTabList tab = tabList;
                HeadlessTabList.Row row = tab == null ? null : tab.get(tracked.uuid);
                if (mirror && (row == null || row.profile() == null)) {
                    // ClientPacketListener.createEntityFromPacket: "Server attempted to add player prior to sending player info"
                    skippedPlayers++;
                    return null;
                }
                GameProfile profile = row != null && row.profile() != null ? row.profile()
                        : new GameProfile(tracked.uuid, "player-" + tracked.id);
                e = new RemoteHeadlessPlayer(level, profile, tab);
            } else {
                e = tracked.type.create(level, EntitySpawnReason.LOAD);
            }
            if (e != null) {
                e.setId(tracked.id);
                e.setUUID(tracked.uuid);
                e.setPos(tracked.x, tracked.y, tracked.z);
                e.setYRot(tracked.yaw);
                e.setXRot(tracked.pitch);
                e.setDeltaMovement(tracked.vx, tracked.vy, tracked.vz);
                e.setOnGround(tracked.onGround);
            }
            return e;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * The client's RemotePlayer (net.minecraft.client.player.RemotePlayer, 26.3), for a headless level: no physics, no
     * pose update, the head and the delta movement lerped each aiStep, the entities pushed, the walk animation after the
     * tick. The game mode is the tab list's, as AbstractClientPlayer reads it from PlayerInfo. Interpolation of the
     * position is not here: it is stepped by Entity.commonTick, which the tracker calls before every tick.
     */
    private static final class RemoteHeadlessPlayer extends Player {
        private final HeadlessTabList tab;
        private Vec3 lerpDeltaMovement = Vec3.ZERO;
        private int lerpDeltaMovementSteps;

        RemoteHeadlessPlayer(Level level, GameProfile profile, HeadlessTabList tab) {
            super(level, profile);
            this.tab = tab;
            this.noPhysics = true;
        }

        @Override
        public void tick() {
            super.tick();
            this.calculateEntityAnimation(false);
        }

        @Override
        public void aiStep() {
            if (this.lerpHeadSteps > 0) {
                this.lerpHeadRotationStep(this.lerpHeadSteps, this.lerpYHeadRot);
                this.lerpHeadSteps--;
            }
            if (this.lerpDeltaMovementSteps > 0) {
                this.addDeltaMovement(new Vec3(
                        (this.lerpDeltaMovement.x - this.getDeltaMovement().x) / this.lerpDeltaMovementSteps,
                        (this.lerpDeltaMovement.y - this.getDeltaMovement().y) / this.lerpDeltaMovementSteps,
                        (this.lerpDeltaMovement.z - this.getDeltaMovement().z) / this.lerpDeltaMovementSteps));
                this.lerpDeltaMovementSteps--;
            }
            this.pushEntities();
        }

        @Override
        public void lerpMotion(Vec3 movement) {
            this.lerpDeltaMovement = movement;
            this.lerpDeltaMovementSteps = this.getType().hasUpdateInterval() ? this.getType().updateInterval() + 1 : 1;
        }

        /** RemotePlayer.hurtClient: a hit on a remote player is "hurt" as far as the attacker's own prediction goes (knockback, slowdown). */
        @Override
        public boolean hurtClient(net.minecraft.world.damagesource.DamageSource source) {
            return true;
        }

        @Override
        protected void updatePlayerPose() {
        }

        @Override
        public void recreateFromPacket(ClientboundAddEntityPacket packet) {
            super.recreateFromPacket(packet);
            this.setOldPosAndRot();
        }

        @Override
        public GameType gameMode() {
            HeadlessTabList.Row row = tab == null ? null : tab.get(getUUID());
            return row == null ? GameType.SURVIVAL : row.gameMode();
        }
    }

    /**
     * @return true when this packet is an entity-tracking packet (consumed even if it
     * referred to the bot itself and was ignored here).
     */
    public boolean handle(Object packet, int selfId) {
        // a client handles every packet with a client level; with the mirror on, so does this
        Level level = boundLevel;
        if (mirror && level instanceof HeadlessLevel hl) {
            boolean[] handled = new boolean[1];
            hl.asClient(() -> handled[0] = handleInner(packet, selfId));
            return handled[0];
        }
        return handleInner(packet, selfId);
    }

    /**
     * Ostinato: ClientLevel.removeEntity: the entity object is marked removed (setRemoved, onClientRemoval), not only
     * forgotten. Forgotten only, a fight kept its target object, alive and frozen where the server stopped sending it:
     * after an arena teleport the server removed and re-added each opponent, and both bots fought the other's ghost for
     * the full 120 s (tp10, matches 5 and 7).
     */
    private static void discard(Tracked tracked) {
        Entity e = tracked == null ? null : tracked.entity;
        if (e != null && !e.isRemoved()) {
            e.setRemoved(Entity.RemovalReason.DISCARDED);
            e.onClientRemoval();
        }
    }

    private boolean handleInner(Object packet, int selfId) {
        if (packet instanceof ClientboundAddEntityPacket add) {
            if (add.getId() != selfId) {
                add(add);
            }
            return true;
        }
        if (packet instanceof ClientboundRemoveEntitiesPacket remove) {
            for (int id : remove.entityIds()) {
                if (id != selfId) {
                    discard(entities.remove(id));
                }
            }
            return true;
        }
        if (packet instanceof ClientboundMoveEntityPacket move) {
            int id = HeadlessPacketAccess.moveEntityId(move);
            if (id != selfId) {
                Tracked tracked = entities.get(id);
                if (tracked != null) {
                    if (mirror && tracked.entity != null) {
                        applyMoveInterpolated(tracked, move);
                    } else {
                        applyMove(tracked, move);
                    }
                }
            }
            return true;
        }
        if (packet instanceof ClientboundTeleportEntityPacket teleport) {
            if (teleport.id() != selfId) {
                Tracked tracked = entities.get(teleport.id());
                if (tracked != null) {
                    if (mirror && tracked.entity != null) {
                        teleportLikeTheClient(tracked, teleport);
                    } else {
                        PositionMoveRotation change = teleport.change();
                        Vec3 pos = change.position();
                        tracked.setPos(pos.x, pos.y, pos.z);
                        tracked.vx = change.deltaMovement().x;
                        tracked.vy = change.deltaMovement().y;
                        tracked.vz = change.deltaMovement().z;
                        tracked.yaw = change.yRot();
                        tracked.pitch = change.xRot();
                        tracked.onGround = teleport.onGround();
                        tracked.syncEntity();
                    }
                }
            }
            return true;
        }
        if (packet instanceof ClientboundEntityPositionSyncPacket sync) {
            if (sync.id() != selfId) {
                Tracked tracked = entities.get(sync.id());
                if (tracked != null) {
                    Vec3 pos = sync.position().endPosition();
                    if (mirror && tracked.entity != null) {
                        // handleEntityPositionSync: interpolate, unless it is further than 64 blocks, then snap
                        tracked.setServerPos(pos.x, pos.y, pos.z);
                        tracked.yaw = sync.yRot();
                        tracked.pitch = sync.xRot();
                        tracked.onGround = sync.onGround();
                        Entity e = tracked.entity;
                        e.getPositionCodec().setBase(pos);
                        if (e.position().distanceToSqr(pos) > 4096.0) {
                            e.snapTo(pos, sync.yRot(), sync.xRot());
                        } else {
                            e.moveOrInterpolateTo(sync.position(), sync.yRot(), sync.xRot());
                        }
                        e.setOnGround(sync.onGround());
                    } else {
                        tracked.setPos(pos.x, pos.y, pos.z);
                        tracked.yaw = sync.yRot();
                        tracked.pitch = sync.xRot();
                        tracked.onGround = sync.onGround();
                        tracked.syncEntity();
                    }
                }
            }
            return true;
        }
        if (packet instanceof ClientboundSetEntityMotionPacket motion) {
            if (motion.id() != selfId) {
                Tracked tracked = entities.get(motion.id());
                if (tracked != null) {
                    Vec3 v = motion.movement();
                    tracked.vx = v.x;
                    tracked.vy = v.y;
                    tracked.vz = v.z;
                    if (mirror && tracked.entity != null) {
                        tracked.entity.lerpMotion(v); // handleSetEntityMotion
                    } else {
                        tracked.syncEntity();
                    }
                }
            }
            return true;
        }
        if (packet instanceof ClientboundSetEntityDataPacket data) {
            if (data.id() != selfId) {
                Tracked tracked = entities.get(data.id());
                if (tracked != null && tracked.entity != null) {
                    try {
                        tracked.entity.getEntityData().assignValues(data.packedItems());
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return true;
        }
        if (packet instanceof ClientboundEntityEventPacket event) {
            int id = HeadlessPacketAccess.entityEventId(event);
            Tracked tracked = id == selfId ? null : entities.get(id);
            if (tracked != null && event.getEventId() == DEATH_EVENT) {
                tracked.alive = false;
                tracked.health = 0f;
                if (!mirror) {
                    tracked.syncEntity();
                }
            }
            if (tracked != null && mirror && tracked.entity != null && !isSoundOrParticleOnlyEvent(event.getEventId())) {
                // ClientPacketListener.handleEntityEvent: everything but the three sound/particle cases goes to the entity,
                // death (3) included: the fight reads isDeadOrDying() for a win, and the entity stays until the server removes it
                try {
                    tracked.entity.handleEntityEvent(event.getEventId());
                } catch (RuntimeException ignored) {
                }
            }
            return true;
        }
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket effect) {
            Tracked tracked = effect.getEntityId() == selfId ? null : entities.get(effect.getEntityId());
            if (tracked != null && tracked.entity instanceof LivingEntity living) {
                HeadlessSelfMirror.applyEffect(living, effect);
            }
            return true;
        }
        if (packet instanceof net.minecraft.network.protocol.game.ClientboundRemoveMobEffectPacket gone) {
            Tracked tracked = gone.entityId() == selfId ? null : entities.get(gone.entityId());
            if (tracked != null && tracked.entity instanceof LivingEntity living) {
                living.removeEffectNoUpdate(gone.effect());
            }
            return true;
        }
        if (packet instanceof ClientboundSetEquipmentPacket equip) {
            if (equip.getEntity() != selfId && entities.get(equip.getEntity()) != null
                    && entities.get(equip.getEntity()).entity instanceof LivingEntity living) {
                for (com.mojang.datafixers.util.Pair<EquipmentSlot, net.minecraft.world.item.ItemStack> slot : equip.getSlots()) {
                    try {
                        living.setItemSlot(slot.getFirst(), slot.getSecond());
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            return true;
        }
        if (packet instanceof ClientboundAnimatePacket animate) {
            // handleAnimate, 26.3: action 0 wakes a sleeping player; 1 and 2 are particles. There is no swing here.
            Tracked tracked = animate.getId() == selfId ? null : entities.get(animate.getId());
            if (tracked != null && animate.getAction() == 0 && tracked.entity instanceof Player player) {
                player.stopSleepInBed(false, false);
            }
            return true;
        }
        if (packet instanceof ClientboundSwingAnimationPacket swing) {
            // handleSwingAnimation: a remote swing, with the animation the server names
            Tracked tracked = swing.entityId() == selfId ? null : entities.get(swing.entityId());
            if (tracked != null && tracked.entity instanceof LivingEntity living) {
                living.swing(swing.hand(), swing.animation(), false);
            }
            return true;
        }
        if (packet instanceof ClientboundHurtAnimationPacket hurt) {
            Tracked tracked = hurt.id() == selfId ? null : entities.get(hurt.id());
            if (tracked != null && tracked.entity instanceof LivingEntity living) {
                living.animateHurt(hurt.yaw());
            }
            return true;
        }
        if (packet instanceof ClientboundDamageEventPacket damage) {
            Tracked tracked = damage.entityId() == selfId ? null : entities.get(damage.entityId());
            if (tracked != null && tracked.entity instanceof LivingEntity living && boundLevel != null) {
                try {
                    living.handleDamageEvent(damage.getSource(boundLevel));
                } catch (RuntimeException e) {
                    // a source the level cannot resolve: the flash is what the fight reads, and a plain hurt gives it
                    damageFallbacks++;
                    living.animateHurt(0f);
                }
            }
            return true;
        }
        if (packet instanceof ClientboundTakeItemEntityPacket take) {
            // Ostinato: vanilla auto-collect (and explicit pickup) arrives as TakeItemEntity.
            // Drop the item entity so pickup does not keep pathing at a ghost, and remember
            // the take so a command started after the scoop can still succeed.
            lastTakeEntityId = take.getItemId();
            lastTakePlayerId = take.getPlayerId();
            lastTakeAmount = take.getAmount();
            lastTakeAtNanos = System.nanoTime();
            discard(entities.remove(take.getItemId()));
            return true;
        }
        return false;
    }

    private int lastTakeEntityId = -1;
    private int lastTakePlayerId = -1;
    private int lastTakeAmount;
    private long lastTakeAtNanos;

    boolean tookItemRecently(int playerId, long windowNanos) {
        return tookItemRecently(playerId, -1, windowNanos);
    }

    boolean tookItemRecently(int playerId, int entityId, long windowNanos) {
        return lastTakePlayerId == playerId
                && lastTakeEntityId != -1
                && (entityId < 0 || lastTakeEntityId == entityId)
                && System.nanoTime() - lastTakeAtNanos <= windowNanos;
    }

    private void add(ClientboundAddEntityPacket packet) {
        Tracked tracked = new Tracked(
                packet.getId(), packet.getUUID(), packet.getType(),
                packet.getX(), packet.getY(), packet.getZ(),
                packet.getYRot(), packet.getXRot());
        Vec3 movement = packet.getMovement();
        tracked.vx = movement.x;
        tracked.vy = movement.y;
        tracked.vz = movement.z;
        tracked.vanilla = mirror;
        Level level = boundLevel;
        if (level != null) {
            tracked.entity = createEntity(level, tracked);
            if (mirror && tracked.entity != null) {
                // handleAddEntity: entity.recreateFromPacket(packet), which places it and sets its old position
                tracked.entity.recreateFromPacket(packet);
            }
        }
        tracked.syncEntity();
        discard(entities.put(tracked.id, tracked)); // ClientLevel.addEntity removes an entity with the same id first
    }

    private static void applyMove(Tracked tracked, ClientboundMoveEntityPacket packet) {
        if (packet.hasPosition()) {
            PositionPath path = packet.getPositionDelta().decode(tracked.codec);
            Vec3 end = path.endPosition();
            tracked.setPos(end.x, end.y, end.z);
        }
        if (packet.hasRotation()) {
            tracked.yaw = packet.getYRot();
            tracked.pitch = packet.getXRot();
        }
        tracked.onGround = packet.isOnGround();
        tracked.syncEntity();
    }

    /** A move packet for a mirrored entity: the server position is kept as it is, the entity object moves as a client's does. */
    private static void applyMoveInterpolated(Tracked tracked, ClientboundMoveEntityPacket packet) {
        PositionPath path = null;
        if (packet.hasPosition()) {
            path = packet.getPositionDelta().decode(tracked.codec);
            Vec3 end = path.endPosition();
            tracked.setServerPos(end.x, end.y, end.z);
        }
        if (packet.hasRotation()) {
            tracked.yaw = packet.getYRot();
            tracked.pitch = packet.getXRot();
        }
        tracked.onGround = packet.isOnGround();
        Entity e = tracked.entity;
        if (path != null && packet.hasRotation()) {
            e.moveOrInterpolateTo(path, tracked.yaw, tracked.pitch);
        } else if (path != null) {
            e.moveOrInterpolateTo(path);
        } else if (packet.hasRotation()) {
            e.moveOrInterpolateTo(tracked.yaw, tracked.pitch);
        }
        e.setOnGround(tracked.onGround);
    }

    public Tracked get(int id) {
        return entities.get(id);
    }

    public int size() {
        return entities.size();
    }

    public void clear() {
        for (Tracked t : entities.values()) {
            discard(t); // a new level: nothing of the old one is alive for whoever still holds it
        }
        entities.clear();
    }

    /**
     * Nearest living target matching an optional type path ({@code zombie}) or any monster
     * when {@code typeFilter} is empty.
     */
    public Tracked nearest(Vec3 from, String typeFilter, double maxDistance) {
        String want = typeFilter == null ? "" : typeFilter.toLowerCase(Locale.ROOT);
        if (want.startsWith("minecraft:")) {
            want = want.substring("minecraft:".length());
        }
        Tracked best = null;
        double bestDist = maxDistance * maxDistance;
        for (Tracked tracked : entities.values()) {
            if (!tracked.alive || !isCombatTarget(tracked, want)) {
                continue;
            }
            double d = from.distanceToSqr(tracked.position());
            if (d < bestDist) {
                bestDist = d;
                best = tracked;
            }
        }
        return best;
    }

    public List<Tracked> matching(String typeFilter) {
        String want = typeFilter == null ? "" : typeFilter.toLowerCase(Locale.ROOT);
        if (want.startsWith("minecraft:")) {
            want = want.substring("minecraft:".length());
        }
        List<Tracked> out = new ArrayList<>();
        for (Tracked tracked : entities.values()) {
            if (tracked.alive && isCombatTarget(tracked, want)) {
                out.add(tracked);
            }
        }
        return out;
    }

    static boolean isCombatTarget(Tracked tracked, String typeFilter) {
        if (!typeFilter.isEmpty()) {
            return tracked.typeId().equals(typeFilter);
        }
        return tracked.type.getCategory() == MobCategory.MONSTER;
    }
}

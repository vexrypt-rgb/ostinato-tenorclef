/*
 * Ostinato: fully headless 26.3 protocol bot (Phase 2). New file, replaces no Baritone code.
 *
 * Drives Ostinato's pure-Java PlayerSim from scripted movement intents and turns its predicted
 * position into vanilla serverbound movement packets, one per 20 TPS client tick. No KeyboardInput,
 * no InputOverrideHandler, no LocalPlayer: the sim IS the movement authority for this process.
 */
package baritone.headless;

import baritone.pathing.kinematic.PlayerSim;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.world.entity.player.Input;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class HeadlessMovement {

    /** One contiguous run of identical key intents. */
    public static final class Step {
        public final int ticks;
        public final float yaw;
        /** Look pitch in degrees, sent to the server and used by water swimming. 0 = horizontal. */
        public final float pitch;
        /** 1 forward, -1 back, 0 none. */
        public final int forward;
        /** +1 left, -1 right, 0 none. */
        public final int strafe;
        public final boolean sprint;
        public final boolean jump;
        public final boolean shift;
        public final String label;

        public Step(int ticks, float yaw, int forward, int strafe,
                    boolean sprint, boolean jump, boolean shift, String label) {
            this(ticks, yaw, 0f, forward, strafe, sprint, jump, shift, label);
        }

        public Step(int ticks, float yaw, float pitch, int forward, int strafe,
                    boolean sprint, boolean jump, boolean shift, String label) {
            this.ticks = ticks;
            this.yaw = yaw;
            this.pitch = pitch;
            this.forward = forward;
            this.strafe = strafe;
            this.sprint = sprint;
            this.jump = jump;
            this.shift = shift;
            this.label = label;
        }

        @Override
        public String toString() {
            return ticks + " " + yaw + " " + pitch + " " + forward + " " + strafe + " "
                    + (sprint ? 1 : 0) + " " + (jump ? 1 : 0) + " " + (shift ? 1 : 0) + " #" + label;
        }
    }

    private static final Step IDLE = new Step(Integer.MAX_VALUE, 0f, 0, 0, false, false, false, "idle");

    /** Ostinato Phase 3: what ticks a movement when a live executor, not a scripted course, owns the keys. */
    public interface Driver {
        // Ostinato: null yields to the course; a Step owns this tick without sending packets.
        Step tick(HeadlessBot bot, HeadlessMovement movement);
        default void afterTick(HeadlessMovement movement) { }
        // Ostinato: send a place that was armed during tick(), against the post-sim pose.
        default void flushPlaceAfterPhysics() { }
        default void afterPackets(HeadlessBot bot) { }
        default float[] pollAnalog() { return null; }
    }

    private Driver driver;
    // Ostinato: PlayerSim keeps no rotation; retain the orientation of its latest input.
    private float yaw, pitch;
    private boolean shift;
    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public boolean shift() { return shift; }
    public void rotation(float yaw, float pitch) {
        this.yaw = Mth.wrapDegrees(yaw);
        this.pitch = Mth.wrapDegrees(pitch);
    }

    public void setDriver(Driver driver) {
        this.driver = driver;
    }

    private final HeadlessBlockStateInterface bsi;
    private final PlayerSim sim;
    private final List<Step> steps;
    private int stepIndex;
    private int stepTick;
    private boolean started;
    private boolean finished;
    private Input lastInput = Input.EMPTY;
    private boolean lastSprinting;
    private long simTicks;
    private long positionPackets;
    // Ostinato: last values actually written to a movement packet. Vanilla only
    // includes look in PosRot/Rot when yaw or pitch changed; repeating the same
    // look every tick is what Grim flags as AimDuplicateLook.
    private double lastSentX = Double.NaN;
    private double lastSentY = Double.NaN;
    private double lastSentZ = Double.NaN;
    private float lastSentYaw = Float.NaN;
    private float lastSentPitch = Float.NaN;
    /** The continuous yaw a teleport set (Entity.setYRot, never wrapped): the next look continues from it. */
    private float teleportYaw = Float.NaN;
    private boolean lastSentOnGround;
    private boolean lastSentCollidedH;
    private int positionReminder;
    private long inputPackets;
    private long sprintPackets;
    private long resyncs;
    private double reportedX;
    private double reportedY;
    private double reportedZ;
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());

    public HeadlessMovement(HeadlessBlockStateInterface bsi, List<Step> steps) {
        this.bsi = bsi;
        this.sim = new PlayerSim(new HeadlessSimWorld(bsi));
        this.steps = List.copyOf(steps);
    }

    public static List<Step> parse(List<String> lines) {
        List<Step> out = new ArrayList<>();
        int lineNo = 0;
        for (String raw : lines) {
            lineNo++;
            String line = raw;
            int hash = line.indexOf('#');
            String label = "";
            if (hash >= 0) {
                label = line.substring(hash + 1).trim();
                line = line.substring(0, hash);
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] t = line.split("\\s+");
            if (t.length != 7 && t.length != 8) {
                throw new IllegalArgumentException("course line " + lineNo
                        + ": expected 'ticks yaw [pitch] forward strafe sprint jump shift', got: " + line);
            }
            int ticks = Integer.parseInt(t[0]);
            if (ticks <= 0) {
                throw new IllegalArgumentException("course line " + lineNo + ": ticks must be positive");
            }
            float yaw = Float.parseFloat(t[1]);
            // Ostinato: pitch is optional (column 2) so the flat/walk courses stay 7-column; only water
            // swimming needs a look angle, and our courses swim horizontally at pitch 0.
            float pitch = t.length == 8 ? Float.parseFloat(t[2]) : 0f;
            int arg0 = t.length == 8 ? 2 : 1;
            out.add(new Step(ticks, yaw, pitch, Integer.parseInt(t[arg0 + 1]),
                    Integer.parseInt(t[arg0 + 2]), !t[arg0 + 3].equals("0"), !t[arg0 + 4].equals("0"),
                    !t[arg0 + 5].equals("0"), label.isEmpty() ? "step" + out.size() : label));
        }
        return out;
    }

    public PlayerSim sim() {
        return sim;
    }

    public HeadlessBlockStateInterface blockStates() {
        return bsi;
    }

    public boolean finished() {
        return finished;
    }

    public boolean started() {
        return started;
    }

    /** True while a scripted course still has steps left. An empty course never runs. */
    public boolean courseRunning() {
        return !steps.isEmpty() && !finished && stepIndex < steps.size();
    }

    /** Ticks already consumed in the current course step. A live path does not consume these. */
    public int courseStepTick() {
        return stepTick;
    }

    public long simTicks() {
        return simTicks;
    }

    public long positionPackets() {
        return positionPackets;
    }

    public long inputPackets() {
        return inputPackets;
    }

    public long sprintPackets() {
        return sprintPackets;
    }

    public long resyncs() {
        return resyncs;
    }

    public double reportedX() {
        return reportedX;
    }

    public double reportedY() {
        return reportedY;
    }

    public double reportedZ() {
        return reportedZ;
    }

    public List<String> log() {
        synchronized (log) {
            return new ArrayList<>(log);
        }
    }

    private Step current() {
        if (stepIndex >= steps.size()) {
            return idleStep();
        }
        return steps.get(stepIndex);
    }

    private Step idleStep() {
        return new Step(Integer.MAX_VALUE, yaw, pitch, 0, 0, false, false, false, "idle");
    }

    /** Seed the sim from the server-confirmed spawn position before the first tick. */
    public void start(double x, double y, double z, boolean onGround) {
        sim.x = x;
        sim.y = y;
        sim.z = z;
        sim.vx = sim.vy = sim.vz = 0;
        sim.onGround = onGround;
        sim.sprinting = false;
        sim.swimming = false;
        sim.collidedH = false;
        sim.jumpTicks = 0;
        reportedX = x;
        reportedY = y;
        reportedZ = z;
        lastSentX = Double.NaN;
        lastSentY = Double.NaN;
        lastSentZ = Double.NaN;
        lastSentYaw = Float.NaN;
        lastSentPitch = Float.NaN;
        teleportYaw = Float.NaN;
        positionReminder = 20;
        started = true;
        log.add(String.format("start sim=(%.9f,%.9f,%.9f) onGround=%s steps=%d", x, y, z, onGround, steps.size()));
    }

    /**
     * Start the sim at the confirmed pose. {@code yaw} is the body's yRot as the teleport set it, unwrapped
     * (Entity.setYRot): the first look continues from it, wherever the driver is attached from.
     */
    public void startAt(double x, double y, double z, boolean onGround, float yaw, float pitch) {
        rotation(yaw, pitch);
        start(x, y, z, onGround);
        teleportYaw(yaw);
    }

    /** A server teleport/correction overrides the sim; everything after it is measured from here. */
    public void resync(double x, double y, double z, boolean onGround) {
        resync(x, y, z, onGround, Vec3.ZERO);
    }

    /**
     * Ostinato: as ClientPacketListener.setValuesFromPositionPacket: the position and the packet's delta movement
     * replace the body's. Motion received before the teleport is dropped: vanilla applied it on receipt and the
     * teleport overwrote it, but here it waited for the next sim tick and survived the teleport (seen live: the
     * killing blow's knockback moved the respawned bot 0.35 blocks on its first tick).
     */
    public void resync(double x, double y, double z, boolean onGround, Vec3 delta) {
        synchronized (velocityLock) {
            pendingVelocity = null;
        }
        sim.x = x;
        sim.y = y;
        sim.z = z;
        sim.vx = delta.x;
        sim.vy = delta.y;
        sim.vz = delta.z;
        sim.onGround = onGround;
        sim.sprinting = false;
        sim.jumpTicks = 0;
        reportedX = x;
        reportedY = y;
        reportedZ = z;
        lastSentX = Double.NaN;
        lastSentY = Double.NaN;
        lastSentZ = Double.NaN;
        lastSentYaw = Float.NaN;
        lastSentPitch = Float.NaN;
        positionReminder = 20;
        resyncs++;
        log.add(String.format("resync #%d -> (%.9f,%.9f,%.9f) onGround=%s", resyncs, x, y, z, onGround));
    }

    // Ostinato: SetEntityMotion / explosion knockback arrives on the Netty thread.
    // Queue it and apply at the start of the next sim tick so travel() uses the
    // same delta movement a vanilla client would, instead of racing mid-tick.
    private final Object velocityLock = new Object();
    private Vec3 pendingVelocity;

    /** Knockback: the server owns velocity, so write it straight into the sim. */
    public void applyVelocity(Vec3 v) {
        synchronized (velocityLock) {
            pendingVelocity = v;
        }
        log.add("velocity -> " + v);
    }

    /**
     * A change the bot's own input made to its velocity during this tick, before its physics (Player.attack's 0.6 on a
     * knockback hit). Vanilla's handleKeybinds runs before aiStep, so travel moves from the slowed velocity this same
     * tick. Only from inside {@link #tick} (the live driver's step); a server's velocity goes through applyVelocity.
     */
    void setVelocityThisTick(Vec3 v) {
        sim.vx = v.x;
        sim.vy = v.y;
        sim.vz = v.z;
        log.add("velocity (own input) -> " + v);
    }

    boolean hasPendingVelocity() {
        synchronized (velocityLock) {
            return pendingVelocity != null;
        }
    }

    /**
     * Ostinato: what a new LocalPlayer remembers having sent: lastSentInput Input.EMPTY, wasSprinting false (the server's
     * new ServerPlayer starts the same). Kept from before a respawn, a held key the server never heard again went unsent.
     */
    public void newPlayerInputState() {
        lastInput = Input.EMPTY;
        lastSprinting = false;
    }

    /** Ostinato: drop motion queued for the next sim tick (a respawn makes a new body). */
    public void clearPendingVelocity() {
        synchronized (velocityLock) {
            pendingVelocity = null;
        }
    }

    private void applyPendingVelocity() {
        Vec3 v;
        synchronized (velocityLock) {
            v = pendingVelocity;
            pendingVelocity = null;
        }
        if (v != null) {
            sim.vx = v.x;
            sim.vy = v.y;
            sim.vz = v.z;
        }
    }

    /** Exactly one movement packet and one ClientTickEnd per 20 TPS tick. */

    /** Ostinato: last look written to a movement packet. Place only against this look. */
    /**
     * The server set this player's sprint flag (its entity data, as LocalPlayer takes it). The sim sprints from here on
     * until its own tick stops it; the next tick tells the server when that differs from what it last sent.
     */
    public void serverSprinting(boolean sprinting) {
        if (sim.sprinting != sprinting) {
            log.add("sprint (server data) -> " + sprinting);
        }
        sim.sprinting = sprinting;
    }

    public float lastSentYaw() {
        return lastSentYaw;
    }

    /**
     * The body's continuous yaw, as a client's yRot: the last one sent, else the one a teleport set. Vanilla resolves a
     * relative teleport's rotation against it (ClientPacketListener.setValuesFromPositionPacket), never a wrapped one.
     */
    public float continuityYaw() {
        if (!Float.isNaN(lastSentYaw)) {
            return lastSentYaw;
        }
        return Float.isNaN(teleportYaw) ? yaw : teleportYaw;
    }

    /** A teleport set the body's yaw to {@code yaw}, unwrapped (Entity.setYRot): later looks continue from it. Call after resync. */
    public void teleportYaw(float yaw) {
        this.teleportYaw = yaw;
    }

    public double lastSentX() {
        return lastSentX;
    }

    public double lastSentY() {
        return lastSentY;
    }

    public double lastSentZ() {
        return lastSentZ;
    }

    public float lastSentPitch() {
        return lastSentPitch;
    }

    public boolean lookMatchesLastSent(float yaw, float pitch) {
        // Ostinato: the wire yaw is continuous (see continuousYaw); a look matches it modulo 360.
        return !Float.isNaN(lastSentYaw) && Mth.wrapDegrees(yaw) == Mth.wrapDegrees(lastSentYaw)
                && pitch == lastSentPitch;
    }

    /**
     * Ostinato: vanilla's yRot is never wrapped; a turn through +/-180 goes on to 181, not -179. Sending the wrapped
     * angle made that turn a ~360 degree yaw delta on the wire (Grim AimModulo360 while tracking a zombie). Pick the
     * equivalent of the requested yaw nearest the one last sent, and use that one float for the sim and the packet.
     */
    /** The yaw this tick's movement packet will carry for a requested yaw (see {@link #continuousYaw}). */
    public float wireYaw(float requested) {
        return continuousYaw(requested);
    }

    private float continuousYaw(float requested) {
        float wrapped = Mth.wrapDegrees(requested);
        // after a teleport nothing was sent yet: continue from the yaw the teleport set (the client's yRot), not from 0
        float base = Float.isNaN(lastSentYaw) ? teleportYaw : lastSentYaw;
        if (Float.isNaN(base)) {
            return wrapped;
        }
        float baseWrapped = Mth.wrapDegrees(base);
        if (wrapped == baseWrapped) {
            return base;
        }
        return base + Mth.wrapDegrees(wrapped - baseWrapped);
    }

    /**
     * Ostinato: 26.3 LocalPlayer.aiStep's moveTowardsClosestSpace, at the box's four corners 0.35 of the width out,
     * before travel: a corner inside a suffocating block sets the horizontal speed on one axis to 0.1 toward the
     * nearest side whose neighbouring cell is free. Suffocating is 26.3's #causes_suffocation (#blocks_motion, barrier
     * included) with a full collision box. Missing, a pearl that left the box in the pad's barrier wall let the bot walk
     * on out the far side (collision ignores a block the box already overlaps): crystal-mace-fix-1 G8-2-G9 ended up
     * outside its pad, and its foe held the attack key on the wall to the timeout. A vanilla client is eased back in.
     */
    static void pushOutOfBlocks(PlayerSim sim, net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity source) {
        double w = PlayerSim.HALF_WIDTH * 2 * 0.35;
        closestSpace(sim, level, source, sim.x - w, sim.z + w);
        closestSpace(sim, level, source, sim.x - w, sim.z - w);
        closestSpace(sim, level, source, sim.x + w, sim.z - w);
        closestSpace(sim, level, source, sim.x + w, sim.z + w);
    }

    private static void closestSpace(PlayerSim sim, net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity source, double x, double z) {
        net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.containing(x, sim.y, z);
        if (!suffocatesAt(sim, level, source, pos)) return;
        double xd = x - pos.getX(), zd = z - pos.getZ(), closest = Double.MAX_VALUE;
        net.minecraft.core.Direction dir = null;
        for (net.minecraft.core.Direction d : new net.minecraft.core.Direction[]{net.minecraft.core.Direction.WEST,
                net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.NORTH, net.minecraft.core.Direction.SOUTH}) {
            double axis = d.getAxis().choose(xd, 0.0, zd);
            double edge = d.getAxisDirection() == net.minecraft.core.Direction.AxisDirection.POSITIVE ? 1.0 - axis : axis;
            if (edge < closest && !suffocatesAt(sim, level, source, pos.relative(d))) {
                closest = edge;
                dir = d;
            }
        }
        if (dir == null) return;
        if (dir.getAxis() == net.minecraft.core.Direction.Axis.X) sim.vx = 0.1 * dir.getStepX();
        else sim.vz = 0.1 * dir.getStepZ();
    }

    private static boolean suffocatesAt(PlayerSim sim, net.minecraft.world.level.Level level, net.minecraft.world.entity.Entity source,
                                        net.minecraft.core.BlockPos pos) {
        net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(pos.getX(), sim.y, pos.getZ(), pos.getX() + 1.0,
                sim.y + PlayerSim.HEIGHT, pos.getZ() + 1.0).deflate(1.0E-7);
        return level.collidesWithSuffocatingBlock(source, area);
    }

    public void tick(HeadlessBot bot) {
        if (!started) {
            // Ostinato: seed the look the spawn packet confirmed before a live driver reads the body.
            startAt(bot.x(), bot.y(), bot.z(), bot.onGround(), bot.yRot(), bot.xRot());
        }
        applyPendingVelocity();
        // Ostinato: live intent is selected before the one shared simulation/packet path.
        Step live = driver == null ? null : driver.tick(bot, this);
        // When pathing is idle, keep the last look and apply gravity — do not snap to the
        // placeholder IDLE yaw/pitch of 0, and do not skip the sim.
        Step step = live != null ? live : (courseRunning() ? current() : idleStep());
        float look = continuousYaw(step.yaw);
        yaw = look;
        pitch = step.pitch;
        // Ostinato: 26.3 LocalPlayer.aiStep sets crouching from the shift key before input.tick() reads this tick's
        // keys, and modifyInput's sneak slow-down reads crouching, so the 0.3 starts and ends one tick after the key.
        // maybeBackOffFromEdge reads isShiftKeyDown, this tick's key. Full speed on the release tick was a Grim
        // Simulation flag (0.0137 = 0.0196 * 0.7) when a ladder climb let go of sneak and walked off the top.
        boolean crouching = shift;
        shift = step.shift;
        float[] analog = live == null ? null : driver.pollAnalog();
        Input input = new Input(step.forward > 0, step.forward < 0, step.strafe > 0,
                step.strafe < 0, step.jump, step.shift, step.sprint);
        if (!input.equals(lastInput)) {
            bot.send(new ServerboundPlayerInputPacket(input));
            lastInput = input;
            inputPackets++;
        }

        // Ostinato: the vanilla client branches travel() on whether the player is in a fluid. Match it so the
        // sim predicts water physics instead of air physics; otherwise the server's authoritative position
        // (computed with travelInWater) diverges from the reported sim position and we get a correction.
        HeadlessPlayer body = bot.inventory().player();
        if (body != null) {
            SimAttributes.apply(sim, body);
        }
        // LocalPlayer.modifyInput scales the keys by the used item's speed multiplier, and canStartSprinting refuses a
        // new sprint while the item slows (this tick's use state: a use started by this tick's keys counts, as it does
        // for vanilla, whose handleKeybinds runs before aiStep)
        boolean using = body != null && body.isUsingItem() && !body.isPassenger();
        float useScale = using ? body.itemUseSpeedMultiplier() : 1.0f;
        sim.sprintStartBlocked = body != null && body.isSlowDueToUsingItem() && !body.isPassenger();
        boolean inFluid = sim.inWater() || sim.swimming;
        if (body != null && !body.noPhysics && !body.isPassenger()) pushOutOfBlocks(sim, body.level(), body);
        // LivingEntity.aiStep: an immobile (dead or dying) body drops its impulse and jump after LocalPlayer.aiStep has
        // read the keys, so the input packet and the sprint state still follow the keys. The body keeps moving under
        // its own velocity: a killing blow's knockback plays out on the client until the respawn.
        boolean immobile = body != null && body.isDeadOrDying();
        boolean jump = step.jump && !immobile;
        if (inFluid) {
            sim.tickWater(look, step.pitch, step.forward > 0 && !immobile, step.sprint, jump, step.shift);
        } else if (live != null) {
            // Ostinato: retain PlayerSim physics; use its existing sneak/impulse entry point.
            float[] keys = immobile ? new float[]{0.0f, 0.0f}
                    : PlayerSim.keyInput(step.forward, step.strafe, useScale, crouching);
            if (analog != null && !immobile) {
                double length = Math.max(1.0, Math.hypot(analog[0], analog[1]));
                float scale = crouching ? 0.294f : 0.98f;
                keys = new float[]{(float) (analog[0] / length * scale), (float) (analog[1] / length * scale)};
                if (using) {
                    keys[0] *= useScale;
                    keys[1] *= useScale;
                }
            }
            sim.tickImpulse(look, keys[0], keys[1], step.forward > 0, step.sprint, jump, step.shift);
        } else if (courseRunning() && !immobile) {
            sim.tick(look, step.forward, step.strafe, step.sprint, step.jump);
        } else {
            // Ostinato: no keys, but still fall and land. Skipping this after a finished pillar
            // left the last mid-air pose frozen at onGround=false.
            sim.tickImpulse(look, 0, 0, false, false, false, false);
        }
        simTicks++;
        // Ostinato: publish the stepped body, then place against that pose so
        // UseItemOn and the position packet describe the same tick.
        if (driver != null) driver.afterTick(this);
        if (driver != null && live != null) driver.flushPlaceAfterPhysics();

        if (sim.sprinting != lastSprinting) {
            bot.send(playerCommand(bot.playerId(), sim.sprinting
                    ? ServerboundPlayerCommandPacket.Action.START_SPRINTING
                    : ServerboundPlayerCommandPacket.Action.STOP_SPRINTING));
            lastSprinting = sim.sprinting;
            sprintPackets++;
        }

        reportedX = sim.x;
        reportedY = sim.y;
        reportedZ = sim.z;
        bot.setReportedPosition(sim.x, sim.y, sim.z, sim.onGround, look, step.pitch);
        sendMovementPacket(bot, look, step.pitch);
        // Must be last in the client tick: the server clears receivedPositionThisTick here.
        if (driver != null) {
            driver.afterPackets(bot);
        }
        bot.send(ServerboundClientTickEndPacket.INSTANCE);

        // Ostinato: pathing pauses the course at its exact current tick.
        if (live != null) return;
        stepTick++;
        if (stepTick >= step.ticks && step != IDLE) {
            stepIndex++;
            stepTick = 0;
            log.add(String.format("t=%d after %s sim=(%.9f,%.9f,%.9f) vx=%.6f vy=%.6f vz=%.6f onGround=%s",
                    simTicks, step, sim.x, sim.y, sim.z, sim.vx, sim.vy, sim.vz, sim.onGround));
            if (stepIndex >= steps.size() && !finished) {
                finished = true;
                log.add(String.format("course finished at t=%d sim=(%.9f,%.9f,%.9f)",
                        simTicks, sim.x, sim.y, sim.z));
            }
        }
    }

    // Ostinato: match LocalPlayer.sendPosition(). Repeating PosRot with an
    // unchanged look is not what a vanilla client does and trips AimDuplicateLook.
    // The squared 2.0E-4 test drops the tick after a jump apex (dy ≈ +0.003,
    // dy^2 ≈ 9e-6). A still look has no Rot to carry that position, so the next
    // packet is two physics ticks ahead and Grim reports Simulation 0.075444
    // then 0.076891. The real pillar client sends this tick because its yaw
    // changes. Send any real vertical change.
    private void sendMovementPacket(HeadlessBot bot, float yaw, float pitch) {
        pitch = Mth.wrapDegrees(pitch);
        positionReminder++;
        double dx = sim.x - lastSentX;
        double dy = sim.y - lastSentY;
        double dz = sim.z - lastSentZ;
        // Ostinato parity: LocalPlayer.sendPosition tests lengthSquared > Mth.square(2.0E-4), nothing else.
        boolean posChanged = Double.isNaN(lastSentX)
                || dx * dx + dy * dy + dz * dz > Mth.square(2.0E-4)
                || positionReminder >= 20;
        boolean rotChanged = Float.isNaN(lastSentYaw) || yaw != lastSentYaw || pitch != lastSentPitch;
        boolean statusChanged = sim.onGround != lastSentOnGround || sim.collidedH != lastSentCollidedH;
        if (posChanged && rotChanged) {
            bot.send(new ServerboundMovePlayerPacket.PosRot(
                    sim.x, sim.y, sim.z, yaw, pitch, sim.onGround, sim.collidedH));
        } else if (posChanged) {
            bot.send(new ServerboundMovePlayerPacket.Pos(
                    sim.x, sim.y, sim.z, sim.onGround, sim.collidedH));
        } else if (rotChanged) {
            bot.send(new ServerboundMovePlayerPacket.Rot(
                    yaw, pitch, sim.onGround, sim.collidedH));
        } else if (statusChanged) {
            bot.send(new ServerboundMovePlayerPacket.StatusOnly(sim.onGround, sim.collidedH));
        }
        if (posChanged || rotChanged || statusChanged) {
            positionPackets++;
        }
        if (posChanged) {
            lastSentX = sim.x;
            lastSentY = sim.y;
            lastSentZ = sim.z;
            positionReminder = 0;
        }
        if (rotChanged) {
            lastSentYaw = yaw;
            lastSentPitch = pitch;
        }
        lastSentOnGround = sim.onGround;
        lastSentCollidedH = sim.collidedH;
    }

    /**
     * 26.3's ServerboundPlayerCommandPacket has only Entity-based public constructors, and a plain
     * JVM has no player Entity. Decode it through vanilla's own private wire constructor instead of
     * inventing a packet class or fabricating an Entity.
     */
    static ServerboundPlayerCommandPacket playerCommand(int entityId, ServerboundPlayerCommandPacket.Action action) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            buf.writeVarInt(entityId);
            buf.writeEnum(action);
            buf.writeVarInt(0);
            return ServerboundPlayerCommandPacket.STREAM_CODEC.decode(buf);
        } finally {
            buf.release();
        }
    }

    public String status() {
        return String.format("movement started=%s finished=%s simTicks=%d positions=%d inputs=%d sprints=%d resyncs=%d%n"
                        + "  sim=(%.9f,%.9f,%.9f) vel=(%.6f,%.6f,%.6f) onGround=%s sprinting=%s swimming=%s collidedH=%s%n"
                        + "  reported=(%.9f,%.9f,%.9f) step=%d/%d%n",
                started, finished, simTicks, positionPackets, inputPackets, sprintPackets, resyncs,
                sim.x, sim.y, sim.z, sim.vx, sim.vy, sim.vz, sim.onGround, sim.sprinting, sim.swimming,
                sim.collidedH, reportedX, reportedY, reportedZ,
                Math.min(stepIndex + 1, steps.size()), steps.size());
    }
}

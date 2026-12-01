/*
 * Ostinato: PlayerSim against vanilla 26.3's own movement code, run in the same JVM. Test support, not a test.
 *
 * The truth body is a common-side Player that answers isLocalPlayer() (so, on a client-view level, vanilla moves it
 * exactly as it moves a LocalPlayer: Player.isLocalClientAuthoritative is isLocalPlayer) and whose applyInput() writes
 * xxa/zza/jumping as LocalPlayer.applyInput does. It is ticked the way ClientLevel.tickNonPassenger ticks an entity:
 * commonTick(), then tick(). LocalPlayer.aiStep's own input rules (sprint start/stop, crouch) are outside this: the
 * sprint state PlayerSim chose for the tick is handed to the truth before it moves, so the two differ only in physics.
 */
package baritone.headless;

import baritone.pathing.kinematic.BsiWorld;
import baritone.pathing.kinematic.PlayerSim;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class PlayerSimVanillaDiff {

    /** One tick of keys: forward -1..1, strafe -1..1 (+left), sprint, jump and sneak held, the yaw and pitch faced. */
    record Keys(int forward, int strafe, boolean sprint, boolean jump, float yaw, boolean sneak, float pitch) {
        Keys(int forward, int strafe, boolean sprint, boolean jump, float yaw) {
            this(forward, strafe, sprint, jump, yaw, false, 0f);
        }
    }

    /** A common-side Player that vanilla moves as it moves the local player. */
    static final class TruthPlayer extends Player {
        float inX, inZ;
        boolean jump, sneak;

        TruthPlayer(Level level, GameProfile profile) {
            super(level, profile);
        }

        @Override
        public boolean isLocalPlayer() {
            return true;
        }

        @Override
        public GameType gameMode() {
            return GameType.SURVIVAL;
        }

        /** LocalPlayer.applyInput: xxa/zza from modifyInput, jumping from the jump key. */
        @Override
        public void applyInput() {
            this.xxa = inX;
            this.zza = inZ;
            this.jumping = jump;
        }

        /** LocalPlayer.isHorizontalCollisionMinor (Entity's answers false): the move within 8 degrees of the keys. */
        @Override
        protected boolean isHorizontalCollisionMinor(net.minecraft.world.phys.Vec3 movement) {
            float yRotInRadians = this.getYRot() * (float) (Math.PI / 180.0);
            double yRotSin = net.minecraft.util.Mth.sin(yRotInRadians);
            double yRotCos = net.minecraft.util.Mth.cos(yRotInRadians);
            double globalXA = this.xxa * yRotCos - this.zza * yRotSin;
            double globalZA = this.zza * yRotCos + this.xxa * yRotSin;
            double aLengthSquared = net.minecraft.util.Mth.square(globalXA) + net.minecraft.util.Mth.square(globalZA);
            double movementLengthSquared = net.minecraft.util.Mth.square(movement.x) + net.minecraft.util.Mth.square(movement.z);
            if (!(aLengthSquared < 1.0E-5F) && !(movementLengthSquared < 1.0E-5F)) {
                double dotProduct = globalXA * movement.x + globalZA * movement.z;
                return Math.acos(dotProduct / Math.sqrt(aLengthSquared * movementLengthSquared)) < 0.13962634F;
            }
            return false;
        }

        /** LocalPlayer.isShiftKeyDown: the key (edge back-off and the ladder hold read it). */
        @Override
        public boolean isShiftKeyDown() {
            return sneak;
        }

        /** LocalPlayer.aiStep: goDownInWater with the shift key held, before LivingEntity.aiStep. */
        @Override
        public void aiStep() {
            if (isInWater() && sneak && isAffectedByFluids()) {
                goDownInWater();
            }
            super.aiStep();
        }
    }

    /** What a run found: the first tick the two differ by more than {@code tol}, and the largest difference. */
    record Result(String name, int ticks, int firstDivergence, double maxPos, double maxVel, String firstDetail, double travelled, double simRise) {
        boolean exact(double tol) {
            return maxPos <= tol && maxVel <= tol;
        }

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%-34s ticks=%3d moved=%7.3f first=%4s maxPos=%.3e maxVel=%.3e %s", name, ticks, travelled,
                    firstDivergence < 0 ? "-" : String.valueOf(firstDivergence), maxPos, maxVel, firstDetail == null ? "" : firstDetail);
        }
    }

    static Result run(String name, RegistryAccess.Frozen access, HeadlessChunkStore store, Vec3 start, List<Keys> keys, double tol) {
        return run(name, access, store, start, keys, tol, 0f, null);
    }

    static Result run(String name, RegistryAccess.Frozen access, HeadlessChunkStore store, Vec3 start, List<Keys> keys, double tol, float simYawError) {
        return run(name, access, store, start, keys, tol, simYawError, null);
    }

    /** With effects on the truth body; the sim gets them only through SimAttributes, as the headless bot does. */
    static Result run(String name, RegistryAccess.Frozen access, HeadlessChunkStore store, Vec3 start, List<Keys> keys, double tol,
                      java.util.function.Consumer<Player> effects) {
        return run(name, access, store, start, keys, tol, 0f, effects);
    }

    /** {@code simYawError}: degrees added to the sim's yaw only, for a negative control (it must then diverge). */
    static Result run(String name, RegistryAccess.Frozen access, HeadlessChunkStore store, Vec3 start, List<Keys> keys, double tol, float simYawError,
                      java.util.function.Consumer<Player> effects) {
        HeadlessLevel level = HeadlessLevel.create(store, access);
        TruthPlayer truth = new TruthPlayer(level, new GameProfile(UUID.randomUUID(), "Truth"));
        PlayerSim sim = new PlayerSim(new BsiWorld(new HeadlessBlockStateInterface(store)));
        double vy0 = -0.0784000015258789; // a standing player's, as PlayerSim's tests start
        sim.x = start.x;
        sim.y = start.y;
        sim.z = start.z;
        sim.vy = vy0;
        sim.onGround = true;
        truth.setPos(start);
        truth.setDeltaMovement(0, vy0, 0);
        truth.setOnGround(true);
        truth.setOldPosAndRot();
        if (effects != null) {
            effects.accept(truth);
        }
        boolean crouching = false;
        int first = -1;
        String detail = null;
        double maxPos = 0, maxVel = 0;
        for (int t = 0; t < keys.size(); t++) {
            Keys k = keys.get(t);
            // HeadlessMovement's dispatch: water when in it (or still swimming), else the impulse tick with the
            // sneak slow-down from last tick's key (LocalPlayer.crouching is set before input.tick reads this one)
            SimAttributes.apply(sim, truth);
            float[] in;
            if (sim.inWater() || sim.swimming) {
                in = PlayerSim.keyInput(k.forward() > 0 ? 1 : 0, 0);
                sim.tickWater(k.yaw() + simYawError, k.pitch(), k.forward() > 0, k.sprint(), k.jump(), k.sneak());
            } else {
                in = PlayerSim.keyInput(k.forward(), k.strafe(), false, crouching);
                sim.tickImpulse(k.yaw() + simYawError, in[0], in[1], k.forward() > 0, k.sprint(), k.jump(), k.sneak());
            }
            crouching = k.sneak();
            truth.inX = in[0];
            truth.inZ = in[1];
            truth.jump = k.jump();
            truth.sneak = k.sneak();
            truth.setYRot(k.yaw());
            truth.setXRot(k.pitch());
            truth.setSprinting(sim.sprinting);
            level.asClient(() -> {
                truth.commonTick();
                truth.tick();
            });
            Vec3 p = truth.position(), v = truth.getDeltaMovement();
            double dp = Math.max(Math.abs(p.x - sim.x), Math.max(Math.abs(p.y - sim.y), Math.abs(p.z - sim.z)));
            double dv = Math.max(Math.abs(v.x - sim.vx), Math.max(Math.abs(v.y - sim.vy), Math.abs(v.z - sim.vz)));
            maxPos = Math.max(maxPos, dp);
            maxVel = Math.max(maxVel, dv);
            if (first < 0 && (dp > tol || dv > tol || truth.onGround() != sim.onGround)) {
                first = t;
                detail = String.format(Locale.ROOT, "t=%d vanilla p=(%.9f,%.9f,%.9f) v=(%.9f,%.9f,%.9f) ground=%b | sim p=(%.9f,%.9f,%.9f) v=(%.9f,%.9f,%.9f) ground=%b",
                        t, p.x, p.y, p.z, v.x, v.y, v.z, truth.onGround(), sim.x, sim.y, sim.z, sim.vx, sim.vy, sim.vz, sim.onGround);
            }
        }
        Vec3 end = truth.position();
        return new Result(name, keys.size(), first, maxPos, maxVel, detail, end.distanceTo(start), sim.y - start.y);
    }

    // ------------------------------------------------------------------ worlds and key scripts

    static HeadlessChunkStore flat(BlockState floor) {
        HeadlessChunkStore store = new HeadlessChunkStore();
        store.setDimension(-64, 384);
        for (int cx = -2; cx <= 2; cx++) {
            for (int cz = -2; cz <= 6; cz++) {
                store.createEmptyChunk(cx, cz);
            }
        }
        for (int x = -30; x <= 30; x++) {
            for (int z = -30; z <= 100; z++) {
                store.setBlockState(new BlockPos(x, -61, z), floor);
            }
        }
        return store;
    }

    static List<Keys> repeat(int n, Keys k) {
        List<Keys> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(k);
        }
        return out;
    }

    @SafeVarargs
    static List<Keys> concat(List<Keys>... parts) {
        List<Keys> out = new ArrayList<>();
        for (List<Keys> p : parts) {
            out.addAll(p);
        }
        return out;
    }
}

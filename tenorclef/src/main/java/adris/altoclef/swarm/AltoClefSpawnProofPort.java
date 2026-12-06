package adris.altoclef.swarm;

import adris.altoclef.AltoClef;
import adris.altoclef.swarm.spawnproof.SpawnProofBox;
import adris.altoclef.swarm.spawnproof.SpawnProofRegionReport;
import adris.altoclef.swarm.spawnproof.SpawnProofWorkerDriver;
import adris.altoclef.util.helpers.WorldHelper;
import baritone.api.pathing.goals.GoalNear;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Live 26.3 Fabric adapter for {@link SpawnProofWorkerDriver}, talking to Ostinato STRICTLY through
 * {@code baritone.api.process.ISpawnProofProcess} and {@code baritone.api.pathing.goals.GoalNear}.
 * Zero Baritone internal imports.
 */
final class AltoClefSpawnProofPort implements SpawnProofWorkerDriver.Port {

    private final AltoClef mod;
    private SpawnProofBox activeBox;

    AltoClefSpawnProofPort(AltoClef mod) {
        this.mod = mod;
    }

    @Override
    public String dimension() {
        return WorldHelper.getCurrentDimension().name();
    }

    @Override
    public double[] position() {
        return mod.getPlayer() == null
                ? null
                : new double[]{mod.getPlayer().getX(), mod.getPlayer().getY(), mod.getPlayer().getZ()};
    }

    @Override
    public int torchCount() {
        //#if MC < 260000
        return 0;
        //#else
        //$$ baritone.api.process.ISpawnProofProcess proc = mod.getClientBaritone().getSpawnProofProcess();
        //$$ return proc == null ? 0 : proc.torchCount();
        //#endif
    }

    @Override
    public void goTo(double x, double y, double z) {
        mod.getClientBaritone().getCustomGoalProcess().setGoalAndPath(
                new GoalNear(new BlockPos((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)), 3));
    }

    @Override
    public boolean moving() {
        return mod.getClientBaritone().getCustomGoalProcess().isActive()
                || mod.getClientBaritone().getPathingBehavior().isPathing();
    }

    @Override
    public void stopMoving() {
        if (mod.getClientBaritone() == null) return;
        mod.getClientBaritone().getPathingBehavior().cancelEverything();
        mod.getClientBaritone().getCustomGoalProcess().onLostControl();
    }

    @Override
    public String startLightRegion(SpawnProofBox box, int[] plannedTorchesXYZ, boolean allowLocalFallback) {
        //#if MC < 260000
        return "Spawn-proofing requires Minecraft 26.3 with Ostinato ISpawnProofProcess";
        //#else
        //$$ baritone.api.process.ISpawnProofProcess proc = mod.getClientBaritone().getSpawnProofProcess();
        //$$ if (proc == null) {
        //$$     return "Ostinato ISpawnProofProcess unavailable";
        //$$ }
        //$$ this.activeBox = box;
        //$$ String msg = proc.lightRegion(
        //$$         box.minX(), box.minY(), box.minZ(),
        //$$         box.maxX(), box.maxY(), box.maxZ(),
        //$$         plannedTorchesXYZ, allowLocalFallback);
        //$$ // lightRegion returns a refusal when it did not start running and produced a failed snapshot.
        //$$ if (!proc.isRunning() && proc.outcome().state() == baritone.api.process.ProcessOutcome.State.FAILED) {
        //$$     return msg;
        //$$ }
        //$$ return null;
        //#endif
    }

    @Override
    public boolean lightRegionRunning() {
        //#if MC < 260000
        return false;
        //#else
        //$$ baritone.api.process.ISpawnProofProcess proc = mod.getClientBaritone().getSpawnProofProcess();
        //$$ return proc != null && proc.isRunning();
        //#endif
    }

    @Override
    public SpawnProofRegionReport lastResult(double travelBlocks) {
        //#if MC < 260000
        return null;
        //#else
        //$$ baritone.api.process.ISpawnProofProcess proc = mod.getClientBaritone().getSpawnProofProcess();
        //$$ if (proc == null) return null;
        //$$ baritone.api.process.ISpawnProofProcess.Snapshot s = proc.lastSnapshot();
        //$$ if (s == null || !s.ok()) return null;
        //$$ List<SpawnProofRegionReport.PocketBounds> pocks = new ArrayList<>();
        //$$ if (s.pockets() != null) {
        //$$     for (baritone.api.process.ISpawnProofProcess.PocketInfo p : s.pockets()) {
        //$$         pocks.add(new SpawnProofRegionReport.PocketBounds(
        //$$                 p.cells(),
        //$$                 SpawnProofBox.of(p.minX(), p.minY(), p.minZ(), p.maxX(), p.maxY(), p.maxZ())));
        //$$     }
        //$$ }
        //$$ SpawnProofBox box = activeBox != null
        //$$         ? activeBox
        //$$         : SpawnProofBox.of(s.minX(), s.minY(), s.minZ(), s.maxX(), s.maxY(), s.maxZ());
        //$$ return new SpawnProofRegionReport(
        //$$         dimension(),
        //$$         box,
        //$$         s.verifiedSafe(),
        //$$         s.remainingEligible(),
        //$$         s.unresolvedUnreachable(),
        //$$         s.unknown(),
        //$$         s.notSpawnable(),
        //$$         s.notSurface(),
        //$$         s.torchesPlanned(),
        //$$         s.torchesPlaced(),
        //$$         s.torchesOutsideBox(),
        //$$         s.rounds(),
        //$$         s.settled(),
        //$$         s.outOfTorches(),
        //$$         s.dugBlocks(),
        //$$         s.digOnlyDarkCells(),
        //$$         s.protectedBreakAttempts(),
        //$$         travelBlocks,
        //$$         pocks,
        //$$         s.note());
        //#endif
    }

    @Override
    public void cancelLightRegion() {
        //#if MC >= 260000
        //$$ if (mod.getClientBaritone() != null && mod.getClientBaritone().getSpawnProofProcess() != null) {
        //$$     mod.getClientBaritone().getSpawnProofProcess().cancel();
        //$$ }
        //#endif
    }

    @Override
    public long nowMs() {
        return System.currentTimeMillis();
    }
}

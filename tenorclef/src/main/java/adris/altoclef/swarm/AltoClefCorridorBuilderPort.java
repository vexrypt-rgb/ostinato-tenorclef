package adris.altoclef.swarm;

import adris.altoclef.AltoClef;
import adris.altoclef.swarm.survey.CorridorBuildTask;
import adris.altoclef.swarm.survey.CorridorBuilder;
import adris.altoclef.util.helpers.WorldHelper;
import baritone.api.pathing.goals.GoalXZ;
import net.minecraft.util.math.BlockPos;

/**
 * Live world adapter for {@link CorridorBuilder}, strictly using {@code baritone.api.*}.
 * Navigates to and builds/stages only chunks that scouts have verified and the leader has unlocked
 * via {@code upd}, avoiding blind stalls on unknown terrain.
 */
final class AltoClefCorridorBuilderPort implements CorridorBuilder.Port {
    private final AltoClef mod;
    private final CorridorBuildTask task;
    private boolean roadLaunched;
    private int targetCx, targetCz;
    private boolean hasTarget;

    AltoClefCorridorBuilderPort(AltoClef mod, CorridorBuildTask task) {
        this.mod = mod;
        this.task = task;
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
    public void startBuildChunk(int cx, int cz) {
        targetCx = cx;
        targetCz = cz;
        hasTarget = true;
        int gx = cx * 16 + 8;
        int gz = cz * 16 + 8;
        mod.getClientBaritone().getCustomGoalProcess().setGoalAndPath(new GoalXZ(gx, gz));
        tryTriggerRoadIfReady();
    }

    @Override
    public boolean building() {
        if (!hasTarget || mod.getPlayer() == null) return false;
        //#if MC >= 260000
        //$$ if (roadLaunched && mod.getClientBaritone().getRoadProcess() != null
        //$$         && mod.getClientBaritone().getRoadProcess().isBuildingOrWaiting()) {
        //$$     return true;
        //$$ }
        //#endif
        if (isNearChunk(targetCx, targetCz) && isLoaded(targetCx, targetCz)) {
            return false;
        }
        return mod.getClientBaritone().getCustomGoalProcess().isActive()
                || mod.getClientBaritone().getPathingBehavior().isPathing();
    }

    @Override
    public boolean isChunkBuilt(int cx, int cz) {
        if (mod.getPlayer() == null) return false;
        return isLoaded(cx, cz) && isNearChunk(cx, cz);
    }

    @Override
    public void stopBuilding() {
        hasTarget = false;
        if (mod.getClientBaritone() == null) return;
        mod.getClientBaritone().getPathingBehavior().cancelEverything();
        mod.getClientBaritone().getCustomGoalProcess().onLostControl();
        //#if MC >= 260000
        //$$ if (roadLaunched && mod.getClientBaritone().getRoadProcess() != null
        //$$         && mod.getClientBaritone().getRoadProcess().isBuildingOrWaiting()) {
        //$$     mod.getClientBaritone().getRoadProcess().cancel();
        //$$ }
        //#endif
    }

    @Override
    public long nowMs() {
        return System.currentTimeMillis();
    }

    private boolean isLoaded(int cx, int cz) {
        return mod.getChunkTracker().isChunkLoaded(new BlockPos(cx * 16 + 8, 64, cz * 16 + 8));
    }

    private boolean isNearChunk(int cx, int cz) {
        double dx = (cx * 16.0 + 8.0) - mod.getPlayer().getX();
        double dz = (cz * 16.0 + 8.0) - mod.getPlayer().getZ();
        return Math.hypot(dx, dz) <= 12.0;
    }

    /** If a road spec was attached and all corridor chunks are loaded on this client, hand off to IRoadProcess. */
    private void tryTriggerRoadIfReady() {
        if (roadLaunched || task == null || task.buildSpec() == null || task.buildSpec().isBlank()) return;
        //#if MC >= 260000
        //$$ baritone.api.process.IRoadProcess road = mod.getClientBaritone().getRoadProcess();
        //$$ if (road == null) return;
        //$$ for (long p : task.footprint().orderedChunks()) {
        //$$     if (!isLoaded(adris.altoclef.swarm.survey.SurveyGrid.unpackX(p), adris.altoclef.swarm.survey.SurveyGrid.unpackZ(p))) {
        //$$         return;
        //$$     }
        //$$ }
        //$$ roadLaunched = true;
        //$$ road.planAndBuild(task.buildSpec());
        //#endif
    }
}

package baritone.training.race;

// Ostinato: live collector for every_block_item. It sits in the process chain only while the circuit runs.
// It never sends packets: mining is the normal MineProcess (real look, real left click) and walking is normal
// pathing. Ids no mineable block yields are reported as harness fixtures, never fabricated in the client.

import baritone.Baritone;
import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.process.IMineProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.utils.BetterBlockPos;
import baritone.api.utils.BlockOptionalMetaLookup;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Runs the {@link CollectPlan}: one mining job at a time, reading the inventory into a {@link RaceProgress}
 * every tick. The finished jobs and the fixture list survive a cancel, so {@code #train every_block_item run}
 * started again continues where it was.
 *
 * <p>Speed while it runs comes from three settings it owns (placement penalty, break penalty, cost heuristic);
 * the old values go back in {@link #stop()}. With the circuit off, nothing here is constructed.
 */
public final class RaceCollectProcess extends BaritoneProcessHelper {

    public static final String NAME = "RaceCollect";

    /** Blocks of reach an uncollected drop has to be inside to be worth the walk. */
    private static final double DROP_RADIUS = 5.0;
    /** Ticks one job may spend before it is moved to the fixture list. */
    private static final int JOB_BUDGET = 2400;

    private static RaceCollectProcess INSTANCE;

    private final IMineProcess mine;
    private final RaceProgress progress;
    private final CollectPlan plan;
    private final List<CollectPlan.Job> jobs = new ArrayList<>();
    private final Set<String> doneJobs = new LinkedHashSet<>();
    /** Ids no running job will produce. The harness seeds these server-side; the client only reports them. */
    private final Set<String> fixtures = new LinkedHashSet<>();
    private boolean running;
    private int jobTicks;
    private long ticks;
    private BetterBlockPos jobStart;
    private Saved saved;

    private RaceCollectProcess(Baritone baritone, List<String> onlyJobs) {
        super(baritone);
        this.mine = baritone.getMineProcess();
        CollectableCatalog catalog = CollectableCatalog.fromRegistry();
        this.plan = CollectPlan.forCatalog(catalog, false);
        for (CollectPlan.Job job : plan.jobs()) {
            if (onlyJobs == null || onlyJobs.isEmpty() || onlyJobs.contains(job.first())) {
                jobs.add(job);
            }
        }
        this.progress = RaceProgress.start(catalog);
        this.fixtures.addAll(plan.gives());
    }

    /** The latched runner (running or finished), or null when the circuit never started on this client. */
    public static RaceCollectProcess instance() {
        return INSTANCE;
    }

    /** Start the whole plan, or continue a finished one. */
    public static RaceCollectProcess start(IBaritone baritone) {
        return start(baritone, List.of());
    }

    /** {@code onlyJobs}: story ids to mine before the fixtures. Empty means every job. */
    public static RaceCollectProcess start(IBaritone baritone, List<String> onlyJobs) {
        if (!(baritone instanceof Baritone concrete)) {
            throw new IllegalArgumentException("Baritone expected");
        }
        RaceCollectProcess runner = INSTANCE;
        if (runner == null || runner.finished()) {
            runner = new RaceCollectProcess(concrete, onlyJobs);
            INSTANCE = runner;
        }
        runner.running = true;
        runner.jobTicks = 0;
        runner.jobStart = null;
        if (runner.saved == null) {
            runner.saved = runner.new Saved();
            runner.saved.apply();
        }
        runner.logDirect("every_block_item: " + runner.jobs.size() + " mining jobs, " + runner.fixtures.size()
                + " harness fixtures, " + runner.doneJobs.size() + " jobs already done");
        return runner;
    }

    public RaceProgress progress() {
        return progress;
    }

    public RaceScore score() {
        progress.setTimeTicks(ticks);
        return progress.score();
    }

    /** Fixture ids still missing from the inventory, for the harness to seed with server-side {@code give}. */
    public List<String> givesLeft() {
        List<String> left = new ArrayList<>();
        for (String id : fixtures) {
            if (!has(id)) {
                left.add(id);
            }
        }
        return List.copyOf(left);
    }

    public int jobsDone() {
        return doneJobs.size();
    }

    public int jobsTotal() {
        return jobs.size();
    }

    public int givesTotal() {
        return plan.gives().size();
    }

    public boolean running() {
        return running;
    }

    /** Every mining job has run; the remaining ids are for the harness. */
    public boolean finished() {
        return !running && doneJobs.size() >= jobs.size();
    }

    @Override
    public boolean isActive() {
        return running;
    }

    @Override
    public double priority() {
        return 1.85;
    }

    @Override
    public String displayName0() {
        return NAME + " jobs " + doneJobs.size() + "/" + jobs.size() + " fixtures " + givesLeft().size();
    }

    @Override
    public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
        if (!running || ctx.player() == null || ctx.world() == null) {
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        ticks++;
        drain();
        CollectPlan.Job job = nextJob();
        if (job == null) {
            finish();
            return null;
        }
        return drive(job);
    }

    private void finish() {
        logDirect("every_block_item: " + score().summary());
        stop();
    }

    /** Explicit stop, also used by the finish path: let go of the mine task and restore the settings. */
    public void stop() {
        running = false;
        if (mine.isActive()) {
            mine.cancel();
        }
        if (saved != null) {
            saved.restore();
            saved = null;
        }
    }

    private CollectPlan.Job nextJob() {
        for (CollectPlan.Job job : jobs) {
            if (!doneJobs.contains(job.first())) {
                return job;
            }
        }
        return null;
    }

    private PathingCommand drive(CollectPlan.Job job) {
        if (!mine.isActive() || jobStart == null) {
            List<Block> blocks = blocksFor(job);
            if (!blocks.isEmpty()) {
                BaritoneAPI.getProvider().getWorldScanner().repack(ctx);
                mine.mine(0, new BlockOptionalMetaLookup(blocks.toArray(new Block[0])));
            }
        }
        jobTicks++;
        BetterBlockPos feet = ctx.playerFeet();
        if (jobStart == null || feet.distanceTo(jobStart) > 32) {
            jobStart = feet;
        }
        if (jobTicks % 400 == 0) {
            logDirect("every_block_item: job " + job.first() + " ticks " + jobTicks + " (" + doneJobs.size() + "/"
                    + jobs.size() + ") " + score().summary());
        }
        if (jobDone(job) || jobTicks > JOB_BUDGET) {
            if (jobTicks > JOB_BUDGET) {
                logDirect("every_block_item: " + job.first() + " not collected in " + JOB_BUDGET + " ticks");
            }
            // Ostinato: a family job ends on its first representative, so its other colours must be listed for
            // the harness instead of silently disappearing from the challenge.
            for (String id : job.ids) {
                if (!has(id)) {
                    fixtures.add(id);
                }
            }
            doneJobs.add(job.first());
            mine.cancel();
            jobStart = null;
            jobTicks = 0;
            logDirect("every_block_item: done " + job + " (" + doneJobs.size() + "/" + jobs.size() + ")");
            return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
        }
        PathingCommand drop = nearestDrop();
        return drop != null ? drop : new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
    }

    /** An uncollected drop inside reach: walk onto it, the same walk a player makes to pick it up. */
    private PathingCommand nearestDrop() {
        if (Minecraft.getInstance().level == null) {
            return null;
        }
        ItemEntity best = null;
        double bestSq = DROP_RADIUS * DROP_RADIUS;
        for (ItemEntity entity : Minecraft.getInstance().level.getEntitiesOfClass(ItemEntity.class,
                ctx.player().getBoundingBox().inflate(DROP_RADIUS + 1))) {
            String path = pathOf(entity.getItem().getItem());
            if (path.isEmpty() || has(path)) {
                continue;
            }
            double sq = entity.position().distanceToSqr(ctx.player().position());
            if (sq < bestSq) {
                bestSq = sq;
                best = entity;
            }
        }
        if (best == null) {
            return null;
        }
        return new PathingCommand(new GoalNear(best.blockPosition(), 1), PathingCommandType.REVALIDATE_GOAL_AND_PATH);
    }

    private boolean jobDone(CollectPlan.Job job) {
        for (String id : job.ids) {
            if (has(id)) {
                return true;
            }
            for (String alias : CollectPlan.jobIds(id)) {
                if (has(alias)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean has(String id) {
        String normalized = CollectableCatalog.normalize(id);
        return !normalized.isEmpty()
                && (progress.obtained().contains(normalized) || progress.obtainedBlocks().contains(normalized));
    }

    private List<Block> blocksFor(CollectPlan.Job job) {
        List<Block> blocks = new ArrayList<>();
        for (String raw : job.command().split(",")) {
            for (String id : CollectPlan.jobIds(raw.trim())) {
                Block block = block(id);
                if (block != null && !blocks.contains(block)) {
                    blocks.add(block);
                }
            }
        }
        return blocks;
    }

    private static Block block(String id) {
        String wanted = CollectableCatalog.normalize(id);
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block != null && block.asItem() != Items.AIR
                    && BuiltInRegistries.BLOCK.getKey(block).toString().equals(wanted)) {
                return block;
            }
        }
        return null;
    }

    /** Registry path, independent of how an item renders its {@code toString()}. */
    private static String pathOf(net.minecraft.world.item.Item item) {
        if (item == null || item == Items.AIR) {
            return "";
        }
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    /** What the inventory holds is the live score. Called every tick while running. */
    public void drain() {
        if (ctx.player() == null) {
            return;
        }
        for (ItemStack stack : ctx.player().getInventory().getNonEquipmentItems()) {
            if (stack != null && !stack.isEmpty()) {
                progress.noteObtained(pathOf(stack.getItem()));
            }
        }
    }

    @Override
    public void onLostControl() {
        // Ostinato: another process may take over for a tick; keep the run alive, only release the mine task.
        if (mine.isActive()) {
            mine.cancel();
        }
    }

    /** Settings the runner owns while it runs; restored by {@link #stop()}. */
    final class Saved {
        private final double placePenalty = Baritone.settings().blockPlacementPenalty.value;
        private final double breakPenalty = Baritone.settings().blockBreakAdditionalPenalty.value;
        private final double heuristic = Baritone.settings().costHeuristic.value;

        void apply() {
            Settings settings = Baritone.settings();
            settings.blockPlacementPenalty.value = 8D;
            settings.blockBreakAdditionalPenalty.value = 1D;
            settings.costHeuristic.value = 3.0D;
        }

        void restore() {
            Settings settings = Baritone.settings();
            settings.blockPlacementPenalty.value = placePenalty;
            settings.blockBreakAdditionalPenalty.value = breakPenalty;
            settings.costHeuristic.value = heuristic;
        }
    }
}

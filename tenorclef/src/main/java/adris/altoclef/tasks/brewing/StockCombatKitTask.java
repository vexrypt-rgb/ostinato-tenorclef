package adris.altoclef.tasks.brewing;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.tasksystem.FailureReason;
import adris.altoclef.tasksystem.Task;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Keeps the player's configured combat potions stocked: counts what is held, and when a configured potion has fallen
 * below its threshold brews exactly the missing batch (up to its target) through {@link BrewPotionTask}, then reads the
 * inventory back to confirm every triggered potion reached its target. Ostinato's combat process throws the potions
 * from wherever they sit in the inventory, so held-in-inventory is "stocked".
 * <p>
 * One-shot ({@code @potionkit stock}) stops cleanly once the kit is stocked; watch mode ({@code @potionkit watch}) keeps
 * checking and brews again whenever a threshold is crossed again.
 */
public final class StockCombatKitTask extends Task {

    private final CombatKitStore store;
    private final BlockPos standPos;
    private final int supplyRadius;
    private final boolean watch;
    private final long pollMs;
    private final boolean acquire;

    private CombatPotionKit kit = CombatPotionKit.empty();
    private BrewPotionTask brew;
    private CombatKitPolicy.Report brewingFor;
    private long nextPollMs = 0L;
    private boolean done = false;
    private int batchesBrewed = 0;
    private int potionsBrewed = 0;
    private String lastReport = "";

    public StockCombatKitTask(CombatKitStore store, BlockPos standPos, int supplyRadius, boolean watch, int intervalSeconds) {
        this(store, standPos, supplyRadius, watch, intervalSeconds, false);
    }

    public StockCombatKitTask(CombatKitStore store, BlockPos standPos, int supplyRadius, boolean watch, int intervalSeconds,
                              boolean acquire) {
        this.acquire = acquire;
        this.store = Objects.requireNonNull(store, "store");
        this.standPos = Objects.requireNonNull(standPos, "standPos").toImmutable();
        this.supplyRadius = supplyRadius;
        this.watch = watch;
        this.pollMs = Math.max(1, intervalSeconds) * 1000L;
    }

    public int batchesBrewed() {
        return batchesBrewed;
    }

    public int potionsBrewed() {
        return potionsBrewed;
    }

    public String getStatusLine() {
        return "KIT " + (watch ? "watch" : "stock") + " @ " + standPos.toShortString()
                + " [batches=" + batchesBrewed + ", potions=" + potionsBrewed + "] " + lastReport;
    }

    @Override
    public boolean isFinished() {
        return done;
    }

    @Override
    protected void onStart() {
        kit = store.load();
        for (String skipped : store.skippedLines()) {
            Debug.logWarning("KIT: ignored config line " + skipped);
        }
        Debug.logMessage("KIT: " + (watch ? "watching" : "stocking") + " " + kit.describe());
    }

    @Override
    protected void onStop(Task interruptTask) {
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        if (mod == null || mod.getPlayer() == null || mod.getWorld() == null || done) {
            return null;
        }

        if (brew != null) {
            if (!brew.isFinished()) {
                setDebugState("Brewing missing kit potions: " + brew.getRequest().describe());
                return brew;
            }
            BrewingOutcome out = brew.getOutcome();
            CombatKitPolicy.Report before = brewingFor;
            brew = null;
            brewingFor = null;
            if (!out.isSuccess()) {
                done = true;
                Debug.logWarning("KIT: brewing the missing batch failed: " + out);
                fail(out.failureReason() != null ? out.failureReason() : FailureReason.UNKNOWN,
                        "kit restock failed: " + out.detail(), false);
                return null;
            }
            Map<PotionState, Integer> held = heldPotions(mod);
            if (!CombatKitPolicy.restocked(kit, before, held)) {
                done = true;
                String detail = "brew finished but the kit is still short: " + CombatKitPolicy.evaluate(kit, held).describe();
                Debug.logWarning("KIT: " + detail);
                fail(FailureReason.PRECONDITION_FAILED, detail, false);
                return null;
            }
            batchesBrewed++;
            potionsBrewed += out.producedCount();
            lastReport = "restocked: " + CombatKitPolicy.evaluate(kit, held).describe();
            Debug.logMessage("KIT RESTOCKED: " + lastReport + " (brewed " + out.producedCount() + ")");
            if (!watch) {
                done = true;
                succeed();
                return null;
            }
            nextPollMs = System.currentTimeMillis() + pollMs;
            return null;
        }

        if (kit.isEmpty()) {
            if (!watch) {
                done = true;
                fail(FailureReason.PRECONDITION_FAILED, "no combat potions configured (use @potionkit add <potion> below=<n> target=<m>)", false);
            } else {
                setDebugState("Combat potion kit is empty; watching for configuration");
                kit = store.load();
            }
            return null;
        }

        long now = System.currentTimeMillis();
        if (watch && now < nextPollMs) {
            setDebugState("Watching combat potion kit");
            return null;
        }

        CombatKitPolicy.Report report = CombatKitPolicy.evaluate(kit, heldPotions(mod));
        lastReport = report.describe();
        if (!report.needsBrewing()) {
            if (!watch) {
                done = true;
                Debug.logMessage("KIT: nothing to brew, kit stocked: " + lastReport);
                succeed();
            } else {
                nextPollMs = now + pollMs;
                kit = store.load();
            }
            return null;
        }

        BrewJob job = BrewJob.of(report.orders());
        BrewRequest request = new BrewRequest(job, true, standPos.getX(), standPos.getY(), standPos.getZ(), supplyRadius, acquire);
        Debug.logMessage("KIT: below threshold, brewing only the missing batch: " + report.describe());
        brewingFor = report;
        brew = new BrewPotionTask(request, standPos);
        return brew;
    }

    /** Exact vanilla potion bottles held in the player's inventory, by state. */
    static Map<PotionState, Integer> heldPotions(AltoClef mod) {
        Map<PotionState, Integer> held = new HashMap<>();
        for (ItemStack stack : mod.getItemStorage().getItemStacksPlayerInventory(false)) {
            PotionState st = PotionState.of(BrewPotionTask.toSnapshot(stack));
            if (st != null) {
                held.merge(st, stack.getCount(), Integer::sum);
            }
        }
        return held;
    }

    /** Count of the kit's potions held right now (for status and the {@code check} subcommand). */
    public static CombatKitPolicy.Report check(AltoClef mod, CombatPotionKit kit) {
        return CombatKitPolicy.evaluate(kit, heldPotions(mod));
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof StockCombatKitTask t && standPos.equals(t.standPos) && watch == t.watch;
    }

    @Override
    protected String toDebugString() {
        return "Stock combat kit at " + standPos.toShortString() + (watch ? " (watch)" : "");
    }
}

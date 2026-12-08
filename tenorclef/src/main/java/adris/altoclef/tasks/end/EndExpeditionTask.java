package adris.altoclef.tasks.end;

import adris.altoclef.AltoClef;
import adris.altoclef.tasks.DoToClosestBlockTask;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasks.speedrun.KillEnderDragonTask;
import adris.altoclef.tasks.speedrun.beatgame.BeatMinecraftTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Blocks;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.item.Items;

/**
 * End-to-End 100% vanilla-survival End Expedition task (used by Phase 1 verification and
 * Competition Vanguard/End-City bots):
 * <ol>
 *   <li>Overworld -> Iron/Diamond -> Nether Portal -> Fortress Blazes &amp; Pearls -> Stronghold -> Enter End.</li>
 *   <li>Kill the Ender Dragon (destroying crystals &amp; meleeing dragon).</li>
 *   <li>Pick up the Dragon Egg via vanilla torch-under-block ({@link CollectDragonEggTask}).</li>
 *   <li>Enter an End Gateway via Ender Pearl ({@link EnterEndGatewayTask}).</li>
 *   <li>Find an End City &amp; End Ship and obtain an {@code Elytra} ({@link LootEndCityTask}).</li>
 *   <li>Optionally return through the End exit portal to Overworld to deposit the Egg!</li>
 * </ol>
 */
public class EndExpeditionTask extends Task {

    private final boolean collectEgg;
    private final boolean lootElytra;
    private final boolean returnToOverworld;

    private BeatMinecraftTask reachEndTask;
    private final KillEnderDragonTask killDragonTask = new KillEnderDragonTask(false);
    private final CollectDragonEggTask collectEggTask = new CollectDragonEggTask();
    private final EnterEndGatewayTask enterGatewayTask = new EnterEndGatewayTask();
    private final LootEndCityTask lootEndCityTask = new LootEndCityTask(true);

    private boolean dragonConfirmedDead;

    public EndExpeditionTask(boolean collectEgg, boolean lootElytra, boolean returnToOverworld) {
        this.collectEgg = collectEgg;
        this.lootElytra = lootElytra;
        this.returnToOverworld = returnToOverworld;
    }

    @Override
    protected void onStart() {
        AltoClef mod = AltoClef.getInstance();
        mod.getBehaviour().push();
        mod.getBehaviour().addProtectedItems(Items.DRAGON_EGG, Items.ELYTRA, Items.DRAGON_HEAD, Items.ENDER_PEARL, Items.TORCH);
    }

    @Override
    protected Task onTick() {
        AltoClef mod = AltoClef.getInstance();
        Dimension dim = WorldHelper.getCurrentDimension();

        // If we are NOT in The End yet, run BeatMinecraftTask to gear up, traverse Nether, find Stronghold, and enter End!
        if (dim != Dimension.END) {
            if (dragonConfirmedDead && returnToOverworld
                    && (!collectEgg || mod.getItemStorage().hasItem(Items.DRAGON_EGG))
                    && (!lootElytra || mod.getItemStorage().hasItem(Items.ELYTRA))) {
                setDebugState("End Expedition complete — returned to Overworld!");
                return null;
            }
            if (reachEndTask == null) {
                reachEndTask = new BeatMinecraftTask(mod);
            }
            String sub = reachEndTask.toString();
            setDebugState("Progressing -> " + (sub.length() > 70 ? sub.substring(0, 70) : sub));
            return reachEndTask;
        }

        // We are in The End!
        boolean dragonAlive = mod.getEntityTracker().entityFound(EnderDragonEntity.class);
        boolean crystalsAlive = mod.getEntityTracker().entityFound(EndCrystalEntity.class);
        boolean exitPortalOpen = mod.getBlockScanner().anyFound(Blocks.END_PORTAL);
        if (exitPortalOpen && !dragonAlive) {
            dragonConfirmedDead = true;
        }

        // 1. If Dragon is still alive (or crystals remain and exit portal isn't open), kill the Ender Dragon!
        if (!dragonConfirmedDead && (dragonAlive || crystalsAlive || !exitPortalOpen)) {
            setDebugState("Fighting Ender Dragon in The End");
            return killDragonTask;
        }

        // 2. Dragon is slain — pick up the Dragon Egg before leaving the main island!
        if (collectEgg && !mod.getItemStorage().hasItem(Items.DRAGON_EGG)
                && !EnterEndGatewayTask.isOnOuterEndIslands(mod)) {
            if (mod.getBlockScanner().anyFound(Blocks.DRAGON_EGG)
                    || mod.getEntityTracker().itemDropped(Items.DRAGON_EGG)) {
                setDebugState("Collecting Dragon Egg (torch-under-block)");
                return collectEggTask;
            }
        }

        // 3. Loot End City & End Ship for Elytra!
        if (lootElytra && !mod.getItemStorage().hasItem(Items.ELYTRA)) {
            if (!EnterEndGatewayTask.isOnOuterEndIslands(mod)) {
                setDebugState("Entering End Gateway to Outer End Islands");
                return enterGatewayTask;
            }
            setDebugState("Looting End City & End Ship for Elytra");
            return lootEndCityTask;
        }

        // 4. Return to Overworld if requested
        if (returnToOverworld) {
            if (EnterEndGatewayTask.isOnOuterEndIslands(mod)) {
                setDebugState("Returning via outer End Gateway to main island");
                return enterGatewayTask;
            }
            if (mod.getBlockScanner().anyFound(Blocks.END_PORTAL)) {
                setDebugState("Entering End Exit Portal back to Overworld");
                return new DoToClosestBlockTask(pos -> new GetToBlockTask(pos.up(), false), Blocks.END_PORTAL);
            }
        }

        setDebugState("End Expedition objectives achieved!");
        return null;
    }

    @Override
    protected void onStop(Task interruptTask) {
        AltoClef.getInstance().getBehaviour().pop();
    }

    @Override
    protected boolean isEqual(Task other) {
        return other instanceof EndExpeditionTask o
                && o.collectEgg == this.collectEgg
                && o.lootElytra == this.lootElytra
                && o.returnToOverworld == this.returnToOverworld;
    }

    @Override
    protected String toDebugString() {
        return "End Expedition (Dragon + Egg + Gateway + Elytra)";
    }

    @Override
    public boolean isFinished() {
        AltoClef mod = AltoClef.getInstance();
        boolean eggOk = !collectEgg || mod.getItemStorage().hasItem(Items.DRAGON_EGG);
        boolean elytraOk = !lootElytra || mod.getItemStorage().hasItem(Items.ELYTRA);
        boolean dimOk = !returnToOverworld || WorldHelper.getCurrentDimension() == Dimension.OVERWORLD;
        return dragonConfirmedDead && eggOk && elytraOk && dimOk;
    }
}

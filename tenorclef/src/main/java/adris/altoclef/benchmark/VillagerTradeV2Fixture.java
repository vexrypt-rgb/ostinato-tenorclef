package adris.altoclef.benchmark;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;

//#if MC >= 260000
//$$ import adris.altoclef.tasks.trading.MerchantRecord;
//$$ import adris.altoclef.tasks.trading.TradeWithVillagerTask;
//$$ import adris.altoclef.tasks.trading.VillagerTradeOutcome;
//$$ import adris.altoclef.tasks.trading.WorkstationRestoreLedger;
//$$ import adris.altoclef.tasksystem.Task;
//$$ import adris.altoclef.tasksystem.TaskResult;
//$$ import adris.altoclef.util.ItemComponentReader;
//$$ import adris.altoclef.util.helpers.StorageHelper;
//$$ import net.minecraft.client.Minecraft;
//$$ import net.minecraft.core.BlockPos;
//$$ import net.minecraft.core.Holder;
//$$ import net.minecraft.core.component.DataComponents;
//$$ import net.minecraft.core.registries.Registries;
//$$ import net.minecraft.resources.ResourceKey;
//$$ import net.minecraft.server.MinecraftServer;
//$$ import net.minecraft.server.level.ServerLevel;
//$$ import net.minecraft.server.level.ServerPlayer;
//$$ import net.minecraft.world.Difficulty;
//$$ import net.minecraft.world.entity.Entity;
//$$ import net.minecraft.world.entity.EntitySpawnReason;
//$$ import net.minecraft.world.entity.EntityTypes;
//$$ import net.minecraft.world.entity.item.ItemEntity;
//$$ import net.minecraft.world.entity.npc.villager.Villager;
//$$ import net.minecraft.world.entity.npc.villager.VillagerData;
//$$ import net.minecraft.world.entity.npc.villager.VillagerProfession;
//$$ import net.minecraft.world.item.ItemStack;
//$$ import net.minecraft.world.item.Items;
//$$ import net.minecraft.world.item.enchantment.Enchantment;
//$$ import net.minecraft.world.item.enchantment.Enchantments;
//$$ import net.minecraft.world.item.enchantment.ItemEnchantments;
//$$ import net.minecraft.world.item.trading.ItemCost;
//$$ import net.minecraft.world.item.trading.MerchantOffer;
//$$ import net.minecraft.world.item.trading.MerchantOffers;
//$$ import net.minecraft.world.level.block.Blocks;
//$$ import net.minecraft.world.phys.AABB;
//$$ import java.nio.file.Files;
//$$ import java.nio.file.Path;
//$$ import java.util.ArrayList;
//$$ import java.util.List;
//$$ import java.util.Map;
//$$ import java.util.Optional;
//$$ import java.util.UUID;
//$$ import java.util.concurrent.atomic.AtomicInteger;
//$$ import java.util.concurrent.atomic.AtomicReference;
//#endif

/**
 * Live interactive Minecraft Java 26.3 Fabric acceptance fixture for Wave 2 villager acquisition.
 * <p>
 * Privileged server-side setup + an independent server-side observer, exercising the bot exclusively through the
 * normal player entry point ({@code @get enchanted_book{mending} ... max_emeralds=N wait=S reroll=R}).
 * <ul>
 *     <li>A: three librarians (30 / 20 / 12 emeralds) -> buys from the 12-emerald librarian, spends 12.</li>
 *     <li>B1: best offer sold out, restocked by the world mid-wait -> one purchase, no polling storm.</li>
 *     <li>B2: best stays sold out -> bounded patience, falls back to the 20-emerald librarian.</li>
 *     <li>B3: only merchant stays sold out -> RESTOCK_TIMEOUT, spends 0.</li>
 *     <li>C1: opt-in reroll of an unlocked novice librarian until the target offer appears (offers scripted per rebind).</li>
 *     <li>C2: reroll limit reached -> REROLL_EXHAUSTED, lectern restored, spends 0.</li>
 *     <li>D1: every merchant over-budget -> OVER_BUDGET, spends 0.</li>
 *     <li>D2: reroll opted in but every librarian locked/ambiguous -> REROLL_REFUSED, no block changed.</li>
 *     <li>E: task cancelled mid-reroll -> lectern held + ledger; the next order restores it first.</li>
 *     <li>F: task interrupted + resumed mid-reroll -> cycle finishes, lectern restored.</li>
 * </ul>
 * Reroll offers are scripted by the observer (offers regenerate randomly in vanilla); the lectern break, profession loss,
 * lectern placement and profession rebind are all real vanilla villager behaviour.
 */
public final class VillagerTradeV2Fixture {

    //#if MC >= 260000
    //$$ private static volatile Thread running;
    //#endif

    private VillagerTradeV2Fixture() {
    }

    public static String start(AltoClef mod, boolean exitAfter) {
        //#if MC < 260000
        Debug.logWarning("VILLAGER_V2_FIXTURE is only supported on Minecraft 26.3 interactive Fabric client.");
        return "VILLAGER_V2_FIXTURE unsupported on this MC version";
        //#else
//$$ if (running != null && running.isAlive()) {
//$$             return "VILLAGER_V2_FIXTURE already running";
//$$         }
//$$         Minecraft mc = Minecraft.getInstance();
//$$         if (mc == null || mc.player == null || mc.level == null || mc.getSingleplayerServer() == null) {
//$$             return "VILLAGER_V2_FIXTURE requires an interactive singleplayer world";
//$$         }
//$$         Thread t = new Thread(() -> {
//$$             try {
//$$                 runAll(mc, mod);
//$$             } catch (Throwable e) {
//$$                 Debug.logHarness("VILLAGER_V2_FIXTURE FATAL: " + e);
//$$                 e.printStackTrace();
//$$             } finally {
//$$                 running = null;
//$$                 if (exitAfter || Boolean.getBoolean("tenorclef.villagerFixture.exit")) {
//$$                     Debug.logHarness("VILLAGER_V2_FIXTURE exiting client as requested");
//$$                     mc.execute(mc::stop);
//$$                 }
//$$             }
//$$         }, "VillagerTradeV2Fixture");
//$$         t.setDaemon(true);
//$$         running = t;
//$$         t.start();
//$$         return "VILLAGER_V2_FIXTURE started";
//$$
        //#endif
    }

    //#if MC >= 260000
//$$     // ------------------------------------------------------------------ model
//$$
//$$     private record Audit(int mending, int otherBooks, int emeralds, int plainBooks, int cursor, int lecternItems) {
//$$     }
//$$
//$$     private record Report(String name, boolean passed, String detail) {
//$$     }
//$$
//$$     private record Offer(ResourceKey<Enchantment> enchant, int enchantLevel, int price, int uses, int maxUses) {
//$$     }
//$$
//$$     private static Offer mending(int price, int uses) {
//$$         return new Offer(Enchantments.MENDING, 1, price, uses, 12);
//$$     }
//$$
//$$     private static Offer lookAlike(int price) {
//$$         return new Offer(Enchantments.UNBREAKING, 3, price, 0, 12);
//$$     }
//$$
//$$     private static final int AX = 0;
//$$     private static final int AY = 140;
//$$     private static final int AZ = 0;
//$$     private static final int HALF = 14;
//$$
//$$     @FunctionalInterface
//$$     private interface Setup {
//$$         void run(ServerLevel level, ServerPlayer player, List<Villager> spawned) throws Exception;
//$$     }
//$$
//$$     /** Polled by the fixture thread every 50 ms while the order runs; returns true to stop the run loop. */
//$$     @FunctionalInterface
//$$     private interface Observer {
//$$         boolean poll(Ctx ctx) throws Exception;
//$$     }
//$$
//$$     @FunctionalInterface
//$$     private interface Verifier {
//$$         boolean check(Ctx ctx, Audit audit) throws Exception;
//$$     }
//$$
//$$     /** Everything the observer and verifier need about a run in flight. */
//$$     private static final class Ctx {
//$$         final Minecraft mc;
//$$         final MinecraftServer server;
//$$         final AltoClef mod;
//$$         final List<UUID> villagers = new ArrayList<>();
//$$         final AtomicReference<TradeWithVillagerTask> task = new AtomicReference<>();
//$$         final List<String> notes = new ArrayList<>();
//$$         final AtomicInteger runs = new AtomicInteger();
//$$         long startedMs;
//$$         long finishedMs;
//$$         String blocksBefore = "";
//$$         String blocksAfter = "";
//$$
//$$         Ctx(Minecraft mc, MinecraftServer server, AltoClef mod) {
//$$             this.mc = mc;
//$$             this.server = server;
//$$             this.mod = mod;
//$$         }
//$$
//$$         TradeWithVillagerTask task() {
//$$             return task.get();
//$$         }
//$$
//$$         VillagerTradeOutcome outcome() {
//$$             TradeWithVillagerTask t = task.get();
//$$             return t == null ? null : t.getOutcome();
//$$         }
//$$
//$$         TaskResult result() {
//$$             TradeWithVillagerTask t = task.get();
//$$             return t == null ? null : t.getLastResult();
//$$         }
//$$
//$$         void note(String s) {
//$$             notes.add(s);
//$$             Debug.logHarness("VILLAGER_V2_FIXTURE note: " + s);
//$$         }
//$$     }
//$$
//$$     // ------------------------------------------------------------------ driver
//$$
//$$     private static void runAll(Minecraft mc, AltoClef mod) throws Exception {
//$$         MinecraftServer server = mc.getSingleplayerServer();
//$$         if (server == null) {
//$$             Debug.logHarness("VILLAGER_V2_FIXTURE no integrated server");
//$$             return;
//$$         }
//$$         server.submit(() -> {
//$$             server.setDifficulty(Difficulty.PEACEFUL, true);
//$$             server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamerule advance_time false");
//$$             server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "gamerule advance_weather false");
//$$             server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "time set 4000");
//$$             return null;
//$$         }).get();
//$$
//$$         String only = System.getProperty("tenorclef.villagerFixture.only", "");
//$$         List<Report> reports = new ArrayList<>();
//$$         for (String name : List.of("A", "B1", "B2", "B3", "D1", "D2", "C1", "C2", "E", "F")) {
//$$             if (!only.isBlank() && !List.of(only.split(",")).contains(name)) {
//$$                 continue;
//$$             }
//$$             Ctx ctx = new Ctx(mc, server, mod);
//$$             Report r;
//$$             try {
//$$                 r = switch (name) {
//$$                     case "A" -> scenarioA(ctx);
//$$                     case "B1" -> scenarioB(ctx, "B1_restock_wait_then_buy", true, true);
//$$                     case "B2" -> scenarioB(ctx, "B2_patience_expires_fallback", false, true);
//$$                     case "B3" -> scenarioB(ctx, "B3_restock_timeout_no_fallback", false, false);
//$$                     case "D1" -> scenarioD1(ctx);
//$$                     case "D2" -> scenarioD2(ctx);
//$$                     case "C1" -> scenarioC(ctx, "C1_reroll_until_target", 3, 6);
//$$                     case "C2" -> scenarioC(ctx, "C2_reroll_limit", -1, 2);
//$$                     case "E" -> scenarioE(ctx);
//$$                     default -> scenarioF(ctx);
//$$                 };
//$$             } catch (Throwable t) {
//$$                 r = new Report(name, false, "EXCEPTION " + t);
//$$                 t.printStackTrace();
//$$             }
//$$             reports.add(r);
//$$             Debug.logHarness("VILLAGER_V2_FIXTURE CASE " + r.name() + " => " + (r.passed() ? "PASS" : "FAIL") + " | " + r.detail());
//$$         }
//$$
//$$         int passed = 0;
//$$         StringBuilder text = new StringBuilder();
//$$         for (Report r : reports) {
//$$             if (r.passed()) {
//$$                 passed++;
//$$             }
//$$             text.append("VILLAGER_V2_FIXTURE CASE ").append(r.name()).append(" => ").append(r.passed() ? "PASS" : "FAIL")
//$$                     .append(" | ").append(r.detail()).append('\n');
//$$         }
//$$         String summary = "VILLAGER_V2_FIXTURE SUMMARY passed=" + passed + "/" + reports.size();
//$$         Debug.logHarness(summary);
//$$         text.append(summary).append('\n');
//$$         Path out = mc.gameDirectory.toPath().resolve("villager-trade-v2-fixture-report.txt");
//$$         Files.writeString(out, text.toString());
//$$         Debug.logHarness("VILLAGER_V2_FIXTURE wrote report: " + out.toAbsolutePath());
//$$     }
//$$
//$$     // ------------------------------------------------------------------ scenarios
//$$
//$$     private static Report scenarioA(Ctx ctx) throws Exception {
//$$         List<UUID> ids = ctx.villagers;
//$$         return run(ctx, "A_cheapest_of_three_librarians", 40, 3,
//$$                 (level, player, spawned) -> {
//$$                     spawned.add(spawnLibrarian(level, 6, -5, 0, 1, List.of(mending(30, 0), lookAlike(8)), true));
//$$                     spawned.add(spawnLibrarian(level, 6, 0, 0, 1, List.of(mending(20, 0)), true));
//$$                     spawned.add(spawnLibrarian(level, 6, 5, 0, 1, List.of(lookAlike(4), mending(12, 0)), true));
//$$                     level.setBlockAndUpdate(new BlockPos(AX + 7, AY, AZ - 5), Blocks.LECTERN.defaultBlockState());
//$$                     level.setBlockAndUpdate(new BlockPos(AX + 7, AY, AZ), Blocks.LECTERN.defaultBlockState());
//$$                     level.setBlockAndUpdate(new BlockPos(AX + 7, AY, AZ + 5), Blocks.LECTERN.defaultBlockState());
//$$                 },
//$$                 "@get enchanted_book{mending} 1 max_emeralds=24", 60_000L, null,
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     int usesV1 = usesOfMending(c, ids.get(0));
//$$                     int usesV2 = usesOfMending(c, ids.get(1));
//$$                     int usesV3 = usesOfMending(c, ids.get(2));
//$$                     c.note("uses v1=" + usesV1 + " v2=" + usesV2 + " v3=" + usesV3);
//$$                     return a.mending() == 1 && a.otherBooks() == 0 && a.emeralds() == 28 && a.plainBooks() == 2 && a.cursor() == 0
//$$                             && usesV1 == 0 && usesV2 == 0 && usesV3 == 1
//$$                             && c.result() == TaskResult.SUCCESS && o != null && o.status() == VillagerTradeOutcome.Status.SUCCESS
//$$                             && o.emeraldsSpent() == 12 && c.task().getSession().commitAttempts() == 1
//$$                             && c.task().getPlanner().merchants().size() == 3;
//$$                 });
//$$     }
//$$
//$$     /**
//$$      * B1: best merchant sold out at 12, restocked by the world after ~9 s -> one purchase from it.
//$$      * B2: wait=10, never restocked -> falls back to the 20-emerald librarian.
//$$      * B3: only the sold-out merchant exists, wait=8 -> RESTOCK_TIMEOUT.
//$$      */
//$$     private static Report scenarioB(Ctx ctx, String name, boolean restock, boolean hasBackup) throws Exception {
//$$         List<UUID> ids = ctx.villagers;
//$$         String waitArg = restock ? "wait=90" : (hasBackup ? "wait=10" : "wait=8");
//$$         AtomicReference<Long> restockedAt = new AtomicReference<>();
//$$         AtomicReference<Long> firstInspectMs = new AtomicReference<>();
//$$         return run(ctx, name, 40, 3,
//$$                 (level, player, spawned) -> {
//$$                     spawned.add(spawnLibrarian(level, 6, -3, 0, 1, List.of(lookAlike(5), mending(12, 12)), true));
//$$                     level.setBlockAndUpdate(new BlockPos(AX + 7, AY, AZ - 3), Blocks.LECTERN.defaultBlockState());
//$$                     if (hasBackup) {
//$$                         spawned.add(spawnLibrarian(level, 6, 3, 0, 1, List.of(mending(20, 0)), true));
//$$                         level.setBlockAndUpdate(new BlockPos(AX + 7, AY, AZ + 3), Blocks.LECTERN.defaultBlockState());
//$$                     }
//$$                 },
//$$                 "@get enchanted_book{mending} 1 max_emeralds=24 " + waitArg, 150_000L,
//$$                 c -> {
//$$                     if (restock && restockedAt.get() == null) {
//$$                         TradeWithVillagerTask t = c.task();
//$$                         MerchantRecord best = t == null ? null : t.getPlanner().merchant(ids.get(0).toString());
//$$                         if (best != null && best.inspections() >= 1) {
//$$                             if (firstInspectMs.get() == null) {
//$$                                 firstInspectMs.set(System.currentTimeMillis());
//$$                                 c.note("best merchant first inspected; the world restocks it in 9 s");
//$$                             } else if (System.currentTimeMillis() - firstInspectMs.get() >= 9_000L) {
//$$                                 c.server.submit(() -> {
//$$                                     Villager v = (Villager) c.server.overworld().getEntity(ids.get(0));
//$$                                     // Only reset uses: Villager.restock() also raises demand, which reprices a sold-out offer far over budget.
//$$                                     for (MerchantOffer o : v.getOffers()) {
//$$                                         o.resetUses();
//$$                                     }
//$$                                     return null;
//$$                                 }).get();
//$$                                 restockedAt.set(System.currentTimeMillis());
//$$                                 c.note("world restocked best merchant");
//$$                             }
//$$                         }
//$$                     }
//$$                     return false;
//$$                 },
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     int usesBest = usesOfMending(c, ids.get(0));
//$$                     int usesBackup = hasBackup ? usesOfMending(c, ids.get(1)) : -1;
//$$                     int bestInspections = c.task().getPlanner().merchant(ids.get(0).toString()).inspections();
//$$                     long seconds = (c.finishedMs - c.startedMs) / 1000L;
//$$                     c.note("best uses=" + usesBest + " backup uses=" + usesBackup + " commits=" + c.task().getSession().commitAttempts() + " inspections(best)=" + bestInspections
//$$                             + " rechecks=" + c.task().getPlanner().restockRechecks() + " seconds=" + seconds);
//$$                     if (restock) {
//$$                         return restockedAt.get() != null && a.mending() == 1 && a.emeralds() == 28 && a.plainBooks() == 2
//$$                                 && usesBest == 1 // restocked to 0 by the world, then bought exactly once
//$$                                 && usesBackup == 0 && c.result() == TaskResult.SUCCESS
//$$                                 && o.status() == VillagerTradeOutcome.Status.SUCCESS && o.emeraldsSpent() == 12
//$$                                 && c.task().getSession().commitAttempts() == 1
//$$                                 && bestInspections >= 2 && bestInspections <= 8 && seconds >= 8;
//$$                     }
//$$                     if (hasBackup) {
//$$                         return a.mending() == 1 && a.emeralds() == 20 && a.plainBooks() == 2 && usesBest == 12 && usesBackup == 1
//$$                                 && c.result() == TaskResult.SUCCESS && o.emeraldsSpent() == 20
//$$                                 && c.task().getSession().commitAttempts() == 1 && seconds >= 9;
//$$                     }
//$$                     return a.mending() == 0 && a.emeralds() == 40 && a.plainBooks() == 3 && usesBest == 12
//$$                             && c.result() == TaskResult.FAILURE && o.status() == VillagerTradeOutcome.Status.RESTOCK_TIMEOUT
//$$                             && o.emeraldsSpent() == 0 && c.task().getSession().commitAttempts() == 0 && seconds >= 7;
//$$                 });
//$$     }
//$$
//$$     private static Report scenarioD1(Ctx ctx) throws Exception {
//$$         return run(ctx, "D1_all_over_budget_spends_nothing", 40, 3,
//$$                 (level, player, spawned) -> {
//$$                     spawned.add(spawnLibrarian(level, 6, -4, 0, 1, List.of(mending(30, 0)), true));
//$$                     spawned.add(spawnLibrarian(level, 6, 0, 2, 5, List.of(mending(28, 0), lookAlike(3)), true));
//$$                     spawned.add(spawnLibrarian(level, 6, 4, 0, 1, List.of(lookAlike(2)), true));
//$$                 },
//$$                 "@get enchanted_book{mending} 1 max_emeralds=24", 60_000L, null,
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     c.note("outcome=" + o);
//$$                     return a.mending() == 0 && a.emeralds() == 40 && a.plainBooks() == 3 && a.otherBooks() == 0
//$$                             && c.result() == TaskResult.FAILURE && o.status() == VillagerTradeOutcome.Status.NO_ELIGIBLE_MERCHANT
//$$                             && o.emeraldsSpent() == 0 && o.detail().contains("over budget") && o.detail().contains("no offer");
//$$                 });
//$$     }
//$$
//$$     private static Report scenarioD2(Ctx ctx) throws Exception {
//$$         return run(ctx, "D2_reroll_refused_locked_or_ambiguous", 40, 3,
//$$                 (level, player, spawned) -> {
//$$                     // Locked (traded) librarian beside its lectern.
//$$                     spawned.add(spawnLibrarian(level, 8, -6, 14, 1, List.of(mending(30, 0)), true));
//$$                     level.setBlockAndUpdate(new BlockPos(AX + 9, AY, AZ - 6), Blocks.LECTERN.defaultBlockState());
//$$                     // Unlocked novice that shares an ambiguous lectern with a neighbour.
//$$                     spawned.add(spawnLibrarian(level, 8, 4, 0, 1, List.of(lookAlike(9)), true));
//$$                     spawned.add(spawnLibrarian(level, 10, 4, 0, 1, List.of(lookAlike(9)), true));
//$$                     level.setBlockAndUpdate(new BlockPos(AX + 9, AY, AZ + 4), Blocks.LECTERN.defaultBlockState());
//$$                 },
//$$                 "@get enchanted_book{mending} 1 max_emeralds=24 reroll=5", 60_000L, null,
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     c.note("outcome=" + o + " blocks equal=" + c.blocksBefore.equals(c.blocksAfter));
//$$                     return a.mending() == 0 && a.emeralds() == 40 && a.lecternItems() == 0
//$$                             && c.result() == TaskResult.FAILURE && o.status() == VillagerTradeOutcome.Status.REROLL_REFUSED
//$$                             && o.emeraldsSpent() == 0 && c.blocksBefore.equals(c.blocksAfter)
//$$                             && c.task().getPlanner().rerollsStarted() == 0
//$$                             && o.detail().contains("locked");
//$$                 });
//$$     }
//$$
//$$     /**
//$$      * Real vanilla reroll: an AI librarian next to a lectern, plus a locked librarian with its own lectern that must
//$$      * never be touched. {@code mendingAtRebind} &lt; 0 means the target never appears.
//$$      */
//$$     private static Report scenarioC(Ctx ctx, String name, int mendingAtRebind, int rerollLimit) throws Exception {
//$$         AtomicInteger rebinds = new AtomicInteger();
//$$         AtomicReference<Boolean> wasLibrarian = new AtomicReference<>(Boolean.TRUE);
//$$         return runReroll(ctx, name, rerollLimit, mendingAtRebind, rebinds, wasLibrarian, false, false,
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     boolean lecternBack = lecternPresent(c, rerollLecternPos());
//$$                     boolean lockedIntact = lockedNeighbourIntact(c);
//$$                     c.note("rebinds=" + rebinds.get() + " lecternBack=" + lecternBack + " lockedIntact=" + lockedIntact
//$$                             + " blocksEqual=" + c.blocksBefore.equals(c.blocksAfter) + " rerolls=" + c.task().getPlanner().rerollsStarted());
//$$                     if (mendingAtRebind > 0) {
//$$                         return a.mending() == 1 && a.emeralds() == 24 && a.plainBooks() == 2 && a.lecternItems() == 0
//$$                                 && c.result() == TaskResult.SUCCESS && o.status() == VillagerTradeOutcome.Status.SUCCESS
//$$                                 && o.emeraldsSpent() == 16 && rebinds.get() == mendingAtRebind
//$$                                 && c.task().getPlanner().rerollsStarted() == mendingAtRebind
//$$                                 && lecternBack && lockedIntact && c.blocksBefore.equals(c.blocksAfter);
//$$                     }
//$$                     return a.mending() == 0 && a.emeralds() == 40 && a.plainBooks() == 3 && a.lecternItems() == 0
//$$                             && c.result() == TaskResult.FAILURE && o.status() == VillagerTradeOutcome.Status.REROLL_EXHAUSTED
//$$                             && o.emeraldsSpent() == 0 && c.task().getPlanner().rerollsStarted() == rerollLimit
//$$                             && lecternBack && lockedIntact && c.blocksBefore.equals(c.blocksAfter);
//$$                 });
//$$     }
//$$
//$$     /** E: cancel (like @stop) once the lectern is broken and held; the next identical order restores it first. */
//$$     private static Report scenarioE(Ctx ctx) throws Exception {
//$$         AtomicInteger rebinds = new AtomicInteger();
//$$         AtomicReference<Boolean> wasLibrarian = new AtomicReference<>(Boolean.TRUE);
//$$         return runReroll(ctx, "E_cancel_mid_reroll_then_restore", 6, 1, rebinds, wasLibrarian, true, false,
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     boolean lecternBack = lecternPresent(c, rerollLecternPos());
//$$                     boolean lockedIntact = lockedNeighbourIntact(c);
//$$                     c.note("runs=" + c.runs.get() + " rebinds=" + rebinds.get() + " lecternBack=" + lecternBack
//$$                             + " ledgerEmpty=" + WorkstationRestoreLedger.isEmpty() + " blocksEqual=" + c.blocksBefore.equals(c.blocksAfter));
//$$                     return c.runs.get() == 2 && a.mending() == 1 && a.emeralds() == 24 && a.lecternItems() == 0
//$$                             && c.result() == TaskResult.SUCCESS && o.status() == VillagerTradeOutcome.Status.SUCCESS
//$$                             && lecternBack && lockedIntact && WorkstationRestoreLedger.isEmpty() && c.blocksBefore.equals(c.blocksAfter);
//$$                 });
//$$     }
//$$
//$$     /** F: interrupt (chain onInterrupt, then resume) once the lectern is broken: the same task finishes the cycle. */
//$$     private static Report scenarioF(Ctx ctx) throws Exception {
//$$         AtomicInteger rebinds = new AtomicInteger();
//$$         AtomicReference<Boolean> wasLibrarian = new AtomicReference<>(Boolean.TRUE);
//$$         return runReroll(ctx, "F_interrupt_resume_mid_reroll", 6, 1, rebinds, wasLibrarian, false, true,
//$$                 (c, a) -> {
//$$                     VillagerTradeOutcome o = c.outcome();
//$$                     boolean lecternBack = lecternPresent(c, rerollLecternPos());
//$$                     boolean lockedIntact = lockedNeighbourIntact(c);
//$$                     c.note("rebinds=" + rebinds.get() + " lecternBack=" + lecternBack + " blocksEqual=" + c.blocksBefore.equals(c.blocksAfter));
//$$                     return a.mending() == 1 && a.emeralds() == 24 && a.lecternItems() == 0
//$$                             && c.result() == TaskResult.SUCCESS && o.status() == VillagerTradeOutcome.Status.SUCCESS
//$$                             && lecternBack && lockedIntact && c.blocksBefore.equals(c.blocksAfter);
//$$                 });
//$$     }
//$$
//$$     // ------------------------------------------------------------------ reroll arena
//$$
//$$     private static final int R_X = 8;
//$$     private static final int R_Z = -5;
//$$     private static final int L_X = 8;
//$$     private static final int L_Z = 6;
//$$
//$$     private static BlockPos rerollLecternPos() {
//$$         return new BlockPos(AX + R_X + 1, AY, AZ + R_Z);
//$$     }
//$$
//$$     private static boolean lecternPresent(Ctx c, BlockPos pos) throws Exception {
//$$         return c.server.submit(() -> c.server.overworld().getBlockState(pos).is(Blocks.LECTERN)).get();
//$$     }
//$$
//$$     private static boolean lockedNeighbourIntact(Ctx c) throws Exception {
//$$         UUID locked = c.villagers.get(0);
//$$         return c.server.submit(() -> {
//$$             Villager v = (Villager) c.server.overworld().getEntity(locked);
//$$             return v != null && v.getVillagerData().profession().is(VillagerProfession.LIBRARIAN)
//$$                     && v.getVillagerXp() == 10
//$$                     && c.server.overworld().getBlockState(new BlockPos(AX + L_X + 1, AY, AZ + L_Z)).is(Blocks.LECTERN);
//$$         }).get();
//$$     }
//$$
//$$     private static Report runReroll(Ctx ctx,
//$$                                     String name,
//$$                                     int rerollLimit,
//$$                                     int mendingAtRebind,
//$$                                     AtomicInteger rebinds,
//$$                                     AtomicReference<Boolean> wasLibrarian,
//$$                                     boolean cancelWhenHeld,
//$$                                     boolean interruptWhenBroken,
//$$                                     Verifier verifier) throws Exception {
//$$         AtomicInteger phaseFlag = new AtomicInteger();
//$$         return run(ctx, name, 40, 3,
//$$                 (level, player, spawned) -> {
//$$                     // L: becomes a locked librarian once it has CLAIMED its own lectern (see claimPhase in run()).
//$$                     spawned.add(spawnVillager(level, L_X, L_Z, VillagerProfession.NONE, 1, 0, List.of(), false));
//$$                     level.setBlockAndUpdate(new BlockPos(AX + L_X + 1, AY, AZ + L_Z), Blocks.LECTERN.defaultBlockState());
//$$                 },
//$$                 "@get enchanted_book{mending} 1 max_emeralds=24 reroll=" + rerollLimit + " villager=%R%", 420_000L,
//$$                 c -> scriptReroll(c, rebinds, wasLibrarian, mendingAtRebind, cancelWhenHeld, interruptWhenBroken, phaseFlag),
//$$                 verifier);
//$$     }
//$$
//$$     /** Observer for reroll scenarios: scripts the offers a rebind produces and injects the interruption. */
//$$     private static boolean scriptReroll(Ctx c,
//$$                                         AtomicInteger rebinds,
//$$                                         AtomicReference<Boolean> wasLibrarian,
//$$                                         int mendingAtRebind,
//$$                                         boolean cancelWhenHeld,
//$$                                         boolean interruptWhenBroken,
//$$                                         AtomicInteger phaseFlag) throws Exception {
//$$         UUID rid = c.villagers.get(1);
//$$         BlockPos lecternPos = rerollLecternPos();
//$$         boolean[] state = c.server.submit(() -> {
//$$             ServerLevel level = c.server.overworld();
//$$             Villager v = (Villager) level.getEntity(rid);
//$$             boolean librarian = v != null && v.getVillagerData().profession().is(VillagerProfession.LIBRARIAN);
//$$             boolean lectern = level.getBlockState(lecternPos).is(Blocks.LECTERN);
//$$             ServerPlayer sp = c.server.getPlayerList().getPlayers().get(0);
//$$             boolean held = false;
//$$             for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
//$$                 if (sp.getInventory().getItem(i).is(Items.LECTERN)) {
//$$                     held = true;
//$$                 }
//$$             }
//$$             if (librarian && !wasLibrarian.get()) {
//$$                 int n = rebinds.incrementAndGet();
//$$                 List<Offer> script = (mendingAtRebind > 0 && n >= mendingAtRebind)
//$$                         ? List.of(lookAlike(9), mending(16, 0)) : List.of(lookAlike(9 + n));
//$$                 v.setOffers(buildOffers(level, script));
//$$             }
//$$             wasLibrarian.set(librarian);
//$$             return new boolean[]{librarian, lectern, held};
//$$         }).get();
//$$         boolean lecternPresent = state[1];
//$$         boolean held = state[2];
//$$         if (cancelWhenHeld && phaseFlag.get() == 0 && !lecternPresent && held) {
//$$             phaseFlag.set(1);
//$$             c.note("cancelling the order while the lectern is broken and held");
//$$             c.mc.submit(() -> {
//$$                 c.mod.cancelUserTask();
//$$                 StorageHelper.closeScreen();
//$$                 return null;
//$$             }).get();
//$$             Thread.sleep(1500L);
//$$             c.note("ledger pending after cancel=" + !WorkstationRestoreLedger.isEmpty());
//$$             if (WorkstationRestoreLedger.isEmpty() || lecternPresent(c, lecternPos)) {
//$$                 c.note("expected a pending restore and an empty lectern position after cancel");
//$$                 return true;
//$$             }
//$$             c.runs.incrementAndGet();
//$$             dispatch(c, null);
//$$         }
//$$         if (interruptWhenBroken && phaseFlag.get() == 0 && !lecternPresent && held) {
//$$             phaseFlag.set(1);
//$$             c.note("interrupting the order (chain interrupt + resume) while the lectern is broken");
//$$             c.mc.submit(() -> {
//$$                 c.mod.getUserTaskChain().onInterrupt(null);
//$$                 StorageHelper.closeScreen();
//$$                 return null;
//$$             }).get();
//$$         }
//$$         return false;
//$$     }
//$$
//$$     // ------------------------------------------------------------------ runner
//$$
//$$     private static String pendingCommand;
//$$
//$$     private static void dispatch(Ctx c, String cmd) throws Exception {
//$$         String commandLine = cmd != null ? cmd : pendingCommand;
//$$         AtomicReference<TradeWithVillagerTask> ref = new AtomicReference<>();
//$$         c.mc.submit(() -> {
//$$             AltoClef.getCommandExecutor().execute(commandLine);
//$$             Task current = c.mod.getUserTaskChain().getCurrentTask();
//$$             if (current instanceof TradeWithVillagerTask tvt) {
//$$                 ref.set(tvt);
//$$             }
//$$             return null;
//$$         }).get();
//$$         c.task.set(ref.get());
//$$         if (ref.get() == null) {
//$$             c.note("command did not start a TradeWithVillagerTask: " + commandLine);
//$$         }
//$$     }
//$$
//$$     private static Report run(Ctx c,
//$$                               String name,
//$$                               int emeralds,
//$$                               int books,
//$$                               Setup setup,
//$$                               String command,
//$$                               long timeoutMs,
//$$                               Observer observer,
//$$                               Verifier verifier) throws Exception {
//$$         MinecraftServer server = c.server;
//$$         c.mc.submit(() -> {
//$$             c.mod.cancelUserTask();
//$$             StorageHelper.closeScreen();
//$$             return null;
//$$         }).get();
//$$         WorkstationRestoreLedger.clear();
//$$
//$$         server.submit(() -> {
//$$             ServerLevel level = server.overworld();
//$$             clearArena(level);
//$$             ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
//$$             sp.closeContainer();
//$$             sp.getInventory().clearContent();
//$$             sp.containerMenu.setCarried(ItemStack.EMPTY);
//$$             sp.getInventory().add(new ItemStack(Items.EMERALD, emeralds));
//$$             sp.getInventory().add(new ItemStack(Items.BOOK, books));
//$$             sp.setHealth(sp.getMaxHealth());
//$$             sp.getFoodData().setFoodLevel(20);
//$$             sp.teleportTo(AX + 0.5, AY, AZ + 0.5);
//$$             sp.inventoryMenu.broadcastChanges();
//$$             List<Villager> spawned = new ArrayList<>();
//$$             try {
//$$                 setup.run(level, sp, spawned);
//$$             } catch (Exception e) {
//$$                 throw new RuntimeException(e);
//$$             }
//$$             for (Villager v : spawned) {
//$$                 c.villagers.add(v.getUUID());
//$$             }
//$$             return null;
//$$         }).get();
//$$         Debug.logHarness("VILLAGER_V2_FIXTURE " + name + " setup done, villagers=" + c.villagers);
//$$
//$$         // Reroll arenas: 1) the locked neighbour L claims ITS lectern with a real brain and is then locked with trader XP,
//$$         // so its workstation is genuinely taken; 2) only then does R appear next to its own free lectern and claim it.
//$$         if (name.startsWith("C") || name.startsWith("E") || name.startsWith("F")) {
//$$             UUID lid = c.villagers.get(0);
//$$             if (!awaitLibrarian(c, lid, 120_000L)) {
//$$                 return new Report(name, false, "locked neighbour never claimed its lectern (arena setup)");
//$$             }
//$$             c.server.submit(() -> {
//$$                 ServerLevel level = c.server.overworld();
//$$                 Villager l = (Villager) level.getEntity(lid);
//$$                 l.setVillagerXp(10);
//$$                 l.setOffers(buildOffers(level, List.of(mending(40, 0))));
//$$                 // A fence pen (7x7 interior) around R's lectern, like a trading cell: R cannot roam off to other lecterns.
//$$                 for (int x = R_X - 3; x <= R_X + 5; x++) {
//$$                     level.setBlockAndUpdate(new BlockPos(AX + x, AY, AZ + R_Z - 4), Blocks.OAK_FENCE.defaultBlockState());
//$$                     level.setBlockAndUpdate(new BlockPos(AX + x, AY, AZ + R_Z + 4), Blocks.OAK_FENCE.defaultBlockState());
//$$                 }
//$$                 for (int z = R_Z - 3; z <= R_Z + 3; z++) {
//$$                     level.setBlockAndUpdate(new BlockPos(AX + R_X - 3, AY, AZ + z), Blocks.OAK_FENCE.defaultBlockState());
//$$                     level.setBlockAndUpdate(new BlockPos(AX + R_X + 5, AY, AZ + z), Blocks.OAK_FENCE.defaultBlockState());
//$$                 }
//$$                 c.server.getPlayerList().getPlayers().get(0).teleportTo(AX + R_X + 3.5, AY, AZ + R_Z + 1.5);
//$$                 level.setBlockAndUpdate(rerollLecternPos(), Blocks.LECTERN.defaultBlockState());
//$$                 Villager r = spawnVillager(level, R_X, R_Z, VillagerProfession.NONE, 1, 0, List.of(), false);
//$$                 c.villagers.add(r.getUUID());
//$$                 return null;
//$$             }).get();
//$$             UUID rid = c.villagers.get(1);
//$$             if (!awaitLibrarian(c, rid, 120_000L)) {
//$$                 return new Report(name, false, "villager never acquired the lectern profession (arena setup)");
//$$             }
//$$             c.server.submit(() -> {
//$$                 Villager v = (Villager) c.server.overworld().getEntity(rid);
//$$                 v.setOffers(buildOffers(c.server.overworld(), List.of(lookAlike(9))));
//$$                 return null;
//$$             }).get();
//$$         }
//$$         Thread.sleep(800L);
//$$
//$$         String cmd = command.replace("%R%", c.villagers.get(c.villagers.size() - 1).toString());
//$$         pendingCommand = cmd;
//$$         c.blocksBefore = blockHash(c);
//$$         c.startedMs = System.currentTimeMillis();
//$$         c.runs.set(1);
//$$         dispatch(c, cmd);
//$$
//$$         long deadline = c.startedMs + timeoutMs;
//$$         while (System.currentTimeMillis() < deadline) {
//$$             Thread.sleep(50L);
//$$             TradeWithVillagerTask t = c.task();
//$$             if (t == null) {
//$$                 break;
//$$             }
//$$             if (observer != null && observer.poll(c)) {
//$$                 break;
//$$             }
//$$             t = c.task();
//$$             boolean chainActive = c.mc.submit(() -> c.mod.getUserTaskChain().isActive()).get();
//$$             if (!chainActive || t.getSession().isTerminal()) {
//$$                 break;
//$$             }
//$$         }
//$$         c.finishedMs = System.currentTimeMillis();
//$$         boolean timedOut = c.finishedMs >= deadline;
//$$         // Settle: the server returns payment slots on container close.
//$$         Thread.sleep(800L);
//$$         c.blocksAfter = blockHash(c);
//$$         Audit audit = auditServerInventory(server);
//$$         TradeWithVillagerTask t = c.task();
//$$         String detail = "audit=" + audit + " result=" + c.result() + " outcome=" + c.outcome()
//$$                 + " seconds=" + ((c.finishedMs - c.startedMs) / 1000L) + (timedOut ? " TIMED_OUT" : "")
//$$                 + " notes=" + c.notes;
//$$         boolean ok = !timedOut && t != null && verifier.check(c, audit);
//$$         c.mc.submit(() -> {
//$$             c.mod.cancelUserTask();
//$$             StorageHelper.closeScreen();
//$$             return null;
//$$         }).get();
//$$         return new Report(name, ok, detail);
//$$     }
//$$
//$$     private static boolean awaitLibrarian(Ctx c, UUID id, long timeoutMs) throws Exception {
//$$         long end = System.currentTimeMillis() + timeoutMs;
//$$         while (System.currentTimeMillis() < end) {
//$$             boolean lib = c.server.submit(() -> {
//$$                 Villager v = (Villager) c.server.overworld().getEntity(id);
//$$                 return v != null && v.getVillagerData().profession().is(VillagerProfession.LIBRARIAN);
//$$             }).get();
//$$             if (lib) {
//$$                 return true;
//$$             }
//$$             Thread.sleep(250L);
//$$         }
//$$         return false;
//$$     }
//$$
//$$     // ------------------------------------------------------------------ world helpers
//$$
//$$     private static void clearArena(ServerLevel level) {
//$$         AABB box = new AABB(AX - HALF - 4, AY - 4, AZ - HALF - 4, AX + HALF + 4, AY + 12, AZ + HALF + 4);
//$$         for (Entity e : level.getEntities((Entity) null, box, ent -> ent instanceof Villager || ent instanceof ItemEntity)) {
//$$             e.discard();
//$$         }
//$$         for (int dx = -HALF; dx <= HALF; dx++) {
//$$             for (int dz = -HALF; dz <= HALF; dz++) {
//$$                 level.setBlockAndUpdate(new BlockPos(AX + dx, AY - 1, AZ + dz), Blocks.STONE.defaultBlockState());
//$$                 for (int dy = 0; dy <= 5; dy++) {
//$$                     level.setBlockAndUpdate(new BlockPos(AX + dx, AY + dy, AZ + dz), Blocks.AIR.defaultBlockState());
//$$                 }
//$$             }
//$$         }
//$$     }
//$$
//$$     private static Villager spawnLibrarian(ServerLevel level, int dx, int dz, int xp, int vlevel, List<Offer> offers, boolean noAi) {
//$$         return spawnVillager(level, dx, dz, VillagerProfession.LIBRARIAN, vlevel, xp, offers, noAi);
//$$     }
//$$
//$$     private static Villager spawnLibrarianXp(ServerLevel level, int dx, int dz, int xp, List<Offer> offers, boolean noAi) {
//$$         return spawnVillager(level, dx, dz, VillagerProfession.LIBRARIAN, 1, xp, offers, noAi);
//$$     }
//$$
//$$     private static Villager spawnVillager(ServerLevel level,
//$$                                           int dx,
//$$                                           int dz,
//$$                                           ResourceKey<VillagerProfession> profession,
//$$                                           int vlevel,
//$$                                           int xp,
//$$                                           List<Offer> offers,
//$$                                           boolean noAi) {
//$$         Villager v = EntityTypes.VILLAGER.create(level, EntitySpawnReason.COMMAND);
//$$         if (v == null) {
//$$             throw new IllegalStateException("Failed to create Villager entity");
//$$         }
//$$         v.setPos(AX + dx + 0.5, AY, AZ + dz + 0.5);
//$$         v.setNoAi(noAi);
//$$         v.setPermanentlyInvulnerable(true);
//$$         v.setPersistenceRequired();
//$$         VillagerData vd = v.getVillagerData().withProfession(level.registryAccess(), profession).withLevel(vlevel);
//$$         v.setVillagerData(vd);
//$$         v.setVillagerXp(xp);
//$$         if (!offers.isEmpty()) {
//$$             v.setOffers(buildOffers(level, offers));
//$$         }
//$$         level.addFreshEntity(v);
//$$         return v;
//$$     }
//$$
//$$     private static MerchantOffers buildOffers(ServerLevel level, List<Offer> offers) {
//$$         MerchantOffers result = new MerchantOffers();
//$$         for (Offer o : offers) {
//$$             result.add(new MerchantOffer(new ItemCost(Items.EMERALD, o.price()), Optional.of(new ItemCost(Items.BOOK, 1)),
//$$                     makeEnchantedBook(level, o.enchant(), o.enchantLevel()), o.uses(), o.maxUses(), 1, 0.2f));
//$$         }
//$$         return result;
//$$     }
//$$
//$$     private static ItemStack makeEnchantedBook(ServerLevel level, ResourceKey<Enchantment> key, int enchantLevel) {
//$$         Holder<Enchantment> holder = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key);
//$$         ItemEnchantments.Mutable mut = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
//$$         mut.set(holder, enchantLevel);
//$$         ItemStack book = new ItemStack(Items.ENCHANTED_BOOK, 1);
//$$         book.set(DataComponents.STORED_ENCHANTMENTS, mut.toImmutable());
//$$         return book;
//$$     }
//$$
//$$     private static int usesOfMending(Ctx c, UUID id) throws Exception {
//$$         return c.server.submit(() -> {
//$$             Villager v = (Villager) c.server.overworld().getEntity(id);
//$$             if (v == null) {
//$$                 return -1;
//$$             }
//$$             for (MerchantOffer o : v.getOffers()) {
//$$                 Map<String, Integer> ench = ItemComponentReader.readEnchantments(o.getResult());
//$$                 if (ench.size() == 1 && Integer.valueOf(1).equals(ench.get("minecraft:mending"))) {
//$$                     return o.getUses();
//$$                 }
//$$             }
//$$             return -1;
//$$         }).get();
//$$     }
//$$
//$$     /** Hash of every block in the hall volume so "no other block changed" is a strict equality check. */
//$$     private static String blockHash(Ctx c) throws Exception {
//$$         return c.server.submit(() -> {
//$$             ServerLevel level = c.server.overworld();
//$$             StringBuilder sb = new StringBuilder();
//$$             long h = 1125899906842597L;
//$$             for (int x = AX - HALF; x <= AX + HALF; x++) {
//$$                 for (int z = AZ - HALF; z <= AZ + HALF; z++) {
//$$                     for (int y = AY - 1; y <= AY + 5; y++) {
//$$                         h = 31 * h + level.getBlockState(new BlockPos(x, y, z)).hashCode();
//$$                     }
//$$                 }
//$$             }
//$$             return sb.append(h).toString();
//$$         }).get();
//$$     }
//$$
//$$     private static Audit auditServerInventory(MinecraftServer server) throws Exception {
//$$         return server.submit(() -> {
//$$             ServerPlayer sp = server.getPlayerList().getPlayers().get(0);
//$$             int mending = 0;
//$$             int otherBooks = 0;
//$$             int emeralds = 0;
//$$             int plainBooks = 0;
//$$             int lecterns = 0;
//$$             for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
//$$                 ItemStack s = sp.getInventory().getItem(i);
//$$                 if (s.isEmpty()) continue;
//$$                 if (s.is(Items.EMERALD)) {
//$$                     emeralds += s.getCount();
//$$                 } else if (s.is(Items.BOOK)) {
//$$                     plainBooks += s.getCount();
//$$                 } else if (s.is(Items.LECTERN)) {
//$$                     lecterns += s.getCount();
//$$                 } else if (s.is(Items.ENCHANTED_BOOK)) {
//$$                     Map<String, Integer> ench = ItemComponentReader.readEnchantments(s);
//$$                     if (ench.size() == 1 && Integer.valueOf(1).equals(ench.get("minecraft:mending"))) {
//$$                         mending += s.getCount();
//$$                     } else {
//$$                         otherBooks += s.getCount();
//$$                     }
//$$                 }
//$$             }
//$$             ItemStack carried = sp.containerMenu.getCarried();
//$$             return new Audit(mending, otherBooks, emeralds, plainBooks, carried.isEmpty() ? 0 : carried.getCount(), lecterns);
//$$         }).get();
//$$     }
//$$
    //#endif
}

/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.behavior;

import baritone.swarm.center.feed.FeedReader;
import baritone.swarm.center.feed.SwarmView;
import baritone.swarm.lease.BotLeaseGuard;
import baritone.swarm.lease.LeaseCoordinator;
import baritone.swarm.lease.LeaseFence;
import baritone.swarm.rts.ChestScheduler;
import baritone.swarm.rts.StoragePlan;
import baritone.swarm.rts.ArmorPlan;
import baritone.Baritone;
import baritone.api.event.events.TickEvent;
import baritone.api.pathing.goals.GoalGetToBlock;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import baritone.api.process.ProcessOutcome;
import baritone.api.rts.IRanchRoleRunner;
import baritone.api.rts.RanchRoleRunners;
import baritone.api.utils.BlockOptionalMetaLookup;
import baritone.api.utils.Helper;
import baritone.api.utils.Rotation;
import baritone.api.utils.RotationUtils;
import baritone.api.utils.input.Input;
import baritone.swarm.rts.Role;
import baritone.swarm.rts.RoleItems;
import baritone.swarm.rts.RoleLoop;
import baritone.swarm.rts.RoleOrder;
import baritone.utils.BaritoneProcessHelper;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Ostinato: RTS mode roles ({@code docs/rts-mode.md}). The pure {@link RoleLoop} decides; this class only starts
 * and stops existing processes (farm, mine) and runs the one new step, a chest deposit, as a process of its own.
 *
 * <p>Controls only: the deposit walks with the normal path executor, turns with the normal look step, opens the
 * chest with the use key, and moves items with {@code QUICK_MOVE} clicks on the open vanilla chest screen while no
 * movement, attack or use key is held. Nothing here builds a packet.
 */
public final class RoleBehavior extends Behavior implements Helper {

    private volatile RoleOrder pending;
    private RoleLoop loop;
    private final Deposit deposit;
    private int lastFreeSlots = -1;
    private int lastOutput;
    private int deposited;
    // Ostinato: RTS leases (docs/rts-mode.md section 2). A role given region= runs under that region lease once the
    // bot has held it; its deposits then wait for a chest lease the coordinator's scheduler grants one bot at a time.
    private boolean leased;
    private long regionMissingSince = -1;
    private String awaitChest;
    private long awaitSince;
    private volatile long generation;
    private volatile int depositSerial;
    private volatile boolean lastDepositOk;
    public static final long CHEST_WAIT_MS = 120_000;
    public static final long LEASE_GRACE_MS = 3_000;

    public RoleBehavior(Baritone baritone) {
        super(baritone);
        deposit = new Deposit(baritone);
    }

    /** Registered with the pathing control manager by {@link Baritone}. */
    public IBaritoneProcess process() {
        return deposit;
    }

    /** From {@code #role}. Thread-safe: it takes effect on the next client tick. */
    public void assign(RoleOrder order) {
        pending = order;
    }

    public Role role() {
        RoleLoop l = loop;
        return l == null ? Role.IDLE : l.order().role;
    }

    /** One line for {@code #role status}, the feed and the tile. */
    public String describe() {
        RoleLoop l = loop;
        if (l == null || l.order().role == Role.IDLE) {
            return "idle";
        }
        if (l.order().role == Role.STORAGE) {
            return "storage " + (deposit.isActive() ? "work" : "wait") + " (" + storageNote + ")"
                    + (leased ? " leased" : "") + " chests=" + l.order().chests.size();
        }
        if (l.order().role == Role.ARMORER) {
            return "armorer " + (deposit.isActive() ? "work" : "wait") + " (" + armorNote + ") set=" + l.order().set
                    + " delivered=" + armorDelivered;
        }
        if (l.order().role == Role.RANCHER) {
            String note = ranchNote;
            IRanchRoleRunner r = RanchRoleRunners.get();
            if (r != null) {
                String d = r.describe();
                if (d != null && !d.isEmpty()) {
                    note = d;
                }
            }
            return "rancher " + phase() + (note.isEmpty() ? "" : " (" + note + ")")
                    + " visits=" + ranchVisits + " stored=" + deposited;
        }
        String chestWait = awaitChest == null ? "" : " wait-chest=" + awaitChest;
        return l.order().role.id + " " + l.phase().name().toLowerCase() + (l.note().isEmpty() ? "" : " (" + l.note() + ")")
                + chestWait + (leased ? " leased" : "")
                + " deposits=" + l.deposits() + " stored=" + deposited + " free=" + lastFreeSlots + " output=" + lastOutput;
    }

    public String phase() {
        RoleLoop l = loop;
        if (l == null) {
            return "idle";
        }
        if (l.order().role == Role.RANCHER) {
            if (depositPending()) {
                return "deposit";
            }
            IRanchRoleRunner r = RanchRoleRunners.get();
            return (ranchWasActive || (r != null && r.isVisitActive())) ? "work" : "wait";
        }
        return l.phase().name().toLowerCase();
    }

    /** Ostinato: bumped on every assignment; the swarm executor ties a {@code role} command to one generation. */
    public long generation() {
        return generation;
    }

    /** Ostinato: deposits finished (done or failed) so far, and whether the last one stored its items. */
    public int depositSerial() {
        return depositSerial;
    }

    public boolean lastDepositOk() {
        return lastDepositOk;
    }

    /** Ostinato: true while a deposit is walking/clicking or waiting for its chest lease. */
    public boolean depositPending() {
        return deposit.isActive() || awaitChest != null;
    }

    /** Ostinato: an authorised lease on exactly this reservation key, from the swarm lease guard. */
    private boolean holds(String key) {
        try {
            BotLeaseGuard g = baritone.getSwarmBehavior().leaseGuard();
            return key != null && g != null && g.holds(key);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private char dim() {
        return baritone.getSwarmBehavior().dimLetter();
    }

    public String orderLine() {
        RoleLoop l = loop;
        return l == null ? "role idle" : l.order().line();
    }

    @Override
    public void onTick(TickEvent event) {
        if (event.getType() != TickEvent.Type.IN) {
            return;
        }
        if (++schedTick % 20 == 0) {
            scheduleChests();
        }
        RoleOrder next = pending;
        if (next != null) {
            pending = null;
            RoleLoop prev = loop;
            if (prev != null && prev.order().role == Role.RANCHER) {
                ranchStop();
            }
            stopWork();
            deposit.cancel();
            loop = next.role == Role.IDLE ? null : new RoleLoop(next);
            deposited = 0; // Ostinato: "stored so far" counts this assignment only
            leased = false;
            regionMissingSince = -1;
            awaitChest = null;
            storageReset();
            armorReset();
            ranchReset();
            if (next.role == Role.RANCHER) {
                IRanchRoleRunner r = RanchRoleRunners.get();
                if (r != null) {
                    String msg = r.onAssigned(next.line(), next.intervalSec * 1000L);
                    if (msg != null && !msg.isEmpty()) {
                        ranchNote = msg;
                    }
                } else {
                    ranchNote = "no ranch runner registered";
                }
            }
            generation++;
            logDirect("role: " + next.line());
        }
        RoleLoop l = loop;
        LocalPlayer p = ctx.player();
        if (l == null || p == null) {
            return;
        }
        RoleOrder o = l.order();
        // Ostinato: a region role keeps working only while its region lease is valid (revoked or expired: idle).
        if (o.region != null && Baritone.settings().swarmLeases.value) {
            if (holds(o.regionKey(dim()))) {
                if (!leased) {
                    logDirect("role " + o.role.id + ": region lease " + o.regionKey(dim()) + " held");
                }
                leased = true;
                regionMissingSince = -1;
            } else if (leased) {
                long now = System.currentTimeMillis();
                if (regionMissingSince < 0) {
                    regionMissingSince = now;
                } else if (now - regionMissingSince > LEASE_GRACE_MS) {
                    logDirect("role " + o.role.id + ": region lease ended; idle");
                    stopWork();
                    deposit.cancel();
                    awaitChest = null;
                    loop = null;
                    generation++;
                    return;
                }
            }
        }
        // Ostinato: a leased deposit starts only once this bot holds the chest lease.
        if (awaitChest != null) {
            if (holds(awaitChest)) {
                logDirect("role deposit: chest lease " + awaitChest + " held; depositing");
                awaitChest = null;
                deposit.start(new BlockPos(o.chest[0], o.chest[1], o.chest[2]), o);
            } else if (System.currentTimeMillis() - awaitSince > CHEST_WAIT_MS) {
                logDirect("role deposit: no chest lease for " + awaitChest + " in " + CHEST_WAIT_MS / 1000 + " s");
                awaitChest = null;
                deposit.failLater("no chest lease");
            }
        }
        if (o.role == Role.STORAGE) {
            storageTick(o); // Ostinato: the organizer runs its own visit loop
            return;
        }
        if (o.role == Role.ARMORER) {
            armorTick(o); // Ostinato: gather -> craft -> equip or deliver, its own visit loop
            return;
        }
        if (o.role == Role.RANCHER) {
            ranchTick(o); // Ostinato: bounded recurring schedule delegating husbandry policy to TenorClef
            return;
        }
        int free = 0;
        java.util.List<ItemStack> stacks = new java.util.ArrayList<>();
        for (ItemStack st : p.getInventory().getNonEquipmentItems()) {
            if (st.isEmpty()) {
                free++;
            } else {
                stacks.add(st);
            }
        }
        // Ostinato: count only what a deposit would really move, so kept seeds never trigger another deposit.
        int output = 0;
        for (ItemStack st : movable(stacks, o)) {
            output += st.getCount();
        }
        lastFreeSlots = free;
        lastOutput = output;
        IBaritoneProcess work = workProcess(o.role);
        boolean workActive = work != null && work.isActive();
        ProcessOutcome wo = work == null ? ProcessOutcome.NONE : work.outcome();
        boolean workFailed = !workActive && wo.state() == ProcessOutcome.State.FAILED && workRequest >= 0
                && wo.request() == workRequest;
        boolean depDone = deposit.takeDone();
        String depFail = deposit.takeFailure();
        if (depDone || depFail != null) {
            lastDepositOk = depDone && depFail == null;
            depositSerial++;
        }
        RoleLoop.Step step = l.step(new RoleLoop.Inputs(System.currentTimeMillis(), free, output, workActive,
                workFailed, depositPending(), depDone, depFail));
        if (!step.start()) {
            return;
        }
        logDirect("role " + o.role.id + ": " + step.phase().name().toLowerCase() + " - " + step.note());
        switch (step.phase()) {
            case WORK -> startWork(o);
            case DEPOSIT -> {
                stopWork();
                if (leased && o.chest != null) {
                    // Ostinato: one bot per chest: ask the coordinator's scheduler (it reads this feed) and wait.
                    awaitChest = o.chestKey(dim());
                    awaitSince = System.currentTimeMillis();
                    logDirect("role deposit: waiting for chest lease " + awaitChest);
                } else {
                    deposit.start(new BlockPos(o.chest[0], o.chest[1], o.chest[2]), o);
                }
            }
            case WAIT -> stopWork();
            default -> {
            }
        }
    }

    private long workRequest = -1;
    private int schedTick;
    private final ChestScheduler chests = new ChestScheduler();

    /**
     * Ostinato: on the active lease coordinator only, once a second: read the same-PC feeds, and lease each waited-for
     * chest to one waiting bot, bound to {@code role deposit}. The coordinator refuses a chest that is still leased.
     */
    private void scheduleChests() {
        LeaseCoordinator c;
        try {
            c = baritone.getSwarmBehavior().leaseCoordinatorOrNull();
        } catch (RuntimeException e) {
            return;
        }
        if (c == null || c.mode() != LeaseCoordinator.Mode.ACTIVE) {
            return;
        }
        java.nio.file.Path feeds = BlueprintBehavior.dir().getParent();
        java.util.List<ChestScheduler.Want> wants = new java.util.ArrayList<>();
        try {
            SwarmView v =
                    new FeedReader(feeds, System::currentTimeMillis).snapshot();
            for (SwarmView.BotState b : v.bots()) {
                String chest = ChestScheduler.waitingFor(b.feed().roleState());
                if (chest != null && b.freshness() == SwarmView.Freshness.FRESH) {
                    wants.add(new ChestScheduler.Want(b.name(), chest));
                }
            }
        } catch (RuntimeException e) {
            return;
        }
        if (wants.isEmpty()) {
            return;
        }
        for (ChestScheduler.Grant g : chests.next(wants, k -> c.busyReason(k) != null,
                System.currentTimeMillis())) {
            String r = c.lease(g.bot(), g.chestKey(), "role deposit");
            logDirect("role scheduler: chest " + g.chestKey() + " -> " + g.bot() + ": " + r);
        }
    }

    private IBaritoneProcess workProcess(Role role) {
        return switch (role) {
            case FARMER -> baritone.getFarmProcess();
            case MINER -> baritone.getMineProcess();
            default -> null;
        };
    }

    private void startWork(RoleOrder o) {
        switch (o.role) {
            case FARMER -> {
                BlockPos at = o.at == null ? null : new BlockPos(o.at[0], o.at[1], o.at[2]);
                int radius = o.radius;
                if (o.region != null) { // Ostinato: a region farmer works its box, centred on it
                    int[] r = o.region;
                    at = new BlockPos((r[0] + r[3]) / 2, (r[1] + r[4]) / 2, (r[2] + r[5]) / 2);
                    radius = Math.max(r[3] - r[0], Math.max(r[4] - r[1], r[5] - r[2])) + 1;
                }
                baritone.getFarmProcess().farm(radius, at);
                if (o.region != null) {
                    baritone.getFarmProcess().farmBox(o.region);
                }
                workRequest = baritone.getFarmProcess().outcome().request();
            }
            case MINER -> {
                // Ostinato: mine until a batch is in the inventory; the loop deposits and starts the next batch.
                baritone.getMineProcess().mine(o.batch, new BlockOptionalMetaLookup(o.ores.toArray(new String[0])));
                workRequest = baritone.getMineProcess().outcome().request();
            }
            default -> logDirect("role " + o.role.id + ": no work loop on this build yet");
        }
    }

    private void stopWork() {
        RoleLoop l = loop;
        if (l == null) {
            return;
        }
        IBaritoneProcess work = workProcess(l.order().role);
        if (work != null && work.isActive()) {
            work.onLostControl();
        }
        workRequest = -1;
    }

    /**
     * The stacks a deposit moves, whole stacks only (a quick-move takes the stack): output items, leaving at least
     * the role's keep count of each id behind. The same rule drives the loop's output count and the clicks.
     */
    static java.util.List<ItemStack> movable(java.util.List<ItemStack> stacks, RoleOrder o) {
        Map<String, Integer> left = new HashMap<>();
        for (ItemStack st : stacks) {
            left.merge(id(st), st.getCount(), Integer::sum);
        }
        java.util.List<ItemStack> out = new java.util.ArrayList<>();
        for (ItemStack st : stacks) {
            String item = id(st);
            if (!RoleItems.isOutput(o.role, item)) {
                continue;
            }
            int remaining = left.get(item);
            if (remaining - st.getCount() < RoleItems.keep(o.role, item, o)) {
                continue;
            }
            left.put(item, remaining - st.getCount());
            out.add(st);
        }
        return out;
    }

    static String id(ItemStack st) {
        return BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
    }

    /** Ostinato: the menu slot a storage visit quick-moves next, or -1 when it is done. */
    /** Ostinato: a click script on an open screen: {slot, button, 0 pickup | 1 quick-move}, {-1} to wait, null done. */
    interface Script {
        int[] next(LocalPlayer p, AbstractContainerMenu menu);

        String failure();
    }

    interface Picker {
        int next(LocalPlayer p, ChestMenu menu);
    }

    // Ostinato: storage organizer state. A survey opens every chest once; then each pass takes the stacks that are
    // not in their category's chest (homes frozen for the pass) and carries them home, one chest visit at a time.
    private StoragePlan storagePlan;
    private Map<StoragePlan.Category, Integer> storageHomes;
    private final java.util.Set<String> carried = new java.util.HashSet<>();
    private int storageChest; // chest being worked this pass
    private boolean storageTaking; // the visit in flight takes (true) or puts (false)
    private int storagePutTo = -1;
    private int storageMovedThisPass;
    private long storageIdleUntil;
    private int storageFails;
    private String storageNote = "";

    private void storageReset() {
        storagePlan = null;
        storageHomes = null;
        carried.clear();
        storageChest = 0;
        storagePutTo = -1;
        storageMovedThisPass = 0;
        storageIdleUntil = 0;
        storageFails = 0;
        storageNote = "";
    }

    private BlockPos storagePos(RoleOrder o, int i) {
        int[] c = o.chests.get(i);
        return new BlockPos(c[0], c[1], c[2]);
    }

    private void storageTick(RoleOrder o) {
        boolean done = deposit.takeDone();
        String fail = deposit.takeFailure();
        if (deposit.isActive()) {
            return;
        }
        if (fail != null) {
            storageFails++;
            storageNote = "visit failed: " + fail;
            logDirect("role storage: " + storageNote);
            storageIdleUntil = System.currentTimeMillis() + Math.min(30_000, 3_000L * storageFails);
            storagePutTo = -1;
        } else if (done) {
            storageFails = 0;
            storageMovedThisPass += deposit.moved;
            if (storagePutTo >= 0) {
                storagePutTo = -1; // that home got its stacks; carry the rest next
            } else if (storageTaking) {
                storageChest++; // a take visit ends this chest's turn; its stacks are carried home next
            }
        }
        if (System.currentTimeMillis() < storageIdleUntil) {
            return;
        }
        int n = o.chests.size();
        if (storagePlan == null) {
            storagePlan = new StoragePlan(n);
            storageChest = 0;
        }
        LocalPlayer p = ctx.player();
        // 1. survey: open each chest once so the homes come from what is really stored
        if (!storagePlan.surveyed()) {
            if (storageChest >= n) {
                storageChest = 0; // a chest that failed its survey is opened again
            }
            final int idx = storageChest;
            storageTaking = true;
            storageNote = "survey " + (idx + 1) + "/" + n;
            deposit.visit(storagePos(o, idx), o, (pl, menu) -> -1, menu -> storagePlan.saw(idx, chestContents(pl(), menu)));
            return;
        }
        if (storageHomes == null) {
            storageHomes = storagePlan.homes();
            storageChest = 0;
            storageMovedThisPass = 0;
            logDirect("role storage: homes " + homesText(o));
        }
        // 2. carry: anything taken goes to its home chest before the next take
        for (int h = 0; h < n; h++) {
            if (carryingFor(p, h)) {
                final int home = h;
                storagePutTo = h;
                storageTaking = false;
                storageNote = "carry to chest " + (h + 1);
                deposit.visit(storagePos(o, h), o, (pl, menu) -> putSlot(pl, menu, home),
                        menu -> storagePlan.saw(home, chestContents(pl(), menu)));
                return;
            }
        }
        carried.clear();
        // 3. take: the next chest's misplaced stacks
        if (storageChest < n) {
            final int from = storageChest;
            storageTaking = true;
            storageNote = "take from chest " + (from + 1);
            deposit.visit(storagePos(o, from), o, (pl, menu) -> takeSlot(pl, menu, from),
                    menu -> storagePlan.saw(from, chestContents(pl(), menu)));
            return;
        }
        // 4. pass over: sorted when nothing moved, else another pass with fresh homes
        logDirect("role storage: pass moved " + storageMovedThisPass + " stacks");
        if (storageMovedThisPass == 0) {
            storageNote = "sorted";
            storageIdleUntil = System.currentTimeMillis() + 20_000;
        }
        storageHomes = null;
        storageChest = 0;
    }

    // ---- Ostinato: RTS armor maker (role armorer set=copper at=table chests=supply;.. chest=deliver) ----
    private String armorNote = "";
    private int armorDelivered;
    private int armorSupplyTried; // supply chests visited since the ingots last ran short
    private long armorIdleUntil;
    private int armorFails;
    private ArmorPlan.Kind armorDoing;
    private int armorEquipTicks;

    private void armorReset() {
        armorNote = "";
        armorDelivered = 0;
        armorSupplyTried = 0;
        armorIdleUntil = 0;
        armorFails = 0;
        armorDoing = null;
        armorEquipTicks = 0;
    }

    private void armorTick(RoleOrder o) {
        boolean done = deposit.takeDone();
        String fail = deposit.takeFailure();
        if (deposit.isActive()) {
            return;
        }
        if (fail != null) {
            armorFails++;
            armorNote = (armorDoing == null ? "" : armorDoing.name().toLowerCase() + " ") + "failed: " + fail;
            logDirect("role armorer: " + armorNote);
            armorIdleUntil = System.currentTimeMillis() + Math.min(30_000, 3_000L * armorFails);
        } else if (done) {
            armorFails = 0;
            if (armorDoing == ArmorPlan.Kind.DELIVER && deposit.moved > 0) {
                armorDelivered += deposit.moved;
            }
            if (armorDoing == ArmorPlan.Kind.GATHER) {
                armorSupplyTried++;
            }
        }
        armorDoing = null;
        long now = System.currentTimeMillis();
        if (now < armorIdleUntil) {
            return;
        }
        LocalPlayer p = ctx.player();
        String set = o.set;
        String ingot = ArmorPlan.ingot(set);
        java.util.Set<String> worn = new java.util.HashSet<>();
        for (EquipmentSlot es : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack st = p.getItemBySlot(es);
            if (!st.isEmpty()) {
                worn.add(id(st));
            }
        }
        java.util.List<String> carriedArmor = new java.util.ArrayList<>();
        int ingots = 0;
        for (ItemStack st : p.getInventory().getNonEquipmentItems()) {
            if (st.isEmpty()) {
                continue;
            }
            if (RoleItems.isArmor(id(st))) {
                carriedArmor.add(id(st));
            } else if (id(st).equals(ingot)) {
                ingots += st.getCount();
            }
        }
        if (ingots > 0 && armorSupplyTried > 0) {
            armorSupplyTried = 0; // the supply had some: start over the next time ingots run short
        }
        boolean supplyLeft = armorSupplyTried < o.chests.size();
        ArmorPlan.Step step = ArmorPlan.next(set, worn, carriedArmor, ingots, o.chest != null, armorDelivered, supplyLeft);
        if (!step.note().equals(armorNote)) {
            armorNote = step.note();
            logDirect("role armorer: " + armorNote);
        }
        switch (step.kind()) {
            case EQUIP -> {
                // Ostinato: shift-click the piece in the inventory screen (ControlInput opens it); vanilla equips it
                if (++armorEquipTicks % 10 != 1) {
                    return; // one click, then let the equipment update arrive
                }
                String want = step.piece().id(set);
                for (int i = 0; i < p.inventoryMenu.slots.size(); i++) {
                    Slot sl = p.inventoryMenu.slots.get(i);
                    if (sl.container == p.getInventory() && i >= 9 && !sl.getItem().isEmpty() && id(sl.getItem()).equals(want)) {
                        ctx.playerController().windowClick(p.inventoryMenu.containerId, i, 0, ContainerInput.QUICK_MOVE, p);
                        return;
                    }
                }
            }
            case DELIVER -> {
                armorDoing = ArmorPlan.Kind.DELIVER;
                String want = step.piece().id(set);
                deposit.visit(new BlockPos(o.chest[0], o.chest[1], o.chest[2]), o,
                        (pl, menu) -> playerSlotWith(pl, menu, want), null);
            }
            case CRAFT -> {
                if (o.at == null) {
                    armorNote = "needs at=x,y,z (a crafting table)";
                    armorIdleUntil = now + 20_000;
                    return;
                }
                armorDoing = ArmorPlan.Kind.CRAFT;
                deposit.craft(new BlockPos(o.at[0], o.at[1], o.at[2]), o, new CraftScript(step.piece(), set));
            }
            case GATHER -> {
                armorDoing = ArmorPlan.Kind.GATHER;
                int[] c = o.chests.get(armorSupplyTried);
                deposit.visit(new BlockPos(c[0], c[1], c[2]), o, (pl, menu) -> chestSlotWith(pl, menu, ingot), null);
            }
            case WAIT -> armorIdleUntil = now + 20_000;
            case DONE -> armorIdleUntil = now + 20_000;
        }
    }

    // ---- Ostinato: RTS rancher scheduler (role rancher [interval=60] [chest=x,y,z]) ----
    private long ranchNextVisitMs;
    private boolean ranchWasActive;
    private int ranchVisits;
    private String ranchNote = "";

    private void ranchReset() {
        ranchNextVisitMs = 0L;
        ranchWasActive = false;
        ranchVisits = 0;
        ranchNote = "";
    }

    private void ranchStop() {
        IRanchRoleRunner r = RanchRoleRunners.get();
        if (r != null) {
            try {
                r.onStopped();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void ranchTick(RoleOrder o) {
        boolean depDone = deposit.takeDone();
        String depFail = deposit.takeFailure();
        if (depDone || depFail != null) {
            lastDepositOk = depDone && depFail == null;
            depositSerial++;
        }
        if (depositPending()) {
            return;
        }
        long now = System.currentTimeMillis();
        long intervalMs = Math.max(RoleOrder.MIN_RANCH_INTERVAL_SEC * 1000L, o.intervalSec * 1000L);
        IRanchRoleRunner runner = RanchRoleRunners.get();
        if (runner == null) {
            if (now >= ranchNextVisitMs) {
                ranchNote = "no ranch runner registered";
                ranchNextVisitMs = now + intervalMs;
            }
            return;
        }
        if (runner.isVisitActive()) {
            ranchWasActive = true;
            ranchNote = runner.describe();
            return;
        }
        if (ranchWasActive) {
            ranchWasActive = false;
            ranchVisits++;
            ranchNote = runner.describe();
            ranchNextVisitMs = now + intervalMs;
            if (o.chest != null) {
                LocalPlayer p = ctx.player();
                if (p != null) {
                    java.util.List<ItemStack> stacks = new java.util.ArrayList<>();
                    for (ItemStack st : p.getInventory().getNonEquipmentItems()) {
                        if (!st.isEmpty()) {
                            stacks.add(st);
                        }
                    }
                    if (!movable(stacks, o).isEmpty()) {
                        if (leased) {
                            awaitChest = o.chestKey(dim());
                            awaitSince = now;
                            logDirect("role rancher: waiting for chest lease " + awaitChest);
                        } else {
                            deposit.start(new BlockPos(o.chest[0], o.chest[1], o.chest[2]), o);
                        }
                    }
                }
            }
            return;
        }
        if (now < ranchNextVisitMs) {
            return;
        }
        if (runner.activePenCount() <= 0) {
            ranchNote = "no active pens";
            ranchNextVisitMs = now + intervalMs;
            return;
        }
        boolean started = runner.startScheduledVisit();
        if (started) {
            ranchWasActive = true;
            ranchNote = runner.describe();
            logDirect("role rancher: starting scheduled visit (" + ranchNote + ")");
        } else {
            ranchNote = runner.describe();
            ranchNextVisitMs = now + intervalMs;
        }
    }

    /** A player slot in the open chest holding {@code item}, or -1. */
    private static int playerSlotWith(LocalPlayer p, ChestMenu menu, String item) {
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container == p.getInventory() && !s.getItem().isEmpty() && id(s.getItem()).equals(item)) {
                return i;
            }
        }
        return -1;
    }

    /** A chest slot holding {@code item}, while the inventory has room, or -1. */
    private static int chestSlotWith(LocalPlayer p, ChestMenu menu, String item) {
        boolean room = false;
        for (ItemStack st : p.getInventory().getNonEquipmentItems()) {
            if (st.isEmpty() || (id(st).equals(item) && st.getCount() < st.getMaxStackSize())) {
                room = true;
                break;
            }
        }
        if (!room) {
            return -1;
        }
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container != p.getInventory() && !s.getItem().isEmpty() && id(s.getItem()).equals(item)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Ostinato: the clicks a player makes on an open crafting table to craft one armor piece: pick up an ingot stack,
     * right-click one into each recipe cell, put the rest back, shift-click the result. One click per call.
     */
    static final class CraftScript implements Script {
        private final ArmorPlan.Piece piece;
        private final String ingot;
        private final String result;
        private int cell;
        private int home = -1;
        private int waited;
        private boolean took;
        String failure;

        CraftScript(ArmorPlan.Piece piece, String set) {
            this.piece = piece;
            this.ingot = ArmorPlan.ingot(set);
            this.result = piece.id(set);
        }

        @Override
        public int[] next(LocalPlayer p, AbstractContainerMenu menu) {
            ItemStack carried = menu.getCarried();
            if (cell < piece.grid.length) {
                if (carried.isEmpty()) {
                    for (int i = 10; i < menu.slots.size(); i++) {
                        ItemStack st = menu.slots.get(i).getItem();
                        if (!st.isEmpty() && id(st).equals(ingot)) {
                            home = i;
                            return new int[]{i, 0, 0};
                        }
                    }
                    failure = "ran out of " + ingot;
                    return null;
                }
                return new int[]{ArmorPlan.craftSlot(piece.grid[cell++]), 1, 0};
            }
            if (!carried.isEmpty()) {
                int to = home;
                if (to < 0 || !(menu.slots.get(to).getItem().isEmpty() || id(menu.slots.get(to).getItem()).equals(ingot))) {
                    to = -1;
                    for (int i = 10; i < menu.slots.size(); i++) {
                        if (menu.slots.get(i).getItem().isEmpty()) {
                            to = i;
                            break;
                        }
                    }
                }
                if (to < 0) {
                    failure = "no room to put the ingots back";
                    return null;
                }
                return new int[]{to, 0, 0};
            }
            ItemStack out = menu.slots.get(0).getItem();
            if (!took && !out.isEmpty() && id(out).equals(result)) {
                took = true;
                return new int[]{0, 0, 1};
            }
            if (took) {
                return null;
            }
            if (++waited > 20) {
                failure = "no " + result + " in the result slot";
                return null;
            }
            return new int[]{-1};
        }

        @Override
        public String failure() {
            return failure;
        }
    }

    private LocalPlayer pl() {
        return ctx.player();
    }

    private String homesText(RoleOrder o) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<StoragePlan.Category, Integer> e : storageHomes.entrySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(e.getKey().name().toLowerCase()).append("->").append(RoleOrder.xyz(o.chests.get(e.getValue())));
        }
        return sb.toString();
    }

    private int storageHome(String id) {
        Integer h = storageHomes == null ? null : storageHomes.get(StoragePlan.category(id));
        return h == null ? -1 : h;
    }

    private static Map<String, Integer> chestContents(LocalPlayer p, ChestMenu menu) {
        Map<String, Integer> m = new HashMap<>();
        for (Slot s : menu.slots) {
            if (s.container != p.getInventory() && !s.getItem().isEmpty()) {
                m.merge(id(s.getItem()), s.getItem().getCount(), Integer::sum);
            }
        }
        return m;
    }

    private boolean carryingFor(LocalPlayer p, int home) {
        for (ItemStack st : p.getInventory().getNonEquipmentItems()) {
            if (!st.isEmpty() && carried.contains(id(st)) && storageHome(id(st)) == home) {
                return true;
            }
        }
        return false;
    }

    /** A chest slot whose stack belongs in another chest, while the inventory has a free slot. */
    private int takeSlot(LocalPlayer p, ChestMenu menu, int chest) {
        boolean room = false;
        for (ItemStack st : p.getInventory().getNonEquipmentItems()) {
            if (st.isEmpty()) {
                room = true;
                break;
            }
        }
        if (!room) {
            return -1;
        }
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container == p.getInventory() || s.getItem().isEmpty()) {
                continue;
            }
            String item = id(s.getItem());
            int h = storageHome(item);
            if (h >= 0 && h != chest) {
                carried.add(item);
                return i;
            }
        }
        return -1;
    }

    /** A player slot holding a carried stack whose home is this chest. */
    private int putSlot(LocalPlayer p, ChestMenu menu, int chest) {
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot s = menu.slots.get(i);
            if (s.container != p.getInventory() || s.getItem().isEmpty()) {
                continue;
            }
            String item = id(s.getItem());
            if (carried.contains(item) && storageHome(item) == chest) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Ostinato: walk to one chest, open it with the use key, quick-move the role's output into it, close it. Active
     * only while a deposit is running; above the farm and mine processes so it gets the path.
     */
    final class Deposit extends BaritoneProcessHelper {

        private static final int OPEN_TICKS = 40;
        private static final long WALK_MS = 90_000;

        private enum Stage { WALK, OPEN, MOVE, CLOSE }

        private BlockPos chest;
        private RoleOrder order;
        private Stage stage;
        private long startedMs;
        private int ticks;
        private int calcFails;
        private int lastSlot = -1;
        private int lastCount;
        private volatile boolean done;
        private volatile String failure;
        // Ostinato: storage visits pick their own slots (take from the chest or put into it) and read the chest
        private Picker picker;
        private java.util.function.Consumer<ChestMenu> onOpen;
        private boolean opened;
        private int moved;
        // Ostinato: the armor maker opens a crafting table and runs a click script instead of a chest picker
        private Class<? extends AbstractContainerMenu> menuKind = ChestMenu.class;
        private Script script;

        Deposit(Baritone baritone) {
            super(baritone);
        }

        void start(BlockPos chest, RoleOrder order) {
            visit(chest, order, null, null);
        }

        /** Ostinato: one chest visit; {@code picker} null is a deposit of the role's output. */
        void visit(BlockPos chest, RoleOrder order, Picker picker, java.util.function.Consumer<ChestMenu> onOpen) {
            this.picker = picker;
            this.onOpen = onOpen;
            this.menuKind = ChestMenu.class;
            this.script = null;
            opened = false;
            moved = 0;
            this.chest = chest;
            this.order = order;
            stage = Stage.WALK;
            startedMs = System.currentTimeMillis();
            ticks = 0;
            calcFails = 0;
            lastSlot = -1;
            done = false;
            failure = null;
        }

        /** Ostinato: open the crafting table at {@code table} and run {@code script}'s clicks on it. */
        void craft(BlockPos table, RoleOrder order, Script script) {
            visit(table, order, null, null);
            this.menuKind = CraftingMenu.class;
            this.script = script;
        }

        void cancel() {
            if (stage != null && ctx.player() != null && ctx.player().containerMenu != ctx.player().inventoryMenu) {
                ctx.player().closeContainer();
            }
            stage = null;
            baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        }

        boolean takeDone() {
            boolean d = done;
            done = false;
            return d;
        }

        /** Ostinato: report a failure without having started (no chest lease). */
        void failLater(String why) {
            failure = why;
        }

        String takeFailure() {
            String f = failure;
            failure = null;
            return f;
        }

        private PathingCommand fail(String why) {
            cancel();
            failure = why;
            logDirect("role deposit: " + why);
            return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
        }

        @Override
        public boolean isActive() {
            return stage != null;
        }

        @Override
        public double priority() {
            return 2;
        }

        @Override
        public PathingCommand onTick(boolean calcFailed, boolean isSafeToCancel) {
            LocalPlayer p = ctx.player();
            if (p == null) {
                return fail("no player");
            }
            PathingCommand pause = new PathingCommand(null, PathingCommandType.REQUEST_PAUSE);
            switch (stage) {
                case WALK -> {
                    Optional<Rotation> rot = RotationUtils.reachable(ctx, chest, ctx.playerController().getBlockReachDistance());
                    if (rot.isPresent() && ctx.player().onGround()) {
                        stage = Stage.OPEN;
                        ticks = 0;
                        return pause;
                    }
                    if (calcFailed && ++calcFails > 5) {
                        return fail("chest " + chest.toShortString() + " unreachable");
                    }
                    if (System.currentTimeMillis() - startedMs > WALK_MS) {
                        return fail("walk to chest timed out");
                    }
                    return new PathingCommand(new GoalGetToBlock(chest), PathingCommandType.SET_GOAL_AND_PATH);
                }
                case OPEN -> {
                    if (menuKind.isInstance(p.containerMenu)) {
                        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                        stage = Stage.MOVE;
                        ticks = 0;
                        return pause;
                    }
                    if (++ticks > OPEN_TICKS) {
                        // Ostinato: say what the crosshair saw, so a miss can be told from a fenced use
                        return fail("chest did not open (crosshair " + ctx.getSelectedBlock().map(BlockPos::toShortString).orElse("none")
                                + ", menu " + p.containerMenu.getClass().getSimpleName() + ", dist "
                                + String.format(java.util.Locale.ROOT, "%.1f", Math.sqrt(p.distanceToSqr(chest.getX() + 0.5, chest.getY() + 0.5, chest.getZ() + 0.5)))
                                + ", fence denials " + LeaseFence.denials() + ")");
                    }
                    Optional<Rotation> rot = RotationUtils.reachable(ctx, chest, ctx.playerController().getBlockReachDistance());
                    if (rot.isEmpty()) {
                        stage = Stage.WALK;
                        return pause;
                    }
                    baritone.getLookBehavior().updateTarget(rot.get(), true);
                    // Ostinato: press use only once the crosshair is on the chest; vanilla sends the use packet.
                    boolean onChest = chest.equals(ctx.getSelectedBlock().orElse(null));
                    baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, onChest);
                    return pause;
                }
                case MOVE -> {
                    baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
                    if (!menuKind.isInstance(p.containerMenu)) {
                        return fail("chest closed early");
                    }
                    if (++ticks < 3) {
                        return pause; // the screen and the slot contents arrive a tick after the menu
                    }
                    if (script != null) {
                        if (ticks % 2 == 1) {
                            return pause; // one click every other tick, as a player clicks
                        }
                        int[] c = script.next(p, p.containerMenu);
                        if (c == null) {
                            String why = script.failure();
                            if (why != null) {
                                return fail(why);
                            }
                            stage = Stage.CLOSE;
                            return pause;
                        }
                        if (c[0] >= 0) {
                            moved++;
                            ctx.playerController().windowClick(p.containerMenu.containerId, c[0], c[1],
                                    c[2] == 1 ? ContainerInput.QUICK_MOVE : ContainerInput.PICKUP, p);
                        }
                        return pause;
                    }
                    ChestMenu menu = (ChestMenu) p.containerMenu;
                    if (!opened) {
                        opened = true;
                        if (onOpen != null) {
                            onOpen.accept(menu);
                        }
                    }
                    if (ticks % 2 == 1) {
                        return pause; // one click every other tick, like a player shift-clicking
                    }
                    int slot = picker == null ? nextSlot(p, menu) : picker.next(p, menu);
                    if (slot < 0) {
                        stage = Stage.CLOSE;
                        return pause;
                    }
                    ItemStack st = menu.slots.get(slot).getItem();
                    if (slot == lastSlot && st.getCount() == lastCount) {
                        // the last click moved nothing: the chest (or, taking, the inventory) is full
                        logDirect("role deposit: " + (picker == null ? "chest" : "no room") + " full");
                        if (picker == null) {
                            deposited -= lastCount;
                        } else {
                            moved--;
                        }
                        stage = Stage.CLOSE;
                        return pause;
                    }
                    lastSlot = slot;
                    lastCount = st.getCount();
                    if (picker == null) {
                        deposited += st.getCount();
                    } else {
                        moved++;
                    }
                    ctx.playerController().windowClick(menu.containerId, slot, 0, ContainerInput.QUICK_MOVE, p);
                    return pause;
                }
                case CLOSE -> {
                    p.closeContainer();
                    stage = null;
                    done = true;
                    if (picker == null) {
                        logDirect("role deposit: done at " + chest.toShortString() + ", " + deposited + " stored so far");
                    }
                    return new PathingCommand(null, PathingCommandType.CANCEL_AND_SET_GOAL);
                }
                default -> {
                    return pause;
                }
            }
        }

        /** The player slot in the chest menu to quick-move next, or -1. Keeps seeds and building blocks back. */
        private int nextSlot(LocalPlayer p, ChestMenu menu) {
            java.util.List<ItemStack> mine = new java.util.ArrayList<>();
            for (Slot s : menu.slots) {
                if (s.container == p.getInventory() && !s.getItem().isEmpty()) {
                    mine.add(s.getItem());
                }
            }
            java.util.List<ItemStack> move = movable(mine, order);
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot s = menu.slots.get(i);
                if (s.container != p.getInventory() || s.getItem().isEmpty()) {
                    continue;
                }
                boolean wanted = false;
                for (ItemStack m : move) {
                    if (m == s.getItem()) {
                        wanted = true;
                        break;
                    }
                }
                if (!wanted) {
                    continue;
                }
                if (i == lastSlot && s.getItem().getCount() != lastCount) {
                    lastSlot = -1; // that click worked; a new stack moved into this slot
                }
                return i;
            }
            return -1;
        }

        @Override
        public void onLostControl() {
            // Ostinato: a higher process (combat, a player command) took over; the loop retries after its backoff.
            if (stage != null) {
                cancel();
                failure = "interrupted";
            }
        }

        @Override
        public String displayName0() {
            return "Role deposit " + (stage == null ? "" : stage.name().toLowerCase()) + " " + (chest == null ? "" : chest.toShortString());
        }
    }
}

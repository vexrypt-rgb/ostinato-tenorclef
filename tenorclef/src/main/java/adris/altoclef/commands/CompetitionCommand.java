package adris.altoclef.commands;

import adris.altoclef.AltoClef;
import adris.altoclef.Debug;
import adris.altoclef.TaskCatalogue;
import adris.altoclef.commandsystem.ArgParser;
import adris.altoclef.commandsystem.Command;
import adris.altoclef.commandsystem.args.StringArg;
import adris.altoclef.commandsystem.exception.CommandException;
import adris.altoclef.competition.AdvancementLockoutBoard;
import adris.altoclef.competition.ArchitectsGuildPlanner;
import adris.altoclef.competition.DiplomacyAndTradeEngine;
import adris.altoclef.competition.FactionBasePlanner;
import adris.altoclef.competition.FactionCompetitionCoordinator;
import adris.altoclef.competition.TeamChecklistBoard;
import adris.altoclef.competition.TeamStrategist;
import adris.altoclef.headless.BotClientBridge;
import adris.altoclef.tasks.end.CollectDragonEggTask;
import adris.altoclef.tasks.end.EndExpeditionTask;
import adris.altoclef.tasks.end.EnterEndGatewayTask;
import adris.altoclef.tasks.end.LootEndCityTask;
import adris.altoclef.tasks.movement.GetOutOfWaterTask;
import adris.altoclef.tasks.movement.GetToBlockTask;
import adris.altoclef.tasks.movement.GetToXZTask;
import adris.altoclef.tasks.movement.SafeRandomShimmyTask;
import adris.altoclef.tasks.resources.CollectFoodTask;
import adris.altoclef.tasksystem.Task;
import adris.altoclef.util.Dimension;
import adris.altoclef.util.helpers.WorldHelper;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.CreeperEntity;
import net.minecraft.entity.mob.EndermanEntity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.mob.PiglinEntity;
import net.minecraft.entity.mob.ZombifiedPiglinEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Command entrypoint for BOTH:
 * <ul>
 *   <li><b>3-Faction All-Obtainables Competition + Ender Dragon Manhunt:</b>
 *       {@code @compete start | status | pivot <crimson|cobalt> | stop}</li>
 *   <li><b>Phase 1 End-to-End Capability Verification:</b>
 *       {@code @compete endtest | egg | gateway | endcity}</li>
 * </ul>
 */
public class CompetitionCommand extends Command {

    private static volatile FactionCompetitionCoordinator activeCoordinator;
    private static volatile String leaderBotId = "";
    private static volatile long lastTelemetryMs;
    private static volatile long lastStrategyTickMs;
    private static final Map<String, Long> lastBotDispatchMs = new ConcurrentHashMap<>();
    private static final Map<String, Long> lastBotTaskAssignedMs = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> teamRulesConfigured = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> mobPvpEngaged = new ConcurrentHashMap<>();
    private static final Map<String, Long> foodRescueCooldownMs = new ConcurrentHashMap<>();
    private static final Map<String, double[]> lastMovedPos = new ConcurrentHashMap<>();
    private static final Map<String, Long> lastMovedAtMs = new ConcurrentHashMap<>();

    public CompetitionCommand() {
        super("compete",
                "Run the 3-Faction All-Obtainables Competition + Ender Dragon Manhunt or Phase 1 End tests",
                new StringArg("action", "status"),
                new StringArg("arg1", ""),
                new StringArg("arg2", ""));
    }

    public static FactionCompetitionCoordinator active() {
        return activeCoordinator;
    }

    /** Returns the current bot's team-shared Overworld Nether Portal [x, y, z] if a teammate opened one. */
    public static int[] teamNetherPortalForCurrentBot() {
        FactionCompetitionCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) return null;
        String faction = BotClientBridge.teamName();
        return faction == null ? null : coord.teamOverworldPortal(faction);
    }

    public static void clearTeamNetherPortalForCurrentBot() {
        FactionCompetitionCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) return;
        String faction = BotClientBridge.teamName();
        if (faction != null) coord.clearTeamOverworldPortal(faction);
    }

    @Override
    protected void call(AltoClef mod, ArgParser parser) throws CommandException {
        String action = parser.get(String.class);
        String arg1 = parser.get(String.class);
        String arg2 = parser.get(String.class);
        String sub = action == null ? "status" : action.trim().toLowerCase(Locale.ROOT);
        switch (sub) {
            case "start" -> handleStart(mod, arg1);
            case "stop" -> handleStop(mod);
            case "status" -> handleStatus();
            case "pivot" -> handleManualPivot(arg1);
            case "endtest" -> {
                Debug.logMessage("[Compete] Starting Phase 1 End-to-End Speedrun + Dragon Egg + End Gateway + Elytra Expedition!");
                mod.runUserTask(new EndExpeditionTask(true, true, false));
            }
            case "egg" -> mod.runUserTask(new CollectDragonEggTask());
            case "gateway" -> mod.runUserTask(new EnterEndGatewayTask());
            case "endcity" -> mod.runUserTask(new LootEndCityTask(true));
            default -> Debug.logWarning("Usage: @compete start [seed] | status | pivot <crimson|cobalt> | stop | endtest | egg | gateway | endcity");
        }
        finish();
    }

    private void handleStart(AltoClef mod, String seedArg) {
        String selfId = BotClientBridge.botIdOrNull();
        if (selfId == null || selfId.isBlank()) {
            selfId = mod.getPlayer() != null ? mod.getPlayer().getName().getString() : "bot";
        }
        FactionCompetitionCoordinator existing = activeCoordinator;
        if (existing != null && existing.isRunning() && !leaderBotId.isEmpty() && !leaderBotId.equals(selfId)) {
            configureTeamProtections();
            Debug.logMessage("[Compete] Joined active competition coordinated by " + leaderBotId);
            return;
        }

        long seed = System.nanoTime();
        if (seedArg != null && !seedArg.isBlank()) {
            try {
                seed = Long.parseLong(seedArg.trim());
            } catch (NumberFormatException ignored) {
                seed = seedArg.hashCode();
            }
        }

        List<String> manifestIds = buildSurvivalManifestOrdered();
        int eggWeight = Math.max(1, (int) Math.round(manifestIds.size() * 0.10));
        int baseY = mod.getPlayer() != null ? Math.max(60, mod.getPlayer().getBlockY()) : 64;

        FactionCompetitionCoordinator coord = new FactionCompetitionCoordinator(
                manifestIds, eggWeight, baseY, seed,
                (x, z, fallbackY) -> probeSurfaceY(mod, x, z, fallbackY));

        // Pre-register every fleet member so both Strategists & Guild allocate full 8/8/6 rosters immediately!
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost host = BotClientBridge.hostOrNull();
        //$$ if (host != null) {
        //$$     for (String fid : host.fleetBotIds()) {
        //$$         coord.registerOrGetBot(fid, host.teamOf(fid));
        //$$     }
        //$$ }
        //#endif
        long now = System.currentTimeMillis();
        coord.triggerStrategicEvent("crimson", TeamStrategist.StrategicEvent.MATCH_START, now);
        coord.triggerStrategicEvent("cobalt", TeamStrategist.StrategicEvent.MATCH_START, now);

        activeCoordinator = coord;
        leaderBotId = selfId;
        lastBotDispatchMs.clear();
        lastBotTaskAssignedMs.clear();
        teamRulesConfigured.clear();
        mobPvpEngaged.clear();
        configureTeamProtections();

        Debug.logMessage("[Compete] Started 3-Faction All-Obtainables + Dragon Egg Manhunt! manifest="
                + manifestIds.size() + " items, Dragon Egg weight=" + eggWeight
                + " pts (10%), Crimson=" + coord.strategistFor("crimson").currentPosture().label()
                + ", Cobalt=" + coord.strategistFor("cobalt").currentPosture().label());
    }

    private void handleStop(AltoClef mod) {
        FactionCompetitionCoordinator coord = activeCoordinator;
        if (coord != null) {
            coord.stop();
        }
        BotClientBridge.stopPvp();
        mod.cancelUserTask();
        Debug.logMessage("[Compete] Competition stopped.");
    }

    private void handleStatus() {
        FactionCompetitionCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) {
            Debug.logMessage("[Compete] No active competition.");
            return;
        }
        Debug.logMessage("[Compete] Crimson=" + coord.weightedScore("crimson")
                + " (" + coord.strategistFor("crimson").currentPosture().label() + " " + coord.strategistFor("crimson").roleSplitSummary() + ")"
                + " | Cobalt=" + coord.weightedScore("cobalt")
                + " (" + coord.strategistFor("cobalt").currentPosture().label() + " " + coord.strategistFor("cobalt").roleSplitSummary() + ")"
                + " | Egg=" + coord.eggStatus() + " " + coord.eggHolderBot()
                + " | Guild=" + coord.guildPlanner().completedCount() + "/" + coord.guildPlanner().structures().size());
    }

    private void handleManualPivot(String factionArg) {
        FactionCompetitionCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning()) return;
        String faction = (factionArg != null && factionArg.equalsIgnoreCase("cobalt")) ? "cobalt" : "crimson";
        coord.triggerStrategicEvent(faction, TeamStrategist.StrategicEvent.PERIODIC_REEVAL, System.currentTimeMillis());
    }

    /** Called every headless tick from {@link AltoClef#onHeadlessTick()} on every participating bot. */
    public static void tickCoordinator(AltoClef mod) {
        FactionCompetitionCoordinator coord = activeCoordinator;
        if (coord == null || !coord.isRunning() || mod == null || mod.getPlayer() == null || mod.getWorld() == null) {
            return;
        }
        String botId = BotClientBridge.botIdOrNull();
        if (botId == null || botId.isBlank()) {
            return;
        }
        long nowMs = System.currentTimeMillis();

        // Ensure neutral team & Overworld sanctuary bounds are enforced on EVERY bot
        if (teamRulesConfigured.putIfAbsent(botId, Boolean.TRUE) == null) {
            configureTeamProtections();
        }

        // Throttle per-bot coordinator updates to 2 Hz (every 500ms) for 20 TPS fleet efficiency
        Long prevTick = lastBotDispatchMs.get(botId);
        if (prevTick != null && (nowMs - prevTick) < 500L) {
            return;
        }
        lastBotDispatchMs.put(botId, nowMs);

        // 1. Gather live bot observation (100% client-visible state!)
        char dim = BotClientBridge.dimensionChar();
        double px = mod.getPlayer().getX();
        double py = mod.getPlayer().getY();
        double pz = mod.getPlayer().getZ();
        int hp = (int) Math.ceil(mod.getPlayer().getHealth());
        int deaths = BotClientBridge.deathCount();
        Map<String, Integer> invCounts = snapshotInventoryCounts(mod);
        Set<String> invItems = invCounts.keySet();
        int gearTier = computeGearTier(invItems);
        boolean strongholdSeen = mod.getBlockScanner().anyFound(Blocks.END_PORTAL_FRAME);
        boolean dragonDeadInEnd = dim == 'e' && mod.getBlockScanner().anyFound(Blocks.END_PORTAL);
        boolean pvpActive = BotClientBridge.isPvpActive();
        String taskSummary = mod.getUserTaskChain() != null && mod.getUserTaskChain().getCurrentTask() != null
                ? mod.getUserTaskChain().getCurrentTask().toString()
                : (pvpActive ? "PvP Engage" : "ready");

        coord.updateBotState(botId, BotClientBridge.teamName(), dim, px, py, pz, hp, deaths,
                gearTier, invCounts, BotClientBridge.completedAdvancements(),
                strongholdSeen, dragonDeadInEnd, pvpActive, taskSummary, nowMs);

        // 2. Leader evaluates all 3 Team Strategists, Diplomacy/Trades/Mediation & publishes live telemetry
        if (botId.equals(leaderBotId)) {
            if (nowMs - lastStrategyTickMs >= 2_000L) {
                lastStrategyTickMs = nowMs;
                coord.tickStrategists(nowMs);
            }
            if (nowMs - lastTelemetryMs >= 1_000L) {
                lastTelemetryMs = nowMs;
                BotClientBridge.publishCompetitionTelemetry(coord.toCompetitionTelemetryJson());
                BotClientBridge.publishCityTelemetry(coord.toCityOverlayTelemetryJson());
            }
        }

        // 3. Sync live diplomacy-driven PvP neutrality (all 3 factions start friendly; PvP only unlocks in War!)
        FactionCompetitionCoordinator.BotRuntimeState st = coord.registerOrGetBot(botId, BotClientBridge.teamName());
        BotClientBridge.setNeutralTeams(coord.diplomacy().nonHostileTeamsFor(st.faction, nowMs));

        // 3b. Stuck-position watchdog: break out of spin/water-corner deadlocks (e.g. Cobalt_2 bobbing at y=40.2)
        double[] prevP = lastMovedPos.get(botId);
        if (prevP == null || Math.hypot(px - prevP[0], pz - prevP[2]) > 2.5 || Math.abs(py - prevP[1]) > 2.0) {
            lastMovedPos.put(botId, new double[]{px, py, pz});
            lastMovedAtMs.put(botId, nowMs);
        } else {
            long stuckMs = nowMs - lastMovedAtMs.getOrDefault(botId, nowMs);
            Task curT = mod.getUserTaskChain() != null ? mod.getUserTaskChain().getCurrentTask() : null;
            if (stuckMs > 75_000L && (curT instanceof GetToXZTask || curT instanceof GetToBlockTask || curT instanceof CollectFoodTask)) {
                mod.cancelUserTask();
                if (mod.getClientBaritone() != null) {
                    mod.getClientBaritone().getPathingBehavior().forceCancel();
                }
                lastMovedAtMs.put(botId, nowMs);
            } else if (stuckMs > 95_000L && !(curT instanceof GetOutOfWaterTask) && !(curT instanceof SafeRandomShimmyTask)) {
                // Hard unstuck for bots wedged in flowing water / 1-block corners on crafting/expedition tasks
                mod.cancelUserTask();
                if (mod.getClientBaritone() != null) {
                    mod.getClientBaritone().getPathingBehavior().forceCancel();
                }
                if (mod.getPlayer().isTouchingWater()) {
                    mod.runUserTask(new GetOutOfWaterTask());
                } else {
                    mod.runUserTask(new SafeRandomShimmyTask());
                }
                lastMovedAtMs.put(botId, nowMs);
            }
        }

        // 4. Execute active physical vanilla barter trade if matched!
        if (tickActiveTrade(mod, coord, st, nowMs)) {
            return;
        }

        // 5. Execute role-appropriate autonomous survival gameplay for all 3 competing factions
        boolean isGuildArchitect = "guild".equals(st.faction)
                && coord.guildPlanner().completedCount() < coord.guildPlanner().structures().size()
                && (botId.endsWith("_1") || botId.endsWith("_2") || botId.endsWith("_3"));
        if (isGuildArchitect) {
            tickGuildBuilder(mod, coord, st, nowMs);
        } else {
            tickCompetitiveBot(mod, coord, st, nowMs);
        }
    }

    private static void tickCompetitiveBot(AltoClef mod, FactionCompetitionCoordinator coord,
                                           FactionCompetitionCoordinator.BotRuntimeState st, long nowMs) {
        String faction = st.faction;
        TeamStrategist strat = coord.strategistFor(faction);
        TeamChecklistBoard board = coord.boardFor(faction);
        if (strat == null || board == null) return;

        // If match is completed, disengage PvP and let bots celebrate / stand down cleanly
        if (coord.isMatchCompleted()) {
            if (BotClientBridge.isPvpActive()) {
                BotClientBridge.stopPvp();
            }
            if (mod.getUserTaskChain() != null && mod.getUserTaskChain().isActive()) {
                mod.cancelUserTask();
            }
            st.taskSummary = "MATCH COMPLETE (" + coord.winnerFaction().toUpperCase(Locale.ROOT) + " WINS!)";
            return;
        }

        // If carrying the Dragon Egg, sprint straight back to Home Vault Pedestal!
        if (st.hasDragonEgg) {
            FactionBasePlanner.BaseSpec base = coord.baseFor(faction);
            if (st.dimension == 'e') {
                if (!(mod.getUserTaskChain().getCurrentTask() instanceof EndExpeditionTask)) {
                    mod.runUserTask(new EndExpeditionTask(true, false, true));
                }
            } else if (st.dimension == 'o' && base != null) {
                if (!mod.getUserTaskChain().isActive()) {
                    mod.runUserTask(new GetToBlockTask(new BlockPos(base.pedestalX(), base.pedestalY(), base.pedestalZ()), false));
                }
            }
            return;
        }

        TeamStrategist.Role role = strat.assignedRoles().getOrDefault(st.botId, TeamStrategist.Role.COLLECTOR);
        st.roleLabel = role.label();
        st.roleBadge = role.badge();

        // Active #pvp engagement ONLY when diplomacy has escalated to War/Hostile (all factions start friendly!)
        FactionCompetitionCoordinator.BotRuntimeState nearbyRival = coord.nearestHostileTargetFor(st.botId, 24.0, nowMs);
        boolean inSanctuary = st.dimension == 'o' && ArchitectsGuildPlanner.isInsideSanctuary((int) st.x, (int) st.z);
        boolean rivalInSanctuary = nearbyRival != null && nearbyRival.dimension == 'o'
                && ArchitectsGuildPlanner.isInsideSanctuary((int) nearbyRival.x, (int) nearbyRival.z);
        boolean sameElevation = nearbyRival != null && Math.abs(nearbyRival.y - st.y) <= 4.0;
        // Don't spawn-camp freshly respawned unarmed bots leaving world spawn / sanctuary perimeter
        boolean rivalNearSpawn = nearbyRival != null && nearbyRival.dimension == 'o'
                && !nearbyRival.hasDragonEgg && nearbyRival.gearTier == 0
                && Math.hypot(nearbyRival.x, nearbyRival.z) <= 82.0;

        if (nearbyRival != null && sameElevation && !inSanctuary && !rivalInSanctuary
                && !rivalNearSpawn && st.gearTier >= 1 && st.health >= 10) {
            double distXZ = Math.hypot(nearbyRival.x - st.x, nearbyRival.z - st.z);
            boolean shouldFight;
            if (role == TeamStrategist.Role.VANGUARD_SPEEDRUNNER) {
                // Keep Vanguards focused on Nether/Stronghold/Dragon unless rival carries Egg or is directly in melee!
                shouldFight = nearbyRival.hasDragonEgg || (distXZ <= 6.0 && Math.abs(nearbyRival.y - st.y) <= 2.5 && st.gearTier >= 2);
            } else {
                shouldFight = (role == TeamStrategist.Role.HUNTER_INTERCEPTOR
                        || role == TeamStrategist.Role.EGG_ESCORT_DEFENDER
                        || nearbyRival.hasDragonEgg
                        || distXZ <= 10.0);
            }
            if (shouldFight) {
                mobPvpEngaged.remove(st.botId);
                if (!BotClientBridge.isPvpActive()) {
                    mod.cancelUserTask();
                    BotClientBridge.startPvp(nearbyRival.botId);
                }
                return;
            }
        } else if (BotClientBridge.isPvpActive() && !Boolean.TRUE.equals(mobPvpEngaged.get(st.botId))) {
            // Disengage player PvP if rival fled, changed elevation, entered sanctuary, or we are low HP
            if (nearbyRival == null || !sameElevation || inSanctuary || rivalInSanctuary || rivalNearSpawn || st.health <= 6) {
                BotClientBridge.stopPvp();
            } else {
                return;
            }
        }

        // Reuse Ostinato's full #pvp combat engine (shield blocks, sprint-crits, CombatBuckets MLG/douse,
        // safe mid-fight eating) for immediate survival mob threats (Skeletons, Zombies, Spiders, Blazes, Wither Skeletons).
        if (handleSurvivalMobPvp(mod, st)) {
            return;
        }

        // Prevent bots from starving to hp=1 / hunger=0 (also rescue Vanguards if critically starving <= 4 with no food!)
        boolean vanguardStarving = (role == TeamStrategist.Role.VANGUARD_SPEEDRUNNER)
                && mod.getPlayer().getHungerManager().getFoodLevel() <= 4;
        if ((role != TeamStrategist.Role.VANGUARD_SPEEDRUNNER || vanguardStarving) && maybeGatherEmergencyFood(mod, st, nowMs)) {
            return;
        }

        // Keep iron/diamond-geared Vanguards on EndExpeditionTask, and auto-promote any bot already holding a Nether Portal kit!
        boolean hasNetherKit = st.gearTier >= 2
                && (st.inventoryCounts.containsKey("water_bucket")
                    || st.inventoryCounts.containsKey("flint_and_steel")
                    || st.inventoryCounts.getOrDefault("iron_ingot", 0) >= 3);
        if (hasNetherKit || (st.gearTier >= 2 && mod.getUserTaskChain() != null
                && mod.getUserTaskChain().getCurrentTask() instanceof EndExpeditionTask)) {
            role = TeamStrategist.Role.VANGUARD_SPEEDRUNNER;
            st.roleLabel = role.label();
            st.roleBadge = role.badge();
        }

        // Throttle new TenorClef task assignment so bots have time to execute cleanly
        Long lastAssigned = lastBotTaskAssignedMs.get(st.botId);
        Task currentTask = mod.getUserTaskChain() != null ? mod.getUserTaskChain().getCurrentTask() : null;
        boolean taskActive = mod.getUserTaskChain() != null && mod.getUserTaskChain().isActive();
        double spawnDist = Math.hypot(st.x, st.z);
        // Exit the 56-block Guild Sanctuary cleanly (start if inside r<76, finish once past r>=110) without marching 300m into ocean!
        boolean needsFrontierMarch = (role == TeamStrategist.Role.VANGUARD_SPEEDRUNNER)
                && st.dimension == 'o' && st.gearTier == 0
                && (currentTask instanceof GetToXZTask ? spawnDist < 110.0 : spawnDist < 76.0);
        boolean isUnstuckTask = (currentTask instanceof GetOutOfWaterTask || currentTask instanceof SafeRandomShimmyTask);
        boolean wrongRoleTask = !isUnstuckTask
                && (role == TeamStrategist.Role.VANGUARD_SPEEDRUNNER)
                && (needsFrontierMarch
                    ? !(currentTask instanceof GetToXZTask)
                    : !(currentTask instanceof EndExpeditionTask));
        boolean staleTask = lastAssigned != null && (nowMs - lastAssigned) > 120_000L
                && role != TeamStrategist.Role.VANGUARD_SPEEDRUNNER;

        if (taskActive && !staleTask && !wrongRoleTask) {
            return;
        }
        if ((staleTask || wrongRoleTask) && !st.claimedItem.isEmpty()) {
            board.releaseWithBackoff(st.claimedItem, st.botId, nowMs);
            st.claimedItem = "";
            mod.cancelUserTask();
        } else if (wrongRoleTask && taskActive) {
            mod.cancelUserTask();
        }

        lastBotTaskAssignedMs.put(st.botId, nowMs);

        switch (role) {
            case VANGUARD_SPEEDRUNNER -> {
                if (needsFrontierMarch) {
                    int sign = "crimson".equals(faction) ? -1 : 1;
                    int slot = Math.abs(st.botId.hashCode()) % 4;
                    int fx = switch (slot) {
                        case 0 -> sign * 115;
                        case 1 -> sign * 115;
                        case 2 -> sign * 135;
                        default -> sign * 95;
                    };
                    int fz = switch (slot) {
                        case 0 -> -85;
                        case 1 -> 85;
                        case 2 -> 0;
                        default -> 105;
                    };
                    st.taskSummary = "Marching to frontier (" + fx + "," + fz + ")";
                    mod.runUserTask(new GetToXZTask(fx, fz));
                    return;
                }
                boolean wantElytra = strat.currentPosture() == TeamStrategist.Posture.END_CITY_EXPRESS
                        || coord.milestonesFor(faction).dragonSlain;
                mod.runUserTask(new EndExpeditionTask(true, wantElytra, true));
            }
            case HUNTER_INTERCEPTOR -> {
                // Gear up first if unequipped, else patrol rival territory / intercept egg carrier!
                if (st.gearTier < 2) {
                    Task gearTask = TaskCatalogue.getItemTask(Items.IRON_SWORD, 1);
                    if (gearTask != null) {
                        mod.runUserTask(gearTask);
                        return;
                    }
                }
                FactionCompetitionCoordinator.BotRuntimeState eggCarrier = coord.eggCarrierState();
                if (eggCarrier != null && !faction.equals(eggCarrier.faction) && eggCarrier.dimension == st.dimension) {
                    mod.runUserTask(new GetToBlockTask(new BlockPos((int) eggCarrier.x, (int) eggCarrier.y, (int) eggCarrier.z), false));
                } else {
                    FactionBasePlanner.BaseSpec rivalBase = coord.baseFor(FactionCompetitionCoordinator.rivalOf(faction));
                    if (rivalBase != null && st.dimension == 'o') {
                        int offsetZ = ((st.botId.hashCode() & 7) - 3) * 8;
                        mod.runUserTask(new GetToBlockTask(new BlockPos(rivalBase.baseX(), rivalBase.baseY(), rivalBase.baseZ() + offsetZ), false));
                    }
                }
            }
            case EGG_ESCORT_DEFENDER -> {
                FactionCompetitionCoordinator.BotRuntimeState carrier = coord.eggCarrierState();
                if (carrier != null && faction.equals(carrier.faction) && carrier.dimension == st.dimension) {
                    mod.runUserTask(new GetToBlockTask(new BlockPos((int) carrier.x, (int) carrier.y, (int) carrier.z), false));
                } else {
                    FactionBasePlanner.BaseSpec home = coord.baseFor(faction);
                    if (home != null && st.dimension == 'o') {
                        mod.runUserTask(new GetToBlockTask(new BlockPos(home.baseX(), home.baseY(), home.baseZ()), false));
                    }
                }
            }
            case CRAFTER_ENCHANTER, COLLECTOR -> {
                // Claim next uncollected item from team checklist (avoiding Neutral Guild sanctuary mining!)
                final boolean isCrafter = (role == TeamStrategist.Role.CRAFTER_ENCHANTER);
                String nextItem = board.claimNext(st.botId,
                        id -> isSupportedCollectorTarget(id, isCrafter), nowMs);
                if (nextItem != null) {
                    st.claimedItem = nextItem;
                    st.claimedAtMs = nowMs;
                    Task collectTask = TaskCatalogue.getItemTask(nextItem, 1);
                    if (collectTask != null) {
                        mod.runUserTask(collectTask);
                        return;
                    }
                    board.releaseWithBackoff(nextItem, st.botId, nowMs);
                    st.claimedItem = "";
                }
                // Fallback: return toward Home Base & gather wood/stone
                FactionBasePlanner.BaseSpec home = coord.baseFor(faction);
                if (home != null && st.dimension == 'o') {
                    mod.runUserTask(new GetToBlockTask(new BlockPos(home.baseX(), home.baseY(), home.baseZ()), false));
                }
            }
        }
    }

    private static void tickGuildBuilder(AltoClef mod, FactionCompetitionCoordinator coord,
                                         FactionCompetitionCoordinator.BotRuntimeState st, long nowMs) {
        st.roleLabel = "Guild Architect";
        st.roleBadge = "A";
        // Neutral Guild NEVER runs PvP
        if (BotClientBridge.isPvpActive()) {
            BotClientBridge.stopPvp();
        }
        ArchitectsGuildPlanner.GuildStructure struct = coord.guildPlanner().assignStructureForBot(st.botId);
        if (struct == null) {
            st.taskSummary = "Citadel Complete";
            return;
        }
        // Always enforce food timeout/defense BEFORE distance-to-plot check so chasing salmon >18m never bypasses timeout!
        if (handleSurvivalMobPvp(mod, st)) {
            return;
        }
        if (maybeGatherEmergencyFood(mod, st, nowMs)) {
            return;
        }
        // Walk toward our assigned Citadel plot first so its chunks are loaded and within build reach
        double distToPlot = Math.hypot(st.x - struct.originX, st.z - struct.originZ);
        if (distToPlot > 18.0) {
            if (mod.getUserTaskChain() == null || !mod.getUserTaskChain().isActive()) {
                st.taskSummary = "Walking to " + struct.title;
                mod.runUserTask(new GetToXZTask(struct.originX, struct.originZ));
            }
            return;
        }
        if (mod.getUserTaskChain() != null && mod.getUserTaskChain().isActive()) {
            Task cur = mod.getUserTaskChain().getCurrentTask();
            if (cur instanceof GetToXZTask || cur instanceof GetToBlockTask) {
                mod.cancelUserTask();
            }
        }

        // Scan real world blocks to compute accurate placement progress & pick the lowest SOLID-SUPPORTED unplaced cell
        int placed = 0;
        ArchitectsGuildPlanner.VoxelCell nextSupported = null;
        double bestSupportedScore = Double.POSITIVE_INFINITY;
        ArchitectsGuildPlanner.VoxelCell lowestUnsupported = null;
        for (ArchitectsGuildPlanner.VoxelCell cell : struct.cells) {
            BlockPos bp = new BlockPos(cell.x(), cell.y(), cell.z());
            var state = mod.getWorld().getBlockState(bp);
            if (!state.isAir() && !state.isReplaceable()) {
                placed++;
                continue;
            }
            if (hasSolidNeighbor(mod, bp)) {
                double dist = Math.hypot(st.x - (cell.x() + 0.5), st.z - (cell.z() + 0.5));
                double score = (cell.y() - struct.minY) * 20.0 + dist;
                if (score < bestSupportedScore) {
                    bestSupportedScore = score;
                    nextSupported = cell;
                }
            } else if (lowestUnsupported == null || cell.y() < lowestUnsupported.y()) {
                lowestUnsupported = cell;
            }
        }
        struct.placedCount = placed;
        if (nextSupported == null && lowestUnsupported == null) {
            struct.completed = true;
            st.taskSummary = "Finished " + struct.title;
            return;
        }
        ArchitectsGuildPlanner.VoxelCell nextCell = nextSupported;
        if (nextCell == null && lowestUnsupported != null) {
            // Build a cobblestone foundation pier from solid riverbed/ground up to the floating blueprint cell!
            for (int fy = lowestUnsupported.y() - 1; fy >= lowestUnsupported.y() - 8; fy--) {
                BlockPos fp = new BlockPos(lowestUnsupported.x(), fy, lowestUnsupported.z());
                var fState = mod.getWorld().getBlockState(fp);
                if ((fState.isAir() || fState.isReplaceable()) && hasSolidNeighbor(mod, fp)) {
                    nextCell = new ArchitectsGuildPlanner.VoxelCell(fp.getX(), fp.getY(), fp.getZ(), "cobblestone");
                    break;
                }
            }
            if (nextCell == null) {
                nextCell = lowestUnsupported;
            }
        }

        // If bot already has an active TenorClef gather/move task or headless place in flight, let it work
        //#if MC >= 260000
        //$$ baritone.api.headless.IHeadlessHost host = BotClientBridge.hostOrNull();
        //$$ if (host != null && host.isDriverBusy()) {
        //$$     return;
        //$$ }
        //#endif
        if (mod.getUserTaskChain() != null && mod.getUserTaskChain().isActive()) {
            Long lastA = lastBotTaskAssignedMs.get(st.botId);
            if (lastA != null && (nowMs - lastA) < 45_000L) {
                return;
            }
            mod.cancelUserTask();
        }
        lastBotTaskAssignedMs.put(st.botId, nowMs);

        // Check if bot has a matching medieval citadel building block (or fallback cobblestone/planks)
        String want = nextCell.blockId();
        String placeable = resolveAvailableBuildBlock(mod, want);
        if (placeable == null) {
            // Gather authentic survival materials (stone/cobblestone/spruce/deepslate)
            Task gather = TaskCatalogue.getItemTask(
                    want.contains("spruce") ? Items.SPRUCE_PLANKS : Items.COBBLESTONE, 16);
            if (gather != null) {
                st.taskSummary = "Gathering " + want + " for " + struct.title;
                mod.runUserTask(gather);
            }
            return;
        }

        st.taskSummary = "Building " + struct.title + " (" + placed + "/" + struct.cells.size() + ")";
        //#if MC >= 260000
        //$$ if (host != null) {
        //$$     host.queuePlaceBlock(nextCell.x(), nextCell.y(), nextCell.z(), placeable);
        //$$ }
        //#endif
    }

    private static boolean hasSolidNeighbor(AltoClef mod, BlockPos bp) {
        for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
            BlockPos n = bp.offset(d);
            var st = mod.getWorld().getBlockState(n);
            //#if MC >= 260000
            //$$ if (!st.isAir() && !st.canBeReplaced() && st.isFaceSturdy(mod.getWorld(), n, d.getOpposite())) {
            //$$     return true;
            //$$ }
            //#else
            if (!st.isAir() && !st.isReplaceable() && st.isSideSolidFullSquare(mod.getWorld(), n, d.getOpposite())) {
                return true;
            }
            //#endif
        }
        return false;
    }

    private static String resolveAvailableBuildBlock(AltoClef mod, String preferred) {
        Set<String> inv = snapshotInventoryItemIds(mod);
        if (inv.contains(preferred)) return preferred;
        for (String alt : List.of("stone_bricks", "cobbled_deepslate", "deepslate_bricks", "spruce_planks",
                "cut_copper", "cobblestone", "oak_planks", "birch_planks", "stone", "dirt")) {
            if (inv.contains(alt)) return alt;
        }
        return null;
    }

    private static boolean isSupportedCollectorTarget(String itemId, boolean preferCraft) {
        if (itemId == null || itemId.isBlank() || "dragon_egg".equals(itemId)) return false;
        if (!TaskCatalogue.taskExists(itemId)) return false;
        if (preferCraft) {
            return itemId.contains("planks") || itemId.contains("slab") || itemId.contains("stairs")
                    || itemId.contains("button") || itemId.contains("fence") || itemId.contains("door")
                    || itemId.contains("torch") || itemId.contains("furnace") || itemId.contains("chest")
                    || itemId.contains("pickaxe") || itemId.contains("sword") || itemId.contains("shield")
                    || itemId.contains("brick") || itemId.contains("glass") || itemId.contains("dye");
        }
        return true;
    }

    private static boolean handleSurvivalMobPvp(AltoClef mod, FactionCompetitionCoordinator.BotRuntimeState st) {
        if (st.hasDragonEgg || (mod.getPlayer() != null && mod.getPlayer().isTouchingWater())) {
            if (Boolean.TRUE.equals(mobPvpEngaged.remove(st.botId)) && BotClientBridge.isPvpActive()) {
                BotClientBridge.stopPvp();
            }
            return false;
        }
        boolean activeMobPvp = Boolean.TRUE.equals(mobPvpEngaged.get(st.botId));
        double engageRange = activeMobPvp ? 12.0 : 8.5;
        boolean creeperClose = false;
        boolean mobThreat = false;
        for (Entity e : mod.getEntityTracker().getCloseEntities()) {
            if (e == null || !e.isAlive()) continue;
            double d = e.distanceTo(mod.getPlayer());
            double dy = Math.abs(e.getY() - st.y);
            if (e instanceof CreeperEntity && d <= 6.5 && dy <= 4.0) {
                creeperClose = true;
                break;
            }
            if (e instanceof HostileEntity
                    && !(e instanceof CreeperEntity)
                    && !(e instanceof EndermanEntity)
                    && !(e instanceof ZombifiedPiglinEntity)
                    && !(e instanceof PiglinEntity)
                    && dy <= 4.5) {
                boolean isRanged = e.getClass().getSimpleName().contains("Skeleton")
                        || e.getClass().getSimpleName().contains("Blaze");
                double r = isRanged ? Math.max(engageRange, 14.5) : engageRange;
                if (d <= r) {
                    mobThreat = true;
                }
            }
        }
        if (mobThreat && !creeperClose && st.gearTier >= 1 && st.health >= 8) {
            if (!activeMobPvp || !BotClientBridge.isPvpActive()) {
                mobPvpEngaged.put(st.botId, Boolean.TRUE);
                mod.cancelUserTask();
                BotClientBridge.startPvp("@mobs");
            }
            return true;
        }
        if (activeMobPvp) {
            mobPvpEngaged.remove(st.botId);
            if (BotClientBridge.isPvpActive()) {
                BotClientBridge.stopPvp();
            }
        }
        return false;
    }

    /**
     * Prevents bots from starving to hp=1 / hunger=0 (default Settings.minimumFoodAllowed is 0).
     * Triggers a bounded 40-second CollectFoodTask(10) with 90s cooldown whenever hunger <= 8 and inventory has no food.
     */
    private static boolean maybeGatherEmergencyFood(AltoClef mod, FactionCompetitionCoordinator.BotRuntimeState st, long nowMs) {
        if (mod.getPlayer() == null || st.dimension != 'o' || st.hasDragonEgg) {
            return false;
        }
        int foodLevel = mod.getPlayer().getHungerManager().getFoodLevel();
        Task cur = mod.getUserTaskChain() != null ? mod.getUserTaskChain().getCurrentTask() : null;
        if (cur instanceof CollectFoodTask) {
            Long started = lastBotTaskAssignedMs.get(st.botId);
            boolean hasEnoughFood = mod.getFoodChain() != null && mod.getFoodChain().hasFood();
            if (foodLevel >= 18 || hasEnoughFood || (started != null && (nowMs - started) > 40_000L)) {
                mod.cancelUserTask();
                foodRescueCooldownMs.put(st.botId, nowMs + 90_000L);
                return false;
            }
            return true;
        }
        boolean hasFood = mod.getFoodChain() != null && mod.getFoodChain().hasFood();
        if (foodLevel > 8 || hasFood) {
            return false;
        }
        Long cdUntil = foodRescueCooldownMs.get(st.botId);
        if (cdUntil != null && nowMs < cdUntil) {
            return false;
        }
        lastBotTaskAssignedMs.put(st.botId, nowMs);
        foodRescueCooldownMs.put(st.botId, nowMs + 90_000L);
        st.taskSummary = "Gathering emergency food";
        mod.runUserTask(new CollectFoodTask(10));
        return true;
    }

    private static void configureTeamProtections() {
        BotClientBridge.setNeutralTeams(List.of("guild"));
        int r = ArchitectsGuildPlanner.SANCTUARY_HALF_EXTENT;
        BotClientBridge.setSanctuaryBounds(-r, -r, r, r);
    }

    /** Executes a real vanilla physical barter: walk to partner, equip offered item, drop via DROP_ITEM, pick up exchange. */
    private static boolean tickActiveTrade(AltoClef mod, FactionCompetitionCoordinator coord,
                                           FactionCompetitionCoordinator.BotRuntimeState st, long nowMs) {
        DiplomacyAndTradeEngine.TradeSession ts = coord.diplomacy().activeTradeFor(st.botId);
        if (ts == null) return false;
        if (BotClientBridge.isPvpActive()) {
            BotClientBridge.stopPvp();
        }
        String partner = ts.partnerOf(st.botId);
        String offerItem = ts.itemOfferedBy(st.botId);
        String expectItem = ts.itemExpectedBy(st.botId);
        st.taskSummary = "Barter " + partner + ": " + offerItem + " <-> " + expectItem;

        double[] pPos = BotClientBridge.fleetBotPosition(partner);
        int tx = pPos != null ? (int) Math.floor(pPos[0]) : ts.meetX;
        int ty = pPos != null ? (int) Math.floor(pPos[1]) : ts.meetY;
        int tz = pPos != null ? (int) Math.floor(pPos[2]) : ts.meetZ;
        double dist = Math.hypot(st.x - tx, st.z - tz);
        boolean alreadyDropped = ts.botA.equalsIgnoreCase(st.botId) ? ts.droppedA : ts.droppedB;

        if (dist <= 4.5 && !alreadyDropped) {
            if (mod.getUserTaskChain() != null && mod.getUserTaskChain().isActive()) {
                mod.cancelUserTask();
            }
            if (equipItemByPath(mod, offerItem)) {
                BotClientBridge.dropHeldItem(false);
                coord.diplomacy().markTradeDrop(ts, st.botId, nowMs);
            }
            return true;
        }
        if (dist > 2.5) {
            Task cur = mod.getUserTaskChain() != null ? mod.getUserTaskChain().getCurrentTask() : null;
            if (!(cur instanceof GetToBlockTask)) {
                mod.runUserTask(new GetToBlockTask(new BlockPos(tx, ty, tz), false));
            }
        }
        return true;
    }

    private static boolean equipItemByPath(AltoClef mod, String itemIdPath) {
        if (mod.getPlayer() == null || itemIdPath == null || itemIdPath.isBlank()) return false;
        var inv = mod.getPlayer().getInventory();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack st = inv.getStack(i);
            if (st != null && !st.isEmpty() && itemIdPath.equalsIgnoreCase(itemPath(st.getItem()))) {
                mod.getSlotHandler().forceEquipItem(st.getItem());
                return true;
            }
        }
        return false;
    }

    private static Map<String, Integer> snapshotInventoryCounts(AltoClef mod) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (mod.getPlayer() == null) return counts;
        var inv = mod.getPlayer().getInventory();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack st = inv.getStack(i);
            if (st != null && !st.isEmpty()) {
                counts.merge(itemPath(st.getItem()), st.getCount(), Integer::sum);
            }
        }
        return counts;
    }

    private static Set<String> snapshotInventoryItemIds(AltoClef mod) {
        Set<String> ids = new LinkedHashSet<>();
        if (mod.getPlayer() == null) return ids;
        var inv = mod.getPlayer().getInventory();
        for (int i = 0; i < inv.size(); i++) {
            ItemStack st = inv.getStack(i);
            if (st != null && !st.isEmpty()) {
                ids.add(itemPath(st.getItem()));
            }
        }
        return ids;
    }

    private static String itemPath(Item item) {
        //#if MC >= 260000
        //$$ return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).getPath();
        //#else
        return item.getTranslationKey().replace("item.minecraft.", "").replace("block.minecraft.", "");
        //#endif
    }

    private static int computeGearTier(Set<String> items) {
        if (items.contains("netherite_sword") || items.contains("netherite_chestplate")) return 4;
        if (items.contains("diamond_sword") || items.contains("diamond_pickaxe") || items.contains("diamond_chestplate")) return 3;
        if (items.contains("iron_sword") || items.contains("iron_pickaxe") || items.contains("iron_chestplate")) return 2;
        if (items.contains("stone_sword") || items.contains("stone_pickaxe") || items.contains("copper_sword")) return 1;
        return 0;
    }

    private static int probeSurfaceY(AltoClef mod, int x, int z, int fallbackY) {
        if (mod.getWorld() == null) return fallbackY;
        if (!BotClientBridge.isChunkLoaded(x >> 4, z >> 4)) return fallbackY;
        int y = WorldHelper.getGroundHeight(x, z);
        return (y >= 62 && y < 130) ? y : fallbackY;
    }

    /** Builds the deterministic MC 26.3 survival manifest sorted cheapest-first using catalogue costs. */
    private static List<String> buildSurvivalManifestOrdered() {
        Map<String, Double> costs = loadCatalogueCosts();
        Set<String> rawIds = new LinkedHashSet<>();
        //#if MC >= 260000
        //$$ for (net.minecraft.world.item.Item it : net.minecraft.core.registries.BuiltInRegistries.ITEM) {
        //$$     if (it != null && it != net.minecraft.world.item.Items.AIR) {
        //$$         var key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(it);
        //$$         if (key != null) {
        //$$             rawIds.add(key.getPath());
        //$$         }
        //$$     }
        //$$ }
        //$$ var manifest = baritone.api.competition.SurvivalManifest.fromRawIds(rawIds);
        //$$ return TeamChecklistBoard.sortByCost(manifest.allIds(), costs);
        //#else
        rawIds.addAll(costs.keySet());
        return TeamChecklistBoard.sortByCost(rawIds, costs);
        //#endif
    }

    private static Map<String, Double> loadCatalogueCosts() {
        Map<String, Double> costs = new LinkedHashMap<>();
        try (InputStream in = CompetitionCommand.class.getResourceAsStream("/allblocks/catalogue-26.3.txt")) {
            if (in == null) return costs;
            BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("order ")) {
                    String[] p = line.split("\\s+");
                    if (p.length >= 3) {
                        try {
                            double parsed = Double.parseDouble(p[2].trim());
                            // In catalogue-26.3.txt, cost <= 0 marks unpriced/gap items — push them after priced craft chains!
                            costs.put(p[1].trim().toLowerCase(Locale.ROOT), parsed > 0.0 ? parsed : 900.0);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return costs;
    }
}

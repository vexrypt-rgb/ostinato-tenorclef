package adris.altoclef.competition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JDK core coordinator for the 3-Faction All-Obtainables Competition + Ender Dragon Manhunt:
 * <ul>
 *   <li><b>Team Crimson</b> (8 bots, base {@code (-100, y, 0)}) with independent {@link TeamStrategist}.</li>
 *   <li><b>Team Cobalt</b> (8 bots, base {@code (+100, y, 0)}) with independent {@link TeamStrategist}.</li>
 *   <li><b>Architects' Guild</b> (6 neutral bots, base {@code (0, y, 0)}) with {@link ArchitectsGuildPlanner}.</li>
 * </ul>
 *
 * <p>Tracks weighted scoring (1 pt/unique manifest item + 10% Dragon Egg bonus ONLY when secured in Vault),
 * real-time Capture-the-Egg state, fog-of-war strategic pivots, PvP K/D, Milestones, live ticker, and
 * emits pure JSON telemetry for Command Center.
 */
public final class FactionCompetitionCoordinator {

    public static final int CRIMSON_BASE_X = -100;
    public static final int CRIMSON_BASE_Z = 0;
    public static final int COBALT_BASE_X = 100;
    public static final int COBALT_BASE_Z = 0;
    public static final int GUILD_BASE_X = 0;
    public static final int GUILD_BASE_Z = 0;

    public enum EggStatus { END_ISLAND, CARRIED, DROPPED, SECURED }

    public static final class TeamMilestones {
        public boolean nether;
        public boolean stronghold;
        public boolean dragonSlain;
        public boolean eggCaptured;
        public boolean elytraLooted;
    }

    public static final class BotRuntimeState {
        public final String botId;
        public final String faction; // "crimson", "cobalt", "guild"
        public volatile char dimension = 'o';
        public volatile double x, y, z;
        public volatile int health = 20;
        public volatile int deaths = 0;
        public volatile int gearTier = 0; // 0=wood,1=stone,2=iron,3=diamond,4=netherite
        public volatile boolean hasDragonEgg;
        public volatile boolean hasElytra;
        public volatile boolean pvpActive;
        public volatile String roleLabel = "";
        public volatile String roleBadge = "?";
        public volatile String taskSummary = "init";
        public volatile String claimedItem = "";
        public volatile long claimedAtMs = 0L;
        public volatile Map<String, Integer> inventoryCounts = Map.of();

        public BotRuntimeState(String botId, String faction) {
            this.botId = botId;
            this.faction = faction;
        }
    }

    public record TickerEvent(long timeMs, String kind, String faction, String text) {}

    private final long startedAtMs;
    private volatile boolean running = true;
    private final TeamChecklistBoard crimsonBoard;
    private final TeamChecklistBoard cobaltBoard;
    private final TeamChecklistBoard guildBoard;
    private final TeamStrategist crimsonStrategist;
    private final TeamStrategist cobaltStrategist;
    private final TeamStrategist guildStrategist;
    private final ArchitectsGuildPlanner guildPlanner;
    private final FactionBasePlanner.BaseSpec crimsonBase;
    private final FactionBasePlanner.BaseSpec cobaltBase;
    private final FactionBasePlanner.BaseSpec guildBase;
    private final TeamMilestones crimsonMilestones = new TeamMilestones();
    private final TeamMilestones cobaltMilestones = new TeamMilestones();
    private final TeamMilestones guildMilestones = new TeamMilestones();
    private final AdvancementLockoutBoard lockouts = new AdvancementLockoutBoard();
    private final DiplomacyAndTradeEngine diplomacy;
    private final Map<String, BotRuntimeState> bots = new LinkedHashMap<>();
    private final List<TickerEvent> ticker = new ArrayList<>();

    private int crimsonKills, crimsonDeaths;
    private int cobaltKills, cobaltDeaths;
    private int guildKills, guildDeaths;

    // Dragon Egg Capture-the-Egg state
    private EggStatus eggStatus = EggStatus.END_ISLAND;
    private String eggHolderBot = "";
    private String eggSecuredFaction = "";
    private char eggDim = 'e';
    private int eggX = 0, eggY = 65, eggZ = 0;
    private long eggSecuredAtMs = 0L;

    // Match completion state
    private volatile boolean matchCompleted = false;
    private volatile String winnerFaction = "";
    private volatile String winReason = "";

    private long lastScoreDeltaAlertMs;
    /** Legit team-comms shared coordinates for portals & strongholds already opened/found by teammates. */
    private final Map<String, int[]> teamOverworldPortals = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, int[]> teamStrongholds = new java.util.concurrent.ConcurrentHashMap<>();

    public int[] teamOverworldPortal(String faction) {
        return faction == null ? null : teamOverworldPortals.get(faction.toLowerCase(Locale.ROOT));
    }

    public void clearTeamOverworldPortal(String faction) {
        if (faction != null) teamOverworldPortals.remove(faction.toLowerCase(Locale.ROOT));
    }

    public int[] teamStronghold(String faction) {
        return faction == null ? null : teamStrongholds.get(faction.toLowerCase(Locale.ROOT));
    }

    public FactionCompetitionCoordinator(
            List<String> orderedManifestIds,
            int dragonEggWeight,
            int originY,
            long seed,
            ArchitectsGuildPlanner.SurfaceProbe surfaceProbe) {
        this.startedAtMs = System.currentTimeMillis();
        this.crimsonBoard = new TeamChecklistBoard("crimson", orderedManifestIds, dragonEggWeight);
        this.cobaltBoard = new TeamChecklistBoard("cobalt", orderedManifestIds, dragonEggWeight);
        this.guildBoard = new TeamChecklistBoard("guild", orderedManifestIds, dragonEggWeight);
        this.diplomacy = new DiplomacyAndTradeEngine(seed);

        // Give all 3 factions independent emergent temperaments (all start FRIENDLY!)
        TeamStrategist.Temperament crimsonTemp = TeamStrategist.Temperament.randomDistinct(seed ^ 0xC1150EL, false, null);
        TeamStrategist.Temperament cobaltTemp = TeamStrategist.Temperament.randomDistinct(seed ^ 0xC0BA17L, true, crimsonTemp);
        TeamStrategist.Temperament guildTemp = TeamStrategist.Temperament.randomDistinct(seed ^ 0x601D00L, false, cobaltTemp);
        this.crimsonStrategist = new TeamStrategist("crimson", crimsonTemp);
        this.cobaltStrategist = new TeamStrategist("cobalt", cobaltTemp);
        this.guildStrategist = new TeamStrategist("guild", guildTemp);

        ArchitectsGuildPlanner.SurfaceProbe sp = surfaceProbe != null ? surfaceProbe : (x, z, fb) -> fb;
        this.guildPlanner = new ArchitectsGuildPlanner(GUILD_BASE_X, originY, GUILD_BASE_Z, sp);
        this.crimsonBase = FactionBasePlanner.createBase("crimson", CRIMSON_BASE_X,
                sp.groundY(CRIMSON_BASE_X, CRIMSON_BASE_Z, originY), CRIMSON_BASE_Z);
        this.cobaltBase = FactionBasePlanner.createBase("cobalt", COBALT_BASE_X,
                sp.groundY(COBALT_BASE_X, COBALT_BASE_Z, originY), COBALT_BASE_Z);
        this.guildBase = FactionBasePlanner.createBase("guild", GUILD_BASE_X,
                sp.groundY(GUILD_BASE_X, GUILD_BASE_Z, originY), GUILD_BASE_Z);

        pushTicker(startedAtMs, "MEDIATION", "guild",
                "All 3 factions start FRIENDLY! Barter currency: Cu(1G) Fe(3G) Au(6G) Em(10G) Di(25G)");
        pushTicker(startedAtMs, "STRATEGY", "crimson",
                "Crimson opening: " + crimsonStrategist.currentPosture().label() + " (" + crimsonTemp.archetype() + ")");
        pushTicker(startedAtMs, "STRATEGY", "cobalt",
                "Cobalt opening: " + cobaltStrategist.currentPosture().label() + " (" + cobaltTemp.archetype() + ")");
    }

    public boolean isRunning() { return running; }
    public void stop() { running = false; }
    public AdvancementLockoutBoard lockouts() { return lockouts; }
    public DiplomacyAndTradeEngine diplomacy() { return diplomacy; }
    public TeamChecklistBoard boardFor(String faction) {
        if ("crimson".equalsIgnoreCase(faction)) return crimsonBoard;
        if ("cobalt".equalsIgnoreCase(faction)) return cobaltBoard;
        if ("guild".equalsIgnoreCase(faction)) return guildBoard;
        return null;
    }
    public TeamStrategist strategistFor(String faction) {
        if ("crimson".equalsIgnoreCase(faction)) return crimsonStrategist;
        if ("cobalt".equalsIgnoreCase(faction)) return cobaltStrategist;
        if ("guild".equalsIgnoreCase(faction)) return guildStrategist;
        return null;
    }
    public ArchitectsGuildPlanner guildPlanner() { return guildPlanner; }
    public FactionBasePlanner.BaseSpec baseFor(String faction) {
        if ("crimson".equalsIgnoreCase(faction)) return crimsonBase;
        if ("cobalt".equalsIgnoreCase(faction)) return cobaltBase;
        if ("guild".equalsIgnoreCase(faction)) return guildBase;
        return null;
    }
    public TeamMilestones milestonesFor(String faction) {
        if ("crimson".equalsIgnoreCase(faction)) return crimsonMilestones;
        if ("cobalt".equalsIgnoreCase(faction)) return cobaltMilestones;
        return guildMilestones;
    }
    public EggStatus eggStatus() { return eggStatus; }
    public String eggHolderBot() { return eggHolderBot; }
    public String eggSecuredFaction() { return eggSecuredFaction; }
    public boolean isMatchCompleted() { return matchCompleted; }
    public String winnerFaction() { return winnerFaction; }
    public String winReason() { return winReason; }

    public synchronized BotRuntimeState registerOrGetBot(String botId, String teamNameOverride) {
        String faction = resolveFaction(botId, teamNameOverride);
        return bots.computeIfAbsent(botId, id -> new BotRuntimeState(id, faction));
    }

    public static String resolveFaction(String botId, String teamNameOverride) {
        if (teamNameOverride != null && !teamNameOverride.isBlank()) {
            String t = teamNameOverride.trim().toLowerCase(Locale.ROOT);
            if ("crimson".equals(t) || "cobalt".equals(t) || "guild".equals(t)) {
                return t;
            }
        }
        String low = botId == null ? "" : botId.toLowerCase(Locale.ROOT);
        if (low.startsWith("crimson")) return "crimson";
        if (low.startsWith("cobalt")) return "cobalt";
        if (low.startsWith("guild") || low.startsWith("arch")) return "guild";
        return "guild";
    }

    /** Updates one bot's live observations (backward-compatible overload). */
    public synchronized void updateBotState(
            String botId,
            String teamNameOverride,
            char dimension,
            double x, double y, double z,
            int health,
            int totalDeaths,
            int gearTier,
            Set<String> inventoryItemIds,
            boolean strongholdSeen,
            boolean dragonDeadInEnd,
            boolean pvpActive,
            String taskSummary,
            long nowMs) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (inventoryItemIds != null) {
            for (String id : inventoryItemIds) {
                counts.put(id, 1);
            }
        }
        updateBotState(botId, teamNameOverride, dimension, x, y, z, health, totalDeaths, gearTier,
                counts, Map.of(), strongholdSeen, dragonDeadInEnd, pvpActive, taskSummary, nowMs);
    }

    /** Updates one bot's live observations including exact item counts &amp; vanilla MC 26.3 completed advancements. */
    public synchronized void updateBotState(
            String botId,
            String teamNameOverride,
            char dimension,
            double x, double y, double z,
            int health,
            int totalDeaths,
            int gearTier,
            Map<String, Integer> inventoryCounts,
            Map<String, String> completedAdvancements,
            boolean strongholdSeen,
            boolean dragonDeadInEnd,
            boolean pvpActive,
            String taskSummary,
            long nowMs) {
        if (!running) return;
        BotRuntimeState st = registerOrGetBot(botId, teamNameOverride);

        // Detect death & attribute PvP kill + diplomacy combat harm if another faction's bot was nearby
        if (totalDeaths > st.deaths) {
            int delta = totalDeaths - st.deaths;
            st.deaths = totalDeaths;
            handleBotDeath(st, delta, nowMs);
        }

        char prevDim = st.dimension;
        double prevX = st.x, prevY = st.y, prevZ = st.z;
        st.dimension = dimension;
        st.x = x; st.y = y; st.z = z;
        st.health = health;
        st.gearTier = gearTier;
        st.pvpActive = pvpActive;
        st.inventoryCounts = inventoryCounts == null ? Map.of() : Map.copyOf(inventoryCounts);
        if (taskSummary != null && !taskSummary.isBlank()) {
            st.taskSummary = taskSummary;
        }

        TeamChecklistBoard board = boardFor(st.faction);
        TeamMilestones ms = milestonesFor(st.faction);
        Set<String> inventoryItemIds = st.inventoryCounts.keySet();

        // Check territorial encroachment near another faction's Home Base (organic conflict raising)
        if (dimension == 'o') {
            for (String other : List.of("crimson", "cobalt", "guild")) {
                if (other.equalsIgnoreCase(st.faction)) continue;
                FactionBasePlanner.BaseSpec otherBase = baseFor(other);
                if (otherBase != null && Math.hypot(x - otherBase.baseX(), z - otherBase.baseZ()) <= 20.0) {
                    if (diplomacy.activeTradeFor(botId) == null) {
                        diplomacy.onTerritoryEncroachment(botId, st.faction, other, nowMs);
                    }
                }
            }
        }

        // Sync real vanilla MC 26.3 advancement lockouts (first-come exclusive bonus points!)
        if (completedAdvancements != null && !completedAdvancements.isEmpty()) {
            for (Map.Entry<String, String> adv : completedAdvancements.entrySet()) {
                AdvancementLockoutBoard.Claim claim = lockouts.tryClaim(adv.getKey(), adv.getValue(), st.faction, botId, nowMs);
                if (claim != null) {
                    pushTicker(nowMs, "LOCKOUT", st.faction,
                            botId + " locked [" + claim.title() + "] (+" + claim.points() + " pts)");
                    diplomacy.onAdvancementLockoutSnipe(st.faction, botId, claim.title(), claim.points(), nowMs);
                }
            }
        }

        // Sync collected manifest items from inventory (ALL 3 factions compete!)
        if (board != null) {
            for (String itemId : inventoryItemIds) {
                if (board.markCollected(itemId, botId, nowMs)) {
                    if ("elytra".equals(itemId)) {
                        st.hasElytra = true;
                        if (!ms.elytraLooted) {
                            ms.elytraLooted = true;
                            pushTicker(nowMs, "MILESTONE", st.faction, botId + " looted ELYTRA!");
                            triggerStrategicEvent(st.faction, TeamStrategist.StrategicEvent.ELYTRA_LOOTED, nowMs);
                        }
                    } else if (board.uniqueCount() <= 15 || board.uniqueCount() % 5 == 0
                            || "diamond".equals(itemId) || "blaze_rod".equals(itemId)
                            || "ender_eye".equals(itemId) || "netherite_ingot".equals(itemId)
                            || "shulker_shell".equals(itemId) || "dragon_head".equals(itemId)) {
                        pushTicker(nowMs, "ITEM", st.faction, botId + " +" + itemId + " (#" + board.uniqueCount() + ")");
                    }
                }
            }
        }

        // Dimension & Milestone transitions
        if (prevDim == 'o' && dimension == 'n') {
            int px = (int) Math.floor(prevX), py = (int) Math.floor(prevY), pz = (int) Math.floor(prevZ);
            teamOverworldPortals.put(st.faction, new int[]{px, py, pz});
            pushTicker(nowMs, "PORTAL", st.faction,
                    botId + " shared team Nether Portal at (" + px + "," + py + "," + pz + ")!");
        }
        if (dimension == 'n' && !ms.nether) {
            ms.nether = true;
            pushTicker(nowMs, "MILESTONE", st.faction, botId + " entered The Nether!");
            for (String other : List.of("crimson", "cobalt", "guild")) {
                if (!other.equalsIgnoreCase(st.faction)) {
                    triggerStrategicEvent(other, TeamStrategist.StrategicEvent.RIVAL_ENTERED_NETHER, nowMs);
                }
            }
        }
        if (strongholdSeen && dimension == 'o') {
            teamStrongholds.put(st.faction, new int[]{(int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)});
        }
        if (strongholdSeen && !ms.stronghold) {
            ms.stronghold = true;
            pushTicker(nowMs, "MILESTONE", st.faction, botId + " reached Stronghold!");
            for (String other : List.of("crimson", "cobalt", "guild")) {
                if (!other.equalsIgnoreCase(st.faction)) {
                    triggerStrategicEvent(other, TeamStrategist.StrategicEvent.STRONGHOLD_CONTESTED, nowMs);
                }
            }
        }
        if (dragonDeadInEnd && !crimsonMilestones.dragonSlain && !cobaltMilestones.dragonSlain && !guildMilestones.dragonSlain) {
            ms.dragonSlain = true;
            pushTicker(nowMs, "MILESTONE", st.faction, "ENDER DRAGON SLAIN (" + st.faction.toUpperCase(Locale.ROOT) + ")!");
            triggerStrategicEvent("crimson", TeamStrategist.StrategicEvent.DRAGON_SLAIN, nowMs);
            triggerStrategicEvent("cobalt", TeamStrategist.StrategicEvent.DRAGON_SLAIN, nowMs);
            triggerStrategicEvent("guild", TeamStrategist.StrategicEvent.DRAGON_SLAIN, nowMs);
        }

        // First-to-Claim Dragon Egg Tracking (+10% score bonus to whoever gets it first!)
        boolean holdingEgg = inventoryItemIds.contains("dragon_egg");
        st.hasDragonEgg = holdingEgg;
        if (holdingEgg) {
            if (!crimsonMilestones.dragonSlain && !cobaltMilestones.dragonSlain && !guildMilestones.dragonSlain) {
                ms.dragonSlain = true;
                pushTicker(nowMs, "MILESTONE", st.faction, "ENDER DRAGON SLAIN (" + st.faction.toUpperCase(Locale.ROOT) + ")!");
            }
            FactionBasePlanner.BaseSpec home = baseFor(st.faction);
            boolean atHomeVault = dimension == 'o' && home != null
                    && Math.hypot(x - home.pedestalX(), z - home.pedestalZ()) <= 8.5;
            if (atHomeVault && eggStatus != EggStatus.SECURED) {
                eggStatus = EggStatus.SECURED;
                eggHolderBot = "";
                eggSecuredFaction = st.faction;
                eggSecuredAtMs = nowMs;
                eggDim = 'o';
                eggX = home.pedestalX(); eggY = home.pedestalY(); eggZ = home.pedestalZ();
                ms.eggCaptured = true;
                pushTicker(nowMs, "EGG", st.faction,
                        "DRAGON EGG SECURED BY " + st.faction.toUpperCase(Locale.ROOT) + "! (+" + board.dragonEggWeight() + " pts)");
                triggerStrategicEvent(st.faction, TeamStrategist.StrategicEvent.EGG_SECURED_BY_US, nowMs);
                for (String other : List.of("crimson", "cobalt", "guild")) {
                    if (!other.equalsIgnoreCase(st.faction)) {
                        triggerStrategicEvent(other, TeamStrategist.StrategicEvent.EGG_SECURED_BY_RIVAL, nowMs);
                    }
                }
            } else if (eggStatus != EggStatus.SECURED) {
                boolean newlyPickedUp = (eggStatus != EggStatus.CARRIED || !botId.equals(eggHolderBot));
                eggStatus = EggStatus.CARRIED;
                eggHolderBot = botId;
                eggDim = dimension;
                eggX = (int) Math.floor(x); eggY = (int) Math.floor(y); eggZ = (int) Math.floor(z);
                if (newlyPickedUp) {
                    pushTicker(nowMs, "EGG", st.faction, botId + " picked up the DRAGON EGG!");
                    diplomacy.onDragonEggContested(st.faction, botId, nowMs);
                    triggerStrategicEvent(st.faction, TeamStrategist.StrategicEvent.EGG_PICKED_UP_BY_US, nowMs);
                    for (String other : List.of("crimson", "cobalt", "guild")) {
                        if (!other.equalsIgnoreCase(st.faction)) {
                            triggerStrategicEvent(other, TeamStrategist.StrategicEvent.EGG_PICKED_UP_BY_RIVAL, nowMs);
                        }
                    }
                }
            }
        } else if (eggStatus == EggStatus.CARRIED && botId.equals(eggHolderBot)) {
            eggStatus = EggStatus.DROPPED;
            eggHolderBot = "";
            eggDim = prevDim;
            eggX = (int) Math.floor(x); eggY = (int) Math.floor(y); eggZ = (int) Math.floor(z);
            pushTicker(nowMs, "EGG", st.faction, "DRAGON EGG DROPPED at " + eggX + "," + eggY + "," + eggZ + " [" + dimTag(eggDim) + "]!");
            triggerStrategicEvent("crimson", TeamStrategist.StrategicEvent.EGG_DROPPED, nowMs);
            triggerStrategicEvent("cobalt", TeamStrategist.StrategicEvent.EGG_DROPPED, nowMs);
            triggerStrategicEvent("guild", TeamStrategist.StrategicEvent.EGG_DROPPED, nowMs);
        }
        drainDiplomaticEvents();
    }

    private void handleBotDeath(BotRuntimeState victim, int deathDelta, long nowMs) {
        if ("crimson".equals(victim.faction)) crimsonDeaths += deathDelta;
        else if ("cobalt".equals(victim.faction)) cobaltDeaths += deathDelta;
        else guildDeaths += deathDelta;

        BotRuntimeState killer = findNearestOtherFactionBot(victim, 22.0);
        if (killer != null && killer.pvpActive) {
            if ("crimson".equals(killer.faction)) crimsonKills++;
            else if ("cobalt".equals(killer.faction)) cobaltKills++;
            else guildKills++;
            diplomacy.onCombatHarm(killer.botId, killer.faction, victim.botId, victim.faction, true, nowMs);
            pushTicker(nowMs, "PVP", killer.faction, killer.botId + " eliminated " + victim.botId + " [" + dimTag(victim.dimension) + "]");
        }
        if (eggStatus == EggStatus.CARRIED && victim.botId.equals(eggHolderBot)) {
            eggStatus = EggStatus.DROPPED;
            eggHolderBot = "";
            eggDim = victim.dimension;
            eggX = (int) Math.floor(victim.x); eggY = (int) Math.floor(victim.y); eggZ = (int) Math.floor(victim.z);
            pushTicker(nowMs, "EGG", victim.faction, "Carrier " + victim.botId + " slain! DRAGON EGG DROPPED!");
            triggerStrategicEvent("crimson", TeamStrategist.StrategicEvent.EGG_DROPPED, nowMs);
            triggerStrategicEvent("cobalt", TeamStrategist.StrategicEvent.EGG_DROPPED, nowMs);
            triggerStrategicEvent("guild", TeamStrategist.StrategicEvent.EGG_DROPPED, nowMs);
        }
        TeamChecklistBoard b = boardFor(victim.faction);
        if (b != null) {
            b.releaseAllForBot(victim.botId);
        }
    }

    private BotRuntimeState findNearestOtherFactionBot(BotRuntimeState self, double maxRange) {
        BotRuntimeState best = null;
        double bestD2 = maxRange * maxRange;
        for (BotRuntimeState other : bots.values()) {
            if (self.faction.equalsIgnoreCase(other.faction) || other.dimension != self.dimension) continue;
            double dx = other.x - self.x, dy = other.y - self.y, dz = other.z - self.z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < bestD2) {
                bestD2 = d2;
                best = other;
            }
        }
        return best;
    }

    /** Periodic evaluation hook called once per second by the coordinator tick loop. */
    public synchronized void tickStrategists(long nowMs) {
        if (!running || matchCompleted) return;
        int cScore = weightedScore("crimson");
        int bScore = weightedScore("cobalt");
        int gScore = weightedScore("guild");

        // Tick diplomacy, bartering matches, and third-party mediation
        tickDiplomacyAndTrades(nowMs, cScore, bScore, gScore);

        // Check Match Completion: Dragon Egg secured in Vault + (Elytra looted OR 60s endgame grace period elapsed)
        if (eggStatus == EggStatus.SECURED && eggSecuredAtMs > 0L) {
            boolean anyElytra = crimsonMilestones.elytraLooted || cobaltMilestones.elytraLooted || guildMilestones.elytraLooted;
            boolean graceElapsed = (nowMs - eggSecuredAtMs) >= 60_000L;
            if (anyElytra || graceElapsed) {
                matchCompleted = true;
                if (cScore >= bScore && cScore >= gScore) winnerFaction = "crimson";
                else if (bScore >= cScore && bScore >= gScore) winnerFaction = "cobalt";
                else winnerFaction = "guild";
                winReason = "Dragon Egg Secured (" + eggSecuredFaction.toUpperCase(Locale.ROOT) + ")"
                        + (anyElytra ? " + Elytra Looted" : " + Endgame Grace Complete")
                        + " | Final: Crimson " + cScore + " | Cobalt " + bScore + " | Guild " + gScore;
                pushTicker(nowMs, "VICTORY", winnerFaction,
                        winnerFaction.toUpperCase(Locale.ROOT) + " WINS! " + winReason);
                return;
            }
        }
        if (nowMs - lastScoreDeltaAlertMs > 60_000L && Math.abs(cScore - bScore) >= 20) {
            lastScoreDeltaAlertMs = nowMs;
            String trailing = cScore < bScore ? "crimson" : "cobalt";
            triggerStrategicEvent(trailing, TeamStrategist.StrategicEvent.SCORE_DEFICIT, nowMs);
        }
        if (crimsonStrategist.shouldReevaluate(nowMs)) {
            triggerStrategicEvent("crimson", TeamStrategist.StrategicEvent.PERIODIC_REEVAL, nowMs);
        }
        if (cobaltStrategist.shouldReevaluate(nowMs)) {
            triggerStrategicEvent("cobalt", TeamStrategist.StrategicEvent.PERIODIC_REEVAL, nowMs);
        }
        if (guildStrategist.shouldReevaluate(nowMs)) {
            triggerStrategicEvent("guild", TeamStrategist.StrategicEvent.PERIODIC_REEVAL, nowMs);
        }
    }

    private void tickDiplomacyAndTrades(long nowMs, int cScore, int bScore, int gScore) {
        diplomacy.tickSessions(nowMs);

        // Organic score-lead friction across competing pairs (skip Guild while Citadel is still under construction
        // so the Architects' Guild remains a trusted neutral power able to broker Third-Party Mediation summits!)
        boolean guildStillBuilding = guildPlanner.completedCount() < guildPlanner.structures().size();
        Map<String, Integer> scores = Map.of("crimson", cScore, "cobalt", bScore, "guild", gScore);
        String[][] pairs = {{"crimson", "cobalt"}, {"crimson", "guild"}, {"cobalt", "guild"}};
        for (String[] p : pairs) {
            if (guildStillBuilding && ("guild".equals(p[0]) || "guild".equals(p[1]))) {
                continue;
            }
            int sa = scores.get(p[0]), sb = scores.get(p[1]);
            if (sa - sb >= 18) diplomacy.onScoreLeadFriction(p[0], p[1], sa - sb, nowMs);
            else if (sb - sa >= 18) diplomacy.onScoreLeadFriction(p[1], p[0], sb - sa, nowMs);
        }

        // Propose mutually beneficial physical vanilla barter trades between friendly/tense bots
        if (diplomacy.activeTradesSnapshot().size() < 3) {
            List<BotRuntimeState> list = new ArrayList<>(bots.values());
            outer:
            for (int i = 0; i < list.size(); i++) {
                BotRuntimeState a = list.get(i);
                if (a.dimension != 'o' || a.hasDragonEgg || a.pvpActive || a.inventoryCounts.isEmpty()) continue;
                if ("V".equals(a.roleBadge) && a.gearTier >= 2) continue;
                for (int j = i + 1; j < list.size(); j++) {
                    BotRuntimeState b = list.get(j);
                    if (b.dimension != 'o' || b.hasDragonEgg || b.pvpActive || b.inventoryCounts.isEmpty()) continue;
                    if ("V".equals(b.roleBadge) && b.gearTier >= 2) continue;
                    if (a.faction.equalsIgnoreCase(b.faction)) continue;
                    DiplomacyAndTradeEngine.TradeSession ts = diplomacy.tryStartTrade(
                            a.botId, a.faction, a.x, a.y, a.z, a.inventoryCounts, boardFor(a.faction),
                            b.botId, b.faction, b.x, b.y, b.z, b.inventoryCounts, boardFor(b.faction),
                            nowMs);
                    if (ts != null) {
                        break outer;
                    }
                }
            }
        }

        // Evaluate third-party mediation whenever two factions escalate into Rivalry/War while the 3rd is friendly
        Map<String, List<String>> rosterMap = Map.of(
                "crimson", teamBotIds("crimson"),
                "cobalt", teamBotIds("cobalt"),
                "guild", teamBotIds("guild"));
        boolean eggHot = (eggStatus == EggStatus.CARRIED || eggStatus == EggStatus.DROPPED);
        diplomacy.evaluateThirdPartyMediation(
                rosterMap, scores, eggHot,
                guildBase.baseX(), guildBase.baseY(), guildBase.baseZ(), nowMs);

        drainDiplomaticEvents();
    }

    private void drainDiplomaticEvents() {
        for (DiplomacyAndTradeEngine.DiplomaticEvent ev : diplomacy.drainEvents()) {
            pushTicker(ev.timeMs(), ev.kind(), ev.faction(), ev.text());
        }
    }

    public synchronized TeamStrategist.Decision triggerStrategicEvent(
            String faction, TeamStrategist.StrategicEvent event, long nowMs) {
        if (faction == null) return null;
        TeamStrategist strat = strategistFor(faction);
        if (strat == null) return null;
        TeamStrategist.Posture prev = strat.currentPosture();
        TeamStrategist.TeamIntel intel = buildFogOfWarIntel(faction, nowMs);
        List<String> roster = teamBotIds(faction);
        TeamStrategist.Decision dec = strat.evaluate(event, intel, roster, nowMs);
        for (Map.Entry<String, TeamStrategist.Role> e : dec.botRoles().entrySet()) {
            BotRuntimeState st = bots.get(e.getKey());
            if (st != null) {
                st.roleLabel = e.getValue().label();
                st.roleBadge = e.getValue().badge();
            }
        }
        if (dec.posture() != prev) {
            pushTicker(nowMs, "STRATEGY", faction,
                    faction.toUpperCase(Locale.ROOT) + " pivoted -> " + dec.posture().label() + " (" + dec.pivotReason() + ")");
        }
        return dec;
    }

    private TeamStrategist.TeamIntel buildFogOfWarIntel(String faction, long nowMs) {
        String rival = rivalOf(faction);
        TeamChecklistBoard ownBoard = boardFor(faction);
        TeamMilestones ownMs = milestonesFor(faction);
        TeamMilestones rivalMs = milestonesFor(rival);
        int ironPlus = 0, diamondPlus = 0, nearbyRivals = 0;
        boolean rivalInEnd = false;
        boolean ownCarry = false, rivalCarry = false;

        List<BotRuntimeState> ownBots = new ArrayList<>();
        List<BotRuntimeState> rivalBots = new ArrayList<>();
        for (BotRuntimeState st : bots.values()) {
            if (faction.equals(st.faction)) {
                ownBots.add(st);
                if (st.gearTier >= 2) ironPlus++;
                if (st.gearTier >= 3) diamondPlus++;
                if (st.hasDragonEgg) ownCarry = true;
            } else if (rival != null && rival.equals(st.faction)) {
                rivalBots.add(st);
                if (st.dimension == 'e') rivalInEnd = true;
                if (st.hasDragonEgg) rivalCarry = true;
            }
        }
        // Fog-of-war: only count rivals within 64 blocks of at least one friendly bot in the same dimension
        for (BotRuntimeState r : rivalBots) {
            for (BotRuntimeState f : ownBots) {
                if (f.dimension == r.dimension && Math.hypot(f.x - r.x, f.z - r.z) <= 64.0) {
                    nearbyRivals++;
                    break;
                }
            }
        }
        boolean dragonSlain = crimsonMilestones.dragonSlain || cobaltMilestones.dragonSlain;
        return new TeamStrategist.TeamIntel(
                Math.max(0L, nowMs - startedAtMs),
                weightedScore(faction),
                weightedScore(rival),
                ownBoard != null ? ownBoard.uniqueCount() : 0,
                ownBoard != null ? ownBoard.totalManifestItems() : 1200,
                ironPlus,
                diamondPlus,
                ownMs.nether,
                ownMs.stronghold,
                rivalMs.nether,
                rivalInEnd,
                dragonSlain,
                ownCarry,
                rivalCarry,
                eggStatus == EggStatus.DROPPED,
                eggStatus == EggStatus.SECURED && faction.equals(eggSecuredFaction),
                eggStatus == EggStatus.SECURED && rival != null && rival.equals(eggSecuredFaction),
                ownMs.elytraLooted,
                nearbyRivals);
    }

    public synchronized int weightedScore(String faction) {
        TeamChecklistBoard board = boardFor(faction);
        if (board == null) return 0;
        boolean secured = eggStatus == EggStatus.SECURED && faction.equalsIgnoreCase(eggSecuredFaction);
        return board.weightedScore(secured) + lockouts.bonusPointsFor(faction);
    }

    public synchronized BotRuntimeState nearestHostileTargetFor(String botId, double maxDist, long nowMs) {
        BotRuntimeState self = bots.get(botId);
        if (self == null) return null;
        BotRuntimeState best = null;
        double bestD2 = maxDist * maxDist;
        for (BotRuntimeState other : bots.values()) {
            if (self.faction.equalsIgnoreCase(other.faction) || other.dimension != self.dimension) continue;
            if (!diplomacy.canAttack(self.botId, self.faction, other.botId, other.faction, other.hasDragonEgg, nowMs)) {
                continue;
            }
            double dx = other.x - self.x, dy = other.y - self.y, dz = other.z - self.z;
            double d2 = dx * dx + dy * dy + dz * dz;
            if (d2 < bestD2) {
                bestD2 = d2;
                best = other;
            }
        }
        return best;
    }

    public synchronized List<String> teamBotIds(String faction) {
        List<String> out = new ArrayList<>();
        for (BotRuntimeState st : bots.values()) {
            if (faction.equalsIgnoreCase(st.faction)) {
                out.add(st.botId);
            }
        }
        Collections.sort(out);
        return out;
    }

    public synchronized BotRuntimeState nearestRivalFor(String botId, double maxDist) {
        return nearestHostileTargetFor(botId, maxDist, System.currentTimeMillis());
    }

    public synchronized BotRuntimeState eggCarrierState() {
        return eggStatus == EggStatus.CARRIED ? bots.get(eggHolderBot) : null;
    }

    private void pushTicker(long nowMs, String kind, String faction, String text) {
        ticker.add(0, new TickerEvent(nowMs, kind, faction, text));
        while (ticker.size() > 24) {
            ticker.remove(ticker.size() - 1);
        }
    }

    public static String rivalOf(String faction) {
        if ("crimson".equalsIgnoreCase(faction)) return "cobalt";
        if ("cobalt".equalsIgnoreCase(faction)) return "crimson";
        return null;
    }

    public static String dimTag(char dim) {
        return switch (dim) {
            case 'n' -> "NET";
            case 'e' -> "END";
            default -> "OW";
        };
    }

    public static int factionRgb(String faction) {
        if ("crimson".equalsIgnoreCase(faction)) return 0xE53935;
        if ("cobalt".equalsIgnoreCase(faction)) return 0x2979FF;
        return 0xFFB300;
    }

    /** Serializes live Race, Strategy, Manhunt, Dragon Egg, Milestones, Ticker, and Neutral Guild state to JSON. */
    public synchronized String toCompetitionTelemetryJson() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"running\":").append(running);
        sb.append(",\"matchCompleted\":").append(matchCompleted);
        sb.append(",\"winner\":\"").append(esc(winnerFaction)).append('"');
        sb.append(",\"winReason\":\"").append(esc(winReason)).append('"');
        sb.append(",\"elapsedSec\":").append((System.currentTimeMillis() - startedAtMs) / 1000L);
        sb.append(",\"manifestTotal\":").append(crimsonBoard.totalManifestItems());
        sb.append(",\"dragonEggWeight\":").append(crimsonBoard.dragonEggWeight());

        // Dragon Egg state
        sb.append(",\"dragonEgg\":{");
        sb.append("\"status\":\"").append(eggStatus.name()).append('"');
        sb.append(",\"holder\":\"").append(esc(eggHolderBot)).append('"');
        sb.append(",\"securedBy\":\"").append(esc(eggSecuredFaction)).append('"');
        sb.append(",\"dim\":\"").append(eggDim).append('"');
        sb.append(",\"pos\":[").append(eggX).append(',').append(eggY).append(',').append(eggZ).append(']');
        sb.append('}');

        // Teams: Crimson, Cobalt, & Architects' Guild (all 3 compete!)
        sb.append(",\"crimson\":");
        appendTeamJson(sb, "crimson", crimsonBoard, crimsonStrategist, crimsonMilestones, crimsonKills, crimsonDeaths);
        sb.append(",\"cobalt\":");
        appendTeamJson(sb, "cobalt", cobaltBoard, cobaltStrategist, cobaltMilestones, cobaltKills, cobaltDeaths);

        // Architects' Guild (competing faction + Citadel builders + diplomats)
        sb.append(",\"guild\":{");
        boolean guildEgg = eggStatus == EggStatus.SECURED && "guild".equalsIgnoreCase(eggSecuredFaction);
        sb.append("\"bots\":").append(teamBotIds("guild").size());
        sb.append(",\"score\":").append(weightedScore("guild"));
        sb.append(",\"uniqueItems\":").append(guildBoard.uniqueCount());
        sb.append(",\"lockoutPoints\":").append(lockouts.bonusPointsFor("guild"));
        sb.append(",\"lockoutCount\":").append(lockouts.claimCountFor("guild"));
        sb.append(",\"kills\":").append(guildKills);
        sb.append(",\"deaths\":").append(guildDeaths);
        sb.append(",\"strategy\":\"").append(esc(guildStrategist.currentPosture().label())).append('"');
        sb.append(",\"completed\":").append(guildPlanner.completedCount());
        sb.append(",\"total\":").append(guildPlanner.structures().size());
        sb.append(",\"sanctuaryHalfExtent\":").append(ArchitectsGuildPlanner.SANCTUARY_HALF_EXTENT);
        sb.append(",\"structures\":[");
        boolean firstS = true;
        for (ArchitectsGuildPlanner.GuildStructure s : guildPlanner.structures()) {
            if (!firstS) sb.append(',');
            firstS = false;
            sb.append("{\"id\":\"").append(esc(s.id)).append('"')
              .append(",\"title\":\"").append(esc(s.title)).append('"')
              .append(",\"placed\":").append(s.placedCount)
              .append(",\"total\":").append(s.cells.size())
              .append(",\"completed\":").append(s.completed)
              .append(",\"box\":[").append(s.minX).append(',').append(s.minY).append(',').append(s.minZ)
              .append(',').append(s.maxX).append(',').append(s.maxY).append(',').append(s.maxZ).append("]}");
        }
        sb.append("]}");

        // Diplomacy, Bartering Currency, Lockouts, Active Trades & Mediations
        long nowMs = System.currentTimeMillis();
        sb.append(",\"diplomacy\":{");
        sb.append("\"currency\":\"").append(esc(DiplomacyAndTradeEngine.CURRENCY_NAME)).append('"');
        sb.append(",\"completedTrades\":").append(diplomacy.completedTrades());
        sb.append(",\"mediatedTruces\":").append(diplomacy.mediatedTruces());
        sb.append(",\"lockoutTotal\":").append(lockouts.totalClaimed());
        sb.append(",\"pairs\":[");
        String[][] dipPairs = {{"crimson", "cobalt"}, {"crimson", "guild"}, {"cobalt", "guild"}};
        for (int i = 0; i < dipPairs.length; i++) {
            if (i > 0) sb.append(',');
            String a = dipPairs[i][0], b = dipPairs[i][1];
            sb.append("{\"a\":\"").append(a).append("\",\"b\":\"").append(b).append('"')
              .append(",\"score\":").append(diplomacy.factionRelation(a, b))
              .append(",\"stance\":\"").append(diplomacy.stanceBetween(a, b, nowMs).label()).append('"')
              .append(",\"mediator\":\"").append(esc(diplomacy.truceMediatorFor(a, b, nowMs))).append("\"}");
        }
        sb.append("],\"activeTrades\":[");
        boolean firstTr = true;
        for (DiplomacyAndTradeEngine.TradeSession tr : diplomacy.activeTradesSnapshot()) {
            if (!firstTr) sb.append(',');
            firstTr = false;
            sb.append("{\"id\":\"").append(esc(tr.id)).append('"')
              .append(",\"botA\":\"").append(esc(tr.botA)).append('"')
              .append(",\"botB\":\"").append(esc(tr.botB)).append('"')
              .append(",\"offerA\":\"").append(esc(tr.offerAItem)).append('"')
              .append(",\"offerB\":\"").append(esc(tr.offerBItem)).append('"')
              .append(",\"valueG\":").append(tr.valueG)
              .append(",\"state\":\"").append(tr.state.name()).append("\"}");
        }
        sb.append("],\"activeMediations\":[");
        boolean firstMed = true;
        for (DiplomacyAndTradeEngine.MediationSession m : diplomacy.activeMediationsSnapshot()) {
            if (!firstMed) sb.append(',');
            firstMed = false;
            sb.append("{\"mediatorBot\":\"").append(esc(m.mediatorBot)).append('"')
              .append(",\"mediatorFaction\":\"").append(esc(m.mediatorFaction)).append('"')
              .append(",\"factionA\":\"").append(esc(m.factionA)).append('"')
              .append(",\"factionB\":\"").append(esc(m.factionB)).append('"')
              .append(",\"accepted\":").append(m.accepted).append('}');
        }
        sb.append("]}");

        // Bots with faction color, role badge, dimension badge
        sb.append(",\"bots\":[");
        boolean firstB = true;
        for (BotRuntimeState b : bots.values()) {
            if (!firstB) sb.append(',');
            firstB = false;
            sb.append("{\"id\":\"").append(esc(b.botId)).append('"')
              .append(",\"faction\":\"").append(esc(b.faction)).append('"')
              .append(",\"color\":").append(factionRgb(b.faction))
              .append(",\"role\":\"").append(esc(b.roleLabel)).append('"')
              .append(",\"badge\":\"").append(esc(b.roleBadge)).append('"')
              .append(",\"dim\":\"").append(b.dimension).append('"')
              .append(",\"dimTag\":\"").append(dimTag(b.dimension)).append('"')
              .append(",\"pvp\":").append(b.pvpActive)
              .append(",\"hasEgg\":").append(b.hasDragonEgg)
              .append(",\"task\":\"").append(esc(b.taskSummary)).append("\"}");
        }
        sb.append(']');

        // Live Ticker
        sb.append(",\"ticker\":[");
        boolean firstT = true;
        for (int i = 0; i < Math.min(14, ticker.size()); i++) {
            TickerEvent ev = ticker.get(i);
            if (!firstT) sb.append(',');
            firstT = false;
            sb.append("{\"kind\":\"").append(esc(ev.kind())).append('"')
              .append(",\"faction\":\"").append(esc(ev.faction())).append('"')
              .append(",\"text\":\"").append(esc(ev.text())).append("\"}");
        }
        sb.append("]}");
        return sb.toString();
    }

    /** Also emits a CityTelemetryFeed-compatible payload so CityIsoCanvas renders faction-colored 3D bots & structures! */
    public synchronized String toCityOverlayTelemetryJson() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"running\":").append(running)
          .append(",\"origin\":[0,").append(crimsonBase.baseY()).append(",0]")
          .append(",\"backroomsY\":").append(crimsonBase.baseY() - 14)
          .append(",\"palette\":\"citadel\",\"ring\":1")
          .append(",\"targetBots\":").append(Math.max(22, bots.size()))
          .append(",\"surfaceCompleted\":").append(guildPlanner.completedCount())
          .append(",\"surfaceTotal\":").append(guildPlanner.structures().size() + 2)
          .append(",\"backroomsCompleted\":0,\"backroomsTotal\":0,\"activeLeases\":")
          .append(crimsonBoard.activeLeaseCount() + cobaltBoard.activeLeaseCount())
          .append(",\"failovers\":0,\"roles\":{},\"warehouse\":{}");

        sb.append(",\"bots\":[");
        boolean firstB = true;
        for (BotRuntimeState b : bots.values()) {
            if (!firstB) sb.append(',');
            firstB = false;
            String badge = "[" + dimTag(b.dimension) + "] " + (b.roleBadge.isEmpty() ? "?" : b.roleBadge);
            sb.append("{\"id\":\"").append(esc(b.botId)).append('"')
              .append(",\"role\":\"").append(esc(b.faction.toUpperCase(Locale.ROOT) + " " + b.roleLabel)).append('"')
              .append(",\"badge\":\"").append(esc(badge)).append('"')
              .append(",\"color\":").append(factionRgb(b.faction))
              .append(",\"task\":\"").append(esc(b.taskSummary)).append('"')
              .append(",\"lease\":\"").append(esc(b.claimedItem)).append("\"}");
        }
        sb.append("],\"buildings\":[");
        boolean firstS = true;
        for (ArchitectsGuildPlanner.GuildStructure s : guildPlanner.structures()) {
            if (!firstS) sb.append(',');
            firstS = false;
            sb.append("{\"id\":\"").append(esc(s.id)).append('"')
              .append(",\"kind\":\"").append(esc(s.title)).append('"')
              .append(",\"ring\":0,\"stage\":\"").append(s.completed ? "OPERATIONAL" : "FRAMING").append('"')
              .append(",\"box\":[").append(s.minX).append(',').append(s.minY).append(',').append(s.minZ)
              .append(',').append(s.maxX).append(',').append(s.maxY).append(',').append(s.maxZ).append(']')
              .append(",\"placed\":").append(s.placedCount)
              .append(",\"total\":").append(s.cells.size()).append('}');
        }
        // Include Crimson & Cobalt Vault bases in the 3D wireframe overlay
        for (FactionBasePlanner.BaseSpec base : List.of(crimsonBase, cobaltBase)) {
            if (!firstS) sb.append(',');
            firstS = false;
            sb.append("{\"id\":\"").append(base.faction()).append("_vault\"")
              .append(",\"kind\":\"").append(base.faction().toUpperCase(Locale.ROOT)).append(" Base & Pedestal\"")
              .append(",\"ring\":1,\"stage\":\"OPERATIONAL\"")
              .append(",\"box\":[").append(base.baseX() - 4).append(',').append(base.baseY()).append(',').append(base.baseZ() - 4)
              .append(',').append(base.baseX() + 4).append(',').append(base.baseY() + 4).append(',').append(base.baseZ() + 4).append(']')
              .append(",\"placed\":").append(base.cells().size())
              .append(",\"total\":").append(base.cells().size()).append('}');
        }
        sb.append("],\"backroomsTiles\":[]}");
        return sb.toString();
    }

    private void appendTeamJson(StringBuilder sb, String faction, TeamChecklistBoard board,
                                TeamStrategist strat, TeamMilestones ms, int kills, int deaths) {
        boolean eggSec = eggStatus == EggStatus.SECURED && faction.equalsIgnoreCase(eggSecuredFaction);
        sb.append('{');
        sb.append("\"score\":").append(board.weightedScore(eggSec) + lockouts.bonusPointsFor(faction));
        sb.append(",\"uniqueItems\":").append(board.uniqueCount());
        sb.append(",\"lockoutPoints\":").append(lockouts.bonusPointsFor(faction));
        sb.append(",\"lockoutCount\":").append(lockouts.claimCountFor(faction));
        sb.append(",\"kills\":").append(kills);
        sb.append(",\"deaths\":").append(deaths);
        sb.append(",\"strategy\":\"").append(esc(strat.currentPosture().label())).append('"');
        sb.append(",\"archetype\":\"").append(esc(strat.temperament().archetype())).append('"');
        sb.append(",\"roleSplit\":\"").append(esc(strat.roleSplitSummary())).append('"');
        sb.append(",\"pivots\":").append(strat.pivotCount());
        sb.append(",\"lastPivotReason\":\"").append(esc(strat.lastPivotReason())).append('"');
        sb.append(",\"milestones\":{");
        sb.append("\"nether\":").append(ms.nether)
          .append(",\"stronghold\":").append(ms.stronghold)
          .append(",\"dragonSlain\":").append(ms.dragonSlain)
          .append(",\"eggCaptured\":").append(ms.eggCaptured)
          .append(",\"elytraLooted\":").append(ms.elytraLooted);
        sb.append("}}");
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
    }
}

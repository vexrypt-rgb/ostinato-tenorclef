package adris.altoclef.competition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Pure-JDK Per-Bot &amp; Inter-Faction Diplomacy, Vanilla Bartering/Currency, Conflict Escalation,
 * and Third-Party Mediation engine for the 3-Faction Survival Competition.
 *
 * <p><b>All 3 factions ({@code crimson}, {@code cobalt}, {@code guild}) start FRIENDLY (+35).</b>
 * Relationships evolve organically from real survival interactions:
 * <ul>
 *   <li><b>Vanilla Ingot &amp; Emerald Standard ("G" gold-equivalent):</b>
 *       {@code copper_ingot = 1G}, {@code iron_ingot = 3G}, {@code gold_ingot = 6G},
 *       {@code emerald = 10G}, {@code diamond = 25G} — plus direct unique-for-unique item bartering!</li>
 *   <li><b>Organic Conflict Raising:</b> territorial encroachment, advancement lockout snipes,
 *       Dragon Egg contestation, trade betrayals/scams, combat harm, and score-gap envy.</li>
 *   <li><b>Third-Party Mediation:</b> whenever two factions enter RIVALRY/HOSTILE (&lt;= -20) while
 *       the third faction remains FRIENDLY (&gt;= +10) with both, an envoy from the third faction
 *       brokers a Peace Treaty / Truce (or conflict escalates to War if rejected).</li>
 * </ul>
 */
public final class DiplomacyAndTradeEngine {

    public static final int INITIAL_FACTION_RELATION = 35;
    public static final int INITIAL_BOT_RELATION = 35;
    public static final int TEAMMATE_RELATION = 80;
    public static final int HOSTILE_THRESHOLD = -50;
    public static final int RIVALRY_THRESHOLD = -15;
    public static final int FRIENDLY_THRESHOLD = 15;
    public static final int ALLIED_THRESHOLD = 60;
    public static final long TRUCE_DURATION_MS = 180_000L;
    public static final long TRADE_TIMEOUT_MS = 65_000L;
    public static final long MEDIATION_COOLDOWN_MS = 90_000L;

    public static final String CURRENCY_NAME = "Ingot/Emerald Standard (Cu=1G Fe=3G Au=6G Em=10G Di=25G)";

    public enum Stance {
        ALLIED("Allied"),
        FRIENDLY("Friendly"),
        TENSE("Tense"),
        RIVALRY("Rivalry"),
        HOSTILE("War"),
        TRUCE("Truce");

        private final String label;
        Stance(String label) { this.label = label; }
        public String label() { return label; }
    }

    public enum TradeState { APPROACHING, EXCHANGING, COMPLETED, SCAMMED, EXPIRED }

    public static final class TradeSession {
        public final String id;
        public final String botA;
        public final String factionA;
        public final String botB;
        public final String factionB;
        public final String offerAItem; // item botA gives to botB
        public final int offerACount;
        public final String offerBItem; // item botB gives to botA
        public final int offerBCount;
        public final int valueG;
        public final int meetX, meetY, meetZ;
        public final long createdAtMs;
        public volatile TradeState state = TradeState.APPROACHING;
        public volatile boolean droppedA;
        public volatile boolean droppedB;
        public volatile long firstDropAtMs;

        public TradeSession(String id, String botA, String factionA, String botB, String factionB,
                            String offerAItem, int offerACount, String offerBItem, int offerBCount,
                            int valueG, int meetX, int meetY, int meetZ, long createdAtMs) {
            this.id = id;
            this.botA = botA;
            this.factionA = factionA;
            this.botB = botB;
            this.factionB = factionB;
            this.offerAItem = offerAItem;
            this.offerACount = offerACount;
            this.offerBItem = offerBItem;
            this.offerBCount = offerBCount;
            this.valueG = valueG;
            this.meetX = meetX;
            this.meetY = meetY;
            this.meetZ = meetZ;
            this.createdAtMs = createdAtMs;
        }

        public boolean involves(String botId) {
            return botA.equalsIgnoreCase(botId) || botB.equalsIgnoreCase(botId);
        }

        public String partnerOf(String botId) {
            return botA.equalsIgnoreCase(botId) ? botB : botA;
        }

        public String itemOfferedBy(String botId) {
            return botA.equalsIgnoreCase(botId) ? offerAItem : offerBItem;
        }

        public String itemExpectedBy(String botId) {
            return botA.equalsIgnoreCase(botId) ? offerBItem : offerAItem;
        }
    }

    public static final class MediationSession {
        public final String id;
        public final String mediatorBot;
        public final String mediatorFaction;
        public final String factionA;
        public final String factionB;
        public final int summitX, summitY, summitZ;
        public final long startedAtMs;
        public volatile boolean resolved;
        public volatile boolean accepted;

        public MediationSession(String id, String mediatorBot, String mediatorFaction,
                                String factionA, String factionB,
                                int summitX, int summitY, int summitZ, long startedAtMs) {
            this.id = id;
            this.mediatorBot = mediatorBot;
            this.mediatorFaction = mediatorFaction;
            this.factionA = factionA;
            this.factionB = factionB;
            this.summitX = summitX;
            this.summitY = summitY;
            this.summitZ = summitZ;
            this.startedAtMs = startedAtMs;
        }
    }

    public record DiplomaticEvent(long timeMs, String kind, String faction, String text) {}

    private static final List<String> ALL_FACTIONS = List.of("crimson", "cobalt", "guild");

    private final Random rng;
    private final Map<String, Integer> factionRelations = new LinkedHashMap<>();
    private final Map<String, Integer> botRelations = new LinkedHashMap<>();
    private final Map<String, Long> truceUntilMs = new LinkedHashMap<>();
    private final Map<String, String> truceMediator = new LinkedHashMap<>();
    private final Map<String, Long> mediationCooldownUntilMs = new LinkedHashMap<>();
    private final Map<String, Long> encroachmentCooldownMs = new LinkedHashMap<>();
    private final Map<String, Long> botTradeCooldownUntilMs = new LinkedHashMap<>();
    private final Map<String, Long> pairTradeCooldownUntilMs = new LinkedHashMap<>();
    private final List<TradeSession> activeTrades = new ArrayList<>();
    private final List<MediationSession> activeMediations = new ArrayList<>();
    private final List<DiplomaticEvent> pendingEvents = new ArrayList<>();
    private int tradeSeq = 1;
    private int mediationSeq = 1;
    private int completedTrades = 0;
    private int mediatedTruces = 0;
    private int activeConflicts = 0;

    public DiplomacyAndTradeEngine(long seed) {
        this.rng = new Random(seed ^ 0xD1910A5L);
        setFactionRelation("crimson", "cobalt", INITIAL_FACTION_RELATION);
        setFactionRelation("crimson", "guild", INITIAL_FACTION_RELATION + 10);
        setFactionRelation("cobalt", "guild", INITIAL_FACTION_RELATION + 10);
    }

    // ---- Currency Valuation ("G" Gold-Equivalent Vanilla Standard) ----

    public static int currencyValueG(String itemId) {
        if (itemId == null) return 0;
        return switch (itemId.toLowerCase(Locale.ROOT)) {
            case "copper_ingot" -> 1;
            case "iron_ingot" -> 3;
            case "gold_ingot" -> 6;
            case "emerald" -> 10;
            case "diamond" -> 25;
            default -> 0;
        };
    }

    public static boolean isCurrencyItem(String itemId) {
        return currencyValueG(itemId) > 0;
    }

    /** Fair barter value in Gold-Equivalents (G) for any tradeable vanilla survival item. */
    public static int itemTradeValueG(String itemId) {
        if (itemId == null || itemId.isBlank()) return 1;
        String id = itemId.toLowerCase(Locale.ROOT);
        int cur = currencyValueG(id);
        if (cur > 0) return cur;
        if (id.contains("netherite") || id.equals("elytra") || id.equals("dragon_head")) return 40;
        if (id.contains("diamond") || id.equals("shulker_shell") || id.equals("blaze_rod") || id.equals("ender_eye")) return 12;
        if (id.contains("ender_pearl") || id.contains("obsidian") || id.contains("ghast") || id.contains("gold_")) return 6;
        if (id.contains("iron_") || id.equals("shield") || id.equals("bucket") || id.equals("flint_and_steel")) return 3;
        if (id.contains("copper_") || id.contains("redstone") || id.contains("lapis") || id.contains("coal") || id.contains("cooked_")) return 2;
        return 1;
    }

    // ---- Relationships & Stances ----

    public static String pairKey(String a, String b) {
        String na = a == null ? "" : a.trim().toLowerCase(Locale.ROOT);
        String nb = b == null ? "" : b.trim().toLowerCase(Locale.ROOT);
        return na.compareTo(nb) <= 0 ? (na + "|" + nb) : (nb + "|" + na);
    }

    public synchronized int factionRelation(String fA, String fB) {
        if (fA == null || fB == null) return 0;
        if (fA.equalsIgnoreCase(fB)) return 100;
        return factionRelations.getOrDefault(pairKey(fA, fB), INITIAL_FACTION_RELATION);
    }

    public synchronized void setFactionRelation(String fA, String fB, int value) {
        if (fA == null || fB == null || fA.equalsIgnoreCase(fB)) return;
        factionRelations.put(pairKey(fA, fB), clamp(value, -100, 100));
        recountConflicts();
    }

    public synchronized void adjustFactionRelation(String fA, String fB, int delta) {
        if (fA == null || fB == null || fA.equalsIgnoreCase(fB)) return;
        setFactionRelation(fA, fB, factionRelation(fA, fB) + delta);
    }

    public synchronized int botRelation(String botA, String factionA, String botB, String factionB) {
        if (botA == null || botB == null) return 0;
        if (botA.equalsIgnoreCase(botB)) return 100;
        String key = pairKey(botA, botB);
        Integer exact = botRelations.get(key);
        if (exact != null) return exact;
        if (factionA != null && factionA.equalsIgnoreCase(factionB)) {
            return TEAMMATE_RELATION;
        }
        return factionRelation(factionA, factionB);
    }

    public synchronized void adjustBotRelation(String botA, String factionA, String botB, String factionB, int delta) {
        if (botA == null || botB == null || botA.equalsIgnoreCase(botB)) return;
        int cur = botRelation(botA, factionA, botB, factionB);
        botRelations.put(pairKey(botA, botB), clamp(cur + delta, -100, 100));
    }

    public synchronized boolean isTruceActive(String fA, String fB, long nowMs) {
        if (fA == null || fB == null || fA.equalsIgnoreCase(fB)) return false;
        Long until = truceUntilMs.get(pairKey(fA, fB));
        return until != null && nowMs < until;
    }

    public synchronized String truceMediatorFor(String fA, String fB, long nowMs) {
        if (!isTruceActive(fA, fB, nowMs)) return "";
        return truceMediator.getOrDefault(pairKey(fA, fB), "");
    }

    public synchronized Stance stanceBetween(String fA, String fB, long nowMs) {
        if (fA == null || fB == null || fA.equalsIgnoreCase(fB)) return Stance.ALLIED;
        if (isTruceActive(fA, fB, nowMs)) return Stance.TRUCE;
        int rel = factionRelation(fA, fB);
        if (rel >= ALLIED_THRESHOLD) return Stance.ALLIED;
        if (rel >= FRIENDLY_THRESHOLD) return Stance.FRIENDLY;
        if (rel > RIVALRY_THRESHOLD) return Stance.TENSE;
        if (rel > HOSTILE_THRESHOLD) return Stance.RIVALRY;
        return Stance.HOSTILE;
    }

    /** True only when PvP is diplomatically unlocked between these two bots/factions. */
    public synchronized boolean canAttack(String botA, String factionA, String botB, String factionB,
                                          boolean targetHasEgg, long nowMs) {
        if (factionA == null || factionB == null || factionA.equalsIgnoreCase(factionB)) {
            return false;
        }
        if (isTruceActive(factionA, factionB, nowMs)) {
            return false;
        }
        int fRel = factionRelation(factionA, factionB);
        int bRel = botRelation(botA, factionA, botB, factionB);
        if (targetHasEgg && (fRel <= RIVALRY_THRESHOLD || bRel <= RIVALRY_THRESHOLD)) {
            return true;
        }
        return fRel <= HOSTILE_THRESHOLD || bRel <= HOSTILE_THRESHOLD;
    }

    /** Returns every other faction currently protected from PvP by friendly/tense relations or active truce. */
    public synchronized List<String> nonHostileTeamsFor(String faction, long nowMs) {
        List<String> safe = new ArrayList<>();
        for (String other : ALL_FACTIONS) {
            if (other.equalsIgnoreCase(faction)) continue;
            if (isTruceActive(faction, other, nowMs) || factionRelation(faction, other) > HOSTILE_THRESHOLD) {
                safe.add(other);
            }
        }
        return safe;
    }

    // ---- Organic Conflict Raising Triggers ----

    public synchronized void onTerritoryEncroachment(String intruderBot, String intruderFaction, String ownerFaction, long nowMs) {
        if (intruderFaction == null || ownerFaction == null || intruderFaction.equalsIgnoreCase(ownerFaction)) return;
        String cdKey = intruderBot + "->" + ownerFaction;
        Long until = encroachmentCooldownMs.get(cdKey);
        if (until != null && nowMs < until) return;
        encroachmentCooldownMs.put(cdKey, nowMs + 45_000L);

        Stance before = stanceBetween(intruderFaction, ownerFaction, nowMs);
        adjustFactionRelation(intruderFaction, ownerFaction, -8);
        Stance after = stanceBetween(intruderFaction, ownerFaction, nowMs);
        if (after != before && (after == Stance.TENSE || after == Stance.RIVALRY || after == Stance.HOSTILE)) {
            emit(nowMs, "CONFLICT", ownerFaction,
                    intruderBot + " encroached on " + cap(ownerFaction) + " turf -> " + after.label().toUpperCase(Locale.ROOT)
                            + " (" + factionRelation(intruderFaction, ownerFaction) + ")");
        }
    }

    public synchronized void onAdvancementLockoutSnipe(String claimerFaction, String botId, String advTitle, int bonusPts, long nowMs) {
        int delta = bonusPts >= AdvancementLockoutBoard.CHALLENGE_POINTS ? -14
                : (bonusPts >= AdvancementLockoutBoard.GOAL_POINTS ? -9 : -4);
        for (String other : ALL_FACTIONS) {
            if (other.equalsIgnoreCase(claimerFaction)) continue;
            if (isTruceActive(claimerFaction, other, nowMs)) continue;
            Stance before = stanceBetween(claimerFaction, other, nowMs);
            adjustFactionRelation(claimerFaction, other, delta);
            Stance after = stanceBetween(claimerFaction, other, nowMs);
            if (after != before && (after == Stance.RIVALRY || after == Stance.HOSTILE)) {
                emit(nowMs, "CONFLICT", other,
                        cap(other) + " angered by " + botId + " locking [" + advTitle + "] -> " + after.label().toUpperCase(Locale.ROOT));
            }
        }
    }

    public synchronized void onDragonEggContested(String holderFaction, String holderBot, long nowMs) {
        for (String other : ALL_FACTIONS) {
            if (other.equalsIgnoreCase(holderFaction)) continue;
            if (isTruceActive(holderFaction, other, nowMs)) continue;
            adjustFactionRelation(holderFaction, other, -25);
            emit(nowMs, "CONFLICT", other,
                    "Dragon Egg tension! " + cap(other) + " contests " + holderBot + " (" + factionRelation(holderFaction, other) + ")");
        }
    }

    public synchronized void onScoreLeadFriction(String leaderFaction, String trailingFaction, int gap, long nowMs) {
        if (gap < 18 || isTruceActive(leaderFaction, trailingFaction, nowMs)) return;
        String cdKey = "lead:" + pairKey(leaderFaction, trailingFaction);
        Long until = encroachmentCooldownMs.get(cdKey);
        if (until != null && nowMs < until) return;
        encroachmentCooldownMs.put(cdKey, nowMs + 60_000L);

        Stance before = stanceBetween(leaderFaction, trailingFaction, nowMs);
        adjustFactionRelation(leaderFaction, trailingFaction, -7);
        Stance after = stanceBetween(leaderFaction, trailingFaction, nowMs);
        if (after != before && (after == Stance.TENSE || after == Stance.RIVALRY || after == Stance.HOSTILE)) {
            emit(nowMs, "CONFLICT", trailingFaction,
                    cap(trailingFaction) + " challenges " + cap(leaderFaction) + " lead (+" + gap + " pts) -> " + after.label().toUpperCase(Locale.ROOT));
        }
    }

    public synchronized void onCombatHarm(String attackerBot, String attackerFaction,
                                          String victimBot, String victimFaction, boolean fatal, long nowMs) {
        if (attackerFaction == null || victimFaction == null || attackerFaction.equalsIgnoreCase(victimFaction)) return;
        adjustBotRelation(attackerBot, attackerFaction, victimBot, victimFaction, fatal ? -45 : -25);
        adjustFactionRelation(attackerFaction, victimFaction, fatal ? -20 : -10);
        // Breaking an active truce carries a steep diplomatic penalty
        String pk = pairKey(attackerFaction, victimFaction);
        if (isTruceActive(attackerFaction, victimFaction, nowMs)) {
            truceUntilMs.remove(pk);
            adjustFactionRelation(attackerFaction, victimFaction, -25);
            emit(nowMs, "CONFLICT", victimFaction,
                    attackerBot + " BROKE TRUCE against " + victimBot + "! WAR erupts!");
        }
    }

    // ---- Bartering & Currency Trade Matching ----

    public synchronized TradeSession activeTradeFor(String botId) {
        for (TradeSession ts : activeTrades) {
            if ((ts.state == TradeState.APPROACHING || ts.state == TradeState.EXCHANGING) && ts.involves(botId)) {
                return ts;
            }
        }
        return null;
    }

    public synchronized List<TradeSession> activeTradesSnapshot() {
        List<TradeSession> out = new ArrayList<>();
        for (TradeSession ts : activeTrades) {
            if (ts.state == TradeState.APPROACHING || ts.state == TradeState.EXCHANGING) {
                out.add(ts);
            }
        }
        return out;
    }

    /**
     * Proposes a mutually beneficial physical vanilla barter between two bots of different factions
     * (either direct unique-for-unique item swap or currency purchase using Cu/Fe/Au/Em/Di ingots).
     */
    public synchronized TradeSession tryStartTrade(
            String botA, String factionA, double ax, double ay, double az,
            Map<String, Integer> invA, TeamChecklistBoard boardA,
            String botB, String factionB, double bx, double by, double bz,
            Map<String, Integer> invB, TeamChecklistBoard boardB,
            long nowMs) {
        if (factionA.equalsIgnoreCase(factionB)) return null;
        if (activeTradeFor(botA) != null || activeTradeFor(botB) != null) return null;
        if (nowMs < botTradeCooldownUntilMs.getOrDefault(botA.toLowerCase(Locale.ROOT), 0L)) return null;
        if (nowMs < botTradeCooldownUntilMs.getOrDefault(botB.toLowerCase(Locale.ROOT), 0L)) return null;
        if (nowMs < pairTradeCooldownUntilMs.getOrDefault(pairKey(botA, botB), 0L)) return null;
        if (botRelation(botA, factionA, botB, factionB) < -10) return null;
        if (Math.hypot(ax - bx, az - bz) > 85.0) return null;

        // Find an item botB has spare that factionA still needs
        String wantedByA = findTradeableNeed(invB, boardA, boardB);
        if (wantedByA == null) return null;

        // Case 1: Direct unique-for-unique barter (botA has spare item factionB needs!)
        String wantedByB = findTradeableNeed(invA, boardB, boardA);
        String offerA = null;
        int offerACount = 1;
        int valG = itemTradeValueG(wantedByA);
        if (wantedByB != null) {
            offerA = wantedByB;
            offerACount = 1;
            valG = Math.max(valG, itemTradeValueG(wantedByB));
        } else {
            // Case 2: Currency purchase using vanilla Ingot/Emerald Standard!
            String coin = findBestCurrency(invA, valG);
            if (coin == null) return null;
            offerA = coin;
            offerACount = Math.max(1, (int) Math.ceil((double) valG / currencyValueG(coin)));
        }

        int mx = (int) Math.round((ax + bx) * 0.5);
        int my = (int) Math.round((ay + by) * 0.5);
        int mz = (int) Math.round((az + bz) * 0.5);
        TradeSession session = new TradeSession(
                "T" + (tradeSeq++), botA, factionA, botB, factionB,
                offerA, offerACount, wantedByA, 1, valG, mx, my, mz, nowMs);
        activeTrades.add(session);
        emit(nowMs, "TRADE", factionA,
                botA + " <-> " + botB + ": " + offerACount + "x " + offerA + " for " + wantedByA + " (" + valG + "G)");
        return session;
    }

    private static String findTradeableNeed(Map<String, Integer> sellerInv, TeamChecklistBoard buyerBoard, TeamChecklistBoard sellerBoard) {
        if (sellerInv == null || buyerBoard == null) return null;
        for (Map.Entry<String, Integer> e : sellerInv.entrySet()) {
            String item = e.getKey();
            int cnt = e.getValue();
            if (cnt <= 0 || "dragon_egg".equals(item)) continue;
            // Seller parts with item if they hold >= 2 OR already checked it off for their own team
            boolean sellerCanSpare = cnt >= 2 || (sellerBoard != null && sellerBoard.isCollected(item) && !isEssentialTool(item));
            if (sellerCanSpare && buyerBoard.containsInManifest(item) && !buyerBoard.isCollected(item)) {
                return item;
            }
        }
        return null;
    }

    private static boolean isEssentialTool(String id) {
        return id.endsWith("_pickaxe") || id.endsWith("_sword") || id.endsWith("_axe")
                || id.equals("shield") || id.equals("water_bucket") || id.equals("flint_and_steel") || id.equals("elytra");
    }

    private static String findBestCurrency(Map<String, Integer> inv, int neededG) {
        if (inv == null) return null;
        for (String coin : List.of("copper_ingot", "iron_ingot", "gold_ingot", "emerald", "diamond")) {
            int cnt = inv.getOrDefault(coin, 0);
            if (cnt > 0 && cnt * currencyValueG(coin) >= neededG) {
                return coin;
            }
        }
        return null;
    }

    public synchronized void markTradeDrop(TradeSession ts, String botId, long nowMs) {
        if (ts == null) return;
        if (ts.botA.equalsIgnoreCase(botId)) {
            ts.droppedA = true;
        } else if (ts.botB.equalsIgnoreCase(botId)) {
            ts.droppedB = true;
        }
        if (ts.firstDropAtMs == 0L) {
            ts.firstDropAtMs = nowMs;
        }
        ts.state = TradeState.EXCHANGING;
        if (ts.droppedA && ts.droppedB) {
            ts.state = TradeState.COMPLETED;
            completedTrades++;
            botTradeCooldownUntilMs.put(ts.botA.toLowerCase(Locale.ROOT), nowMs + 25_000L);
            botTradeCooldownUntilMs.put(ts.botB.toLowerCase(Locale.ROOT), nowMs + 25_000L);
            pairTradeCooldownUntilMs.put(pairKey(ts.botA, ts.botB), nowMs + 45_000L);
            adjustBotRelation(ts.botA, ts.factionA, ts.botB, ts.factionB, +12);
            adjustFactionRelation(ts.factionA, ts.factionB, +6);
            emit(nowMs, "TRADE", ts.factionA,
                    "Deal sealed! " + ts.botA + " & " + ts.botB + " traded " + ts.offerAItem + " <-> " + ts.offerBItem + " (+6 trust)");
        }
    }

    public synchronized void tickSessions(long nowMs) {
        for (TradeSession ts : activeTrades) {
            if (ts.state != TradeState.APPROACHING && ts.state != TradeState.EXCHANGING) continue;
            if (ts.firstDropAtMs > 0L && (ts.droppedA ^ ts.droppedB) && (nowMs - ts.firstDropAtMs) > 15_000L) {
                // One side dropped, partner failed to uphold deal -> Trade Grievance!
                ts.state = TradeState.SCAMMED;
                String scammer = ts.droppedA ? ts.botB : ts.botA;
                String scamFaction = ts.droppedA ? ts.factionB : ts.factionA;
                String victim = ts.droppedA ? ts.botA : ts.botB;
                String victimFaction = ts.droppedA ? ts.factionA : ts.factionB;
                adjustBotRelation(scammer, scamFaction, victim, victimFaction, -35);
                adjustFactionRelation(scammer == ts.botA ? ts.factionA : ts.factionB, victimFaction, -18);
                emit(nowMs, "CONFLICT", victimFaction,
                        "Trade dispute! " + scammer + " stiffed " + victim + " on " + ts.offerBItem + " (-18 trust)");
                botTradeCooldownUntilMs.put(ts.botA.toLowerCase(Locale.ROOT), nowMs + 30_000L);
                botTradeCooldownUntilMs.put(ts.botB.toLowerCase(Locale.ROOT), nowMs + 30_000L);
            } else if ((nowMs - ts.createdAtMs) > TRADE_TIMEOUT_MS) {
                ts.state = TradeState.EXPIRED;
                botTradeCooldownUntilMs.put(ts.botA.toLowerCase(Locale.ROOT), nowMs + 20_000L);
                botTradeCooldownUntilMs.put(ts.botB.toLowerCase(Locale.ROOT), nowMs + 20_000L);
            }
        }
        activeTrades.removeIf(t -> t.state != TradeState.APPROACHING && t.state != TradeState.EXCHANGING);
        activeMediations.removeIf(m -> m.resolved && (nowMs - m.startedAtMs) > 25_000L);
    }

    // ---- Third-Party Mediation ----

    public synchronized List<MediationSession> activeMediationsSnapshot() {
        return List.copyOf(activeMediations);
    }

    /**
     * Checks if any two factions are in RIVALRY/HOSTILE (&lt;= -20) while the third faction is FRIENDLY (&gt;= +10)
     * with both, and triggers a Third-Party Mediation Summit brokered by an envoy of the third faction.
     */
    public synchronized MediationSession evaluateThirdPartyMediation(
            Map<String, List<String>> botsByFaction,
            Map<String, Integer> scoresByFaction,
            boolean dragonEggContested,
            int summitX, int summitY, int summitZ,
            long nowMs) {
        String[][] pairs = {{"crimson", "cobalt", "guild"}, {"crimson", "guild", "cobalt"}, {"cobalt", "guild", "crimson"}};
        for (String[] triple : pairs) {
            String fA = triple[0], fB = triple[1], mediator = triple[2];
            if (isTruceActive(fA, fB, nowMs)) continue;
            int abRel = factionRelation(fA, fB);
            if (abRel > -20) continue; // Only mediate genuine Rivalry or War
            int mA = factionRelation(mediator, fA);
            int mB = factionRelation(mediator, fB);
            if (mA < 10 || mB < 10) continue; // Mediator must be trusted by BOTH sides

            String pk = pairKey(fA, fB);
            Long cd = mediationCooldownUntilMs.get(pk);
            if (cd != null && nowMs < cd) continue;
            mediationCooldownUntilMs.put(pk, nowMs + MEDIATION_COOLDOWN_MS);

            List<String> medBots = botsByFaction.getOrDefault(mediator, List.of());
            String envoy = medBots.isEmpty() ? (cap(mediator) + "_1") : medBots.get(rng.nextInt(medBots.size()));

            MediationSession ms = new MediationSession(
                    "M" + (mediationSeq++), envoy, mediator, fA, fB, summitX, summitY, summitZ, nowMs);

            // Acceptance utility: higher mediator trust + non-egg conflict favors peace; war-hot or egg contestation resists
            double trustBonus = ((mA + mB) * 0.5) / 100.0; // ~0.10 .. 0.60
            int scoreDiff = Math.abs(scoresByFaction.getOrDefault(fA, 0) - scoresByFaction.getOrDefault(fB, 0));
            double acceptProb = 0.52 + trustBonus * 0.35 + (scoreDiff > 25 ? 0.08 : 0.0) - (dragonEggContested ? 0.30 : 0.0);
            acceptProb = Math.max(0.15, Math.min(0.88, acceptProb));

            ms.resolved = true;
            if (rng.nextDouble() < acceptProb) {
                ms.accepted = true;
                mediatedTruces++;
                truceUntilMs.put(pk, nowMs + TRUCE_DURATION_MS);
                truceMediator.put(pk, mediator);
                adjustFactionRelation(fA, fB, +40);
                adjustFactionRelation(mediator, fA, +5);
                adjustFactionRelation(mediator, fB, +5);
                emit(nowMs, "MEDIATION", mediator,
                        envoy + " (" + cap(mediator) + ") brokered 3m PEACE TRUCE between " + cap(fA) + " & " + cap(fB) + "!");
            } else {
                ms.accepted = false;
                adjustFactionRelation(fA, fB, -15);
                emit(nowMs, "CONFLICT", fA,
                        envoy + "'s mediation rejected! " + cap(fA) + " vs " + cap(fB) + " escalates (" + factionRelation(fA, fB) + ")");
            }
            activeMediations.add(ms);
            return ms;
        }
        return null;
    }

    public synchronized List<DiplomaticEvent> drainEvents() {
        if (pendingEvents.isEmpty()) return List.of();
        List<DiplomaticEvent> out = List.copyOf(pendingEvents);
        pendingEvents.clear();
        return out;
    }

    public synchronized int completedTrades() { return completedTrades; }
    public synchronized int mediatedTruces() { return mediatedTruces; }
    public synchronized int activeConflictCount() { return activeConflicts; }

    private void recountConflicts() {
        int c = 0;
        if (factionRelation("crimson", "cobalt") <= RIVALRY_THRESHOLD) c++;
        if (factionRelation("crimson", "guild") <= RIVALRY_THRESHOLD) c++;
        if (factionRelation("cobalt", "guild") <= RIVALRY_THRESHOLD) c++;
        this.activeConflicts = c;
    }

    private void emit(long nowMs, String kind, String faction, String text) {
        pendingEvents.add(new DiplomaticEvent(nowMs, kind, faction, text));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String cap(String s) {
        if (s == null || s.isEmpty()) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
    }
}

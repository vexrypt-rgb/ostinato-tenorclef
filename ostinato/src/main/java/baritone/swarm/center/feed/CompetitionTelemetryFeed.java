package baritone.swarm.center.feed;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Pure-JDK snapshot of the live 3-Faction All-Obtainables Competition + Ender Dragon Manhunt telemetry
 * received from {@code HeadlessControlServer} ({@code /center/snapshot -> competition} or {@code /competition/status}).
 */
public record CompetitionTelemetryFeed(
        boolean running,
        boolean matchCompleted,
        String winner,
        String winReason,
        long elapsedSec,
        int manifestTotal,
        int dragonEggWeight,
        double ramUsedMb,
        int tpsX10,
        long seqOverworld,
        long seqNether,
        long seqEnd,
        DragonEggInfo dragonEgg,
        TeamInfo crimson,
        TeamInfo cobalt,
        GuildInfo guild,
        List<BotInfo> bots,
        List<TickerItem> ticker,
        DiplomacyInfo diplomacy) {

    public CompetitionTelemetryFeed(
            boolean running, boolean matchCompleted, String winner, String winReason,
            long elapsedSec, int manifestTotal, int dragonEggWeight,
            double ramUsedMb, int tpsX10, long seqOverworld, long seqNether, long seqEnd,
            DragonEggInfo dragonEgg, TeamInfo crimson, TeamInfo cobalt, GuildInfo guild,
            List<BotInfo> bots, List<TickerItem> ticker) {
        this(running, matchCompleted, winner, winReason, elapsedSec, manifestTotal, dragonEggWeight,
                ramUsedMb, tpsX10, seqOverworld, seqNether, seqEnd, dragonEgg, crimson, cobalt, guild,
                bots, ticker, DiplomacyInfo.EMPTY);
    }

    public CompetitionTelemetryFeed(
            boolean running, long elapsedSec, int manifestTotal, int dragonEggWeight,
            double ramUsedMb, int tpsX10, long seqOverworld, long seqNether, long seqEnd,
            DragonEggInfo dragonEgg, TeamInfo crimson, TeamInfo cobalt, GuildInfo guild,
            List<BotInfo> bots, List<TickerItem> ticker) {
        this(running, false, "", "", elapsedSec, manifestTotal, dragonEggWeight, ramUsedMb, tpsX10,
                seqOverworld, seqNether, seqEnd, dragonEgg, crimson, cobalt, guild, bots, ticker, DiplomacyInfo.EMPTY);
    }

    public record RelationPair(String a, String b, int score, String stance, String mediator) {}
    public record ActiveTrade(String id, String botA, String botB, String offerA, String offerB, int valueG, String state) {}
    public record ActiveMediation(String mediatorBot, String mediatorFaction, String factionA, String factionB, boolean accepted) {}
    public record DiplomacyInfo(
            String currency,
            int completedTrades,
            int mediatedTruces,
            int lockoutTotal,
            List<RelationPair> pairs,
            List<ActiveTrade> activeTrades,
            List<ActiveMediation> activeMediations) {
        public static final DiplomacyInfo EMPTY = new DiplomacyInfo("", 0, 0, 0, List.of(), List.of(), List.of());
    }

    public record DragonEggInfo(String status, String holder, String securedBy, char dim, int x, int y, int z) {
        public static final DragonEggInfo INITIAL = new DragonEggInfo("END_ISLAND", "", "", 'e', 0, 65, 0);

        public String displayText() {
            return switch (status) {
                case "CARRIED" -> "Carried by " + holder + " [" + dimBadge(dim) + "]";
                case "DROPPED" -> "DROPPED @ " + x + "," + y + "," + z + " [" + dimBadge(dim) + "]";
                case "SECURED" -> "SECURED in " + securedBy.toUpperCase() + " Vault!";
                default -> "End Island (0, 65, 0)";
            };
        }
    }

    public record TeamInfo(
            int score,
            int uniqueItems,
            int lockoutPoints,
            int lockoutCount,
            int kills,
            int deaths,
            String strategy,
            String archetype,
            String roleSplit,
            int pivots,
            String lastPivotReason,
            boolean nether,
            boolean stronghold,
            boolean dragonSlain,
            boolean eggCaptured,
            boolean elytraLooted) {
        public TeamInfo(int score, int uniqueItems, int kills, int deaths, String strategy, String archetype,
                        String roleSplit, int pivots, String lastPivotReason,
                        boolean nether, boolean stronghold, boolean dragonSlain, boolean eggCaptured, boolean elytraLooted) {
            this(score, uniqueItems, 0, 0, kills, deaths, strategy, archetype, roleSplit, pivots, lastPivotReason,
                    nether, stronghold, dragonSlain, eggCaptured, elytraLooted);
        }
        public static final TeamInfo EMPTY = new TeamInfo(
                0, 0, 0, 0, 0, 0, "Awaiting start", "", "", 0, "", false, false, false, false, false);
    }

    public record GuildInfo(int bots, int completed, int total, int sanctuaryHalfExtent,
                            int score, int uniqueItems, int lockoutPoints, int lockoutCount) {
        public GuildInfo(int bots, int completed, int total, int sanctuaryHalfExtent) {
            this(bots, completed, total, sanctuaryHalfExtent, 0, 0, 0, 0);
        }
        public static final GuildInfo EMPTY = new GuildInfo(0, 0, 6, 56, 0, 0, 0, 0);
    }

    public record BotInfo(String id, String faction, int colorRgb, String role, String badge,
                          char dim, String dimTag, boolean pvp, boolean hasEgg, String task) {}

    public record TickerItem(String kind, String faction, String text) {}

    public static final CompetitionTelemetryFeed EMPTY = new CompetitionTelemetryFeed(
            false, 0L, 0, 0, 0.0, 200, 0L, 0L, 0L,
            DragonEggInfo.INITIAL, TeamInfo.EMPTY, TeamInfo.EMPTY, GuildInfo.EMPTY, List.of(), List.of());

    public long worldSeqFor(char dim) {
        return switch (dim) {
            case 'n' -> seqNether;
            case 'e' -> seqEnd;
            default -> seqOverworld;
        };
    }

    public BotInfo botInfo(String id) {
        if (id == null) return null;
        for (BotInfo b : bots) {
            if (b.id().equalsIgnoreCase(id)) return b;
        }
        return null;
    }

    public static String dimBadge(char dim) {
        return switch (dim) {
            case 'n' -> "NET";
            case 'e' -> "END";
            default -> "OW";
        };
    }

    @SuppressWarnings("unchecked")
    public static CompetitionTelemetryFeed fromCompetitionObject(Map<String, Object> comp) {
        if (comp == null || comp.isEmpty()) {
            return EMPTY;
        }
        double ramUsed = Json.dbl(comp, "ramUsedMb", 0.0);
        int tpsX10 = Json.i32(comp, "tpsX10", 200);
        long seqO = 0L, seqN = 0L, seqE = 0L;
        Map<String, Object> seqs = Json.obj(comp, "worldSeqByDim");
        if (seqs != null) {
            seqO = Json.num(seqs, "o", 0L);
            seqN = Json.num(seqs, "n", 0L);
            seqE = Json.num(seqs, "e", 0L);
        }

        Map<String, Object> tel = Json.obj(comp, "telemetry");
        if (tel == null || tel.isEmpty()) {
            return new CompetitionTelemetryFeed(false, 0L, 0, 0, ramUsed, tpsX10, seqO, seqN, seqE,
                    DragonEggInfo.INITIAL, TeamInfo.EMPTY, TeamInfo.EMPTY, GuildInfo.EMPTY, List.of(), List.of());
        }

        boolean running = Json.bool(tel, "running", false);
        boolean matchCompleted = Json.bool(tel, "matchCompleted", false);
        String winner = Json.str(tel, "winner", "");
        String winReason = Json.str(tel, "winReason", "");
        long elapsed = Json.num(tel, "elapsedSec", 0L);
        int manifestTotal = Json.i32(tel, "manifestTotal", 0);
        int eggWeight = Json.i32(tel, "dragonEggWeight", 0);

        DragonEggInfo egg = DragonEggInfo.INITIAL;
        Map<String, Object> eggObj = Json.obj(tel, "dragonEgg");
        if (eggObj != null) {
            int ex = 0, ey = 65, ez = 0;
            Object posObj = eggObj.get("pos");
            if (posObj instanceof List<?> l && l.size() >= 3) {
                ex = toInt(l.get(0));
                ey = toInt(l.get(1));
                ez = toInt(l.get(2));
            }
            String dStr = Json.str(eggObj, "dim", "e");
            char d = dStr.isEmpty() ? 'e' : dStr.charAt(0);
            egg = new DragonEggInfo(
                    Json.str(eggObj, "status", "END_ISLAND"),
                    Json.str(eggObj, "holder", ""),
                    Json.str(eggObj, "securedBy", ""),
                    d, ex, ey, ez);
        }

        TeamInfo crimson = parseTeam(Json.obj(tel, "crimson"));
        TeamInfo cobalt = parseTeam(Json.obj(tel, "cobalt"));

        GuildInfo guild = GuildInfo.EMPTY;
        Map<String, Object> gObj = Json.obj(tel, "guild");
        if (gObj != null) {
            guild = new GuildInfo(
                    Json.i32(gObj, "bots", 0),
                    Json.i32(gObj, "completed", 0),
                    Json.i32(gObj, "total", 6),
                    Json.i32(gObj, "sanctuaryHalfExtent", 56),
                    Json.i32(gObj, "score", 0),
                    Json.i32(gObj, "uniqueItems", 0),
                    Json.i32(gObj, "lockoutPoints", 0),
                    Json.i32(gObj, "lockoutCount", 0));
        }

        DiplomacyInfo diplomacy = DiplomacyInfo.EMPTY;
        Map<String, Object> dObj = Json.obj(tel, "diplomacy");
        if (dObj != null) {
            List<RelationPair> pairs = new ArrayList<>();
            for (Map<String, Object> pm : Json.objs(dObj, "pairs")) {
                pairs.add(new RelationPair(
                        Json.str(pm, "a", ""),
                        Json.str(pm, "b", ""),
                        Json.i32(pm, "score", 0),
                        Json.str(pm, "stance", "Friendly"),
                        Json.str(pm, "mediator", "")));
            }
            List<ActiveTrade> trades = new ArrayList<>();
            for (Map<String, Object> tm : Json.objs(dObj, "activeTrades")) {
                trades.add(new ActiveTrade(
                        Json.str(tm, "id", ""),
                        Json.str(tm, "botA", ""),
                        Json.str(tm, "botB", ""),
                        Json.str(tm, "offerA", ""),
                        Json.str(tm, "offerB", ""),
                        Json.i32(tm, "valueG", 1),
                        Json.str(tm, "state", "")));
            }
            List<ActiveMediation> meds = new ArrayList<>();
            for (Map<String, Object> mm : Json.objs(dObj, "activeMediations")) {
                meds.add(new ActiveMediation(
                        Json.str(mm, "mediatorBot", ""),
                        Json.str(mm, "mediatorFaction", ""),
                        Json.str(mm, "factionA", ""),
                        Json.str(mm, "factionB", ""),
                        Json.bool(mm, "accepted", false)));
            }
            diplomacy = new DiplomacyInfo(
                    Json.str(dObj, "currency", ""),
                    Json.i32(dObj, "completedTrades", 0),
                    Json.i32(dObj, "mediatedTruces", 0),
                    Json.i32(dObj, "lockoutTotal", 0),
                    List.copyOf(pairs),
                    List.copyOf(trades),
                    List.copyOf(meds));
        }

        List<BotInfo> bots = new ArrayList<>();
        for (Map<String, Object> bm : Json.objs(tel, "bots")) {
            String dStr = Json.str(bm, "dim", "o");
            char d = dStr.isEmpty() ? 'o' : dStr.charAt(0);
            bots.add(new BotInfo(
                    Json.str(bm, "id", ""),
                    Json.str(bm, "faction", ""),
                    Json.i32(bm, "color", 0x4EA1F3),
                    Json.str(bm, "role", ""),
                    Json.str(bm, "badge", "?"),
                    d,
                    Json.str(bm, "dimTag", dimBadge(d)),
                    Json.bool(bm, "pvp", false),
                    Json.bool(bm, "hasEgg", false),
                    Json.str(bm, "task", "")));
        }

        List<TickerItem> ticker = new ArrayList<>();
        for (Map<String, Object> tm : Json.objs(tel, "ticker")) {
            ticker.add(new TickerItem(
                    Json.str(tm, "kind", ""),
                    Json.str(tm, "faction", ""),
                    Json.str(tm, "text", "")));
        }

        return new CompetitionTelemetryFeed(running, matchCompleted, winner, winReason, elapsed, manifestTotal, eggWeight, ramUsed, tpsX10,
                seqO, seqN, seqE, egg, crimson, cobalt, guild, List.copyOf(bots), List.copyOf(ticker), diplomacy);
    }

    private static TeamInfo parseTeam(Map<String, Object> m) {
        if (m == null) return TeamInfo.EMPTY;
        Map<String, Object> ms = Json.obj(m, "milestones");
        return new TeamInfo(
                Json.i32(m, "score", 0),
                Json.i32(m, "uniqueItems", 0),
                Json.i32(m, "lockoutPoints", 0),
                Json.i32(m, "lockoutCount", 0),
                Json.i32(m, "kills", 0),
                Json.i32(m, "deaths", 0),
                Json.str(m, "strategy", ""),
                Json.str(m, "archetype", ""),
                Json.str(m, "roleSplit", ""),
                Json.i32(m, "pivots", 0),
                Json.str(m, "lastPivotReason", ""),
                ms != null && Json.bool(ms, "nether", false),
                ms != null && Json.bool(ms, "stronghold", false),
                ms != null && Json.bool(ms, "dragonSlain", false),
                ms != null && Json.bool(ms, "eggCaptured", false),
                ms != null && Json.bool(ms, "elytraLooted", false));
    }

    private static int toInt(Object v) {
        return v instanceof Number n ? n.intValue() : 0;
    }
}

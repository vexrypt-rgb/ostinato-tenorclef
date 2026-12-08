package baritone.swarm.center.feed;

import baritone.swarm.center.channel.HeadlessEndpoint;
import baritone.swarm.center.channel.HostInfo;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * Ostinato: {@link SwarmSource} that discovers and streams live telemetry from one or more
 * {@code HeadlessControlServer} endpoints via WebSocket {@code /ws} ({@code subscribe}) with HTTP
 * {@code GET /center/snapshot} fallback. Pure JDK; closing it leaves headless bots running.
 */
public final class HeadlessControlSource implements SwarmSource, AutoCloseable {

    private static final long HTTP_FALLBACK_POLL_MS = 450L;
    private static final long RECONNECT_BACKOFF_MS = 3_000L;

    private final List<HeadlessEndpoint> endpoints;
    private final LongSupplier clock;
    private final HttpClient http;
    private final Alerts.Stuck stuck = new Alerts.Stuck();
    private final Map<HeadlessEndpoint, EndpointState> states = new LinkedHashMap<>();
    private final ConcurrentHashMap<String, HeadlessEndpoint> botOwners = new ConcurrentHashMap<>();
    private final CityVoxelWorld cityWorld = new CityVoxelWorld();
    private final CityVoxelWorld netherWorld = new CityVoxelWorld();
    private final CityVoxelWorld endWorld = new CityVoxelWorld();
    private volatile char activeDimension = 'o';
    private volatile CityTelemetryFeed cityTelemetry = CityTelemetryFeed.EMPTY;
    private volatile CompetitionTelemetryFeed competitionTelemetry = CompetitionTelemetryFeed.EMPTY;
    private volatile AcademyTelemetryFeed academyTelemetry = AcademyTelemetryFeed.EMPTY;
    private volatile BenchmarkFeed benchmark = BenchmarkFeed.EMPTY;
    private volatile boolean worldInitialized = false;
    private volatile boolean netherInitialized = false;
    private volatile boolean endInitialized = false;
    private final AtomicBoolean worldFetchInFlight = new AtomicBoolean(false);
    private volatile long nextWorldRetryMs = 0L;
    private volatile int camFocusX = 0;
    private volatile int camFocusY = 66;
    private volatile int camFocusZ = 0;
    private volatile boolean cameraRegionDirty = false;
    private volatile long lastRegionMergeAtMs = 0L;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private static final class EndpointState {
        volatile String lastSnapshotJson;
        volatile long lastReceivedAtMs;
        volatile String lastError;
        volatile WebSocket ws;
        volatile boolean connecting;
        volatile long nextConnectAttemptMs;
        final StringBuilder frameBuf = new StringBuilder();
    }

    public HeadlessControlSource(List<HeadlessEndpoint> endpoints, LongSupplier clock) {
        this.endpoints = endpoints == null ? List.of() : List.copyOf(endpoints);
        this.clock = clock == null ? System::currentTimeMillis : clock;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(1500)).build();
        for (HeadlessEndpoint ep : this.endpoints) {
            states.put(ep, new EndpointState());
        }
    }

    public List<HeadlessEndpoint> endpoints() {
        return endpoints;
    }

    public HeadlessEndpoint endpointForBot(String botName) {
        if (botName == null || botName.isBlank()) {
            return null;
        }
        return botOwners.get(botName.trim().toLowerCase(Locale.ROOT));
    }

    public CityVoxelWorld cityWorld() {
        return cityWorldFor(activeDimension);
    }

    public CityVoxelWorld cityWorldFor(char dim) {
        return switch (dim) {
            case 'n' -> netherWorld;
            case 'e' -> endWorld;
            default -> cityWorld;
        };
    }

    public char activeDimension() {
        return activeDimension;
    }

    public void setActiveDimension(char dim) {
        char next = (dim == 'n' || dim == 'e') ? dim : 'o';
        if (this.activeDimension != next) {
            this.activeDimension = next;
            this.cameraRegionDirty = true;
        }
    }

    /** Updates the live camera focus so chunks stream around wherever the user pans or follows a bot. */
    public void setCameraFocus(int worldX, int worldY, int worldZ) {
        int dx = worldX - this.camFocusX;
        int dy = worldY - this.camFocusY;
        int dz = worldZ - this.camFocusZ;
        if (dx * dx + dz * dz >= 24 * 24 || Math.abs(dy) >= 24) {
            this.camFocusX = worldX;
            this.camFocusY = worldY;
            this.camFocusZ = worldZ;
            this.cameraRegionDirty = true;
        }
    }

    public CityTelemetryFeed cityTelemetry() {
        return cityTelemetry;
    }

    public CompetitionTelemetryFeed competitionTelemetry() {
        return competitionTelemetry;
    }

    /** Ostinato: the combat academy as the last snapshot reported it ({@link AcademyTelemetryFeed#EMPTY}: none has run). */
    public AcademyTelemetryFeed academyTelemetry() {
        return academyTelemetry;
    }

    /**
     * Ostinato: starts a combat academy plan ({@code POST /academy/start}) on the primary endpoint; {@code onReply} gets
     * the server's answer (the academy's status, or its error), off the Swing thread.
     */
    public void startAcademy(String planJson, java.util.function.Consumer<String> onReply) {
        postAcademy("/academy/start", planJson, onReply);
    }

    /** Ostinato: the machine benchmark as the last snapshot reported it ({@link BenchmarkFeed#EMPTY}: none has run). */
    public BenchmarkFeed benchmark() {
        return benchmark;
    }

    /** Ostinato: starts the machine benchmark ({@code POST /benchmark/start}) with its settings as JSON. */
    public void startBenchmark(String settingsJson, java.util.function.Consumer<String> onReply) {
        postAcademy("/benchmark/start", settingsJson, onReply);
    }

    /** Ostinato: stops the machine benchmark ({@code POST /benchmark/stop}); the steps measured so far still answer. */
    public void stopBenchmark(java.util.function.Consumer<String> onReply) {
        postAcademy("/benchmark/stop", "{}", onReply);
    }

    /** Ostinato: stops the academy ({@code POST /academy/stop}); {@code abort} ends the running matches at once. */
    public void stopAcademy(boolean abort, java.util.function.Consumer<String> onReply) {
        postAcademy("/academy/stop", "{\"abort\":" + abort + "}", onReply);
    }

    private void postAcademy(String path, String body, java.util.function.Consumer<String> onReply) {
        if (endpoints.isEmpty() || closed.get()) {
            if (onReply != null) onReply.accept("{\"error\":\"no headless endpoint\"}");
            return;
        }
        HttpRequest req = HttpRequest.newBuilder(endpoints.get(0).httpUri(path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((resp, err) -> {
            if (onReply == null) return;
            if (err != null) onReply.accept("{\"error\":" + Json.write(String.valueOf(err.getMessage())) + "}");
            else onReply.accept(resp.body());
        });
    }

    /** Sends an asynchronous live fleet scale request ({@code POST /bots/scale}) to the primary headless endpoint. */
    public void scaleFleet(int targetBots) {
        if (endpoints.isEmpty() || closed.get()) {
            return;
        }
        HeadlessEndpoint ep = endpoints.get(0);
        int clamped = Math.max(1, Math.min(100, targetBots));
        String body = "{\"target\":" + clamped + ",\"staggerMs\":150}";
        HttpRequest req = HttpRequest.newBuilder(ep.httpUri("/bots/scale"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        http.sendAsync(req, HttpResponse.BodyHandlers.ofString());
    }

    @Override
    public SwarmView snapshot() {
        return collectSnapshot(false);
    }

    /** Forces an immediate HTTP refresh across endpoints before building the snapshot. */
    public SwarmView refreshNow() {
        return collectSnapshot(true);
    }

    private SwarmView collectSnapshot(boolean forceHttp) {
        long now = clock.getAsLong();
        List<String> problems = new ArrayList<>();
        Map<String, SwarmView.BotState> mergedBots = new LinkedHashMap<>();
        CatalogFeed catalog = null;
        HostInfo host = null;
        CoordinatorFeed coordinator = null;
        List<CoordinatorFeed.Lease> leases = new ArrayList<>();
        List<CoordinatorFeed.Observation> observations = new ArrayList<>();
        int obsTotal = 0;

        for (HeadlessEndpoint ep : endpoints) {
            EndpointState st = states.get(ep);
            ensureSubscribed(ep, st, now);
            boolean needHttp = forceHttp
                    || st.lastSnapshotJson == null
                    || (st.ws == null && now - st.lastReceivedAtMs >= HTTP_FALLBACK_POLL_MS);
            if (needHttp && !closed.get()) {
                pollHttp(ep, st, now);
            }
            String raw = st.lastSnapshotJson;
            if (raw == null) {
                if (st.lastError != null) {
                    problems.add(ep.label() + ": " + st.lastError);
                }
                continue;
            }
            if (st.lastError != null && now - st.lastReceivedAtMs > CenterFeed.FRESH_MS) {
                problems.add(ep.label() + ": " + st.lastError);
            }
            try {
                Map<String, Object> root = Json.object(raw);
                for (Map<String, Object> botMap : Json.objs(root, "bots")) {
                    BotFeed bf = BotFeed.fromJson(Json.write(botMap));
                    long age = Math.max(0L, now - bf.writtenAtMs());
                    SwarmView.BotState bs = new SwarmView.BotState(bf, age, SwarmView.BotState.freshness(age));
                    String key = bf.name().toLowerCase(Locale.ROOT);
                    mergedBots.put(key, bs);
                    botOwners.put(key, ep);
                }
                if (catalog == null) {
                    Map<String, Object> catMap = Json.obj(root, "catalog");
                    if (catMap != null) {
                        catalog = CatalogFeed.fromJson(Json.write(catMap));
                    }
                }
                if (host == null) {
                    Map<String, Object> hostMap = Json.obj(root, "host");
                    if (hostMap != null) {
                        host = HostInfo.fromJson(Json.write(hostMap));
                    }
                }
                Map<String, Object> coordMap = Json.obj(root, "coordinator");
                if (coordMap != null) {
                    CoordinatorFeed cf = CoordinatorFeed.fromJson(Json.write(coordMap));
                    if (coordinator == null) {
                        coordinator = cf;
                    }
                    leases.addAll(cf.leases());
                    observations.addAll(cf.observations());
                    obsTotal += cf.observationTotal();
                }
                Map<String, Object> academyMap = Json.obj(root, "academy");
                if (academyMap != null) {
                    academyTelemetry = AcademyTelemetryFeed.fromAcademyObject(academyMap);
                }
                Map<String, Object> compMap = Json.obj(root, "competition");
                if (compMap != null) {
                    competitionTelemetry = CompetitionTelemetryFeed.fromCompetitionObject(compMap);
                }
                Map<String, Object> benchMap = Json.obj(root, "benchmark");
                if (benchMap != null) {
                    benchmark = BenchmarkFeed.fromObject(benchMap);
                }
                Map<String, Object> cityMap = Json.obj(root, "city");
                if (cityMap != null) {
                    CityTelemetryFeed parsedCity = CityTelemetryFeed.fromCityObject(cityMap);
                    cityTelemetry = parsedCity;
                }
                if (!closed.get()) {
                    char dim = activeDimension;
                    long serverSeq = competitionTelemetry.worldSeqFor(dim);
                    if (dim == 'o' && serverSeq == 0L) {
                        serverSeq = cityTelemetry.worldSeq();
                    }
                    long localSeq = cityWorldFor(dim).seq();
                    if (serverSeq > 0L && serverSeq < localSeq) {
                        // Fleet restarted with a fresh lower seq: force immediate world resync
                        setDimInitialized(dim, false);
                        cameraRegionDirty = true;
                    }
                    if (cameraRegionDirty || serverSeq > localSeq || serverSeq < localSeq) {
                        pollWorldDiffs(ep, dim);
                    }
                }
            } catch (IllegalArgumentException e) {
                problems.add(ep.label() + ": " + e.getMessage());
            }
        }

        List<SwarmView.BotState> bots = new ArrayList<>(mergedBots.values());
        bots.sort(Comparator.comparing(b -> b.name().toLowerCase(Locale.ROOT)));
        CoordinatorFeed mergedCoord = coordinator == null ? null : new CoordinatorFeed(
                coordinator.self(), now, coordinator.seq(), coordinator.mode(), coordinator.world(),
                leases, observations, Math.max(obsTotal, observations.size()));
        List<Alert> alerts = Alerts.derive(bots, mergedCoord, stuck, now);
        return new SwarmView(now, bots, mergedCoord, catalog, host, Map.of(), alerts, problems);
    }

    private void pollHttp(HeadlessEndpoint ep, EndpointState st, long now) {
        try {
            HttpRequest req = HttpRequest.newBuilder(ep.httpUri("/center/snapshot"))
                    .timeout(Duration.ofMillis(1200))
                    .GET()
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() == 200 && resp.body() != null && !resp.body().isBlank()) {
                st.lastSnapshotJson = resp.body();
                st.lastReceivedAtMs = now;
                st.lastError = null;
            } else {
                st.lastError = "HTTP " + resp.statusCode();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            st.lastError = "interrupted";
        } catch (IOException | RuntimeException e) {
            st.lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        }
    }

    private void pollWorldDiffs(HeadlessEndpoint ep, char dim) {
        long now = clock.getAsLong();
        if (now < nextWorldRetryMs || !worldFetchInFlight.compareAndSet(false, true)) {
            return;
        }
        CityVoxelWorld targetWorld = cityWorldFor(dim);
        boolean initialized = switch (dim) {
            case 'n' -> netherInitialized;
            case 'e' -> endInitialized;
            default -> worldInitialized;
        };
        final int cx = camFocusX;
        final int cy = camFocusY;
        final int cz = camFocusZ;
        boolean regionRefresh = cameraRegionDirty || (initialized && now - lastRegionMergeAtMs >= 2500L);
        if (!initialized || regionRefresh) {
            final boolean replace = !initialized;
            int maxSec = replace ? 420 : 320;
            cameraRegionDirty = false;
            String url = "/center/world/snapshot?dim=" + dim
                    + "&maxSections=" + maxSec
                    + "&cx=" + cx + "&cy=" + cy + "&cz=" + cz;
            HttpRequest req = HttpRequest.newBuilder(ep.httpUri(url))
                    .timeout(Duration.ofMillis(8000))
                    .GET()
                    .build();
            http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((resp, err) -> {
                try {
                    if (err == null && resp != null && resp.statusCode() == 200
                            && resp.body() != null && !resp.body().isBlank()) {
                        if (replace) {
                            targetWorld.ingestSnapshotJson(resp.body());
                            setDimInitialized(dim, true);
                        } else {
                            targetWorld.mergeSnapshotJson(resp.body());
                        }
                        lastRegionMergeAtMs = clock.getAsLong();
                        nextWorldRetryMs = 0L;
                    } else {
                        nextWorldRetryMs = clock.getAsLong() + 1500L;
                    }
                } catch (RuntimeException ignored) {
                    nextWorldRetryMs = clock.getAsLong() + 1500L;
                } finally {
                    worldFetchInFlight.set(false);
                }
            });
            return;
        }
        HttpRequest req = HttpRequest.newBuilder(ep.httpUri("/center/world/diffs?dim=" + dim + "&since=" + targetWorld.seq()))
                .timeout(Duration.ofMillis(2000))
                .GET()
                .build();
        http.sendAsync(req, HttpResponse.BodyHandlers.ofString()).whenComplete((resp, err) -> {
            try {
                if (err == null && resp != null && resp.statusCode() == 200
                        && resp.body() != null && !resp.body().isBlank()) {
                    boolean needReset = targetWorld.ingestDiffsJson(resp.body());
                    if (needReset) {
                        // Gentle camera-centered merge instead of wiping sections on reset
                        cameraRegionDirty = true;
                        nextWorldRetryMs = clock.getAsLong() + 1000L;
                    } else {
                        nextWorldRetryMs = 0L;
                    }
                } else {
                    nextWorldRetryMs = clock.getAsLong() + 1000L;
                }
            } catch (RuntimeException ignored) {
                nextWorldRetryMs = clock.getAsLong() + 1000L;
            } finally {
                worldFetchInFlight.set(false);
            }
        });
    }

    private void setDimInitialized(char dim, boolean value) {
        switch (dim) {
            case 'n' -> netherInitialized = value;
            case 'e' -> endInitialized = value;
            default -> worldInitialized = value;
        }
    }

    private void ensureSubscribed(HeadlessEndpoint ep, EndpointState st, long now) {
        if (closed.get() || st.ws != null || st.connecting || now < st.nextConnectAttemptMs) {
            return;
        }
        st.connecting = true;
        st.nextConnectAttemptMs = now + RECONNECT_BACKOFF_MS;
        http.newWebSocketBuilder()
                .connectTimeout(Duration.ofMillis(1500))
                .buildAsync(ep.wsUri(), new WebSocket.Listener() {
                    @Override
                    public void onOpen(WebSocket webSocket) {
                        st.ws = webSocket;
                        st.connecting = false;
                        st.lastError = null;
                        webSocket.sendText("{\"action\":\"subscribe\",\"intervalMs\":500}", true);
                        webSocket.request(1);
                    }

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        synchronized (st.frameBuf) {
                            st.frameBuf.append(data);
                            if (last) {
                                String payload = st.frameBuf.toString();
                                st.frameBuf.setLength(0);
                                handleWsPayload(st, payload);
                            }
                        }
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        st.ws = null;
                        st.connecting = false;
                        return null;
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable error) {
                        st.ws = null;
                        st.connecting = false;
                        st.lastError = error == null || error.getMessage() == null ? "ws error" : error.getMessage();
                    }
                })
                .whenComplete((ws, err) -> {
                    if (err != null) {
                        st.connecting = false;
                        st.ws = null;
                    }
                });
    }

    private void handleWsPayload(EndpointState st, String payload) {
        try {
            Map<String, Object> m = Json.object(payload);
            if (!Json.bool(m, "ok", false)) {
                return;
            }
            String event = Json.str(m, "event", "");
            String action = Json.str(m, "action", "");
            if ("snapshot".equals(event) || "snapshot".equals(action)) {
                Map<String, Object> data = Json.obj(m, "data");
                if (data != null) {
                    st.lastSnapshotJson = Json.write(data);
                    st.lastReceivedAtMs = clock.getAsLong();
                    st.lastError = null;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Ignore malformed or non-snapshot frames
        }
    }

    @Override
    public void close() {
        closed.set(true);
        for (EndpointState st : states.values()) {
            WebSocket ws = st.ws;
            st.ws = null;
            if (ws != null) {
                try {
                    ws.sendClose(WebSocket.NORMAL_CLOSURE, "closing");
                } catch (RuntimeException ignored) {
                    ws.abort();
                }
            }
        }
    }
}

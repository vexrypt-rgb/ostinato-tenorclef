/*
 * Ostinato: fully headless 26.3 protocol bot (Phase 1). New file, replaces no Baritone code.
 *
 * Login -> configuration -> play state machine, using vanilla's own packet classes and codecs.
 * No Minecraft client object is constructed anywhere; the only game side used is Bootstrap,
 * the built-in registries, the network codecs and the chunk palette code.
 */
package baritone.headless;

import net.minecraft.core.RegistryAccess;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ClientboundStoreCookiePacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.common.ServerboundClientInformationPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.common.custom.BrandPayload;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ClientboundCodeOfConductPacket;
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ClientboundRegistryDataPacket;
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks;
import net.minecraft.network.protocol.configuration.ClientboundUpdateEnabledFeaturesPacket;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.configuration.ServerboundAcceptCodeOfConductPacket;
import net.minecraft.network.protocol.configuration.ServerboundFinishConfigurationPacket;
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket;
import net.minecraft.network.protocol.game.ClientboundChangeDifficultyPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundClientTickEndPacket;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.login.ClientLoginPacketListener;
import net.minecraft.network.protocol.login.ClientboundHelloPacket;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.network.protocol.login.ServerboundLoginAcknowledgedPacket;
import baritone.altoclef.AltoClefSettings;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.context.BotContext;
import baritone.api.context.BotContextScope;
import baritone.api.headless.IHeadlessAgent;
import baritone.api.headless.IHeadlessHost;
import baritone.api.utils.IPlayerContext;
import baritone.api.utils.IPlayerController;
import baritone.api.utils.RayTraceUtils;
import baritone.api.utils.Rotation;
import com.mojang.authlib.GameProfile;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * One bot connection. All clientbound packets funnel through {@link #onPacket(Object)}; all
 * serverbound packets go through {@link HeadlessTransport}, which makes the whole sequence
 * observable in a JUnit fake-server test.
 */
public final class HeadlessBot implements HeadlessPacketListeners.Handler, IHeadlessHost {

    public enum State { NEW, LOGIN, CONFIGURATION, PLAY, DISCONNECTED }

    /** A survival bot: no creative slot packets, no command-block packets. */
    private static final GameProtocols.Context SURVIVAL_CONTEXT = new GameProtocols.Context() {
        @Override
        public boolean hasInfiniteMaterials() {
            return false;
        }

        @Override
        public boolean canUseCommandBlocks() {
            return false;
        }
    };

    private static final float DESIRED_CHUNKS_PER_TICK = 64.0f;
    /** Vanilla sends a position packet at least once every 20 client ticks. */
    private static final int POSITION_REMINDER_TICKS = 20;

    private final HeadlessTransport transport;
    private final String host;
    private final int port;
    private final String username;
    /** Ostinato: this bot's own packet log ({@code -Dostinato.packetLogDir}), or null. */
    private final HeadlessPacketLog packetLog;
    private final UUID uuid;
    private final String accessToken;
    private final BotContext botContext;
    private volatile IHeadlessAgent agent;
    private volatile boolean agentAttached;
    private volatile HeadlessSwarmLink swarmLink;
    private volatile HeadlessFleetController fleetController;
    private volatile Consumer<String> chatReceiveListener;
    private volatile Consumer<net.minecraft.network.protocol.Packet<?>> outboundObserver;
    private volatile boolean stopRequested;
    private volatile float lastHealth = 20.0f;
    private volatile int lastFood = 20;
    private volatile float lastSaturation = 5.0f;
    private volatile int lastAirSupply = 300;
    private volatile float lastExpProgress = 0.0f;
    private volatile int lastTotalExp = 0;
    private volatile int lastExpLevel = 0;
    // Ostinato: the PLAY codec needs datapack registries that Bootstrap does not create. The
    // built-in access is a placeholder until configuration has delivered the real registry data.
    private volatile RegistryAccess.Frozen registryAccess;
    private final HeadlessRegistries registries = new HeadlessRegistries();
    private final HeadlessChunkStore chunks;
    // Ostinato: inventory packets can arrive before the pathing player exists. They queue here.
    private final HeadlessInventory inventory = new HeadlessInventory();
    // Ostinato: nearby entities, for combat. Packets can arrive before the pathing host exists.
    private final HeadlessEntityTracker entities = new HeadlessEntityTracker();
    // Ostinato: the tab list (names, latency, game mode) and scoreboard teams, for the fight modules.
    private final HeadlessTabList tabList = new HeadlessTabList();
    private final HeadlessTeams teams = new HeadlessTeams();
    {
        entities.setTabList(tabList);
    }
    // Ostinato: once spawned, this driver ticks PlayerSim and sends a movement packet every tick,
    // including while idle — a real client does the same, and a frozen mid-air pose is a flying flag.
    private volatile HeadlessMovement movement;
    // Ostinato: the pathing host, built once the bot has spawned. Null until then.
    private volatile HeadlessLiveDriver live;
    private final Object hostLock = new Object();
    private final ConcurrentLinkedQueue<String> pathingLines = new ConcurrentLinkedQueue<>();
    // Ostinato: our own attribute snapshots, applied on the tick thread (ClientPacketListener.handleUpdateAttributes).
    private final ConcurrentLinkedQueue<ClientboundUpdateAttributesPacket> pendingAttributes = new ConcurrentLinkedQueue<>();
    // Vanilla advancements synced from ClientboundUpdateAdvancementsPacket (path -> "TYPE|Title")
    private final java.util.concurrent.ConcurrentHashMap<String, String> advancementMeta = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, net.minecraft.advancements.AdvancementRequirements> advancementReqs = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, String> completedAdvancements = new java.util.concurrent.ConcurrentHashMap<>();
    private volatile Consumer<String> chatCommands;
    // Ostinato: Grim Post flags a block-place (or slot change) that arrives while
    // sentFlying is still set and then sees the answering pong before the tick's
    // movement packet. The netty thread used to write that pong the moment the
    // ping arrived, which can fall in the gap after UseItemOn and before Pos.
    // Queue those pongs for the end of the client tick. A ping that arrives
    // between ticks is still answered immediately, which is what the login tests
    // expect and what a vanilla client does between ticks.
    private final Object pongLock = new Object();
    private final ConcurrentLinkedQueue<Integer> deferredPongs = new ConcurrentLinkedQueue<>();
    private boolean deferPongs;

    private final ClientLoginPacketListener loginListener;
    private final ClientConfigurationPacketListener configurationListener;
    private final ClientGamePacketListener gameListener;

    private volatile State state = State.NEW;
    private volatile String disconnectReason;
    private volatile int compressionThreshold = -1;
    private volatile int playerId = -1;
    private volatile String dimension = "";
    /** The server's difficulty (ClientboundChangeDifficultyPacket), and the host level it is kept on once there is one. */
    private volatile net.minecraft.world.Difficulty difficulty = net.minecraft.world.Difficulty.NORMAL;
    private volatile boolean difficultyLocked;
    private volatile HeadlessLevel hostLevel;
    private volatile int chunkCenterX;
    private volatile int chunkCenterZ;
    private volatile int chunkRadius = -1;
    private volatile boolean loadedSent;
    private final AtomicInteger deaths = new AtomicInteger();
    /** Ostinato: play packets received on the network thread, handled at the start of the next tick. */
    private final ConcurrentLinkedQueue<Object> inbound = new ConcurrentLinkedQueue<>();
    private volatile boolean inboundOnTick;
    /** Ostinato: the thread handling queued packets right now (a ping it answers goes out at once, in order), or null. */
    private volatile Thread drainingInbound;
    private volatile boolean spawnKnown;
    private final AtomicInteger movementSuppressedUntilTick = new AtomicInteger(-1);
    /** Ostinato: a Login packet gave the client a level (vanilla ticks it, and sends ClientTickEnd, from then on). */
    private volatile boolean levelKnown;
    /** Ostinato: a respawn without kept data: reset the body at the start of the next tick, on the tick thread. */
    private volatile boolean pendingRespawnReset;
    /**
     * Ostinato: DeathScreen.tick enables the respawn button when its delayTicker reaches 20, so the earliest click (and
     * PERFORM_RESPAWN) is 20 ticks after the death packet.
     */
    static final int DEATH_SCREEN_BUTTON_DELAY = 20;
    /** Ostinato: LocalPlayer.showDeathScreen, from the Login packet and the IMMEDIATE_RESPAWN game event. */
    private volatile boolean showDeathScreen = true;
    /** Ostinato: the tick the death screen's respawn button is clicked, or -1 with no death screen up. */
    private volatile long respawnClickTick = -1L;
    /**
     * Ostinato: from this player's PlayerCombatKill to the server's Respawn. The death's SetHealth(0) can come a server
     * tick after the kill, and the arena, which ends a match on the kill, seated the loser again in between and had it
     * teleported to its next pad while dead (it then respawned at world spawn: 120 s timeouts, scale-grim7).
     */
    private volatile boolean awaitingRespawn;
    /** Ostinato: a chunk batch finished since the last (re)spawn: the level counts as ready at the next tick. */
    private volatile boolean batchFinished;
    private volatile int spawnTeleports;
    private volatile int positionReminder;
    private volatile boolean onGround = true;
    private volatile double x;
    private volatile double y;
    private volatile double z;
    private volatile float yRot;
    private volatile float xRot;
    private volatile Vec3 lastVelocity = Vec3.ZERO;
    private volatile int lastBlockChangeSequence = -1;

    private final AtomicLong packetsIn = new AtomicLong();
    private final AtomicLong packetsOut = new AtomicLong();
    private final AtomicLong keepAlives = new AtomicLong();
    private final AtomicLong ticks = new AtomicLong();
    private final AtomicLong corrections = new AtomicLong();
    private final AtomicLong registryDataPackets = new AtomicLong();
    private final AtomicLong chunkBatchReplies = new AtomicLong();
    private final AtomicLong tagRegistriesApplied = new AtomicLong();
    private final AtomicLong unhandled = new AtomicLong();
    private final Map<String, AtomicLong> unhandledTypes = new LinkedHashMap<>();
    private final List<String> events = new ArrayList<>();

    public HeadlessBot(HeadlessTransport transport, String host, int port, String username,
                       UUID uuid, RegistryAccess.Frozen registryAccess) {
        this(transport, host, port, username, uuid, registryAccess,
                new BotContext(username, Path.of("headless-bots", username), true,
                        baritone.api.BaritoneAPI.getSettings(), new AltoClefSettings()));
    }

    public HeadlessBot(HeadlessTransport transport, String host, int port, String username,
                       UUID uuid, RegistryAccess.Frozen registryAccess, BotContext botContext) {
        this(transport, host, port, username, uuid, registryAccess, botContext, "");
    }

    public HeadlessBot(HeadlessTransport transport, String host, int port, String username,
                       UUID uuid, RegistryAccess.Frozen registryAccess, BotContext botContext,
                       String accessToken) {
        this.transport = transport;
        this.accessToken = accessToken == null ? "" : accessToken.trim();
        this.host = host;
        this.port = port;
        this.username = username;
        this.packetLog = HeadlessPacketLog.open(username);
        this.uuid = uuid;
        this.botContext = botContext;
        this.botContext.setHeadlessHost(this);
        this.registryAccess = registryAccess;
        this.chunks = new HeadlessChunkStore();
        this.loginListener = HeadlessPacketListeners.create(
                ClientLoginPacketListener.class, ConnectionProtocol.LOGIN, this);
        this.configurationListener = HeadlessPacketListeners.create(
                ClientConfigurationPacketListener.class, ConnectionProtocol.CONFIGURATION, this);
        this.gameListener = HeadlessPacketListeners.create(
                ClientGamePacketListener.class, ConnectionProtocol.PLAY, this);
        inventory.attach(this);
    }

    public BotContext botContext() {
        return botContext;
    }

    public void attachAgent(IHeadlessAgent agent) {
        this.agent = agent;
        this.agentAttached = false;
    }

    public void attachSwarmLink(HeadlessSwarmLink swarmLink) {
        this.swarmLink = swarmLink;
        HeadlessLiveDriver current = live;
        if (current != null) {
            current.baritone().setSwarm(swarmLink);
        }
    }

    public void attachFleetController(HeadlessFleetController fleetController) {
        this.fleetController = fleetController;
    }

    @Override
    public void setKeepLight(boolean keepLight) {
        chunks.setKeepLight(keepLight);
    }

    @Override
    public boolean isKeepLight() {
        return chunks.isKeepLight();
    }

    @Override
    public long lightUpdateVersion() {
        return chunks.lightUpdates();
    }

    @Override
    public void publishCityTelemetry(String json) {
        HeadlessFleetController fc = this.fleetController;
        if (fc != null) {
            fc.setCityTelemetryJson(json);
        }
    }

    @Override
    public void requestFleetScale(int targetCount) {
        HeadlessFleetController fc = this.fleetController;
        if (fc != null) {
            fc.scaleToAsync(targetCount, 150, null);
        }
    }

    @Override
    public int fleetBotCount() {
        HeadlessFleetController fc = this.fleetController;
        return fc != null ? fc.botCount() : 1;
    }

    @Override
    public int fleetTargetBotCount() {
        HeadlessFleetController fc = this.fleetController;
        return fc != null ? fc.targetBotCount() : 1;
    }

    @Override
    public java.util.List<String> fleetBotIds() {
        HeadlessFleetController fc = this.fleetController;
        if (fc == null) {
            return java.util.List.of(username);
        }
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (HeadlessFleetController.ManagedBot mb : fc.listBots()) {
            if (mb.bot().state() != State.DISCONNECTED) {
                ids.add(mb.id());
            }
        }
        return ids;
    }

    @Override
    public void dispatchFleetCommand(String targetBot, String command) {
        HeadlessFleetController fc = this.fleetController;
        if (fc != null && targetBot != null && !targetBot.isBlank() && command != null && !command.isBlank()) {
            try {
                fc.dispatchCommand(targetBot, command, "city", null);
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Override
    public void queuePlaceBlock(int x, int y, int z, String blockId) {
        String suffix = (blockId != null && !blockId.isBlank()) ? (" " + blockId.trim()) : "";
        pathingLines.add("place " + x + " " + y + " " + z + suffix);
    }

    @Override
    public void queueBreakBlock(int x, int y, int z) {
        pathingLines.add("mine_at " + x + " " + y + " " + z);
    }

    @Override
    public boolean isDriverBusy() {
        HeadlessLiveDriver current = live;
        return current != null && (current.controlsMovement() || current.baritone().getPathingBehavior().planning());
    }

    @Override
    public String teamName() {
        return teams.teamOf(username);
    }

    @Override
    public String teamOf(String playerName) {
        return teams.teamOf(playerName);
    }

    @Override
    public void setNeutralTeams(java.util.Collection<String> teamNames) {
        teams.setNeutralTeams(teamNames);
    }

    @Override
    public void setSanctuaryBounds(int minX, int minZ, int maxX, int maxZ) {
        teams.setSanctuaryBounds(minX, minZ, maxX, maxZ);
    }

    @Override
    public void startPvp(String targetSpec) {
        String spec = (targetSpec == null || targetSpec.isBlank()) ? "@players" : targetSpec.trim();
        pathingLines.add("pvp " + spec);
    }

    @Override
    public void stopPvp() {
        pathingLines.add("pvp @stop");
    }

    @Override
    public boolean isPvpActive() {
        HeadlessLiveDriver current = live;
        return current != null && current.pvpActive();
    }

    @Override
    public int experienceLevel() {
        HeadlessPlayer body = inventory.player();
        return body != null ? body.experienceLevel : lastExpLevel;
    }

    @Override
    public void publishCompetitionTelemetry(String json) {
        HeadlessFleetController fc = this.fleetController;
        if (fc != null) {
            fc.setCompetitionTelemetryJson(json);
        }
    }

    @Override
    public void selectMerchantTrade(int offerIndex) {
        inventory.selectTrade(offerIndex);
    }

    @Override
    public double[] fleetBotPosition(String targetBot) {
        HeadlessFleetController fc = this.fleetController;
        if (fc == null || targetBot == null) {
            return null;
        }
        HeadlessFleetController.ManagedBot mb = fc.getBot(targetBot);
        if (mb == null || !mb.bot().isConnected() || !mb.bot().spawnKnown()) {
            return null;
        }
        return new double[]{mb.bot().x(), mb.bot().y(), mb.bot().z()};
    }

    @Override
    public char fleetBotDimension(String targetBot) {
        HeadlessFleetController fc = this.fleetController;
        if (fc == null || targetBot == null) {
            return '?';
        }
        HeadlessFleetController.ManagedBot mb = fc.getBot(targetBot);
        return mb == null ? '?' : mb.bot().dimensionChar();
    }

    @Override
    public int deathCount() {
        return deaths.get();
    }

    @Override
    public void attackEntity(Entity target) {
        HeadlessLiveDriver current = live;
        if (current == null || target == null || target.isRemoved()) {
            return;
        }
        current.controller().syncHeldItem();
        send(new net.minecraft.network.protocol.game.ServerboundAttackPacket(target.getId()));
        send(net.minecraft.network.protocol.game.ServerboundPunchPacket.INSTANCE);
        current.player().resetAttackStrengthTicker();
    }

    @Override
    public void useHeldItem() {
        HeadlessLiveDriver current = live;
        if (current == null) {
            return;
        }
        current.controller().syncHeldItem();
        current.controller().useHeldItem(net.minecraft.world.InteractionHand.MAIN_HAND, yRot, xRot);
    }

    @Override
    public void dropHeldItem(boolean all) {
        HeadlessLiveDriver current = live;
        if (current == null) {
            return;
        }
        current.controller().dropHeld(all);
    }

    @Override
    public java.util.Map<String, String> completedAdvancements() {
        return java.util.Map.copyOf(completedAdvancements);
    }

    public HeadlessSwarmLink swarmLink() {
        return swarmLink;
    }

    public boolean isStopRequested() {
        return stopRequested;
    }

    // ------------------------------------------------------------------ startup

    /** Vanilla's ConnectScreen$1 does exactly this: initiate, then send Hello. */
    public void start() {
        state = State.LOGIN;
        event("start login as " + username + " to " + host + ":" + port);
        transport.initiate(host, port, loginListener);
        send(new ServerboundHelloPacket(username, uuid));
    }

    /** Package-private so the movement driver sends through the same observable path. */
    void send(net.minecraft.network.protocol.Packet<?> packet) {
        packetsOut.incrementAndGet();
        Consumer<net.minecraft.network.protocol.Packet<?>> observer = outboundObserver;
        if (observer != null) {
            observer.accept(packet);
        }
        if (baritone.utils.PacketLog.ON) {
            baritone.utils.PacketLog.outbound(packet);
        }
        HeadlessPacketLog log = packetLog;
        if (log != null) {
            log.outbound(packet);
        }
        // Ostinato: one wire order, the order of send() calls, as vanilla gets by sending from one thread. The tick
        // thread's Connection.send only queues a task on the netty loop; a packet the netty thread wrote inline (a
        // pong, an AcceptTeleport) overtook tick packets still queued: Grim TransactionOrder (pong B before A) and
        // Post (UseItemOn, then a pong, then the Pos that was meant to precede it). In play, queue netty-side sends
        // behind them too. Login/configuration stay inline: their protocol switches follow the send synchronously.
        io.netty.util.concurrent.EventExecutor loop = io.netty.util.internal.ThreadExecutorMap.currentExecutor();
        if (loop != null && state == State.PLAY
                && !(packet instanceof net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket)) {
            loop.execute(() -> transport.send(packet));
            return;
        }
        transport.send(packet);
    }

    // ------------------------------------------------------------------ inbound

    @Override
    public void onPacket(Object packet) {
        if (packet == null) {
            return;
        }
        packetsIn.incrementAndGet();
        // Ostinato: vanilla handles play packets on its main thread (PacketUtils.ensureRunningOnSameThread queues them for
        // the packet processor, drained at the start of the frame), except KeepAlive and Disconnect, answered on the
        // network thread. Handled here on the network thread instead, a packet could land in the middle of the bot's
        // tick: a teleport applied between a tick's look and its move packet (a 179 degree flick), a respawn request
        // between an Attack and its Punch, a position from the previous pad sent after an arena teleport.
        if (inboundOnTick && state == State.PLAY
                && !(packet instanceof ClientboundKeepAlivePacket) && !(packet instanceof ClientboundDisconnectPacket)) {
            inbound.add(packet);
            return;
        }
        handleInbound(packet);
    }

    /** Ostinato: queue play packets for the tick thread, as vanilla does (off by default: tests drive dispatch directly). */
    public void setInboundOnTick(boolean onTick) {
        this.inboundOnTick = onTick;
    }

    /** The runners' default: on, unless {@code -Dostinato.headless.inboundOnTick=false}. */
    static boolean inboundOnTickDefault() {
        return !"false".equalsIgnoreCase(System.getProperty("ostinato.headless.inboundOnTick", "true"));
    }

    /** Play packets waiting for the next tick (inboundOnTick). */
    int queuedInbound() {
        return inbound.size();
    }

    private void handleInbound(Object packet) {
        if (baritone.utils.PacketLog.ON) {
            baritone.utils.PacketLog.inbound((net.minecraft.network.protocol.Packet<?>) packet);
        }
        HeadlessPacketLog log = packetLog;
        if (log != null) {
            log.inbound((net.minecraft.network.protocol.Packet<?>) packet);
        }
        try {
            BotContextScope.runWith(botContext, () -> dispatch(packet));
        } catch (RuntimeException e) {
            event("ERROR handling " + packet.getClass().getName() + ": " + e);
            e.printStackTrace(System.err);
        }
    }

    @Override
    public void onDisconnect(String reason) {
        state = State.DISCONNECTED;
        disconnectReason = reason;
        event("disconnected: " + reason);
    }

    private void dispatch(Object p) {
        // Ostinato: 26.3 wraps entity spawn/move (and other play packets) in a bundle.
        // Without unwrapping, combat never sees AddEntity and cannot find its target.
        if (p instanceof ClientboundBundlePacket bundle) {
            for (var sub : bundle.subPackets()) {
                dispatch(sub);
            }
            return;
        }
        // ---- shared by LOGIN / CONFIGURATION / PLAY --------------------------
        if (p instanceof ClientboundKeepAlivePacket) {
            send(new ServerboundKeepAlivePacket(((ClientboundKeepAlivePacket) p).getId()));
            keepAlives.incrementAndGet();
            return;
        }
        if (p instanceof ClientboundPingPacket) {
            answerPing(((ClientboundPingPacket) p).getId());
            return;
        }
        if (p instanceof ClientboundUpdateTagsPacket) {
            applyTags((ClientboundUpdateTagsPacket) p);
            return;
        }
        if (p instanceof ClientboundDisconnectPacket) {
            onDisconnect("play/config disconnect: " + ((ClientboundDisconnectPacket) p).reason().getString());
            return;
        }
        if (p instanceof ClientboundResourcePackPushPacket) {
            // A headless bot never downloads a pack. Decline so the server does not wait forever.
            send(new ServerboundResourcePackPacket(((ClientboundResourcePackPushPacket) p).id(),
                    ServerboundResourcePackPacket.Action.DECLINED));
            return;
        }
        if (p instanceof ClientboundCookieRequestPacket) {
            event("cookie request ignored: " + ((ClientboundCookieRequestPacket) p).key());
            return;
        }
        if (p instanceof ClientboundStoreCookiePacket || p instanceof ClientboundTransferPacket) {
            // Transfers are deliberately ignored: the bot only ever connects to its own local server.
            event("ignored " + p.getClass().getSimpleName());
            return;
        }
        if (p instanceof net.minecraft.network.protocol.game.ClientboundUpdateAdvancementsPacket advPkt) {
            if (advPkt.shouldReset()) {
                advancementMeta.clear();
                advancementReqs.clear();
                completedAdvancements.clear();
            }
            for (var pa : advPkt.added()) {
                var holder = pa.advancement();
                if (holder == null) continue;
                String path = holder.id().getPath();
                if (path.startsWith("recipes/")) continue;
                var adv = holder.value();
                if (adv.isRoot() || adv.display().isEmpty()) continue;
                var disp = adv.display().get();
                String type = disp.type() != null ? disp.type().name() : "TASK";
                String title = disp.title() != null ? disp.title().getString() : path;
                advancementMeta.put(path, type + "|" + title);
                advancementReqs.put(path, adv.requirements());
            }
            for (var removed : advPkt.removed()) {
                String path = removed.getPath();
                advancementMeta.remove(path);
                advancementReqs.remove(path);
                completedAdvancements.remove(path);
            }
            for (var entry : advPkt.progress().entrySet()) {
                String path = entry.getKey().getPath();
                if (path.startsWith("recipes/")) continue;
                var prog = entry.getValue();
                if (prog == null) continue;
                var req = advancementReqs.get(path);
                if (req != null) {
                    prog.update(req);
                }
                if (prog.isDone()) {
                    String meta = advancementMeta.get(path);
                    if (meta != null) {
                        completedAdvancements.put(path, meta);
                    }
                }
            }
            return;
        }
        if (p instanceof ClientboundSystemChatPacket) {
            String text = ((ClientboundSystemChatPacket) p).content().getString();
            event("chat: " + text);
            Consumer<String> chatListener = chatReceiveListener;
            if (chatListener != null) {
                chatListener.accept(text);
            }
            IHeadlessAgent activeAgent = agent;
            if (activeAgent != null) {
                activeAgent.onChat("", text);
            }
            // Ostinato: owner whispers and server-console system chat. Public player chat is a different packet.
            String command = HeadlessCommands.commandFromChat(text);
            if (command != null) {
                event("chat command: " + command);
                Consumer<String> sink = chatCommands;
                if (sink != null) {
                    sink.accept(command);
                }
                if (activeAgent != null) {
                    activeAgent.onCommand(command);
                }
            }
            return;
        }

        // ---- LOGIN -----------------------------------------------------------
        if (p instanceof ClientboundLoginCompressionPacket) {
            int threshold = ((ClientboundLoginCompressionPacket) p).getCompressionThreshold();
            compressionThreshold = threshold;
            transport.setupCompression(threshold, true);
            event("compression threshold " + threshold);
            return;
        }
        if (p instanceof ClientboundLoginFinishedPacket) {
            event("login finished: " + ((ClientboundLoginFinishedPacket) p).gameProfile());
            enterConfiguration(false);
            return;
        }
        if (p instanceof ClientboundHelloPacket hello) {
            handleHelloPacket(hello);
            return;
        }
        if (p instanceof ClientboundLoginDisconnectPacket) {
            onDisconnect("login disconnect: " + ((ClientboundLoginDisconnectPacket) p).reason().getString());
            return;
        }

        // ---- CONFIGURATION ---------------------------------------------------
        if (p instanceof ClientboundRegistryDataPacket) {
            ClientboundRegistryDataPacket data = (ClientboundRegistryDataPacket) p;
            registries.appendContents(data);
            registryDataPackets.incrementAndGet();
            event("registry data: " + data.registry().identifier() + " (" + data.entries().size() + " entries)");
            return;
        }
        if (p instanceof ClientboundSelectKnownPacks) {
            // Empty selection forces the server to send the full registry data.
            send(new ServerboundSelectKnownPacks(List.of()));
            return;
        }
        if (p instanceof ClientboundUpdateEnabledFeaturesPacket) {
            event("enabled features: " + ((ClientboundUpdateEnabledFeaturesPacket) p).features().size());
            return;
        }
        if (p instanceof ClientboundCodeOfConductPacket) {
            send(ServerboundAcceptCodeOfConductPacket.INSTANCE);
            return;
        }
        if (p instanceof ClientboundFinishConfigurationPacket) {
            enterPlay();
            return;
        }

        // ---- PLAY ------------------------------------------------------------
        if (p instanceof ClientboundLoginPacket) {
            ClientboundLoginPacket login = (ClientboundLoginPacket) p;
            playerId = login.playerId();
            showDeathScreen = login.showDeathScreen();
            respawnClickTick = -1L;
            awaitingRespawn = false;
            dimension = login.commonPlayerSpawnInfo().dimension().identifier().toString();
            int minY = -64;
            int height = 384;
            try {
                minY = login.commonPlayerSpawnInfo().dimensionType().value().minY();
                height = login.commonPlayerSpawnInfo().dimensionType().value().height();
                chunks.setDimension(minY, height);
            } catch (RuntimeException e) {
                event("dimension type not resolvable, keeping -64/384 default: " + e);
            }
            HeadlessLevel loginLevel = hostLevel;
            if (loginLevel != null) {
                loginLevel.setDimension(dimension, minY, height);
            }
            spawnKnown = false;
            loadedSent = false;
            batchFinished = false;
            levelKnown = true;
            chunkRadius = chunks.effectiveRetentionRadius(login.chunkRadius());
            event("play login id=" + playerId + " dim=" + dimension
                    + " view=" + login.chunkRadius() + " retainedRadius=" + chunkRadius
                    + " sim=" + login.simulationDistance()
                    + " secureChat=" + login.enforcesSecureChat());
            return;
        }
        if (p instanceof ClientboundChangeDifficultyPacket change) {
            difficulty = change.difficulty();
            difficultyLocked = change.locked();
            HeadlessLevel l = hostLevel;
            if (l != null) l.setDifficulty(difficulty, difficultyLocked);
            return;
        }
        if (p instanceof ClientboundPlayerPositionPacket) {
            handlePlayerPosition((ClientboundPlayerPositionPacket) p);
            return;
        }
        if (p instanceof ClientboundLevelChunkWithLightPacket) {
            chunks.loadChunk((ClientboundLevelChunkWithLightPacket) p);
            return;
        }
        if (p instanceof net.minecraft.network.protocol.game.ClientboundLightUpdatePacket) {
            chunks.applyLightUpdate((net.minecraft.network.protocol.game.ClientboundLightUpdatePacket) p);
            return;
        }
        if (p instanceof ClientboundSectionBlocksUpdatePacket) {
            ((ClientboundSectionBlocksUpdatePacket) p).runUpdates((pos, state) -> {
                if (!absorbPredictedUpdate(pos, state)) {
                    chunks.setBlockState(pos, state);
                }
            });
            notePlaceWorld();
            return;
        }
        if (p instanceof ClientboundBlockUpdatePacket) {
            ClientboundBlockUpdatePacket u = (ClientboundBlockUpdatePacket) p;
            if (!absorbPredictedUpdate(u.getPos(), u.getBlockState())) {
                chunks.setBlockState(u.getPos(), u.getBlockState());
            }
            notePlaceWorld();
            return;
        }
        if (p instanceof ClientboundForgetLevelChunkPacket) {
            var pos = ((ClientboundForgetLevelChunkPacket) p).pos();
            chunks.forgetChunk(pos.x(), pos.z());
            return;
        }
        if (p instanceof ClientboundChunkBatchStartPacket) {
            return;
        }
        if (p instanceof ClientboundChunkBatchFinishedPacket) {
            send(new ServerboundChunkBatchReceivedPacket(DESIRED_CHUNKS_PER_TICK));
            chunkBatchReplies.incrementAndGet();
            // Ostinato: PlayerLoaded is the client tick's (ClientPacketListener.tick, once the level is ready), not
            // this handler's: sent from here it went out after the tick's ClientTickEnd. maybeMarkPlayerLoaded sends it.
            batchFinished = true;
            return;
        }
        if (p instanceof ClientboundSetChunkCacheCenterPacket) {
            chunkCenterX = ((ClientboundSetChunkCacheCenterPacket) p).getX();
            chunkCenterZ = ((ClientboundSetChunkCacheCenterPacket) p).getZ();
            // Keep +4 chunk retention margin over server viewDistance so local pruning never creates
            // unloaded black-hole chunks that the server still thinks the client holds.
            int keepRadius = chunkRadius >= 0 ? chunkRadius + 4 : -1;
            int dropped = chunks.retainAround(chunkCenterX, chunkCenterZ, keepRadius);
            if (dropped > 0) {
                event("chunk center " + chunkCenterX + "," + chunkCenterZ
                        + " radius=" + keepRadius + " dropped=" + dropped
                        + " remain=" + chunks.chunkCount());
            }
            return;
        }
        if (p instanceof ClientboundSetChunkCacheRadiusPacket) {
            chunkRadius = chunks.effectiveRetentionRadius(((ClientboundSetChunkCacheRadiusPacket) p).getRadius());
            int keepRadius = chunkRadius >= 0 ? chunkRadius + 4 : -1;
            int dropped = chunks.retainAround(chunkCenterX, chunkCenterZ, keepRadius);
            event("chunk radius " + chunkRadius
                    + (dropped > 0 ? " dropped=" + dropped + " remain=" + chunks.chunkCount() : ""));
            return;
        }
        if (p instanceof ClientboundStartConfigurationPacket) {
            pathingLines.add("cancel");
            enterConfiguration(true);
            return;
        }
        if (p instanceof ClientboundRespawnPacket) {
            ClientboundRespawnPacket respawn = (ClientboundRespawnPacket) p;
            String newDimension = respawn.commonPlayerSpawnInfo().dimension().identifier().toString();
            // Ostinato: ClientPacketListener.handleRespawn makes a new ClientLevel only when the dimension changes;
            // a respawn in the same dimension keeps the level and every chunk in it, and the server and anticheats
            // count those chunks as still on the client. Clearing them made the bot fall through a pad it had already
            // received (Grim GroundSpoof "claimed false" on the arena's post-respawn teleport, Phase 5 scale-grim4).
            if (!newDimension.equals(dimension)) {
                chunks.clear();
                entities.clear();
                int minY = newDimension.contains("overworld") ? -64 : 0;
                int height = newDimension.contains("overworld") ? 384 : 256;
                try {
                    minY = respawn.commonPlayerSpawnInfo().dimensionType().value().minY();
                    height = respawn.commonPlayerSpawnInfo().dimensionType().value().height();
                    chunks.setDimension(minY, height);
                } catch (RuntimeException e) {
                    chunks.setDimension(minY, height);
                    event("dimension type not resolvable, using fallback " + minY + "/" + height + ": " + e);
                }
                HeadlessLevel lvl = hostLevel;
                if (lvl != null) {
                    lvl.setDimension(newDimension, minY, height);
                }
            }
            dimension = newDimension;
            lastAirSupply = 300;
            respawnClickTick = -1L; // the new LocalPlayer: no death screen
            awaitingRespawn = false;
            spawnKnown = false;
            loadedSent = false;
            batchFinished = false;
            pathingLines.add("cancel");
            // Ostinato: vanilla makes a new LocalPlayer here; unless the packet keeps the entity data (KEEP flag 2) it
            // starts at rest facing -180 with no effects, an empty attack charge and no fall. The teleport that follows
            // sets position and look. The old body carried its effects, charge and the killing blow's knockback.
            boolean keepData = respawn.shouldKeep((byte) 2);
            HeadlessMovement driver = movement;
            if (driver != null) {
                driver.clearPendingVelocity();
                driver.newPlayerInputState(); // the new LocalPlayer's lastSentInput and wasSprinting
                if (!keepData) {
                    driver.rotation(-180.0f, 0.0f);
                }
            }
            if (!keepData) {
                pendingRespawnReset = true;
            }
            event("respawn into " + dimension);
            return;
        }
        if (p instanceof ClientboundSetEntityMotionPacket) {
            ClientboundSetEntityMotionPacket motion = (ClientboundSetEntityMotionPacket) p;
            if (motion.id() == playerId) {
                lastVelocity = motion.movement();
                HeadlessMovement driver = movement;
                if (driver != null) {
                    driver.applyVelocity(lastVelocity);
                }
                if (lastVelocity.lengthSqr() > 1.0E-12) {
                    event("SetEntityMotion " + lastVelocity);
                }
            } else {
                entities.handle(p, playerId);
            }
            return;
        }
        if (p instanceof ClientboundEntityPositionSyncPacket) {
            ClientboundEntityPositionSyncPacket sync = (ClientboundEntityPositionSyncPacket) p;
            if (sync.id() == playerId) {
                Vec3 end = sync.position().endPosition();
                double d = (end.x - x) * (end.x - x) + (end.y - y) * (end.y - y)
                        + (end.z - z) * (end.z - z);
                x = end.x;
                y = end.y;
                z = end.z;
                yRot = Mth.wrapDegrees(sync.yRot());
                xRot = Mth.wrapDegrees(sync.xRot());
                onGround = sync.onGround();
                HeadlessMovement driver = movement;
                if (driver != null) {
                    driver.rotation(yRot, xRot);
                    driver.resync(x, y, z, onGround);
                }
                if (d > 1.0E-12) {
                    corrections.incrementAndGet();
                    event("correction entity sync -> " + end + " (delta^2=" + d + ")");
                }
            } else {
                entities.handle(p, playerId);
            }
            return;
        }
        if (p instanceof ClientboundExplodePacket) {
            ClientboundExplodePacket boom = (ClientboundExplodePacket) p;
            if (boom.playerKnockback().isPresent()) {
                Vec3 v = boom.playerKnockback().get();
                HeadlessMovement driver = movement;
                if (driver != null) {
                    driver.applyVelocity(v);
                }
                event("explosion knockback " + v);
            }
            return;
        }
        if (p instanceof ClientboundBlockChangedAckPacket) {
            lastBlockChangeSequence = ((ClientboundBlockChangedAckPacket) p).sequence();
            notePlaceAck();
            return;
        }
        if (p instanceof ClientboundPlayerCombatKillPacket kill) {
            if (kill.playerId() == playerId) {
                // Ostinato: TenorClef respawns a dead client bot; the death screen's button sends PERFORM_RESPAWN.
                // Without it the protocol bot stayed dead and answered every later command with nothing.
                // ClientPacketListener.handlePlayerCombatKill: with the death screen on, the respawn waits for the
                // screen's button (20 ticks), and the dead LocalPlayer keeps ticking meanwhile (the killing blow's
                // knockback included); without it, LocalPlayer.respawn() at once. The bot respawned in the death's
                // own tick, which no client with the death screen can (Grim AntiKB/Simulation on the kill, scale-grim6).
                pathingLines.add("cancel");
                awaitingRespawn = true;
                deaths.incrementAndGet();
                if (showDeathScreen) {
                    respawnClickTick = ticks.get() + DEATH_SCREEN_BUTTON_DELAY;
                    event("died: " + kill.message().getString() + "; respawn at tick " + respawnClickTick);
                } else {
                    send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                    event("died: " + kill.message().getString() + "; respawn requested");
                }
            }
            return;
        }
        if (p instanceof net.minecraft.network.protocol.game.ClientboundGameEventPacket gameEvent) {
            if (gameEvent.getEvent() == net.minecraft.network.protocol.game.ClientboundGameEventPacket.IMMEDIATE_RESPAWN) {
                showDeathScreen = gameEvent.getParam() == 0.0f; // ClientPacketListener.handleGameEvent
                return;
            }
            if (gameEvent.getEvent() == net.minecraft.network.protocol.game.ClientboundGameEventPacket.WIN_GAME) {
                // Entering the End exit portal sends WIN_GAME; send PERFORM_RESPAWN to skip credits and return to Overworld.
                send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                event("WIN_GAME received (param=" + gameEvent.getParam() + "); sent PERFORM_RESPAWN");
                return;
            }
        }
        if (p instanceof net.minecraft.network.protocol.game.ClientboundSetTimePacket time) {
            HeadlessLevel lvl = hostLevel;
            if (lvl != null) {
                lvl.handleSetTime(time.gameTime(), time.clockUpdates());
            }
            return;
        }
        if (p instanceof net.minecraft.network.protocol.game.ClientboundSetExperiencePacket exp) {
            lastExpProgress = exp.getExperienceProgress();
            lastTotalExp = exp.getTotalExperience();
            lastExpLevel = exp.getExperienceLevel();
            HeadlessPlayer body = inventory.player();
            if (body != null) {
                body.experienceProgress = lastExpProgress;
                body.totalExperience = lastTotalExp;
                body.experienceLevel = lastExpLevel;
            }
            return;
        }
        if (p instanceof ClientboundUpdateAttributesPacket attrs) {
            if (attrs.getEntityId() == playerId) {
                pendingAttributes.add(attrs);
            }
            return;
        }
        if (p instanceof ClientboundSetHealthPacket health) {
            lastHealth = health.getHealth();
            lastFood = health.getFood();
            lastSaturation = health.getSaturation();
            HeadlessPlayer body = inventory.player();
            if (body != null) {
                body.setHealth(lastHealth);
                body.getFoodData().setFoodLevel(lastFood);
                body.getFoodData().setSaturation(lastSaturation);
            }
            return;
        }
        if (tabList.handle(p) || teams.handle(p)) {
            return;
        }
        // Ostinato: ClientPacketListener.handleSetEntityData assigns the server's values to the LocalPlayer too, and
        // isSprinting() reads the shared flag: the server's sprint bit is the body's until aiStep changes it (and
        // sendIsSprintingIfNeeded then tells the server). Ignored, a bot the server had marked sprinting attacked as a
        // non-sprinter and skipped the knockback-hit slow-down Grim applied (AntiKB 0.16, Phase 5 scale-grim1).
        if (p instanceof net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket data && data.id() == playerId) {
            Boolean sprinting = HeadlessPlayer.sprintBit(data.packedItems());
            HeadlessMovement self = movement;
            if (sprinting != null && self != null) {
                self.serverSprinting(sprinting);
            }
            for (var item : data.packedItems()) {
                // Entity.DATA_AIR_SUPPLY_ID is index 1 (Integer) in vanilla Minecraft.
                if (item.id() == 1 && item.value() instanceof Integer air) {
                    lastAirSupply = air;
                    HeadlessPlayer body = inventory.player();
                    if (body != null) {
                        body.setAirSupply(air);
                    }
                }
            }
        }
        // Ostinato: always apply packets about this bot's own player (effects, cooldowns, absorption, hurt, use-item end)
        // so survival tasks, buckets, shields, potions, and pearls see accurate vanilla state even outside #pvp.
        if (HeadlessSelfMirror.handle(inventory.player(), p, playerId)) {
            return;
        }
        if (entities.handle(p, playerId)) {
            if (p instanceof ClientboundTakeItemEntityPacket take && take.getPlayerId() == playerId) {
                // Ostinato: TakeItemEntity is the authoritative vanilla pickup signal.
                event("TakeItemEntity itemId=" + take.getItemId()
                        + " playerId=" + take.getPlayerId()
                        + " amount=" + take.getAmount());
            }
            return;
        }
        if (inventory.handle(p)) {
            return;
        }

        unhandled.incrementAndGet();
        String type = p.getClass().getSimpleName();
        synchronized (unhandledTypes) {
            unhandledTypes.computeIfAbsent(type, k -> new AtomicLong()).incrementAndGet();
        }
    }

    // ------------------------------------------------------------------ protocol switches

    /** Login finished, or play -> configuration re-entry. */
    private void enterConfiguration(boolean fromPlay) {
        state = State.CONFIGURATION;
        // Outbound is still LOGIN (or PLAY on re-entry), which is exactly what the ack packet needs.
        transport.setupInbound(ConfigurationProtocols.CLIENTBOUND, configurationListener);
        if (fromPlay) {
            send(ServerboundConfigurationAcknowledgedPacket.INSTANCE);
        } else {
            send(ServerboundLoginAcknowledgedPacket.INSTANCE);
        }
        transport.setupOutbound(ConfigurationProtocols.SERVERBOUND);
        send(new ServerboundCustomPayloadPacket(new BrandPayload("fabric"))); // Ostinato parity: the real client bot runs on Fabric
        // Ostinato: createDefault() uses viewDistance=2 (a dummy server-side player).
        // A real client advertises its render distance; 12 is vanilla's options default.
        // Paper/Moonrise will otherwise forget columns down to a 2-chunk window as we
        // walk, and a bot with no chunks rubberbands and flags Simulation.
        send(new ServerboundClientInformationPacket(vanillaClientInformation(Math.max(4, Math.min(12, chunks.maxChunkRadius())))));
        event("entered configuration" + (fromPlay ? " (re-entry)" : ""));
    }

    private void enterPlay() {
        // Configuration has delivered the dynamic registries; rebuild them common-side before the
        // first ClientboundLoginPacket, whose Holder<DimensionType> needs the dimension_type registry.
        if (registries.registryDataPackets() > 0) {
            try {
                RegistryAccess.Frozen built = registries.build();
                registryAccess = built;
                inventory.invalidateHasher();
                event("rebuilt " + built.listRegistryKeys().count() + " registries from configuration");
            } catch (RuntimeException e) {
                event("registry reconstruction FAILED: " + e + " - PLAY decode may fail");
                e.printStackTrace(System.err);
            }
        }
        var decorator = RegistryFriendlyByteBuf.decorator(registryAccess);
        var inbound = GameProtocols.CLIENTBOUND_TEMPLATE.bind(decorator);
        var outbound = GameProtocols.SERVERBOUND_TEMPLATE.bind(decorator, SURVIVAL_CONTEXT);
        // Inbound first, then the terminal config packet while outbound is still CONFIGURATION.
        transport.setupInbound(inbound, gameListener);
        send(ServerboundFinishConfigurationPacket.INSTANCE);
        transport.setupOutbound(outbound);
        // Ostinato: PLAY only after the outbound switch: send() queues netty-side play packets, and the terminal
        // config packet must be written inline before setupOutbound swaps the encoder.
        state = State.PLAY;
        event("entered play");
    }

    private void handlePlayerPosition(ClientboundPlayerPositionPacket p) {
        // Vanilla's own relative/absolute resolution, including DELTA_* and ROTATE_DELTA, against the body's current
        // values (vanilla: PositionMoveRotation.of(player)): the sim's velocity and the look it last moved with.
        HeadlessMovement current0 = movement;
        Vec3 velocity = Vec3.ZERO;
        float curYaw = yRot, curPitch = xRot;
        if (current0 != null && spawnKnown) {
            velocity = new Vec3(current0.sim().vx, current0.sim().vy, current0.sim().vz);
            curYaw = current0.continuityYaw();
            curPitch = current0.pitch();
        }
        PositionMoveRotation current = new PositionMoveRotation(new Vec3(x, y, z), velocity, curYaw, curPitch);
        PositionMoveRotation absolute = PositionMoveRotation.calculateAbsolute(current, p.change(), p.relatives());
        Vec3 pos = absolute.position();
        // Entity.setYRot keeps the yaw as it is (a client's yRot is continuous: 400, not 40) and setXRot clamps the pitch;
        // the accept carries both. Wrapped here, a relative teleport of a bot whose look had gone past 180 answered with
        // a yaw 360 away from the one the server resolved, and the next look jumped back (Grim AimModulo360, scale-grim1).
        float yaw = absolute.yRot();
        float pitch = Math.clamp(absolute.xRot() % 360.0F, -90.0F, 90.0F);
        // Accept first, then publish spawnKnown, so a racing tick cannot emit a
        // MovePlayer packet the server would see as a move from 0,0,0 to spawn
        // ("moved too quickly") before the teleport is confirmed.
        send(new ServerboundAcceptTeleportationPacket(p.id(), pos.x, pos.y, pos.z, yaw, pitch));
        x = pos.x;
        y = pos.y;
        z = pos.z;
        yRot = yaw;
        xRot = pitch;
        spawnKnown = true;
        HeadlessFleetController fc = this.fleetController;
        if (fc != null) {
            fc.worldDiffs().setFocusIfUnset((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
        }
        spawnTeleports++;
        // Do not send our own position in this tick; wait for the accepted pose.
        movementSuppressedUntilTick.set((int) ticks.get());
        HeadlessMovement driver = movement;
        if (driver != null) {
            driver.rotation(yRot, xRot);
            driver.resync(x, y, z, onGround, absolute.deltaMovement());
            driver.teleportYaw(yaw);
        }
        if (spawnTeleports > 1) {
            corrections.incrementAndGet();
            event("correction teleport #" + (spawnTeleports - 1) + " id=" + p.id() + " -> " + pos);
        } else {
            event("spawn teleport id=" + p.id() + " -> " + pos);
        }
    }

    /** Vanilla client info with bounded view distance so Paper/Moonrise only streams chunks we will retain. */
    private static ClientInformation vanillaClientInformation(int viewDistance) {
        return new ClientInformation(
                "en_us",
                viewDistance,
                ChatVisiblity.FULL,
                true,
                127,
                HumanoidArm.RIGHT,
                false,
                true,
                ParticleStatus.ALL);
    }

    /** Common-side replacement for the client-only RegistryDataCollector tag path. */
    private void applyTags(ClientboundUpdateTagsPacket packet) {
        registries.appendTags(packet);
        tagRegistriesApplied.addAndGet(packet.tags().size());
        event("tags collected for " + packet.tags().size() + " registries");
    }

    // ------------------------------------------------------------------ tick

    /**
     * One 20 TPS client tick. Vanilla sends StatusOnly on most ticks and a position packet at
     * least every 20 ticks; doing that (rather than a position packet every tick) also guarantees
     * the server never sees two position packets inside one of its own ticks.
     */
    public void tick() {
        // Hold deferral across the whole tick, including the early returns, so a
        // ping cannot be written between UseItemOn and the movement packet.
        synchronized (pongLock) {
            deferPongs = true;
        }
        try {
            BotContextScope.runWith(botContext, this::tickOnce);
        } finally {
            flushDeferredPongs();
        }
    }

    private void answerPing(int id) {
        // The send stays inside the lock. Releasing the lock before the write
        // lets the tick thread start UseItemOn while this pong is still unsent,
        // which is the same Post window.
        synchronized (pongLock) {
            if (deferPongs && drainingInbound != Thread.currentThread()) {
                deferredPongs.add(id);
                return;
            }
            send(new ServerboundPongPacket(id));
        }
    }

    private void flushDeferredPongs() {
        synchronized (pongLock) {
            deferPongs = false;
            Integer id;
            while ((id = deferredPongs.poll()) != null) {
                send(new ServerboundPongPacket(id));
            }
        }
    }

    private void tickOnce() {
        long n = ticks.incrementAndGet();
        if (baritone.utils.PacketLog.ON) {
            baritone.utils.PacketLog.tick((int) n);
        }
        HeadlessPacketLog log = packetLog;
        if (log != null) {
            log.tick((int) n);
        }
        // Ostinato: Minecraft.runTick: packetProcessor.processQueuedPackets(), then the tick.
        Object queued;
        drainingInbound = Thread.currentThread();
        try {
            while ((queued = inbound.poll()) != null) {
                handleInbound(queued);
            }
        } finally {
            drainingInbound = null;
        }
        transport.tick();
        try {
            tickAfterInbound(n);
        } finally {
            // Ostinato: remote entities, when the fight mirror is on. Minecraft.tick: pick, handleKeybinds, THEN
            // level.tickEntities, so a tick's crosshair and attack see the others where the last tick left them. Stepped
            // before the keys, the bot's crosshair saw a foe one interpolation step nearer than a client could (Grim
            // Reach 3.0-3.6, Phase 5 smoke-grim3).
            entities.tick();
        }
    }

    private void tickAfterInbound(long n) {
        long click = respawnClickTick;
        if (click >= 0 && n >= click) {
            // Ostinato: the death screen's respawn button, the first tick it is enabled
            respawnClickTick = -1L;
            if (state == State.PLAY) { // the server ignores it from a living player
                send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
                event("respawn requested");
            }
        }
        HeadlessLiveDriver physicsHost = live;
        if (physicsHost != null) {
            physicsHost.physics().tick(); // Ostinato: world changes since the last tick, then the engine's tick
        }
        if (pendingRespawnReset) {
            pendingRespawnReset = false;
            HeadlessPlayer body = inventory.player();
            if (body != null) {
                body.respawnReset();
            }
        }
        maybeMarkPlayerLoaded();
        if (state != State.PLAY || !spawnKnown || !loadedSent) {
            // Ostinato: Minecraft.tick sends ClientTickEnd on every tick it has a level (from the Login packet on),
            // waiting for terrain or a respawn included; the bot sent it only from its movement tick.
            if (state == State.PLAY && levelKnown) {
                send(ServerboundClientTickEndPacket.INSTANCE);
            }
            HeadlessSwarmLink prePlaySwarm = swarmLink;
            if (prePlaySwarm != null) {
                prePlaySwarm.drainInbox();
            }
            return;
        }
        IHeadlessAgent activeAgent = agent;
        if (activeAgent != null) {
            if (live == null) {
                ensureHost();
            }
            if (movement == null) {
                ensureMovement();
            }
            HeadlessLiveDriver curLive = live;
            HeadlessMovement curMove = movement;
            if (curLive != null && curMove != null) {
                curLive.sync(curMove);
                curLive.look().beginTick(curMove.yaw(), curMove.pitch());
            } else if (curLive != null) {
                curLive.look().beginTick(yRot, xRot);
            }
            HeadlessSwarmLink curSwarm = swarmLink;
            if (curSwarm != null) {
                curSwarm.drainInbox();
            }
            try {
                activeAgent.onTick();
            } catch (RuntimeException e) {
                event("ERROR agent tick: " + e);
                e.printStackTrace(System.err);
            }
        } else {
            if (live != null) {
                HeadlessLiveDriver curLive = live;
                HeadlessMovement curMove = movement;
                if (curMove != null) {
                    curLive.look().beginTick(curMove.yaw(), curMove.pitch());
                } else {
                    curLive.look().beginTick(yRot, xRot);
                }
            }
            HeadlessSwarmLink curSwarm = swarmLink;
            if (curSwarm != null) {
                curSwarm.drainInbox();
            }
        }
        // Ostinato: pathing commands run here, before the single movement packet, so A* is only queued.
        drainPathing();
        // Ostinato: a real client ticks physics and sends a movement packet every tick, even standing
        // still. After a pillar or jump lands in pathing=idle, skipping PlayerSim left the last
        // mid-air pose frozen at onGround=false, which Grim/NCP treat as flying.
        if (movement == null) {
            ensureMovement();
        }
        HeadlessMovement driver = movement;
        if (driver != null) {
            try {
                if (n <= movementSuppressedUntilTick.get() && !inboundOnTick) {
                    // Ostinato: a teleport handled on the network thread, in the middle of this tick: its move would
                    // mix the pose before and after it. Only tests and inboundOnTick=false take this path.
                    send(ServerboundClientTickEndPacket.INSTANCE);
                } else {
                    // Vanilla (Minecraft.runTick): the queued packets, a teleport's accept among them, are handled
                    // first, then LocalPlayer.tick moves from the teleported pose and sends its position in the same
                    // tick. Skipping it lost a tick of physics after every teleport and anticheat setback.
                    driver.tick(this);
                }
            } catch (RuntimeException e) {
                event("ERROR movement tick: " + e);
                e.printStackTrace(System.err);
            }
            if (n % 200 == 0) {
                event("tick " + n + " pos=" + x + "," + y + "," + z
                        + " chunks=" + chunks.chunkCount() + " corrections=" + corrections.get());
            }
            return;
        }
        positionReminder++;
        // Ostinato: the movement driver is the normal path. If we get here, still
        // do not repeat look on the 20-tick reminder — vanilla sends Pos, not PosRot.
        if (positionReminder >= POSITION_REMINDER_TICKS) {
            send(new ServerboundMovePlayerPacket.Pos(x, y, z, onGround, false));
            positionReminder = 0;
        }
        // Must be the last packet of the client tick: the server clears its per-tick movement
        // flags in ServerGamePacketListenerImpl.handleClientTickEnd.
        send(ServerboundClientTickEndPacket.INSTANCE);
        if (n % 200 == 0) {
            event("tick " + n + " pos=" + x + "," + y + "," + z
                    + " chunks=" + chunks.chunkCount() + " corrections=" + corrections.get());
        }
    }

    // ------------------------------------------------------------------ observation

    public HeadlessChunkStore chunks() {
        return chunks;
    }

    /** Attach the PlayerSim driver. Called after spawn so the sim can be seeded from the real position. */
    public void setMovement(HeadlessMovement driver) {
        this.movement = driver;
        if (live != null) {
            driver.setDriver(live);
        }
        if (spawnKnown) {
            // Ostinato: the course step overwrites this yaw before the packet; a live driver reads it first.
            driver.startAt(x, y, z, onGround, yRot, xRot);
        }
        event("movement driver attached (" + driver.status().trim().replace('\n', ' ') + ")");
    }

    public HeadlessMovement movement() {
        return movement;
    }

    void setReportedPosition(double nx, double ny, double nz, boolean ground, float yaw, float pitch) {
        this.x = nx;
        this.y = ny;
        this.z = nz;
        this.onGround = ground;
        // Ostinato: the idle reminder repeats the look the last movement packet actually sent.
        this.yRot = yaw;
        this.xRot = pitch;
    }

    public int playerId() {
        return playerId;
    }

    public boolean onGround() {
        return onGround;
    }

    public float yRot() {
        return yRot;
    }

    public float xRot() {
        return xRot;
    }

    public boolean spawnKnown() {
        return spawnKnown;
    }

    // Ostinato: vanilla 26.3 (protocol 777) wraps each send with ChunkBatchStart
    // (play id 12) and ChunkBatchFinished (play id 11). Paper 26.3-252 is the same
    // protocol, but Moonrise's RegionizedPlayerChunkLoader calls
    // PlayerChunkSender.sendChunk() per column and never emits those batch
    // packets. Waiting for ChunkBatchFinished would leave loadedSent false, so
    // the pathing host never attaches and PlayerSim never starts. Send
    // PlayerLoaded after the first decoded chunk, the same way the vanilla batch
    // path does after the first finished packet.
    private void maybeMarkPlayerLoaded() {
        if (loadedSent || state != State.PLAY || !spawnKnown) {
            return;
        }
        // Do not wait for a 3x3: Moonrise may have only the spawn column so far,
        // and the vanilla batch path also fires PlayerLoaded after the first
        // finished packet rather than a full neighborhood.
        if (chunks.chunkCount() < 1 && !batchFinished) {
            return;
        }
        // Ostinato: no PlayerInput here. A new LocalPlayer's lastSentInput is Input.EMPTY and sendChanges sends only a
        // change from it, so vanilla sends none for idle keys; the movement tick sends the first real change.
        send(new ServerboundPlayerLoadedPacket());
        loadedSent = true;
        event("player loaded (" + chunks.chunkCount() + " chunks, no ChunkBatchFinished)");
    }

    public boolean playerLoaded() {
        return loadedSent;
    }

    public boolean hostAttached() {
        return live != null;
    }

    /** Play session with a confirmed spawn. Chunks may still be arriving. */
    public boolean hostReady() {
        return state == State.PLAY && spawnKnown;
    }

    public int lastBlockChangeSequence() {
        return lastBlockChangeSequence;
    }

    /** The survival inventory mirror. Packets received before the host exists are queued on it. */
    public HeadlessInventory inventory() {
        return inventory;
    }

    RegistryAccess.Frozen registryAccess() {
        return registryAccess;
    }

    /**
     * Ostinato: vanilla's client body gets its attributes only from the server (handleUpdateAttributes: base value,
     * drop every modifier, add the sent ones as transient). The bot ignored the packet, so its attack speed stayed the
     * bare-hand 4.0 with a sword held: it swung every 5 ticks at a 0.4 server-side charge, did a third of the damage,
     * and died to the 3-zombie gate.
     */
    void applyAttributeUpdates(HeadlessPlayer body) {
        ClientboundUpdateAttributesPacket attrs;
        while ((attrs = pendingAttributes.poll()) != null) {
            for (ClientboundUpdateAttributesPacket.AttributeSnapshot snap : attrs.getValues()) {
                net.minecraft.world.entity.ai.attributes.AttributeInstance inst = body.getAttributes().getInstance(snap.attribute());
                if (inst == null) {
                    continue;
                }
                inst.setBaseValue(snap.base());
                inst.removeModifiers();
                for (net.minecraft.world.entity.ai.attributes.AttributeModifier mod : snap.modifiers()) {
                    inst.addTransientModifier(mod);
                }
            }
        }
    }

    HeadlessLiveDriver liveDriver() {
        return live;
    }

    private void notePlaceWorld() {
        HeadlessLiveDriver current = live;
        if (current != null) {
            current.noteWorldChange();
        }
    }

    private void notePlaceAck() {
        HeadlessLiveDriver current = live;
        if (current != null) {
            current.noteAck();
        }
    }

    /** Ostinato: a BlockUpdate for an open place prediction updates the server snapshot only. */
    private boolean absorbPredictedUpdate(net.minecraft.core.BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
        HeadlessLiveDriver current = live;
        return current != null && current.absorbServerBlockUpdate(pos, state);
    }

    /** Where stdin, commands.txt, and accepted whispers deliver operator lines that are not pathing. */
    public void setChatCommandListener(Consumer<String> listener) {
        this.chatCommands = listener;
    }

    /** Queue a goto / cancel / mine line for the tick thread. Never plans on the caller. */
    public void enqueuePathing(String line) {
        pathingLines.add(line);
    }

    public String pathingStatus() {
        HeadlessLiveDriver current = live;
        return current == null ? "not attached" : current.status();
    }

    /**
     * Ostinato: build the pathing body from the live connection. Idempotent. Movement is attached
     * on the next tick so idle physics keep running.
     */
    public void ensureHost() {
        BotContextScope.runWith(botContext, () -> {
            if (live != null) {
                if (agent != null && !agentAttached) {
                    attachAgentInternal();
                }
                return;
            }
            synchronized (hostLock) {
                if (live != null) {
                    if (agent != null && !agentAttached) {
                        attachAgentInternal();
                    }
                    return;
                }
                if (state != State.PLAY || !spawnKnown) {
                    throw new IllegalStateException("pathing host requires a spawned play session");
                }
                HeadlessLevel level = HeadlessLevel.create(chunks, registryAccess, dimension);
                level.bindEntityTracker(entities);
                level.setDifficulty(difficulty, difficultyLocked);
                hostLevel = level;
                HeadlessPlayer player = new HeadlessPlayer(level, new GameProfile(uuid, username));
                player.setId(playerId);
                player.setPos(x, y, z);
                player.setYRot(yRot);
                player.setXRot(xRot);
                player.setOnGround(onGround);
                player.setHealth(lastHealth);
                player.getFoodData().setFoodLevel(lastFood);
                player.getFoodData().setSaturation(lastSaturation);
                player.setAirSupply(lastAirSupply);
                player.experienceProgress = lastExpProgress;
                player.totalExperience = lastTotalExp;
                player.experienceLevel = lastExpLevel;
                inventory.bind(player);
                HeadlessLiveDriver created = new HeadlessLiveDriver(this, player, level);
                if (swarmLink != null) {
                    created.baritone().setSwarm(swarmLink);
                }
                botContext.setBaritone(created.baritone());
                if (movement != null) {
                    movement.setDriver(created);
                }
                live = created;
                event("pathing host attached at " + x + "," + y + "," + z);
                if (agent != null && !agentAttached) {
                    attachAgentInternal();
                }
            }
        });
    }

    private void attachAgentInternal() {
        IHeadlessAgent active = agent;
        if (active == null || agentAttached) {
            return;
        }
        agentAttached = true;
        active.onAttach(botContext, this);
    }

    public void closeHost() {
        BotContextScope.runWith(botContext, () -> {
            IHeadlessAgent active = agent;
            if (active != null && agentAttached) {
                try {
                    active.onShutdown();
                } catch (RuntimeException e) {
                    event("ERROR agent shutdown: " + e);
                }
                agentAttached = false;
            }
            HeadlessLiveDriver current = live;
            if (current != null) {
                current.close();
                live = null;
            }
            botContext.setBaritone(null);
            baritone.utils.pathing.SearchCache.releaseThreadLocal();
            baritone.pathing.calc.PiCheap.releaseThreadLocal();
            baritone.pathing.kinematic.BsiWorld.releaseThreadLocal();
        });
    }

    /**
     * Ostinato: A* on the test thread (and PlayerSim on the tick thread) leave
     * ThreadLocal memos. A later bot in the same JVM must not reuse them.
     */
    public static void resetSharedStateForTests() {
        baritone.utils.pathing.SearchCache.releaseThreadLocal();
        baritone.pathing.calc.PiCheap.releaseThreadLocal();
        baritone.pathing.kinematic.BsiWorld.releaseThreadLocal();
        baritone.pathing.RouteReuse.clear();
        baritone.api.utils.RayTraceUtils.fluidHandling = net.minecraft.world.level.ClipContext.Fluid.NONE;
        Thread.interrupted();
    }

    private void drainPathing() {
        String line;
        while ((line = pathingLines.poll()) != null) {
            try {
                HeadlessCommands.Parsed parsed = HeadlessCommands.parse(line);
                if (parsed == null) {
                    continue;
                }
                if (parsed.error() != null) {
                    System.err.println("[HeadlessBot] " + parsed.error());
                    event("pathing command rejected: " + parsed.error());
                    continue;
                }
                applyPathing(parsed);
            } catch (RuntimeException e) {
                System.err.println("[HeadlessBot] pathing command failed: " + e.getMessage());
                event("pathing command failed: " + e.getMessage());
            }
        }
    }

    private void applyPathing(HeadlessCommands.Parsed parsed) {
        switch (parsed.kind()) {
            case CANCEL -> {
                if (live != null) {
                    live.cancel();
                    event("pathing cancelled");
                }
            }
            case GOTO -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.gotoBlock(parsed.x(), parsed.y(), parsed.z());
                event("goto " + parsed.x() + " " + parsed.y() + " " + parsed.z());
                System.out.println("[HeadlessPathing] goto " + parsed.x() + " " + parsed.y() + " " + parsed.z());
            }
            case GOTO_XZ -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.gotoXZ(parsed.x(), parsed.z());
                event("goto_xz " + parsed.x() + " " + parsed.z());
                System.out.println("[HeadlessPathing] goto_xz " + parsed.x() + " " + parsed.z());
            }
            case MINE -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.mine(parsed.text());
                event("mine " + parsed.text());
                System.out.println("[HeadlessPathing] mine " + parsed.text() + " " + live.status());
            }
            case MINE_AT -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.mineAt(parsed.x(), parsed.y(), parsed.z());
                event("mine_at " + parsed.x() + " " + parsed.y() + " " + parsed.z());
            }
            case PLACE -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.place(parsed.x(), parsed.y(), parsed.z(), parsed.text());
                event("place " + parsed.x() + " " + parsed.y() + " " + parsed.z()
                        + (parsed.text().isEmpty() ? "" : " " + parsed.text()));
                System.out.println("[HeadlessPlace] place " + parsed.x() + " " + parsed.y() + " " + parsed.z()
                        + (parsed.text().isEmpty() ? "" : " " + parsed.text()));
            }
            case KILL -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.kill(parsed.text());
                event("kill " + (parsed.text().isEmpty() ? "(monsters)" : parsed.text()));
                System.out.println("[HeadlessCombat] kill " + (parsed.text().isEmpty() ? "(monsters)" : parsed.text()));
            }
            case PVP -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.pvp(parsed.text());
                event("pvp " + parsed.text());
                System.out.println("[HeadlessPvp] pvp " + parsed.text());
            }
            case CRAFT, SMELT, CHEST, DROP, PICKUP, EQUIP -> {
                ensureHost();
                ensureMovement();
                live.sync(movement);
                live.container(parsed);
                event(parsed.kind().name().toLowerCase() + " " + parsed.text());
            }
            default -> System.err.println("[HeadlessBot] not a pathing command: " + parsed.kind());
        }
    }

    private void ensureMovement() {
        if (movement == null) {
            setMovement(new HeadlessMovement(new HeadlessBlockStateInterface(chunks), List.of()));
        } else if (live != null) {
            movement.setDriver(live);
            if (!movement.started() && spawnKnown) {
                movement.startAt(x, y, z, onGround, yRot, xRot);
            }
        }
    }

    public HeadlessTabList tabList() {
        return tabList;
    }

    public HeadlessTeams teams() {
        return teams;
    }

    public HeadlessEntityTracker entities() {
        return entities;
    }

    // ------------------------------------------------------------------ IHeadlessHost

    @Override
    public String botId() {
        return botContext.botId();
    }

    @Override
    public Player player() {
        HeadlessLiveDriver current = live;
        return current == null ? null : current.player();
    }

    @Override
    public Level level() {
        HeadlessLiveDriver current = live;
        return current == null ? null : current.player().level();
    }

    @Override
    public IBaritone baritone() {
        HeadlessLiveDriver current = live;
        return current == null ? null : current.baritone();
    }

    @Override
    public IPlayerContext playerContext() {
        HeadlessLiveDriver current = live;
        return current == null ? null : current.context();
    }

    @Override
    public IPlayerController playerController() {
        HeadlessLiveDriver current = live;
        return current == null ? null : current.controller();
    }

    @Override
    public Iterable<Entity> worldEntities() {
        return entities.commonEntities();
    }

    @Override
    public boolean isChunkLoaded(int cx, int cz) {
        return chunks.isChunkLoaded(cx, cz);
    }

    @Override
    public long tickCount() {
        return ticks.get();
    }

    @Override
    public void sendChat(String message) {
        if (message == null || message.isEmpty() || state != State.PLAY) {
            return;
        }
        if (message.startsWith("/")) {
            String cmd = message.substring(1);
            if (!cmd.isEmpty()) {
                send(new ServerboundChatCommandPacket(cmd));
            }
            return;
        }
        send(new ServerboundChatPacket(message, Instant.now(), 0L, Optional.empty(),
                new LastSeenMessages.Update(0, new BitSet(20), LastSeenMessages.Update.IGNORE_CHECKSUM)));
    }

    @Override
    public void setChatReceiveListener(Consumer<String> listener) {
        this.chatReceiveListener = listener;
    }

    @Override
    public double mouseSensitivity() {
        return 0.5;
    }

    @Override
    public void setInputState(boolean forward, boolean back, boolean left, boolean right,
                              boolean jump, boolean sneak, boolean sprint) {
        HeadlessLiveDriver current = live;
        if (current == null) {
            return;
        }
        var io = current.baritone().getInputOverrideHandler();
        io.setInputForceState(baritone.api.utils.input.Input.MOVE_FORWARD, forward);
        io.setInputForceState(baritone.api.utils.input.Input.MOVE_BACK, back);
        io.setInputForceState(baritone.api.utils.input.Input.MOVE_LEFT, left);
        io.setInputForceState(baritone.api.utils.input.Input.MOVE_RIGHT, right);
        io.setInputForceState(baritone.api.utils.input.Input.JUMP, jump);
        io.setInputForceState(baritone.api.utils.input.Input.SNEAK, sneak);
        io.setInputForceState(baritone.api.utils.input.Input.SPRINT, sprint);
    }

    @Override
    public void setInputOverride(baritone.api.utils.input.Input key, boolean pressed) {
        HeadlessLiveDriver current = live;
        if (current != null) {
            current.baritone().getInputOverrideHandler().setInputForceState(key, pressed);
        }
    }

    @Override
    public boolean isInputPressed(baritone.api.utils.input.Input key) {
        HeadlessLiveDriver current = live;
        return current != null && current.baritone().getInputOverrideHandler().isInputForcedDown(key);
    }

    @Override
    public void clickContainerSlot(int containerId, int slot, int button, String clickType) {
        HeadlessLiveDriver current = live;
        if (current == null) {
            return;
        }
        ContainerInput type = ContainerInput.PICKUP;
        if (clickType != null && !clickType.isBlank()) {
            String norm = clickType.trim().toUpperCase(Locale.ROOT);
            if ("SHIFT_CLICK".equals(norm) || "QUICK_MOVE".equals(norm)) {
                type = ContainerInput.QUICK_MOVE;
            } else {
                try {
                    type = ContainerInput.valueOf(norm);
                } catch (IllegalArgumentException ignored) {
                    type = ContainerInput.PICKUP;
                }
            }
        }
        current.controller().windowClick(containerId, slot, button, type, current.player());
    }

    @Override
    public void clickContainerButton(int containerId, int buttonId) {
        HeadlessLiveDriver current = live;
        if (current != null) {
            current.controller().clickButton(containerId, buttonId);
        }
    }

    @Override
    public void closeContainer() {
        inventory.closeContainer();
    }

    @Override
    public void respawn() {
        send(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
    }

    @Override
    public Path configDir() {
        return botContext.configDir();
    }

    @Override
    public void requestStop() {
        this.stopRequested = true;
    }

    @Override
    public HitResult rayTrace(double reach, boolean includeFluids) {
        HeadlessLiveDriver current = live;
        if (current == null) {
            return null;
        }
        ClipContext.Fluid prev = RayTraceUtils.currentFluidHandling();
        try {
            RayTraceUtils.setFluidHandling(includeFluids ? ClipContext.Fluid.ANY : ClipContext.Fluid.NONE);
            HeadlessPlayer body = current.player();
            return RayTraceUtils.rayTraceTowards(body, new Rotation(body.getYRot(), body.getXRot()), reach);
        } finally {
            RayTraceUtils.setFluidHandling(prev);
        }
    }

    public State state() {
        return state;
    }

    public String disconnectReason() {
        return disconnectReason;
    }

    public boolean isConnected() {
        return state != State.DISCONNECTED && transport.isConnected();
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public long corrections() {
        return corrections.get();
    }

    public long ticks() {
        return ticks.get();
    }

    public long packetsIn() {
        return packetsIn.get();
    }

    public long packetsOut() {
        return packetsOut.get();
    }

    public String username() {
        return username;
    }

    public UUID uuid() {
        return uuid;
    }

    public float health() {
        HeadlessPlayer body = inventory.player();
        return body != null ? body.getHealth() : lastHealth;
    }

    int lastAirSupply() {
        return lastAirSupply;
    }

    boolean hasActiveAgent() {
        return agent != null;
    }

    public int food() {
        HeadlessPlayer body = inventory.player();
        return body != null ? body.getFoodData().getFoodLevel() : lastFood;
    }

    public float saturation() {
        HeadlessPlayer body = inventory.player();
        return body != null ? body.getFoodData().getSaturationLevel() : lastSaturation;
    }

    public float maxHealth() {
        HeadlessPlayer body = inventory.player();
        return body != null ? body.getMaxHealth() : 20.0f;
    }

    /** Dead: no health, or killed and not yet respawned by the server. */
    public boolean isDead() {
        return awaitingRespawn || health() <= 0.0f;
    }

    /** Ostinato: a combat model (ICombatModel) the arena puts in force for this bot's next fights, or null. */
    private volatile Object combatModel;

    public Object combatModel() {
        return combatModel;
    }

    public void setCombatModel(Object combatModel) {
        this.combatModel = combatModel;
    }

    /** Ostinato: the kit name the arena gave this bot for its tuning context (ICombatWorld.kitLabel), or null. */
    private volatile String kitLabel;

    public String kitLabel() {
        return kitLabel;
    }

    public void setKitLabel(String kitLabel) {
        this.kitLabel = kitLabel;
    }

    /** Ostinato: the A/B traits the arena gave this bot (ICombatWorld.traits); an immutable set, empty by default. */
    private volatile java.util.Set<String> traits = java.util.Set.of();

    public java.util.Set<String> traits() {
        return traits;
    }

    public void setTraits(java.util.Set<String> traits) {
        this.traits = traits == null ? java.util.Set.of() : java.util.Set.copyOf(traits);
    }

    /** Ostinato: the fleet's shared learner (a FleetSpsa) this bot's fights tune, or null. */
    private volatile Object fleetTuning;

    public Object fleetTuning() {
        return fleetTuning;
    }

    public void setFleetTuning(Object fleetTuning) {
        this.fleetTuning = fleetTuning;
    }

    /** Ostinato: how many times the server has told this bot it died (PlayerCombatKill for its own id). */
    public int deaths() {
        return deaths.get();
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public String dimension() {
        return dimension == null ? "" : dimension;
    }

    public char dimensionChar() {
        String d = dimension();
        if (d.contains("nether")) {
            return 'n';
        }
        if (d.contains("end")) {
            return 'e';
        }
        if (d.contains("overworld") || !d.isEmpty()) {
            return 'o';
        }
        return '?';
    }

    public baritone.swarm.center.feed.BotFeed.Route pathRoute() {
        HeadlessLiveDriver current = live;
        return current != null ? current.pathRouteSnapshot() : baritone.swarm.center.feed.BotFeed.Route.IDLE;
    }

    public long lastPathMs() {
        HeadlessLiveDriver current = live;
        return current != null ? current.lastPathMs() : -1L;
    }

    public String processName() {
        String task = currentTask();
        if (task != null && !task.isBlank() && !task.startsWith("pathing=idle") && !"idle".equalsIgnoreCase(task) && !"not attached".equalsIgnoreCase(task)) {
            return task;
        }
        HeadlessLiveDriver current = live;
        return current != null ? current.processName() : "idle";
    }

    public IHeadlessAgent agent() {
        return agent;
    }

    public String currentTask() {
        IHeadlessAgent active = agent;
        if (active != null && agentAttached) {
            try {
                String task = active.currentTask();
                if (task != null && !task.isBlank()) {
                    return task;
                }
            } catch (RuntimeException ignored) {
            }
        }
        return pathingStatus();
    }

    public void setOutboundObserver(Consumer<net.minecraft.network.protocol.Packet<?>> observer) {
        this.outboundObserver = observer;
    }

    public void dispatchAgentCommand(String command) {
        if (command == null || command.isBlank()) {
            return;
        }
        String trimmed = command.trim();
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1).trim();
        }
        if (trimmed.isEmpty()) {
            return;
        }
        IHeadlessAgent active = agent;
        if ("stop".equalsIgnoreCase(trimmed) || "cancel".equalsIgnoreCase(trimmed) || "@stop".equalsIgnoreCase(trimmed)) {
            enqueuePathing("cancel");
            if (active != null) {
                active.onCommand("@stop");
            }
            return;
        }
        if (active != null && trimmed.startsWith("@")) {
            active.onCommand(trimmed);
            return;
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length == 3 && "goto".equalsIgnoreCase(parts[0])) {
            try {
                int gx = Integer.parseInt(parts[1]);
                int gz = Integer.parseInt(parts[2]);
                enqueuePathing("goto_xz " + gx + " " + gz);
                return;
            } catch (NumberFormatException ignored) {
                // Fall through to normal pathing parser error reporting
            }
        }
        enqueuePathing(trimmed);
    }

    private void handleHelloPacket(ClientboundHelloPacket hello) {
        try {
            javax.crypto.SecretKey secretKey = net.minecraft.util.Crypt.generateSecretKey();
            java.security.PublicKey publicKey = hello.getPublicKey();
            String serverHash = new java.math.BigInteger(
                    net.minecraft.util.Crypt.digestData(hello.getServerId(), publicKey, secretKey)).toString(16);
            javax.crypto.Cipher decryptCipher = net.minecraft.util.Crypt.getCipher(
                    javax.crypto.Cipher.DECRYPT_MODE, secretKey);
            javax.crypto.Cipher encryptCipher = net.minecraft.util.Crypt.getCipher(
                    javax.crypto.Cipher.ENCRYPT_MODE, secretKey);
            net.minecraft.network.protocol.login.ServerboundKeyPacket keyPacket =
                    new net.minecraft.network.protocol.login.ServerboundKeyPacket(
                            secretKey, publicKey, hello.getChallenge());
            if (!hello.shouldAuthenticate()) {
                transport.sendWithEncryption(keyPacket, decryptCipher, encryptCipher);
                return;
            }
            if (accessToken.isBlank()) {
                String msg = "server requested online-mode authentication but no accessToken was provided for " + username;
                transport.disconnect(msg);
                onDisconnect(msg);
                return;
            }
            Thread authThread = new Thread(() -> authenticateAndEnableEncryption(
                    serverHash, keyPacket, decryptCipher, encryptCipher), "headless-auth-" + username);
            authThread.setDaemon(true);
            authThread.start();
        } catch (net.minecraft.util.CryptException | RuntimeException e) {
            String msg = "encryption setup failed: " + e.getMessage();
            transport.disconnect(msg);
            onDisconnect(msg);
        }
    }

    private void authenticateAndEnableEncryption(
            String serverHash,
            net.minecraft.network.protocol.login.ServerboundKeyPacket keyPacket,
            javax.crypto.Cipher decryptCipher,
            javax.crypto.Cipher encryptCipher) {
        try {
            com.google.gson.JsonObject payload = new com.google.gson.JsonObject();
            payload.addProperty("accessToken", accessToken);
            payload.addProperty("selectedProfile", uuid.toString().replace("-", ""));
            payload.addProperty("serverId", serverHash);
            String url = System.getProperty(
                    "ostinato.sessionServerUrl",
                    "https://sessionserver.mojang.com/session/minecraft/join");
            java.net.http.HttpClient client = java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(10))
                    .build();
            java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload.toString()))
                    .build();
            java.net.http.HttpResponse<String> resp = client.send(
                    req, java.net.http.HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                transport.sendWithEncryption(keyPacket, decryptCipher, encryptCipher);
                return;
            }
            String msg = "sessionserver join failed (HTTP " + resp.statusCode() + ")";
            transport.disconnect(msg);
            onDisconnect(msg);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String msg = "sessionserver join error: " + e.getMessage();
            transport.disconnect(msg);
            onDisconnect(msg);
        }
    }

    public String status() {
        StringBuilder sb = new StringBuilder();
        sb.append("state=").append(state)
                .append(" user=").append(username)
                .append(" connected=").append(isConnected())
                .append(" disconnectReason=").append(disconnectReason)
                .append("\nplayerId=").append(playerId)
                .append(" dimension=").append(dimension)
                .append(" pos=").append(x).append(',').append(y).append(',').append(z)
                .append(" rot=").append(yRot).append(',').append(xRot)
                .append(" onGround=").append(onGround)
                .append("\ncompression=").append(compressionThreshold)
                .append(" chunkCenter=").append(chunkCenterX).append(',').append(chunkCenterZ)
                .append(" chunkRadius=").append(chunkRadius)
                .append("\nticks=").append(ticks.get())
                .append(" packetsIn=").append(packetsIn.get())
                .append(" packetsOut=").append(packetsOut.get())
                .append(" keepAlives=").append(keepAlives.get())
                .append(" corrections=").append(corrections.get())
                .append(" spawnTeleports=").append(spawnTeleports)
                .append("\nregistryDataPackets=").append(registryDataPackets.get())
                .append(" tagRegistriesApplied=").append(tagRegistriesApplied.get())
                .append(" chunkBatchReplies=").append(chunkBatchReplies.get())
                .append("\nchunks=").append(chunks.chunkCount())
                .append(" loadedChunks=").append(chunks.loadedChunks())
                .append(" decodedSections=").append(chunks.decodedSections())
                .append(" blockUpdates=").append(chunks.blockUpdates())
                .append(" forgotten=").append(chunks.forgottenChunks())
                .append(" minSection=").append(chunks.minSection())
                .append(" expectedSections=").append(chunks.expectedSections())
                .append("\nunhandled=").append(unhandled.get()).append(' ');
        synchronized (unhandledTypes) {
            sb.append(new LinkedHashMap<>(unhandledTypes));
        }
        sb.append("\nevents:\n");
        synchronized (events) {
            int from = Math.max(0, events.size() - 25);
            for (int i = from; i < events.size(); i++) {
                sb.append("  ").append(events.get(i)).append('\n');
            }
        }
        sb.append("pathing: ").append(pathingStatus()).append('\n');
        HeadlessMovement driver = movement;
        if (driver != null) {
            sb.append("movement:\n").append(driver.status());
            List<String> lines = driver.log();
            int from = Math.max(0, lines.size() - 60);
            for (int i = from; i < lines.size(); i++) {
                sb.append("  ").append(lines.get(i)).append('\n');
            }
        }
        return sb.toString();
    }

    void event(String text) {
        synchronized (events) {
            events.add(text);
        }
        System.out.println("[HeadlessBot " + username + "] " + text);
    }
}

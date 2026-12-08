/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package baritone.headless.inprocess;

import baritone.headless.HeadlessTickScheduler;
import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.Lifecycle;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.local.LocalAddress;
import net.minecraft.SharedConstants;
import net.minecraft.commands.Commands;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.WorldLoader;
import net.minecraft.server.WorldStem;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.dedicated.DedicatedServerProperties;
import net.minecraft.server.dedicated.DedicatedServerSettings;
import net.minecraft.server.jsonrpc.JsonRpc;
import net.minecraft.server.jsonrpc.ManagementServer;
import net.minecraft.server.network.EventLoopGroupHolder;
import net.minecraft.server.network.MemoryServerHandshakePacketListenerImpl;
import net.minecraft.server.notifications.NotificationManager;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.util.Util;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.worldupdate.UpgradeProgress;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.storage.LevelDataAndDimensions;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;
import net.minecraft.world.level.storage.PrimaryLevelData;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Ostinato fast lane, stage 1: the vanilla 26.3 dedicated server, unmodified, run inside the fleet JVM the way the
 * client runs its integrated server. Bots join over Netty's in-memory channel instead of TCP, and the server's tick
 * loop, instead of sleeping until the next 50 ms boundary, runs one {@link ArenaLockstep} round: every bot ticks once
 * per server tick, as fast as the CPU allows.
 *
 * <p>What is not vanilla is only the glue: this boot sequence (written after reading the server's own start-up order,
 * public API only), the memory acceptor (vanilla's integrated-server acceptor plus a {@link LockstepLink} at the head
 * of each pipeline) and {@link #waitUntilNextTick()}. Game logic, packet handling and commands are the server's own.
 *
 * <p>Known differences from a Paper server over TCP, all from vanilla's own memory-connection paths: no compression
 * and no encryption (offline mode either way), and chunks are sent without the client-acknowledged batch rate limit.
 * A connection whose packet handler throws crashes the server (vanilla treats a memory connection as the owner's)
 * where TCP would kick that one player. The player-list files (ops, whitelist, bans) are written to the working
 * directory, as a dedicated server writes them.
 */
public final class ArenaServer extends DedicatedServer {

    /** Defaults for an arena: offline, no TCP or RCON left open, never paused or watchdogged. */
    public static final Map<String, String> ARENA_DEFAULTS = defaults();

    private final ArenaLockstep lockstep;
    private final Map<LocalAddress, LockstepLink> waiting = new ConcurrentHashMap<>();
    private final AtomicLong joins = new AtomicLong();
    private final CompletableFuture<ArenaServer> started = new CompletableFuture<>();
    private volatile Channel memory;

    private ArenaServer(Thread thread, LevelStorageSource.LevelStorageAccess access, PackRepository packs, WorldStem stem,
                        DedicatedServerSettings settings, Services services, ManagementServer rpc,
                        NotificationManager notifications, HeadlessTickScheduler scheduler) {
        super(thread, access, packs, stem, Optional.empty(), settings, DataFixers.getDataFixer(), services, rpc,
                notifications);
        this.lockstep = ArenaLockstep.of(EventLoopGroupHolder.local().eventLoopGroup(), scheduler);
    }

    /** The round coordinator: the arena's clock ({@link ArenaLockstep#nowMs()}) and its timed tasks. */
    public ArenaLockstep lockstep() {
        return lockstep;
    }

    @Override
    protected boolean initServer() throws IOException {
        boolean ok;
        try {
            ok = super.initServer();
        } catch (IOException | RuntimeException e) {
            started.completeExceptionally(e);
            throw e;
        }
        if (!ok) {
            started.completeExceptionally(new IllegalStateException("the arena server did not initialise"));
            return false;
        }
        // Ostinato: bots join in memory only; nothing outside this JVM can reach the arena.
        getConnection().stopTcpServerListener();
        EventLoopGroupHolder local = EventLoopGroupHolder.local();
        memory = new ServerBootstrap()
                .channel(local.serverChannelCls())
                .group(local.eventLoopGroup())
                .childHandler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        accept(channel);
                    }
                })
                .localAddress(LocalAddress.ANY)
                .bind().syncUninterruptibly().channel();
        started.complete(this);
        return true;
    }

    /** Vanilla's memory acceptor, with the joining bot's lockstep link at the head of the server end. */
    private void accept(Channel channel) {
        LockstepLink link = waiting.remove(channel.remoteAddress());
        if (link == null) {
            channel.close(); // only bots this arena connected itself may join
            return;
        }
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        connection.setListenerForServerboundHandshake(new MemoryServerHandshakePacketListenerImpl(this, connection));
        getConnection().getConnections().add(connection);
        ChannelPipeline pipeline = channel.pipeline();
        Connection.configureInMemoryPipeline(pipeline, PacketFlow.SERVERBOUND);
        pipeline.addFirst(LockstepLink.NAME, link.serverEnd);
        connection.configurePacketHandler(pipeline);
    }

    /**
     * Connects a bot's client-side {@link Connection} to this arena in memory, its traffic held by {@code link}. Call
     * {@link Connection#initiateServerboundPlayConnection} on the result as over TCP; it runs once connected.
     */
    public Connection connect(String botName, LockstepLink link) {
        Channel server = memory;
        if (server == null) throw new IllegalStateException("the arena has not started");
        LocalAddress self = new LocalAddress("ostinato-bot-" + botName + "-" + joins.incrementAndGet());
        waiting.put(self, link);
        lockstep.add(link);
        Connection connection = new Connection(PacketFlow.CLIENTBOUND);
        EventLoopGroupHolder local = EventLoopGroupHolder.local();
        new Bootstrap()
                .group(local.eventLoopGroup())
                .channel(local.channelCls())
                .handler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        ChannelPipeline pipeline = channel.pipeline();
                        Connection.configureInMemoryPipeline(pipeline, PacketFlow.CLIENTBOUND);
                        pipeline.addFirst(LockstepLink.NAME, link.botEnd);
                        connection.configurePacketHandler(pipeline);
                    }
                })
                .connect(server.localAddress(), self)
                .addListener(f -> {
                    if (!f.isSuccess()) waiting.remove(self);
                });
        return connection;
    }

    /**
     * Instead of sleeping to the next 50 ms boundary: queued tasks, one lockstep round, queued tasks again. With no bot
     * connected the round still runs (an academy that scales the fleet steps there) and the server then waits 50 ms of
     * wall time, so an empty arena does not spin a core.
     */
    @Override
    protected void waitUntilNextTick() {
        runAllTasks();
        lockstep.round(getTickCount());
        if (lockstep.links() == 0) {
            // not super's wait: running ahead has put vanilla's next-tick deadline far in the future
            java.util.concurrent.locks.LockSupport.parkNanos(ArenaLockstep.TICK_MS * 1_000_000L);
        }
        runAllTasks();
    }

    @Override
    protected void onServerExit() {
        Channel server = memory;
        if (server != null) server.close().awaitUninterruptibly(5, TimeUnit.SECONDS);
        super.onServerExit();
    }

    /** Completes once the world is loaded and the memory acceptor is bound; fails if start-up fails. */
    public CompletableFuture<ArenaServer> started() {
        return started;
    }

    /**
     * Boots a vanilla dedicated server from {@code dir} (created if missing: server.properties, the world, the user
     * cache) inside this JVM. {@code overrides} are written over {@link #ARENA_DEFAULTS} into server.properties; the
     * port, RCON and query keys are forced off whatever is given. Returns once the server thread is running; wait on
     * {@link #started()} before connecting bots.
     */
    public static ArenaServer boot(Path dir, Map<String, String> overrides, HeadlessTickScheduler scheduler)
            throws Exception {
        Files.createDirectories(dir);
        Path propsFile = dir.resolve("server.properties");
        writeProperties(propsFile, merged(readProperties(propsFile), overrides));

        SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        net.minecraft.server.Bootstrap.validate();
        DedicatedServerSettings settings = new DedicatedServerSettings(propsFile);
        settings.forceSave();
        DedicatedServerProperties props = settings.getProperties();
        RegionFileVersion.configure(props.regionFileComression);

        Services services = Services.create(MinecraftServicesDiscoveryService.create(Proxy.NO_PROXY), dir.toFile());
        NotificationManager notifications = new NotificationManager();
        ManagementServer rpc = JsonRpc.create(settings, notifications);
        LevelStorageSource.LevelStorageAccess access =
                LevelStorageSource.createDefault(dir).validateAndCreateAccess(props.levelName);
        Dynamic<?> levelTag = null;
        if (access.hasWorldData()) {
            Dynamic<?> unfixed = access.getUnfixedDataTagWithFallback();
            LevelSummary summary = access.fixAndGetSummaryFromTag(unfixed);
            if (summary.requiresManualConversion() || !summary.isCompatible()) {
                throw new IllegalStateException("arena world " + dir.resolve(props.levelName)
                        + " was made by an incompatible version");
            }
            levelTag = DataFixers.getFileFixer().fix(access, unfixed, new UpgradeProgress(notifications));
        }
        PackRepository packs = ServerPacksSource.createPackRepository(access);
        WorldStem stem = loadStem(props, levelTag, packs, access);
        access.saveDataTag(stem.worldDataAndGenSettings().data());

        return MinecraftServer.spin(thread -> {
            ArenaServer server = new ArenaServer(thread, access, packs, stem, settings, services, rpc, notifications,
                    scheduler);
            notifications.setServer(server);
            return server;
        });
    }

    private static WorldStem loadStem(DedicatedServerProperties props, Dynamic<?> levelTag, PackRepository packs,
                                      LevelStorageSource.LevelStorageAccess access) throws Exception {
        boolean create = levelTag == null;
        WorldDataConfiguration dataConfig = create
                ? new WorldDataConfiguration(props.initialDataPackConfiguration, FeatureFlags.DEFAULT_FLAGS)
                : LevelStorageSource.readDataConfig(levelTag);
        WorldLoader.InitConfig config = new WorldLoader.InitConfig(
                new WorldLoader.PackConfig(packs, dataConfig, false, create),
                Commands.CommandSelection.DEDICATED, props.functionPermissions);
        Dynamic<?> tag = levelTag;
        return Util.blockUntilDone(executor -> WorldLoader.load(config, context -> {
            Registry<LevelStem> datapackDims = context.datapackDimensions().lookupOrThrow(Registries.LEVEL_STEM);
            if (tag != null) {
                LevelDataAndDimensions loaded = LevelStorageSource.getLevelDataAndDimensions(access, tag,
                        context.dataConfiguration(), datapackDims, context.datapackWorldRegistries());
                return new WorldLoader.DataLoadOutput<>(loaded.worldDataAndGenSettings(),
                        loaded.dimensions().dimensionsRegistryAccess());
            }
            LevelSettings level = new LevelSettings(props.levelName, props.gameMode.get(),
                    new LevelSettings.DifficultySettings(props.difficulty.get(), props.hardcore, false), false,
                    context.dataConfiguration());
            WorldDimensions dims = props.createDimensions(context.datapackWorldRegistries());
            WorldDimensions.Complete baked = dims.bake(datapackDims);
            Lifecycle lifecycle = baked.lifecycle().add(context.datapackWorldRegistries().allRegistriesLifecycle());
            PrimaryLevelData data = new PrimaryLevelData(level, baked.specialWorldProperty(), lifecycle);
            return new WorldLoader.DataLoadOutput<>(
                    new LevelDataAndDimensions.WorldDataAndGenSettings(data,
                            new WorldGenSettings(props.worldOptions, dims)),
                    baked.dimensionsRegistryAccess());
        }, WorldStem::new, Util.backgroundExecutor(), executor)).get();
    }

    private static Map<String, String> defaults() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("online-mode", "false");
        m.put("enforce-secure-profile", "false");
        m.put("difficulty", "easy");
        m.put("max-players", "512");
        m.put("spawn-protection", "0");
        m.put("pause-when-empty-seconds", "0");
        m.put("max-tick-time", "-1");
        m.put("level-type", "minecraft:flat");
        m.put("generate-structures", "false");
        m.put("spawn-monsters", "false");
        m.put("view-distance", "6");
        m.put("simulation-distance", "6");
        m.put("network-compression-threshold", "-1");
        m.put("player-idle-timeout", "0");
        m.put("white-list", "false");
        m.put("sync-chunk-writes", "false");
        return Map.copyOf(m);
    }

    /** Arena defaults, then the file's own values, then the caller's; ports always loopback-only and RCON off. */
    static Map<String, String> merged(Map<String, String> file, Map<String, String> overrides) {
        Map<String, String> m = new LinkedHashMap<>(ARENA_DEFAULTS);
        m.putAll(file);
        if (overrides != null) m.putAll(overrides);
        m.put("server-ip", "127.0.0.1");
        m.put("server-port", "0"); // bound for a moment by vanilla's start-up, then closed
        m.put("enable-rcon", "false");
        m.put("enable-query", "false");
        m.put("management-server-enabled", "false");
        return m;
    }

    private static Map<String, String> readProperties(Path file) throws IOException {
        Map<String, String> m = new LinkedHashMap<>();
        if (!Files.exists(file)) return m;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        for (String k : p.stringPropertyNames()) m.put(k, p.getProperty(k));
        return m;
    }

    private static void writeProperties(Path file, Map<String, String> values) throws IOException {
        Properties p = new Properties();
        values.forEach((k, v) -> p.setProperty(k, v));
        try (OutputStream out = Files.newOutputStream(file)) {
            p.store(out, "Ostinato in-process arena");
        }
    }
}

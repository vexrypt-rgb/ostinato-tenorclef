/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package baritone.headless;

import baritone.api.headless.IHeadlessAgentFactory;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.network.EventLoopGroupHolder;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.ServiceLoader;

/**
 * Single-JVM multi-instance headless launcher.
 * Runs N independent {@link HeadlessBot} instances sharing one frozen {@link RegistryAccess}
 * and one Netty {@link EventLoopGroupHolder} while keeping per-bot {@code Settings},
 * {@code AltoClefSettings}, config directories, and {@link baritone.context.BotContext} isolated.
 *
 * <p>Supports interactive stdin fleet control, an optional {@code 127.0.0.1} HTTP/WebSocket control
 * endpoint ({@code --control-port}), and per-bot credential loading ({@code --accounts-file}).
 */
public final class HeadlessMultiLauncher {

    private HeadlessMultiLauncher() {
    }

    /** The in-process arena's world when no {@code --arena-rule} is given: the training Paper server's rules. */
    static final List<String> DEFAULT_ARENA_RULES = List.of(
            "gamerule spawn_mobs false",
            "gamerule spawn_monsters false",
            "gamerule advance_time false",
            "gamerule advance_weather false",
            "time set noon",
            "weather clear");

    /**
     * {@code --arena-jitter} default: see {@link baritone.headless.inprocess.LockstepLink}. Exact lockstep (0) let two
     * mirrored uhc bots fall into the same shield/axe swap loop every round, 23 of 60 fights undecided against none on
     * Paper; at 0.25 all 60 were decided (headless-bot-logs/pvp/fast-lane/ab-20261208).
     */
    static final double DEFAULT_ARENA_JITTER = 0.25;

    public static void main(String[] args) throws Exception {
        int requestedBots = 1;
        boolean botsExplicit = false;
        String host = "127.0.0.1";
        int port = 25565;
        String prefix = "Bot";
        Path configRoot = Path.of("headless-bots");
        Path accountsFile = null;
        int controlPort = -1;
        boolean enableStdin = true;
        int seconds = 30;
        long staggerMs = 200L;
        int tickThreads = 4;
        boolean withTenorClef = false;
        String swarmLeader = null;
        boolean swarmAuto = false;
        // Ostinato: --server inprocess runs vanilla 26.3's own server in this JVM (baritone.headless.inprocess)
        String serverMode = "remote";
        Path arenaDir = Path.of("arena-server");
        List<String> arenaRules = new ArrayList<>();
        java.util.Map<String, String> arenaProps = new java.util.LinkedHashMap<>();
        double arenaJitter = DEFAULT_ARENA_JITTER;
        long arenaSeed = 0L;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--bots" -> {
                    requestedBots = Integer.parseInt(requireValue(args, ++i, "--bots"));
                    botsExplicit = true;
                }
                case "--host" -> host = requireValue(args, ++i, "--host");
                case "--port" -> port = Integer.parseInt(requireValue(args, ++i, "--port"));
                case "--prefix" -> prefix = requireValue(args, ++i, "--prefix");
                case "--config-root", "--config-dir" -> configRoot = Path.of(requireValue(args, ++i, arg));
                case "--accounts-file" -> accountsFile = Path.of(requireValue(args, ++i, "--accounts-file"));
                case "--control-port" -> controlPort = Integer.parseInt(requireValue(args, ++i, "--control-port"));
                case "--no-stdin" -> enableStdin = false;
                case "--seconds" -> seconds = Integer.parseInt(requireValue(args, ++i, "--seconds"));
                case "--stagger-ms" -> staggerMs = Long.parseLong(requireValue(args, ++i, "--stagger-ms"));
                case "--tick-threads" -> tickThreads = Integer.parseInt(requireValue(args, ++i, "--tick-threads"));
                case "--with-tenorclef" -> withTenorClef = true;
                case "--swarm-leader" -> swarmLeader = requireValue(args, ++i, "--swarm-leader");
                case "--swarm-auto" -> swarmAuto = true;
                case "--server" -> serverMode = requireValue(args, ++i, "--server").toLowerCase(Locale.ROOT);
                case "--arena-dir" -> arenaDir = Path.of(requireValue(args, ++i, "--arena-dir"));
                case "--arena-rule" -> arenaRules.add(requireValue(args, ++i, "--arena-rule"));
                case "--arena-jitter" -> arenaJitter = Double.parseDouble(requireValue(args, ++i, "--arena-jitter"));
                case "--arena-seed" -> arenaSeed = Long.parseLong(requireValue(args, ++i, "--arena-seed"));
                case "--arena-prop" -> {
                    String kv = requireValue(args, ++i, "--arena-prop");
                    int eq = kv.indexOf('=');
                    if (eq <= 0) throw new IllegalArgumentException("--arena-prop wants key=value, not " + kv);
                    arenaProps.put(kv.substring(0, eq).trim(), kv.substring(eq + 1).trim());
                }
                case "--help", "-h" -> {
                    printUsage();
                    return;
                }
                default -> throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }

        if (!serverMode.equals("remote") && !serverMode.equals("inprocess")) {
            throw new IllegalArgumentException("--server is remote or inprocess, not " + serverMode);
        }
        boolean inProcess = serverMode.equals("inprocess");
        if (inProcess && enableStdin) {
            // the in-process server reads its own console from stdin; the fleet's stdin loop would race it for lines
            System.out.println("[multi] --server inprocess: fleet stdin loop off (stdin is the server's console)");
            enableStdin = false;
        }

        List<HeadlessAccount> accounts = resolveAccounts(accountsFile, requestedBots, botsExplicit, prefix);
        int botCount = accounts.size();
        if (botCount == 0 && controlPort < 0) {
            throw new IllegalArgumentException("No accounts/bots configured and --control-port is disabled");
        }

        RegistryAccess.Frozen registries = HeadlessRuntime.sharedRegistries();
        EventLoopGroupHolder eventLoop = HeadlessRuntime.sharedEventLoop();
        // Ostinato: the client loads Baritone's whole stack at game start; load the fleet's once here, not in a fight's tick.
        long warmStart = System.nanoTime();
        int warmed = HeadlessClassWarmup.preload(baritone.process.PvpProcess.class, baritone.api.IBaritone.class,
                HeadlessBot.class);
        System.out.printf(Locale.ROOT, "[multi] preloaded %d Baritone classes in %d ms%n",
                warmed, (System.nanoTime() - warmStart) / 1_000_000L);
        HeadlessTickScheduler scheduler = new HeadlessTickScheduler(tickThreads);
        IHeadlessAgentFactory agentFactory = withTenorClef ? loadAgentFactory() : null;

        baritone.headless.inprocess.ArenaServer arena = null;
        HeadlessFleetController fleet;
        if (inProcess) {
            long bootStart = System.nanoTime();
            arena = baritone.headless.inprocess.ArenaServer.boot(arenaDir, arenaProps, scheduler);
            arena.started().get(10, java.util.concurrent.TimeUnit.MINUTES);
            baritone.headless.inprocess.InProcessHost arenaHost = new baritone.headless.inprocess.InProcessHost(arena);
            List<String> boot = new ArrayList<>();
            boot.add("save-off"); // a training arena keeps nothing between runs; a save mid-fight is a stall
            boot.addAll(arenaRules.isEmpty() ? DEFAULT_ARENA_RULES : arenaRules);
            List<String> replies = arenaHost.admin(() -> null).run(boot);
            for (int r = 0; r < boot.size(); r++) {
                System.out.printf(Locale.ROOT, "[multi] arena: %s -> %s%n", boot.get(r), replies.get(r).replace("\n", " "));
            }
            fleet = new HeadlessFleetController(scheduler, agentFactory, host, port, configRoot,
                    baritone.headless.inprocess.ArenaSpawner.of(arena, registries, System.getProperty(HeadlessLatency.PROPERTY, ""),
                            arenaJitter, arenaSeed));
            fleet.useArenaHost(arenaHost);
            System.out.printf(Locale.ROOT, "[multi] in-process arena server up in %d ms (dir=%s)%n",
                    (System.nanoTime() - bootStart) / 1_000_000L, arenaDir.toAbsolutePath());
        } else {
            fleet = new HeadlessFleetController(
                    scheduler, registries, eventLoop, agentFactory, host, port, configRoot);
        }
        fleet.setScalePrefix(prefix);

        HeadlessControlServer controlServer = null;
        if (controlPort >= 0) {
            controlServer = new HeadlessControlServer(fleet, controlPort);
            controlServer.start();
            System.out.println("[multi] control endpoint listening on http://127.0.0.1:"
                    + controlServer.port() + "/ and ws://127.0.0.1:" + controlServer.port() + "/ws");
        }

        System.out.printf(Locale.ROOT,
                "[multi] starting %d bots -> %s:%d (configRoot=%s, accounts=%s, tickThreads=%d, staggerMs=%d, agent=%s)%n",
                botCount, host, port, configRoot,
                accountsFile != null ? accountsFile : "generated",
                tickThreads, staggerMs,
                agentFactory != null ? agentFactory.getClass().getSimpleName() : "baritone-only");

        // Ostinato: the tick loop runs before the first login, as a client's game loop runs from its first frame and
        // handles each packet the frame it arrives. Started after the staggered logins (50 x 200 ms), every bot's login,
        // chunk and keep-alive packets queued for up to 10 s and were drained in its first ticks: 200-250 ms ticks that
        // the scheduler's barrier passed on to every bot, then a catch-up burst (Grim Timer at join, Phase 5 scale-grim7).
        // In process the server's lockstep rounds tick the bots (ArenaLockstep), never the wall-clock loop.
        if (!inProcess) scheduler.start();

        for (int i = 0; i < botCount; i++) {
            HeadlessAccount account = accounts.get(i);
            fleet.spawnBot(account, host, port, configRoot.resolve(account.username()));
            if (staggerMs > 0 && i + 1 < botCount) {
                Thread.sleep(staggerMs);
            }
        }

        if (swarmLeader != null && !swarmLeader.isBlank()) {
            fleet.swarmBus().setLeader(swarmLeader);
        } else if (swarmAuto && botCount > 0) {
            fleet.swarmBus().setLeader(accounts.get(0).username());
        }
        if (swarmAuto && botCount > 0) {
            fleet.bootstrapLocalSwarm(swarmLeader != null && !swarmLeader.isBlank() ? swarmLeader : accounts.get(0).username());
        }

        if (enableStdin) {
            startStdinLoop(fleet);
        }

        try {
            long deadline = seconds > 0
                    ? System.nanoTime() + seconds * 1_000_000_000L
                    : Long.MAX_VALUE;
            boolean waitForIdleControl = controlServer != null && botCount == 0;
            while (!fleet.isShutdownRequested()
                    && (arena == null || arena.isRunning())
                    && (seconds <= 0 || System.nanoTime() < deadline)
                    && (waitForIdleControl || scheduler.activeBots() > 0 || fleet.botCount() > 0)) {
                Thread.sleep(100L);
                if (!waitForIdleControl && scheduler.activeBots() == 0 && controlServer == null) {
                    break;
                }
            }
        } finally {
            if (controlServer != null) {
                try {
                    controlServer.close();
                } catch (IOException ignored) {
                }
            }
            if (arena != null) {
                // the server first: its rounds tick the bots, so the scheduler must outlive it
                baritone.headless.inprocess.ArenaLockstep ls = arena.lockstep();
                double wall = ls.wallNanos() / 1e9, round = ls.roundNanosTotal() / 1e9, bots = ls.botNanosTotal() / 1e9;
                System.out.printf(Locale.ROOT, "[multi] arena: rounds=%d barriers=%d stalls=%d gameMs=%d wallS=%.1f botsS=%.1f settleS=%.1f serverS=%.1f%n",
                        ls.rounds(), ls.barriers(), ls.stalls(), ls.rounds() * baritone.headless.inprocess.ArenaLockstep.TICK_MS,
                        wall, bots, round - bots, wall - round);
                arena.halt(true);
            }
            scheduler.stop();
            fleet.stopAllBots();
            eventLoop.eventLoopGroup().shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS);
        }

        System.out.printf(Locale.ROOT,
                "[multi] done ticks=%d overruns=%d avgTickWorkMs=%.3f maxDriftMs=%.3f errors=%d connectedBots=%d%n",
                scheduler.tickCount(),
                scheduler.overrunCount(),
                scheduler.avgTickDurationNanos() / 1_000_000.0,
                scheduler.maxDriftNanos() / 1_000_000.0,
                scheduler.errorCount(),
                fleet.activeConnectedCount());
    }

    static List<HeadlessAccount> resolveAccounts(
            Path accountsFile,
            int requestedBots,
            boolean botsExplicit,
            String prefix) throws IOException {
        if (accountsFile != null) {
            List<HeadlessAccount> loaded = HeadlessAccount.load(accountsFile);
            if (!botsExplicit) {
                return loaded;
            }
            if (requestedBots < 0) {
                throw new IllegalArgumentException("--bots must be >= 0");
            }
            if (requestedBots > loaded.size()) {
                throw new IllegalArgumentException("--bots " + requestedBots
                        + " exceeds accounts loaded from " + accountsFile + " (" + loaded.size() + ")");
            }
            return loaded.subList(0, requestedBots);
        }
        if (requestedBots < 0) {
            throw new IllegalArgumentException("--bots must be >= 0");
        }
        List<HeadlessAccount> generated = new ArrayList<>(requestedBots);
        for (int i = 1; i <= requestedBots; i++) {
            generated.add(HeadlessAccount.offline(prefix + i));
        }
        return generated;
    }

    private static void startStdinLoop(HeadlessFleetController fleet) {
        Thread stdinThread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while (!fleet.isShutdownRequested() && (line = reader.readLine()) != null) {
                    String out = fleet.executeConsoleLine(line);
                    if (!out.isEmpty()) {
                        System.out.println("[control] " + out);
                    }
                }
            } catch (IOException ignored) {
            }
        }, "headless-fleet-stdin");
        stdinThread.setDaemon(true);
        stdinThread.start();
    }

    private static IHeadlessAgentFactory loadAgentFactory() {
        ServiceLoader<IHeadlessAgentFactory> loader = ServiceLoader.load(IHeadlessAgentFactory.class);
        return loader.findFirst().orElseThrow(() -> new IllegalStateException(
                "--with-tenorclef requested, but no META-INF/services/"
                        + IHeadlessAgentFactory.class.getName() + " provider was found on classpath"));
    }

    private static String requireValue(String[] args, int idx, String flag) {
        if (idx >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[idx];
    }

    private static void printUsage() {
        System.out.println("Usage: HeadlessMultiLauncher [options]");
        System.out.println("  --bots <N>              Number of bots to launch (default 1, or all from --accounts-file)");
        System.out.println("  --host <host>           Target server hostname (default 127.0.0.1)");
        System.out.println("  --port <port>           Target server port (default 25565)");
        System.out.println("  --prefix <prefix>       Username prefix when generating offline accounts (default Bot)");
        System.out.println("  --config-root <dir>     Root directory for per-bot config folders (alias: --config-dir)");
        System.out.println("  --accounts-file <path>  Load offline/online accounts from JSON or CSV/colon text");
        System.out.println("  --control-port <port>   Start 127.0.0.1 HTTP JSON & /ws control endpoint (0 = ephemeral)");
        System.out.println("  --no-stdin              Disable interactive stdin command loop");
        System.out.println("  --server <remote|inprocess>  inprocess: run vanilla's own server in this JVM, bots on in-memory");
        System.out.println("                          lockstep links, ticking as fast as the CPU allows (--host/--port ignored)");
        System.out.println("  --arena-dir <dir>       inprocess: the server's directory (default arena-server)");
        System.out.println("  --arena-jitter <p>      inprocess: chance a round's frames each way land a tick late, as on a real");
        System.out.println("                          server's separate clocks (default " + DEFAULT_ARENA_JITTER + "; 0 = exact lockstep)");
        System.out.println("  --arena-seed <n>        inprocess: seed for the jitter (default 0)");
        System.out.println("  --arena-rule <command>  inprocess: a command run at boot (repeatable; default: no mobs, noon, clear)");
        System.out.println("  --arena-prop <k=v>      inprocess: a server.properties override (repeatable)");
        System.out.println("  --seconds <N>           Duration in seconds (<= 0 runs until shutdown/EOF; default 30)");
        System.out.println("  --stagger-ms <ms>       Delay between sequential bot logins (default 200)");
        System.out.println("  --tick-threads <N>      Worker threads in HeadlessTickScheduler (default 4)");
        System.out.println("  --with-tenorclef        Load TenorClef agent factory via ServiceLoader");
        System.out.println("  --swarm-leader <botId>  Designate initial in-JVM swarm coordinator bot");
        System.out.println("  --swarm-auto            Auto-bootstrap @swarm lead/join across launched bots");
    }
}

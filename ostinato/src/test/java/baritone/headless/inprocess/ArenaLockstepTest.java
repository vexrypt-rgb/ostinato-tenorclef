package baritone.headless.inprocess;

import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalServerChannel;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The lockstep round over real in-memory netty channels: what a bot sees on its tick, when the server sees what the bot
 * sent, ping in whole ticks, and that a stuck wire is counted instead of hanging the server.
 */
public class ArenaLockstepTest {

    private DefaultEventLoopGroup loops;
    private final List<Channel> opened = new ArrayList<>();

    @Before
    public void setUp() {
        loops = new DefaultEventLoopGroup(2);
    }

    @After
    public void tearDown() {
        for (Channel c : opened) c.close().awaitUninterruptibly();
        loops.shutdownGracefully(0, 0, java.util.concurrent.TimeUnit.SECONDS).awaitUninterruptibly();
    }

    /** Records what reaches the far end of a pipeline. */
    private static final class Recorder extends ChannelInboundHandlerAdapter {
        final List<Object> got = new CopyOnWriteArrayList<>();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            got.add(msg);
        }
    }

    private record Wire(Channel server, Channel bot, Recorder serverGot, Recorder botGot) {
    }

    /** One bot's connection the way {@link ArenaServer} builds it: the link's ends at the wire end of each pipeline. */
    private Wire connect(ArenaLockstep lockstep, LockstepLink link) throws InterruptedException {
        LocalAddress address = new LocalAddress("lockstep-test-" + UUID.randomUUID());
        Recorder serverGot = new Recorder();
        Recorder botGot = new Recorder();
        AtomicReference<Channel> child = new AtomicReference<>();
        Channel acceptor = new ServerBootstrap().group(loops).channel(LocalServerChannel.class)
                .childHandler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        ch.pipeline().addLast(link.serverEnd, serverGot);
                        child.set(ch);
                    }
                }).bind(address).sync().channel();
        opened.add(acceptor);
        lockstep.add(link);
        Channel bot = new Bootstrap().group(loops).channel(LocalChannel.class)
                .handler(new ChannelInitializer<>() {
                    @Override
                    protected void initChannel(Channel ch) {
                        ch.pipeline().addLast(link.botEnd, botGot);
                    }
                }).connect(address).sync().channel();
        opened.add(bot);
        long deadline = System.nanoTime() + 5_000_000_000L;
        while ((child.get() == null || !child.get().isActive()) && System.nanoTime() < deadline) Thread.onSpinWait();
        assertTrue("server end of the wire is up", child.get() != null && child.get().isActive());
        opened.add(child.get());
        return new Wire(child.get(), bot, serverGot, botGot);
    }

    private static List<String> names(String prefix, long fromInclusive, long toInclusive) {
        List<String> out = new ArrayList<>();
        for (long t = fromInclusive; t <= toInclusive; t++) out.add(prefix + t);
        return out;
    }

    /**
     * Drives ticks 1..last: the server flushes {@code s<T>} during its tick, the round runs, and the bot sends
     * {@code c<T>} on its tick. Checks what each side has at the moments the lockstep promises.
     */
    private void runAndCheck(int down, int up, int last) throws InterruptedException {
        AtomicLong current = new AtomicLong();
        AtomicReference<Wire> wire = new AtomicReference<>();
        List<String> failures = new CopyOnWriteArrayList<>();
        ArenaLockstep lockstep = new ArenaLockstep(ArenaLockstep.barrierOn(loops), () -> {
            long t = current.get();
            Wire w = wire.get();
            if (w == null) return;
            List<String> expect = names("s", 1, t - down);
            if (!expect.equals(List.copyOf(w.botGot().got))) failures.add("tick " + t + ": bot saw " + w.botGot().got + ", expected " + expect);
            w.bot().writeAndFlush("c" + t);
        });
        lockstep.round(0); // the arena's first tick, before the bot joins
        wire.set(connect(lockstep, new LockstepLink("b", down, up)));
        for (int t = 1; t <= last; t++) {
            wire.get().server().writeAndFlush("s" + t);
            current.set(t);
            lockstep.round(t);
            // what the server has queued when its tick t + 1 starts
            List<String> expect = names("c", 1, t - up);
            List<Object> got = List.copyOf(wire.get().serverGot().got);
            if (!expect.equals(got)) failures.add("after round " + t + ": server has " + got + ", expected " + expect);
        }
        assertEquals("ping " + down + "/" + up + " ticks", List.of(), failures);
        assertEquals("no stalls", 0, lockstep.stalls());
        assertEquals(last + 1, lockstep.rounds());
    }

    @Test
    public void withoutPingTheBotSeesThisTicksPacketsAndTheServerHasTheBotsBeforeItsNextTick() throws InterruptedException {
        runAndCheck(0, 0, 8);
    }

    @Test
    public void pingDelaysEachWayByWholeTicks() throws InterruptedException {
        runAndCheck(2, 1, 10);
        runAndCheck(1, 1, 6);
        runAndCheck(0, 3, 8);
    }

    @Test
    public void aClosedLinkLeavesTheRound() throws InterruptedException {
        ArenaLockstep lockstep = new ArenaLockstep(ArenaLockstep.barrierOn(loops), () -> {
        });
        lockstep.round(0);
        Wire w = connect(lockstep, new LockstepLink("b", 1, 1));
        lockstep.round(1);
        assertEquals(1, lockstep.links());
        w.bot().close().sync();
        lockstep.round(2);
        lockstep.round(3);
        assertEquals(0, lockstep.links());
        assertEquals(0, lockstep.stalls());
    }

    @Test
    public void aWireThatNeverQuietensIsCountedAsAStallAndTheRoundStillTicks() {
        AtomicInteger barriers = new AtomicInteger();
        AtomicInteger ticks = new AtomicInteger();
        ArenaLockstep lockstep = new ArenaLockstep(barriers::incrementAndGet, ticks::incrementAndGet);
        LockstepLink link = new LockstepLink("stuck", 0, 0);
        EmbeddedChannel serverSide = new EmbeddedChannel(link.serverEnd); // flushed frames nobody reads
        lockstep.add(link);
        serverSide.writeOutbound("never read");
        lockstep.round(7);
        assertEquals("each of the round's three settles gives up", 3, lockstep.stalls());
        assertEquals(3 * ArenaLockstep.MAX_BARRIERS, barriers.get());
        assertEquals(1, ticks.get());
        serverSide.finishAndReleaseAll();
    }

    @Test
    public void aQuietWireSettlesAfterOneBarrier() {
        AtomicInteger barriers = new AtomicInteger();
        ArenaLockstep lockstep = new ArenaLockstep(barriers::incrementAndGet, () -> {
        });
        lockstep.round(0);
        assertEquals(3, barriers.get());
        assertEquals(0, lockstep.stalls());
    }

    @Test
    public void timedTasksRunOnGameTimeInWholeTicks() {
        ArenaLockstep lockstep = new ArenaLockstep(() -> {
        }, () -> {
        });
        List<Long> every120 = new ArrayList<>();
        List<Long> every10 = new ArrayList<>();
        Runnable stop120 = lockstep.every(120, every120::add); // 2.4 ticks -> 2
        lockstep.every(10, every10::add);                      // under a tick -> every tick
        lockstep.every(50, now -> {
            throw new IllegalStateException("a failing task does not stop the round");
        });
        for (int t = 0; t <= 5; t++) lockstep.round(t);
        assertEquals(3, every120.size());                      // ticks 0, 2, 4
        assertEquals(6, every10.size());
        long epoch = every10.get(0);
        for (int t = 0; t <= 5; t++) assertEquals(epoch + t * ArenaLockstep.TICK_MS, (long) every10.get(t));
        assertEquals(List.of(epoch, epoch + 100, epoch + 200), every120);
        assertEquals(epoch + 5 * ArenaLockstep.TICK_MS, lockstep.nowMs());
        stop120.run();
        for (int t = 6; t <= 9; t++) lockstep.round(t);
        assertEquals(3, every120.size());
        assertEquals(10, every10.size());
        assertEquals(10, lockstep.rounds());
    }

    @Test
    public void gameTimeRunsAheadOfTheWallClock() {
        ArenaLockstep lockstep = new ArenaLockstep(() -> {
        }, () -> {
        });
        long wall = System.currentTimeMillis();
        for (int t = 0; t < 1200; t++) lockstep.round(t); // a minute of game time, in well under a minute
        long game = lockstep.nowMs();
        assertTrue("game clock " + (game - wall) + " ms ahead", game - wall >= 59_000);
    }

    @Test
    public void theTimeSplitCountsTheBotsTicksInsideTheRoundsAndTheRoundsInsideTheWallTime() {
        ArenaLockstep lockstep = new ArenaLockstep(() -> {
        }, () -> java.util.concurrent.locks.LockSupport.parkNanos(2_000_000L));
        assertEquals(0, lockstep.wallNanos());
        for (int t = 0; t < 10; t++) {
            lockstep.round(t);
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L); // the server's own tick, outside the round
        }
        assertTrue("bots " + lockstep.botNanosTotal(), lockstep.botNanosTotal() >= 10 * 2_000_000L);
        assertTrue("rounds hold the bots", lockstep.roundNanosTotal() >= lockstep.botNanosTotal());
        assertTrue("wall holds the rounds and the gaps", lockstep.wallNanos() >= lockstep.roundNanosTotal() + 9 * 1_000_000L);
    }
}

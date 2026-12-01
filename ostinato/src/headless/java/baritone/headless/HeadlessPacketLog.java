/*
 * Ostinato: one packet log per headless bot.
 */
package baritone.headless;

import baritone.utils.PacketLog;
import net.minecraft.network.protocol.Packet;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Ostinato: {@code -Dostinato.packetLogDir=DIR} writes {@code DIR/<username>.log}, one file per bot, each line stamped
 * with that bot's own client tick, in the order the bot's {@code send()} calls (its wire order) and receives happened.
 * {@link PacketLog} is one JVM-wide file with one tick counter, made for a single client: in a fleet its lines
 * interleave across bots (two bots' Attack and Punch read Attack, Attack, Punch, Punch) and the tick is whichever bot
 * ticked last. The line format is PacketLog's ({@link PacketLog#describe}). Off unless the property is set.
 */
final class HeadlessPacketLog implements AutoCloseable {

    private final BufferedWriter out;
    private volatile int tick = -1;

    private HeadlessPacketLog(BufferedWriter out) {
        this.out = out;
    }

    /** The bot's log, or null when the property is unset or the file cannot be opened. */
    static HeadlessPacketLog open(String username) {
        String dir = System.getProperty("ostinato.packetLogDir", "");
        if (dir == null || dir.isEmpty()) {
            return null;
        }
        try {
            Path d = Path.of(dir);
            Files.createDirectories(d);
            return new HeadlessPacketLog(Files.newBufferedWriter(d.resolve(username + ".log"), StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("[HeadlessPacketLog] " + username + ": " + e);
            return null;
        }
    }

    void tick(int t) {
        tick = t;
        if (t % 20 == 0) {
            line("NOTE", "wall " + System.currentTimeMillis());
        }
    }

    void outbound(Packet<?> p) {
        packet("OUT", p);
    }

    void inbound(Packet<?> p) {
        packet("IN", p);
    }

    private void packet(String dir, Packet<?> p) {
        if (p == null) {
            return;
        }
        String d = PacketLog.describe(p);
        if (d != null) {
            line(dir, d);
        }
    }

    private synchronized void line(String dir, String text) {
        try {
            out.write(String.format(Locale.ROOT, "t=%d %s %s%n", tick, dir, text));
            out.flush();
        } catch (IOException ignored) {
            // a full disk loses log lines, never a tick
        }
    }

    @Override
    public synchronized void close() {
        try {
            out.close();
        } catch (IOException ignored) {
        }
    }
}

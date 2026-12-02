package baritone.swarm.center.app;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Pure-JDK custom isometric icon generator (Surface Town cottage roof above glowing golden
 * Subterranean Backrooms cutaway grid). Zero external assets and zero Minecraft imports.
 * Writes both standard {@code .png} and valid multi-size Windows {@code .ico} (PNG-in-ICO).
 */
public final class CityIconGenerator {

    private CityIconGenerator() {}

    /** Renders the dual-layer isometric Town + Backrooms emblem at {@code size x size} pixels. */
    public static BufferedImage renderIcon(int size) {
        int s = Math.max(16, size);
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        double k = s / 64.0;
        // Rounded dark slate badge background
        g.setColor(new Color(0x18, 0x1D, 0x28));
        g.fillRoundRect((int) Math.round(2 * k), (int) Math.round(2 * k),
                (int) Math.round(60 * k), (int) Math.round(60 * k),
                (int) Math.round(14 * k), (int) Math.round(14 * k));
        g.setColor(new Color(0x3B, 0x48, 0x62));
        g.setStroke(new BasicStroke((float) Math.max(1.0, 1.5 * k)));
        g.drawRoundRect((int) Math.round(2 * k), (int) Math.round(2 * k),
                (int) Math.round(60 * k), (int) Math.round(60 * k),
                (int) Math.round(14 * k), (int) Math.round(14 * k));

        // Lower layer: Subterranean Backrooms golden isometric slab
        Polygon brLeft = poly(k, 10, 39, 32, 49, 32, 57, 10, 47);
        Polygon brRight = poly(k, 32, 49, 54, 39, 54, 47, 32, 57);
        Polygon brTop = poly(k, 32, 31, 54, 39, 32, 49, 10, 39);
        g.setColor(new Color(0xC6, 0x99, 0x2F));
        g.fillPolygon(brLeft);
        g.setColor(new Color(0x9E, 0x77, 0x22));
        g.fillPolygon(brRight);
        g.setColor(new Color(0xEA, 0xC8, 0x5B));
        g.fillPolygon(brTop);
        // Glowing fluorescent Backrooms light tiles on cutaway face
        g.setColor(new Color(0xFF, 0xF5, 0xB8));
        g.fillOval((int) Math.round(24 * k), (int) Math.round(38 * k), (int) Math.max(2, 4 * k), (int) Math.max(2, 3 * k));
        g.fillOval((int) Math.round(36 * k), (int) Math.round(38 * k), (int) Math.max(2, 4 * k), (int) Math.max(2, 3 * k));
        g.fillOval((int) Math.round(30 * k), (int) Math.round(42 * k), (int) Math.max(2, 4 * k), (int) Math.max(2, 3 * k));

        // Upper layer: Surface green grass island + timber town building + peaked roof
        Polygon grassTop = poly(k, 32, 19, 52, 27, 32, 35, 12, 27);
        Polygon dirtLeft = poly(k, 12, 27, 32, 35, 32, 39, 12, 31);
        Polygon dirtRight = poly(k, 32, 35, 52, 27, 52, 31, 32, 39);
        g.setColor(new Color(0x7B, 0x56, 0x3A));
        g.fillPolygon(dirtLeft);
        g.setColor(new Color(0x5E, 0x41, 0x2B));
        g.fillPolygon(dirtRight);
        g.setColor(new Color(0x5D, 0x9B, 0x41));
        g.fillPolygon(grassTop);

        // Timber cottage walls
        Polygon wallLeft = poly(k, 21, 18, 32, 23, 32, 31, 21, 26);
        Polygon wallRight = poly(k, 32, 23, 43, 18, 43, 26, 32, 31);
        g.setColor(new Color(0xC2, 0x9E, 0x67));
        g.fillPolygon(wallLeft);
        g.setColor(new Color(0x94, 0x74, 0x47));
        g.fillPolygon(wallRight);

        // Pitched terracotta/spruce gable roof
        Polygon roofLeft = poly(k, 19, 18, 32, 9, 32, 23);
        Polygon roofRight = poly(k, 32, 9, 45, 18, 32, 23);
        g.setColor(new Color(0xB9, 0x52, 0x3C));
        g.fillPolygon(roofLeft);
        g.setColor(new Color(0x8C, 0x3A, 0x29));
        g.fillPolygon(roofRight);

        // Warm glowing window on cottage
        g.setColor(new Color(0xFF, 0xDC, 0x6B));
        g.fillRect((int) Math.round(25 * k), (int) Math.round(23 * k), (int) Math.max(2, 3 * k), (int) Math.max(2, 3 * k));
        g.fillRect((int) Math.round(36 * k), (int) Math.round(23 * k), (int) Math.max(2, 3 * k), (int) Math.max(2, 3 * k));

        g.dispose();
        return img;
    }

    public static byte[] encodePng(int size) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(renderIcon(size), "png", baos);
        return baos.toByteArray();
    }

    /**
     * Encodes a valid Windows {@code .ico} file containing 32x32 and 64x64 PNG-in-ICO entries
     * (standard Vista+ / Windows 10/11 native icon format, header bytes {@code 00 00 01 00 02 00}).
     */
    public static byte[] encodeIco() throws IOException {
        byte[] png32 = encodePng(32);
        byte[] png64 = encodePng(64);
        int count = 2;
        int headerBytes = 6 + count * 16;
        int offset32 = headerBytes;
        int offset64 = offset32 + png32.length;

        ByteBuffer buf = ByteBuffer.allocate(offset64 + png64.length).order(ByteOrder.LITTLE_ENDIAN);
        // ICONDIR (6 bytes)
        buf.putShort((short) 0);      // reserved
        buf.putShort((short) 1);      // type = 1 (ICO)
        buf.putShort((short) count);  // image count = 2

        // Entry 1: 32x32
        putEntry(buf, 32, 32, png32.length, offset32);
        // Entry 2: 64x64
        putEntry(buf, 64, 64, png64.length, offset64);

        buf.put(png32);
        buf.put(png64);
        return buf.array();
    }

    public static Path writeIco(Path target) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.write(target, encodeIco());
        return target;
    }

    public static Path writePng(Path target, int size) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.write(target, encodePng(size));
        return target;
    }

    private static void putEntry(ByteBuffer buf, int w, int h, int bytes, int offset) {
        buf.put((byte) (w >= 256 ? 0 : w));
        buf.put((byte) (h >= 256 ? 0 : h));
        buf.put((byte) 0); // palette colors
        buf.put((byte) 0); // reserved
        buf.putShort((short) 1); // color planes
        buf.putShort((short) 32); // bits per pixel
        buf.putInt(bytes);
        buf.putInt(offset);
    }

    private static Polygon poly(double k, int... coords) {
        Polygon p = new Polygon();
        for (int i = 0; i + 1 < coords.length; i += 2) {
            p.addPoint((int) Math.round(coords[i] * k), (int) Math.round(coords[i + 1] * k));
        }
        return p;
    }
}

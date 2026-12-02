package baritone.swarm.center.app;

import baritone.swarm.center.feed.BotFeed;
import baritone.swarm.center.feed.CityTelemetryFeed;
import baritone.swarm.center.feed.CityVoxelWorld;
import baritone.swarm.center.feed.SwarmView;

import javax.swing.JComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Pure-JDK real-time isometric world renderer for {@link CityView} ({@code --layout city}).
 * Reuses {@link EditorCamera} + a CPU z-buffered voxel painter over {@link CityVoxelWorld} (strictly
 * client-visible loaded blocks streamed from headless bots), supporting:
 * <ul>
 *   <li>{@link Mode#SURFACE}: Full evolving town, roads, buildings, and live role-colored bot markers.</li>
 *   <li>{@link Mode#BACKROOMS_CUTAWAY}: Clips above Backrooms ceiling Y so subterranean excavation &amp; paneling are visible live.</li>
 *   <li>{@link Mode#SPLIT_XRAY}: Faint surface road/building outlines overlaid above the solid subterranean Backrooms grid.</li>
 * </ul>
 */
public final class CityIsoCanvas extends JComponent {

    public enum Mode {
        SURFACE("Surface"),
        BACKROOMS_CUTAWAY("Backrooms Cutaway"),
        SPLIT_XRAY("Split / X-Ray");

        public final String label;
        Mode(String label) { this.label = label; }
    }

    public record Inspection(String kind, String title, List<String> lines) {}

    public final EditorCamera camera = new EditorCamera();
    private final AppStyle style;
    private Mode mode = Mode.SURFACE;
    private int cutawayY = 56;
    private CityVoxelWorld world = new CityVoxelWorld();
    private CityTelemetryFeed telemetry = CityTelemetryFeed.EMPTY;
    private SwarmView swarmView = SwarmView.EMPTY;
    private BufferedImage backbuffer;
    private float[] zbuf;
    private int pressX, pressY, pressButton;
    private boolean dragging;
    private int hoverX = -1, hoverY = -1;
    private String hoveredBot;
    private String selectedId;
    private Consumer<Inspection> onInspect = i -> {};

    // Projected hit targets refreshed each paint
    private final List<BotMarker> lastBots = new ArrayList<>();
    private final List<StructureMarker> lastStructures = new ArrayList<>();

    private record BotMarker(String id, String role, String badge, int colorRgb, String task, int hp, int maxHp,
                             int ramMb, int sx, int sy, double depth) {}

    private record StructureMarker(CityTelemetryFeed.StructureInfo info, int sx, int sy) {}

    public CityIsoCanvas(AppStyle style) {
        this.style = style == null ? new AppStyle(baritone.swarm.center.CenterTheme.DEFAULT_DARK) : style;
        setName("city:canvas");
        setOpaque(true);
        setBackground(this.style.bg());
        setPreferredSize(new Dimension(820, 560));
        camera.yaw = Math.toRadians(45.0);
        camera.pitch = Math.toRadians(34.0);
        camera.distance = 48.0;
        camera.targetX = 8.0;
        camera.targetY = 64.0;
        camera.targetZ = 8.0;

        MouseAdapter mouse = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) {
                pressX = e.getX();
                pressY = e.getY();
                pressButton = e.getButton();
                dragging = false;
            }

            @Override public void mouseReleased(MouseEvent e) {
                if (!dragging && e.getButton() == MouseEvent.BUTTON1) {
                    handleInspectClick(e.getX(), e.getY());
                }
                dragging = false;
            }

            @Override public void mouseDragged(MouseEvent e) {
                int dx = e.getX() - pressX;
                int dy = e.getY() - pressY;
                if (!dragging && Math.hypot(dx, dy) < 4) return;
                dragging = true;
                boolean pan = pressButton == MouseEvent.BUTTON2 || (e.getModifiersEx() & MouseEvent.SHIFT_DOWN_MASK) != 0;
                if (pan) {
                    double scale = camera.distance / Math.max(80, getHeight());
                    camera.pan(-dx * scale, dy * scale);
                } else {
                    camera.orbit(dx * 0.01, dy * 0.01);
                }
                pressX = e.getX();
                pressY = e.getY();
                repaint();
            }

            @Override public void mouseMoved(MouseEvent e) {
                hoverX = e.getX();
                hoverY = e.getY();
                String hit = findHoveredBot(hoverX, hoverY);
                if (!java.util.Objects.equals(hit, hoveredBot)) {
                    hoveredBot = hit;
                    repaint();
                }
            }

            @Override public void mouseWheelMoved(MouseWheelEvent e) {
                camera.dolly(-e.getPreciseWheelRotation());
                repaint();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addMouseWheelListener(mouse);
    }

    public void setOnInspect(Consumer<Inspection> onInspect) {
        this.onInspect = onInspect == null ? i -> {} : onInspect;
    }

    public Mode mode() { return mode; }

    public void setMode(Mode next) {
        if (next != null && next != this.mode) {
            this.mode = next;
            if (next == Mode.BACKROOMS_CUTAWAY || next == Mode.SPLIT_XRAY) {
                camera.targetY = telemetry.backroomsY() + 2.0;
            } else {
                camera.targetY = telemetry.originY() + 2.0;
            }
            repaint();
        }
    }

    public int cutawayY() { return cutawayY; }

    public void setCutawayY(int y) {
        this.cutawayY = Math.max(-64, Math.min(256, y));
        repaint();
    }

    public void rotateQuarter(int delta) {
        camera.yaw += delta * (Math.PI / 2.0);
        repaint();
    }

    public void resetCamera() {
        camera.yaw = Math.toRadians(45.0);
        camera.pitch = Math.toRadians(34.0);
        camera.distance = 48.0;
        camera.targetX = telemetry.originX() + 7.5;
        camera.targetZ = telemetry.originZ() + 7.5;
        camera.targetY = (mode == Mode.SURFACE ? telemetry.originY() : telemetry.backroomsY()) + 2.0;
        repaint();
    }

    public void updateData(CityVoxelWorld world, CityTelemetryFeed telemetry, SwarmView view) {
        if (world != null) this.world = world;
        if (telemetry != null) {
            boolean firstTel = this.telemetry == CityTelemetryFeed.EMPTY && telemetry != CityTelemetryFeed.EMPTY;
            this.telemetry = telemetry;
            if (firstTel) {
                this.cutawayY = telemetry.backroomsY() + 5;
                resetCamera();
            }
        }
        if (view != null) this.swarmView = view;
        repaint();
    }

    /** Renders into an offscreen image (used by headless screenshot tests &amp; live snapshots). */
    public BufferedImage snapshotImage(int w, int h) {
        BufferedImage out = new BufferedImage(Math.max(160, w), Math.max(120, h), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        renderInto(g, out.getWidth(), out.getHeight());
        g.dispose();
        return out;
    }

    @Override
    protected void paintComponent(Graphics g) {
        renderInto((Graphics2D) g, getWidth(), getHeight());
    }

    private void renderInto(Graphics2D gOut, int w, int h) {
        if (w <= 0 || h <= 0) return;
        if (backbuffer == null || backbuffer.getWidth() != w || backbuffer.getHeight() != h) {
            backbuffer = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            zbuf = new float[w * h];
        }
        int[] pix = ((DataBufferInt) backbuffer.getRaster().getDataBuffer()).getData();
        Arrays.fill(pix, style.theme.background());
        Arrays.fill(zbuf, Float.POSITIVE_INFINITY);

        int minYBound = switch (mode) {
            case SURFACE -> Math.max(-64, (int) Math.floor(camera.targetY) - 22);
            case BACKROOMS_CUTAWAY, SPLIT_XRAY -> Math.max(-64, cutawayY - 12);
        };
        int maxYBound = switch (mode) {
            case SURFACE -> Math.min(256, (int) Math.floor(camera.targetY) + 36);
            case BACKROOMS_CUTAWAY, SPLIT_XRAY -> cutawayY;
        };

        List<CityVoxelWorld.Voxel> voxels = world.visibleVoxels(
                minYBound, maxYBound, 36_000,
                (int) Math.floor(camera.targetX), (int) Math.floor(camera.targetY), (int) Math.floor(camera.targetZ));
        rasterVoxels(pix, zbuf, w, h, voxels, maxYBound);

        Graphics2D g = backbuffer.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Draw structure overlays (Split/X-Ray faint surface footprints + Backrooms outlines)
        drawStructures(g, w, h);

        // Draw depth-sorted live bot markers colored by role
        drawBots(g, w, h);

        // Mode & voxel telemetry badge in top-left corner of canvas
        drawCanvasOverlay(g, voxels.size(), maxYBound);

        // Hover tooltip for bot under cursor
        drawHoverTooltip(g, w, h);
        g.dispose();

        gOut.drawImage(backbuffer, 0, 0, null);
    }

    private boolean project(double x, double y, double z, int w, int h, double[] out) {
        camera.project(x, y, z, 0f, 0f, (float) w, (float) h, out);
        return Double.isFinite(out[0]) && Double.isFinite(out[1]) && out[2] > 0.1;
    }

    private void rasterVoxels(int[] pix, float[] zb, int w, int h, List<CityVoxelWorld.Voxel> voxels, int maxYBound) {
        if (voxels.isEmpty()) return;
        // Back-to-front depth sort using camera depth for crisp software isometric cubes
        record Projected(CityVoxelWorld.Voxel v, double sx, double sy, double depth, int halfPx) {}
        List<Projected> proj = new ArrayList<>(voxels.size());
        double[] p = new double[3];
        for (CityVoxelWorld.Voxel v : voxels) {
            if (!project(v.x() + 0.5, v.y() + 0.5, v.z() + 0.5, w, h, p)) continue;
            if (p[0] < -20 || p[0] > w + 20 || p[1] < -20 || p[1] > h + 20) continue;
            int half = Math.max(2, Math.min(18, (int) Math.round((w * 0.42) / Math.max(4.0, p[2]))));
            proj.add(new Projected(v, p[0], p[1], p[2], half));
        }
        proj.sort(Comparator.comparingDouble((Projected a) -> a.depth).reversed());

        for (Projected item : proj) {
            int cx = (int) Math.round(item.sx);
            int cy = (int) Math.round(item.sy);
            int r = item.halfPx;
            int hh = Math.max(1, r / 2);
            int base = item.v.rgb();
            boolean isCutTop = (mode != Mode.SURFACE && item.v.y() == maxYBound);
            int topCol = isCutTop ? shade(base, 1.18f) : shade(base, 1.05f);
            int leftCol = shade(base, 0.78f);
            int rightCol = shade(base, 0.58f);
            float z = (float) item.depth;
            fillIsoCube(pix, zb, w, h, cx, cy, r, hh, topCol, leftCol, rightCol, z);
        }
    }

    private static void fillIsoCube(int[] pix, float[] zb, int w, int h, int cx, int cy, int hw, int hh,
                                    int topCol, int leftCol, int rightCol, float depth) {
        // Top diamond: y in [cy - 2*hh .. cy]
        int topCy = cy - hh;
        int ty0 = Math.max(0, topCy - hh);
        int ty1 = Math.min(h - 1, topCy + hh);
        for (int py = ty0; py <= ty1; py++) {
            int dy = Math.abs(py - topCy);
            int span = hh <= 0 ? hw : Math.max(0, (int) Math.round(hw * (1.0 - dy / (double) hh)));
            int x0 = Math.max(0, cx - span);
            int x1 = Math.min(w - 1, cx + span);
            int row = py * w;
            for (int px = x0; px <= x1; px++) {
                int idx = row + px;
                if (depth <= zb[idx]) {
                    zb[idx] = depth;
                    pix[idx] = topCol;
                }
            }
        }
        // Left & right vertical faces: height = 2*hh below diamond equator
        int faceH = Math.max(2, hh * 2);
        int lx0 = Math.max(0, cx - hw);
        int lx1 = Math.min(w - 1, cx);
        for (int px = lx0; px < lx1; px++) {
            double t = (px - (cx - hw)) / (double) Math.max(1, hw);
            int yStart = topCy + (int) Math.floor(t * hh);
            int y0 = Math.max(0, yStart);
            int y1 = Math.min(h - 1, yStart + faceH);
            for (int py = y0; py <= y1; py++) {
                int idx = py * w + px;
                if (depth <= zb[idx]) {
                    zb[idx] = depth;
                    pix[idx] = leftCol;
                }
            }
        }
        int rx0 = Math.max(0, cx);
        int rx1 = Math.min(w - 1, cx + hw);
        for (int px = rx0; px <= rx1; px++) {
            double t = ((cx + hw) - px) / (double) Math.max(1, hw);
            int yStart = topCy + (int) Math.floor(t * hh);
            int y0 = Math.max(0, yStart);
            int y1 = Math.min(h - 1, yStart + faceH);
            for (int py = y0; py <= y1; py++) {
                int idx = py * w + px;
                if (depth <= zb[idx]) {
                    zb[idx] = depth;
                    pix[idx] = rightCol;
                }
            }
        }
    }

    private void drawStructures(Graphics2D g, int w, int h) {
        lastStructures.clear();
        double[] p = new double[3];
        // Surface buildings: solid wireframe in Surface, translucent X-Ray ghost in Split/X-Ray, hidden in pure Cutaway
        if (mode == Mode.SURFACE || mode == Mode.SPLIT_XRAY) {
            int alpha = mode == Mode.SPLIT_XRAY ? 115 : 190;
            g.setStroke(new BasicStroke(mode == Mode.SPLIT_XRAY ? 1.5f : 1.2f));
            for (CityTelemetryFeed.StructureInfo b : telemetry.buildings()) {
                boolean selected = b.id().equals(selectedId);
                Color col = "OPERATIONAL".equalsIgnoreCase(b.stage())
                        ? new Color(0x5C, 0xC8, 0x8A, selected ? 255 : alpha)
                        : new Color(0x4E, 0xA1, 0xF3, selected ? 255 : alpha);
                drawWireBox(g, w, h, b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1, col);
                if (project((b.minX() + b.maxX()) * 0.5, b.maxY() + 1.5, (b.minZ() + b.maxZ()) * 0.5, w, h, p)) {
                    int sx = (int) Math.round(p[0]);
                    int sy = (int) Math.round(p[1]);
                    lastStructures.add(new StructureMarker(b, sx, sy));
                    g.setFont(AppStyle.font(Font.BOLD, 10f));
                    g.setColor(col);
                    g.drawString(b.kind() + (mode == Mode.SPLIT_XRAY ? " [surface]" : ""), sx - 28, sy);
                }
            }
        }
        // Backrooms tiles: golden wireframe outlines in Cutaway and Split/X-Ray
        if (mode == Mode.BACKROOMS_CUTAWAY || mode == Mode.SPLIT_XRAY) {
            g.setStroke(new BasicStroke(1.3f));
            for (CityTelemetryFeed.StructureInfo t : telemetry.backroomsTiles()) {
                boolean selected = t.id().equals(selectedId);
                Color col = "OPERATIONAL".equalsIgnoreCase(t.stage())
                        ? new Color(0xEA, 0xC8, 0x5B, selected ? 255 : 210)
                        : new Color(0xE5, 0x8E, 0x4C, selected ? 255 : 210);
                drawWireBox(g, w, h, t.minX(), t.minY(), t.minZ(), t.maxX() + 1, t.maxY() + 1, t.maxZ() + 1, col);
                if (project((t.minX() + t.maxX()) * 0.5, t.minY() + 1.0, (t.minZ() + t.maxZ()) * 0.5, w, h, p)) {
                    int sx = (int) Math.round(p[0]);
                    int sy = (int) Math.round(p[1]);
                    lastStructures.add(new StructureMarker(t, sx, sy));
                }
            }
        }
    }

    private void drawWireBox(Graphics2D g, int w, int h, double x0, double y0, double z0,
                             double x1, double y1, double z1, Color c) {
        double[][] c3 = {
                {x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1},
                {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}
        };
        int[][] s = new int[8][2];
        double[] p = new double[3];
        for (int i = 0; i < 8; i++) {
            if (!project(c3[i][0], c3[i][1], c3[i][2], w, h, p)) return;
            s[i][0] = (int) Math.round(p[0]);
            s[i][1] = (int) Math.round(p[1]);
        }
        int[][] edges = {
                {0, 1}, {1, 2}, {2, 3}, {3, 0},
                {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7}
        };
        g.setColor(c);
        for (int[] e : edges) {
            g.drawLine(s[e[0]][0], s[e[0]][1], s[e[1]][0], s[e[1]][1]);
        }
    }

    private void drawBots(Graphics2D g, int w, int h) {
        lastBots.clear();
        double[] p = new double[3];
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed bf = bs.feed();
            BotFeed.Pos pos = bf.pos();
            if (pos == null) continue;
            if (mode == Mode.BACKROOMS_CUTAWAY && pos.y() > cutawayY + 2) continue;
            if (!project(pos.x(), pos.y() + 1.2, pos.z(), w, h, p)) continue;

            CityTelemetryFeed.BotRoleInfo info = telemetry.botInfo(bf.name());
            String role = info != null ? info.role() : "WORKER";
            String badge = info != null ? info.badge() : "W";
            int rgb = info != null ? info.colorRgb() : 0x4EA1F3;
            String task = info != null && !info.task().isBlank() ? info.task() : bf.process();
            int ramMb = bf.perf() != null ? bf.perf().ramUsedMb() : 0;
            lastBots.add(new BotMarker(bf.name(), role, badge, rgb, task, bf.health(), bf.maxHealth(),
                    ramMb, (int) Math.round(p[0]), (int) Math.round(p[1]), p[2]));
        }
        lastBots.sort(Comparator.comparingDouble(BotMarker::depth).reversed());
        g.setFont(AppStyle.font(Font.BOLD, 10f));
        for (BotMarker m : lastBots) {
            boolean sel = m.id.equals(selectedId) || m.id.equals(hoveredBot);
            Color fill = new Color(m.colorRgb);
            int r = sel ? 10 : 8;
            g.setColor(new Color(0, 0, 0, 140));
            g.fillOval(m.sx - r, m.sy - r + 2, r * 2, r * 2);
            g.setColor(fill);
            g.fillOval(m.sx - r, m.sy - r, r * 2, r * 2);
            g.setColor(sel ? Color.WHITE : new Color(0x14, 0x18, 0x20));
            g.setStroke(new BasicStroke(sel ? 2.0f : 1.2f));
            g.drawOval(m.sx - r, m.sy - r, r * 2, r * 2);
            g.setColor(Color.WHITE);
            g.drawString(m.badge, m.sx - 3, m.sy + 4);
        }
    }

    private void drawCanvasOverlay(Graphics2D g, int renderedVoxels, int maxYBound) {
        g.setColor(new Color(0x12, 0x16, 0x1F, 195));
        g.fillRoundRect(10, 10, 315, 42, 8, 8);
        g.setColor(style.line());
        g.drawRoundRect(10, 10, 315, 42, 8, 8);
        g.setFont(AppStyle.font(Font.BOLD, 11f));
        g.setColor(style.text());
        g.drawString("Mode: " + mode.label + (mode == Mode.SURFACE ? "" : " (Y <= " + maxYBound + ")"), 18, 27);
        g.setFont(AppStyle.font(Font.PLAIN, 10f));
        g.setColor(style.muted());
        g.drawString("Voxels: " + renderedVoxels + " | Sections: " + world.sectionCount()
                + " | World seq: " + world.seq() + " | Drag=orbit Shift=pan", 18, 43);
    }

    private void drawHoverTooltip(Graphics2D g, int w, int h) {
        if (hoveredBot == null) return;
        BotMarker m = null;
        for (BotMarker b : lastBots) {
            if (b.id.equals(hoveredBot)) { m = b; break; }
        }
        if (m == null) return;
        String l1 = m.id + " [" + m.badge + " " + m.role + "]";
        String l2 = "Task: " + m.task;
        String l3 = "HP: " + m.hp + "/" + m.maxHp + " | JVM RAM: " + m.ramMb + " MB";
        int bw = Math.max(190, Math.max(l1.length(), l2.length()) * 6 + 18);
        int bh = 52;
        int tx = Math.min(w - bw - 8, Math.max(8, m.sx + 14));
        int ty = Math.min(h - bh - 8, Math.max(8, m.sy - 20));
        g.setColor(new Color(0x14, 0x18, 0x22, 230));
        g.fillRoundRect(tx, ty, bw, bh, 8, 8);
        g.setColor(new Color(m.colorRgb));
        g.drawRoundRect(tx, ty, bw, bh, 8, 8);
        g.setFont(AppStyle.font(Font.BOLD, 11f));
        g.setColor(Color.WHITE);
        g.drawString(l1, tx + 8, ty + 16);
        g.setFont(AppStyle.font(Font.PLAIN, 10f));
        g.setColor(style.muted());
        g.drawString(l2, tx + 8, ty + 31);
        g.drawString(l3, tx + 8, ty + 45);
    }

    private String findHoveredBot(int mx, int my) {
        for (int i = lastBots.size() - 1; i >= 0; i--) {
            BotMarker m = lastBots.get(i);
            if (Math.hypot(mx - m.sx, my - m.sy) <= 13.0) {
                return m.id;
            }
        }
        return null;
    }

    private void handleInspectClick(int mx, int my) {
        String botHit = findHoveredBot(mx, my);
        if (botHit != null) {
            selectedId = botHit;
            for (BotMarker m : lastBots) {
                if (m.id.equals(botHit)) {
                    CityTelemetryFeed.BotRoleInfo info = telemetry.botInfo(botHit);
                    onInspect.accept(new Inspection("Bot", m.id, List.of(
                            "Role: " + m.role + " [" + m.badge + "]",
                            "Task: " + m.task,
                            "Health: " + m.hp + " / " + m.maxHp,
                            "Lease: " + (info == null || info.lease().isBlank() ? "none" : info.lease()),
                            "JVM RAM: " + m.ramMb + " MB")));
                    repaint();
                    return;
                }
            }
        }
        for (StructureMarker sm : lastStructures) {
            if (Math.hypot(mx - sm.sx, my - sm.sy) <= 28.0) {
                selectedId = sm.info.id();
                int pct = (int) Math.round(sm.info.progressRatio() * 100.0);
                onInspect.accept(new Inspection(
                        sm.info.backrooms() ? "Backrooms Tile" : "Surface Building",
                        sm.info.id(),
                        List.of(
                                "Schematic: " + sm.info.kind() + ".ost",
                                "Stage: " + sm.info.stage() + " (" + pct + "%)",
                                "Box: (" + sm.info.minX() + "," + sm.info.minY() + "," + sm.info.minZ()
                                        + ") -> (" + sm.info.maxX() + "," + sm.info.maxY() + "," + sm.info.maxZ() + ")",
                                "Cells: " + sm.info.placed() + " / " + sm.info.total())));
                repaint();
                return;
            }
        }
    }

    private static int shade(int rgb, float mul) {
        int r = Math.max(0, Math.min(255, Math.round(((rgb >> 16) & 0xFF) * mul)));
        int g = Math.max(0, Math.min(255, Math.round(((rgb >> 8) & 0xFF) * mul)));
        int b = Math.max(0, Math.min(255, Math.round((rgb & 0xFF) * mul)));
        return (r << 16) | (g << 8) | b;
    }
}

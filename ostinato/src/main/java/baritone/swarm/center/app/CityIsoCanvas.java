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

    // Projected hit targets & rolling motion trails refreshed each paint
    private final List<BotMarker> lastBots = new ArrayList<>();
    private final List<StructureMarker> lastStructures = new ArrayList<>();
    private final java.util.Map<String, java.util.ArrayDeque<double[]>> botTrails = new java.util.HashMap<>();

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

    private static final int[][] CUBE_FACES = {
            {0, 1, 2, 3,  0,  1,  0, 1},  // +Y top
            {4, 5, 6, 7,  0, -1,  0, 2},  // -Y bottom
            {1, 5, 6, 2,  1,  0,  0, 4},  // +X east
            {0, 3, 7, 4, -1,  0,  0, 8},  // -X west
            {3, 2, 6, 7,  0,  0,  1, 16}, // +Z south
            {0, 1, 5, 4,  0,  0, -1, 32}  // -Z north
    };
    private static final int[] CX = {0, 1, 1, 0, 0, 1, 1, 0};
    private static final int[] CY = {1, 1, 1, 1, 0, 0, 0, 0};
    private static final int[] CZ = {0, 0, 1, 1, 0, 0, 1, 1};

    private void rasterVoxels(int[] pix, float[] zb, int w, int h, List<CityVoxelWorld.Voxel> voxels, int maxYBound) {
        if (voxels.isEmpty()) return;
        double[] eye = new double[3];
        camera.eye(eye);
        double[] centerP = new double[3];
        double[][] corners = new double[8][3];
        int baseY = (int) Math.floor(camera.targetY);

        for (CityVoxelWorld.Voxel v : voxels) {
            int vx = v.x(), vy = v.y(), vz = v.z();
            // Quick frustum reject on voxel center before projecting all 8 corners
            if (!project(vx + 0.5, vy + 0.5, vz + 0.5, w, h, centerP)) continue;
            if (centerP[0] < -48 || centerP[0] > w + 48 || centerP[1] < -48 || centerP[1] > h + 48) continue;

            int mask = v.faceMask() & 0x3F;
            if (mask == 0) continue;

            // Project all 8 corners of unit cube [vx..vx+1, vy..vy+1, vz..vz+1]
            boolean behind = false;
            for (int i = 0; i < 8; i++) {
                camera.project(vx + CX[i], vy + CY[i], vz + CZ[i], 0f, 0f, (float) w, (float) h, corners[i]);
                if (!Double.isFinite(corners[i][0]) || !Double.isFinite(corners[i][1]) || corners[i][2] <= 0.25) {
                    behind = true;
                    break;
                }
            }
            if (behind) continue;

            int baseRgb = v.rgb();
            String blk = v.block();
            boolean isGrass = "grass_block".equals(blk) || "grass".equals(blk);
            boolean isLeaves = blk.endsWith("_leaves");
            boolean isWater = "water".equals(blk);
            boolean isCutTop = (mode != Mode.SURFACE && vy == maxYBound);

            // Subtle altitude lighting boost so hills & taller buildings read cleanly in 3D
            float elevFactor = 1.0f + Math.max(-0.14f, Math.min(0.14f, (vy - baseY) * 0.008f));
            // Gentle deterministic per-block variation on organic terrain/leaves to break up flat slabs
            int hash = ((vx * 73856093) ^ (vy * 19349663) ^ (vz * 83492791)) & 15;
            float organicJitter = (isGrass || isLeaves || "stone".equals(blk) || "dirt".equals(blk))
                    ? (0.96f + (hash / 15.0f) * 0.08f)
                    : 1.0f;

            for (int[] f : CUBE_FACES) {
                if ((mask & f[7]) == 0) continue;
                int fnx = f[4], fny = f[5], fnz = f[6];
                double fx = vx + 0.5 + fnx * 0.5;
                double fy = vy + 0.5 + fny * 0.5;
                double fz = vz + 0.5 + fnz * 0.5;
                if ((eye[0] - fx) * fnx + (eye[1] - fy) * fny + (eye[2] - fz) * fnz <= 0.0) {
                    continue; // back-face culled
                }
                int faceRgb = (isGrass && fny == 0) ? 0x7C5B3C : baseRgb;
                float dirShade;
                if (fny > 0) {
                    dirShade = isCutTop ? 1.18f : 1.04f;
                    dirShade *= (1.0f - (v.topAo() & 7) * 0.075f);
                } else if (fny < 0) {
                    dirShade = 0.52f;
                } else if (fnx > 0) {
                    dirShade = 0.84f;
                } else if (fnx < 0) {
                    dirShade = 0.68f;
                } else if (fnz > 0) {
                    dirShade = 0.76f;
                } else {
                    dirShade = 0.62f;
                }
                if (isWater) {
                    dirShade = fny > 0 ? 1.02f : 0.78f;
                }
                int col = shade(faceRgb, dirShade * elevFactor * organicJitter);
                double[] c0 = corners[f[0]];
                double[] c1 = corners[f[1]];
                double[] c2 = corners[f[2]];
                double[] c3 = corners[f[3]];
                fillTri(c0, c1, c2, col, w, h, pix, zb);
                fillTri(c0, c2, c3, col, w, h, pix, zb);
            }
        }
    }

    private static void fillTri(double[] a, double[] b, double[] c, int rgb, int w, int h, int[] pix, float[] zb) {
        double area = (c[0] - a[0]) * (b[1] - a[1]) - (c[1] - a[1]) * (b[0] - a[0]);
        if (Math.abs(area) < 0.05) return;
        int minx = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
        int maxx = Math.min(w - 1, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
        int miny = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
        int maxy = Math.min(h - 1, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
        if (minx > maxx || miny > maxy) return;
        double inv = 1.0 / area;
        double ax = a[0], ay = a[1], az = a[2];
        double bx = b[0], by = b[1], bz = b[2];
        double cx = c[0], cy = c[1], cz = c[2];
        for (int y = miny; y <= maxy; y++) {
            double py = y + 0.5;
            int row = y * w;
            for (int x = minx; x <= maxx; x++) {
                double px = x + 0.5;
                double w0 = ((px - bx) * (cy - by) - (py - by) * (cx - bx)) * inv;
                if (w0 < -1e-4) continue;
                double w1 = ((px - cx) * (ay - cy) - (py - cy) * (ax - cx)) * inv;
                if (w1 < -1e-4) continue;
                double w2 = ((px - ax) * (by - ay) - (py - ay) * (bx - ax)) * inv;
                if (w2 < -1e-4) continue;
                float z = (float) (w0 * az + w1 * bz + w2 * cz);
                int idx = row + x;
                if (z > 0.25f && z <= zb[idx]) {
                    zb[idx] = z;
                    pix[idx] = rgb;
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
            // Record rolling world-space motion trail so moving bots are immediately visible
            java.util.ArrayDeque<double[]> trail = botTrails.computeIfAbsent(bf.name(), k -> new java.util.ArrayDeque<>());
            double[] lastPt = trail.peekLast();
            if (lastPt == null || Math.hypot(pos.x() - lastPt[0], pos.z() - lastPt[2]) > 0.35
                    || Math.abs(pos.y() - lastPt[1]) > 0.5) {
                trail.addLast(new double[]{pos.x(), pos.y() + 0.25, pos.z()});
                while (trail.size() > 14) {
                    trail.removeFirst();
                }
            }
            if (mode == Mode.BACKROOMS_CUTAWAY && pos.y() > cutawayY + 2) continue;
            if (!project(pos.x(), pos.y() + 1.4, pos.z(), w, h, p)) continue;

            CityTelemetryFeed.BotRoleInfo info = telemetry.botInfo(bf.name());
            String role = info != null ? info.role() : "WORKER";
            String badge = info != null ? info.badge() : "W";
            int rgb = info != null ? info.colorRgb() : 0x4EA1F3;
            String task = info != null && !info.task().isBlank() ? info.task() : bf.process();
            int ramMb = bf.perf() != null ? bf.perf().ramUsedMb() : 0;

            // Draw translucent breadcrumb trail on ground behind moving bot
            if (trail.size() >= 2) {
                double[] tp = new double[3];
                int prevX = Integer.MIN_VALUE, prevY = Integer.MIN_VALUE;
                int step = 0;
                int total = trail.size();
                for (double[] pt : trail) {
                    if (project(pt[0], pt[1], pt[2], w, h, tp)) {
                        int tx = (int) Math.round(tp[0]);
                        int ty = (int) Math.round(tp[1]);
                        if (prevX != Integer.MIN_VALUE) {
                            int alpha = 50 + (step * 150) / Math.max(1, total);
                            g.setColor(new Color((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF, Math.min(220, alpha)));
                            g.setStroke(new BasicStroke(2.0f));
                            g.drawLine(prevX, prevY, tx, ty);
                        }
                        prevX = tx;
                        prevY = ty;
                    }
                    step++;
                }
            }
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

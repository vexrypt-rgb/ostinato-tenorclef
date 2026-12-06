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
    // Cached terrain frame & z-buffer so live bot ticks & hover repaints take <1ms without re-rastering 36k voxels
    private int[] terrainPixels;
    private float[] terrainZbuf;
    private int terrainCacheW, terrainCacheH;
    private CityVoxelWorld terrainCacheWorld;
    private long terrainCacheMut = -1L;
    private Mode terrainCacheMode;
    private int terrainCacheCutY = Integer.MIN_VALUE;
    private int terrainCacheBg;
    private double terrainCamYaw = Double.NaN, terrainCamPitch, terrainCamDist, terrainCamTx, terrainCamTy, terrainCamTz;
    private List<CityVoxelWorld.Voxel> cachedVoxels = List.of();
    private CityVoxelWorld voxelCacheWorld;
    private long voxelCacheMut = -1L;
    private Mode voxelCacheMode;
    private int voxelCacheCutY = Integer.MIN_VALUE;
    private int voxelCacheFx, voxelCacheFy, voxelCacheFz;
    private double lastFrameMs;
    private boolean lastFrameCached;

    private int pressX, pressY, pressButton;
    private boolean dragging;
    private int hoverX = -1, hoverY = -1;
    private String hoveredBot;
    private String selectedId;
    private Consumer<Inspection> onInspect = i -> {};

    // Projected hit targets, rolling motion trails & articulated player animation state
    private final List<BotMarker> lastBots = new ArrayList<>();
    private final List<StructureMarker> lastStructures = new ArrayList<>();
    private final java.util.Map<String, java.util.ArrayDeque<double[]>> botTrails = new java.util.HashMap<>();
    private final java.util.Map<String, BotAnim> botAnims = new java.util.HashMap<>();

    private static final class BotAnim {
        double prevX, prevY, prevZ;
        double headingRad;
        double walkPhase;
        float walkAmp;
        boolean initialized;
    }

    /** Hoisted per-frame camera basis eliminating 300k+ trig calls &amp; array allocations per frame. */
    private static final class CameraFrame {
        final double[] r = new double[3];
        final double[] u = new double[3];
        final double[] f = new double[3];
        final double[] e = new double[3];
        double rx, ry, rz, ux, uy, uz, fx, fy, fz, ex, ey, ez;
        double scale, halfW, halfH;

        void load(EditorCamera cam, int w, int h) {
            cam.basis(r, u, f, e);
            rx = r[0]; ry = r[1]; rz = r[2];
            ux = u[0]; uy = u[1]; uz = u[2];
            fx = f[0]; fy = f[1]; fz = f[2];
            ex = e[0]; ey = e[1]; ez = e[2];
            scale = cam.pixelsPerUnit(h);
            halfW = w * 0.5;
            halfH = h * 0.5;
        }

        boolean project(double wx, double wy, double wz, double[] out) {
            double dx = wx - ex;
            double dy = wy - ey;
            double dz = wz - ez;
            double depth = dx * fx + dy * fy + dz * fz;
            if (depth <= 0.2) {
                out[2] = depth;
                return false;
            }
            double invD = scale / depth;
            out[0] = halfW + (dx * rx + dy * ry + dz * rz) * invD;
            out[1] = halfH - (dx * ux + dy * uy + dz * uz) * invD;
            out[2] = depth;
            return true;
        }
    }

    private final CameraFrame camFrame = new CameraFrame();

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
                boolean wasDragging = dragging;
                if (!dragging && e.getButton() == MouseEvent.BUTTON1) {
                    handleInspectClick(e.getX(), e.getY());
                }
                dragging = false;
                if (wasDragging) {
                    repaint(); // Crisp full-resolution render immediately after drag ends
                }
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
        long t0 = System.nanoTime();
        int nPix = w * h;
        if (backbuffer == null || backbuffer.getWidth() != w || backbuffer.getHeight() != h) {
            backbuffer = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            zbuf = new float[nPix];
            terrainPixels = new int[nPix];
            terrainZbuf = new float[nPix];
            terrainCacheW = -1;
        }
        int[] pix = ((DataBufferInt) backbuffer.getRaster().getDataBuffer()).getData();
        camFrame.load(camera, w, h);

        int minYBound = switch (mode) {
            case SURFACE -> Math.max(-64, (int) Math.floor(camera.targetY) - 22);
            case BACKROOMS_CUTAWAY, SPLIT_XRAY -> Math.max(-64, cutawayY - 12);
        };
        int maxYBound = switch (mode) {
            case SURFACE -> Math.min(256, (int) Math.floor(camera.targetY) + 36);
            case BACKROOMS_CUTAWAY, SPLIT_XRAY -> cutawayY;
        };

        long worldMut = world.mutationVersion();
        int bgRgb = style.theme.background();
        boolean lowResDrag = dragging;
        int rw = lowResDrag ? Math.max(160, w / 2) : w;
        int rh = lowResDrag ? Math.max(120, h / 2) : h;
        boolean terrainValid = !lowResDrag
                && terrainCacheW == w && terrainCacheH == h
                && terrainCacheWorld == world
                && terrainCacheMut == worldMut
                && terrainCacheMode == mode
                && terrainCacheCutY == maxYBound
                && terrainCacheBg == bgRgb
                && terrainCamYaw == camera.yaw
                && terrainCamPitch == camera.pitch
                && terrainCamDist == camera.distance
                && terrainCamTx == camera.targetX
                && terrainCamTy == camera.targetY
                && terrainCamTz == camera.targetZ;

        if (!terrainValid) {
            int fx = (int) Math.floor(camera.targetX) >> 4;
            int fy = (int) Math.floor(camera.targetY) >> 4;
            int fz = (int) Math.floor(camera.targetZ) >> 4;
            boolean voxelsValid = voxelCacheWorld == world
                    && voxelCacheMut == worldMut
                    && voxelCacheMode == mode
                    && voxelCacheCutY == maxYBound
                    && voxelCacheFx == fx && voxelCacheFy == fy && voxelCacheFz == fz;
            if (!voxelsValid) {
                cachedVoxels = world.visibleVoxels(
                        minYBound, maxYBound, 36_000,
                        (int) Math.floor(camera.targetX), (int) Math.floor(camera.targetY), (int) Math.floor(camera.targetZ));
                voxelCacheWorld = world;
                voxelCacheMut = worldMut;
                voxelCacheMode = mode;
                voxelCacheCutY = maxYBound;
                voxelCacheFx = fx;
                voxelCacheFy = fy;
                voxelCacheFz = fz;
            }
            if (lowResDrag) {
                // Fast 2x2-upscaled interactive drag pass (~4x fewer pixels -> buttery-smooth 60 FPS orbiting)
                int rPixCount = rw * rh;
                int[] rPix = new int[rPixCount];
                float[] rZb = new float[rPixCount];
                Arrays.fill(rPix, bgRgb);
                Arrays.fill(rZb, Float.POSITIVE_INFINITY);
                camFrame.load(camera, rw, rh);
                rasterVoxels(rPix, rZb, rw, rh, cachedVoxels, maxYBound);
                for (int py = 0; py < h; py++) {
                    int sy = Math.min(rh - 1, py >> 1);
                    int dstRow = py * w;
                    int srcRow = sy * rw;
                    for (int px = 0; px < w; px++) {
                        int sx = Math.min(rw - 1, px >> 1);
                        int si = srcRow + sx;
                        pix[dstRow + px] = rPix[si];
                        zbuf[dstRow + px] = rZb[si];
                    }
                }
                camFrame.load(camera, w, h);
            } else {
                Arrays.fill(terrainPixels, bgRgb);
                Arrays.fill(terrainZbuf, Float.POSITIVE_INFINITY);
                rasterVoxels(terrainPixels, terrainZbuf, w, h, cachedVoxels, maxYBound);
                terrainCacheW = w;
                terrainCacheH = h;
                terrainCacheWorld = world;
                terrainCacheMut = worldMut;
                terrainCacheMode = mode;
                terrainCacheCutY = maxYBound;
                terrainCacheBg = bgRgb;
                terrainCamYaw = camera.yaw;
                terrainCamPitch = camera.pitch;
                terrainCamDist = camera.distance;
                terrainCamTx = camera.targetX;
                terrainCamTy = camera.targetY;
                terrainCamTz = camera.targetZ;
                System.arraycopy(terrainPixels, 0, pix, 0, nPix);
                System.arraycopy(terrainZbuf, 0, zbuf, 0, nPix);
            }
        } else {
            System.arraycopy(terrainPixels, 0, pix, 0, nPix);
            System.arraycopy(terrainZbuf, 0, zbuf, 0, nPix);
        }

        // Rasterize articulated 3D Minecraft-style player models directly into the shared z-buffer
        rasterPlayerModels(pix, zbuf, w, h);

        Graphics2D g = backbuffer.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Draw structure overlays (Split/X-Ray faint surface footprints + Backrooms outlines)
        drawStructures(g, w, h);

        // Draw motion trails & floating role pills above each 3D player model
        drawBots(g, w, h);

        lastFrameMs = (System.nanoTime() - t0) / 1_000_000.0;
        lastFrameCached = terrainValid;

        // Mode & voxel telemetry badge in top-left corner of canvas
        drawCanvasOverlay(g, cachedVoxels.size(), maxYBound);

        // Hover tooltip for bot under cursor
        drawHoverTooltip(g, w, h);
        g.dispose();

        gOut.drawImage(backbuffer, 0, 0, null);
    }

    private boolean project(double x, double y, double z, int w, int h, double[] out) {
        return camFrame.project(x, y, z, out);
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
        double ex = camFrame.ex, ey = camFrame.ey, ez = camFrame.ez;
        double[] centerP = new double[3];
        double[][] corners = new double[8][3];
        int baseY = (int) Math.floor(camera.targetY);

        for (int vi = 0, vn = voxels.size(); vi < vn; vi++) {
            CityVoxelWorld.Voxel v = voxels.get(vi);
            int vx = v.x(), vy = v.y(), vz = v.z();
            int mask = v.faceMask() & 0x3F;
            if (mask == 0) continue;

            // Quick frustum reject on voxel center before projecting all 8 corners
            if (!camFrame.project(vx + 0.5, vy + 0.5, vz + 0.5, centerP)) continue;
            if (centerP[0] < -48 || centerP[0] > w + 48 || centerP[1] < -48 || centerP[1] > h + 48) continue;

            // Project all 8 corners using hoisted zero-allocation camera basis
            boolean behind = false;
            for (int i = 0; i < 8; i++) {
                if (!camFrame.project(vx + CX[i], vy + CY[i], vz + CZ[i], corners[i])) {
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

            float elevFactor = 1.0f + Math.max(-0.14f, Math.min(0.14f, (vy - baseY) * 0.008f));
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
                if ((ex - fx) * fnx + (ey - fy) * fny + (ez - fz) * fnz <= 0.0) {
                    continue;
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

    /** Fast incremental edge-equation triangle rasterizer (zero per-pixel cross products). */
    private static void fillTri(double[] a, double[] b, double[] c, int rgb, int w, int h, int[] pix, float[] zb) {
        float ax = (float) a[0], ay = (float) a[1], az = (float) a[2];
        float bx = (float) b[0], by = (float) b[1], bz = (float) b[2];
        float cx = (float) c[0], cy = (float) c[1], cz = (float) c[2];
        float area = (cx - ax) * (by - ay) - (cy - ay) * (bx - ax);
        if (Math.abs(area) < 0.05f) return;

        int minx = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxx = Math.min(w - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int miny = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxy = Math.min(h - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minx > maxx || miny > maxy) return;

        float inv = 1.0f / area;
        // Edge step deltas per +1 pixel in X and Y
        float dw0x = (cy - by) * inv, dw0y = -(cx - bx) * inv;
        float dw1x = (ay - cy) * inv, dw1y = -(ax - cx) * inv;
        float dw2x = (by - ay) * inv, dw2y = -(bx - ax) * inv;
        float dzx = dw0x * az + dw1x * bz + dw2x * cz;
        float dzy = dw0y * az + dw1y * bz + dw2y * cz;

        float sx = minx + 0.5f;
        float sy = miny + 0.5f;
        float w0Row = ((sx - bx) * (cy - by) - (sy - by) * (cx - bx)) * inv;
        float w1Row = ((sx - cx) * (ay - cy) - (sy - cy) * (ax - cx)) * inv;
        float w2Row = ((sx - ax) * (by - ay) - (sy - ay) * (bx - ax)) * inv;
        float zRow = w0Row * az + w1Row * bz + w2Row * cz;

        for (int y = miny; y <= maxy; y++) {
            float w0 = w0Row, w1 = w1Row, w2 = w2Row, z = zRow;
            int row = y * w;
            for (int x = minx; x <= maxx; x++) {
                if (w0 >= -1e-3f && w1 >= -1e-3f && w2 >= -1e-3f && z > 0.25f) {
                    int idx = row + x;
                    if (z <= zb[idx]) {
                        zb[idx] = z;
                        pix[idx] = rgb;
                    }
                }
                w0 += dw0x;
                w1 += dw1x;
                w2 += dw2x;
                z += dzx;
            }
            w0Row += dw0y;
            w1Row += dw1y;
            w2Row += dw2y;
            zRow += dzy;
        }
    }

    // ---- Articulated 3D Minecraft-style Voxel Player Models (z-buffered directly with terrain) ----

    private static final int[] HAIR_PALETTE = {0x3B2516, 0x1E1A18, 0x6E4826, 0x9E7A3C, 0x522B1E, 0x2F2B36};
    private static final int[] SKIN_PALETTE = {0xE2B48E, 0xD6A27A, 0xEAC39E, 0xC68B63};

    private void rasterPlayerModels(int[] pix, float[] zb, int w, int h) {
        double[][] corners = new double[8][3];
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed bf = bs.feed();
            BotFeed.Pos pos = bf.pos();
            if (pos == null) continue;
            if (mode == Mode.BACKROOMS_CUTAWAY && pos.y() > cutawayY + 2) continue;

            // Update smooth walking animation & heading from live movement delta
            BotAnim anim = botAnims.computeIfAbsent(bf.name(), k -> new BotAnim());
            if (!anim.initialized) {
                anim.prevX = pos.x();
                anim.prevY = pos.y();
                anim.prevZ = pos.z();
                anim.headingRad = Math.toRadians(-pos.yaw());
                anim.initialized = true;
            } else {
                double dx = pos.x() - anim.prevX;
                double dz = pos.z() - anim.prevZ;
                double dist = Math.hypot(dx, dz);
                if (dist > 0.04) {
                    anim.headingRad = Math.atan2(dx, dz);
                    anim.walkPhase += Math.min(2.5, dist * 1.9);
                    anim.walkAmp = 1.0f;
                    anim.prevX = pos.x();
                    anim.prevY = pos.y();
                    anim.prevZ = pos.z();
                } else {
                    anim.walkAmp *= 0.65f;
                }
            }

            CityTelemetryFeed.BotRoleInfo info = telemetry.botInfo(bf.name());
            String role = info != null ? info.role() : "WORKER";
            int roleRgb = info != null ? info.colorRgb() : 0x4EA1F3;
            int hash = Math.abs(bf.name().hashCode());
            int skinRgb = SKIN_PALETTE[hash % SKIN_PALETTE.length];
            int hairRgb = HAIR_PALETTE[(hash / 7) % HAIR_PALETTE.length];
            int pantsRgb = "GUARD".equals(role) ? 0x3A4352 : 0x2B384F;
            int bootRgb = 0x1E222A;

            // Slight 1.35x heroic scale so characters read unmistakably at city overview zoom
            double s = 1.35;
            double bx = pos.x(), by = pos.y(), bz = pos.z();
            double yaw = anim.headingRad;
            double swing = Math.sin(anim.walkPhase) * 0.55 * anim.walkAmp;

            // 1. Ground contact shadow quad at feet
            drawOrientedBox(bx, by + 0.02, bz, yaw, 0,
                    -0.36 * s, 0.0, -0.36 * s, 0.36 * s, 0.04, 0.36 * s,
                    0x141922, 0x141922, 0x141922, false, corners, w, h, pix, zb);

            // 2. Left & right articulated legs (pivoting at hip y = 0.72*s)
            drawPivotedLimb(bx, by, bz, yaw, 0.72 * s, swing,
                    -0.22 * s, -0.72 * s, -0.11 * s, -0.02 * s, 0.0, 0.11 * s,
                    pantsRgb, bootRgb, corners, w, h, pix, zb);
            drawPivotedLimb(bx, by, bz, yaw, 0.72 * s, -swing,
                    0.02 * s, -0.72 * s, -0.11 * s, 0.22 * s, 0.0, 0.11 * s,
                    pantsRgb, bootRgb, corners, w, h, pix, zb);

            // 3. Role-colored tunic torso + dark belt
            drawOrientedBox(bx, by, bz, yaw, 0,
                    -0.24 * s, 0.70 * s, -0.13 * s, 0.24 * s, 0.80 * s, 0.13 * s,
                    0x202632, 0x202632, 0x202632, false, corners, w, h, pix, zb);
            drawOrientedBox(bx, by, bz, yaw, 0,
                    -0.25 * s, 0.80 * s, -0.14 * s, 0.25 * s, 1.42 * s, 0.14 * s,
                    roleRgb, roleRgb, roleRgb, false, corners, w, h, pix, zb);

            // 4. Left & right swinging arms (shoulder pivot y = 1.38*s)
            drawPivotedLimb(bx, by, bz, yaw, 1.38 * s, -swing * 0.9,
                    -0.42 * s, -0.62 * s, -0.10 * s, -0.25 * s, 0.02 * s, 0.10 * s,
                    roleRgb, skinRgb, corners, w, h, pix, zb);
            drawPivotedLimb(bx, by, bz, yaw, 1.38 * s, swing * 0.9 + 0.18,
                    0.25 * s, -0.62 * s, -0.10 * s, 0.42 * s, 0.02 * s, 0.10 * s,
                    roleRgb, skinRgb, corners, w, h, pix, zb);

            // 5. Role-specific handheld prop in right hand (pickaxe / sword / glowing torch / potion)
            int propRgb = switch (role) {
                case "GUARD" -> 0xD8E2EC;
                case "SPAWNPROOF_UPKEEP" -> 0xFFE066;
                case "ALCHEMIST" -> 0xD96BFF;
                case "MINER", "BACKROOMS_CREW" -> 0x9AA6B8;
                default -> 0xB88A52;
            };
            drawPivotedLimb(bx, by, bz, yaw, 1.38 * s, swing * 0.9 + 0.35,
                    0.30 * s, -0.64 * s, 0.08 * s, 0.38 * s, -0.44 * s, 0.48 * s,
                    propRgb, propRgb, corners, w, h, pix, zb);

            // 6. Head cube (skin front with eyes, hair top & back, optional iron/gold helmet rim)
            int headTop = "GUARD".equals(role) ? 0xC4CED8 : ("MINER".equals(role) ? 0xE6C44C : hairRgb);
            drawOrientedBox(bx, by, bz, yaw, 0,
                    -0.23 * s, 1.42 * s, -0.23 * s, 0.23 * s, 1.88 * s, 0.23 * s,
                    headTop, skinRgb, hairRgb, true, corners, w, h, pix, zb);

            // 7. Two crisp dark eyes on the front (+Z local) face of the head
            drawOrientedBox(bx, by, bz, yaw, 0,
                    -0.14 * s, 1.58 * s, 0.225 * s, -0.05 * s, 1.67 * s, 0.25 * s,
                    0x1A1E28, 0x1A1E28, 0x1A1E28, false, corners, w, h, pix, zb);
            drawOrientedBox(bx, by, bz, yaw, 0,
                    0.05 * s, 1.58 * s, 0.225 * s, 0.14 * s, 1.67 * s, 0.25 * s,
                    0x1A1E28, 0x1A1E28, 0x1A1E28, false, corners, w, h, pix, zb);
        }
    }

    private void drawPivotedLimb(double bx, double by, double bz, double yaw, double pivotY, double pitchAngle,
                                 double x0, double y0, double z0, double x1, double y1, double z1,
                                 int upperRgb, int tipRgb, double[][] corners, int w, int h, int[] pix, float[] zb) {
        double splitY = y0 + (y1 - y0) * 0.28;
        drawOrientedBox(bx, by + pivotY, bz, yaw, pitchAngle,
                x0, splitY, z0, x1, y1, z1, upperRgb, upperRgb, upperRgb, false, corners, w, h, pix, zb);
        drawOrientedBox(bx, by + pivotY, bz, yaw, pitchAngle,
                x0, y0, z0, x1, splitY, z1, tipRgb, tipRgb, tipRgb, false, corners, w, h, pix, zb);
    }

    private void drawOrientedBox(double bx, double by, double bz, double yaw, double pitchAngle,
                                 double x0, double y0, double z0, double x1, double y1, double z1,
                                 int topRgb, int frontRgb, int sideBackRgb, boolean isHead,
                                 double[][] corners, int w, int h, int[] pix, float[] zb) {
        double sy = Math.sin(yaw), cy = Math.cos(yaw);
        double sp = Math.sin(pitchAngle), cp = Math.cos(pitchAngle);
        double[] lx = {x0, x1, x1, x0, x0, x1, x1, x0};
        double[] ly = {y1, y1, y1, y1, y0, y0, y0, y0};
        double[] lz = {z0, z0, z1, z1, z0, z0, z1, z1};
        double[] wx = new double[8], wy = new double[8], wz = new double[8];
        for (int i = 0; i < 8; i++) {
            // Pitch around local X axis (limb swing), then yaw around Y axis (character heading)
            double py = ly[i] * cp - lz[i] * sp;
            double pz = ly[i] * sp + lz[i] * cp;
            double px = lx[i];
            wx[i] = bx + px * cy + pz * sy;
            wy[i] = by + py;
            wz[i] = bz - px * sy + pz * cy;
            if (!camFrame.project(wx[i], wy[i], wz[i], corners[i])) {
                return;
            }
        }
        double ex = camFrame.ex, ey = camFrame.ey, ez = camFrame.ez;
        for (int fi = 0; fi < 6; fi++) {
            int[] f = CUBE_FACES[fi];
            // World-space face normal from cross product of two edges
            int i0 = f[0], i1 = f[1], i2 = f[2], i3 = f[3];
            double ax = wx[i1] - wx[i0], ay = wy[i1] - wy[i0], az = wz[i1] - wz[i0];
            double ux = wx[i2] - wx[i0], uy = wy[i2] - wy[i0], uz = wz[i2] - wz[i0];
            double nx = ay * uz - az * uy;
            double ny = az * ux - ax * uz;
            double nz = ax * uy - ay * ux;
            double cx = (wx[i0] + wx[i2]) * 0.5;
            double cyMid = (wy[i0] + wy[i2]) * 0.5;
            double cz = (wz[i0] + wz[i2]) * 0.5;
            // Orient normal outward from box center
            double mx = (wx[0] + wx[6]) * 0.5, my = (wy[0] + wy[6]) * 0.5, mz = (wz[0] + wz[6]) * 0.5;
            if (nx * (cx - mx) + ny * (cyMid - my) + nz * (cz - mz) < 0) {
                nx = -nx; ny = -ny; nz = -nz;
            }
            if ((ex - cx) * nx + (ey - cyMid) * ny + (ez - cz) * nz <= 0) {
                continue;
            }
            int faceCol;
            float lit;
            if (fi == 0) {
                faceCol = topRgb;
                lit = 1.08f;
            } else if (fi == 1) {
                faceCol = sideBackRgb;
                lit = 0.55f;
            } else if (fi == 4) { // +Z local front
                faceCol = frontRgb;
                lit = 0.96f;
            } else {
                faceCol = isHead ? sideBackRgb : sideBackRgb;
                lit = (fi == 2 || fi == 3) ? 0.80f : 0.70f;
            }
            int col = shade(faceCol, lit);
            fillPlayerTri(corners[i0], corners[i1], corners[i2], col, w, h, pix, zb);
            fillPlayerTri(corners[i0], corners[i2], corners[i3], col, w, h, pix, zb);
        }
    }

    /**
     * Player model triangle rasterizer: draws crisp solid z-buffered pixels when unobstructed, AND blends a
     * subtle 48% X-Ray silhouette when occluded behind forest leaves or roofs so every walking player stays visible.
     */
    private static void fillPlayerTri(double[] a, double[] b, double[] c, int rgb, int w, int h, int[] pix, float[] zb) {
        float ax = (float) a[0], ay = (float) a[1], az = (float) a[2];
        float bx = (float) b[0], by = (float) b[1], bz = (float) b[2];
        float cx = (float) c[0], cy = (float) c[1], cz = (float) c[2];
        float area = (cx - ax) * (by - ay) - (cy - ay) * (bx - ax);
        if (Math.abs(area) < 0.05f) return;

        int minx = Math.max(0, (int) Math.floor(Math.min(ax, Math.min(bx, cx))));
        int maxx = Math.min(w - 1, (int) Math.ceil(Math.max(ax, Math.max(bx, cx))));
        int miny = Math.max(0, (int) Math.floor(Math.min(ay, Math.min(by, cy))));
        int maxy = Math.min(h - 1, (int) Math.ceil(Math.max(ay, Math.max(by, cy))));
        if (minx > maxx || miny > maxy) return;

        float inv = 1.0f / area;
        float dw0x = (cy - by) * inv, dw0y = -(cx - bx) * inv;
        float dw1x = (ay - cy) * inv, dw1y = -(ax - cx) * inv;
        float dw2x = (by - ay) * inv, dw2y = -(bx - ax) * inv;
        float dzx = dw0x * az + dw1x * bz + dw2x * cz;
        float dzy = dw0y * az + dw1y * bz + dw2y * cz;

        float sx = minx + 0.5f;
        float sy = miny + 0.5f;
        float w0Row = ((sx - bx) * (cy - by) - (sy - by) * (cx - bx)) * inv;
        float w1Row = ((sx - cx) * (ay - cy) - (sy - cy) * (ax - cx)) * inv;
        float w2Row = ((sx - ax) * (by - ay) - (sy - ay) * (bx - ax)) * inv;
        float zRow = w0Row * az + w1Row * bz + w2Row * cz;

        int sr = (rgb >> 16) & 0xFF, sg = (rgb >> 8) & 0xFF, sb = rgb & 0xFF;
        for (int y = miny; y <= maxy; y++) {
            float w0 = w0Row, w1 = w1Row, w2 = w2Row, z = zRow;
            int row = y * w;
            for (int x = minx; x <= maxx; x++) {
                if (w0 >= -1e-3f && w1 >= -1e-3f && w2 >= -1e-3f && z > 0.25f) {
                    int idx = row + x;
                    if (z <= zb[idx] + 0.08f) {
                        zb[idx] = z;
                        pix[idx] = rgb;
                    } else {
                        // Subtle through-canopy X-Ray silhouette so players under trees remain visible
                        int dst = pix[idx];
                        int dr = (dst >> 16) & 0xFF, dg = (dst >> 8) & 0xFF, db = dst & 0xFF;
                        int nr = (sr * 122 + dr * 134) >> 8;
                        int ng = (sg * 122 + dg * 134) >> 8;
                        int nb = (sb * 122 + db * 134) >> 8;
                        pix[idx] = (nr << 16) | (ng << 8) | nb;
                    }
                }
                w0 += dw0x;
                w1 += dw1x;
                w2 += dw2x;
                z += dzx;
            }
            w0Row += dw0y;
            w1Row += dw1y;
            w2Row += dw2y;
            zRow += dzy;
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
            // Anchor overhead role pill neatly above the 3D player model's head so the character stays unobstructed
            if (!project(pos.x(), pos.y() + 3.1, pos.z(), w, h, p)) continue;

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
        g.setFont(AppStyle.font(Font.BOLD, 9.5f));
        for (BotMarker m : lastBots) {
            boolean sel = m.id.equals(selectedId) || m.id.equals(hoveredBot);
            String label = sel ? (m.badge + " " + m.id) : m.badge;
            int tw = Math.max(16, g.getFontMetrics().stringWidth(label) + 10);
            int th = 16;
            int px = m.sx - tw / 2;
            int py = m.sy - th / 2;
            g.setColor(new Color(0x10, 0x14, 0x1C, sel ? 225 : 175));
            g.fillRoundRect(px, py, tw, th, 8, 8);
            g.setColor(sel ? Color.WHITE : new Color(m.colorRgb));
            g.setStroke(new BasicStroke(sel ? 1.8f : 1.2f));
            g.drawRoundRect(px, py, tw, th, 8, 8);
            g.setColor(Color.WHITE);
            g.drawString(label, px + 5, py + 12);
        }
    }

    private void drawCanvasOverlay(Graphics2D g, int renderedVoxels, int maxYBound) {
        g.setColor(new Color(0x12, 0x16, 0x1F, 195));
        g.fillRoundRect(10, 10, 385, 42, 8, 8);
        g.setColor(style.line());
        g.drawRoundRect(10, 10, 385, 42, 8, 8);
        g.setFont(AppStyle.font(Font.BOLD, 11f));
        g.setColor(style.text());
        String perf = String.format(java.util.Locale.ROOT, "%.1fms%s", lastFrameMs, lastFrameCached ? " cached" : "");
        g.drawString("Mode: " + mode.label + (mode == Mode.SURFACE ? "" : " (Y <= " + maxYBound + ")") + "  [" + perf + "]", 18, 27);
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

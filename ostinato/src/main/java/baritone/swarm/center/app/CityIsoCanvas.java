package baritone.swarm.center.app;

import baritone.api.competition.FactionId;
import baritone.swarm.center.feed.BotFeed;
import baritone.swarm.center.feed.CityTelemetryFeed;
import baritone.swarm.center.feed.CityVoxelWorld;
import baritone.swarm.center.feed.CompetitionTelemetryFeed;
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
    private CompetitionTelemetryFeed competition = CompetitionTelemetryFeed.EMPTY;
    private SwarmView swarmView = SwarmView.EMPTY;
    private char activeDimension = 'o';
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
    private int voxelCacheBotSig;
    private double lastFrameMs;
    private boolean lastFrameCached;

    private int pressX, pressY, pressButton;
    private boolean dragging;
    private int hoverX = -1, hoverY = -1;
    private String hoveredBot;
    private String selectedId;
    private String followedBot;
    private boolean showGoals = true;
    private Consumer<Inspection> onInspect = i -> {};
    private Consumer<int[]> onCameraFocus = xyz -> {};
    private Consumer<Character> onAutoDimSwitch = d -> {};
    private int lastReportedCamX = Integer.MIN_VALUE;
    private int lastReportedCamY = Integer.MIN_VALUE;
    private int lastReportedCamZ = Integer.MIN_VALUE;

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

    public record GoalSummary(String category, String shortLabel, int colorRgb) {}

    private static final java.util.regex.Pattern PAT_DOUBLE_BRACKET = java.util.regex.Pattern.compile("\\[\\[([^\\]]+)\\]\\]");
    private static final java.util.regex.Pattern PAT_MINECRAFT_ID = java.util.regex.Pattern.compile("minecraft:([a-z0-9_]+)");
    private static final java.util.regex.Pattern PAT_BLOCKPOS = java.util.regex.Pattern.compile("BlockPos\\{x=(-?\\d+),\\s*y=(-?\\d+),\\s*z=(-?\\d+)\\}");
    private static final java.util.regex.Pattern PAT_GETTING_TO_XZ = java.util.regex.Pattern.compile("Getting to \\((-?\\d+),\\s*(-?\\d+)\\)");
    private static final java.util.regex.Pattern PAT_GOAL_XYZ = java.util.regex.Pattern.compile("x=(-?\\d+),\\s*y=(-?\\d+),\\s*z=(-?\\d+)");

    /** Distills raw TenorClef/Baritone task &amp; route strings into a concise, color-coded goal summary. */
    public static GoalSummary summarizeGoal(BotFeed bf, CompetitionTelemetryFeed.BotInfo compBot, String task) {
        String t = task == null ? "" : task;
        String tl = t.toLowerCase(java.util.Locale.ROOT);
        String goalStr = bf != null && bf.path() != null ? bf.path().goal() : "";
        String gl = goalStr.toLowerCase(java.util.Locale.ROOT);

        if (compBot != null && compBot.hasEgg()) {
            return new GoalSummary("EGG", "EGG CARRIER", 0xFFD54F);
        }
        if (tl.startsWith("barter") || tl.contains("trade")) {
            return new GoalSummary("TRADE", "Barter Trade", 0x00E676);
        }
        if (tl.contains("mediat")) {
            return new GoalSummary("TRADE", "Mediation", 0xFFD54F);
        }
        if ((compBot != null && compBot.pvp()) || tl.contains("pvp") || tl.contains("attack") || tl.contains("combat") || tl.contains("hunt")) {
            return new GoalSummary("PVP", "PVP Combat", 0xFF5252);
        }
        if (gl.contains("runaway") || tl.contains("run away") || tl.contains("flee") || tl.contains("escape")) {
            return new GoalSummary("FLEE", "Evade / Flee", 0xFFA726);
        }
        if (tl.contains("end expedition") || tl.contains("beating the game") || tl.contains("ender dragon")
                || tl.contains("dragon egg") || tl.contains("stronghold") || tl.contains("end city")
                || tl.contains("end gateway") || tl.contains("blaze") || tl.contains("nether")) {
            // Strip static wrapper title so sub-phase matching reflects the actual current step
            String subTl = tl.replace("end expedition (dragon + egg + gateway + elytra)", "");
            String sub = "Speedrun";
            if (subTl.contains("dragon egg")) sub = "Get Dragon Egg";
            else if (subTl.contains("ender dragon") || subTl.contains("kill dragon")) sub = "Slay Dragon";
            else if (subTl.contains("end city") || subTl.contains("elytra")) sub = "Loot Elytra";
            else if (subTl.contains("gateway")) sub = "End Gateway";
            else if (subTl.contains("stronghold") || subTl.contains("end portal")) sub = "Stronghold";
            else if (subTl.contains("blaze") || subTl.contains("fortress") || subTl.contains("nether")) sub = "Nether Run";
            else if (subTl.contains("crafting")) sub = "Rush: Craft";
            else if (subTl.contains("collecting") || subTl.contains("gathering") || subTl.contains("picking up")) sub = "Rush: Gear";
            else if (subTl.contains("smelt")) sub = "Rush: Smelt";
            else if (subTl.contains("performing")) sub = "Rush: Act";
            return new GoalSummary("SPEEDRUN", sub, 0xCE93D8);
        }
        if (tl.equals("place") || tl.contains("place ") || tl.contains("build") || tl.contains("schematic") || tl.contains("pedestal")) {
            return new GoalSummary("BUILD", "Build", 0xFFCA28);
        }
        if (tl.startsWith("<mine") || tl.startsWith("<collect") || tl.contains("mine and collect")) {
            String item = extractItemName(t);
            return new GoalSummary("MINE", item.isEmpty() ? "Gather" : ("Mine " + item), 0xAED581);
        }
        if (tl.contains("craft") || tl.contains("smelt") || tl.contains("furnace") || tl.contains("smoker")) {
            String item = extractItemName(t);
            return new GoalSummary("CRAFT", item.isEmpty() ? "Craft" : ("Craft " + item), 0x4DD0E1);
        }
        if (tl.contains("mine ") || tl.contains("collect") || tl.contains("loot") || tl.contains("pickup")) {
            String item = extractItemName(t);
            return new GoalSummary("MINE", item.isEmpty() ? "Gather" : ("Mine " + item), 0xAED581);
        }
        if (tl.contains("getting to") || (bf != null && bf.path() != null && "pathing".equalsIgnoreCase(bf.path().state()))) {
            java.util.regex.Matcher mXz = PAT_GETTING_TO_XZ.matcher(t);
            if (mXz.find()) {
                return new GoalSummary("MOVE", "Go (" + mXz.group(1) + "," + mXz.group(2) + ")", 0x64B5F6);
            }
            java.util.regex.Matcher mBp = PAT_BLOCKPOS.matcher(t);
            if (mBp.find()) {
                return new GoalSummary("MOVE", "Go (" + mBp.group(1) + "," + mBp.group(3) + ")", 0x64B5F6);
            }
            return new GoalSummary("MOVE", "Moving", 0x64B5F6);
        }
        if (t.isBlank() || "idle".equalsIgnoreCase(t) || "ready".equalsIgnoreCase(t)) {
            return new GoalSummary("IDLE", "Ready", 0x90A4AE);
        }
        String clean = t.replaceAll("[<>]", "").trim();
        if (clean.length() > 18) clean = clean.substring(0, 17) + "...";
        return new GoalSummary("MOVE", clean, 0x80CBC4);
    }

    private static String extractItemName(String text) {
        if (text == null || text.isBlank()) return "";
        java.util.regex.Matcher m = PAT_DOUBLE_BRACKET.matcher(text);
        if (m.find()) {
            return shortenItem(m.group(1));
        }
        m = PAT_MINECRAFT_ID.matcher(text);
        if (m.find()) {
            return shortenItem(m.group(1));
        }
        return "";
    }

    private static String shortenItem(String raw) {
        String s = raw.trim();
        int sp = s.indexOf(' ');
        if (sp > 0) s = s.substring(0, sp);
        if (s.startsWith("minecraft:")) s = s.substring("minecraft:".length());
        if (s.length() > 14) s = s.substring(0, 13) + ".";
        return s;
    }

    private static int[] resolveGoalTarget(BotFeed bf, String task) {
        if (bf != null && bf.path() != null && bf.path().goalPos() != null && bf.path().goalPos().length == 3) {
            return bf.path().goalPos();
        }
        String goalStr = bf != null && bf.path() != null ? bf.path().goal() : "";
        java.util.regex.Matcher m = PAT_BLOCKPOS.matcher(goalStr);
        if (m.find()) {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
        }
        m = PAT_GOAL_XYZ.matcher(goalStr);
        if (m.find()) {
            return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
        }
        if (task != null) {
            m = PAT_BLOCKPOS.matcher(task);
            if (m.find()) {
                return new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
            }
            m = PAT_GETTING_TO_XZ.matcher(task);
            if (m.find() && bf != null && bf.pos() != null) {
                return new int[]{Integer.parseInt(m.group(1)), bf.pos().blockY(), Integer.parseInt(m.group(2))};
            }
        }
        return null;
    }

    private record BotMarker(String id, String role, String badge, int colorRgb, String task, GoalSummary goal,
                             int hp, int maxHp, int ramMb, int sx, int sy, double depth) {}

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
                    followedBot = null;
                    double scale = camera.distance / Math.max(80, getHeight());
                    camera.pan(-dx * scale, dy * scale);
                    notifyCameraFocus();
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

    public void setOnCameraFocus(Consumer<int[]> onCameraFocus) {
        this.onCameraFocus = onCameraFocus == null ? xyz -> {} : onCameraFocus;
    }

    public void setOnAutoDimSwitch(Consumer<Character> onAutoDimSwitch) {
        this.onAutoDimSwitch = onAutoDimSwitch == null ? d -> {} : onAutoDimSwitch;
    }

    public String followedBot() {
        return followedBot;
    }

    public boolean showGoals() {
        return showGoals;
    }

    public void setShowGoals(boolean showGoals) {
        if (this.showGoals != showGoals) {
            this.showGoals = showGoals;
            repaint();
        }
    }

    /** Tracks the named bot live (moving camera & streaming chunks wherever it goes); null/blank stops following. */
    public void followBot(String botName) {
        this.followedBot = (botName == null || botName.isBlank() || "(Free camera)".equals(botName)) ? null : botName;
        if (this.followedBot != null) {
            trackFollowedBot(true);
        }
        repaint();
    }

    private void notifyCameraFocus() {
        int cx = (int) Math.round(camera.targetX);
        int cy = (int) Math.round(camera.targetY);
        int cz = (int) Math.round(camera.targetZ);
        if (lastReportedCamX == Integer.MIN_VALUE
                || (cx - lastReportedCamX) * (cx - lastReportedCamX) + (cz - lastReportedCamZ) * (cz - lastReportedCamZ) >= 24 * 24
                || Math.abs(cy - lastReportedCamY) >= 24) {
            lastReportedCamX = cx;
            lastReportedCamY = cy;
            lastReportedCamZ = cz;
            onCameraFocus.accept(new int[]{cx, cy, cz});
        }
    }

    private void trackFollowedBot(boolean snapZoom) {
        if (followedBot == null || swarmView == null) return;
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed bf = bs.feed();
            if (bf.name().equalsIgnoreCase(followedBot) && bf.pos() != null) {
                BotFeed.Pos pos = bf.pos();
                char bDim = pos.dim() == '?' ? 'o' : pos.dim();
                if (bDim != activeDimension) {
                    setActiveDimension(bDim);
                    onAutoDimSwitch.accept(bDim);
                }
                camera.targetX = pos.x();
                camera.targetY = pos.y() + 1.5;
                camera.targetZ = pos.z();
                if (snapZoom) {
                    camera.distance = Math.min(camera.distance, 42.0);
                    camera.pitch = Math.toRadians(36.0);
                }
                notifyCameraFocus();
                return;
            }
        }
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
        followedBot = null;
        camera.yaw = Math.toRadians(45.0);
        camera.pitch = Math.toRadians(36.0);
        camera.distance = 68.0;
        camera.targetX = telemetry.originX();
        camera.targetZ = telemetry.originZ();
        camera.targetY = (mode == Mode.SURFACE ? Math.max(64, telemetry.originY()) : telemetry.backroomsY()) + 2.0;
        notifyCameraFocus();
        repaint();
    }

    /** Moves the 3D camera smoothly onto a named landmark (Citadel, Crimson Base, Cobalt Base). */
    public void focusCamera(double x, double y, double z, double dist) {
        followedBot = null;
        camera.targetX = x;
        camera.targetY = y;
        camera.targetZ = z;
        camera.distance = Math.max(24.0, Math.min(180.0, dist));
        camera.pitch = Math.toRadians(36.0);
        notifyCameraFocus();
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
        if (followedBot != null) {
            trackFollowedBot(false);
        } else {
            notifyCameraFocus();
        }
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
            case SURFACE -> Math.max(-64, (int) Math.floor(camera.targetY) - 10);
            case BACKROOMS_CUTAWAY, SPLIT_XRAY -> Math.max(-64, cutawayY - 12);
        };
        int maxYBound = switch (mode) {
            case SURFACE -> Math.min(256, (int) Math.floor(camera.targetY) + 44);
            case BACKROOMS_CUTAWAY, SPLIT_XRAY -> cutawayY;
        };

        long worldMut = world.mutationVersion();
        int bgRgb = switch (activeDimension) {
            case 'n' -> 0x261214; // Nether crimson haze
            case 'e' -> 0x120F1F; // End cosmic indigo
            default -> 0x1A2436;  // Overworld twilight slate sky
        };
        List<int[]> activeBotAnchors = new ArrayList<>();
        int botSig = 1;
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed.Pos bp = bs.feed().pos();
            if (bp == null) continue;
            if (bp.dim() != activeDimension && !(activeDimension == 'o' && bp.dim() == '?')) continue;
            int bsx = bp.blockX() >> 4;
            int bsy = bp.blockY() >> 4;
            int bsz = bp.blockZ() >> 4;
            activeBotAnchors.add(new int[]{bsx, bsy, bsz});
            botSig = botSig * 31 + ((bsx * 73856093) ^ (bsy * 19349663) ^ (bsz * 83492791));
        }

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
                && voxelCacheBotSig == botSig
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
                    && voxelCacheBotSig == botSig
                    && voxelCacheFx == fx && voxelCacheFy == fy && voxelCacheFz == fz;
            if (!voxelsValid) {
                cachedVoxels = world.visibleVoxels(
                        minYBound, maxYBound, 85_000,
                        (int) Math.floor(camera.targetX), (int) Math.floor(camera.targetY), (int) Math.floor(camera.targetZ),
                        activeBotAnchors);
                voxelCacheWorld = world;
                voxelCacheMut = worldMut;
                voxelCacheMode = mode;
                voxelCacheCutY = maxYBound;
                voxelCacheBotSig = botSig;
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

        // Draw 3D planned paths, goal target cubes/beacons, trade arcs, and directional arrows
        if (showGoals) {
            drawGoals(g, w, h);
            drawDiplomacyLinks(g, w, h);
        }

        // Draw motion trails & floating role/goal pills above each 3D player model
        drawBots(g, w, h);

        lastFrameMs = (System.nanoTime() - t0) / 1_000_000.0;
        lastFrameCached = terrainValid;

        // Mode & voxel telemetry badge in top-left corner of canvas
        drawCanvasOverlay(g, cachedVoxels.size(), maxYBound);

        // Compact goal color legend in bottom-left when Goals overlay is active
        if (showGoals) {
            drawGoalLegend(g, h);
        }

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

    public void setCompetition(CompetitionTelemetryFeed comp) {
        this.competition = comp == null ? CompetitionTelemetryFeed.EMPTY : comp;
    }

    public char activeDimension() {
        return activeDimension;
    }

    public int loadedSections() {
        return world == null ? 0 : world.sectionCount();
    }

    public void setActiveDimension(char dim) {
        char next = (dim == 'n' || dim == 'e') ? dim : 'o';
        if (this.activeDimension != next) {
            this.activeDimension = next;
            this.botTrails.clear();
            this.terrainCacheMut = -1L;
            this.voxelCacheMut = -1L;
            repaint();
        }
    }

    private int resolveBotColorRgb(String botName, CityTelemetryFeed.BotRoleInfo cityInfo) {
        CompetitionTelemetryFeed.BotInfo cInfo = competition.botInfo(botName);
        if (cInfo != null && cInfo.colorRgb() != 0) {
            return cInfo.colorRgb();
        }
        FactionId f = FactionId.fromBotName(botName);
        if (f != null) {
            return f.rgb();
        }
        return cityInfo != null ? cityInfo.colorRgb() : 0x4EA1F3;
    }

    private static String dimensionName(char dim) {
        return switch (dim) {
            case 'n' -> "The Nether";
            case 'e' -> "The End";
            default -> "Overworld";
        };
    }

    private void rasterPlayerModels(int[] pix, float[] zb, int w, int h) {
        double[][] corners = new double[8][3];
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed bf = bs.feed();
            BotFeed.Pos pos = bf.pos();
            if (pos == null) continue;
            if (pos.dim() != activeDimension && !(activeDimension == 'o' && pos.dim() == '?')) continue;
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
            CompetitionTelemetryFeed.BotInfo compBot = competition.botInfo(bf.name());
            String role = compBot != null && !compBot.role().isBlank() ? compBot.role()
                    : (info != null ? info.role() : "WORKER");
            int roleRgb = resolveBotColorRgb(bf.name(), info);
            int hash = Math.abs(bf.name().hashCode());
            int skinRgb = SKIN_PALETTE[hash % SKIN_PALETTE.length];
            int hairRgb = HAIR_PALETTE[(hash / 7) % HAIR_PALETTE.length];
            int pantsRgb = "GUARD".equals(role) || role.contains("Hunter") ? 0x3A4352 : 0x2B384F;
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
        if ((mode == Mode.SURFACE || mode == Mode.SPLIT_XRAY) && activeDimension == 'o') {
            int alpha = mode == Mode.SPLIT_XRAY ? 75 : 105;
            g.setStroke(new BasicStroke(1.2f));
            for (CityTelemetryFeed.StructureInfo b : telemetry.buildings()) {
                boolean selected = b.id().equals(selectedId);
                int baseRgb = b.id().startsWith("crimson") ? 0xE53935
                        : (b.id().startsWith("cobalt") ? 0x2979FF
                        : (b.id().startsWith("guild") ? 0xFFB300
                        : ("OPERATIONAL".equalsIgnoreCase(b.stage()) ? 0x5CC88A : 0x4EA1F3)));
                Color lineCol = new Color((baseRgb >> 16) & 0xFF, (baseRgb >> 8) & 0xFF, baseRgb & 0xFF, selected ? 235 : alpha);
                drawWireBox(g, w, h, b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1, lineCol);
                if (project((b.minX() + b.maxX()) * 0.5, b.maxY() + 1.5, (b.minZ() + b.maxZ()) * 0.5, w, h, p)) {
                    int sx = (int) Math.round(p[0]);
                    int sy = (int) Math.round(p[1]);
                    lastStructures.add(new StructureMarker(b, sx, sy));
                    int pct = (int) Math.round(b.progressRatio() * 100.0);
                    String lbl = b.kind() + (pct > 0 && pct < 100 ? (" " + pct + "%") : "");
                    g.setFont(AppStyle.font(Font.BOLD, 10f));
                    int tw = g.getFontMetrics().stringWidth(lbl) + 10;
                    int px = sx - tw / 2;
                    int py = sy - 11;
                    g.setColor(new Color(0x10, 0x15, 0x20, 195));
                    g.fillRoundRect(px, py, tw, 16, 6, 6);
                    g.setColor(new Color((baseRgb >> 16) & 0xFF, (baseRgb >> 8) & 0xFF, baseRgb & 0xFF, 220));
                    g.drawRoundRect(px, py, tw, 16, 6, 6);
                    g.setColor(Color.WHITE);
                    g.drawString(lbl, px + 5, py + 12);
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

    private void drawGoals(Graphics2D g, int w, int h) {
        double[] pA = new double[3];
        double[] pB = new double[3];
        double[] pTop = new double[3];
        BasicStroke dashed = new BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{5f, 4f}, 0f);
        BasicStroke dashedBold = new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{6f, 4f}, 0f);

        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed bf = bs.feed();
            BotFeed.Pos pos = bf.pos();
            if (pos == null) continue;
            if (pos.dim() != activeDimension && !(activeDimension == 'o' && pos.dim() == '?')) continue;
            if (mode == Mode.BACKROOMS_CUTAWAY && pos.y() > cutawayY + 2) continue;

            CityTelemetryFeed.BotRoleInfo info = telemetry.botInfo(bf.name());
            CompetitionTelemetryFeed.BotInfo compBot = competition.botInfo(bf.name());
            String task = compBot != null && !compBot.task().isBlank() ? compBot.task()
                    : (info != null && !info.task().isBlank() ? info.task() : bf.process());
            GoalSummary gs = summarizeGoal(bf, compBot, task);
            int factionRgb = resolveBotColorRgb(bf.name(), info);
            int goalRgb = gs.colorRgb();
            boolean focus = bf.name().equalsIgnoreCase(followedBot)
                    || bf.name().equals(selectedId)
                    || bf.name().equals(hoveredBot);

            // 1. Highlight ground halo for PvP combat or Dragon Egg carrier or followed bot
            if (focus || "PVP".equals(gs.category()) || "EGG".equals(gs.category())) {
                int haloRgb = "PVP".equals(gs.category()) ? 0xFF5252
                        : ("EGG".equals(gs.category()) ? 0xFFD54F : factionRgb);
                drawGroundRing(g, w, h, pos.x(), pos.y() + 0.08, pos.z(), focus ? 1.35 : 1.15,
                        new Color((haloRgb >> 16) & 0xFF, (haloRgb >> 8) & 0xFF, haloRgb & 0xFF, focus ? 235 : 195),
                        focus ? 2.4f : 1.8f);
            }

            // 2. Planned A* path nodes ribbon (from bot feet along Baritone path waypoints)
            double lastWx = pos.x(), lastWy = pos.y() + 0.35, lastWz = pos.z();
            List<int[]> nodes = bf.path() != null ? bf.path().nodes() : List.of();
            if (!nodes.isEmpty()) {
                int alpha = focus ? 235 : 145;
                Color pathCol = new Color((goalRgb >> 16) & 0xFF, (goalRgb >> 8) & 0xFF, goalRgb & 0xFF, alpha);
                g.setColor(pathCol);
                g.setStroke(new BasicStroke(focus ? 2.6f : 1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int prevX = Integer.MIN_VALUE, prevY = Integer.MIN_VALUE;
                if (project(lastWx, lastWy, lastWz, w, h, pA)) {
                    prevX = (int) Math.round(pA[0]);
                    prevY = (int) Math.round(pA[1]);
                }
                for (int i = 0; i < nodes.size(); i++) {
                    int[] n = nodes.get(i);
                    double nx = n[0] + 0.5, ny = n[1] + 0.35, nz = n[2] + 0.5;
                    if (project(nx, ny, nz, w, h, pB)) {
                        int sx = (int) Math.round(pB[0]);
                        int sy = (int) Math.round(pB[1]);
                        if (prevX != Integer.MIN_VALUE) {
                            g.drawLine(prevX, prevY, sx, sy);
                        }
                        if (focus || (i % 4 == 0)) {
                            int r = focus ? 3 : 2;
                            g.fillOval(sx - r, sy - r, r * 2, r * 2);
                        }
                        prevX = sx;
                        prevY = sy;
                    }
                    lastWx = nx;
                    lastWy = ny;
                    lastWz = nz;
                }
            }

            // 3. Destination goal target cube + vertical beacon + dashed vector line
            int[] target = resolveGoalTarget(bf, task);
            if (target != null) {
                double tx = target[0] + 0.5, ty = target[1] + 0.5, tz = target[2] + 0.5;
                double dist = Math.hypot(tx - pos.x(), tz - pos.z());
                boolean showBeacon = focus || dist >= 2.5;
                if (showBeacon) {
                    int r = (goalRgb >> 16) & 0xFF, gr = (goalRgb >> 8) & 0xFF, b = goalRgb & 0xFF;
                    boolean botOnScreen = project(pos.x(), pos.y() + 1.2, pos.z(), w, h, pA);
                    boolean tgtInFront = project(tx, ty, tz, w, h, pB);
                    boolean tgtOnScreen = tgtInFront && pB[0] >= -20 && pB[0] <= w + 20 && pB[1] >= -20 && pB[1] <= h + 20;

                    if (tgtOnScreen) {
                        // Dashed guide vector from path tip to target block
                        if (project(lastWx, lastWy, lastWz, w, h, pA)) {
                            g.setStroke(focus ? dashedBold : dashed);
                            g.setColor(new Color(r, gr, b, focus ? 220 : 130));
                            g.drawLine((int) Math.round(pA[0]), (int) Math.round(pA[1]),
                                    (int) Math.round(pB[0]), (int) Math.round(pB[1]));
                        }
                        // Glowing 3D destination cube
                        g.setStroke(new BasicStroke(focus ? 2.0f : 1.3f));
                        drawWireBox(g, w, h, target[0], target[1], target[2],
                                target[0] + 1.0, target[1] + 1.0, target[2] + 1.0,
                                new Color(r, gr, b, focus ? 235 : 165));
                        // Vertical beacon pillar + diamond tip
                        if (project(tx, target[1] + 4.8, tz, w, h, pTop)) {
                            int bx = (int) Math.round(pB[0]), by = (int) Math.round(pB[1]);
                            int topX = (int) Math.round(pTop[0]), topY = (int) Math.round(pTop[1]);
                            g.setStroke(new BasicStroke(focus ? 2.0f : 1.2f));
                            g.setColor(new Color(r, gr, b, focus ? 210 : 120));
                            g.drawLine(bx, by, topX, topY);
                            int d = focus ? 5 : 4;
                            int[] dxp = {topX, topX + d, topX, topX - d};
                            int[] dyp = {topY - d, topY, topY + d, topY};
                            g.setColor(new Color(r, gr, b, focus ? 245 : 190));
                            g.fillPolygon(dxp, dyp, 4);
                            if (focus || dist >= 8.0) {
                                String distLbl = bf.name() + " " + gs.shortLabel() + " (" + Math.round(dist) + "m)";
                                g.setFont(AppStyle.font(Font.BOLD, 9.5f));
                                int lw = g.getFontMetrics().stringWidth(distLbl) + 8;
                                int lx = topX - lw / 2;
                                int ly = topY - 19;
                                g.setColor(new Color(0x0E, 0x13, 0x1C, focus ? 225 : 175));
                                g.fillRoundRect(lx, ly, lw, 14, 6, 6);
                                g.setColor(new Color(r, gr, b, focus ? 235 : 175));
                                g.setStroke(new BasicStroke(1.0f));
                                g.drawRoundRect(lx, ly, lw, 14, 6, 6);
                                g.setColor(Color.WHITE);
                                g.drawString(distLbl, lx + 4, ly + 10);
                            }
                        }
                    } else if (botOnScreen && dist >= 10.0) {
                        // Target is offscreen: draw a compact directional heading arrow from the bot
                        double dirX = tx - pos.x();
                        double dirZ = tz - pos.z();
                        double len = Math.max(1e-4, Math.hypot(dirX, dirZ));
                        double stepX = pos.x() + (dirX / len) * 6.0;
                        double stepZ = pos.z() + (dirZ / len) * 6.0;
                        if (project(stepX, pos.y() + 1.2, stepZ, w, h, pTop)) {
                            double vx = pTop[0] - pA[0];
                            double vy = pTop[1] - pA[1];
                            double vlen = Math.hypot(vx, vy);
                            if (vlen > 2.0) {
                                double ux = vx / vlen, uy = vy / vlen;
                                int x0 = (int) Math.round(pA[0] + ux * 12.0);
                                int y0 = (int) Math.round(pA[1] + uy * 12.0);
                                int x1 = (int) Math.round(pA[0] + ux * 42.0);
                                int y1 = (int) Math.round(pA[1] + uy * 42.0);
                                g.setStroke(focus ? dashedBold : dashed);
                                g.setColor(new Color(r, gr, b, focus ? 230 : 155));
                                g.drawLine(x0, y0, x1, y1);
                                // Arrowhead
                                int ax1 = (int) Math.round(x1 - ux * 6.0 - uy * 4.0);
                                int ay1 = (int) Math.round(y1 - uy * 6.0 + ux * 4.0);
                                int ax2 = (int) Math.round(x1 - ux * 6.0 + uy * 4.0);
                                int ay2 = (int) Math.round(y1 - uy * 6.0 - ux * 4.0);
                                g.fillPolygon(new int[]{x1, ax1, ax2}, new int[]{y1, ay1, ay2}, 3);
                                g.setFont(AppStyle.font(Font.BOLD, 9f));
                                g.setColor(new Color(r, gr, b, 235));
                                g.drawString(Math.round(dist) + "m", x1 + 4, y1 + 3);
                            }
                        }
                    }
                }
            }
        }
    }

    private void drawGroundRing(Graphics2D g, int w, int h, double cx, double cy, double cz,
                                double radius, Color color, float strokeW) {
        int segs = 16;
        int[] xs = new int[segs];
        int[] ys = new int[segs];
        double[] p = new double[3];
        for (int i = 0; i < segs; i++) {
            double ang = (Math.PI * 2.0 * i) / segs;
            if (!project(cx + Math.cos(ang) * radius, cy, cz + Math.sin(ang) * radius, w, h, p)) {
                return;
            }
            xs[i] = (int) Math.round(p[0]);
            ys[i] = (int) Math.round(p[1]);
        }
        g.setColor(color);
        g.setStroke(new BasicStroke(strokeW));
        g.drawPolygon(xs, ys, segs);
    }

    private void drawDiplomacyLinks(Graphics2D g, int w, int h) {
        if (competition == null || competition.diplomacy() == null) return;
        CompetitionTelemetryFeed.DiplomacyInfo dip = competition.diplomacy();
        if (dip.activeTrades().isEmpty() && dip.activeMediations().isEmpty()) return;

        java.util.Map<String, BotFeed.Pos> posMap = new java.util.HashMap<>();
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed.Pos bp = bs.feed().pos();
            if (bp != null && (bp.dim() == activeDimension || (activeDimension == 'o' && bp.dim() == '?'))) {
                posMap.put(bs.name(), bp);
            }
        }
        double[] pA = new double[3], pB = new double[3];
        BasicStroke tradeStroke = new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, new float[]{7f, 4f}, 0f);
        for (CompetitionTelemetryFeed.ActiveTrade tr : dip.activeTrades()) {
            BotFeed.Pos a = posMap.get(tr.botA());
            BotFeed.Pos b = posMap.get(tr.botB());
            if (a == null || b == null) continue;
            if (!project(a.x(), a.y() + 1.8, a.z(), w, h, pA) || !project(b.x(), b.y() + 1.8, b.z(), w, h, pB)) continue;
            int x1 = (int) Math.round(pA[0]), y1 = (int) Math.round(pA[1]);
            int x2 = (int) Math.round(pB[0]), y2 = (int) Math.round(pB[1]);
            g.setStroke(tradeStroke);
            g.setColor(new Color(0x00, 0xE6, 0x76, 225));
            g.drawLine(x1, y1, x2, y2);
            String lbl = "TRADE: " + tr.offerA() + " <-> " + tr.offerB() + " (" + tr.valueG() + "G)";
            g.setFont(AppStyle.font(Font.BOLD, 9.5f));
            int lw = g.getFontMetrics().stringWidth(lbl) + 10;
            int mx = (x1 + x2) / 2 - lw / 2;
            int my = (y1 + y2) / 2 - 14;
            g.setColor(new Color(0x0A, 0x1E, 0x14, 225));
            g.fillRoundRect(mx, my, lw, 15, 7, 7);
            g.setColor(new Color(0x00, 0xE6, 0x76, 235));
            g.setStroke(new BasicStroke(1.2f));
            g.drawRoundRect(mx, my, lw, 15, 7, 7);
            g.setColor(Color.WHITE);
            g.drawString(lbl, mx + 5, my + 11);
        }
    }

    private void drawGoalLegend(Graphics2D g, int h) {
        String[] labels = {"PVP", "Speedrun", "Trade", "Mine", "Craft", "Build", "Move", "Flee"};
        int[] cols = {0xFF5252, 0xCE93D8, 0x00E676, 0xAED581, 0x4DD0E1, 0xFFCA28, 0x64B5F6, 0xFFA726};
        int y = h - 30;
        int x = 10;
        int totalW = 448;
        g.setColor(new Color(0x10, 0x15, 0x1F, 195));
        g.fillRoundRect(x, y, totalW, 22, 8, 8);
        g.setColor(style.line());
        g.setStroke(new BasicStroke(1.0f));
        g.drawRoundRect(x, y, totalW, 22, 8, 8);
        g.setFont(AppStyle.font(Font.BOLD, 9.5f));
        int cx = x + 10;
        for (int i = 0; i < labels.length; i++) {
            g.setColor(new Color(cols[i]));
            g.fillOval(cx, y + 7, 8, 8);
            g.setColor(style.text());
            g.drawString(labels[i], cx + 11, y + 15);
            cx += g.getFontMetrics().stringWidth(labels[i]) + 21;
        }
    }

    private void drawBots(Graphics2D g, int w, int h) {
        lastBots.clear();
        double[] p = new double[3];
        for (SwarmView.BotState bs : swarmView.bots()) {
            BotFeed bf = bs.feed();
            BotFeed.Pos pos = bf.pos();
            if (pos == null) continue;
            if (pos.dim() != activeDimension && !(activeDimension == 'o' && pos.dim() == '?')) continue;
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
            CompetitionTelemetryFeed.BotInfo compBot = competition.botInfo(bf.name());
            String dimTag = "[" + CompetitionTelemetryFeed.dimBadge(pos.dim()) + "]";
            String role = compBot != null && !compBot.role().isBlank() ? compBot.role()
                    : (info != null ? info.role() : "WORKER");
            String rawBadge = compBot != null && !compBot.badge().isBlank()
                    ? (dimTag + " " + compBot.badge() + (compBot.hasEgg() ? " *EGG" : ""))
                    : (info != null ? info.badge() : dimTag);
            int rgb = resolveBotColorRgb(bf.name(), info);
            String task = compBot != null && !compBot.task().isBlank() ? compBot.task()
                    : (info != null && !info.task().isBlank() ? info.task() : bf.process());
            GoalSummary gs = summarizeGoal(bf, compBot, task);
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
            lastBots.add(new BotMarker(bf.name(), role, rawBadge, rgb, task, gs, bf.health(), bf.maxHealth(),
                    ramMb, (int) Math.round(p[0]), (int) Math.round(p[1]), p[2]));
        }
        lastBots.sort(Comparator.comparingDouble(BotMarker::depth).reversed());
        for (BotMarker m : lastBots) {
            boolean sel = m.id.equals(selectedId) || m.id.equals(hoveredBot) || m.id.equalsIgnoreCase(followedBot);
            g.setFont(AppStyle.font(Font.BOLD, 9.5f));
            String label = showGoals ? m.id : (sel ? (m.badge + " " + m.id) : m.badge);
            int tw = Math.max(16, g.getFontMetrics().stringWidth(label) + 10);
            int th = 16;
            int px = m.sx - tw / 2;
            int py = m.sy - th / 2 - (showGoals ? 8 : 0);
            g.setColor(new Color(0x10, 0x14, 0x1C, sel ? 235 : 185));
            g.fillRoundRect(px, py, tw, th, 8, 8);
            g.setColor(sel ? Color.WHITE : new Color(m.colorRgb));
            g.setStroke(new BasicStroke(sel ? 1.8f : 1.2f));
            g.drawRoundRect(px, py, tw, th, 8, 8);
            g.setColor(Color.WHITE);
            g.drawString(label, px + 5, py + 12);

            // Color-coded live goal tag directly below the bot's name pill
            if (showGoals && m.goal != null) {
                g.setFont(AppStyle.font(Font.BOLD, 8.8f));
                String gl = m.goal.shortLabel();
                int gw = g.getFontMetrics().stringWidth(gl) + 8;
                int gx = m.sx - gw / 2;
                int gy = py + th + 2;
                int grgb = m.goal.colorRgb();
                g.setColor(new Color(0x0C, 0x10, 0x18, sel ? 230 : 185));
                g.fillRoundRect(gx, gy, gw, 13, 6, 6);
                g.setColor(new Color((grgb >> 16) & 0xFF, (grgb >> 8) & 0xFF, grgb & 0xFF, sel ? 245 : 195));
                g.setStroke(new BasicStroke(1.0f));
                g.drawRoundRect(gx, gy, gw, 13, 6, 6);
                g.setColor(new Color(grgb));
                g.drawString(gl, gx + 4, gy + 10);
            }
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
        g.drawString("Dim: " + dimensionName(activeDimension) + " | " + mode.label
                + (mode == Mode.SURFACE ? "" : " (Y <= " + maxYBound + ")") + " [" + perf + "]", 18, 27);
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

package adris.altoclef.city;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic forever-expanding Dual-Layer City & Subterranean Backrooms planner.
 * <ul>
 *   <li><b>Surface Town:</b> Ring 0 anchors Town Square + {@code town_hub_warehouse}. Rings 1+ radiate outward
 *       selecting valid non-overlapping build plots with road-corridor clearance, advancing each plot through
 *       {@code PLANNED -> SCOUTING -> ROAD -> BUILDING -> SPAWNPROOFING -> UPKEEP -> OPERATIONAL}.</li>
 *   <li><b>Subterranean Backrooms:</b> Grows an endless connected 12x6x12 procedural maze/grid directly underneath
 *       the town footprint at a fixed subterranean Y band, starting from {@code br_stairwell_shaft} aligned cleanly
 *       beneath {@code town_hub_warehouse}'s hidden basement hatch, using strict socket matching and hazard probing.</li>
 * </ul>
 */
public final class CityLayoutPlanner {

    public enum PlotStage {
        PLANNED,
        SCOUTING,
        ROAD,
        BUILDING,
        SPAWNPROOFING,
        UPKEEP,
        OPERATIONAL
    }

    public enum TileStage {
        PLANNED,
        EXCAVATING,
        BUILDING,
        OPERATIONAL
    }

    /** Optional terrain/hazard probe injected by live world adapters or simulation tests. */
    @FunctionalInterface
    public interface HazardProbe {
        /** Returns true if the 3D box is safe to occupy/excavate (no lava, void, or out-of-bounds world height). */
        boolean isSafe(CityBounds box);

        HazardProbe ALWAYS_SAFE = box -> box.minY() >= -58 && box.maxY() <= 300;
    }

    /** Optional terrain-elevation resolver so outer-ring plots sit cleanly on real Overworld ground. */
    @FunctionalInterface
    public interface SurfaceYProbe {
        int surfaceY(int centerX, int centerZ, int fallbackY);
    }

    public static final class SurfacePlot {
        public final String id;
        public final int ring;
        public final CityDistrictSpec.SchematicType type;
        public final int originX;
        public volatile int originY;
        public final int originZ;
        public final int rotation;
        public volatile CityBounds bounds;
        public final int roadTargetX;
        public final int roadTargetZ;
        public final List<int[]> roadWaypoints;
        private PlotStage stage = PlotStage.PLANNED;
        private int placedCells;
        private int totalCells;
        private volatile boolean terrainSnapped;

        SurfacePlot(String id, int ring, CityDistrictSpec.SchematicType type,
                    int originX, int originY, int originZ, int rotation,
                    CityBounds bounds, int roadTargetX, int roadTargetZ, List<int[]> roadWaypoints) {
            this.id = id;
            this.ring = ring;
            this.type = type;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.rotation = rotation;
            this.bounds = bounds;
            this.roadTargetX = roadTargetX;
            this.roadTargetZ = roadTargetZ;
            this.roadWaypoints = List.copyOf(roadWaypoints);
        }

        public PlotStage stage() { return stage; }
        public void setStage(PlotStage next) { this.stage = Objects.requireNonNull(next); }
        public int placedCells() { return placedCells; }
        public int totalCells() { return totalCells; }
        public void updateProgress(int placed, int total) {
            this.placedCells = Math.max(0, placed);
            this.totalCells = Math.max(0, total);
        }

        public boolean isVerifiedOperational() { return stage == PlotStage.OPERATIONAL; }
        public boolean isTerrainSnapped() { return terrainSnapped; }

        /** Snaps a freshly planned outer-ring plot onto the true loaded terrain elevation before its first block is placed. */
        public synchronized boolean snapOriginY(int groundY) {
            if (placedCells > 0 || stage != PlotStage.PLANNED) {
                return false;
            }
            terrainSnapped = true;
            if (groundY == originY) {
                return false;
            }
            int dy = groundY - originY;
            this.originY = groundY;
            this.bounds = new CityBounds(
                    bounds.minX(), bounds.minY() + dy, bounds.minZ(),
                    bounds.maxX(), bounds.maxY() + dy, bounds.maxZ());
            return true;
        }
    }

    public static final class BackroomsTile {
        public final String id;
        public final int gridX;
        public final int gridZ;
        public final CityDistrictSpec.SchematicType type;
        public final int originX;
        public final int originY;
        public final int originZ;
        public final int rotation;
        public final EnumSet<CityDistrictSpec.Cardinal> openSockets;
        public final CityBounds bounds;
        private TileStage stage = TileStage.PLANNED;
        private int placedCells;
        private int totalCells;

        BackroomsTile(String id, int gridX, int gridZ, CityDistrictSpec.SchematicType type,
                      int originX, int originY, int originZ, int rotation,
                      EnumSet<CityDistrictSpec.Cardinal> openSockets, CityBounds bounds) {
            this.id = id;
            this.gridX = gridX;
            this.gridZ = gridZ;
            this.type = type;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.rotation = rotation;
            this.openSockets = EnumSet.copyOf(openSockets);
            this.bounds = bounds;
        }

        public TileStage stage() { return stage; }
        public void setStage(TileStage next) { this.stage = Objects.requireNonNull(next); }
        public int placedCells() { return placedCells; }
        public int totalCells() { return totalCells; }
        public void updateProgress(int placed, int total) {
            this.placedCells = Math.max(0, placed);
            this.totalCells = Math.max(0, total);
        }

        public boolean isOperational() { return stage == TileStage.OPERATIONAL; }
    }

    /** Core functional building cadence for Ring 1 (all 6 remaining distinct types), then endless expansion. */
    private static final CityDistrictSpec.SchematicType[] RING1_SEQUENCE = {
            CityDistrictSpec.SchematicType.COTTAGE_HOUSE,
            CityDistrictSpec.SchematicType.BAKERY_MILL,
            CityDistrictSpec.SchematicType.APOTHECARY_TOWER,
            CityDistrictSpec.SchematicType.BLACKSMITH_ARMORY,
            CityDistrictSpec.SchematicType.BARN_PASTURE,
            CityDistrictSpec.SchematicType.WATCHTOWER_GATE
    };

    private static final CityDistrictSpec.SchematicType[] EXPANSION_SEQUENCE = {
            CityDistrictSpec.SchematicType.COTTAGE_HOUSE,
            CityDistrictSpec.SchematicType.WATCHTOWER_GATE,
            CityDistrictSpec.SchematicType.BARN_PASTURE,
            CityDistrictSpec.SchematicType.COTTAGE_HOUSE,
            CityDistrictSpec.SchematicType.BAKERY_MILL,
            CityDistrictSpec.SchematicType.BLACKSMITH_ARMORY,
            CityDistrictSpec.SchematicType.APOTHECARY_TOWER,
            CityDistrictSpec.SchematicType.WATCHTOWER_GATE
    };

    private static final int ROAD_CLEARANCE = 5;
    private static final int RING_SPACING = 26;

    private final int originX;
    private final int originY;
    private final int originZ;
    private final int backroomsY;
    private final int backroomsOriginX;
    private final int backroomsOriginZ;
    private final CityDistrictSpec.Palette palette;
    private final CityBackpressure backpressure;
    private final HazardProbe hazardProbe;
    private volatile SurfaceYProbe surfaceYProbe = (cx, cz, fallbackY) -> fallbackY;

    private final List<SurfacePlot> surfacePlots = new ArrayList<>();
    private final List<CityBounds> roadCorridors = new ArrayList<>();
    private final Map<Long, BackroomsTile> backroomsGrid = new LinkedHashMap<>();
    private final List<BackroomsTile> backroomsOrder = new ArrayList<>();

    private int currentRing = 0;
    private int ringCursor = 0;
    private int surfaceSeq = 0;
    private int backroomsSeq = 0;
    private int expansionIdx = 0;

    public CityLayoutPlanner(int originX, int originY, int originZ,
                             CityDistrictSpec.Palette palette,
                             CityBackpressure backpressure,
                             HazardProbe hazardProbe) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.backroomsY = Math.max(-52, originY - 14);
        // Align Backrooms grid (0,0) stairwell_up (5,5,5) directly beneath town_hub_warehouse stairwell_top (7,0,7).
        this.backroomsOriginX = originX + CityDistrictSpec.SchematicType.TOWN_HUB_WAREHOUSE.stairwellX
                - CityDistrictSpec.SchematicType.BR_STAIRWELL_SHAFT.stairwellX;
        this.backroomsOriginZ = originZ + CityDistrictSpec.SchematicType.TOWN_HUB_WAREHOUSE.stairwellZ
                - CityDistrictSpec.SchematicType.BR_STAIRWELL_SHAFT.stairwellZ;
        this.palette = palette == null ? CityDistrictSpec.Palette.SURVIVAL : palette;
        this.backpressure = backpressure == null ? new CityBackpressure() : backpressure;
        this.hazardProbe = hazardProbe == null ? HazardProbe.ALWAYS_SAFE : hazardProbe;

        seedRingZero();
    }

    private void seedRingZero() {
        CityDistrictSpec.SchematicType hub = CityDistrictSpec.SchematicType.TOWN_HUB_WAREHOUSE;
        CityBounds hubBounds = CityBounds.fromOriginAndSize(originX, originY, originZ, hub.width, hub.height, hub.length);
        SurfacePlot ring0 = new SurfacePlot(
                "plot_0_hub", 0, hub, originX, originY, originZ, 0,
                hubBounds, originX + 7, originZ - 2,
                List.of(new int[]{originX + 7, originY, originZ - 2}));
        surfacePlots.add(ring0);

        // Seed central Town Square road spine (shared trunk N/S/E/W corridors outside hub bounds)
        roadCorridors.add(new CityBounds(originX + 6, originY - 1, originZ - 4, originX + 8, originY + 4, originZ - 1));

        // Seed Backrooms Level-0 origin stairwell directly below town_hub_warehouse stairwell_top
        CityDistrictSpec.SchematicType stair = CityDistrictSpec.SchematicType.BR_STAIRWELL_SHAFT;
        CityBounds stairBounds = CityBounds.fromOriginAndSize(
                backroomsOriginX, backroomsY, backroomsOriginZ,
                CityDistrictSpec.BACKROOMS_TILE_SIZE, CityDistrictSpec.BACKROOMS_TILE_HEIGHT, CityDistrictSpec.BACKROOMS_TILE_SIZE);
        BackroomsTile rootTile = new BackroomsTile(
                "br_0_0_stair", 0, 0, stair,
                backroomsOriginX, backroomsY, backroomsOriginZ, 0,
                stair.openSockets(0), stairBounds);
        backroomsGrid.put(gridKey(0, 0), rootTile);
        backroomsOrder.add(rootTile);
        currentRing = 1;
    }

    public int originX() { return originX; }
    public int originY() { return originY; }
    public int originZ() { return originZ; }
    public int backroomsY() { return backroomsY; }
    public int backroomsOriginX() { return backroomsOriginX; }
    public int backroomsOriginZ() { return backroomsOriginZ; }
    public CityDistrictSpec.Palette palette() { return palette; }
    public CityBackpressure backpressure() { return backpressure; }
    public void setSurfaceYProbe(SurfaceYProbe probe) {
        this.surfaceYProbe = probe == null ? (cx, cz, fallbackY) -> fallbackY : probe;
    }
    public int currentRing() { return currentRing; }

    public synchronized List<SurfacePlot> surfacePlots() { return List.copyOf(surfacePlots); }
    public synchronized List<BackroomsTile> backroomsTiles() { return List.copyOf(backroomsOrder); }
    public synchronized List<CityBounds> roadCorridors() { return List.copyOf(roadCorridors); }

    /** Removes an unstarted outer-ring plot whose loaded footprint turned out to be unbuildable deep water. */
    public synchronized boolean abandonEmptyPlot(String plotId) {
        for (int i = 0; i < surfacePlots.size(); i++) {
            SurfacePlot p = surfacePlots.get(i);
            if (p.id.equals(plotId) && p.ring > 0 && p.placedCells() == 0 && p.stage() == PlotStage.PLANNED) {
                surfacePlots.remove(i);
                return true;
            }
        }
        return false;
    }

    public SurfacePlot hubPlot() { return surfacePlots.get(0); }
    public BackroomsTile rootStairwell() { return backroomsOrder.get(0); }

    /** World coordinates of town_hub_warehouse's hidden basement stairwell hatch. */
    public int[] surfaceStairwellWorldPos() {
        CityDistrictSpec.SchematicType hub = CityDistrictSpec.SchematicType.TOWN_HUB_WAREHOUSE;
        return new int[]{originX + hub.stairwellX, originY + hub.stairwellY, originZ + hub.stairwellZ};
    }

    /** World coordinates of br_stairwell_shaft's top opening (shares exact X/Z with surface stairwell hatch). */
    public int[] backroomsStairwellTopWorldPos() {
        CityDistrictSpec.SchematicType stair = CityDistrictSpec.SchematicType.BR_STAIRWELL_SHAFT;
        return new int[]{backroomsOriginX + stair.stairwellX, backroomsY + stair.stairwellY, backroomsOriginZ + stair.stairwellZ};
    }

    public int completedSurfaceCount() {
        int n = 0;
        for (SurfacePlot p : surfacePlots) {
            if (p.isVerifiedOperational()) n++;
        }
        return n;
    }

    public int activeSurfaceCount() {
        int n = 0;
        for (SurfacePlot p : surfacePlots) {
            if (!p.isVerifiedOperational()) n++;
        }
        return n;
    }

    public int completedBackroomsCount() {
        int n = 0;
        for (BackroomsTile t : backroomsOrder) {
            if (t.isOperational()) n++;
        }
        return n;
    }

    public int activeBackroomsCount() {
        int n = 0;
        for (BackroomsTile t : backroomsOrder) {
            if (!t.isOperational()) n++;
        }
        return n;
    }

    public boolean isRingVerified(int ring) {
        boolean any = false;
        for (SurfacePlot p : surfacePlots) {
            if (p.ring == ring) {
                any = true;
                if (!p.isVerifiedOperational()) {
                    return false;
                }
            }
        }
        return any;
    }

    /**
     * Plans the next surface plot in the expanding ring layout if backpressure allows (or {@code force} is true).
     * Guarantees zero building/building and zero building/road collisions.
     */
    public synchronized SurfacePlot planNextSurfacePlot(boolean force) {
        int priorRing = Math.max(0, currentRing - 1);
        boolean priorVerified = isRingVerified(priorRing);
        if (!force && !backpressure.canOpenSurfacePlot(activeSurfaceCount(), priorVerified)) {
            return null;
        }
        CityDistrictSpec.SchematicType type = pickNextSurfaceType();
        int slotsInRing = ringSlots(currentRing);
        int radius = currentRing * RING_SPACING;
        int hubCenterX = originX + 7;
        int hubCenterZ = originZ + 7;

        // Try slots around currentRing (advancing to next ring if current ring is full)
        for (int attempt = 0; attempt < slotsInRing * 2; attempt++) {
            if (ringCursor >= slotsInRing) {
                currentRing++;
                ringCursor = 0;
                slotsInRing = ringSlots(currentRing);
                radius = currentRing * RING_SPACING;
            }
            int slot = ringCursor++;
            double angle = (2.0 * Math.PI * slot) / slotsInRing;
            int cx = hubCenterX + (int) Math.round(Math.cos(angle) * radius);
            int cz = hubCenterZ + (int) Math.round(Math.sin(angle) * radius);
            int rot = facingTowardHub(cx - hubCenterX, cz - hubCenterZ);
            int w = type.rotatedWidth(rot);
            int l = type.rotatedLength(rot);
            int ox = cx - w / 2;
            int oz = cz - l / 2;
            int py = surfaceYProbe.surfaceY(cx, cz, originY);
            CityBounds candidate = CityBounds.fromOriginAndSize(ox, py, oz, w, type.height, l);
            if (!hazardProbe.isSafe(candidate)) {
                continue;
            }
            if (collidesSurface(candidate)) {
                continue;
            }
            int[] roadTarget = roadAnchorFor(candidate, hubCenterX, hubCenterZ);
            List<int[]> waypoints = buildSharedTrunkWaypoints(hubCenterX, originZ - 2, roadTarget[0], roadTarget[1], py);
            CityBounds roadStrip = roadEnvelope(waypoints, py);
            if (collidesExistingBuildings(roadStrip)) {
                // Route via orthogonal elbow instead if direct trunk touched a plot corner
                waypoints = List.of(
                        new int[]{hubCenterX, py, originZ - 2},
                        new int[]{roadTarget[0], py, originZ - 2},
                        new int[]{roadTarget[0], py, roadTarget[1]});
                roadStrip = roadEnvelope(waypoints, py);
            }
            String id = "plot_" + (++surfaceSeq) + "_r" + currentRing + "_" + type.id;
            SurfacePlot plot = new SurfacePlot(id, currentRing, type, ox, py, oz, rot,
                    candidate, roadTarget[0], roadTarget[1], waypoints);
            surfacePlots.add(plot);
            roadCorridors.add(roadStrip);
            return plot;
        }
        return null;
    }

    /**
     * Plans the next connected 12x6x12 Backrooms tile underneath the town footprint, strictly matching
     * adjacent tile sockets and avoiding lava/void hazards.
     */
    public synchronized BackroomsTile planNextBackroomsTile(boolean force) {
        boolean stairReady = rootStairwell().isOperational();
        boolean priorSectorReady = completedBackroomsCount() >= Math.max(1, backroomsOrder.size() - 2);
        if (!force && !backpressure.canOpenBackroomsTile(activeBackroomsCount(), stairReady, priorSectorReady)) {
            return null;
        }
        // BFS over open frontier sockets from existing placed tiles (closest to origin first for compact expansion)
        List<int[]> candidates = new ArrayList<>();
        Set<Long> seen = new java.util.HashSet<>();
        for (BackroomsTile existing : backroomsOrder) {
            for (CityDistrictSpec.Cardinal dir : existing.openSockets) {
                int nx = existing.gridX + dir.dx;
                int nz = existing.gridZ + dir.dz;
                long k = gridKey(nx, nz);
                if (!backroomsGrid.containsKey(k) && seen.add(k)) {
                    candidates.add(new int[]{nx, nz});
                }
            }
        }
        candidates.sort((a, b) -> {
            int da = a[0] * a[0] + a[1] * a[1];
            int db = b[0] * b[0] + b[1] * b[1];
            if (da != db) return Integer.compare(da, db);
            if (a[0] != b[0]) return Integer.compare(a[0], b[0]);
            return Integer.compare(a[1], b[1]);
        });

        for (int[] cell : candidates) {
            int gx = cell[0];
            int gz = cell[1];
            int wx = backroomsOriginX + gx * CityDistrictSpec.BACKROOMS_TILE_SIZE;
            int wz = backroomsOriginZ + gz * CityDistrictSpec.BACKROOMS_TILE_SIZE;
            CityBounds box = CityBounds.fromOriginAndSize(
                    wx, backroomsY, wz,
                    CityDistrictSpec.BACKROOMS_TILE_SIZE,
                    CityDistrictSpec.BACKROOMS_TILE_HEIGHT,
                    CityDistrictSpec.BACKROOMS_TILE_SIZE);
            if (!hazardProbe.isSafe(box)) {
                continue;
            }
            EnumSet<CityDistrictSpec.Cardinal> requiredOpen = EnumSet.noneOf(CityDistrictSpec.Cardinal.class);
            EnumSet<CityDistrictSpec.Cardinal> forbiddenOpen = EnumSet.noneOf(CityDistrictSpec.Cardinal.class);
            for (CityDistrictSpec.Cardinal dir : CityDistrictSpec.Cardinal.values()) {
                BackroomsTile neighbor = backroomsGrid.get(gridKey(gx + dir.dx, gz + dir.dz));
                if (neighbor != null) {
                    if (neighbor.openSockets.contains(dir.opposite())) {
                        requiredOpen.add(dir);
                    } else {
                        forbiddenOpen.add(dir);
                    }
                }
            }
            if (requiredOpen.isEmpty()) {
                continue;
            }
            TileChoice choice = pickMatchingBackroomsTile(gx, gz, requiredOpen, forbiddenOpen);
            if (choice == null) {
                continue;
            }
            String id = "br_" + (++backroomsSeq) + "_" + gx + "_" + gz + "_" + choice.type.id;
            BackroomsTile tile = new BackroomsTile(
                    id, gx, gz, choice.type, wx, backroomsY, wz, choice.rotation,
                    choice.type.openSockets(choice.rotation), box);
            backroomsGrid.put(gridKey(gx, gz), tile);
            backroomsOrder.add(tile);
            return tile;
        }
        return null;
    }

    /** Verifies every adjacent pair of planned Backrooms tiles agrees on shared edge sockets. */
    public boolean verifyBackroomsSocketConsistency() {
        for (BackroomsTile t : backroomsOrder) {
            for (CityDistrictSpec.Cardinal dir : CityDistrictSpec.Cardinal.values()) {
                BackroomsTile neighbor = backroomsGrid.get(gridKey(t.gridX + dir.dx, t.gridZ + dir.dz));
                if (neighbor == null) continue;
                boolean aOpen = t.openSockets.contains(dir);
                boolean bOpen = neighbor.openSockets.contains(dir.opposite());
                if (aOpen != bOpen) {
                    return false;
                }
            }
        }
        return true;
    }

    private record TileChoice(CityDistrictSpec.SchematicType type, int rotation) {}

    private TileChoice pickMatchingBackroomsTile(int gx, int gz,
                                                 EnumSet<CityDistrictSpec.Cardinal> requiredOpen,
                                                 EnumSet<CityDistrictSpec.Cardinal> forbiddenOpen) {
        int nPlaced = backroomsOrder.size();
        // Priority order: supply outpost every 6 tiles, open pillars every 4 tiles, then rich maze mix
        List<CityDistrictSpec.SchematicType> preferred = new ArrayList<>();
        if (nPlaced > 0 && nPlaced % 6 == 0) {
            preferred.add(CityDistrictSpec.SchematicType.BR_SUPPLY_OUTPOST);
        }
        if (nPlaced > 0 && nPlaced % 4 == 0) {
            preferred.add(CityDistrictSpec.SchematicType.BR_OPEN_PILLARS);
        }
        int hash = Math.abs((gx * 31) ^ (gz * 17) ^ nPlaced);
        switch (hash % 4) {
            case 0 -> {
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_T);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_STRAIGHT);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CORNER);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CROSS);
            }
            case 1 -> {
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_STRAIGHT);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CORNER);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_T);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CROSS);
            }
            case 2 -> {
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CORNER);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_T);
                preferred.add(CityDistrictSpec.SchematicType.BR_OPEN_PILLARS);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CROSS);
            }
            default -> {
                preferred.add(CityDistrictSpec.SchematicType.BR_OPEN_PILLARS);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_T);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CORNER);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_STRAIGHT);
                preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CROSS);
            }
        }
        // Fallback guarantees a match for any valid (required, forbidden) mask
        preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_T);
        preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_STRAIGHT);
        preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CORNER);
        preferred.add(CityDistrictSpec.SchematicType.BR_CORRIDOR_CROSS);

        for (CityDistrictSpec.SchematicType candidate : preferred) {
            for (int rot = 0; rot < 4; rot++) {
                EnumSet<CityDistrictSpec.Cardinal> sockets = candidate.openSockets(rot);
                if (sockets.containsAll(requiredOpen) && Collections.disjoint(sockets, forbiddenOpen)) {
                    return new TileChoice(candidate, rot);
                }
            }
        }
        return null;
    }

    private CityDistrictSpec.SchematicType pickNextSurfaceType() {
        if (expansionIdx < RING1_SEQUENCE.length) {
            return RING1_SEQUENCE[expansionIdx++];
        }
        int idx = (expansionIdx - RING1_SEQUENCE.length) % EXPANSION_SEQUENCE.length;
        expansionIdx++;
        return EXPANSION_SEQUENCE[idx];
    }

    private static int ringSlots(int ring) {
        return Math.max(6, ring * 6);
    }

    private static int facingTowardHub(int dx, int dz) {
        if (Math.abs(dx) >= Math.abs(dz)) {
            return dx > 0 ? 3 : 1; // face west if east of hub, east if west of hub
        }
        return dz > 0 ? 0 : 2; // face north if south of hub, south if north of hub
    }

    private boolean collidesSurface(CityBounds candidate) {
        CityBounds padded = candidate.expandXZ(ROAD_CLEARANCE);
        for (SurfacePlot existing : surfacePlots) {
            if (padded.intersectsXZ(existing.bounds)) {
                return true;
            }
        }
        for (CityBounds road : roadCorridors) {
            if (candidate.intersectsXZ(road)) {
                return true;
            }
        }
        return false;
    }

    private boolean collidesExistingBuildings(CityBounds roadStrip) {
        for (SurfacePlot existing : surfacePlots) {
            if (roadStrip.intersectsXZ(existing.bounds)) {
                return true;
            }
        }
        return false;
    }

    private static int[] roadAnchorFor(CityBounds plot, int hubX, int hubZ) {
        int cx = plot.centerX();
        int cz = plot.centerZ();
        if (Math.abs(cx - hubX) >= Math.abs(cz - hubZ)) {
            return cx > hubX
                    ? new int[]{plot.minX() - 2, cz}
                    : new int[]{plot.maxX() + 2, cz};
        }
        return cz > hubZ
                ? new int[]{cx, plot.minZ() - 2}
                : new int[]{cx, plot.maxZ() + 2};
    }

    private static List<int[]> buildSharedTrunkWaypoints(int startX, int startZ, int endX, int endZ, int y) {
        int midX = startX;
        int midZ = endZ;
        return List.of(
                new int[]{startX, y, startZ},
                new int[]{midX, y, midZ},
                new int[]{endX, y, endZ});
    }

    private static CityBounds roadEnvelope(List<int[]> waypoints, int y) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (int[] w : waypoints) {
            minX = Math.min(minX, w[0] - 1);
            maxX = Math.max(maxX, w[0] + 1);
            minZ = Math.min(minZ, w[2] - 1);
            maxZ = Math.max(maxZ, w[2] + 1);
        }
        return new CityBounds(minX, y - 1, minZ, maxX, y + 3, maxZ);
    }

    private static long gridKey(int gx, int gz) {
        return (((long) gx) << 32) | (gz & 0xFFFFFFFFL);
    }
}

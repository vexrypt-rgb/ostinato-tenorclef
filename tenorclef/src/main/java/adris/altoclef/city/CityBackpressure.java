package adris.altoclef.city;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Resource & completion backpressure policy preventing runaway ring or Backrooms expansion
 * before earlier districts are verified or warehouse reserves exceed configured material floors.
 */
public final class CityBackpressure {

    public record Floors(int planks, int cobblestone, int torches, int food,
                         int maxConcurrentSurfacePlots, int maxConcurrentBackroomsTiles) {
        public static Floors defaults() {
            return new Floors(64, 128, 32, 32, 3, 4);
        }
    }

    private final Floors floors;
    private final Map<String, Integer> warehouseStock = new LinkedHashMap<>();

    public CityBackpressure() {
        this(Floors.defaults());
    }

    public CityBackpressure(Floors floors) {
        this.floors = floors == null ? Floors.defaults() : floors;
    }

    public Floors floors() { return floors; }

    public synchronized void updateStock(String itemId, int count) {
        if (itemId == null || itemId.isBlank()) return;
        warehouseStock.put(itemId.trim().toLowerCase(), Math.max(0, count));
    }

    public synchronized void addStock(String itemId, int delta) {
        if (itemId == null || itemId.isBlank()) return;
        String key = itemId.trim().toLowerCase();
        warehouseStock.put(key, Math.max(0, warehouseStock.getOrDefault(key, 0) + delta));
    }

    public synchronized int stockOf(String itemId) {
        return warehouseStock.getOrDefault(itemId.toLowerCase(), 0);
    }

    public synchronized Map<String, Integer> snapshotStock() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(warehouseStock));
    }

    public synchronized boolean reservesAboveFloors() {
        int planks = stockOf("oak_planks") + stockOf("spruce_planks") + stockOf("birch_planks") + stockOf("planks");
        int cobble = stockOf("cobblestone") + stockOf("stone_bricks") + stockOf("smooth_sandstone") + stockOf("sandstone");
        int torches = stockOf("torch") + stockOf("lantern") + stockOf("glowstone");
        int food = stockOf("bread") + stockOf("cooked_beef") + stockOf("cooked_porkchop") + stockOf("baked_potato") + stockOf("food");
        return planks >= floors.planks()
                && cobble >= floors.cobblestone()
                && torches >= floors.torches()
                && food >= floors.food();
    }

    /**
     * Allows opening a new surface plot when active unfinished surface plots are below the concurrency cap
     * AND either all prior rings are verified complete OR warehouse reserves exceed configured floors.
     */
    public synchronized boolean canOpenSurfacePlot(int activeSurfacePlots, boolean priorRingVerified) {
        if (activeSurfacePlots >= floors.maxConcurrentSurfacePlots()) {
            return false;
        }
        return priorRingVerified || reservesAboveFloors();
    }

    /**
     * Allows opening a new Backrooms module when active subterranean jobs are below cap
     * AND either the stairwell/previous sector is verified OR reserves exceed floors.
     */
    public synchronized boolean canOpenBackroomsTile(int activeBackroomsTiles, boolean stairwellOperational, boolean priorSectorVerified) {
        if (!stairwellOperational) {
            return false;
        }
        if (activeBackroomsTiles >= floors.maxConcurrentBackroomsTiles()) {
            return false;
        }
        return priorSectorVerified || reservesAboveFloors();
    }
}

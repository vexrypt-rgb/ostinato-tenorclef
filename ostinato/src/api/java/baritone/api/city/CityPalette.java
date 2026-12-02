package baritone.api.city;

import java.util.Locale;

/**
 * Material palette for subterranean Backrooms modules.
 * <ul>
 *   <li>{@link #SURVIVAL}: readily craftable overworld materials (smooth sandstone, birch/oak planks,
 *       brown terracotta, glowstone/lantern recessed lights) — default for survival bots.</li>
 *   <li>{@link #AUTHENTIC}: liminal Level-0 aesthetic (yellow terracotta wallpaper, stripped birch logs,
 *       brown wool damp carpet, ochre froglight fluorescent ceiling panels).</li>
 * </ul>
 */
public enum CityPalette {
    SURVIVAL,
    AUTHENTIC;

    public static CityPalette parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return SURVIVAL;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "survival", "default", "standard" -> SURVIVAL;
            case "authentic", "liminal", "level0", "backrooms" -> AUTHENTIC;
            default -> throw new IllegalArgumentException("palette must be survival or authentic, got: " + raw);
        };
    }

    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Remaps a survival-palette Backrooms block id to the requested palette while preserving
     * functional containers/workstations and structural non-Backrooms blocks untouched.
     */
    public String mapBackroomsBlock(String block) {
        if (this == SURVIVAL || block == null) {
            return block;
        }
        return switch (block) {
            case "smooth_sandstone" -> "yellow_terracotta";
            case "birch_planks" -> "stripped_birch_log";
            case "spruce_planks" -> "oak_planks";
            case "oak_planks" -> "brown_wool";
            case "brown_terracotta" -> "brown_wool";
            case "sandstone" -> "smooth_sandstone";
            case "glowstone" -> "ochre_froglight";
            case "sea_lantern" -> "ochre_froglight";
            default -> block;
        };
    }
}

package baritone.api.competition;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure-JDK deterministic MC 26.3 Survival-Obtainable Item &amp; Block Manifest and weighted scoring model.
 *
 * <p>Scoring rules:
 * <ul>
 *   <li>Every standard survival-obtainable item/block = {@code 1 point} per unique ID collected by a team.</li>
 *   <li>{@code dragon_egg} is weighted at 10% of the total survival item pool value
 *       ({@code Math.round(totalManifestItems * 0.10)} points) and counts ONLY once safely deposited in
 *       that team's Home Vault / Trophy Pedestal (Capture-the-Egg rule).</li>
 * </ul>
 */
public final class SurvivalManifest {

    public static final String DRAGON_EGG_ID = "dragon_egg";

    public enum Domain {
        OVERWORLD,
        NETHER,
        THE_END,
        SILK_OR_SHEARS,
        CRAFT_SMELT_BREW
    }

    /**
     * Exact vanilla MC 26.3 item/block paths that are NOT obtainable in 100% vanilla survival
     * (creative-only, operator-only, unbreakable technical blocks, spawn eggs handled by suffix rule).
     */
    public static final Set<String> EXCLUDED_EXACT = Set.of(
            "air", "cave_air", "void_air",
            "bedrock", "barrier", "reinforced_deepslate",
            "command_block", "chain_command_block", "repeating_command_block", "command_block_minecart",
            "structure_block", "structure_void", "jigsaw",
            "spawner", "trial_spawner", "ominous_trial_spawner", "vault", "ominous_vault",
            "end_portal", "end_portal_frame", "end_gateway", "nether_portal",
            "light", "moving_piston", "piston_head",
            "debug_stick", "knowledge_book", "petrified_oak_slab",
            "test_block", "test_instance_block",
            "farmland", "dirt_path", "frogspawn", "budding_amethyst",
            "chorus_plant", "player_head", "bundle_filled",
            "infested_stone", "infested_cobblestone", "infested_stone_bricks",
            "infested_mossy_stone_bricks", "infested_cracked_stone_bricks",
            "infested_chiseled_stone_bricks", "infested_deepslate"
    );

    /** Mandatory End-dimension survival items that must always be verified present in the manifest. */
    public static final Set<String> REQUIRED_END_ITEMS = Set.of(
            "end_stone", "end_stone_bricks", "end_stone_brick_slab", "end_stone_brick_stairs", "end_stone_brick_wall",
            "chorus_fruit", "popped_chorus_fruit", "chorus_flower",
            "purpur_block", "purpur_pillar", "purpur_stairs", "purpur_slab",
            "end_rod", "shulker_shell", "shulker_box",
            "dragon_breath", "dragon_head", "elytra", "dragon_egg",
            "end_crystal", "ender_eye", "ender_pearl"
    );

    /** Mandatory Nether-dimension survival items that must always be verified present in the manifest. */
    public static final Set<String> REQUIRED_NETHER_ITEMS = Set.of(
            "netherrack", "nether_bricks", "blaze_rod", "blaze_powder", "ghast_tear",
            "magma_cream", "nether_wart", "soul_sand", "soul_soil", "glowstone_dust",
            "glowstone", "quartz", "ancient_debris", "netherite_scrap", "netherite_ingot",
            "blackstone", "gilded_blackstone", "crying_obsidian", "respawn_anchor",
            "crimson_stem", "warped_stem", "shroomlight", "basalt", "wither_skeleton_skull", "nether_star"
    );

    /** Mandatory Silk-Touch / Shears survival items. */
    public static final Set<String> REQUIRED_SILK_SHEARS_ITEMS = Set.of(
            "grass_block", "mycelium", "podzol", "ice", "packed_ice", "blue_ice",
            "glass", "bookshelf", "ender_chest", "bee_nest", "sculk", "sculk_catalyst",
            "sculk_sensor", "sculk_shrieker", "cobweb", "vine", "glow_lichen", "oak_leaves"
    );

    private final List<String> allIds;
    private final Set<String> idSet;
    private final Map<String, Domain> domains;
    private final int dragonEggWeight;

    private SurvivalManifest(List<String> allIds, Map<String, Domain> domains) {
        this.allIds = List.copyOf(allIds);
        this.idSet = Set.copyOf(allIds);
        this.domains = Collections.unmodifiableMap(new LinkedHashMap<>(domains));
        this.dragonEggWeight = Math.max(1, (int) Math.round(this.allIds.size() * 0.10));
    }

    /** Builds a deterministic manifest from a raw set of item/block IDs, filtering out unobtainables. */
    public static SurvivalManifest fromRawIds(Collection<String> rawIds) {
        TreeSet<String> sorted = new TreeSet<>();
        if (rawIds != null) {
            for (String raw : rawIds) {
                String norm = normalize(raw);
                if (!norm.isEmpty() && !isExcluded(norm)) {
                    sorted.add(norm);
                }
            }
        }
        Map<String, Domain> domainMap = new LinkedHashMap<>();
        for (String id : sorted) {
            domainMap.put(id, classifyDomain(id));
        }
        return new SurvivalManifest(List.copyOf(sorted), domainMap);
    }

    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.trim().toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return "";
        }
        int colon = text.indexOf(':');
        String ns = colon >= 0 ? text.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? text.substring(colon + 1) : text;
        if (ns.isEmpty() || path.isEmpty() || path.indexOf(':') >= 0) {
            return "";
        }
        return "minecraft".equals(ns) ? path : ns + ":" + path;
    }

    public static boolean isExcluded(String raw) {
        String id = normalize(raw);
        if (id.isEmpty()) {
            return true;
        }
        int colon = id.indexOf(':');
        String path = colon < 0 ? id : id.substring(colon + 1);
        if (EXCLUDED_EXACT.contains(path)) {
            return true;
        }
        if (path.endsWith("_spawn_egg")) {
            return true;
        }
        if (path.startsWith("infested_")) {
            return true;
        }
        return false;
    }

    public static Domain classifyDomain(String id) {
        String path = normalize(id);
        if (REQUIRED_END_ITEMS.contains(path)
                || path.startsWith("purpur_")
                || path.startsWith("end_stone")
                || path.endsWith("_shulker_box")
                || path.contains("chorus")
                || path.equals("end_rod")
                || path.equals("elytra")
                || path.equals("dragon_egg")
                || path.equals("dragon_head")
                || path.equals("dragon_breath")) {
            return Domain.THE_END;
        }
        if (REQUIRED_NETHER_ITEMS.contains(path)
                || path.startsWith("nether_")
                || path.startsWith("red_nether_")
                || path.startsWith("netherite_")
                || path.startsWith("crimson_")
                || path.startsWith("warped_")
                || path.startsWith("blackstone")
                || path.startsWith("polished_blackstone")
                || path.startsWith("quartz_")
                || path.startsWith("soul_")
                || path.contains("basalt")
                || path.contains("blaze")
                || path.contains("ghast")
                || path.contains("magma")
                || path.contains("piglin")
                || path.contains("wither_skeleton")
                || path.equals("shroomlight")
                || path.equals("crying_obsidian")
                || path.equals("respawn_anchor")
                || path.equals("lodestone")) {
            return Domain.NETHER;
        }
        if (REQUIRED_SILK_SHEARS_ITEMS.contains(path)
                || path.endsWith("_leaves")
                || path.endsWith("_ore")
                || path.endsWith("_coral")
                || path.endsWith("_coral_fan")
                || path.endsWith("_coral_block")
                || path.startsWith("sculk")) {
            return Domain.SILK_OR_SHEARS;
        }
        if (path.contains("potion")
                || path.contains("enchanted")
                || path.endsWith("_stained_glass")
                || path.endsWith("_stained_glass_pane")
                || path.endsWith("_terracotta")
                || path.endsWith("_concrete")
                || path.endsWith("_concrete_powder")
                || path.endsWith("_banner")
                || path.endsWith("_carpet")
                || path.endsWith("_bed")
                || path.endsWith("_candle")) {
            return Domain.CRAFT_SMELT_BREW;
        }
        return Domain.OVERWORLD;
    }

    public List<String> allIds() {
        return allIds;
    }

    public int totalItems() {
        return allIds.size();
    }

    public boolean contains(String rawId) {
        return idSet.contains(normalize(rawId));
    }

    public Domain domainOf(String rawId) {
        return domains.getOrDefault(normalize(rawId), Domain.OVERWORLD);
    }

    /** Weighted point value of the Dragon Egg = Math.round(totalManifestItems * 0.10). */
    public int dragonEggWeight() {
        return dragonEggWeight;
    }

    /** Point value of a standard item (1) or the Dragon Egg (dragonEggWeight). */
    public int itemWeight(String rawId) {
        return DRAGON_EGG_ID.equals(normalize(rawId)) ? dragonEggWeight : 1;
    }

    /**
     * Computes a team's total weighted score.
     *
     * <p>Every standard unique manifest item collected = 1 point.
     * {@code dragon_egg} does NOT score from simple pickup/inventory alone — it awards
     * {@link #dragonEggWeight()} points ONLY while {@code dragonEggSecuredInVault} is true.
     */
    public int computeScore(Collection<String> collectedUniqueIds, boolean dragonEggSecuredInVault) {
        int standardCount = 0;
        if (collectedUniqueIds != null) {
            TreeSet<String> seen = new TreeSet<>();
            for (String raw : collectedUniqueIds) {
                String id = normalize(raw);
                if (!id.isEmpty() && !DRAGON_EGG_ID.equals(id) && idSet.contains(id) && seen.add(id)) {
                    standardCount++;
                }
            }
        }
        return standardCount + (dragonEggSecuredInVault ? dragonEggWeight : 0);
    }

    /** Maximum achievable weighted score (all standard items + Dragon Egg secured). */
    public int maxPossibleScore() {
        int standardItems = idSet.contains(DRAGON_EGG_ID) ? allIds.size() - 1 : allIds.size();
        return standardItems + dragonEggWeight;
    }
}

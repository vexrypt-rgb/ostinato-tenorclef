package baritone.training.race;

// Ostinato: collection route for every_block_item, a pure function so it unit-tests without a world.
// It only names jobs and fixture ids; the live runner issues real #mine commands and reads the score back.

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The giver route: one mining job per obtainable block family, then one give for every item and block id
 * that no mining job can produce. Collectables with the same story id share one job, so all 16 wool
 * colours are one {@code #mine wool}.
 *
 * <p>The plan is derived from the catalog alone, so the same route works for a hand list in a test and
 * for the live 26.3 registry.
 */
public final class CollectPlan {

    /** Colours that share one wool job. */
    public static final List<String> COLOURS = List.of(
            "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black");

    /** Colour families where every colour has a block and an item of its own. */
    public static final List<String> COLOUR_FAMILIES = List.of(
            "wool", "carpet", "concrete", "concrete_powder", "terracotta", "stained_glass", "shulker_box");

    private static final Map<String, String> GROUP = groups();
    /** A story id's aliases: its own table, else an id that folds into it ({@code short_grass -> tall_grass}). */
    private static final Map<String, List<String>> ALIASES = reverse(aliases(), GROUP);

    /**
     * Ostinato: {@code short_grass} has no table of its own, but {@code tall_grass} folds into it and lists what
     * both drop, so the story id inherits that list.
     */
    private static Map<String, List<String>> reverse(Map<String, List<String>> own, Map<String, String> group) {
        Map<String, List<String>> out = new LinkedHashMap<>(own);
        for (Map.Entry<String, List<String>> entry : own.entrySet()) {
            String story = group.get(entry.getKey());
            if (story != null && !out.containsKey(story)) {
                List<String> merged = new ArrayList<>();
                merged.add(story);
                for (String id : entry.getValue()) {
                    if (!merged.contains(id)) {
                        merged.add(id);
                    }
                }
                for (Map.Entry<String, String> other : group.entrySet()) {
                    if (other.getValue().equals(story) && !merged.contains(other.getKey())) {
                        merged.add(other.getKey());
                    }
                }
                out.put(story, merged);
            }
        }
        return out;
    }

    /** One {@code #mine} job. */
    public static final class Job {
        /** Story ids this job stands for, in catalog order. */
        public final List<String> ids;
        public final String blocks;
        public final boolean anyDimension;

        Job(List<String> ids, String blocks) {
            this.ids = List.copyOf(ids);
            this.blocks = blocks;
            this.anyDimension = false;
        }

        /** The command body, without the leading {@code #mine }. */
        public String command() {
            return blocks;
        }

        public String first() {
            return ids.get(0);
        }

        @Override
        public String toString() {
            return command() + " -> " + String.join(",", ids);
        }
    }

    private final List<Job> jobs;
    private final List<String> gives;

    private CollectPlan(List<Job> jobs, List<String> gives) {
        this.jobs = List.copyOf(jobs);
        this.gives = List.copyOf(gives);
    }

    /**
     * Jobs cover every catalog id a block can yield (with its aliases); gives are the rest. Each id appears
     * in exactly one place, so a complete run needs every job and every give.
     */
    public static CollectPlan forCatalog(CollectableCatalog catalog, boolean miningOnly) {
        if (catalog == null) {
            throw new IllegalArgumentException("catalog");
        }
        Set<String> all = new LinkedHashSet<>(catalog.blocks());
        all.addAll(catalog.items());
        // Group id -> the catalog ids that route to it, catalog order preserved.
        Map<String, List<String>> byGroup = new LinkedHashMap<>();
        Map<String, String> groupBlocks = new LinkedHashMap<>();
        Set<String> coveredEarly = new LinkedHashSet<>();
        // Ostinato: a job covers the ids its block yields, so those ids are not given twice.
        for (String id : all) {
            String group = story(id);
            if (group.equals(id)) {
                continue;
            }
            for (String alias : jobIds(group)) {
                if (!alias.equals(group)) {
                    coveredEarly.add(alias);
                }
            }
        }
        for (String id : all) {
            String group = story(id);
            byGroup.computeIfAbsent(group, key -> new ArrayList<>()).add(id);
            if (!group.equals(id)) {
                groupBlocks.putIfAbsent(group, group);
            }
        }
        List<Job> jobs = new ArrayList<>();
        Set<String> covered = new LinkedHashSet<>();
        covered.addAll(coveredEarly);
        for (Map.Entry<String, List<String>> entry : byGroup.entrySet()) {
            String group = entry.getKey();
            String blocks = groupBlocks.get(group);
            if (blocks == null) {
                // No family behind this id: it is a job only when it is a block.
                if (!catalog.hasBlock(group)) {
                    continue;
                }
                blocks = group;
            } else if (!catalog.hasBlock(blocks) && !anyBlockOf(catalog, blocks)) {
                continue;
            }
            List<String> ids = new ArrayList<>();
            for (String id : entry.getValue()) {
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            }
            jobs.add(new Job(ids, blocks));
            covered.addAll(ids);
        }
        List<String> gives = new ArrayList<>();
        if (!miningOnly) {
            for (String id : all) {
                if (!covered.contains(id)) {
                    gives.add(id);
                }
            }
        }
        return new CollectPlan(jobs, gives);
    }

    public List<Job> jobs() {
        return jobs;
    }

    public List<String> gives() {
        return gives;
    }

    /** Commands the runner can actually issue: the mining jobs. Fixtures are harness-side server gives. */
    public List<String> commands() {
        List<String> out = new ArrayList<>();
        for (Job job : jobs) {
            out.add("#mine " + job.command());
        }
        return out;
    }

    /** Ids a job for {@code raw} stands for: the story id plus every alias. */
    public static List<String> jobIds(String raw) {
        String story = story(raw);
        List<String> ids = new ArrayList<>();
        ids.add(story);
        List<String> extra = ALIASES.get(story);
        if (extra != null) {
            for (String id : extra) {
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }

    /** The story id for a collectable: {@code white_wool} and {@code black_wool} are {@code wool}. */
    public static String story(String raw) {
        String id = CollectableCatalog.normalize(raw);
        String group = GROUP.get(id);
        return group == null ? id : group;
    }

    private static boolean anyBlockOf(CollectableCatalog catalog, String family) {
        for (String id : jobIds(family)) {
            if (catalog.hasBlock(id)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, String> groups() {
        Map<String, String> map = new LinkedHashMap<>();
        for (String family : COLOUR_FAMILIES) {
            for (String colour : COLOURS) {
                map.put(colour + "_" + family, family);
            }
        }
        // Ostinato: a stained glass pane has no block of its own to mine; it folds into the glass job.
        for (String colour : COLOURS) {
            map.put(colour + "_stained_glass_pane", "stained_glass");
        }
        map.put("glass_pane", "glass");
        map.put("moss_carpet", "moss_block");
        // Ostinato: dyes are items only, but a dye family id is a story of its own colours.
        for (String colour : COLOURS) {
            map.put(colour + "_dye", "dye");
        }
        map.put("tall_grass", "short_grass");
        map.put("tall_dry_grass", "short_dry_grass");
        map.put("large_fern", "fern");
        map.put("tall_seagrass", "seagrass");
        return map;
    }

    /**
     * Extra ids a job also completes. Only ids that the job's own block yields in survival (loot, silk
     * touch, or planting) are listed; a block mined with neither drop is not promised here.
     */
    private static Map<String, List<String>> aliases() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("grass_block", List.of("dirt", "short_grass", "wheat_seeds"));
        map.put("dirt", List.of("grass_block", "short_grass", "wheat_seeds"));
        map.put("coarse_dirt", List.of("dirt"));
        map.put("rooted_dirt", List.of("dirt", "hanging_roots"));
        map.put("mud", List.of("dirt"));
        map.put("podzol", List.of("dirt"));
        map.put("mycelium", List.of("dirt"));
        map.put("dirt_path", List.of("dirt"));
        map.put("farmland", List.of("dirt", "wheat_seeds"));
        map.put("gravel", List.of("flint"));
        map.put("sand", List.of("sandstone"));
        map.put("red_sand", List.of("sand", "sandstone"));
        map.put("clay", List.of("clay_ball", "brick"));
        map.put("snow", List.of("snowball", "snow_block"));
        map.put("snow_block", List.of("snowball", "snow"));
        map.put("ice", List.of("packed_ice"));
        map.put("packed_ice", List.of("ice", "blue_ice"));
        map.put("blue_ice", List.of("packed_ice"));
        map.put("stone", List.of("cobblestone"));
        map.put("cobblestone", List.of("stone", "andesite"));
        map.put("granite", List.of("stone", "cobblestone"));
        map.put("diorite", List.of("stone", "cobblestone"));
        map.put("andesite", List.of("stone", "cobblestone"));
        map.put("tuff", List.of("stone"));
        map.put("deepslate", List.of("cobbled_deepslate"));
        map.put("cobbled_deepslate", List.of("deepslate"));
        map.put("netherrack", List.of("nether_bricks"));
        map.put("blackstone", List.of("polished_blackstone"));
        map.put("basalt", List.of("smooth_basalt"));
        map.put("soul_soil", List.of("soul_sand"));
        map.put("end_stone", List.of("end_stone_bricks"));
        map.put("obsidian", List.of("crying_obsidian"));
        map.put("coal_ore", List.of("coal", "cobblestone"));
        map.put("deepslate_coal_ore", List.of("coal", "cobbled_deepslate"));
        map.put("iron_ore", List.of("raw_iron", "cobblestone"));
        map.put("deepslate_iron_ore", List.of("raw_iron", "cobbled_deepslate"));
        map.put("copper_ore", List.of("raw_copper", "cobblestone"));
        map.put("deepslate_copper_ore", List.of("raw_copper", "cobbled_deepslate"));
        map.put("gold_ore", List.of("raw_gold", "cobblestone"));
        map.put("deepslate_gold_ore", List.of("raw_gold", "cobbled_deepslate"));
        map.put("nether_gold_ore", List.of("raw_gold", "gold_ingot", "netherrack"));
        map.put("redstone_ore", List.of("redstone", "cobblestone"));
        map.put("deepslate_redstone_ore", List.of("redstone", "cobbled_deepslate"));
        map.put("lapis_ore", List.of("lapis_lazuli", "cobblestone"));
        map.put("deepslate_lapis_ore", List.of("lapis_lazuli", "cobbled_deepslate"));
        map.put("diamond_ore", List.of("diamond", "cobblestone"));
        map.put("deepslate_diamond_ore", List.of("diamond", "cobbled_deepslate"));
        map.put("emerald_ore", List.of("emerald", "cobblestone"));
        map.put("deepslate_emerald_ore", List.of("emerald", "cobbled_deepslate"));
        map.put("nether_quartz_ore", List.of("quartz", "netherrack"));
        map.put("ancient_debris", List.of("netherite_scrap", "netherrack"));
        map.put("magma_block", List.of("magma_cream"));
        map.put("glowstone", List.of("glowstone_dust"));
        map.put("slime_block", List.of("slime_ball"));
        map.put("honey_block", List.of("honey_bottle"));
        map.put("honeycomb_block", List.of("honeycomb"));
        map.put("bee_nest", List.of("honeycomb", "honey_bottle"));
        map.put("beehive", List.of("honeycomb", "honey_bottle"));
        map.put("amethyst_cluster", List.of("amethyst_shard"));
        map.put("budding_amethyst", List.of("amethyst_shard", "amethyst_cluster"));
        map.put("cobweb", List.of("string", "cobweb"));
        map.put("dead_bush", List.of("stick"));
        map.put("short_grass", List.of("wheat_seeds"));
        map.put("fern", List.of("wheat_seeds"));
        map.put("short_dry_grass", List.of("wheat_seeds"));
        map.put("tall_grass", List.of("short_grass", "wheat_seeds"));
        map.put("large_fern", List.of("fern", "wheat_seeds"));
        map.put("tall_dry_grass", List.of("short_dry_grass", "wheat_seeds"));
        map.put("sugar_cane", List.of("sugar"));
        map.put("wheat", List.of("wheat_seeds"));
        map.put("carrots", List.of("carrot"));
        map.put("potatoes", List.of("potato"));
        map.put("beetroots", List.of("beetroot", "beetroot_seeds"));
        map.put("pumpkin", List.of("pumpkin_seeds", "carved_pumpkin"));
        map.put("carved_pumpkin", List.of("pumpkin", "pumpkin_seeds"));
        map.put("melon", List.of("melon_slice", "melon_seeds"));
        map.put("cocoa", List.of("cocoa_beans"));
        map.put("sweet_berry_bush", List.of("sweet_berries"));
        map.put("cave_vines", List.of("glow_berries", "cave_vines_plant"));
        map.put("cave_vines_plant", List.of("glow_berries", "cave_vines"));
        map.put("kelp", List.of("dried_kelp"));
        map.put("kelp_plant", List.of("kelp", "dried_kelp"));
        map.put("sea_pickle", List.of("sea_pickle"));
        map.put("turtle_egg", List.of("turtle_egg"));
        map.put("sniffer_egg", List.of("sniffer_egg"));
        map.put("chorus_plant", List.of("chorus_fruit"));
        map.put("chorus_flower", List.of("chorus_fruit", "chorus_plant"));
        map.put("brown_mushroom_block", List.of("brown_mushroom"));
        map.put("red_mushroom_block", List.of("red_mushroom"));
        map.put("mushroom_stem", List.of("brown_mushroom", "red_mushroom"));
        map.put("moss_block", List.of("moss_carpet", "azalea", "flowering_azalea", "short_grass"));
        map.put("sculk", List.of("sculk_vein"));
        map.put("sculk_catalyst", List.of("sculk", "sculk_vein"));
        map.put("sculk_sensor", List.of("sculk", "sculk_vein"));
        map.put("sculk_shrieker", List.of("sculk", "sculk_vein"));
        map.put("bamboo", List.of("bamboo_sapling"));
        map.put("vine", List.of("vine"));
        map.put("glow_lichen", List.of("glow_lichen"));
        map.put("big_dripleaf", List.of("big_dripleaf", "big_dripleaf_stem"));
        map.put("small_dripleaf", List.of("big_dripleaf", "big_dripleaf_stem"));
        map.put("dripstone_block", List.of("pointed_dripstone"));
        map.put("pointed_dripstone", List.of("dripstone_block"));
        map.put("lily_pad", List.of("lily_pad"));
        map.put("sponge", List.of("wet_sponge"));
        map.put("wet_sponge", List.of("sponge"));
        map.put("infested_stone", List.of("stone", "cobblestone"));
        map.put("infested_cobblestone", List.of("cobblestone", "stone"));
        map.put("mossy_cobblestone", List.of("cobblestone", "stone"));
        map.put("seagrass", List.of("seagrass"));
        map.put("tall_seagrass", List.of("seagrass"));
        // Ostinato: every log job also gives the family's planks, sapling, and the odd drop.
        String[][] logs = {
                {"oak", "apple"},
                {"spruce"},
                {"birch"},
                {"jungle", "cocoa_beans"},
                {"acacia"},
                {"dark_oak", "apple"},
                {"mangrove", "mangrove_propagule"},
                {"cherry"},
                {"pale_oak"},
                {"bamboo", "bamboo_sapling"},
                {"crimson"},
                {"warped"},
        };
        for (String[] log : logs) {
            String wood = log[0];
            String stem = ("crimson".equals(wood) || "warped".equals(wood)) ? wood + "_stem" : wood + "_log";
            List<String> extra = new ArrayList<>();
            extra.add(wood + "_planks");
            if (!"crimson".equals(wood) && !"warped".equals(wood) && !"bamboo".equals(wood)) {
                extra.add(wood + "_sapling");
            }
            extra.add(wood + "_leaves");
            for (int i = 1; i < log.length; i++) {
                extra.add(log[i]);
            }
            map.put(stem, extra);
            map.put(wood + "_planks", List.of(stem));
        }
        // Ostinato: a wool job gives all 16 colours and their carpets (one sheep family, one dye each).
        for (String family : COLOUR_FAMILIES) {
            List<String> all = new ArrayList<>();
            for (String colour : COLOURS) {
                all.add(colour + "_" + family);
            }
            map.putIfAbsent(family, all);
        }
        return map;
    }

    /** Lower case id for a command argument. */
    public static String argument(String raw) {
        return CollectableCatalog.normalize(raw).toLowerCase(Locale.ROOT);
    }

    /** Ids with no job, sorted, for the report. */
    public List<String> unplanned(CollectableCatalog catalog) {
        Set<String> planned = new TreeSet<>();
        for (Job job : jobs) {
            planned.addAll(job.ids);
            // Ostinato: a mining job also covers the ids its block drops (short_grass -> wheat_seeds),
            // even though those ids have no block of their own and therefore no job entry.
            planned.addAll(jobIds(job.first()));
        }
        planned.addAll(gives);
        Set<String> missing = new TreeSet<>();
        Set<String> all = new LinkedHashSet<>(catalog.items());
        all.addAll(catalog.blocks());
        for (String id : all) {
            if (!planned.contains(id)) {
                missing.add(id);
            }
        }
        return new ArrayList<>(missing);
    }
}

package baritone.training.race;

import baritone.api.competition.SurvivalManifest;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;

import java.util.TreeSet;

/**
 * MC 26.3 registry-backed builder for {@link SurvivalManifest}.
 * Scans {@code BuiltInRegistries.ITEM} and {@code BuiltInRegistries.BLOCK} (filtering out only
 * creative/unobtainable IDs) so every vanilla survival-obtainable item and block across Overworld,
 * Nether, and The End is deterministically included.
 */
public final class SurvivalObtainableCatalog {

    private static volatile SurvivalManifest cached;

    private SurvivalObtainableCatalog() {
    }

    public static SurvivalManifest fromRegistry() {
        SurvivalManifest local = cached;
        if (local != null) {
            return local;
        }
        synchronized (SurvivalObtainableCatalog.class) {
            if (cached == null) {
                SharedConstants.tryDetectVersion();
                Bootstrap.bootStrap();
                cached = scan();
            }
            return cached;
        }
    }

    private static SurvivalManifest scan() {
        TreeSet<String> rawIds = new TreeSet<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == null || item == Items.AIR) {
                continue;
            }
            Identifier id = BuiltInRegistries.ITEM.getKey(item);
            if (id != null) {
                rawIds.add(toId(id));
            }
        }
        for (Block block : BuiltInRegistries.BLOCK) {
            if (block == null || block.defaultBlockState().isAir()) {
                continue;
            }
            Item asItem = block.asItem();
            if (asItem == null || asItem == Items.AIR) {
                continue;
            }
            Identifier id = BuiltInRegistries.BLOCK.getKey(block);
            if (id != null) {
                rawIds.add(toId(id));
            }
        }
        return SurvivalManifest.fromRawIds(rawIds);
    }

    private static String toId(Identifier id) {
        return "minecraft".equals(id.getNamespace()) ? id.getPath() : id.toString();
    }
}

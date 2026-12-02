package baritone.api.city;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.EnumMap;
import java.util.Map;

/**
 * Loader & exporter for the curated Living City & Subterranean Backrooms {@code .ost} schematic library.
 * Reads bundled {@code ost1} files from {@code /baritone/city/schematics/*.ost}, supports rotation &
 * {@link CityPalette} remapping, and writes world-anchored {@code #blueprint live} files atomically.
 */
public final class CitySchematicCatalog {

    private static final Map<CityBuildingKind, CitySchematicData> CACHE = new EnumMap<>(CityBuildingKind.class);

    private CitySchematicCatalog() {}

    public static synchronized CitySchematicData load(CityBuildingKind kind) {
        CitySchematicData cached = CACHE.get(kind);
        if (cached != null) {
            return cached;
        }
        String raw = readResourceText(kind.resourcePath());
        CitySchematicData parsed = CitySchematicData.readOst1(raw);
        CACHE.put(kind, parsed);
        return parsed;
    }

    public static CitySchematicData load(CityBuildingKind kind, CityPalette palette, int quarterTurns) {
        CitySchematicData base = load(kind);
        CitySchematicData mapped = base.withPalette(palette, kind.isBackrooms());
        return mapped.rotateCW(quarterTurns);
    }

    public static String readRawText(CityBuildingKind kind) {
        return readResourceText(kind.resourcePath());
    }

    /**
     * Writes a world-anchored {@code #blueprint live} `.ost` file atomically into {@code blueprintsDir}
     * so headless/graphical bots and {@code --layout editor} can immediately build or inspect it.
     */
    public static Path writeLiveBlueprint(Path blueprintsDir, String blueprintName,
                                          CityBuildingKind kind, CityPalette palette, int quarterTurns,
                                          int originX, int originY, int originZ, long version) throws IOException {
        Files.createDirectories(blueprintsDir);
        CitySchematicData data = load(kind, palette, quarterTurns);
        String text = data.writeOst1(blueprintName, originX, originY, originZ, version);
        Path target = blueprintsDir.resolve(blueprintName + ".ost");
        Path tmp = blueprintsDir.resolve(blueprintName + ".ost.tmp");
        Files.writeString(tmp, text, StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        return target;
    }

    /** Exports all 14 portable `.ost` schematics into {@code targetDir} for inspection in `--layout editor`. */
    public static void exportAllPortable(Path targetDir, CityPalette palette) throws IOException {
        Files.createDirectories(targetDir);
        for (CityBuildingKind kind : CityBuildingKind.values()) {
            CitySchematicData data = load(kind, palette, 0);
            Files.writeString(targetDir.resolve(kind.fileName()), data.writeOst1(), StandardCharsets.UTF_8);
        }
    }

    private static String readResourceText(String resourcePath) {
        try (InputStream in = CitySchematicCatalog.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled city schematic resource: " + resourcePath);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read bundled schematic: " + resourcePath, e);
        }
    }
}

package adris.altoclef.tasks.brewing;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Persists the configured {@link CombatPotionKit} as {@code entry.N=<form>:<potion>|<below>|<target>} lines, written
 * atomically so a crash never leaves half a kit. A line that no longer parses (or names a potion that can no longer be
 * brewed) is skipped and reported rather than blocking the rest of the kit.
 */
public final class CombatKitStore {

    public static final String FILE_NAME = "combat-potion-kit.properties";

    private final Path file;
    private final List<String> skipped = new ArrayList<>();

    public CombatKitStore(Path file) {
        this.file = file;
    }

    public Path file() {
        return file;
    }

    /** Lines of the last {@link #load()} that were ignored, with the reason. */
    public synchronized List<String> skippedLines() {
        return List.copyOf(skipped);
    }

    public synchronized CombatPotionKit load() {
        skipped.clear();
        if (!Files.isRegularFile(file)) {
            return CombatPotionKit.empty();
        }
        Properties props = new Properties();
        try {
            props.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            skipped.add("could not read " + file + ": " + e.getMessage());
            return CombatPotionKit.empty();
        }
        List<CombatPotionKit.Entry> entries = new ArrayList<>();
        for (String key : props.stringPropertyNames().stream().sorted().toList()) {
            if (!key.startsWith("entry.")) continue;
            String raw = props.getProperty(key);
            try {
                String[] parts = raw.split("\\|");
                if (parts.length != 3) {
                    throw new IllegalArgumentException("expected <potion>|<below>|<target>");
                }
                entries.add(new CombatPotionKit.Entry(PotionSpec.ofKey(parts[0]),
                        Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim())));
            } catch (IllegalArgumentException e) {
                skipped.add(key + "=" + raw + " (" + e.getMessage() + ")");
            }
        }
        return new CombatPotionKit(entries);
    }

    public synchronized void save(CombatPotionKit kit) throws IOException {
        Properties props = new Properties();
        int i = 0;
        for (CombatPotionKit.Entry e : kit.entries()) {
            props.setProperty("entry." + i++, e.spec().key() + "|" + e.triggerBelow() + "|" + e.target());
        }
        StringWriter out = new StringWriter();
        props.store(out, "TenorClef combat potion kit: <form>:<potion>|<restock below>|<target>");
        Path dir = file.toAbsolutePath().getParent();
        if (dir != null) {
            Files.createDirectories(dir);
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, out.toString(), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}

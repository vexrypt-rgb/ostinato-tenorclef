package baritone.headless;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Ostinato: loads and links the fleet's Baritone classes once, when the fleet starts.
 *
 * <p>The client builds Baritone, with every process and behaviour (PvpProcess and the whole combat stack among them),
 * at game start. The headless bot builds its fight stack on its first {@code pvp} (an idle bot carries none of it), so
 * the JVM's first fights loaded and verified hundreds of classes inside bot ticks. The tick scheduler waits for every
 * bot, so all 50 sent their next moves in a burst after a 105-184 ms stall, and Grim's Timer flagged the burst when the
 * stall passed its 120 ms drift (Phase 5 scale-grim5). Loading and linking the classes here moves that work to startup,
 * as on the client. No class is initialised (no static initialiser runs) and no bot state is created; this holds
 * nothing, so it is safe to call from any thread.
 */
final class HeadlessClassWarmup {

    /** Resource path prefix of the classes to warm. */
    static final String PREFIX = "baritone/";
    /** Mixin and launch glue: only meaningful inside the client's transformer, never loaded directly. */
    static final String EXCLUDED = "baritone/launch/";

    private HeadlessClassWarmup() {
    }

    /**
     * Loads and links (without initialising) every Baritone class in the code sources of {@code anchors}; returns how
     * many loaded.
     */
    static int preload(Class<?>... anchors) {
        Set<String> names = new LinkedHashSet<>();
        for (Class<?> anchor : anchors) {
            names.addAll(classNames(anchor));
        }
        ClassLoader loader = anchors[0].getClassLoader();
        int loaded = 0;
        for (String name : names) {
            try {
                Class<?> c = Class.forName(name, false, loader);
                loaded++;
                // HotSpot links (verifies) a class before reflecting on it; still no initialiser runs
                c.getDeclaredMethods();
            } catch (Throwable t) {
                // a class that cannot load or link here fails the same way at its first use; nothing to do now
            }
        }
        return loaded;
    }

    /** Baritone class names in {@code anchor}'s code source (a class directory or a jar). */
    static List<String> classNames(Class<?> anchor) {
        List<String> out = new ArrayList<>();
        CodeSource source = anchor.getProtectionDomain().getCodeSource();
        if (source == null) {
            return out;
        }
        try {
            Path root = Path.of(source.getLocation().toURI());
            if (Files.isDirectory(root)) {
                try (Stream<Path> files = Files.walk(root)) {
                    files.filter(p -> p.toString().endsWith(".class"))
                            .map(p -> root.relativize(p).toString().replace('\\', '/'))
                            .filter(HeadlessClassWarmup::wanted)
                            .sorted()
                            .forEach(p -> out.add(toName(p)));
                }
            } else {
                try (JarFile jar = new JarFile(root.toFile())) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String p = entries.nextElement().getName();
                        if (p.endsWith(".class") && wanted(p)) {
                            out.add(toName(p));
                        }
                    }
                }
            }
        } catch (IOException | URISyntaxException | RuntimeException e) {
            // no listing, no warm-up: the classes load at first use as before
        }
        return out;
    }

    static boolean wanted(String path) {
        return path.startsWith(PREFIX) && !path.startsWith(EXCLUDED) && !path.endsWith("module-info.class")
                && !path.endsWith("package-info.class");
    }

    private static String toName(String path) {
        return path.substring(0, path.length() - ".class".length()).replace('/', '.');
    }
}

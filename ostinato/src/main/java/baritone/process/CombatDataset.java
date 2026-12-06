/*
 * Ostinato: the PvP fight dataset. New file.
 */
package baritone.process;

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.zip.GZIPOutputStream;

/**
 * Ostinato: one fight per file, {@code fight-<time>-<bot>-<n>-<foe>.jsonl.gz} under the dataset directory, with a
 * {@code .manifest.json} beside it. The file's first line is the manifest (schema version and hash, feature names, bot,
 * foe, kit, context, tuned setting, model, exploration), then one line per tick {@code {"t","stage","dec","f":[...]}} with
 * the stage of the decision chain that acted ({@code null} when none did) and the recorder's {@code dec=} token, and a
 * last line with the result. A fight is held in memory and written when it ends, by create-new, so two bots or two
 * fights never share a file. Off unless the {@code pvpDataset} setting is on.
 */
final class CombatDataset {

    private final Path dir;
    private final String bot;
    private int n;
    private StringBuilder rows;
    private String manifest, name;
    /** Ostinato: the directory this fight is written to (the dataset directory, or its tag's subdirectory). */
    private Path fightDir;
    private int ticks;
    private final java.util.Map<String, Integer> stages = new java.util.TreeMap<>();

    CombatDataset(Path dir, String bot) {
        this.dir = dir;
        this.bot = bot == null ? "client" : bot.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    boolean open() {
        return rows != null;
    }

    void begin(String foe, String kit, String context, String setting, String model, boolean exploring) {
        begin(foe, kit, context, setting, model, exploring, null);
    }

    /**
     * {@code tag}: the academy cell this fight belongs to (null or empty: none). A tagged fight goes to {@code <dir>/<tag>/}
     * and its manifest has {@code "tag"}; an untagged one is written exactly as before.
     */
    void begin(String foe, String kit, String context, String setting, String model, boolean exploring, String tag) {
        n++;
        String cleanTag = cleanTag(tag);
        fightDir = cleanTag == null ? dir : dir.resolve(cleanTag);
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        String foeName = foe == null ? "-" : foe.replaceAll("[^A-Za-z0-9_.-]", "_");
        name = "fight-" + stamp + "-" + bot + "-" + n + "-" + foeName;
        rows = new StringBuilder(64 * 1024);
        ticks = 0;
        stages.clear();
        StringBuilder m = new StringBuilder("{\"kind\":\"manifest\",\"schema\":").append(CombatFeatures.VERSION)
                .append(",\"hash\":\"").append(CombatFeatures.hash()).append("\",\"features\":[");
        for (int i = 0; i < CombatFeatures.SIZE; i++) m.append(i > 0 ? "," : "").append('"').append(CombatFeatures.NAMES.get(i)).append('"');
        m.append("],\"bot\":").append(str(bot)).append(",\"foe\":").append(str(foe)).append(",\"kit\":").append(str(kit))
                .append(",\"context\":").append(str(context)).append(",\"setting\":").append(str(setting))
                .append(",\"model\":").append(str(model)).append(",\"exploring\":").append(exploring)
                .append(",\"start\":").append(System.currentTimeMillis());
        if (cleanTag != null) m.append(",\"tag\":").append(str(cleanTag));
        m.append('}');
        manifest = m.toString();
    }

    void tick(int t, String stage, String dec, float[] f) {
        tick(t, stage, dec, f, null);
    }

    /** {@code vetoes}: the stages a model said no to this tick, comma-separated (only written when there were some). */
    void tick(int t, String stage, String dec, float[] f, String vetoes) {
        if (rows == null) return;
        ticks++;
        if (stage != null) stages.merge(stage, 1, Integer::sum);
        if (vetoes != null) for (String v : vetoes.split(",")) stages.merge("veto:" + v, 1, Integer::sum);
        rows.append("{\"t\":").append(t).append(",\"stage\":").append(str(stage)).append(",\"dec\":").append(str(dec));
        if (vetoes != null) rows.append(",\"veto\":").append(str(vetoes));
        rows.append(",\"f\":[");
        for (int i = 0; i < f.length; i++) {
            if (i > 0) rows.append(',');
            float v = f[i];
            if (v == (int) v) rows.append((int) v);
            else rows.append(String.format(Locale.ROOT, "%.4f", v));
        }
        rows.append("]}\n");
    }

    /** Writes the fight; nothing is written for a fight of no ticks. Returns the file, or null. */
    Path end(String result) {
        StringBuilder r = rows;
        rows = null;
        if (r == null || ticks == 0) return null;
        String last = "{\"kind\":\"result\",\"result\":" + str(result) + ",\"ticks\":" + ticks + ",\"end\":" + System.currentTimeMillis() + "}";
        try {
            Path out = fightDir == null ? dir : fightDir;
            Files.createDirectories(out);
            Path file = out.resolve(name + ".jsonl.gz");
            try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW))) {
                o.write((manifest + "\n").getBytes(StandardCharsets.UTF_8));
                o.write(r.toString().getBytes(StandardCharsets.UTF_8));
                o.write((last + "\n").getBytes(StandardCharsets.UTF_8));
            }
            StringBuilder side = new StringBuilder(manifest.substring(0, manifest.length() - 1));
            side.append(",\"result\":").append(str(result)).append(",\"ticks\":").append(ticks).append(",\"stages\":{");
            int k = 0;
            for (var e : stages.entrySet()) side.append(k++ > 0 ? "," : "").append(str(e.getKey())).append(':').append(e.getValue());
            side.append("},\"file\":").append(str(file.getFileName().toString())).append('}');
            try (Writer w = Files.newBufferedWriter(out.resolve(name + ".manifest.json"), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
                w.write(side.toString());
                w.write('\n');
            }
            return file;
        } catch (IOException e) {
            System.out.println("CombatDataset: " + e);
            return null;
        }
    }

    /** A tag as a relative path: letters, digits, {@code - _ .} and {@code /}; no empty, {@code .} or {@code ..} parts. */
    static String cleanTag(String tag) {
        if (tag == null) return null;
        StringBuilder out = new StringBuilder();
        for (String part : tag.replace('\\', '/').split("/")) {
            String p = part.replaceAll("[^A-Za-z0-9_.-]", "_");
            if (p.isEmpty() || p.equals(".") || p.equals("..")) continue;
            if (out.length() > 0) out.append('/');
            out.append(p);
        }
        return out.length() == 0 ? null : out.toString();
    }

    private static String str(String s) {
        if (s == null) return "null";
        return '"' + s.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}

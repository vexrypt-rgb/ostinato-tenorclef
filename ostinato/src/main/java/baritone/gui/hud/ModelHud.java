/*
 * Ostinato: the combat model's HUD card. New file, replaces no Baritone code.
 */
package baritone.gui.hud;

import baritone.Baritone;
import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.gui.anim.Anim;
import baritone.gui.model.HudFormat;
import baritone.gui.render.GuiDraw;
import baritone.gui.render.Icons;
import baritone.gui.render.Skin;
import baritone.gui.screen.OstinatoScreen;
import baritone.gui.screen.Theme;
import baritone.process.ModelStatus;
import baritone.process.PvpProcess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The combat model's card, drawn over the in-game HUD (hooked from MixinIngameGui) while {@code #pvp} fights with a
 * model in force, then fades out 3 s after: which model, its probability for the stages that matter this tick against
 * the threshold a stage needs to start, the stage that acted, the ones it held back, and how often it has held one back
 * lately. It shares the Autotune card's anchor, opacity and scale and sits beside it. It only reads: nothing it shows
 * goes back into a decision.
 */
public final class ModelHud {

    public static final int W = 132;
    /** Rows of stages: the highest rated, then the one that acted and any held back if they are not among them. */
    static final int ROWS = 6;
    private static final float ROW = 7.5f;
    private static final int LABEL = 0xFFAEB7C7;
    private static final Anim FADE = new Anim(0, 10);
    private static float fine = 0.5f;
    private static long lastActive;
    private static ModelStatus last;
    private static boolean failed;

    private ModelHud() {}

    public static void render(GuiGraphicsExtractor ms) {
        if (failed) {
            return;
        }
        try {
            render0(ms);
        } catch (Throwable t) {
            failed = true; // never take the game down over a HUD
            t.printStackTrace();
        } finally {
            GuiDraw.alpha = 1f;
        }
    }

    private static void render0(GuiGraphicsExtractor ms) {
        Minecraft mc = Minecraft.getInstance();
        IBaritone ib = BaritoneAPI.getProvider().getPrimaryBaritone();
        if (!Baritone.settings().renderModelHud.value || mc.getDebugOverlay().showDebugScreen() || mc.player == null
                || mc.gui.screen() instanceof OstinatoScreen || !(ib instanceof Baritone)) {
            FADE.snap(0);
            return;
        }
        PvpProcess pvp = ((Baritone) ib).getPvpProcess();
        long now = System.currentTimeMillis();
        if (pvp.isActive()) {
            ModelStatus st = pvp.modelStatus();
            if (st.active) {
                net.minecraft.world.entity.player.Input k = mc.player.input.keyPresses;
                st.keys = new boolean[]{k.forward(), k.left(), k.backward(), k.right(), k.jump(), k.sprint(), k.shift(),
                        mc.player.isSwinging(), mc.player.isUsingItem()};
                lastActive = now;
                last = st;
            }
        }
        float a = FADE.target(last != null && now - lastActive < 3000).get();
        if (a <= 0.01f || last == null) {
            return;
        }
        GuiDraw.alpha = a;
        double gui = mc.getWindow().getGuiScale();
        int px = Baritone.settings().acsHudScale.value;
        if (px <= 0) {
            px = HudFormat.cardScale(mc.getWindow().getWidth(), W, (int) Math.round(gui));
        }
        fine = HudFormat.finePrint(px);
        float k = (float) (px / gui);
        float sw = mc.getWindow().getGuiScaledWidth() / k, sh = mc.getWindow().getGuiScaledHeight() / k;
        String anchor = Baritone.settings().acsHudAnchor.value.trim().toUpperCase(Locale.ROOT);
        boolean right = anchor.equals("TOP_RIGHT") || anchor.equals("RIGHT");
        float h = height(last), x0, y0;
        switch (anchor) {
            case "LEFT":
                x0 = 6;
                y0 = Math.max(6, sh / 2f - h / 2f);
                break;
            case "TOP_RIGHT":
                x0 = sw - 6 - W;
                y0 = 6;
                break;
            case "RIGHT":
                x0 = sw - 6 - W;
                y0 = Math.min(58 / k, Math.max(6, sh - h - 60));
                break;
            default:
                anchor = "TOP_LEFT";
                x0 = 6;
                y0 = 6;
        }
        if (AcsHud.showing()) { // beside the Autotune card, towards the middle of the screen
            x0 += right ? -(W + 6) : W + 6;
        }
        if (Baritone.settings().renderPathHud.value && anchor.equals(Baritone.settings().pathHudAnchor.value.trim().toUpperCase(Locale.ROOT))) {
            y0 += (PathStatusHud.stackHeight() + 14) / k;
        }
        if (y0 + h > sh - 4) {
            y0 = Math.max(4, sh - 4 - h);
        }
        ms.pose().pushMatrix();
        ms.pose().scale(k, k);
        try {
            draw(ms, last, x0, y0, Theme.accent(), Baritone.settings().acsHudOpacity.value, now);
        } finally {
            ms.pose().popMatrix();
        }
    }

    static float height(ModelStatus st) {
        return 31.5f + (st.layers == null || st.p == null ? ROW : NET + 7) + 9 + KEY_H + 3 + 9;
    }

    /**
     * The stages shown, highest rated first: the {@link #ROWS} highest, with the one that acted and any held back
     * put in place of the lowest of those if they are not among them.
     */
    static List<Integer> rows(ModelStatus st) {
        List<Integer> top = st.top(st.stages.length);
        List<Integer> must = new ArrayList<>();
        for (int i : top) {
            if (st.stages[i].equals(st.acted) || st.vetoed(st.stages[i])) must.add(i);
        }
        List<Integer> out = new ArrayList<>();
        for (int i : top) {
            if (out.size() >= ROWS) break;
            int room = ROWS - out.size();
            long mustLeft = must.stream().filter(m -> !out.contains(m)).count();
            if (must.contains(i) || room > mustLeft) out.add(i);
        }
        return out;
    }

    /** Pitch of a hidden unit and of a stage cell, and the height of the network drawing. */
    static final float UNIT = 3.5f, STAGE = 7, NET = 8 * UNIT, KEY_H = 8;
    /** Hidden layers are drawn as square grids, the input as a grid this many units wide, the stages as one this wide. */
    static final int INPUT_COLS = 5;
    /** How lit each key is drawn, fading after it is let go. UI state of this card only, like the card's fade. */
    private static final float[] keyGlow = new float[ModelStatus.KEYS.length];

    /** Columns and rows of a square-ish grid for n units: 64 is 8 by 8, 16 is 4 by 4. */
    static int side(int n) {
        return Math.max(1, (int) Math.ceil(Math.sqrt(n)));
    }

    /**
     * A two-letter tag for a stage, unique among the model's stages: its first two letters, or its first and last
     * if another stage shares the first two.
     */
    static String tag(String[] stages, int i) {
        String s = stages[i], two = s.length() < 2 ? s : s.substring(0, 2);
        for (int j = 0; j < stages.length; j++) {
            if (j != i && stages[j].startsWith(two) && s.length() >= 2) return s.charAt(0) + s.substring(s.length() - 1);
        }
        return two;
    }

    static void draw(GuiGraphicsExtractor ms, ModelStatus st, float x0, float y0, int accent, float opacity, long now) {
        float x1 = x0 + W, y1 = y0 + height(st), bx0 = x0 + 7, bx1 = x1 - 7;
        float o = Math.max(0f, Math.min(1f, opacity)), rim = Math.min(0.2f, o * 0.5f), fill = 1 - (1 - o) / (1 - rim);
        Skin.card(ms, x0, y0, x1, y1, accent, GuiDraw.alphaOf(0x8FA3C8, Math.round(rim * 255)),
                GuiDraw.alphaOf(0x141925, Math.round(fill * 255)), GuiDraw.alphaOf(0x0B0E14, Math.round(fill * 255)), false);
        // header: HELD while the model holds a stage back this tick, else GATE
        Skin.title(ms, "Model", x0 + 7, y0 + 6, accent, now);
        boolean held = !st.vetoed.isEmpty();
        String state = held ? "HELD" : "GATE";
        int stateCol = held ? Theme.AMBER : Theme.GREEN;
        float pw = GuiDraw.width(state, fine, false) + 12;
        Skin.pill(ms, x1 - 7 - pw, y0 + 5.5f, x1 - 7, y0 + 14.5f, stateCol, 0x3A);
        GuiDraw.icon(ms, Icons.DOT, x1 - 7 - pw + 3.5f, y0 + 8.5f, stateCol, 0.75f);
        GuiDraw.text(ms, state, x1 - 7 - pw + 8.5f, y0 + 8, fine, stateCol, true, false);
        Skin.divider(ms, x0 + 6, x1 - 6, y0 + 19, 0x20FFFFFF);
        // which model, its threshold and the lag band
        float y = y0 + 22.5f;
        String need = st.p == null ? "lag " + st.lag : "needs " + ModelStatus.pct(st.threshold) + "  lag " + st.lag;
        float nw = GuiDraw.width(need, fine, false);
        GuiDraw.text(ms, GuiDraw.trim(st.model, bx1 - bx0 - nw - 6, fine), bx0, y, fine, Theme.lighter(accent), true, false);
        GuiDraw.text(ms, need, bx1 - nw, y, fine, Skin.label(LABEL), true, false);
        y += 9;
        if (st.layers == null || st.p == null) {
            GuiDraw.text(ms, "no network to show for this model", bx0, y, fine, Skin.muted(), true, false);
            y += ROW;
        } else {
            network(ms, st, bx0, bx1, y, accent);
            y += NET + 7;
        }
        // what acted, and the stages the model rates highest
        StringBuilder top = new StringBuilder();
        if (st.p != null) {
            for (int i : rows(st)) {
                if (st.stages[i].equals(st.acted)) continue; // named first, on its own
                if (top.length() > 0) top.append("  ");
                top.append(st.stages[i]).append(' ').append(ModelStatus.pct(st.p[i]));
                if (top.length() > 40) break;
            }
        }
        String acted = st.acted.isEmpty() ? "-" : st.acted;
        float aw = GuiDraw.text(ms, acted, bx0, y, fine, Theme.lighter(accent), true, false);
        GuiDraw.text(ms, GuiDraw.trim(top.toString(), bx1 - bx0 - aw - 6, fine), bx0 + aw + 6, y, fine, Skin.muted(), true, false);
        y += 9;
        keys(ms, st, bx0, bx1, y, accent);
        y += KEY_H + 3;
        // how often it has held a stage back lately, and the decision taken
        Skin.divider(ms, x0 + 6, x1 - 6, y - 1.5f, 0x20FFFFFF);
        String rate = st.rate();
        float rw = GuiDraw.text(ms, rate, bx0, y + 1, fine, st.vetoPct() > 0 ? Theme.AMBER : Skin.label(LABEL), true, false);
        String dec = GuiDraw.trim("-".equals(st.dec) ? "" : st.dec, bx1 - bx0 - rw - 6, fine);
        GuiDraw.text(ms, dec, bx1 - GuiDraw.width(dec, fine, false), y + 1, fine, Skin.muted(), true, false);
    }

    /**
     * The network as grids, input to stages left to right: each unit a cell lit by its value against the largest in
     * its layer, with the strongest few of each layer joined to the strongest few of the next. The stage cells are lit
     * by probability on the bars' log scale: the one that acted in the accent colour, a held-back one red, one under the
     * threshold dim.
     */
    private static void network(GuiGraphicsExtractor ms, ModelStatus st, float bx0, float bx1, float y, int accent) {
        int hidden = st.layers.length - 1;
        int inRows = (int) Math.ceil(st.layers[0].length / (float) INPUT_COLS);
        float inPitch = NET / Math.max(8, inRows);
        int sSide = side(st.p.length);
        float sPitch = NET / sSide;
        float inW = INPUT_COLS * inPitch, sW = sSide * sPitch;
        float gap = (bx1 - bx0 - inW - hidden * NET - sW) / (hidden + 1);
        // where each layer's cells are: x, y of a cell's top left, and the pitch
        int layers = hidden + 2;
        float[] lx = new float[layers], pitch = new float[layers];
        int[] cols = new int[layers];
        lx[0] = bx0;
        pitch[0] = inPitch;
        cols[0] = INPUT_COLS;
        for (int l = 1; l <= hidden; l++) {
            lx[l] = bx0 + inW + gap * l + NET * (l - 1);
            cols[l] = side(st.layers[l].length);
            pitch[l] = NET / cols[l];
        }
        lx[layers - 1] = bx1 - sW;
        pitch[layers - 1] = sPitch;
        cols[layers - 1] = sSide;
        // the strongest links first, under the cells
        for (int l = 0; l < layers - 1; l++) {
            float[] a = st.layers[l];
            float[] b = l + 1 <= hidden ? st.layers[l + 1] : st.p;
            int[] ta = strongest(a, 3), tb = strongest(b, 3);
            for (int i : ta) {
                for (int j : tb) {
                    float w = ModelStatus.lit(a, i) * (l + 1 <= hidden ? ModelStatus.lit(b, j) : ModelStatus.bar(b[j]));
                    if (w < 0.05f) continue;
                    float ax = lx[l] + (i % cols[l] + 0.5f) * pitch[l], ay = y + (i / cols[l] + 0.5f) * pitch[l];
                    float cx = lx[l + 1] + (j % cols[l + 1] + 0.5f) * pitch[l + 1], cy = y + (j / cols[l + 1] + 0.5f) * pitch[l + 1];
                    line(ms, ax, ay, cx, cy, 0.4f, GuiDraw.alphaOf(accent, Math.round(0x18 + 0x70 * w)));
                }
            }
        }
        // the cells
        for (int l = 0; l < layers - 1; l++) {
            float[] a = st.layers[l];
            for (int i = 0; i < a.length; i++) {
                float cx = lx[l] + (i % cols[l]) * pitch[l], cy = y + (i / cols[l]) * pitch[l];
                float v = ModelStatus.lit(a, i);
                int col = l == 0 && a[i] < 0 ? GuiDraw.lerp(0x30FFFFFF, Theme.VIOLET, v) : GuiDraw.lerp(0x30FFFFFF, Theme.lighter(accent), v);
                GuiDraw.round(ms, cx + 0.3f, cy + 0.3f, cx + pitch[l] - 0.3f, cy + pitch[l] - 0.3f, 0.6f, col);
            }
        }
        float[] p = st.p;
        int sl = layers - 1;
        for (int i = 0; i < p.length; i++) {
            float cx = lx[sl] + (i % cols[sl]) * pitch[sl], cy = y + (i / cols[sl]) * pitch[sl];
            String name = st.stages[i];
            boolean acted = name.equals(st.acted), vetoed = st.vetoed(name), below = p[i] < st.threshold;
            float v = ModelStatus.bar(p[i]);
            int base = vetoed ? Theme.DANGER : acted ? accent : below ? Skin.muted() : Theme.lighter(accent);
            int col = GuiDraw.lerp(0x24FFFFFF, base, vetoed || acted ? 1 : below ? 0.35f : 0.25f + 0.75f * v);
            GuiDraw.round(ms, cx + 0.4f, cy + 0.4f, cx + pitch[sl] - 0.4f, cy + pitch[sl] - 0.4f, 1, col);
            if (acted) {
                GuiDraw.roundBorder(ms, cx, cy, cx + pitch[sl], cy + pitch[sl], 1.2f, 0xFFFFFFFF, 0);
            }
            String t = tag(st.stages, i);
            GuiDraw.text(ms, t, cx + (pitch[sl] - GuiDraw.width(t, fine * 0.8f, false)) / 2, cy + pitch[sl] / 2 - 1.6f, fine * 0.8f,
                    below && !vetoed && !acted ? Skin.muted() : 0xFFFFFFFF, true, false);
        }
        // what each grid is
        String[] names = new String[layers];
        names[0] = "in";
        for (int l = 1; l <= hidden; l++) names[l] = "h" + l;
        names[sl] = "stages";
        for (int l = 0; l < layers; l++) {
            float w = cols[l] * pitch[l];
            GuiDraw.text(ms, names[l], lx[l] + (w - GuiDraw.width(names[l], fine, false)) / 2, y + NET + 1.5f, fine, Skin.muted(), true, false);
        }
    }

    /** The keys the client sent, as caps lit while down and fading after. */
    private static void keys(GuiGraphicsExtractor ms, ModelStatus st, float bx0, float bx1, float y, int accent) {
        String[] k = ModelStatus.KEYS;
        float total = 0;
        for (String s : k) total += GuiDraw.width(s, fine, false) + 3;
        float gap = (bx1 - bx0 - total) / (k.length - 1), x = bx0;
        for (int i = 0; i < k.length; i++) {
            boolean down = st.keys != null && i < st.keys.length && st.keys[i];
            keyGlow[i] = down ? 1 : keyGlow[i] * 0.8f;
            float w = GuiDraw.width(k[i], fine, false) + 3, g = keyGlow[i];
            GuiDraw.round(ms, x, y, x + w, y + KEY_H, 1.2f, GuiDraw.lerp(0x22FFFFFF, GuiDraw.alphaOf(accent, 0xE0), g));
            GuiDraw.text(ms, k[i], x + 1.5f, y + 2.2f, fine, GuiDraw.lerp(Skin.muted(), 0xFFFFFFFF, g), true, false);
            x += w + gap;
        }
    }

    /** The indices of the n largest values by size, largest first. */
    static int[] strongest(float[] a, int n) {
        Integer[] idx = new Integer[a.length];
        for (int i = 0; i < a.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (p, q) -> Float.compare(Math.abs(a[q]), Math.abs(a[p])));
        int[] out = new int[Math.min(n, a.length)];
        for (int i = 0; i < out.length; i++) out[i] = idx[i];
        return out;
    }

    private static void line(GuiGraphicsExtractor ms, float ax, float ay, float bx, float by, float w, int col) {
        float dx = bx - ax, dy = by - ay, len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 0.01f) return;
        ms.pose().pushMatrix();
        ms.pose().translate(ax, ay);
        ms.pose().rotate((float) Math.atan2(dy, dx));
        GuiDraw.rect(ms, 0, -w / 2, len, w / 2, col);
        ms.pose().popMatrix();
    }
}

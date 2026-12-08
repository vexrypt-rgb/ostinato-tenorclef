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
    private static final float ROW = 7.5f, NAME_W = 30, PCT_W = 20;
    private static final int LABEL = 0xFFAEB7C7, TRACK = 0x30FFFFFF;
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
        int rows = st.p == null ? 1 : rows(st).size();
        return 38.5f + rows * ROW + 3 + 9;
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
        // which model, and the probability a stage needs to start
        float y = y0 + 22.5f;
        String need = st.p == null ? "" : "needs " + ModelStatus.pct(st.threshold);
        float nw = GuiDraw.width(need, fine, false);
        GuiDraw.text(ms, GuiDraw.trim(st.model, bx1 - bx0 - nw - 6, fine), bx0, y, fine, Theme.lighter(accent), true, false);
        GuiDraw.text(ms, need, bx1 - nw, y, fine, Skin.label(LABEL), true, false);
        // what acted, and the lag band it acted in
        y += 8;
        String lag = "lag " + st.lag;
        float lw = GuiDraw.width(lag, fine, false);
        String acted = "acted: " + (st.acted.isEmpty() ? "none" : st.acted);
        GuiDraw.text(ms, GuiDraw.trim(acted, bx1 - bx0 - lw - 6, fine), bx0, y, fine, Skin.text(), true, false);
        GuiDraw.text(ms, lag, bx1 - lw, y, fine, Skin.muted(), true, false);
        y += 8;
        if (st.p == null) {
            GuiDraw.text(ms, "no probabilities from this model", bx0, y, fine, Skin.muted(), true, false);
            y += ROW;
        } else {
            float tx0 = bx0 + NAME_W, tx1 = bx1 - PCT_W, tick = tx0 + (tx1 - tx0) * ModelStatus.bar(st.threshold);
            for (int i : rows(st)) {
                String name = st.stages[i];
                float p = st.p[i];
                boolean isActed = name.equals(st.acted), isVetoed = st.vetoed(name), below = p < st.threshold;
                int col = isVetoed ? Theme.DANGER : isActed ? Theme.lighter(accent) : below ? Skin.muted() : Skin.label(LABEL);
                int barCol = isVetoed ? Theme.DANGER : isActed ? accent : below ? GuiDraw.alphaOf(Skin.muted(), 0x90) : GuiDraw.alphaOf(Skin.label(LABEL), 0xC0);
                if (isActed) { // a mark in the margin by the stage that acted
                    GuiDraw.rect(ms, bx0 - 4, y + 0.5f, bx0 - 3, y + 5.5f, accent);
                }
                GuiDraw.text(ms, GuiDraw.trim(name, NAME_W - 3, fine), bx0, y + 1, fine, col, true, false);
                float cy = y + 3;
                GuiDraw.rect(ms, tx0, cy - 1, tx1, cy + 1, TRACK);
                float f = ModelStatus.bar(p);
                if (f > 0) {
                    GuiDraw.rect(ms, tx0, cy - 1, tx0 + (tx1 - tx0) * f, cy + 1, barCol);
                }
                GuiDraw.rect(ms, tick - 0.25f, cy - 2.5f, tick + 0.25f, cy + 2.5f, Theme.AMBER); // the threshold
                String pct = isVetoed ? "held" : ModelStatus.pct(p);
                GuiDraw.text(ms, pct, bx1 - GuiDraw.width(pct, fine, false), y + 1, fine, col, true, false);
                y += ROW;
            }
        }
        // how often it has held a stage back lately, and the decision taken
        y += 3;
        Skin.divider(ms, x0 + 6, x1 - 6, y - 1.5f, 0x20FFFFFF);
        String rate = st.rate();
        float rw = GuiDraw.text(ms, rate, bx0, y + 1, fine, st.vetoPct() > 0 ? Theme.AMBER : Skin.label(LABEL), true, false);
        String dec = GuiDraw.trim("-".equals(st.dec) ? "" : st.dec, bx1 - bx0 - rw - 6, fine);
        GuiDraw.text(ms, dec, bx1 - GuiDraw.width(dec, fine, false), y + 1, fine, Skin.muted(), true, false);
    }
}

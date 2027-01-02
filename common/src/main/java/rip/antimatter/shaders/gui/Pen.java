package rip.antimatter.shaders.gui;

import rip.antimatter.client.GlowUi;
import rip.antimatter.early.Glow;
import rip.antimatter.early.Tint;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;

import java.util.Arrays;

/** Draws the look of Antimatter's settings with this version of the game. */
final class Pen implements Glow.Canvas {
    private static Pen pen;
    private final Font font = Minecraft.getInstance().font;
    private final float pixel;
    private GuiGraphicsExtractor g;

    private Pen(float pixel) {
        this.pixel = pixel;
    }

    static Pen of(GuiGraphicsExtractor g) {
        float pixel = 1f / Minecraft.getInstance().getWindow().getGuiScale();
        if (pen == null || pen.pixel != pixel) pen = new Pen(pixel);
        pen.g = g;
        return pen;
    }

    /** What was drawn so far lies below what comes now. */
    void done() {
        if (n > 0) ((GlowUi.Brush) g).antimatter$light(Arrays.copyOf(at, n), Arrays.copyOf(argb, n));
        n = 0;
    }

    /** The pointer is on it, or the keyboard is. */
    static boolean hot(AbstractWidget w) {
        return w.isHovered() || w.isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
    }

    private float[] at = new float[2048];
    private int[] argb = new int[2048];
    private int n;

    @Override
    public void quad(float x0, float y0, float x1, float y1, int tl, int tr, int bl, int br) {
        if (n + 4 > at.length) {
            at = Arrays.copyOf(at, n * 2);
            argb = Arrays.copyOf(argb, n * 2);
        }
        at[n] = x0;
        at[n + 1] = y0;
        at[n + 2] = x1;
        at[n + 3] = y1;
        argb[n] = Tint.light(tl);
        argb[n + 1] = Tint.light(tr);
        argb[n + 2] = Tint.light(bl);
        argb[n + 3] = Tint.light(br);
        n += 4;
    }

    @Override
    public void text(String words, float x, float y, float scale, int argb) {
        String s = rip.antimatter.early.Say.t(words);
        if (argb >>> 24 == 0) return;
        done();
        g.pose().pushMatrix();
        g.pose().translate(x, y);
        if (scale != 1) g.pose().scale(scale, scale);
        g.text(font, s, 0, 0, Tint.words(argb), false);
        g.pose().popMatrix();
    }

    @Override
    public int width(String s) {
        return font.width(rip.antimatter.early.Say.t(s));
    }

    @Override
    public float pixel() {
        return pixel;
    }
}

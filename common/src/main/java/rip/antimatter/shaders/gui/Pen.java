package rip.antimatter.shaders.gui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import rip.antimatter.early.Glow;
import rip.antimatter.early.Tint;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.renderer.RenderType;

/** Draws the look of Antimatter's settings with this version of the game. */
final class Pen implements Glow.Canvas {
    private static Pen pen;
    private final Font font = Minecraft.getInstance().font;
    private final float pixel;
    private GuiGraphics g;

    private Pen(float pixel) {
        this.pixel = pixel;
    }

    static Pen of(GuiGraphics g) {
        float pixel = (float) (1 / Minecraft.getInstance().getWindow().getGuiScale());
        if (pen == null || pen.pixel != pixel) pen = new Pen(pixel);
        pen.g = g;
        return pen;
    }

    /** What was drawn so far lies below what comes now. */
    void done() {
        g.flush();
    }

    /** The pointer is on it, or the keyboard is. */
    static boolean hot(AbstractWidget w) {
        return w.isHovered() || w.isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
    }

    @Override
    public void quad(float x0, float y0, float x1, float y1, int tl, int tr, int bl, int br) {
        var m = g.pose().last().pose();
        VertexConsumer v = g.bufferSource().getBuffer(RenderType.gui());
        v.addVertex(m, x0, y0, 0).setColor(Tint.light(tl));
        v.addVertex(m, x0, y1, 0).setColor(Tint.light(bl));
        v.addVertex(m, x1, y1, 0).setColor(Tint.light(br));
        v.addVertex(m, x1, y0, 0).setColor(Tint.light(tr));
    }

    @Override
    public void text(String words, float x, float y, float scale, int argb) {
        String s = rip.antimatter.early.Say.t(words);
        if (argb >>> 24 < 5) return; // the game takes nearly nothing for all of it
        g.pose().pushPose();
        g.pose().translate(x, y, 0);
        if (scale != 1) g.pose().scale(scale, scale, 1);
        g.drawString(font, s, 0, 0, Tint.words(argb), false);
        g.pose().popPose();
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

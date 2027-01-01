package rip.antimatter.shaders.render;

import rip.antimatter.shaders.pack.PackInfo;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL40C;

import java.util.Map;

/**
 * {@code blend.PROGRAM} and {@code blend.PROGRAM.colortexN} of shaders.properties: how a program's outputs mix with what
 * is in its buffers, each buffer by itself. The game knows one setting for all of them and remembers what it has set, so
 * {@link #restore} puts exactly that back after the program has drawn. Render thread.
 */
public final class Blending {
    /** What the game has set last (GlStateManagerShadersMixin tells). */
    private static boolean on;
    private static int src = 1, dst, srcAlpha = 1, dstAlpha;
    private static boolean changed;
    private static int single = -1;

    /** By output of the program; null: as the game has it. */
    private final PackInfo.Blend[] rules;

    private Blending(PackInfo.Blend[] rules) {
        this.rules = rules;
    }

    /** {@code rules}: by buffer, -1 for all of them. Null when they say nothing about these buffers. */
    static Blending of(Map<Integer, PackInfo.Blend> rules, int[] buffers) {
        if (rules == null) return null;
        PackInfo.Blend[] b = new PackInfo.Blend[buffers.length];
        boolean any = false;
        for (int i = 0; i < b.length; i++) any |= (b[i] = rules.getOrDefault(buffers[i], rules.get(-1))) != null;
        return any ? new Blending(b) : null;
    }

    static boolean same(Blending a, Blending b) {
        return a == b || a != null && b != null && java.util.Arrays.equals(a.rules, b.rules);
    }

    // Whoever sets blending draws something else next. The game passes on only what differs from the last it has set, so the
    // rules of single buffers go first: Astra's sky was mixed by those of the pack before it.
    public static void game(boolean enabled) {
        restore();
        on = enabled;
    }

    public static void game(int s, int d, int sa, int da) {
        restore();
        src = s;
        dst = d;
        srcAlpha = sa;
        dstAlpha = da;
    }

    /** Right before the draw. */
    void apply() {
        if (single < 0) {
            var caps = org.lwjgl.opengl.GL.getCapabilities();
            single = caps.OpenGL40 || caps.glBlendFuncSeparatei != 0 ? 1 : 0;
        }
        changed = true;
        for (int i = 0; i < rules.length; i++) {
            PackInfo.Blend b = rules[i];
            if (b == null) continue;
            if (b.off()) {
                GL30C.glDisablei(GL11C.GL_BLEND, i);
                continue;
            }
            GL30C.glEnablei(GL11C.GL_BLEND, i);
            if (single == 1) GL40C.glBlendFuncSeparatei(i, b.src(), b.dst(), b.srcAlpha(), b.dstAlpha());
            else GL14C.glBlendFuncSeparate(b.src(), b.dst(), b.srcAlpha(), b.dstAlpha());
        }
    }

    /** The game's own setting again, for all buffers. */
    public static void restore() {
        if (!changed) return;
        changed = false;
        if (on) GL11C.glEnable(GL11C.GL_BLEND);
        else GL11C.glDisable(GL11C.GL_BLEND);
        GL14C.glBlendFuncSeparate(src, dst, srcAlpha, dstAlpha);
    }
}

package rip.antimatter.shaders.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Rebuild;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.pack.SmallTexts;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.opengl.GLCapabilities;

/** {@link Rebuild} on OpenGL: the pack draws a smaller picture that moves by parts of a pixel, the full size comes from the frames before. Render thread. */
public final class FullSize {
    private float scale;
    private final Pipeline p;
    /** What it changes in the programs of the pack. */
    final SmallTexts texts;
    private Pipeline.Pass join;
    private final int[] past = new int[2], sure = new int[2], fbos = new int[2];
    private int at, w, h, shown, allocated;
    private boolean known, finer;
    private final BlackProbe black = new BlackProbe();

    /** The viewport takes parts of a pixel. */
    static boolean possible() {
        GLCapabilities c = GL.getCapabilities();
        return (c.OpenGL41 || c.GL_ARB_viewport_array) && GL11C.glGetInteger(GL41C.GL_VIEWPORT_SUBPIXEL_BITS) >= 4;
    }

    FullSize(Pipeline p) {
        this.p = p;
        texts = new SmallTexts(p.pack, p.folder);
    }

    static final ShaderPack.Program JOIN = new ShaderPack.Program("antimatter_join", "", Rebuild.VERTEX, null, Rebuild.JOIN);

    void programs() {
        join = p.compilePass(JOIN);
        if (join == null) Log.warn("The full size cannot be put together here, the picture is only stretched");
    }

    /** The size of this frame is chosen and the pack's values are up to date. */
    void begin(boolean scaled) {
        still();
        if (!scaled || join == null) {
            p.state.stepX = p.state.stepY = 0;
            p.state.steady.set(p.state.projection);
            p.state.steadyInv.set(p.state.projectionInv);
            known = false;
            return;
        }
        float now = p.state.width / Minecraft.getInstance().getMainRenderTarget().width;
        if (now != scale) finer(false);
        scale = now;
        p.state.small(scale, known);
        p.state.lobe = rip.antimatter.shaders.ShaderTrials.lobe();
        finer(true);
    }

    /** The world's viewport was set: it moves by this frame's part of a pixel. */
    void move(int w, int h) {
        if (p.state.stepX == 0 && p.state.stepY == 0) return;
        moving = this;
        movingW = w;
        movingH = h;
        GL41C.glViewportIndexedf(0, p.state.stepX, p.state.stepY, w, h);
    }

    /** The one whose world is being drawn right now; full screen steps draw where they always do. */
    private static FullSize moving;
    private int movingW, movingH;

    static void still() {
        moving = null;
    }

    /** Somebody has set the viewport, in whole pixels (steps of Antimatter's in the middle of the world put back what they found). */
    public static void viewport(int x, int y, int w, int h) {
        FullSize f = moving;
        if (f != null && x == 0 && y == 0 && w == f.movingW && h == f.movingH) GL41C.glViewportIndexedf(0, f.p.state.stepX, f.p.state.stepY, w, h);
    }

    private static Boolean direct;

    private static boolean direct() {
        if (direct == null) {
            var c = org.lwjgl.opengl.GL.getCapabilities();
            direct = c.OpenGL45 || c.GL_ARB_direct_state_access;
        }
        return direct;
    }

    /** Textures of the world as sharp as the full size wants them. */
    private void finer(boolean on) {
        if (finer == on) return;
        finer = on;
        int atlas = Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getId();
        float bias = on ? Rebuild.finer(scale) : 0;
        if (direct()) { // asking what is bound makes the driver finish everything first, twice a frame: milliseconds
            GL45C.glTextureParameterf(atlas, GL14C.GL_TEXTURE_LOD_BIAS, bias);
            return;
        }
        int was = GlStateManager._getActiveTexture();
        RenderSystem.activeTexture(GL20C.GL_TEXTURE0);
        int before = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, atlas);
        GL11C.glTexParameterf(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_LOD_BIAS, bias);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, before);
        RenderSystem.activeTexture(was);
    }

    int texture(String name) {
        return switch (name) {
            case Rebuild.SMALL -> p.targets.presentTexture();
            case Rebuild.SMALL_DEPTH -> p.targets.worldDepth;
            case Rebuild.PAST -> past[at];
            default -> sure[at];
        };
    }

    /** {@code main}: the main target's colour, the third thing the join writes. */
    private void sizes(int w, int h, int main) {
        // not by the number of the main picture alone: with shaders off in between it can be another one of the same size and number
        if (this.w == w && this.h == h && shown == main && allocated == p.allocGen && past[0] != 0) return;
        allocated = p.allocGen;
        shown = main;
        drop();
        this.w = w;
        this.h = h;
        for (int i = 0; i < 2; i++) {
            past[i] = make(w, h, GL11C.GL_RGB10_A2, GL11C.GL_RGBA);
            sure[i] = make(w, h, GL30C.GL_R8, GL11C.GL_RED);
            fbos[i] = GlStateManager.glGenFramebuffers();
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbos[i]);
            GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, past[i], 0);
            GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0 + 1, GL11C.GL_TEXTURE_2D, sure[i], 0);
            GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0 + 2, GL11C.GL_TEXTURE_2D, main, 0);
            GL20C.glDrawBuffers(new int[]{GL30C.GL_COLOR_ATTACHMENT0, GL30C.GL_COLOR_ATTACHMENT0 + 1, GL30C.GL_COLOR_ATTACHMENT0 + 2});
        }
    }

    private static int make(int w, int h, int internal, int format) {
        int t = GlStateManager._genTexture();
        GlStateManager._bindTexture(t);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, internal, w, h, 0, format, GL11C.GL_FLOAT, (java.nio.ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return t;
    }

    /** The pack's finished small picture becomes the main target's. False: nothing was drawn. */
    boolean show(RenderTarget main, int smallW, int smallH) {
        still();
        finer(false);
        if (join == null) return false;
        sizes(main.width, main.height, main.getColorTextureId());
        p.begin();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbos[1 - at]);
        GlStateManager._viewport(0, 0, w, h);
        p.draw(join, 2);
        at = 1 - at;
        known = true;
        p.end();
        // the depth as it would be at the full size, for everything that is drawn afterwards
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, p.targets.presentFbo(smallW, smallH));
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, main.frameBufferId);
        GL30C.glBlitFramebuffer(0, 0, smallW, smallH, 0, 0, main.width, main.height, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        black.look(main.frameBufferId, main.width, main.height);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
        return true;
    }

    private void drop() {
        for (int i = 0; i < 2; i++) {
            if (past[i] != 0) GlStateManager._deleteTexture(past[i]);
            if (sure[i] != 0) GlStateManager._deleteTexture(sure[i]);
            if (fbos[i] != 0) GlStateManager._glDeleteFramebuffers(fbos[i]);
            past[i] = sure[i] = fbos[i] = 0;
        }
        known = false;
    }

    /** Another picture comes between. */
    void rest() {
        still();
        finer(false);
        known = false;
    }

    long bytes() {
        return past[0] == 0 ? 0 : 10L * w * h;
    }

    /** Its pictures go, the program stays. */
    void release() {
        rest();
        drop();
        w = h = 0;
    }

    void close() {
        still();
        finer(false);
        drop();
        black.close();
        if (join != null) GlStateManager.glDeleteProgram(join.program);
        join = null;
        if (p.pack.changes != null) p.pack.changes = null;
    }
}

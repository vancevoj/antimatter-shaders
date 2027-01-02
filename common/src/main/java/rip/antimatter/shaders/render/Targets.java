package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.ShaderTrials;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The pack's render targets: colortex0 to colortex15 as ping-pong pairs (gbuffers write "main", deferred and composite
 * passes read main and write "alt", then the written ones flip), depth copies (depthtex1 before translucent terrain,
 * depthtex2 before the hand), and a cache of framebuffers by attachment set. depthtex0 is Minecraft's own main depth
 * texture, attached to every gbuffers framebuffer, so everything that reads or tests the main depth keeps working.
 * At a render scale under 1 everything here is smaller than the main target: then depthtex0 is {@link #worldDepth}, a
 * depth texture of the scaled size in the main depth's format, and {@link #present} stretches the finished frame onto
 * the main target.
 */
public final class Targets {
    public static final class Buffer {
        public final int index;
        public final int internal;
        final int format;
        final int type;
        public final boolean integer;
        int a;
        int b;
        int clearA, clearB;
        boolean mainIsA = true;
        /** The pack's format has no alpha, the texture has: readers get 1. */
        boolean noAlpha;
        public float[] clearColor;
        public boolean clear = true;
        /** size.buffer.colortexN: texels when {@link #fixed}, else a part of the world's size. 0: the world's size. */
        float sizeX, sizeY;
        boolean fixed;

        /** Its width where the world is {@code w} wide. */
        int width(int w) {
            return sizeX <= 0 ? w : Math.max(1, Math.round(fixed ? sizeX : sizeX * w));
        }

        int height(int h) {
            return sizeY <= 0 ? h : Math.max(1, Math.round(fixed ? sizeY : sizeY * h));
        }

        /**
         * "192 108" or "0.5 0.5": whole numbers are texels, anything with a point is a part of the screen (shaders.txt).
         * False when it is neither.
         */
        boolean size(String text) {
            String[] v = text.trim().split("\\s+");
            String x = v[0], y = v.length > 1 ? v[1] : v[0];
            try {
                float a = Float.parseFloat(x), c = Float.parseFloat(y);
                if (!(a > 0 && c > 0) || a > 16384 || c > 16384) {
                    return false;
                }
                sizeX = a;
                sizeY = c;
                fixed = !x.contains(".") && !y.contains(".");
                return true;
            } catch (NumberFormatException e) {
                return false;
            }
        }

        Buffer(int index, int internal, int format, int type, boolean integer) {
            this.index = index;
            this.internal = internal;
            this.format = format;
            this.type = type;
            this.integer = integer;
        }

        public int main() {
            return mainIsA ? a : b;
        }

        public int alt() {
            return mainIsA ? b : a;
        }

        public void flip() {
            mainIsA = !mainIsA;
        }
    }

    public final Buffer[] buffers = new Buffer[16];
    /** The pack's size for a buffer (size.buffer.colortexN with its options' values), or null. */
    java.util.function.IntFunction<String> sizes = i -> null;
    public int width;
    public int height;
    public int depthTex1;
    public int depthTex2;
    /** The world's depth at a render scale under 1 (0 at scale 1, where the main target's depth is used). */
    public int worldDepth;
    /** The main target's size these buffers serve (equal to width and height at scale 1). */
    private int fullWidth;
    private int fullHeight;
    /** The final pass's output at a render scale under 1, and its framebuffer (with {@link #worldDepth}). */
    private int presentColor, presentFbo;
    private int pairedMask = 0xffff;
    private boolean handDepth = true;
    private boolean opaqueDepth = true;
    private boolean allocated;
    /**
     * Fresh color textures hold undefined memory (often the buffers just freed, read as NaN or Inf in half float
     * formats). The next {@link #clear} also clears the buffers a pack keeps between frames (colortexNClear = false,
     * such as TAA history), once, as Iris does after every allocation.
     */
    private boolean fullClear;
    private int mainDepthId;
    private final float[] fogClear = {0f, 0f, 0f, 1f};
    private static final float[] WHITE = {1f, 1f, 1f, 1f};
    private static final float[] BLACK = new float[4];
    private int skyDepth, surfaceDepth;

    /** Called once, after all passes are linked and before allocating the first screen size. */
    void plan(int pairs, boolean beforeHand) {
        plan(pairs, beforeHand, true);
    }

    void plan(int pairs, boolean beforeHand, boolean afterHand) {
        opaqueDepth = afterHand;
        pairedMask = pairs;
        handDepth = beforeHand;
    }

    boolean paired(int index) {
        return (pairedMask & (1 << index)) != 0;
    }

    private int depthInternal = GL11C.GL_DEPTH_COMPONENT;
    private int depthFormat = GL11C.GL_DEPTH_COMPONENT;
    private int depthType = GL11C.GL_FLOAT;
    private final Map<String, Integer> fbos = new HashMap<>();
    private int copyRead;
    private int copyDraw;
    private int sourceColor, sourceDepth, sourceFbo, snapshotFbo;
    private int skySamples, skySampleFbo;
    private static final int SKY_W = 8, SKY_H = 4;

    /** Buffers that programs also load and store as images (colorimgN), a bit each: their format has to be one OpenGL has for images. */
    int stored;

    /** The format itself, or the next one with room for it that images can have (three channels only as R11F_G11F_B10F). */
    static int[] storable(int[] f) {
        int wide = switch (f[0]) {
            case GL11C.GL_RGB8, GL11C.GL_R3_G3_B2, GL11C.GL_RGB5_A1 -> GL11C.GL_RGBA8;
            case 0x8F96 -> 0x8F97; // RGB8_SNORM
            case GL11C.GL_RGB16 -> GL11C.GL_RGBA16;
            case 0x8F9A -> 0x8F9B; // RGB16_SNORM
            case GL30C.GL_RGB16F, GL30C.GL_RGB9_E5 -> GL30C.GL_RGBA16F;
            case GL30C.GL_RGB32F -> GL30C.GL_RGBA32F;
            case GL30C.GL_RGB8I -> GL30C.GL_RGBA8I;
            case GL30C.GL_RGB8UI -> GL30C.GL_RGBA8UI;
            case GL30C.GL_RGB16I -> GL30C.GL_RGBA16I;
            case GL30C.GL_RGB16UI -> GL30C.GL_RGBA16UI;
            case GL30C.GL_RGB32I -> GL30C.GL_RGBA32I;
            case GL30C.GL_RGB32UI -> GL30C.GL_RGBA32UI;
            default -> f[0];
        };
        return wide == f[0] ? f : new int[]{wide, f[3] == 1 ? GL30C.GL_RGBA_INTEGER : GL11C.GL_RGBA, f[2], f[3]};
    }

    /** Declares a buffer the pack uses, with its format name (RGBA8 when null). */
    public void declare(int index, String formatName) {
        int[] f = format(formatName == null ? "RGBA8" : formatName);
        int[] own = f;
        if ((stored & 1 << index) != 0) f = storable(f);
        Buffer b = buffers[index] = new Buffer(index, f[0], f[1], f[2], f[3] == 1);
        b.noAlpha = f != own && own[0] != GL11C.GL_RGB5_A1;
        String size = sizes.apply(index);
        if (size != null && !b.size(size)) {
            rip.antimatter.shaders.Log.warn("size.buffer.colortex" + index + " = " + size + " is not a size");
        }
    }

    /**
     * A buffer that only a lazily compiled gbuffers program writes (no pass declared it). Once the targets exist it is
     * allocated right away at their size and cleared, so the running frame keeps its size and the other buffers keep
     * their contents. The caller invalidates its cached framebuffers and texture bindings.
     */
    public void lateDeclare(int index) {
        declare(index, null);
        if (!allocated || width <= 0) {
            return; // allocated with the others by the next ensure
        }
        Buffer b = buffers[index];
        b.a = colorTexture(b, b.width(width), b.height(height));
        if (paired(index)) b.b = colorTexture(b, b.width(width), b.height(height));
        b.mainIsA = true;
        int read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.ByteBuffer mask = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, mask);
            if (scissor) GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            GL11C.glColorMask(true, true, true, true);
            float[] c = clearColorOf(b);
            b.clearA = fbo(new int[]{b.a}, 0);
            if (b.b != 0) b.clearB = fbo(new int[]{b.b}, 0);
            for (int side = 0; side < (b.b == 0 ? 1 : 2); side++) {
                GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, side == 0 ? b.clearA : b.clearB);
                GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, stack.floats(c[0], c[1], c[2], c[3]));
            }
            // back to the state the cached GlStateManager values describe
            GL11C.glColorMask(mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
            if (scissor) GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
        } finally {
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, draw);
        }
    }

    private float[] clearColorOf(Buffer b) {
        return b.clearColor != null ? b.clearColor
                : b.index == 0 ? fogClear : b.index == 1 ? WHITE : BLACK;
    }

    /**
     * Minecraft made the main target's textures again (a resize, also one to the same size). The driver may hand out
     * the same depth texture name, so the next {@link #ensure} must not trust the name: cached framebuffers would keep
     * the deleted depth attached while the passes read the new one.
     */
    public void forgetMainDepth() {
        mainDepthId = -1;
    }

    /** True if cached framebuffers must be looked up again. */
    public boolean ensure(int w, int h, int mainDepth) {
        return ensure(w, h, w, h, mainDepth);
    }

    /**
     * As {@link #ensure(int, int, int)} for a main target of {@code fullW} x {@code fullH} whose world renders at
     * {@code w} x {@code h}. A smaller size also allocates {@link #worldDepth}.
     */
    public boolean ensure(int fullW, int fullH, int w, int h, int mainDepth) {
        boolean own = w != fullW || h != fullH || apart, sameScaling = own == scaled();
        if (w == width && h == height && sameScaling && allocated) {
            // No texture depends on the main size (the present texture is at the world size), so a window
            // change that rounds to the same world size only updates it and keeps color history.
            fullWidth = fullW;
            fullHeight = fullH;
            if (mainDepth == mainDepthId) return false;
            // A replacement main target can add stencil without resizing. Release references to the
            // old attachment before its GL name can be reused. Keep color history and flip state.
            int previousFormat = depthInternal;
            readDepthFormat(mainDepth);
            destroyFramebuffers();
            if (previousFormat != depthInternal) {
                destroyDepth();
                allocateDepth();
            }
        } else {
            destroyTextures();
            separate = apart;
            width = w;
            height = h;
            fullWidth = fullW;
            fullHeight = fullH;
            readDepthFormat(mainDepth);
            for (Buffer b : buffers) {
                if (b != null) {
                    b.a = colorTexture(b, b.width(w), b.height(h));
                    if (paired(b.index)) b.b = colorTexture(b, b.width(w), b.height(h));
                    b.mainIsA = true;
                }
            }
            allocateDepth();
            fullClear = true;
        }
        mainDepthId = mainDepth;
        allocated = true;
        return true;
    }

    private void allocateDepth() {
        if (opaqueDepth) depthTex1 = depthTexture(width, height);
        if (handDepth) depthTex2 = depthTexture(width, height);
        if (scaled()) worldDepth = depthTexture(width, height);
    }

    /** The world is to have pictures of its own at the main target's size too, and whether those that are there are of that kind. */
    boolean apart;
    private boolean separate;

    /** The world does not render into the main target: below its size, or {@link #apart} from it. */
    boolean scaled() {
        return width != fullWidth || height != fullHeight || separate;
    }

    /** The world depth carries stencil (the main target's format does). */
    boolean depthStencil() {
        return depthFormat == GL30C.GL_DEPTH_STENCIL;
    }

    /** The pack's finished picture at its own size. */
    int presentTexture() {
        return presentColor;
    }

    /**
     * The framebuffer the final pass draws into at a render scale under 1 (made on first use at the frame's world size
     * {@code w} x {@code h}, which the buffers were allocated at; freed with them).
     */
    int presentFbo(int w, int h) {
        if (presentColor == 0) {
            presentColor = colorTexture(new Buffer(-1, GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, false), w, h);
        }
        if (presentFbo == 0) presentFbo = fbo(new int[]{presentColor}, worldDepth);
        return presentFbo;
    }

    /**
     * Stretches the finished scaled frame ({@code w} x {@code h}) onto the main target ({@code fullW} x {@code fullH}):
     * color through the core's Upscale Sharpening pass when it is on, else with linear filtering, and the world depth
     * by nearest texel. Leaves no framebuffer bound.
     */
    void present(com.mojang.blaze3d.pipeline.RenderTarget main, int w, int h, int fullW, int fullH) {
        int mainFbo = main.frameBufferId;
        int source = presentFbo(w, h);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, source);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, mainFbo);
        // the pass draws onto the whole main target and puts these bindings back when it is done
        if (!ShaderTrials.upscaleSharpened(presentColor, w, h, w, h, main)) {
            GL30C.glBlitFramebuffer(0, 0, w, h, 0, 0, fullW, fullH, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_LINEAR);
        }
        GL30C.glBlitFramebuffer(0, 0, w, h, 0, 0, fullW, fullH, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
    }

    private void readDepthFormat(int mainDepth) {
        GlStateManager._bindTexture(mainDepth);
        int internal = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_INTERNAL_FORMAT);
        if (internal == GL30C.GL_DEPTH24_STENCIL8 || internal == GL30C.GL_DEPTH32F_STENCIL8 || internal == GL30C.GL_DEPTH_STENCIL) {
            depthInternal = internal;
            depthFormat = GL30C.GL_DEPTH_STENCIL;
            depthType = internal == GL30C.GL_DEPTH32F_STENCIL8 ? GL30C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : GL30C.GL_UNSIGNED_INT_24_8;
        } else {
            depthInternal = internal == 0 ? GL11C.GL_DEPTH_COMPONENT : internal;
            depthFormat = GL11C.GL_DEPTH_COMPONENT;
            depthType = GL11C.GL_FLOAT;
        }
        GlStateManager._bindTexture(0);
    }

    static int colorTexture(Buffer b, int w, int h) {
        int t = GlStateManager._genTexture();
        GlStateManager._bindTexture(t);
        int filter = b.integer ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        if (b.noAlpha) GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, org.lwjgl.opengl.GL33C.GL_TEXTURE_SWIZZLE_A, GL11C.GL_ONE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, b.internal, w, h, 0, b.format, b.type, (java.nio.ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return t;
    }

    private int depthTexture(int w, int h) {
        int t = GlStateManager._genTexture();
        GlStateManager._bindTexture(t);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, 0);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, depthInternal, w, h, 0, depthFormat, depthType, (java.nio.ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return t;
    }

    /**
     * A framebuffer with these color textures at attachments 0..n-1 (draw buffers in that order) and this depth texture
     * (0: none). Cached by its attachments.
     */
    public int fbo(int[] colors, int depth) {
        StringBuilder k = new StringBuilder();
        for (int c : colors) {
            k.append(c).append(',');
        }
        k.append('d').append(depth);
        String key = k.toString();
        Integer f = fbos.get(key);
        if (f != null) {
            return f;
        }
        int id = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, id);
        for (int i = 0; i < colors.length; i++) {
            GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0 + i, GL11C.GL_TEXTURE_2D, colors[i], 0);
        }
        if (depth != 0) {
            int point = depthFormat == GL30C.GL_DEPTH_STENCIL ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
            GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, point, GL11C.GL_TEXTURE_2D, depth, 0);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer db = stack.mallocInt(Math.max(1, colors.length));
            if (colors.length == 0) {
                db.put(GL11C.GL_NONE);
            }
            for (int i = 0; i < colors.length; i++) {
                db.put(GL30C.GL_COLOR_ATTACHMENT0 + i);
            }
            db.flip();
            GL20C.glDrawBuffers(db);
        }
        int status = GlStateManager.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            GlStateManager._glDeleteFramebuffers(id);
            throw new IllegalStateException("framebuffer incomplete 0x" + Integer.toHexString(status) + " for " + key);
        }
        fbos.put(key, id);
        return id;
    }

    /**
     * A dedicated instance holds one copy of DH's finished layer. The texture IDs
     * supplied by the apply event need not survive until the pack's final pass.
     * Preserve DH's read and draw bindings, which need not refer to the same FBO.
     */
    void snapshot(int color, int depth) {
        int read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            if (sourceColor != color || sourceDepth != depth || snapshotFbo == 0) {
                int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
                try {
                    destroyTextures();
                    GlStateManager._bindTexture(0);
                    GlStateManager._bindTexture(color);
                    width = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
                    height = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
                    GlStateManager._bindTexture(depth);
                    if (width <= 0 || height <= 0
                            || width != GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH)
                            || height != GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT)) {
                        throw new IllegalStateException("mismatched DH texture sizes, color=" + width + "x" + height);
                    }
                    readDepthFormat(depth);
                    declare(0, "RGBA8");
                    buffers[0].a = colorTexture(buffers[0], width, height);
                    depthTex1 = depthTexture(width, height);
                    sourceFbo = fbo(new int[]{color}, depth);
                    snapshotFbo = fbo(new int[]{buffers[0].a}, depthTex1);
                    sourceColor = color;
                    sourceDepth = depth;
                } finally {
                    GlStateManager._bindTexture(bound);
                }
            }
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, sourceFbo);
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, snapshotFbo);
            copyBound(width, height, GL11C.GL_COLOR_BUFFER_BIT | GL11C.GL_DEPTH_BUFFER_BIT);
        } finally {
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, draw);
        }
    }

    private void copyBound(int w, int h, int mask) {
        GL30C.glBlitFramebuffer(0, 0, width, height, 0, 0, w, h, mask, GL11C.GL_NEAREST);
    }

    /** A tiny, independent sample of the finished pack. Never sample the active draw attachment. */
    int samplePackSky(int mainFbo) {
        try {
            if (skySamples == 0) {
                skySamples = colorTexture(new Buffer(-1, GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, false),
                        SKY_W, SKY_H);
            }
            if (skySampleFbo == 0) skySampleFbo = fbo(new int[]{skySamples}, 0);
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, mainFbo);
            GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, skySampleFbo);
            copyBound(SKY_W, SKY_H, GL11C.GL_COLOR_BUFFER_BIT);
            return skySamples;
        } finally {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, mainFbo);
        }
    }

    /** Depth before any opaque world or hand draw. Only needed while real DH layers arrive. */
    int copySky(int mainDepth) {
        if (skyDepth == 0) {
            int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            // The first DH sky capture also arms the opaque depth copy for its later color pass.
            if (depthTex1 == 0) depthTex1 = depthTexture(width, height);
            skyDepth = depthTexture(width, height);
            GlStateManager._bindTexture(bound);
        }
        copyDepth(mainDepth, skyDepth);
        return skyDepth;
    }

    /** Closest terrain after water and glass. Later pack passes can change the shared depth. */
    int copySurface(int mainDepth) {
        if (surfaceDepth == 0) {
            int bound = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            surfaceDepth = depthTexture(width, height);
            GlStateManager._bindTexture(bound);
        }
        copyDepth(mainDepth, surfaceDepth);
        return surfaceDepth;
    }

    /** Copies the depth of {@code mainDepth} into {@code into} (same size and format). Leaves no framebuffer bound. */
    /** The world's depth while another mod may write over it ({@link rip.antimatter.shaders.compat.Veil}). */
    private int keptDepth;

    void keepDepth(int from) {
        if (keptDepth == 0) keptDepth = depthTexture(width, height);
        copyDepth(from, keptDepth);
    }

    void giveDepthBack(int into) {
        if (keptDepth != 0) copyDepth(keptDepth, into);
    }

    public void copyDepth(int mainDepth, int into) {
        if (copyRead == 0) {
            copyRead = GlStateManager.glGenFramebuffers();
            copyDraw = GlStateManager.glGenFramebuffers();
        }
        int point = depthFormat == GL30C.GL_DEPTH_STENCIL ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, copyRead);
        GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, point, GL11C.GL_TEXTURE_2D, mainDepth, 0);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, copyDraw);
        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, point, GL11C.GL_TEXTURE_2D, into, 0);
        GL30C.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, 0);
    }

    /** Clears the main and alt texture of every buffer that wants it (start of the frame). */
    public void clear(float[] fog) {
        clear(fog[0], fog[1], fog[2]);
    }

    void clear(float red, float green, float blue) {
        fogClear[0] = red;
        fogClear[1] = green;
        fogClear[2] = blue;
        boolean all = fullClear;
        fullClear = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (Buffer b : buffers) {
                if (b == null || (!b.clear && !all)) {
                    continue;
                }
                float[] c = clearColorOf(b);
                if (b.clearA == 0) b.clearA = fbo(new int[]{b.a}, 0);
                if (b.b != 0 && b.clearB == 0) b.clearB = fbo(new int[]{b.b}, 0);
                for (int side = 0; side < (b.b == 0 ? 1 : 2); side++) {
                    GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, side == 0 ? b.clearA : b.clearB);
                    if (b.integer) {
                        GL30C.glClearBufferiv(GL11C.GL_COLOR, 0, stack.ints((int) c[0], (int) c[1], (int) c[2], (int) c[3]));
                    } else {
                        GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, stack.floats(c[0], c[1], c[2], c[3]));
                    }
                }
            }
        }
    }

    private void destroyFramebuffers() {
        for (Integer f : fbos.values()) {
            GlStateManager._glDeleteFramebuffers(f);
        }
        fbos.clear();
        skySampleFbo = 0;
        presentFbo = 0;
        sourceColor = sourceDepth = sourceFbo = snapshotFbo = 0;
        for (Buffer b : buffers) {
            if (b != null) b.clearA = b.clearB = 0;
        }
        // The copy pair retains its last attachments, including stencil when a packed format was used.
        if (copyRead != 0) {
            GlStateManager._glDeleteFramebuffers(copyRead);
            GlStateManager._glDeleteFramebuffers(copyDraw);
            copyRead = copyDraw = 0;
        }
    }

    private void destroyTextures() {
        allocated = false;
        destroyFramebuffers();
        if (skySamples != 0) {
            GlStateManager._deleteTexture(skySamples);
            skySamples = 0;
        }
        if (presentColor != 0) {
            GlStateManager._deleteTexture(presentColor);
            presentColor = 0;
        }
        for (Buffer b : buffers) {
            if (b != null && b.a != 0) {
                GlStateManager._deleteTexture(b.a);
                if (b.b != 0) GlStateManager._deleteTexture(b.b);
                b.a = 0;
                b.b = 0;
            }
        }
        destroyDepth();
    }

    private void destroyDepth() {
        if (surfaceDepth != 0) {
            GlStateManager._deleteTexture(surfaceDepth);
            surfaceDepth = 0;
        }
        if (skyDepth != 0) {
            GlStateManager._deleteTexture(skyDepth);
            skyDepth = 0;
        }
        if (depthTex1 != 0) GlStateManager._deleteTexture(depthTex1);
        if (depthTex2 != 0) GlStateManager._deleteTexture(depthTex2);
        if (keptDepth != 0) GlStateManager._deleteTexture(keptDepth);
        keptDepth = 0;
        if (worldDepth != 0) GlStateManager._deleteTexture(worldDepth);
        depthTex1 = 0;
        depthTex2 = 0;
        worldDepth = 0;
    }

    /** Another picture comes between: what a pack keeps from frame to frame is cleared once before it is read again. */
    void rest() {
        if (allocated) fullClear = true;
    }

    /** Bytes of graphics memory its textures take, about: the driver rounds up. */
    long bytes() {
        if (!allocated) return 0;
        long n = 0;
        for (Buffer b : buffers) if (b != null && b.a != 0) n += (long) b.width(width) * b.height(height) * texel(b.internal) * (b.b != 0 ? 2 : 1);
        for (int d : new int[]{depthTex1, depthTex2, keptDepth, worldDepth, skyDepth, surfaceDepth, presentColor, skySamples}) if (d != 0) n += 4L * width * height;
        return n;
    }

    /** Bytes of one texel of a sized format. */
    static int texel(int internal) {
        return switch (internal) {
            case GL30C.GL_R8, 0x8F94, GL30C.GL_R8I, GL30C.GL_R8UI -> 1;
            case GL30C.GL_RG8, 0x8F95, GL30C.GL_R16F, 0x822A, 0x8F98, GL30C.GL_R16I, GL30C.GL_R16UI, GL30C.GL_RG8I, GL30C.GL_RG8UI -> 2;
            case GL11C.GL_RGBA16, 0x8F9B, GL30C.GL_RGBA16F, GL11C.GL_RGB16, 0x8F9A, GL30C.GL_RGB16F, GL30C.GL_RG32F, GL30C.GL_RG32I, GL30C.GL_RG32UI, GL30C.GL_RGBA16I, GL30C.GL_RGBA16UI -> 8;
            case GL30C.GL_RGBA32F, GL30C.GL_RGB32F, GL30C.GL_RGBA32I, GL30C.GL_RGBA32UI -> 16;
            default -> 4;
        };
    }

    public void close() {
        destroyTextures();
        width = 0;
        height = 0;
        fullWidth = 0;
        fullHeight = 0;
    }

    /** {internal format, pixel format, pixel type, integer?1:0} of a format name from the published format table. */
    public static int[] format(String name) {
        String n = name.trim().toUpperCase(Locale.ROOT);
        return switch (n) {
            case "R8" -> new int[]{GL30C.GL_R8, GL11C.GL_RED, GL11C.GL_UNSIGNED_BYTE, 0};
            case "RG8" -> new int[]{GL30C.GL_RG8, GL30C.GL_RG, GL11C.GL_UNSIGNED_BYTE, 0};
            case "RGB8" -> new int[]{GL11C.GL_RGB8, GL11C.GL_RGB, GL11C.GL_UNSIGNED_BYTE, 0};
            case "R8_SNORM" -> new int[]{0x8F94, GL11C.GL_RED, GL11C.GL_BYTE, 0};
            case "RG8_SNORM" -> new int[]{0x8F95, GL30C.GL_RG, GL11C.GL_BYTE, 0};
            case "RGB8_SNORM" -> new int[]{0x8F96, GL11C.GL_RGB, GL11C.GL_BYTE, 0};
            case "RGBA8_SNORM" -> new int[]{0x8F97, GL11C.GL_RGBA, GL11C.GL_BYTE, 0};
            case "R16" -> new int[]{0x822A, GL11C.GL_RED, GL11C.GL_UNSIGNED_SHORT, 0};
            case "RG16" -> new int[]{0x822C, GL30C.GL_RG, GL11C.GL_UNSIGNED_SHORT, 0};
            case "RGB16" -> new int[]{GL11C.GL_RGB16, GL11C.GL_RGB, GL11C.GL_UNSIGNED_SHORT, 0};
            case "RGBA16" -> new int[]{GL11C.GL_RGBA16, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_SHORT, 0};
            case "R16_SNORM" -> new int[]{0x8F98, GL11C.GL_RED, GL11C.GL_SHORT, 0};
            case "RG16_SNORM" -> new int[]{0x8F99, GL30C.GL_RG, GL11C.GL_SHORT, 0};
            case "RGB16_SNORM" -> new int[]{0x8F9A, GL11C.GL_RGB, GL11C.GL_SHORT, 0};
            case "RGBA16_SNORM" -> new int[]{0x8F9B, GL11C.GL_RGBA, GL11C.GL_SHORT, 0};
            case "R16F" -> new int[]{GL30C.GL_R16F, GL11C.GL_RED, GL11C.GL_FLOAT, 0};
            case "RG16F" -> new int[]{GL30C.GL_RG16F, GL30C.GL_RG, GL11C.GL_FLOAT, 0};
            case "RGB16F" -> new int[]{GL30C.GL_RGB16F, GL11C.GL_RGB, GL11C.GL_FLOAT, 0};
            case "RGBA16F" -> new int[]{GL30C.GL_RGBA16F, GL11C.GL_RGBA, GL11C.GL_FLOAT, 0};
            case "R32F" -> new int[]{GL30C.GL_R32F, GL11C.GL_RED, GL11C.GL_FLOAT, 0};
            case "RG32F" -> new int[]{GL30C.GL_RG32F, GL30C.GL_RG, GL11C.GL_FLOAT, 0};
            case "RGB32F" -> new int[]{GL30C.GL_RGB32F, GL11C.GL_RGB, GL11C.GL_FLOAT, 0};
            case "RGBA32F" -> new int[]{GL30C.GL_RGBA32F, GL11C.GL_RGBA, GL11C.GL_FLOAT, 0};
            case "R8I" -> new int[]{GL30C.GL_R8I, GL30C.GL_RED_INTEGER, GL11C.GL_BYTE, 1};
            case "RG8I" -> new int[]{GL30C.GL_RG8I, GL30C.GL_RG_INTEGER, GL11C.GL_BYTE, 1};
            case "RGB8I" -> new int[]{GL30C.GL_RGB8I, GL30C.GL_RGB_INTEGER, GL11C.GL_BYTE, 1};
            case "RGBA8I" -> new int[]{GL30C.GL_RGBA8I, GL30C.GL_RGBA_INTEGER, GL11C.GL_BYTE, 1};
            case "R8UI" -> new int[]{GL30C.GL_R8UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_BYTE, 1};
            case "RG8UI" -> new int[]{GL30C.GL_RG8UI, GL30C.GL_RG_INTEGER, GL11C.GL_UNSIGNED_BYTE, 1};
            case "RGB8UI" -> new int[]{GL30C.GL_RGB8UI, GL30C.GL_RGB_INTEGER, GL11C.GL_UNSIGNED_BYTE, 1};
            case "RGBA8UI" -> new int[]{GL30C.GL_RGBA8UI, GL30C.GL_RGBA_INTEGER, GL11C.GL_UNSIGNED_BYTE, 1};
            case "R16I" -> new int[]{GL30C.GL_R16I, GL30C.GL_RED_INTEGER, GL11C.GL_SHORT, 1};
            case "RG16I" -> new int[]{GL30C.GL_RG16I, GL30C.GL_RG_INTEGER, GL11C.GL_SHORT, 1};
            case "RGB16I" -> new int[]{GL30C.GL_RGB16I, GL30C.GL_RGB_INTEGER, GL11C.GL_SHORT, 1};
            case "RGBA16I" -> new int[]{GL30C.GL_RGBA16I, GL30C.GL_RGBA_INTEGER, GL11C.GL_SHORT, 1};
            case "R16UI" -> new int[]{GL30C.GL_R16UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_SHORT, 1};
            case "RG16UI" -> new int[]{GL30C.GL_RG16UI, GL30C.GL_RG_INTEGER, GL11C.GL_UNSIGNED_SHORT, 1};
            case "RGB16UI" -> new int[]{GL30C.GL_RGB16UI, GL30C.GL_RGB_INTEGER, GL11C.GL_UNSIGNED_SHORT, 1};
            case "RGBA16UI" -> new int[]{GL30C.GL_RGBA16UI, GL30C.GL_RGBA_INTEGER, GL11C.GL_UNSIGNED_SHORT, 1};
            case "R32I" -> new int[]{GL30C.GL_R32I, GL30C.GL_RED_INTEGER, GL11C.GL_INT, 1};
            case "RG32I" -> new int[]{GL30C.GL_RG32I, GL30C.GL_RG_INTEGER, GL11C.GL_INT, 1};
            case "RGB32I" -> new int[]{GL30C.GL_RGB32I, GL30C.GL_RGB_INTEGER, GL11C.GL_INT, 1};
            case "RGBA32I" -> new int[]{GL30C.GL_RGBA32I, GL30C.GL_RGBA_INTEGER, GL11C.GL_INT, 1};
            case "R32UI" -> new int[]{GL30C.GL_R32UI, GL30C.GL_RED_INTEGER, GL11C.GL_UNSIGNED_INT, 1};
            case "RG32UI" -> new int[]{GL30C.GL_RG32UI, GL30C.GL_RG_INTEGER, GL11C.GL_UNSIGNED_INT, 1};
            case "RGB32UI" -> new int[]{GL30C.GL_RGB32UI, GL30C.GL_RGB_INTEGER, GL11C.GL_UNSIGNED_INT, 1};
            case "RGBA32UI" -> new int[]{GL30C.GL_RGBA32UI, GL30C.GL_RGBA_INTEGER, GL11C.GL_UNSIGNED_INT, 1};
            case "R3_G3_B2" -> new int[]{GL11C.GL_R3_G3_B2, GL11C.GL_RGB, GL11C.GL_UNSIGNED_BYTE, 0};
            case "RGB5_A1" -> new int[]{GL11C.GL_RGB5_A1, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, 0};
            case "RGB10_A2" -> new int[]{GL11C.GL_RGB10_A2, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, 0};
            case "R11F_G11F_B10F" -> new int[]{GL30C.GL_R11F_G11F_B10F, GL11C.GL_RGB, GL11C.GL_FLOAT, 0};
            case "RGB9_E5" -> new int[]{GL30C.GL_RGB9_E5, GL11C.GL_RGB, GL11C.GL_FLOAT, 0};
            default -> new int[]{GL11C.GL_RGBA8, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, 0};
        };
    }
}

package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.mixin.ShaderInstanceAccessor;
import rip.antimatter.shaders.pack.ShaderPack;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GL45C;

/**
 * A player can touch a different part of the map on every draw. Mark the actual
 * fragments, including animation, held items and pack distortion. The next frame
 * restores just those tiles from the immutable terrain map. No CPU readback.
 *
 * <p>With OpenGL 4.5 it works in a storage slot and texture units nobody else uses, and touches no other binding: every
 * question for a binding to put back makes the render thread wait until the driver has done all it was told before.
 */
public final class ShadowTiles {
    private static final int SSBO = GL43C.GL_SHADER_STORAGE_BUFFER;
    private static final int SIDE = 64;
    private static final String VERTEX = """
            void main() {
                if (amDirty[gl_InstanceID] == 0u) {
                    gl_Position = vec4(2, 2, 0, 1);
                    return;
                }
                ivec2 tile = ivec2(gl_InstanceID % GRID, gl_InstanceID / GRID);
                ivec2 corner = ivec2(gl_VertexID & 1, gl_VertexID >> 1);
                gl_Position = vec4(vec2(tile + corner) * (2.0 / float(GRID)) - 1.0, 0, 1);
            }
            """;
    private static final String DEPTH = """
            layout(binding=UNIT0) uniform sampler2D depthIn;
            void main() { gl_FragDepth = texelFetch(depthIn, ivec2(gl_FragCoord.xy), 0).r; }
            """;
    private static final String ONE = """
            layout(binding=UNIT0) uniform sampler2D depthIn;
            layout(binding=UNIT1) uniform sampler2D firstIn;
            layout(location=0) out vec4 firstOut;
            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                gl_FragDepth = texelFetch(depthIn, p, 0).r;
                firstOut = texelFetch(firstIn, p, 0);
            }
            """;
    private static final String BOTH = """
            layout(binding=UNIT0) uniform sampler2D depthIn;
            layout(binding=UNIT1) uniform sampler2D firstIn;
            layout(binding=UNIT2) uniform sampler2D secondIn;
            layout(location=0) out vec4 firstOut;
            layout(location=1) out vec4 secondOut;
            void main() {
                ivec2 p = ivec2(gl_FragCoord.xy);
                gl_FragDepth = texelFetch(depthIn, p, 0).r;
                firstOut = texelFetch(firstIn, p, 0);
                secondOut = texelFetch(secondIn, p, 0);
            }
            """;

    private final int count;
    /** Slot and first texture unit are nobody else's: nothing is asked for and put back. */
    private final boolean own;
    private final int slot, unit;
    private final int[] bound = new int[1];
    final String mark;
    private final String header, vertex;
    private int depth, one, both, vao, buffer, previous;
    boolean reusable;
    /** Programs built with the amMarkShadow injection (the pack's shadow entity and block programs). */
    private final it.unimi.dsi.fastutil.ints.IntOpenHashSet programs = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
    /** A draw or clear in the watched caster window went through something that does not mark its tiles. */
    boolean unmarked;
    long unmarkedFrames;
    private boolean reportedUnmarked;

    // the caster window: set only while the live casters draw (render thread)
    private static ShadowTiles watching;
    private static int program;

    /** GlStateManager._glUseProgram: the program the next draw runs. */
    public static void useProgram(int id) {
        program = id;
    }

    /** GlStateManager._drawElements: a caster draw through a program without the marker leaves tiles unmarked. */
    public static void beforeDraw() {
        ShadowTiles w = watching;
        if (w != null && !w.unmarked && !w.programs.contains(program)) w.trip("a caster draw through a program without tile marks");
    }

    /** GlStateManager._clear: a clear inside the caster window reaches past the marked tiles. */
    public static void beforeClear() {
        ShadowTiles w = watching;
        if (w != null && !w.unmarked) w.trip("a clear between the casters");
    }

    private void trip(String why) {
        unmarked = true;
        if (!reportedUnmarked) {
            reportedUnmarked = true;
            Log.info("Full shadow seed on the next frame after " + why);
        }
    }

    void registerMarked(int programId) {
        programs.add(programId);
    }

    /** Around the live caster draws: anything unmarked there makes the next frame seed the whole map. */
    void watch() {
        unmarked = false;
        watching = this;
    }

    void unwatch() {
        watching = null;
        if (unmarked) unmarkedFrames++;
    }

    // Packs with custom storage or a different fragment origin own that contract. Only what the pack's options leave
    // switched on counts: Complementary has declared storage in every shadow program since 5.10, for coloured light.
    private static final java.util.regex.Pattern CUSTOM_STORAGE = java.util.regex.Pattern.compile(
            "\\bbuffer\\b|origin_upper_left|amMarkShadow|amDirty|AmShadowTiles|##");

    /** The whole text, whatever is switched on in it. */
    static boolean compatible(ShaderPack.Program p) {
        return p == null || plain(p.vsh()) && plain(p.gsh()) && plain(p.fsh());
    }

    private static boolean plain(String stage) {
        return stage == null || !CUSTOM_STORAGE.matcher(stage).find();
    }

    static boolean compatible(ShaderPack pack, ShaderPack.Program p) {
        return p == null || ordinary(pack, p.vsh()) && ordinary(pack, p.gsh()) && ordinary(pack, p.fsh());
    }

    private static boolean ordinary(ShaderPack pack, String stage) {
        return plain(stage) || plain(String.join("\n", pack.live(stage)));
    }

    static ShadowTiles create(Pipeline p, int resolution) {
        var caps = GL.getCapabilities();
        boolean support = caps.OpenGL43 || (caps.OpenGL33 && caps.GL_ARB_shader_image_load_store
                && caps.GL_ARB_clear_buffer_object);
        // The pack's caster program can still be GLSL 330 on a newer context.
        if (!support || !caps.GL_ARB_shader_storage_buffer_object || !caps.GL_ARB_shading_language_420pack
                || Boolean.getBoolean("antimatter_shaders.fullShadowCopies")
                || resolution < 1024 || resolution % SIDE != 0
                || GL43C.glGetInteger(GL43C.GL_MAX_VERTEX_SHADER_STORAGE_BLOCKS) < 1
                || GL43C.glGetInteger(GL43C.GL_MAX_FRAGMENT_SHADER_STORAGE_BLOCKS) < 1) return null;
        int slots = GL43C.glGetInteger(GL43C.GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS), units = GL43C.glGetInteger(GL43C.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS);
        // the last slot of all is taken (Card), the game and packs count up from the first
        boolean own = caps.OpenGL45 && slots >= 24 && units >= 80 && !Boolean.getBoolean("antimatter_shaders.shadowTilesAsk");
        ShadowTiles result = new ShadowTiles(resolution / SIDE, own, own ? slots - 2 : 7, own ? 72 : 0);
        for (String fragment : new String[]{DEPTH, ONE, BOTH}) p.send(result.vertex, null, result.header + fragment);
        return result;
    }

    /** Its own programs, which were started when it was made. False: they do not work here, the whole map is copied. */
    boolean link() {
        try {
            init();
            Log.info("Tracking player shadows in " + SIDE + " pixel tiles");
            return true;
        } catch (RuntimeException e) {
            close();
            Log.warn("Using full shadow copies. " + e.getMessage());
            return false;
        }
    }

    private ShadowTiles(int n, boolean own, int slot, int unit) {
        count = n * n;
        this.own = own;
        this.slot = slot;
        this.unit = unit;
        String block = "layout(std430, binding=" + slot + ") buffer AmShadowTiles { uint amDirty[]; };\n";
        mark = block + "void amMarkShadow() { ivec2 t = ivec2(gl_FragCoord.xy) / " + SIDE
                + "; if (all(lessThan(t, ivec2(" + n + ")))) atomicOr(amDirty[t.y * " + n + " + t.x], 1u); }\n";
        header = (GL.getCapabilities().OpenGL43 ? "#version 430 core" :
                "#version 330 core\n#extension GL_ARB_shader_storage_buffer_object : require\n"
                        + "#extension GL_ARB_shading_language_420pack : require") + "\n#define UNIT0 " + unit + "\n#define UNIT1 " + (unit + 1) + "\n#define UNIT2 " + (unit + 2) + "\n";
        vertex = header + "#define GRID " + n + "\n" + block + VERTEX;
    }

    private void init() {
        depth = Pipeline.link("shadow tile depth", vertex, null, header + DEPTH);
        one = Pipeline.link("shadow tile color", vertex, null, header + ONE);
        both = Pipeline.link("shadow tile colors", vertex, null, header + BOTH);
        vao = GlStateManager._glGenVertexArrays();
        int original = GL43C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);
        buffer = GL43C.glGenBuffers();
        GL43C.glBindBuffer(SSBO, buffer);
        GL43C.glBufferData(SSBO, 4L * count, GL43C.GL_DYNAMIC_COPY);
        GL43C.glBindBuffer(SSBO, original);
    }

    private int savedSlot;
    private long savedOffset, savedSize;

    void begin() {
        if (own) {
            bound[0] = buffer;
            GL44C.glBindBuffersBase(SSBO, slot, bound); // leaves the general binding alone
            return;
        }
        previous = GL43C.glGetInteger(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING);
        savedSlot = GL43C.glGetIntegeri(GL43C.GL_SHADER_STORAGE_BUFFER_BINDING, slot);
        if (savedSlot != 0) {
            savedOffset = GL43C.glGetInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_START, slot);
            savedSize = GL43C.glGetInteger64i(GL43C.GL_SHADER_STORAGE_BUFFER_SIZE, slot);
        }
        GL43C.glBindBufferBase(SSBO, slot, buffer);
    }

    void clear() {
        GL43C.glMemoryBarrier(GL43C.GL_BUFFER_UPDATE_BARRIER_BIT);
        if (own) GL45C.glClearNamedBufferData(buffer, GL43C.GL_R32UI, GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
        else GL43C.glClearBufferData(SSBO, GL43C.GL_R32UI, GL43C.GL_RED_INTEGER, GL43C.GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
    }

    void marked() {
        GL43C.glMemoryBarrier(GL43C.GL_SHADER_STORAGE_BARRIER_BIT);
    }

    void end() {
        if (own) return;
        if (savedSlot != 0 && savedSize > 0) {
            GL43C.glBindBufferRange(SSBO, slot, savedSlot, savedOffset, savedSize);
        } else {
            GL43C.glBindBufferBase(SSBO, slot, savedSlot);
        }
        GL43C.glBindBuffer(SSBO, previous);
    }

    /**
     * Restores (or merges, depth test LESS) the marked tiles of {@code target} from {@code source} depth and up to two
     * colors ({@code first}, {@code second}; 0 for none). The target's draw buffers list the colors in the same order.
     */
    void draw(int target, int source, int first, int second, boolean merge) {
        if (first == 0) {
            first = second;
            second = 0;
        }
        int colors = first == 0 ? 0 : second == 0 ? 1 : 2;
        GlStateManager._glBindFramebuffer(GL43C.GL_FRAMEBUFFER, target);
        RenderSystem.disableBlend();
        RenderSystem.disableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(merge ? GL43C.GL_LESS : GL43C.GL_ALWAYS);
        RenderSystem.depthMask(true);
        int old2 = colors > 1 ? bind(2, second) : 0;
        int old1 = colors > 0 ? bind(1, first) : 0;
        int old0 = bind(0, source);
        GlStateManager._glUseProgram(colors == 0 ? depth : colors == 1 ? one : both);
        GlStateManager._glBindVertexArray(vao);
        GL43C.glDrawArraysInstanced(GL43C.GL_TRIANGLE_STRIP, 0, 4, count);
        GlStateManager._glBindVertexArray(0);
        GlStateManager._glUseProgram(0);
        ShaderInstanceAccessor.antimatterShaders$setLastProgramId(-1);
        ShaderInstanceAccessor.antimatterShaders$setLastAppliedShader(null);
        BufferUploader.invalidate();
        // whoever comes next finds the first unit active, as always
        if (own) GlStateManager._activeTexture(GL43C.GL_TEXTURE0);
        else restore(colors, old0, old1, old2);
        RenderSystem.depthFunc(GL43C.GL_LEQUAL);
        RenderSystem.enableCull();
    }

    private static void restore(int colors, int old0, int old1, int old2) {
        if (colors > 1) {
            GlStateManager._activeTexture(GL43C.GL_TEXTURE2);
            GlStateManager._bindTexture(old2);
        }
        if (colors > 0) {
            GlStateManager._activeTexture(GL43C.GL_TEXTURE1);
            GlStateManager._bindTexture(old1);
            GlStateManager._activeTexture(GL43C.GL_TEXTURE0);
        }
        GlStateManager._bindTexture(old0);
    }

    private int bind(int unit, int texture) {
        if (own) {
            GL45C.glBindTextureUnit(this.unit + unit, texture);
            return 0;
        }
        GlStateManager._activeTexture(GL43C.GL_TEXTURE0 + unit);
        int old = GL43C.glGetInteger(GL43C.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(texture);
        return old;
    }

    void close() {
        if (depth > 0) GlStateManager.glDeleteProgram(depth);
        if (one > 0) GlStateManager.glDeleteProgram(one);
        if (both > 0) GlStateManager.glDeleteProgram(both);
        if (watching == this) watching = null;
        programs.clear();
        if (vao != 0) GlStateManager._glDeleteVertexArrays(vao);
        if (buffer != 0) GL43C.glDeleteBuffers(buffer);
    }
}

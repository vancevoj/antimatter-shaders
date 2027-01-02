package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.glsl.Translations;
import rip.antimatter.shaders.glsl.Translator;
import rip.antimatter.shaders.pack.ProgramError;
import rip.antimatter.shaders.pack.ShaderPack;
import rip.antimatter.shaders.uniform.FrameState;
import rip.antimatter.shaders.uniform.Uniforms;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Distant Horizons' LODs through the pack (Iris's dh_terrain, dh_water and dh_shadow programs). DH keeps its own
 * meshes, culling and draw calls; through its published override API it asks this class to bind the program, fill
 * the uniforms, offset each LOD buffer and bind each vertex buffer. The programs write into the pack's gbuffers
 * (their draw buffers) over DH's own depth texture (dhDepthTex0), so deferred and composite light and fog the LODs as
 * they do on Iris; dhDepthTex1 is that depth before DH's translucent pass.
 *
 * <p>Nothing here names a DH class: {@code compat.DistantHorizons} (loaded only when DH is installed) calls in.
 * Render thread only.
 */
public final class DhTerrain {
    /** One pack program as DH draws with it. */
    static final class Prog {
        final String name;
        final int program;
        final int[] drawBuffers;
        final Pipeline.ProgState ps;
        final String[] samplerNames;
        final String[] samplerGlsl;
        final boolean[] samplerShadow;
        final int[] units;
        final int[] textures;
        int texGen = -1;
        final int locMv, locProj, locTexMat, locFogStart, locFogEnd, locFogColor, locColorMod, locHasOffset, locMicro, locBlocks;
        final int locS0, locS1, locS2;
        /** blend.&lt;program&gt;: src, dst, srcAlpha, dstAlpha GL factors, or null for the program's default. */
        int[] blend;
        /** The pack's rules for single buffers (Kappa and its relatives keep in some what a pixel is), null: none. */
        Blending rules;
        /** The pack's own images and storage buffers it uses, null: none ({@link Compute}). */
        Compute.Access access;
        boolean blendOff;
        boolean reusable;
        /** Framebuffers of the draw buffers' main textures over DH's depth, by those textures (flips alternate them). */
        final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap fbos = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        int fboDepth;

        void forget() {
            for (int f : fbos.values()) GlStateManager._glDeleteFramebuffers(f);
            fbos.clear();
        }

        Prog(String name, int program, int[] drawBuffers, Pipeline.ProgState ps, Map<String, Integer> units, Map<String, String> types) {
            this.name = name;
            this.program = program;
            this.drawBuffers = drawBuffers;
            this.ps = ps;
            int n = units.size();
            samplerNames = units.keySet().toArray(new String[0]);
            samplerGlsl = new String[n];
            samplerShadow = new boolean[n];
            this.units = new int[n];
            textures = new int[n];
            for (int k = 0; k < n; k++) {
                samplerGlsl[k] = types.get(samplerNames[k]);
                samplerShadow[k] = samplerGlsl[k] != null && samplerGlsl[k].contains("Shadow");
                this.units[k] = units.get(samplerNames[k]);
            }
            locMv = GL20C.glGetUniformLocation(program, "ModelViewMat");
            locProj = GL20C.glGetUniformLocation(program, "ProjMat");
            locTexMat = GL20C.glGetUniformLocation(program, "TextureMat");
            locFogStart = GL20C.glGetUniformLocation(program, "FogStart");
            locFogEnd = GL20C.glGetUniformLocation(program, "FogEnd");
            locFogColor = GL20C.glGetUniformLocation(program, "FogColor");
            locColorMod = GL20C.glGetUniformLocation(program, "ColorModulator");
            locHasOffset = GL20C.glGetUniformLocation(program, "am_dhHasOffset");
            locMicro = GL20C.glGetUniformLocation(program, "am_dhMicro");
            locBlocks = GL20C.glGetUniformLocation(program, "am_farBlock");
            locS0 = GL20C.glGetUniformLocation(program, "Sampler0");
            locS1 = GL20C.glGetUniformLocation(program, "Sampler1");
            locS2 = GL20C.glGetUniformLocation(program, "Sampler2");
        }
    }

    /** A launch override can keep the separate color composite for incompatible packs. */
    public static final boolean OFF = !Boolean.parseBoolean(System.getProperty("antimatter_shaders.dhPrograms", "true"));

    // We implement terrain and water, but not the optional distant shadow pass.
    public static boolean supported(ShaderPack pack, String dimension) {
        String folder = pack.folderFor(dimension);
        return (rip.antimatter.shaders.compat.DistantHorizons.own() || "false".equalsIgnoreCase(pack.props.get("dhShadow.enabled")))
                && pack.has(folder, "dh_terrain") && pack.has(folder, "dh_water");
    }

    /** DH's micro offset in blocks (it widens LOD faces a little so no sky shows through the seams) [est]. */
    private static final float MICRO = 0.01f;

    final Pipeline p;
    /**
     * The pack has no programs for far land: its programs for near land draw Antimatter's own, into the depth of everything else. The projection and
     * `far` reach to its end then ({@link rip.antimatter.shaders.compat.OwnLand}).
     */
    public final boolean joined;
    public final Prog terrain;
    public final Prog water;
    private final DhLand land;

    /** Replay into this frame's pack color and DH depth. The opaque depth copy
     * stays valid for the deferred water pass, which still runs normally. */
    public boolean replayLand(int depth) {
        if (land == null) return false;
        int frame = p.state.frameCounter;
        boolean valid = frameDone == frame && clearFboDepth == depth && copiedFrame == frame - 1
                && depth1 != 0 && depth1W == p.targets.width && depth1H == p.targets.height;
        if (!valid || !land.ready(p, depth)) {
            land.invalidate();
            return false;
        }
        int draw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int read = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        try {
            if (bindTarget(depth) != 0 && land.replay(depth1)) {
                copiedFrame = frame;
                return true;
            }
            land.invalidate();
            return false;
        } finally {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, draw);
            if (read != draw) GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, read);
            Pipeline.boundDraw = draw;
        }
    }

    /** dhDepthTex1: DH's depth before its translucent pass. */
    private int depth1;
    private int depth1W, depth1H, depth1Fmt;
    private int copyRead, copyDraw, clearFbo, clearFboDepth;
    private int vao;
    private final boolean separateBinding = org.lwjgl.opengl.GL.getCapabilities().OpenGL43
            || org.lwjgl.opengl.GL.getCapabilities().GL_ARB_vertex_attrib_binding;
    private int layoutStride;
    private boolean opaque;
    private boolean confirmed;
    private int frameDone = -1;
    private int copiedFrame = -1;
    private Prog current;
    /** The pack framebuffer the current pass draws into (DH may bind its own target between bind and draw). */
    private int currentFbo;
    /** Bytes per vertex of DH's terrain buffers and whether they carry the sub-block offset (24 byte format). */
    private int stride = 16;
    private boolean offsetData;
    private final PendingOffset offset = new PendingOffset();
    private boolean submitted;
    private int boundFrame, boundTexGen;

    private DhTerrain(Pipeline p, Prog terrain, Prog water, boolean joined) {
        this.p = p;
        this.joined = joined;
        this.terrain = terrain;
        this.water = water;
        this.land = terrain.reusable ? new DhLand() : null;
    }

    /** The pack's DH programs for this pipeline (null when it has none or none compiled). */
    static DhTerrain create(Pipeline p) {
        if (OFF) {
            return null;
        }
        Prog t = compile(p, "dh_terrain");
        Prog w = compile(p, "dh_water");
        if (t == null || w == null) {
            if (t != null) GL20C.glDeleteProgram(t.program);
            if (w != null) GL20C.glDeleteProgram(w.program);
            return null;
        }
        Log.info("Distant Horizons: LODs through the pack (" + t.name + ", " + w.name
                + "), draw buffers " + java.util.Arrays.toString(t.drawBuffers));
        return new DhTerrain(p, t, w, false);
    }

    /** Whether this pack's programs for near land can draw Antimatter's own far land. */
    public static boolean joins(ShaderPack pack, String folder) {
        try {
            return !OFF && rip.antimatter.shaders.compat.DistantHorizons.own() && !pack.standard().containsKey("DISTANT_HORIZONS") && pack.resolve(folder, "gbuffers_terrain_solid") != null;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /** The two of them, or null when one does not compile: then the land is put behind the finished picture. */
    static DhTerrain join(Pipeline p) {
        Prog t = compile(p, "gbuffers_terrain_solid", false), w = t == null ? null : compile(p, "gbuffers_water", false);
        if (w == null) {
            if (t != null) GL20C.glDeleteProgram(t.program);
            return null;
        }
        Log.info("Distant land: drawn by the pack's " + t.name + " and " + w.name);
        return new DhTerrain(p, t, w, true);
    }

    /** Its program for land has the pictures of blocks ({@link rip.antimatter.shaders.glsl.LandSkins}). */
    public boolean pictured() {
        return java.util.Arrays.asList(terrain.samplerNames).contains(rip.antimatter.shaders.glsl.LandSkins.ATLAS);
    }

    private static Prog compile(Pipeline p, String role) {
        return compile(p, role, role.equals("dh_terrain"));
    }

    /** Its two programs as text for {@link Pipeline#worldTexts}, none when there will be none. Any thread. */
    static List<Translator.Result> texts(Pipeline p) {
        List<Translator.Result> out = new java.util.ArrayList<>();
        boolean own = p.pack.standard().containsKey("DISTANT_HORIZONS");
        if (!own && !(rip.antimatter.shaders.compat.DistantHorizons.active() && joins(p.pack, p.folder))) return out;
        for (String role : own ? new String[]{"dh_terrain", "dh_water"} : new String[]{"gbuffers_terrain_solid", "gbuffers_water"}) {
            try {
                ShaderPack.Program prog = p.pack.resolve(p.folder, role);
                if (prog != null) out.add(translate(p, role, prog, fragment(p, prog, role.equals("dh_terrain"))));
            } catch (java.io.IOException | RuntimeException e) {
                // told when it is made
            }
        }
        return out;
    }

    private static String fragment(Pipeline p, ShaderPack.Program prog, boolean share) {
        return share && prog.gsh() == null ? TerrainAxes.transform(prog.vsh(), prog.fsh(), p.pack.live(prog.vsh()), p.pack.live(prog.fsh())) : prog.fsh();
    }

    private static final rip.antimatter.shaders.glsl.LandSkins.Names CORNER = new rip.antimatter.shaders.glsl.LandSkins.Names("am_dhPos", "am_dhData", "am_dhUv", "Position", "ModelViewMat", "ProjMat", "gl_VertexID");

    private static Translator.Result translate(Pipeline p, String role, ShaderPack.Program prog, String fragment) {
        Translator.Target t = new Translator.Target();
        t.kind = Translator.Kind.GBUFFERS;
        t.dh = true;
        t.farBlocks = role.startsWith("gbuffers_");
        if (t.farBlocks) t.worldTextures = p.worldTextures(); // the texture of the block by any name: here white
        t.terrain = false;
        t.extended = false;
        t.oldLighting = true; // DH's colour has no vanilla face shade or smooth lighting to take out
        float alpha = p.alphaTest(role, prog.name());
        t.alphaRef = Float.isNaN(alpha) ? -1f : alpha;
        t.ownTest = p.compute != null;
        t.macros = p.pack.standard();
        t.maxGlsl = p.maxGlsl;
        if (role.equals("dh_water")) fragment = rip.antimatter.shaders.glsl.FarWater.own(fragment);
        String vertex = prog.vsh();
        // Only Antimatter's own land says which picture belongs to a corner.
        rip.antimatter.shaders.glsl.LandSkins.Both skins = prog.gsh() != null || !rip.antimatter.shaders.compat.DistantHorizons.own() ? null
                : rip.antimatter.shaders.glsl.LandSkins.lay(vertex, fragment, CORNER);
        if (skins != null) {
            vertex = skins.vertex();
            fragment = skins.fragment();
            t.landSkins = true;
        } else if (role.equals("dh_terrain") || role.equals("gbuffers_terrain_solid")) Log.info("Distant land: no pictures of blocks, " + prog.name() + " takes its colour another way");
        return Translations.translate(vertex, prog.gsh(), fragment, ShaderPack.drawBuffers(p.pack.live(prog.fsh())), t);
    }

    private static Prog compile(Pipeline p, String role, boolean share) {
        boolean changed = false;
        int linked = 0;
        try {
            ShaderPack.Program prog = p.pack.resolve(p.folder, role);
            if (prog == null) {
                return null;
            }
            var live = p.pack.live(prog.fsh());
            int[] db = ShaderPack.drawBuffers(live);
            String fragment = fragment(p, prog, share);
            changed = fragment != prog.fsh();
            Translator.Result res = translate(p, role, prog, fragment);
            if (db == null) {
                db = new int[Math.max(1, res.outputs)];
                for (int k = 0; k < db.length; k++) {
                    db[k] = k;
                }
            }
            for (int b : db) {
                if (b >= 0 && b < 16 && p.targets.buffers[b] == null) {
                    p.targets.lateDeclare(b); // at the current size, no reallocation of the others
                    p.allocGen++;
                    p.texGen++;
                }
            }
            int program;
            try {
                program = Pipeline.link("dh/" + role, res.vsh, res.gsh, res.fsh);
                linked = program;
            } catch (RuntimeException e) {
                if (changed) throw e;
                ProgramError.add(p.problems, ProgramError.of(p.pack, prog.folder(), prog.name(), "Distant Horizons", e));
                Log.warn("Distant Horizons program " + prog.name() + " failed: " + e.getMessage());
                return null;
            }
            Map<String, Integer> units = new LinkedHashMap<>();
            int unit = 3;
            for (Map.Entry<String, int[]> e : Uniforms.active(program).entrySet()) {
                String n = e.getKey();
                if (Uniforms.isSampler(e.getValue()[1]) && !Compute.image(e.getValue()[1]) && !n.equals("Sampler0") && !n.equals("Sampler1") && !n.equals("Sampler2")) {
                    units.put(n, unit++);
                }
            }
            Pipeline.ProgState ps = new Pipeline.ProgState(program);
            ps.plan = p.uniforms(program);
            Prog g = new Prog(prog.name(), program, db, ps, units, res.samplers);
            String blend = p.pack.props.get("blend." + role);
            if (blend == null) {
                blend = p.pack.props.get("blend." + prog.name());
            }
            if (blend != null) {
                if (blend.trim().equalsIgnoreCase("off")) {
                    g.blendOff = true;
                } else {
                    String[] f = blend.trim().split("\\s+");
                    if (f.length == 4) {
                        g.blend = new int[]{factor(f[0]), factor(f[1]), factor(f[2]), factor(f[3])};
                    }
                }
            }
            if (p.compute != null) g.access = p.compute.access(program);
            g.rules = Blending.of(rip.antimatter.shaders.pack.PackInfo.blends(p.pack, prog.name()), db);
            g.reusable = role.equals("dh_terrain") && g.blend == null
                    && DhLand.supported(p, g, res.gsh != null);
            Log.info("Distant Horizons " + role + " <- " + prog.name() + " (" + p.folder + "), draw buffers " + java.util.Arrays.toString(db)
                    + ", samplers " + units.keySet());
            if (changed) Log.info("Shared terrain axes for " + role);
            return g;
        } catch (Exception e) {
            if (linked != 0) GL20C.glDeleteProgram(linked);
            if (changed) {
                Log.warn("Retrying " + role + " with original terrain inputs");
                return compile(p, role, false);
            }
            Log.warn("Distant Horizons program " + role + " not built: " + e);
            return null;
        }
    }

    private static int factor(String s) {
        return switch (s.toUpperCase(java.util.Locale.ROOT)) {
            case "ZERO" -> GL11C.GL_ZERO;
            case "ONE" -> GL11C.GL_ONE;
            case "SRC_COLOR" -> GL11C.GL_SRC_COLOR;
            case "ONE_MINUS_SRC_COLOR" -> GL11C.GL_ONE_MINUS_SRC_COLOR;
            case "DST_COLOR" -> GL11C.GL_DST_COLOR;
            case "ONE_MINUS_DST_COLOR" -> GL11C.GL_ONE_MINUS_DST_COLOR;
            case "SRC_ALPHA" -> GL11C.GL_SRC_ALPHA;
            case "ONE_MINUS_SRC_ALPHA" -> GL11C.GL_ONE_MINUS_SRC_ALPHA;
            case "DST_ALPHA" -> GL11C.GL_DST_ALPHA;
            case "ONE_MINUS_DST_ALPHA" -> GL11C.GL_ONE_MINUS_DST_ALPHA;
            case "SRC_ALPHA_SATURATE" -> GL11C.GL_SRC_ALPHA_SATURATE;
            default -> GL11C.GL_ONE;
        };
    }

    private Prog forPass(boolean transparent) {
        return transparent ? water : terrain;
    }

    /** The GL program DH will draw this pass with. */
    public int programId(boolean transparent) {
        Prog g = forPass(transparent);
        return g == null ? 0 : g.program;
    }

    /**
     * DH's render setup: the framebuffer of the opaque program's draw buffers over DH's depth (DH binds it as its
     * render target).
     */
    public int bindTarget(int dhDepth) {
        Prog g = forPass(false);
        int f = g == null ? 0 : fbo(g, dhDepth);
        if (f != 0) {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, f);
            Pipeline.boundDraw = f;
        }
        return f;
    }

    /** The render target's id (made if needed, not bound). */
    public int targetId(int dhDepth, int dhColor) {
        int prev = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int f = scratch(dhDepth, dhColor);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, prev);
        return f;
    }

    private int scratchFbo, scratchDepth = -1, scratchColor = -1;

    /**
     * The framebuffer DH binds as its render target: DH's own colour and depth textures. DH clears what it binds there,
     * so the pack's buffers are never its target; the LODs go into them when the program binds (just before DH draws).
     */
    public int scratch(int dhDepth, int dhColor) {
        renewed();
        if (scratchFbo == 0) {
            scratchFbo = GlStateManager.glGenFramebuffers();
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, scratchFbo);
        if (scratchDepth != dhDepth || scratchColor != dhColor) {
            scratchDepth = dhDepth;
            scratchColor = dhColor;
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, Math.max(dhColor, 0), 0);
            if (dhDepth > 0) {
                attachDepth(GL30C.GL_FRAMEBUFFER, dhDepth);
            }
            GL11C.glDrawBuffer(dhColor > 0 ? GL30C.GL_COLOR_ATTACHMENT0 : GL11C.GL_NONE);
        }
        Pipeline.boundDraw = scratchFbo;
        return scratchFbo;
    }

    /**
     * DH binds once per mesh before providing the new model offset. Keep the
     * pass uniforms until fillUniformData, a pass boundary or a state change.
     * The draw still selects the target, vertex buffer and depth test.
     */
    public boolean resume(boolean transparent, int depth) {
        Prog g = current;
        if (g == null || g != forPass(transparent) || currentFbo == 0
                || depth == 0 || g.fboDepth != depth || p.frame() != boundFrame
                || p.texGen != boundTexGen) return false;
        // Reselect without asking the driver to synchronize its current state.
        GlStateManager._glUseProgram(g.program);
        GlStateManager._glBindVertexArray(vao);
        return true;
    }

    /** DH binds the program for a pass: framebuffer, program, textures and the frame's uniforms. */
    public void bind(boolean transparent, int dhDepth, FrameState s) {
        Prog g = forPass(transparent);
        // Bind before the host attaches its element buffer. Core profiles
        // cannot remember an element buffer on vertex array zero.
        if (vao == 0) vao = GL30C.glGenVertexArrays();
        GlStateManager._glBindVertexArray(vao);
        current = g;
        offset.clear();
        opaque = !transparent;
        if (g == null) {
            return;
        }
        int f = fbo(g, dhDepth);
        currentFbo = f;
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, f);
        Pipeline.boundDraw = f;
        GlStateManager._viewport(0, 0, p.targets.width, p.targets.height);
        GlStateManager._glUseProgram(g.program);
        bindSamplers(g);
        s.renderStage = transparent ? 17 : 8; // the terrain stages (Iris has no DH stage of its own) [est]
        boundFrame = p.frame();
        boundTexGen = p.texGen;
        g.ps.upload(s, boundFrame);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer fb = stack.mallocFloat(16);
            if (g.locProj >= 0) {
                GL20C.glUniformMatrix4fv(g.locProj, false, s.dhProjection.get(fb));
            }
            if (g.locTexMat >= 0) {
                GL20C.glUniformMatrix4fv(g.locTexMat, false, new Matrix4f().get(fb));
            }
            if (g.locMv >= 0) {
                GL20C.glUniformMatrix4fv(g.locMv, false, s.modelView.get(fb));
            }
        }
        if (g.locFogStart >= 0) {
            GL20C.glUniform1f(g.locFogStart, s.fogStart);
        }
        if (g.locFogEnd >= 0) {
            GL20C.glUniform1f(g.locFogEnd, s.fogEnd);
        }
        if (g.locFogColor >= 0) {
            GL20C.glUniform4f(g.locFogColor, s.fogColor.x, s.fogColor.y, s.fogColor.z, 1f);
        }
        if (g.locColorMod >= 0) {
            GL20C.glUniform4f(g.locColorMod, 1f, 1f, 1f, 1f);
        }
        if (g.locBlocks >= 0) {
            GL20C.glUniform1fv(g.locBlocks, rip.antimatter.shaders.compat.OwnLand.blocks(p.ids));
        }
        if (g.locMicro >= 0) {
            GL20C.glUniform1f(g.locMicro, MICRO);
        }
        if (g.locHasOffset >= 0) {
            GL20C.glUniform1i(g.locHasOffset, offsetData ? 1 : 0);
        }
        Blending.restore(); // of the program before
        if (g.blendOff || !transparent && g.blend == null) {
            RenderSystem.disableBlend();
        } else {
            RenderSystem.enableBlend();
            if (g.blend != null) {
                RenderSystem.blendFuncSeparate(g.blend[0], g.blend[1], g.blend[2], g.blend[3]);
            } else {
                RenderSystem.blendFuncSeparate(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA, GL11C.GL_ONE, GL11C.GL_ONE_MINUS_SRC_ALPHA);
            }
        }
        if (g.rules != null) g.rules.apply();
        if (g.access != null) p.compute.bind(g.access);
        RenderSystem.colorMask(true, true, true, true);
    }

    /** The terrain vertex layout DH builds its buffers with (16 or 24 bytes per vertex). */
    public void format(int bytesPerVertex) {
        stride = bytesPerVertex;
        boolean o = bytesPerVertex >= 24;
        if (o != offsetData) {
            offsetData = o;
            Prog g = current;
            if (g != null && g.locHasOffset >= 0) {
                GL20C.glUniform1i(g.locHasOffset, o ? 1 : 0);
            }
        }
    }

    // DH visits empty mesh slots as well as real buffers. Defer the
    // translated matrix until a buffer needs it. Multiple buffers can
    // then share the uniform until the next offset or pass change.
    static final class PendingOffset {
        private final Matrix4f translated = new Matrix4f();
        private Matrix4f view;
        private float x, y, z;

        void set(Matrix4f modelView, float x, float y, float z) {
            view = modelView;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        void clear() {
            view = null;
        }

        Matrix4f take() {
            if (view == null) return null;
            translated.set(view).translate(x, y, z);
            clear();
            return translated;
        }
    }

    public void modelOffset(FrameState s, float x, float y, float z) {
        if (current != null && current.locMv >= 0) offset.set(s.modelView, x, y, z);
    }

    /** DH hands over one vertex buffer: its attributes at the locations the translated program reads. */
    public void vertexBuffer(int vbo) {
        if (current == null || currentFbo == 0) return;
        Matrix4f mv = offset.take();
        if (mv != null) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GL20C.glUniformMatrix4fv(current.locMv, false, mv.get(stack.mallocFloat(16)));
            }
        }
        // DH uses a greater test with reversed depth on some drivers.
        // Our targets clear to one and use the pack's conventional projection.
        // DH sets state after program bind, so wait for the first actual draw.
        GL11C.glDepthFunc(GL11C.GL_LEQUAL);
        if (opaque) GL11C.glDepthMask(true);
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, currentFbo);
        Pipeline.boundDraw = currentFbo;
        if (separateBinding) {
            if (layoutStride != stride) {
                GL43C.glVertexAttribIFormat(Translator.DH_POS, 4, GL11C.GL_UNSIGNED_SHORT, 0);
                GL43C.glVertexAttribFormat(Translator.DH_COLOR, 4, GL11C.GL_UNSIGNED_BYTE, true, 8);
                GL43C.glVertexAttribIFormat(Translator.DH_DATA, 4, GL11C.GL_UNSIGNED_BYTE, 12);
                GL43C.glVertexAttribIFormat(Translator.DH_OFFSET, 4, GL11C.GL_UNSIGNED_BYTE, 16);
                for (int i = Translator.DH_POS; i <= Translator.DH_OFFSET; i++) {
                    GL43C.glVertexAttribBinding(i, 0);
                    if (i == Translator.DH_OFFSET && !offsetData) GL20C.glDisableVertexAttribArray(i);
                    else GL20C.glEnableVertexAttribArray(i);
                }
                if (longer()) {
                    GL43C.glVertexAttribFormat(Translator.DH_UV, 2, GL11C.GL_UNSIGNED_SHORT, true, 20);
                    GL43C.glVertexAttribBinding(Translator.DH_UV, 0);
                    GL20C.glEnableVertexAttribArray(Translator.DH_UV);
                } else GL20C.glDisableVertexAttribArray(Translator.DH_UV);
                layoutStride = stride;
            }
            GL43C.glBindVertexBuffer(0, vbo, 0, stride);
        } else {
            legacyPointers(vbo);
        }
        submitted = true;
    }

    /** Antimatter's own corners of this size have a place in the picture of all blocks at their end. */
    private boolean longer() {
        return offsetData && rip.antimatter.shaders.compat.DistantHorizons.own();
    }

    private void legacyPointers(int vbo) {
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, vbo);
        GL20C.glEnableVertexAttribArray(Translator.DH_POS);
        GL30C.glVertexAttribIPointer(Translator.DH_POS, 4, GL11C.GL_UNSIGNED_SHORT, stride, 0L);
        GL20C.glEnableVertexAttribArray(Translator.DH_COLOR);
        GL20C.glVertexAttribPointer(Translator.DH_COLOR, 4, GL11C.GL_UNSIGNED_BYTE, true, stride, 8L);
        GL20C.glEnableVertexAttribArray(Translator.DH_DATA);
        GL30C.glVertexAttribIPointer(Translator.DH_DATA, 4, GL11C.GL_UNSIGNED_BYTE, stride, 12L);
        if (offsetData) {
            GL20C.glEnableVertexAttribArray(Translator.DH_OFFSET);
            GL30C.glVertexAttribIPointer(Translator.DH_OFFSET, 4, GL11C.GL_UNSIGNED_BYTE, stride, 16L);
        } else {
            GL20C.glDisableVertexAttribArray(Translator.DH_OFFSET);
            GL30C.glVertexAttribI4ui(Translator.DH_OFFSET, 0, 0, 0, 0);
        }
        if (longer()) {
            GL20C.glEnableVertexAttribArray(Translator.DH_UV);
            GL20C.glVertexAttribPointer(Translator.DH_UV, 2, GL11C.GL_UNSIGNED_SHORT, true, stride, 20L);
        } else GL20C.glDisableVertexAttribArray(Translator.DH_UV);
    }

    /** DH is done with the program for this pass. */
    public void unbind() {
        if (land != null && submitted && current == terrain && opaque) land.capture(p, terrain.fboDepth);
        if (!confirmed && opaque && submitted && current == terrain) {
            confirmed = true;
            Log.info("Distant Horizons: first direct terrain pass complete, "
                    + p.targets.width + "x" + p.targets.height + ", stride " + stride);
        }
        submitted = false;
        offset.clear();
        Blending.restore();
        current = null;
        currentFbo = 0;
        GlStateManager._glBindVertexArray(0);
        com.mojang.blaze3d.vertex.BufferUploader.invalidate();
    }

    /** The frame's first use: DH's depth cleared (DH's own clear is cancelled: its targets are the pack's buffers). */
    public void clearDepth(int dhDepth, int frame) {
        if (frameDone == frame || dhDepth == 0) {
            return;
        }
        frameDone = frame;
        renewed();
        if (clearFbo == 0) {
            clearFbo = GlStateManager.glGenFramebuffers();
        }
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, clearFbo);
        if (clearFboDepth != dhDepth) {
            attachDepth(GL30C.GL_FRAMEBUFFER, dhDepth);
            clearFboDepth = dhDepth;
        }
        GL11C.glDrawBuffer(GL11C.GL_NONE);
        RenderSystem.depthMask(true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, stack.floats(1f));
        }
        Pipeline.boundDraw = clearFbo;
    }

    /** dhDepthTex1: DH's depth copied before its translucent pass (once a frame). */
    public void copyDepth1(int dhDepth, int frame) {
        if (copiedFrame == frame || dhDepth == 0) {
            return;
        }
        copiedFrame = frame;
        ensureDepth1(dhDepth);
        if (copyRead == 0) {
            copyRead = GlStateManager.glGenFramebuffers();
            copyDraw = GlStateManager.glGenFramebuffers();
        }
        int prevDraw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, copyRead);
        attachDepth(GL30C.GL_READ_FRAMEBUFFER, dhDepth);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, copyDraw);
        attachDepth(GL30C.GL_DRAW_FRAMEBUFFER, depth1);
        GL30C.glBlitFramebuffer(0, 0, depth1W, depth1H, 0, 0, depth1W, depth1H, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, prevDraw);
        Pipeline.boundDraw = prevDraw;
    }

    /** dhDepthTex1 for samplers: the copy, or 0 before DH drew. */
    public int depth1() {
        return depth1;
    }

    private void ensureDepth1(int dhDepth) {
        int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, dhDepth);
        int w = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH);
        int h = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT);
        int fmt = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_INTERNAL_FORMAT);
        if (depth1 != 0 && w == depth1W && h == depth1H && fmt == depth1Fmt) {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
            return;
        }
        if (depth1 != 0) {
            GlStateManager._deleteTexture(depth1);
        }
        depth1 = GlStateManager._genTexture();
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, depth1);
        boolean ds = fmt == GL30C.GL_DEPTH24_STENCIL8 || fmt == GL30C.GL_DEPTH32F_STENCIL8;
        int format = ds ? GL30C.GL_DEPTH_STENCIL : GL11C.GL_DEPTH_COMPONENT;
        int type = fmt == GL30C.GL_DEPTH32F_STENCIL8 ? GL30C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV : ds ? GL30C.GL_UNSIGNED_INT_24_8
                : fmt == GL30C.GL_DEPTH_COMPONENT32F ? GL11C.GL_FLOAT : GL11C.GL_UNSIGNED_INT;
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, fmt, w, h, 0, format, type, (java.nio.ByteBuffer) null);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL14C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL14C.GL_CLAMP_TO_EDGE);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
        depth1W = w;
        depth1H = h;
        depth1Fmt = fmt;
        Log.info("Distant Horizons: depth " + w + "x" + h + " format 0x" + Integer.toHexString(fmt) + ", dhDepthTex1 made to match");
    }

    /** DH's depth texture and whether its format holds stencil (looked up once per texture). */
    private int stencilTex = -1;
    private boolean stencilOf;

    private void attachDepth(int target, int tex) {
        if (tex != stencilTex) {
            stencilTex = tex;
            int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, tex);
            int fmt = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_INTERNAL_FORMAT);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
            stencilOf = fmt == GL30C.GL_DEPTH24_STENCIL8 || fmt == GL30C.GL_DEPTH32F_STENCIL8;
        }
        if (stencilOf && tex != depth1 || tex == depth1 && (depth1Fmt == GL30C.GL_DEPTH24_STENCIL8 || depth1Fmt == GL30C.GL_DEPTH32F_STENCIL8)) {
            GL30C.glFramebufferTexture2D(target, GL30C.GL_DEPTH_STENCIL_ATTACHMENT, GL11C.GL_TEXTURE_2D, tex, 0);
        } else {
            GL30C.glFramebufferTexture2D(target, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, tex, 0);
        }
    }

    private int allocated = -1;

    /**
     * After K off and on, or in a window of another size, the pack's pictures are new ones, and the driver may give them the numbers of the old
     * ones. A framebuffer keeps a deleted picture alive: known by its number alone, it went on drawing the land where nobody looks, and
     * the pack saw land by its depth without a colour (white).
     */
    private void renewed() {
        if (allocated == p.allocGen) return;
        allocated = p.allocGen;
        if (terrain != null) terrain.forget();
        if (water != null) water.forget();
        clearFboDepth = scratchDepth = scratchColor = stencilTex = -1;
    }

    private int fbo(Prog g, int dhDepth) {
        renewed();
        long key = 0;
        for (int k = 0; k < g.drawBuffers.length; k++) {
            int b = g.drawBuffers[k];
            Targets.Buffer buf = b >= 0 && b < 16 ? p.targets.buffers[b] : null;
            key = key * 31 + (buf == null ? 0 : buf.main());
        }
        if (g.fboDepth != dhDepth || g.fbos.size() > 16) {
            g.forget(); // DH made a new depth texture
            g.fboDepth = dhDepth;
        }
        int cached = g.fbos.get(key);
        if (cached != 0) {
            return cached;
        }
        int id = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, id);
        for (int k = 0; k < g.drawBuffers.length; k++) {
            int b = g.drawBuffers[k];
            Targets.Buffer buf = b >= 0 && b < 16 ? p.targets.buffers[b] : null;
            int tex = buf == null ? p.targets.buffers[p.colorBuffer].main() : buf.main();
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0 + k, GL11C.GL_TEXTURE_2D, tex, 0);
        }
        if (dhDepth != 0) {
            attachDepth(GL30C.GL_FRAMEBUFFER, dhDepth);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer db = stack.mallocInt(g.drawBuffers.length);
            for (int k = 0; k < g.drawBuffers.length; k++) {
                db.put(GL30C.GL_COLOR_ATTACHMENT0 + k);
            }
            db.flip();
            GL20C.glDrawBuffers(db);
        }
        int status = GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            Log.warn("Distant Horizons: framebuffer for " + g.name + " incomplete 0x" + Integer.toHexString(status));
        }
        g.fbos.put(key, id);
        return id;
    }

    /** The game's light map. It is only set as a shader's third texture while the game draws land of its own; packs that light with it would get black. */
    private static int lightMap() {
        int id = RenderSystem.getShaderTexture(2);
        if (id != 0) return id;
        var light = net.minecraft.client.Minecraft.getInstance().gameRenderer.lightTexture();
        light.turnOnLightLayer();
        id = RenderSystem.getShaderTexture(2);
        light.turnOffLightLayer();
        return id;
    }

    private void bindSamplers(Prog g) {
        int active = GlStateManager._getActiveTexture(), light = g.locS2 >= 0 ? lightMap() : 0; // first: it binds the texture where the game is
        if (g.texGen != p.texGen) {
            for (int k = 0; k < g.samplerNames.length; k++) {
                g.textures[k] = p.texture(g.samplerNames[k], g.samplerGlsl[k], 0);
            }
            g.texGen = p.texGen;
        }
        for (int k = 0; k < g.samplerNames.length; k++) {
            Pipeline.bind(g.units[k], g.textures[k]);
            p.shadow.compare(g.units[k], g.textures[k], g.samplerShadow[k]);
        }
        // DH's vertices have no texture: the albedo and overlay read white, the light map is vanilla's
        if (g.locS0 >= 0) {
            Pipeline.bind(0, p.white());
        }
        if (g.locS1 >= 0) {
            Pipeline.bind(1, p.white());
        }
        if (g.locS2 >= 0) {
            Pipeline.bind(2, light);
        }
        GlStateManager._activeTexture(active);
        if (!g.ps.unitsSet) {
            g.ps.unitsSet = true;
            for (int k = 0; k < g.samplerNames.length; k++) {
                int loc = GL20C.glGetUniformLocation(g.program, g.samplerNames[k]);
                if (loc >= 0) {
                    GL20C.glUniform1i(loc, g.units[k]);
                }
            }
            if (g.locS0 >= 0) {
                GL20C.glUniform1i(g.locS0, 0);
            }
            if (g.locS1 >= 0) {
                GL20C.glUniform1i(g.locS1, 1);
            }
            if (g.locS2 >= 0) {
                GL20C.glUniform1i(g.locS2, 2);
            }
        }
    }

    void close() {
        if (land != null) land.close();
        for (Prog g : new Prog[]{terrain, water}) {
            if (g == null) {
                continue;
            }
            for (int f : g.fbos.values()) {
                GlStateManager._glDeleteFramebuffers(f);
            }
            GL20C.glDeleteProgram(g.program);
        }
        if (depth1 != 0) {
            GlStateManager._deleteTexture(depth1);
        }
        for (int f : new int[]{copyRead, copyDraw, clearFbo, scratchFbo}) {
            if (f != 0) {
                GlStateManager._glDeleteFramebuffers(f);
            }
        }
        if (vao != 0) {
            GL30C.glDeleteVertexArrays(vao);
        }
    }

    static Set<String> roles() {
        return Set.of("dh_terrain", "dh_water");
    }
}

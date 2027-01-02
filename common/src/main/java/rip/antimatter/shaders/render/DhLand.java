package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.Log;
import rip.antimatter.shaders.uniform.FrameState;
import org.joml.Matrix4f;
import org.lwjgl.opengl.*;

/** Retain only opaque LOD pixels. The pack's sky and water remain live. */
final class DhLand {
    private static final String VS = """
            #version 330 core
            void main() {
                vec2 p = vec2((gl_VertexID<<1)&2, gl_VertexID&2);
                gl_Position = vec4(2.0*p-1.0,0.0,1.0);
            }
            """;
    private static final String FS = """
            #version 330 core
            uniform sampler2D land;
            uniform sampler2D landDepth;
            layout(location=0) out vec4 color;
            void main() {
                ivec2 pixel = ivec2(gl_FragCoord.xy);
                float z = texelFetch(landDepth,pixel,0).r;
                if(z >= 1.0) discard;
                gl_FragDepth = z;
                color = texelFetch(land,pixel,0);
            }
            """;
    private int color, program, vao, width, height, generation, depth, frame = -1;
    private final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
    private double x, y, z;
    private long start;
    private int time, distance;
    private boolean failed, reported;

    // Inspect the linked program. Packs include inactive voxelization code
    // that contains image writes even when their DH stages only read textures.
    static boolean readOnly(int storage, int atomics, int type) {
        return storage == 0 && atomics == 0 && (type < GL42C.GL_IMAGE_1D || type > GL42C.GL_UNSIGNED_INT_IMAGE_2D_MULTISAMPLE_ARRAY);
    }

    static boolean supported(Pipeline p, DhTerrain.Prog g, boolean geometry) {
        var caps = GL.getCapabilities();
        if (Boolean.getBoolean("antimatter_shaders.fullDistantTerrain")
                || !(caps.OpenGL45 || caps.GL_ARB_direct_state_access)
                || !(caps.OpenGL43 || caps.GL_ARB_copy_image) || !caps.OpenGL33
                || !(caps.OpenGL43 || caps.GL_ARB_program_interface_query) || geometry
                || g.drawBuffers.length != 1 || g.drawBuffers[0] != 0
                || p.targets.buffers[0] == null || p.targets.buffers[0].integer
                || !p.targets.buffers[0].clear) return false;
        int storage = caps.OpenGL43 || caps.GL_ARB_shader_storage_buffer_object
                ? GL43C.glGetProgramInterfacei(g.program, GL43C.GL_SHADER_STORAGE_BLOCK, GL43C.GL_ACTIVE_RESOURCES) : 0;
        int atomics = caps.OpenGL42 || caps.GL_ARB_shader_atomic_counters
                ? GL43C.glGetProgramInterfacei(g.program, GL42C.GL_ATOMIC_COUNTER_BUFFER, GL43C.GL_ACTIVE_RESOURCES) : 0;
        if (storage != 0 || atomics != 0) return false;
        for (int[] binding : rip.antimatter.shaders.uniform.Uniforms.active(g.program).values()) {
            if (!readOnly(storage, atomics, binding[1])) return false;
        }
        for (String sampler : g.samplerNames) {
            switch (sampler) {
                case "noisetex", rip.antimatter.shaders.glsl.LandSkins.SAMPLER, rip.antimatter.shaders.glsl.LandSkins.ATLAS, "shadowcolor0", "shadowcolor1", "shadowtex0", "shadowtex1" -> {}
                default -> { return false; }
            }
        }
        return true;
    }

    // For a rotation, the squared change across three basis vectors is twice
    // the squared maximum change of a unit ray. Include the perspective
    // magnification at a screen corner and keep a margin below half a pixel.
    static boolean still(Matrix4f a, Matrix4f b, Matrix4f projection, int height,
                         float near, double dx, double dy, double dz) {
        if (a.m30() != b.m30() || a.m31() != b.m31() || a.m32() != b.m32()) return false;
        float x = projection.m00(), y = projection.m11();
        if (!(x > 0 && y > 0 && height > 0)) return false;
        float delta = sq(a.m00() - b.m00()) + sq(a.m10() - b.m10()) + sq(a.m20() - b.m20())
                + sq(a.m01() - b.m01()) + sq(a.m11() - b.m11()) + sq(a.m21() - b.m21())
                + sq(a.m02() - b.m02()) + sq(a.m12() - b.m12()) + sq(a.m22() - b.m22());
        float scale = 0.5f * height * y * (1f + 1f / sq(x) + 1f / sq(y));
        float budget = 0.48f;
        if (dx != 0 || dy != 0 || dz != 0) {
            // Project the full translation from the capture to the current
            // camera. The nearest possible DH depth gives the largest parallax.
            if (!(near >= 32 && dx * dx + dy * dy + dz * dz <= 0.06 * 0.06)) return false;
            double vx = Math.abs(a.m00() * dx + a.m10() * dy + a.m20() * dz);
            double vy = Math.abs(a.m01() * dx + a.m11() * dy + a.m21() * dz);
            double vz = Math.abs(a.m02() * dx + a.m12() * dy + a.m22() * dz);
            double ux = vx + vz / x;
            double uy = vy + vz / y;
            budget -= (float) (0.5 * height * y * Math.sqrt(ux * ux + uy * uy) / (near - vz));
        }
        return budget > 0 && delta * sq(scale) < 2f * sq(budget);
    }

    private static float sq(float a) { return a * a; }

    // Allow one tick at most. Movement is always checked against the original capture.
    static boolean fresh(int frames, long elapsed, int ticks) {
        return frames > 0 && frames < 11 && elapsed >= 0 && elapsed < 50_000_000L && ticks >= 0 && ticks <= 1;
    }

    private boolean eligible(Pipeline p) {
        FrameState s = p.state;
        return !failed && !p.joins() && s.eyeInWater == 0 && !s.heavyFog && s.nightVision == 0
                && s.darkness == 0 && s.blindness == 0 && s.rain == 0 && s.thunder == 0
                && s.dhRenderDistance > 0 && p.targets.width > 0 && p.targets.height > 0
                && p.targets.width * (long) p.targets.height <= 4_200_000;
    }

    void invalidate() { frame = -1; }

    void capture(Pipeline p, int depthId) {
        FrameState s = p.state;
        invalidate();
        if (!eligible(p) || depthId == 0 || !still(s.modelView, s.prevModelView, s.dhProjection, p.targets.height,
                s.dhNear, s.camX - s.prevCamX, s.camY - s.prevCamY, s.camZ - s.prevCamZ)) return;
        if (color == 0 || generation != p.allocGen || width != p.targets.width || height != p.targets.height) {
            try {
                allocate(p);
            } catch (RuntimeException | LinkageError e) {
                failed = true;
                Log.warn("Drawing full distant terrain. " + e.getMessage());
                return;
            }
        }
        GL43C.glCopyImageSubData(p.targets.buffers[0].main(), GL11C.GL_TEXTURE_2D, 0, 0, 0, 0,
                color, GL11C.GL_TEXTURE_2D, 0, 0, 0, 0, width, height, 1);
        depth = depthId;
        frame = s.frameCounter;
        start = System.nanoTime();
        distance = s.dhRenderDistance;
        time = s.worldTime;
        x = s.camX;
        y = s.camY;
        z = s.camZ;
        view.set(s.modelView);
        projection.set(s.dhProjection);
    }

    private void allocate(Pipeline p) {
        if (color != 0) GlStateManager._deleteTexture(color);
        generation = p.allocGen;
        width = p.targets.width;
        height = p.targets.height;
        color = GL45C.glCreateTextures(GL11C.GL_TEXTURE_2D);
        GL45C.glTextureStorage2D(color, 1, p.targets.buffers[0].internal, width, height);
        if (GL45C.glGetTextureLevelParameteri(color, 0, GL11C.GL_TEXTURE_WIDTH) != width) {
            throw new IllegalStateException("No distant color storage");
        }
        if (program != 0) return;
        vao = GL30C.glGenVertexArrays();
        program = Pipeline.link("am_distant_land", VS, null, FS);
        int previous = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        GL20C.glUseProgram(program);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "land"), 0);
        GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "landDepth"), 1);
        GL20C.glUseProgram(previous);
    }

    boolean ready(Pipeline p, int depthId) {
        FrameState s = p.state;
        return frame >= 0 && depth == depthId && generation == p.allocGen && distance == s.dhRenderDistance
                && width == p.targets.width && height == p.targets.height
                && s.dhProjection.equals(projection) && eligible(p)
                && still(s.modelView, view, projection, height, s.dhNear, s.camX - x, s.camY - y, s.camZ - z)
                && fresh(s.frameCounter - frame, System.nanoTime() - start, s.worldTime - time);
    }

    boolean replay(int depthTexture) {
        if (GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST) || GL11C.glIsEnabled(GL11C.GL_STENCIL_TEST)) return false;
        int prior = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        int array = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        boolean blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        boolean cull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        boolean depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        boolean mask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        int func = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        int active = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        int t0 = swap(0, color);
        int t1 = swap(1, depthTexture);
        GL20C.glUseProgram(program);
        GL30C.glBindVertexArray(vao);
        GL11C.glDisable(GL11C.GL_BLEND);
        GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthFunc(GL11C.GL_ALWAYS);
        GL11C.glDepthMask(true);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        GL11C.glDepthMask(mask);
        GL11C.glDepthFunc(func);
        if (!depthTest) GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        if (cull) GL11C.glEnable(GL11C.GL_CULL_FACE);
        if (blend) GL11C.glEnable(GL11C.GL_BLEND);
        GL20C.glUseProgram(prior);
        GL30C.glBindVertexArray(array);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, t1);
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, t0);
        GL13C.glActiveTexture(active);
        if (!reported) {
            reported = true;
            Log.info("Distant Horizons: first subpixel opaque terrain reuse");
        }
        return true;
    }

    private static int swap(int unit, int id) {
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        int previous = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
        return previous;
    }

    void close() {
        if (color != 0) GlStateManager._deleteTexture(color);
        if (program != 0) GL20C.glDeleteProgram(program);
        if (vao != 0) GL30C.glDeleteVertexArrays(vao);
    }
}

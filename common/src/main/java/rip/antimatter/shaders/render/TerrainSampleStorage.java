package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.*;

/** A single set of buffers matching the known opaque program. Render thread only. */
final class TerrainSampleStorage {
    private static final String VERTEX = """
            #version 330 core
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(2.0*p-1.0, 0.0, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 330 core
            uniform sampler2D sample0, sample1, sample2, sample3;
            layout(location=0) out vec4 color;
            layout(location=1) out vec4 material;
            layout(location=2) out vec4 normal;
            void main() {
                ivec2 pos = ivec2(gl_FragCoord.xy);
                float z = texelFetch(sample3, pos, 0).r;
                if (z >= 1.0) discard;
                gl_FragDepth = z;
                color = texelFetch(sample0, pos, 0);
                material = texelFetch(sample1, pos, 0);
                normal = texelFetch(sample2, pos, 0);
            }
            """;
    private static final int TEX = GL11C.GL_TEXTURE_2D;
    private final int[] source = new int[4], saved = new int[4], formats = new int[4];
    private final int[] textures = new int[4], samplers = new int[4];
    private int width, height, program, vao, depthId;

    void capture(Targets targets, int depth) {
        source[0] = targets.buffers[0].main();
        source[1] = targets.buffers[6].main();
        source[2] = targets.buffers[5].main();
        source[3] = depth;
        if (width != targets.width || height != targets.height || depthId != depth) {
            allocate(targets.width, targets.height);
        }
        for (int i = 0; i < 4; i++) {
            GL43C.glCopyImageSubData(source[i], TEX, 0, 0, 0, 0, saved[i], TEX, 0, 0, 0, 0, width, height, 1);
        }
    }

    private void allocate(int w, int h) {
        releaseTextures();
        for (int i = 0; i < 4; i++) {
            if (source[i] == 0 || parameter(source[i], GL11C.GL_TEXTURE_WIDTH) != w
                    || parameter(source[i], GL11C.GL_TEXTURE_HEIGHT) != h) {
                throw new IllegalStateException("Unexpected terrain buffer dimensions");
            }
            formats[i] = parameter(source[i], GL11C.GL_TEXTURE_INTERNAL_FORMAT);
        }
        int fmt = formats[3];
        if (fmt != GL11C.GL_DEPTH_COMPONENT && fmt != GL14C.GL_DEPTH_COMPONENT24
                && fmt != GL14C.GL_DEPTH_COMPONENT32 && fmt != GL30C.GL_DEPTH_COMPONENT32F) {
            throw new IllegalStateException("Unsupported terrain depth format");
        }
        for (int i = 0; i < 4; i++) {
            int id = saved[i] = GL45C.glCreateTextures(TEX);
            if (i == 3) {
                // Some drivers report the unsized depth format. Match it using
                // the same allocation path as the game's main depth texture.
                int previous = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
                GL11C.glBindTexture(TEX, id);
                GL11C.glTexImage2D(TEX, 0, fmt, w, h, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, 0L);
                GL11C.glBindTexture(TEX, previous);
            } else {
                GL45C.glTextureStorage2D(id, 1, formats[i], w, h);
            }
            GL45C.glTextureParameteri(id, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL45C.glTextureParameteri(id, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            if (parameter(id, GL11C.GL_TEXTURE_WIDTH) != w
                    || parameter(id, GL11C.GL_TEXTURE_INTERNAL_FORMAT) != formats[i]) {
                throw new IllegalStateException("Could not match terrain storage");
            }
        }
        if (program == 0) {
            vao = GL30C.glGenVertexArrays();
            program = Pipeline.link("am_terrain_sample", VERTEX, null, FRAGMENT);
            int current = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
            GL20C.glUseProgram(program);
            for (int i = 0; i < 4; i++) {
                GL20C.glUniform1i(GL20C.glGetUniformLocation(program, "sample" + i), i);
            }
            GL20C.glUseProgram(current);
        }
        width = w;
        height = h;
        depthId = source[3];
    }

    private static int parameter(int id, int name) {
        return GL45C.glGetTextureLevelParameteri(id, 0, name);
    }

    boolean restore() {
        if (GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST) || GL11C.glIsEnabled(GL11C.GL_STENCIL_TEST)
                || !GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST) || !GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK)
                || GL11C.glIsEnabled(GL11C.GL_BLEND)) return false;
        int prior = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        int array = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        int active = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        int func = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        boolean cull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        for (int i = 0; i < 4; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            textures[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            samplers[i] = GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
            if (samplers[i] != 0) GL33C.glBindSampler(i, 0);
            GL11C.glBindTexture(TEX, saved[i]);
        }
        GL20C.glUseProgram(program);
        GL30C.glBindVertexArray(vao);
        if (cull) GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glDepthFunc(GL11C.GL_LEQUAL);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
        GL11C.glDepthFunc(func);
        if (cull) GL11C.glEnable(GL11C.GL_CULL_FACE);
        GL20C.glUseProgram(prior);
        GL30C.glBindVertexArray(array);
        for (int i = 0; i < 4; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            GL11C.glBindTexture(TEX, textures[i]);
            if (samplers[i] != 0) GL33C.glBindSampler(i, samplers[i]);
        }
        GL13C.glActiveTexture(active);
        return true;
    }

    private void releaseTextures() {
        for (int i = 0; i < 4; i++) {
            if (saved[i] != 0) GlStateManager._deleteTexture(saved[i]);
            saved[i] = 0;
        }
        width = height = depthId = 0;
    }

    void close() {
        releaseTextures();
        if (program != 0) GL20C.glDeleteProgram(program);
        if (vao != 0) GL30C.glDeleteVertexArrays(vao);
        program = vao = 0;
    }
}

package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import rip.antimatter.shaders.Log;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

/**
 * Debug: -Dantimatter_shaders.drawProbe=F logs the GL state every pack draw of frame F sees after the add-on applied it
 * (program, framebuffer, textures on units 0 to 7 with their sizes, every sampler and float uniform value). Off: one
 * static read per draw.
 */
final class DrawProbe {
    static final int FRAME = Integer.getInteger("antimatter_shaders.drawProbe", -1);

    private DrawProbe() {
    }

    static void probe(int frame, PackInstance inst) {
        if (frame != FRAME) {
            return;
        }
        StringBuilder b = new StringBuilder(512);
        int prog = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        b.append("probe ").append(inst.role >= 0 ? Roles.ALL[inst.role].name() : "?").append(" '").append(inst.getName())
                .append("' prog ").append(inst.getId()).append(" bound ").append(prog)
                .append(" fbo ").append(GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING))
                .append(" phase ").append(Draw.phase).append(" tag ").append(Draw.current())
                .append(" alpha ").append(inst.nextAlpha)
                .append(" rsTex ").append(RenderSystem.getShaderTexture(0)).append('/').append(RenderSystem.getShaderTexture(1))
                .append('/').append(RenderSystem.getShaderTexture(2))
                .append(" blend ").append(GL11C.glIsEnabled(GL11C.GL_BLEND));
        int active = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        b.append(" units");
        for (int u = 0; u < 8; u++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + u);
            int t = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
            b.append(' ').append(u).append(':').append(t);
            if (t != 0) {
                b.append('(').append(GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_WIDTH)).append('x')
                        .append(GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_HEIGHT)).append(')');
            }
        }
        GL13C.glActiveTexture(active);
        b.append(" | ");
        if (prog != 0) {
            int n = GL20C.glGetProgrami(prog, GL20C.GL_ACTIVE_UNIFORMS);
            try (MemoryStack st = MemoryStack.stackPush()) {
                IntBuffer size = st.mallocInt(1);
                IntBuffer type = st.mallocInt(1);
                FloatBuffer f = st.mallocFloat(16);
                IntBuffer iv = st.mallocInt(16);
                for (int i = 0; i < n; i++) {
                    String name = GL20C.glGetActiveUniform(prog, i, size, type);
                    int loc = GL20C.glGetUniformLocation(prog, name);
                    if (loc < 0) {
                        continue;
                    }
                    int ty = type.get(0);
                    boolean sampler = ty >= 0x8B5D && ty <= 0x8B64 || ty >= 0x8DC1 && ty <= 0x8DD8;
                    if (sampler || ty == GL11C.GL_INT) {
                        GL20C.glGetUniformiv(prog, loc, iv);
                        b.append(name).append('=').append(iv.get(0)).append(' ');
                    } else if (ty == GL11C.GL_FLOAT) {
                        GL20C.glGetUniformfv(prog, loc, f);
                        b.append(name).append('=').append(f.get(0)).append(' ');
                    } else if (ty == GL20C.GL_FLOAT_MAT4) {
                        GL20C.glGetUniformfv(prog, loc, f);
                        b.append(name).append("=[");
                        for (int k = 0; k < 16; k++) {
                            b.append(k > 0 ? "," : "").append(Math.round(f.get(k) * 1000f) / 1000f);
                        }
                        b.append("] ");
                    } else if (ty == GL20C.GL_FLOAT_VEC4 || ty == GL20C.GL_FLOAT_VEC3 || ty == GL20C.GL_FLOAT_VEC2) {
                        GL20C.glGetUniformfv(prog, loc, f);
                        int c = ty == GL20C.GL_FLOAT_VEC4 ? 4 : ty == GL20C.GL_FLOAT_VEC3 ? 3 : 2;
                        b.append(name).append("=(");
                        for (int k = 0; k < c; k++) {
                            b.append(k > 0 ? "," : "").append(Math.round(f.get(k) * 1000f) / 1000f);
                        }
                        b.append(") ");
                    }
                }
            }
        }
        if (prog != 0) {
            // the program's attributes and the bound vertex array's arrays at their locations
            b.append(" attribs");
            int na = GL20C.glGetProgrami(prog, GL20C.GL_ACTIVE_ATTRIBUTES);
            try (MemoryStack st = MemoryStack.stackPush()) {
                IntBuffer size = st.mallocInt(1);
                IntBuffer type = st.mallocInt(1);
                for (int i = 0; i < na; i++) {
                    String name = GL20C.glGetActiveAttrib(prog, i, size, type);
                    int loc = GL20C.glGetAttribLocation(prog, name);
                    b.append(' ').append(name).append('@').append(loc);
                    if (loc >= 0) {
                        b.append(GL20C.glGetVertexAttribi(loc, GL20C.GL_VERTEX_ATTRIB_ARRAY_ENABLED) != 0 ? "+" : "-")
                                .append(GL20C.glGetVertexAttribi(loc, GL20C.GL_VERTEX_ATTRIB_ARRAY_SIZE)).append('/')
                                .append(Integer.toHexString(GL20C.glGetVertexAttribi(loc, GL20C.GL_VERTEX_ATTRIB_ARRAY_TYPE)));
                    }
                }
            }
            b.append(" vao ").append(GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING)).append(' ');
        }
        b.append("format ").append(inst.getVertexFormat()).append(' ');
        b.append("err ").append(GL11C.glGetError());
        Log.info(b.toString());
    }
}

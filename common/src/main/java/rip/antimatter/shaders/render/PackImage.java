package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.pack.PackInfo;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.system.MemoryStack;

/** One of a pack's own images ({@code image.NAME} of shaders.properties): programs load and store it, and read it with a sampler. Render thread. */
final class PackImage {
    final PackInfo.Image about;
    /** 1, 2 or 3. */
    final int dimensions;
    private final int target;
    /** What it is made of, also for image units. */
    final int internal;
    private final boolean whole;
    int texture;
    private int clearer;

    PackImage(PackInfo.Image about) {
        this.about = about;
        dimensions = about.z > 0 ? 3 : about.y > 0 ? 2 : 1;
        target = dimensions == 3 ? GL12C.GL_TEXTURE_3D : dimensions == 2 ? GL11C.GL_TEXTURE_2D : GL11C.GL_TEXTURE_1D;
        int[] f = Targets.storable(Targets.format(about.internal));
        internal = f[0];
        whole = f[3] == 1;
    }

    /** "", "1D" or "3D", as {@link RawTexture#kind} says it for a sampler. */
    String kind() {
        return dimensions == 2 ? "" : dimensions + "D";
    }

    /** Made anew, empty. {@code w}, {@code h}: the world's size, for images that go with it. */
    void make(int w, int h) {
        close();
        int x = size(about.x * (about.relative ? w : 1)), y = dimensions > 1 ? size(about.y * (about.relative ? h : 1)) : 1, z = dimensions > 2 ? size(about.z) : 1;
        int id = GL11C.glGenTextures(), before = GL11C.glGetInteger(binding());
        GL11C.glBindTexture(target, id);
        switch (dimensions) {
            case 1 -> GL42C.glTexStorage1D(target, 1, internal, x);
            case 2 -> GL42C.glTexStorage2D(target, 1, internal, x, y);
            default -> GL42C.glTexStorage3D(target, 1, internal, x, y, z);
        }
        int filter = whole ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        for (int wrap : new int[]{GL11C.GL_TEXTURE_WRAP_S, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_TEXTURE_WRAP_R}) GL11C.glTexParameteri(target, wrap, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glBindTexture(target, before);
        texture = id;
        if (dimensions != 2) RawTexture.remember(id, target);
        clear();
    }

    private static int size(float v) {
        return Math.max(1, Math.round(v));
    }

    private int binding() {
        return dimensions == 3 ? GL12C.GL_TEXTURE_BINDING_3D : dimensions == 2 ? GL11C.GL_TEXTURE_BINDING_2D : GL11C.GL_TEXTURE_BINDING_1D;
    }

    /** Every texel 0. */
    void clear() {
        var caps = GL.getCapabilities();
        if (caps.OpenGL44 || caps.GL_ARB_clear_texture) {
            GL44C.glClearTexImage(texture, 0, whole ? GL30C.GL_RGBA_INTEGER : GL11C.GL_RGBA, whole ? GL11C.GL_INT : GL11C.GL_FLOAT, (java.nio.ByteBuffer) null);
            return;
        }
        int bound = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (clearer == 0) {
                clearer = GL30C.glGenFramebuffers();
                GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, clearer);
                GL32C.glFramebufferTexture(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, texture, 0); // all of its layers
            }
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, clearer);
            if (whole) GL30C.glClearBufferiv(GL11C.GL_COLOR, 0, stack.ints(0, 0, 0, 0));
            else GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, stack.floats(0, 0, 0, 0));
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, bound);
        }
    }

    void close() {
        if (clearer != 0) GL30C.glDeleteFramebuffers(clearer);
        clearer = 0;
        if (texture == 0) return;
        RawTexture.forget(texture);
        if (dimensions == 2) GlStateManager._deleteTexture(texture);
        else GL11C.glDeleteTextures(texture);
        texture = 0;
    }
}

package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.pack.BlackWatch;
import rip.antimatter.shaders.pack.FastRendering;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * The points {@link BlackWatch} looks at. The pictures of one look are only copied, one below the other into a small texture; after the last one they are asked for
 * together and read some frames later. Every question about something the graphics card has made lets this thread wait until the driver has done all that was asked
 * before, however small the answer is: once a picture that was a fifth of its time. Render thread.
 */
final class BlackProbe {
    private static final int W = BlackWatch.WIDE, H = BlackWatch.HIGH, ALL = H * BlackWatch.LOOK, BYTES = W * ALL * 4;
    /** Pictures after which the answer is expected; the fence is not asked before. */
    private static final int LATER = 6;
    private final BlackWatch watch = new BlackWatch();
    private int texture, fbo, pbo, taken, since;
    private long fence;
    /** The memory of the buffer, always there to be read; null where the driver cannot do that. */
    private ByteBuffer mapped;

    /** {@code from}: the framebuffer with the finished picture, bound for nothing afterwards that the caller does not bind itself. */
    void look(int from, int w, int h) {
        if (fence != 0) {
            if (++since > LATER) answer();
            return;
        }
        if (taken == 0 && !watch.due(System.nanoTime())) return;
        if (fbo == 0) make();
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, from);
        GlStateManager._glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
        GL30C.glBlitFramebuffer(0, 0, w, h, 0, taken * H, W, taken * H + H, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_NEAREST);
        if (++taken < BlackWatch.LOOK) return;
        taken = since = 0;
        GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fbo);
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, pbo);
        GL11C.glReadPixels(0, 0, W, ALL, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, 0L);
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
        fence = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    private void answer() {
        int state = GL32C.glClientWaitSync(fence, 0, 0);
        if (state != GL32C.GL_ALREADY_SIGNALED && state != GL32C.GL_CONDITION_SATISFIED) return;
        GL32C.glDeleteSync(fence);
        fence = 0;
        ByteBuffer b = mapped;
        if (b == null) {
            b = MemoryUtil.memAlloc(BYTES);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, pbo);
            GL15C.glGetBufferSubData(GL21C.GL_PIXEL_PACK_BUFFER, 0, b);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
        }
        boolean black = watch.look(b, System.nanoTime());
        if (mapped == null) MemoryUtil.memFree(b);
        if (black) FastRendering.turnsBlack();
    }

    private void make() {
        texture = GlStateManager._genTexture();
        GlStateManager._bindTexture(texture);
        GlStateManager._texParameter(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, W, ALL, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GlStateManager._bindTexture(0);
        fbo = GlStateManager.glGenFramebuffers();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GlStateManager._glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, texture, 0);
        pbo = GL15C.glGenBuffers();
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, pbo);
        var c = GL.getCapabilities();
        if (c.OpenGL44 || c.GL_ARB_buffer_storage) {
            int how = GL30C.GL_MAP_READ_BIT | GL44C.GL_MAP_PERSISTENT_BIT | GL44C.GL_MAP_COHERENT_BIT;
            GL44C.glBufferStorage(GL21C.GL_PIXEL_PACK_BUFFER, BYTES, how | GL44C.GL_CLIENT_STORAGE_BIT);
            mapped = GL30C.glMapBufferRange(GL21C.GL_PIXEL_PACK_BUFFER, 0, BYTES, how);
        } else GL15C.glBufferData(GL21C.GL_PIXEL_PACK_BUFFER, BYTES, GL15C.GL_STREAM_READ);
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
    }

    void close() {
        if (fence != 0) GL32C.glDeleteSync(fence);
        if (pbo != 0) GL15C.glDeleteBuffers(pbo); // ends the mapping too
        if (fbo != 0) GlStateManager._glDeleteFramebuffers(fbo);
        if (texture != 0) GlStateManager._deleteTexture(texture);
        fence = 0;
        mapped = null;
        pbo = fbo = texture = taken = 0;
    }
}

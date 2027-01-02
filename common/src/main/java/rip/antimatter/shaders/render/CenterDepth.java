package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;

/**
 * The depth at the centre of the screen for {@code centerDepthSmooth} (published shaders.txt: centerDepth smoothed with
 * centerDepthHalflife), only while a program reads it. One pixel per frame goes into a pixel buffer and is read a frame
 * later once its fence has passed: the render thread never waits for the GPU. Render thread only.
 */
public final class CenterDepth {
    private final int[] pbo = new int[2];
    private final long[] fence = new long[2];
    private final long[] seq = new long[2];
    private long frames;
    private boolean have;
    private boolean seeded;
    private float smooth = 1f;
    private float latest = 1f;

    /** Reads the newest finished sample, starts this frame's: the main framebuffer (shared depth) is current for read. */
    public void sample(int framebuffer, int width, int height) {
        if (pbo[0] == 0) {
            pbo[0] = GL15C.glGenBuffers();
            pbo[1] = GL15C.glGenBuffers();
            for (int b : pbo) {
                GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, b);
                GL15C.glBufferData(GL21C.GL_PIXEL_PACK_BUFFER, 4, GL15C.GL_STREAM_READ);
            }
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
        }
        // every finished sample is read (the newer one last, so it wins); a slot is free once read
        int first = seq[0] <= seq[1] ? 0 : 1;
        for (int n = 0; n < 2; n++) {
            int i = n == 0 ? first : first ^ 1;
            if (fence[i] == 0) {
                continue;
            }
            int st = GL32C.glClientWaitSync(fence[i], 0, 0);
            if (st == GL32C.GL_ALREADY_SIGNALED || st == GL32C.GL_CONDITION_SATISFIED) {
                GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, pbo[i]);
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    FloatBuffer f = stack.mallocFloat(1);
                    GL15C.glGetBufferSubData(GL21C.GL_PIXEL_PACK_BUFFER, 0, f);
                    latest = f.get(0);
                    have = true;
                }
                GL32C.glDeleteSync(fence[i]);
                fence[i] = 0;
            }
        }
        int free = fence[0] == 0 ? 0 : fence[1] == 0 ? 1 : -1;
        if (free >= 0) {
            GlStateManager._glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, framebuffer);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, pbo[free]);
            GL11C.glReadPixels(width / 2, height / 2, 1, 1, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, 0L);
            fence[free] = GL32C.glFenceSync(GL32C.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
            seq[free] = ++frames;
        }
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, 0);
    }

    /** Eases toward the latest centre depth with the pack's half-life in ticks ({@code frameTime} in seconds). */
    public float update(float frameTime, float halfLifeTicks) {
        if (!have) {
            return smooth;
        }
        if (!seeded) {
            seeded = true;
            smooth = latest; // starts at the first sample, no ramp
        }
        float k = halfLifeTicks <= 0 ? 1f : 1f - (float) Math.pow(0.5, frameTime * rip.antimatter.shaders.uniform.FrameState.SMOOTH_TICKS_PER_SECOND / halfLifeTicks);
        smooth += (latest - smooth) * k;
        return smooth;
    }

    public void close() {
        for (int i = 0; i < 2; i++) {
            if (fence[i] != 0) {
                GL32C.glDeleteSync(fence[i]);
                fence[i] = 0;
            }
            if (pbo[i] != 0) {
                GL15C.glDeleteBuffers(pbo[i]);
                pbo[i] = 0;
            }
        }
    }
}

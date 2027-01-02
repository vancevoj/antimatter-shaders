package rip.antimatter.shaders.render;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.Log;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.ByteBuffer;

/** Sparse debug-only readbacks. Absent from ordinary gameplay, including startup. */
final class DhLayerProbe {
    static void report(Targets lod, Targets world, int skyDepth, int mainDepth) {
        int w = world.width;
        int h = world.height;
        if ((long) lod.width * lod.height > 9_000_000 || (long) w * h > 9_000_000
                || GL11C.glGetInteger(GL21C.GL_PIXEL_PACK_BUFFER_BINDING) != 0
                || GL11C.glGetInteger(GL11C.GL_PACK_ALIGNMENT) > 4
                || GL11C.glGetInteger(GL11C.GL_PACK_ROW_LENGTH) != 0
                || GL11C.glGetInteger(GL11C.GL_PACK_SKIP_ROWS) != 0
                || GL11C.glGetInteger(GL11C.GL_PACK_SKIP_PIXELS) != 0) {
            Log.info("Distant Horizons: skipped pixel readback for current size or GL pack state");
            return;
        }
        int old = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        FloatBuffer depth = MemoryUtil.memAllocFloat(lod.width * lod.height);
        FloatBuffer near = MemoryUtil.memAllocFloat(w * h);
        FloatBuffer background = MemoryUtil.memAllocFloat(w * h);
        ByteBuffer color = MemoryUtil.memAlloc(4 * lod.width * lod.height);
        try {
            GlStateManager._bindTexture(0);
            GlStateManager._bindTexture(lod.buffers[0].main());
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, color);
            GlStateManager._bindTexture(lod.depthTex1);
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, depth);
            GlStateManager._bindTexture(skyDepth);
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, background);
            GlStateManager._bindTexture(world.depthTex1);
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, near);
            String report = counts(lod.width, lod.height, w, h, color, depth, near, background);
            Log.info("Distant Horizons: sample " + report + ", sky range=" + range(background)
                    + ", opaque range=" + range(near) + ", before hand range=" + readRange(world.depthTex2, near)
                    + ", final range=" + readRange(mainDepth, near));
        } finally {
            GlStateManager._bindTexture(old);
            MemoryUtil.memFree(color);
            MemoryUtil.memFree(depth);
            MemoryUtil.memFree(near);
            MemoryUtil.memFree(background);
        }
    }

    private static String readRange(int texture, FloatBuffer buf) {
        GlStateManager._bindTexture(texture);
        GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, buf);
        return range(buf);
    }

    private static String range(FloatBuffer buf) {
        float min = 1.0f, max = 0.0f;
        for (int i = 0; i < buf.capacity(); i++) {
            min = Math.min(min, buf.get(i));
            max = Math.max(max, buf.get(i));
        }
        return min + ".." + max;
    }

    static String counts(int lw, int lh, int w, int h, ByteBuffer color, FloatBuffer depth, FloatBuffer near,
                         FloatBuffer background) {
        int alpha = 0, rgb = 0, land = 0, sky = 0, visible = 0, overlap = 0, far = 0;
        for (int y = 0; y < h; y++) {
            int row = (int) ((y + 0.5) * lh / h) * lw;
            for (int x = 0; x < w; x++) {
                int i = row + (int) ((x + 0.5) * lw / w);
                boolean a = color.get(i * 4 + 3) != 0;
                boolean c = (color.get(i * 4) | color.get(i * 4 + 1) | color.get(i * 4 + 2)) != 0;
                if (a) alpha++;
                if (c) rgb++;
                float d = depth.get(i);
                float n = near.get(y * w + x);
                if (n > 0.9999f) far++;
                boolean unchanged = n == 1f || n == background.get(y * w + x);
                if (unchanged) sky++;
                if (d > 0 && d < 1) {
                    land++;
                    if (unchanged) {
                        overlap++;
                        if (a || c) visible++;
                    }
                }
            }
        }
        return "pixels=" + w * h + ", DH depth=" + land + ", RGB=" + rgb + ", alpha=" + alpha
                + ", sky=" + sky + ", far=" + far + ", overlap=" + overlap + ", skyVisible=" + visible;
    }
}

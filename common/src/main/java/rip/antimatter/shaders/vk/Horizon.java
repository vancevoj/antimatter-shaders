package rip.antimatter.shaders.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * The game's sky disc ends a little above the horizon; below it is only the fog colour, so a pack's sky program, which
 * works out the sky from the direction, never runs there and a hard band shows. Right before the disc the same program
 * draws a small closed cylinder around the camera, its side up to 5 degrees above the horizon, a cap straight down, in
 * the colour of the fog. The disc covers what of it lies behind.
 */
final class Horizon {
    private static final int SEGMENTS = 16, VERTICES = SEGMENTS * 18;
    private static final float RADIUS = 16, TOP = (float) (RADIUS * Math.tan(Math.toRadians(5))), BOTTOM = -RADIUS;
    private Gpu.Buffer buffer;
    private long at;

    private void put(float x, float y, float z) {
        MemoryUtil.memPutFloat(at, x);
        MemoryUtil.memPutFloat(at + 4, y);
        MemoryUtil.memPutFloat(at + 8, z);
        at += 12;
    }

    private void side(float x0, float z0, float x1, float z1) {
        put(x0, BOTTOM, z0);
        put(x1, BOTTOM, z1);
        put(x1, TOP, z1);
        put(x0, BOTTOM, z0);
        put(x1, TOP, z1);
        put(x0, TOP, z0);
    }

    private void build() {
        buffer = new Gpu.Buffer(VERTICES * 12L, VK12.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, true, false);
        at = buffer.address;
        for (int i = 0; i < SEGMENTS; i++) {
            double a = Math.PI * 2 * i / SEGMENTS, b = Math.PI * 2 * (i + 1) / SEGMENTS;
            float x0 = (float) Math.cos(a) * RADIUS, z0 = (float) Math.sin(a) * RADIUS, x1 = (float) Math.cos(b) * RADIUS, z1 = (float) Math.sin(b) * RADIUS;
            side(x0, z0, x1, z1); // both ways round: whether backs are left out is the pipeline's business
            side(x1, z1, x0, z0);
            put(0, BOTTOM, 0);
            put(x0, BOTTOM, z0);
            put(x1, BOTTOM, z1);
            put(0, BOTTOM, 0);
            put(x1, BOTTOM, z1);
            put(x0, BOTTOM, z0);
        }
    }

    /** With everything of the disc's draw still bound but its pipeline, whose shape is another. */
    void draw(VkCommandBuffer c, PackPass.Choice disc) {
        if (disc.triangles == 0) return;
        if (buffer == null) build();
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, disc.triangles);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindVertexBuffers(c, 0, stack.longs(buffer.handle), stack.longs(0));
        }
        VK12.vkCmdDraw(c, VERTICES, 1, 0, 0);
        VK12.vkCmdBindPipeline(c, VK12.VK_PIPELINE_BIND_POINT_GRAPHICS, disc.pipeline);
    }

    void close() {
        if (buffer != null) buffer.close();
        buffer = null;
    }
}

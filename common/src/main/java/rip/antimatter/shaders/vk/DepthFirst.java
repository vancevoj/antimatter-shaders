package rip.antimatter.shaders.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.Arrays;

/**
 * Whether the land's depth is drawn before its light ({@link PackPass}). Where leaves stand behind leaves that saves half of the light,
 * in a narrow cave it is one more pass for nothing, and what it costs depends on the pack and the card. So the card is asked: every now
 * and then a few frames are drawn the other way, and what the land took in them decides. Nobody waits for the answer. Render thread.
 */
final class DepthFirst {
    private static final int SLOTS = 8, PERIOD = 200, TRIES = 6;
    /** The other way has to be better by this much. */
    private static final double BETTER = 0.97;
    /** This frame's way. */
    boolean on = true;
    private boolean best = true, broken, open;
    private long pool;
    /** For every slot the number of the frame, and whether both times were written. */
    private final long[] frameOf = new long[SLOTS];
    private final boolean[] whole = new boolean[SLOTS];
    /** What the land took in the frames before the tries, and in the tries. */
    private final long[] usual = new long[TRIES], other = new long[TRIES];
    private int usuals, others, at;
    private long frame, start = SLOTS;

    /** Before the world is drawn, outside of a pass. */
    void frame(VkCommandBuffer c) {
        if (broken) return;
        if (pool == 0 && !make(c)) return;
        frame++;
        at = (int) (frame % SLOTS);
        if (whole[at]) read(c);
        VK10.vkCmdResetQueryPool(c, pool, at * 2, 2);
        whole[at] = open = false;
        frameOf[at] = frame;
        long in = frame - start;
        if (in >= PERIOD + 2 * SLOTS) { // all answers are here
            if (usuals == TRIES && others == TRIES) {
                Arrays.sort(usual);
                Arrays.sort(other);
                if (middle(other) < middle(usual) * BETTER) best = !best;
            }
            usuals = others = 0;
            start = frame;
            in = 0;
        }
        on = best ^ tried(in);
    }

    private static boolean tried(long in) {
        return in >= PERIOD && in < PERIOD + TRIES;
    }

    private static long middle(long[] t) {
        return t[TRIES / 2 - 1] + t[TRIES / 2];
    }

    private boolean make(VkCommandBuffer c) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.malloc(stack);
            VK10.vkGetPhysicalDeviceProperties(c.getDevice().getPhysicalDevice(), p);
            LongBuffer l = stack.mallocLong(1);
            broken = !p.limits().timestampComputeAndGraphics()
                    || VK10.vkCreateQueryPool(c.getDevice(), VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK10.VK_QUERY_TYPE_TIMESTAMP).queryCount(SLOTS * 2), null, l) != 0;
            if (!broken) pool = l.get(0);
        }
        return !broken;
    }

    private void read(VkCommandBuffer c) {
        long in = frameOf[at] - start;
        boolean tried = tried(in), before = in >= PERIOD - TRIES && in < PERIOD;
        if (!tried && !before) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer t = stack.mallocLong(2);
            if (VK10.vkGetQueryPoolResults(c.getDevice(), pool, at * 2, 2, t, 8, VK10.VK_QUERY_RESULT_64_BIT) != 0) return;
            long took = t.get(1) - t.get(0);
            if (took <= 0) return;
            if (tried && others < TRIES) other[others++] = took;
            if (before && usuals < TRIES) usual[usuals++] = took;
        }
    }

    /** Land is drawn from here on. */
    void begin(VkCommandBuffer c) {
        if (open || broken || pool == 0 || whole[at]) return;
        open = true;
        VK10.vkCmdWriteTimestamp(c, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, at * 2);
    }

    /** All of it is there, with its light. */
    void end(VkCommandBuffer c) {
        if (!open) return;
        open = false;
        whole[at] = true;
        VK10.vkCmdWriteTimestamp(c, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, at * 2 + 1);
    }

    void close() {
        if (pool != 0) VK10.vkDestroyQueryPool(Gpu.dev, pool, null);
        pool = 0;
        broken = true;
    }
}

package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.Log;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Debug: what every pass of a frame costs the graphics card ({@code -Dantimatter_shaders.watch=SECONDS}, a table in the log). Nothing without the switch. */
final class Watch {
    static final boolean ON = Integer.getInteger("antimatter_shaders.watch", 0) > 0;
    private static final long EVERY = Integer.getInteger("antimatter_shaders.watch", 0) * 1_000_000_000L;
    private static final int MOST = 400, FRAMES = 8;
    private static final long[] pools = new long[FRAMES], samples = new long[FRAMES];
    private static final String[][] kinds = new String[FRAMES][64];
    private static final int[] asked = new int[FRAMES];
    private static boolean asking;
    private static final String[][] names = new String[FRAMES][MOST];
    private static final int[] count = new int[FRAMES];
    private static final Map<String, double[]> sums = new LinkedHashMap<>();
    private static double period;
    private static int at = -1;
    private static long said;

    private Watch() {
    }

    /** {@code -Dantimatter_shaders.ab=NAME}: every 64 frames the improvement of that name is off, then on again; the table has both. */
    private static final String AB = System.getProperty("antimatter_shaders.ab", "");
    private static final int BLOCK = 64;
    private static final boolean SHORT = Boolean.getBoolean("antimatter_shaders.abShort");
    private static final int[] arms = new int[FRAMES];
    private static final java.util.List<Double> blocks = new java.util.ArrayList<>();
    private static int arm, turn, skip;
    private static double blockSum, blockBefore;
    private static int blockCount;

    /** Both sides of this improvement are wanted (debug). */
    static boolean compares(String name) {
        return ON && AB.equals(name);
    }

    /** The improvement of this name is switched off for these frames (debug). */
    static boolean off(String name) {
        return ON && arm == 0 && AB.equals(name);
    }

    private static void add(String name, int arm, double ms) {
        double[] s = sums.computeIfAbsent(name, k -> new double[4]);
        s[arm * 2] += ms;
        s[arm * 2 + 1]++;
    }

    private static final int[] seen = new int[2];

    /** A frame begins (outside of a render pass). */
    static void frame(VkCommandBuffer c) {
        if (!ON) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (pools[0] == 0) {
                VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.malloc(stack);
                VK10.vkGetPhysicalDeviceProperties(c.getDevice().getPhysicalDevice(), p);
                period = p.limits().timestampPeriod() / 1e6;
                LongBuffer l = stack.mallocLong(1);
                for (int i = 0; i < FRAMES; i++) {
                    Gpu.check(VK10.vkCreateQueryPool(c.getDevice(), VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK10.VK_QUERY_TYPE_TIMESTAMP).queryCount(MOST), null, l));
                    pools[i] = l.get(0);
                    Gpu.check(VK10.vkCreateQueryPool(c.getDevice(), VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK10.VK_QUERY_TYPE_OCCLUSION).queryCount(64), null, l));
                    samples[i] = l.get(0);
                }
            }
        }
        at = (at + 1) % FRAMES;
        int n = count[at], was = arms[at];
        if (n > 1 && was >= 0) {
            LongBuffer t = MemoryUtil.memAllocLong(n);
            if (VK10.vkGetQueryPoolResults(c.getDevice(), pools[at], 0, n, t, 8, VK10.VK_QUERY_RESULT_64_BIT) == 0) {
                for (int i = 0; i + 1 < n; i++) add(names[at][i], was, (t.get(i + 1) - t.get(i)) * period);
                double all = (t.get(n - 1) - t.get(0)) * period;
                add("= the pack's frame", was, all);
                seen[was]++;
                blockSum += all;
                blockCount++;
            }
            MemoryUtil.memFree(t);
            int m = asked[at];
            if (m > 0) {
                LongBuffer q = MemoryUtil.memAllocLong(m);
                if (VK10.vkGetQueryPoolResults(c.getDevice(), samples[at], 0, m, q, 8, VK10.VK_QUERY_RESULT_64_BIT) == 0) for (int i = 0; i < m; i++) add("million pixels passed: " + kinds[at][i], was, q.get(i) / 1e6);
                MemoryUtil.memFree(q);
            }
        }
        asked[at] = 0;
        count[at] = 0;
        VK12.vkCmdResetQueryPool(c, samples[at], 0, 64);
        VK12.vkCmdResetQueryPool(c, pools[at], 0, MOST);
        if (++turn >= BLOCK) {
            turn = 0;
            if (!AB.isEmpty()) {
                double mean = blockCount == 0 ? 0 : blockSum / blockCount;
                if (arm == 1 && blockBefore > 0 && mean > 0) blocks.add(mean - blockBefore);
                blockBefore = arm == 0 ? mean : 0;
                arm ^= 1;
                skip = FRAMES + 4; // the first ones still have the other side's history, and the block's sum begins with them
            }
            blockSum = 0;
            blockCount = 0;
        }
        arms[at] = skip > 0 ? -1 : arm;
        if (skip > 0) skip--;
        long now = System.nanoTime();
        if (said == 0) said = now;
        if (now - said > EVERY && seen[0] > 0 && (AB.isEmpty() || seen[1] > 0)) {
            StringBuilder b = new StringBuilder("Watch, ms a frame over ").append(seen[0]).append(AB.isEmpty() ? "" : " and " + seen[1]).append(" frames:");
            int f = seen[0], g = Math.max(1, seen[1]);
            if (!AB.isEmpty() && !blocks.isEmpty()) {
                java.util.Collections.sort(blocks);
                long won = blocks.stream().filter(x -> x < 0).count();
                b.append(String.format(Locale.ROOT, "%n  %s: median of %d pairs of blocks %+.4f ms, better in %d", AB, blocks.size(), blocks.get(blocks.size() / 2), won));
            }
            sums.entrySet().stream().sorted((x, y) -> Double.compare(y.getValue()[0] + y.getValue()[2], x.getValue()[0] + x.getValue()[2])).limit(60).forEach(e -> {
                double[] v = e.getValue();
                if (AB.isEmpty()) b.append(String.format(Locale.ROOT, "%n  %8.4f  %6.2fx  %s", v[0] / f, v[1] / f, e.getKey()));
                else b.append(String.format(Locale.ROOT, "%n  %8.4f  %8.4f  %+8.4f  %s", v[0] / f, v[2] / g, v[2] / g - v[0] / f, e.getKey()));
            });
            Log.info(b.toString());
            if (AB.isEmpty() || SHORT) { // with two sides everything counts to the end, unless every table is to stand for itself
                sums.clear();
                blocks.clear();
                seen[0] = seen[1] = 0;
            }
            said = now;
        }
    }

    /** Counts the pixels that pass the depth test from here to {@link #counted}, inside one render pass. */
    static void count(VkCommandBuffer c, String name) {
        if (!ON || at < 0) return;
        counted(c);
        if (asked[at] >= 64) return;
        kinds[at][asked[at]] = name;
        VK10.vkCmdBeginQuery(c, samples[at], asked[at], 0);
        asking = true;
    }

    static void counted(VkCommandBuffer c) {
        if (!asking) return;
        VK10.vkCmdEndQuery(c, samples[at], asked[at]++);
        asking = false;
    }

    /** From here on it is {@code name}; the time before belongs to the name before. */
    static void mark(VkCommandBuffer c, String name) {
        if (!ON || at < 0 || count[at] >= MOST) return;
        int i = count[at]++;
        names[at][i] = name;
        VK10.vkCmdWriteTimestamp(c, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pools[at], i);
    }
}

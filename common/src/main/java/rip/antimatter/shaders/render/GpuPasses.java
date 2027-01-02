package rip.antimatter.shaders.render;

import rip.antimatter.shaders.Log;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Debug only ({@code -Dantimatter_shaders.passGpu=true}, or the stall probe): the pack frame as a timeline of labelled
 * segments. {@link #mark} closes the open segment and opens the next; each mark is one GL timestamp query (a ring of
 * query objects, read back frames later, a result not ready when its slot comes round is dropped, never waited for)
 * and one {@code System.nanoTime}. Every 10 s one line of GPU and one of CPU averages per label (ms per counted frame).
 * Render thread only. With both properties absent {@link #ON} is false and every caller skips its call.
 */
public final class GpuPasses {
    public static final boolean GPU = Boolean.getBoolean("antimatter_shaders.passGpu");
    public static final boolean ON = GPU || StallProbe.ON;

    private static final int RING = 8;
    private static final int MAX = 192;
    private static final long WINDOW_NS = Integer.getInteger("antimatter_shaders.passWindow", 10) * 1_000_000_000L;

    private static final int[][] ids = new int[RING][MAX];
    private static final String[][] labels = new String[RING][MAX];
    private static final int[] count = new int[RING];
    private static final boolean[] issued = new boolean[RING];
    private static boolean supported;
    private static boolean checked;

    private static boolean inFrame;
    private static long frame;
    private static int slot;
    private static String current;
    private static long cpuAt;
    private static long frameStart;
    private static long lastEnd;
    private static String worstLabel;
    private static long worstNs;

    /** label to {sum ns, frames seen, last frame seen, occurrences}. */
    private static final Map<String, long[]> cpu = new LinkedHashMap<>();
    private static final Map<String, long[]> gpu = new LinkedHashMap<>();
    private static long cpuFrames;
    private static long cpuTotal;
    private static long gpuFrames;
    private static long gpuTotal;
    private static long gpuDropped;
    private static long windowAt;

    private GpuPasses() {
    }

    /** Pack frame index (counts {@link #frameBegin} calls). */
    public static long frame() {
        return frame;
    }

    /** The label of the open segment (null outside a pack frame). */
    public static String phase() {
        return inFrame ? current : null;
    }

    /** Start of a pack level render. */
    public static void frameBegin() {
        long now = System.nanoTime();
        if (!checked) {
            checked = true;
            var caps = org.lwjgl.opengl.GL.getCapabilities();
            supported = GPU && (caps.OpenGL33 || caps.GL_ARB_timer_query);
            Log.info("Debug profile: on (passGpu=" + GPU + ", gpu timestamps=" + supported + ", stallProbe=" + StallProbe.ON + ")");
            windowAt = now;
        }
        if (inFrame) {
            // the last frame never reached its end (the pack failed): its stamps are not a whole frame
            issued[slot] = false;
            count[slot] = 0;
        } else if (StallProbe.ON && lastEnd != 0 && now - lastEnd > StallProbe.PORTION_NS) {
            StallProbe.slowPortion(frame, "outside_level", now - lastEnd);
        }
        frame++;
        StallProbe.frameBegin();
        inFrame = true;
        current = null;
        worstLabel = null;
        worstNs = 0;
        frameStart = now;
        if (supported) {
            slot = (int) (frame % RING);
            if (issued[slot]) {
                if (available(slot)) {
                    collect(slot);
                } else {
                    gpuDropped++;
                }
                issued[slot] = false;
            }
            count[slot] = 0;
        }
        cpuAt = now;
        mark("level_setup");
    }

    /** Closes the open segment and opens {@code label}. Returns the label that was open (to go back to after a nested part). */
    public static String mark(String label) {
        if (!inFrame) {
            return null;
        }
        String prev = current;
        if (label != null && label.equals(prev)) {
            return prev;
        }
        long now = System.nanoTime();
        if (prev != null) {
            long dt = now - cpuAt;
            add(cpu, prev, dt);
            cpuTotal += dt;
            if (dt > worstNs) {
                worstNs = dt;
                worstLabel = prev;
            }
            if (StallProbe.ON && dt > StallProbe.PORTION_NS) {
                StallProbe.slowPortion(frame, prev, dt);
            }
        }
        cpuAt = now;
        current = label;
        if (supported) {
            int n = count[slot];
            if (n < MAX) {
                if (ids[slot][n] == 0) {
                    ids[slot][n] = GL15C.glGenQueries();
                }
                GL33C.glQueryCounter(ids[slot][n], GL33C.GL_TIMESTAMP);
                labels[slot][n] = label;
                count[slot] = n + 1;
            }
        }
        return prev;
    }

    /** End of the pack frame (after final): the last segment closed, finished older frames read, the 10 s lines. */
    public static void frameEnd() {
        if (!inFrame) {
            return;
        }
        mark(null);
        inFrame = false;
        long now = System.nanoTime();
        lastEnd = now;
        cpuFrames++;
        if (StallProbe.ON && now - frameStart > StallProbe.PORTION_NS) {
            StallProbe.slowFrame(frame, now - frameStart, worstLabel, worstNs);
        }
        if (supported) {
            issued[slot] = count[slot] > 1;
            for (int k = RING - 1; k >= 1; k--) {
                int old = (int) Math.floorMod(frame - k, (long) RING);
                if (old != slot && issued[old] && available(old)) {
                    collect(old);
                    issued[old] = false;
                }
            }
        }
        if (now - windowAt >= WINDOW_NS) {
            report(now);
        }
    }

    private static boolean available(int s) {
        int n = count[s];
        return n < 2 || GL15C.glGetQueryObjecti(ids[s][n - 1], GL15C.GL_QUERY_RESULT_AVAILABLE) != 0;
    }

    private static void collect(int s) {
        int n = count[s];
        if (n < 2) {
            return;
        }
        long prev = GL33C.glGetQueryObjecti64(ids[s][0], GL15C.GL_QUERY_RESULT);
        long total = 0;
        gpuFrames++;
        for (int i = 1; i < n; i++) {
            long t = GL33C.glGetQueryObjecti64(ids[s][i], GL15C.GL_QUERY_RESULT);
            long d = t - prev;
            prev = t;
            if (d >= 0 && d < 1_000_000_000L && labels[s][i - 1] != null) {
                add(gpu, labels[s][i - 1], d, gpuFrames);
                total += d;
            }
        }
        gpuTotal += total;
    }

    private static void add(Map<String, long[]> m, String label, long ns) {
        add(m, label, ns, cpuFrames + 1);
    }

    private static void add(Map<String, long[]> m, String label, long ns, long frameNo) {
        long[] e = m.computeIfAbsent(label, k -> new long[4]);
        e[0] += ns;
        e[3]++;
        if (e[2] != frameNo) {
            e[2] = frameNo;
            e[1]++;
        }
    }

    private static void report(long now) {
        double secs = (now - windowAt) / 1e9;
        windowAt = now;
        if (GPU) {
            if (supported) {
                Log.info(line("gpu", gpu, gpuFrames, gpuTotal, secs) + " dropped=" + gpuDropped);
            } else {
                Log.info("Debug profile: gpu unavailable (no GL 3.3 timer queries)");
            }
            Log.info(line("cpu", cpu, cpuFrames, cpuTotal, secs));
        }
        for (long[] e : gpu.values()) {
            java.util.Arrays.fill(e, 0);
        }
        for (long[] e : cpu.values()) {
            java.util.Arrays.fill(e, 0);
        }
        gpuFrames = gpuTotal = gpuDropped = 0;
        cpuFrames = cpuTotal = 0;
    }

    /** "Debug profile: gpu frames=N total=ms label=ms ..." (labels seen in fewer frames carry (in=k, each=ms)). */
    private static String line(String kind, Map<String, long[]> m, long frames, long total, double secs) {
        StringBuilder b = new StringBuilder(256);
        b.append("Debug profile: ").append(kind).append(String.format(java.util.Locale.ROOT, " window=%.1fs frames=%d", secs, frames));
        if (frames == 0) {
            return b.toString();
        }
        b.append(String.format(java.util.Locale.ROOT, " total=%.3f", total / 1e6 / frames));
        for (Map.Entry<String, long[]> en : m.entrySet()) {
            long[] e = en.getValue();
            if (e[3] == 0) {
                continue;
            }
            b.append(' ').append(en.getKey()).append('=').append(String.format(java.util.Locale.ROOT, "%.3f", e[0] / 1e6 / frames));
            if (e[1] < frames) {
                b.append(String.format(java.util.Locale.ROOT, "(in=%d,each=%.3f)", e[1], e[0] / 1e6 / e[1]));
            }
        }
        return b.toString();
    }
}

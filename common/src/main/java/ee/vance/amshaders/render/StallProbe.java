package ee.vance.amshaders.render;

import ee.vance.amshaders.Log;

/**
 * Debug only ({@code -Dantimatter_shaders.stallProbe=true}): program compiles, links, first applies and variant builds
 * over 5 ms, and render thread frame portions over 50 ms with the pipeline phase they were in (the {@link GpuPasses}
 * timeline), the shadow redraw reason of the frame, programs made in the frame and Antimatter's terrain upload time
 * for the frame. One line per event. With the property absent {@link #ON} is false and every caller skips its call.
 */
public final class StallProbe {
    public static final boolean ON = Boolean.getBoolean("antimatter_shaders.stallProbe");
    static final long PROGRAM_NS = 5_000_000L;
    static final long PORTION_NS = 50_000_000L;

    private static int programsThisFrame;
    private static String shadowWhy = "-";
    private static boolean uploadsKnown = true;

    private StallProbe() {
    }

    /** {@code System.nanoTime()} now (callers keep it only when {@link #ON}). */
    public static long start() {
        return System.nanoTime();
    }

    /** A program step ({@code kind}: compile, link, apply, variant ...) started at {@code t0}: logged when over 5 ms. */
    public static void program(String kind, String name, long t0) {
        long dt = System.nanoTime() - t0;
        if (kind.startsWith("make_") || kind.equals("link_start")) {
            programsThisFrame++;
        }
        if (dt > PROGRAM_NS) {
            Log.info(String.format(java.util.Locale.ROOT, "Debug profile: stall program frame=%d kind=%s program=%s ms=%.2f thread=%s phase=%s",
                    GpuPasses.frame(), kind, name, dt / 1e6, Thread.currentThread().getName(), GpuPasses.phase()));
        }
    }

    /** The shadow map was drawn again this frame (or a part of a spread map). */
    static void shadow(String why) {
        shadowWhy = why;
    }

    static void frameBegin() {
        programsThisFrame = 0;
        shadowWhy = "-";
    }

    static void slowPortion(long frame, String phase, long ns) {
        Log.info(String.format(java.util.Locale.ROOT, "Debug profile: stall portion frame=%d phase=%s ms=%.2f shadow=%s programsMade=%d %s",
                frame, phase, ns / 1e6, shadowWhy, programsThisFrame, uploads()));
    }

    static void slowFrame(long frame, long ns, String worst, long worstNs) {
        Log.info(String.format(java.util.Locale.ROOT, "Debug profile: stall frame frame=%d ms=%.2f worst=%s worstMs=%.2f shadow=%s programsMade=%d %s",
                frame, ns / 1e6, worst, worstNs / 1e6, shadowWhy, programsThisFrame, uploads()));
    }

    /** Antimatter's terrain upload time and backlog for its current frame (its debug ring; bytes are not exposed). */
    private static String uploads() {
        if (!uploadsKnown) {
            return "uploadMs=n/a";
        }
        try {
            long f = ee.vance.antimatter.frame.FrameTimeline.frameIndex();
            float ms = ee.vance.antimatter.chunks.UploadBudget.uploadMsAt(f);
            int left = ee.vance.antimatter.chunks.UploadBudget.backlogAt(f);
            return String.format(java.util.Locale.ROOT, "uploadMs=%.2f uploadBacklog=%d", ms, left);
        } catch (LinkageError e) {
            uploadsKnown = false;
            return "uploadMs=n/a";
        }
    }
}

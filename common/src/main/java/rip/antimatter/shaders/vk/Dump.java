package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.Log;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Debug: every image of one frame as a picture in antimatter/dump, to see which pass goes wrong.
 * -Dantimatter_shaders.dump=N: the Nth frame a pack has drawn, and every Nth after it. Off, nothing of this runs.
 * Pictures are at most 640 wide; values over 1 are pressed together. values.txt has the smallest, middle and largest
 * value of each channel and how many are no number.
 */
final class Dump {
    static final int EVERY = Integer.getInteger("antimatter_shaders.dump", 0);

    private record Wait(String name, Gpu.Buffer buffer, int w, int h, boolean depth, long submit, int frame) {
    }

    private static final List<Wait> WAITING = new ArrayList<>();
    private static int frame, step;

    private Dump() {
    }

    static boolean now() {
        return EVERY > 0 && frame > 0 && frame % EVERY == 0;
    }

    /** Once a frame. */
    static void frame() {
        if (EVERY == 0) return;
        frame++;
        step = 0;
        long s = Gpu.submit();
        for (var i = WAITING.iterator(); i.hasNext(); ) {
            Wait w = i.next();
            if (s < w.submit + 3) continue;
            i.remove();
            save(w);
        }
    }

    private static Path dir() {
        String run = System.getProperty("sp.out"); // the folder of a test run
        return run != null ? Path.of(run).resolveSibling("dump") : rip.antimatter.shaders.Shaders.packsDir().resolveSibling("antimatter").resolve("dump");
    }

    /** Debug switches to corner a fault: -Dantimatter_shaders.lab=nodrop,noprepare. */
    static boolean lab(String what) {
        return LAB.contains("," + what + ",");
    }

    private static final String LAB = "," + System.getProperty("antimatter_shaders.lab", "") + ",";
    /** Every pipeline made, one a line. */
    static final java.util.Queue<String> PIPELINES = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Words of this frame, for example the values the pack reads. */
    static void text(String name, String text) {
        if (!now()) return;
        try {
            Path dir = dir();
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(String.format(Locale.ROOT, "%05d-%s.txt", frame, name)), text);
        } catch (java.io.IOException e) {
            Log.warn("dump: " + e);
        }
    }

    /** An image as it is at this point of the frame, outside of a pass. */
    static void image(VkCommandBuffer c, String name, long image, int format, int w, int h) {
        if (!now()) return;
        boolean depth = Image.depthFormat(format);
        Gpu.full(c);
        int fw = w, fh = h;
        if (!depth && w > 640) {
            h = Math.max(1, h * 640 / w);
            w = 640;
        }
        Gpu.Buffer b = new Gpu.Buffer(w * (long) h * (depth ? 4 : 16), VK12.VK_BUFFER_USAGE_TRANSFER_DST_BIT, true, true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long from = image;
            Image small = null;
            if (!depth) {
                if (Image.integer(format)) return;
                small = Image.color("dump", Format.of("RGBA32F"), w, h, 1, false);
                var x = VkImageBlit.calloc(1, stack);
                x.srcSubresource().aspectMask(1).layerCount(1);
                x.dstSubresource().aspectMask(1).layerCount(1);
                x.srcOffsets(1).set(fw, fh, 1);
                x.dstOffsets(1).set(w, h, 1);
                VK12.vkCmdBlitImage(c, image, Image.GENERAL, small.image, Image.GENERAL, x, VK12.VK_FILTER_NEAREST);
                Gpu.full(c);
                from = small.image;
            }
            var r = VkBufferImageCopy.calloc(1, stack);
            r.imageSubresource().aspectMask(depth ? VK12.VK_IMAGE_ASPECT_DEPTH_BIT : 1).layerCount(1);
            r.imageExtent().set(w, h, 1);
            VK12.vkCmdCopyImageToBuffer(c, from, Image.GENERAL, b.handle, r);
            Gpu.full(c);
            if (small != null) small.close();
        }
        WAITING.add(new Wait(String.format("%05d-%02d-%s", frame, step++, name.replaceAll("[^A-Za-z0-9_.]", "_")), b, w, h, depth, Gpu.submit(), frame));
    }

    static void image(VkCommandBuffer c, String name, Image i) {
        if (i != null) image(c, name, i.image, i.format, i.width, i.height);
    }

    private static void save(Wait x) {
        try {
            StringBuilder said = new StringBuilder(x.name).append(' ').append(x.w).append('x').append(x.h);
            boolean bright = false;
            for (int c = 0; c < (x.depth ? 1 : 4); c++) {
                float low = Float.POSITIVE_INFINITY, high = Float.NEGATIVE_INFINITY;
                double sum = 0;
                int none = 0, n = x.w * x.h;
                for (int i = 0; i < n; i++) {
                    float v = MemoryUtil.memGetFloat(x.buffer.address + (x.depth ? i * 4L : i * 16L + c * 4));
                    if (v != v || Float.isInfinite(v)) {
                        none++;
                        continue;
                    }
                    low = Math.min(low, v);
                    high = Math.max(high, v);
                    sum += v;
                }
                bright |= c < 3 && high > 1.5f;
                said.append(String.format(java.util.Locale.ROOT, "  %s %.4g..%.4g..%.4g%s", x.depth ? "d" : "rgba".substring(c, c + 1), low, sum / Math.max(1, n - none), high, none > 0 ? " (" + none + " no number)" : ""));
            }
            BufferedImage p = new BufferedImage(x.w, x.h, BufferedImage.TYPE_INT_RGB);
            for (int j = 0; j < x.h; j++) for (int i = 0; i < x.w; i++) {
                long at = x.buffer.address + ((x.h - 1 - j) * (long) x.w + i) * (x.depth ? 4 : 16);
                int rgb;
                if (x.depth) {
                    float d = MemoryUtil.memGetFloat(at);
                    int v = Math.clamp((int) (Math.pow(d, 40) * 255), 0, 255);
                    rgb = v << 16 | v << 8 | (d >= 1 ? 255 : v / 2);
                } else {
                    rgb = 0;
                    for (int c = 0; c < 3; c++) {
                        float v = MemoryUtil.memGetFloat(at + c * 4);
                        rgb = rgb << 8 | (v != v ? c == 1 ? 0 : 255 : Math.clamp((int) ((bright ? v / (1 + Math.max(0, v)) : v) * 255), 0, 255));
                    }
                }
                p.setRGB(i, j, rgb);
            }
            Path dir = dir();
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("values.txt"), said.append('\n'), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            javax.imageio.ImageIO.write(p, "png", dir.resolve(x.name + ".png").toFile());
            if (Boolean.getBoolean("antimatter_shaders.dumpRaw")) { // the numbers themselves: floats, first row first, four a texel (one for depth)
                try (var out = java.nio.channels.FileChannel.open(dir.resolve(x.name + "." + x.w + "x" + x.h + ".f32"), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE)) {
                    out.write(MemoryUtil.memByteBuffer(x.buffer.address, x.w * x.h * (x.depth ? 4 : 16)));
                }
            }
        } catch (Exception e) {
            Log.warn("dump " + x.name + ": " + e);
        } finally {
            x.buffer.close();
        }
    }
}

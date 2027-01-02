package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.pack.PackInfo;
import org.lwjgl.vulkan.VkCommandBuffer;

/** The pack's screen sized images: colortex 0 to 15, each with a second side for passes that read what they write, and the depths. */
final class Targets {
    static final class Buffer {
        final int index;
        final PackInfo.Target about;
        final Format.F format;
        final boolean paired, mips, storage;
        Image a, b;
        boolean mainIsA = true;
        /** The other side is read before something has filled all of it, so it has to be cleared too. */
        boolean clearOther = true;
        /** What it held before the size changed is in its new images. */
        boolean carried;

        Buffer(int index, PackInfo.Target about, boolean paired, boolean mips, boolean storage) {
            this.index = index;
            this.about = about;
            this.paired = paired;
            this.mips = mips;
            this.storage = storage;
            format = Format.drawable(about.format, storage);
        }

        /** What everybody reads and the world is drawn into. */
        Image main() {
            return mainIsA || b == null ? a : b;
        }

        void flip() {
            if (b != null) mainIsA = !mainIsA;
        }

        /** What a full screen pass draws into. */
        Image alt() {
            return b == null ? a : mainIsA ? b : a;
        }
    }

    private static final float[] WHITE = {1, 1, 1, 1}, BLACK = new float[4];
    final Buffer[] buffers = new Buffer[16];
    /** The world's depth; without what is blended; without the hand as well. */
    Image depth, depth1, depth2;
    boolean wantDepth1 = true, wantDepth2 = true;
    int width, height;
    /** Goes up when images are made anew: whatever holds their views is out of date. */
    int generation;
    private boolean fresh;

    /** True when the images are new. */
    boolean ensure(int w, int h) {
        if (w == width && h == height && depth != null) return false;
        Image[][] old = new Image[buffers.length][];
        for (Buffer b : buffers) {
            if (b == null) continue;
            b.carried = false;
            if (depth == null || b.about.clear || b.about.absolute || b.a == null) continue;
            old[b.index] = new Image[]{b.main(), b.alt()};
            b.a = b.b = null;
        }
        close();
        width = w;
        height = h;
        for (Buffer b : buffers) {
            if (b == null) continue;
            PackInfo.Target t = b.about;
            int bw = t.width <= 0 ? w : t.absolute ? Math.round(t.width) : Math.round(t.width * w), bh = t.height <= 0 ? h : t.absolute ? Math.round(t.height) : Math.round(t.height * h);
            bw = Math.clamp(bw, 1, 16384);
            bh = Math.clamp(bh, 1, 16384);
            int levels = b.mips ? Image.levels(bw, bh) : 1;
            b.a = Image.color("colortex" + b.index, b.format, bw, bh, levels, b.storage);
            b.b = b.paired ? Image.color("colortex" + b.index + " (other side)", b.format, bw, bh, levels, b.storage) : null;
            b.mainIsA = true;
            Image[] was = old[b.index];
            if (was == null) continue;
            // what a pack keeps from frame to frame (how bright the picture was, clouds) would come up from black again
            VkCommandBuffer c = Gpu.cmd();
            b.carried = b.a.stretch(c, was[0]) && (b.b == null || b.b.stretch(c, was[1]));
            was[0].close();
            if (was[1] != was[0]) was[1].close();
        }
        depth = Image.depth("depth", w, h, 1);
        depth1 = wantDepth1 ? Image.depth("depthtex1", w, h, 1) : null;
        depth2 = wantDepth2 ? Image.depth("depthtex2", w, h, 1) : null;
        generation++;
        fresh = true;
        return true;
    }

    /** Start of a frame: what the pack does not want to keep is cleared, new images always are. Barriers are the caller's. */
    void clear(VkCommandBuffer c, float red, float green, float blue) {
        for (Buffer b : buffers) {
            if (b == null || !b.about.clear && (!fresh || b.carried)) continue;
            float[] v = b.about.clearColor != null ? b.about.clearColor : b.index == 0 ? new float[]{red, green, blue, 1} : b.index == 1 ? WHITE : BLACK;
            b.main().clear(c, v[0], v[1], v[2], v[3]);
            if (b.b != null && (fresh || b.clearOther)) b.alt().clear(c, v[0], v[1], v[2], v[3]);
        }
        if (fresh) {
            if (depth1 != null) depth1.clear(c, 1, 0, 0, 0);
            if (depth2 != null) depth2.clear(c, 1, 0, 0, 0);
        }
        fresh = false;
    }

    void close() {
        for (Buffer b : buffers) {
            if (b == null) continue;
            if (b.a != null) b.a.close();
            if (b.b != null) b.b.close();
            b.a = b.b = null;
        }
        for (Image i : new Image[]{depth, depth1, depth2}) if (i != null) i.close();
        depth = depth1 = depth2 = null;
        width = height = 0;
        generation++;
    }
}

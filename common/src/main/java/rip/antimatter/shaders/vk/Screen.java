package rip.antimatter.shaders.vk;

import rip.antimatter.shaders.glsl.Translated;
import rip.antimatter.shaders.pack.PackInfo;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** One step of the pack's full screen work (prepare, deferred, composite, final ...): its compute programs, then its drawing program, either may be missing. */
final class Screen {
    final String name;
    final PackInfo.Program about;
    /** Null: compute programs only. */
    final Program program;
    /** Debug: the same pass with the pack's own text ({@link Watch#off}). */
    Screen other;
    /** The same pass with its dear, soft parts taken from small images, and the program that fills those ({@link rip.antimatter.shaders.glsl.Aside}). Null: nothing in it, or the pack is wanted exactly. */
    Screen quick;
    Program side;
    int sideImages;
    /** Which of the two ways is quicker on this card: asked now and then. */
    DepthFirst choice;
    private long sidePipeline;

    /** The pipeline that draws the small images. */
    long sidePipeline(long pass) {
        if (sidePipeline == 0) {
            sidePipeline = side.pipeline(new Program.State(pass, Program.Vertices.NONE, VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, false, 0, 0, 0, new ArrayList<>(Collections.nCopies(sideImages, -1)), (1L << 4 * sideImages) - 1, -1, false, false));
        }
        return sidePipeline;
    }

    final List<PackInfo.Compute> computeAbout = new ArrayList<>();
    final List<Program> computes = new ArrayList<>();
    /** Numbers of the buffers it writes, in the order of its outputs. */
    final int[] writes;
    /** Bits of buffers whose sides change afterwards. */
    final int flips;
    private long pipeline;

    Screen(String name, PackInfo.Program about, Program program, int[] writes) {
        this.name = name;
        this.about = about;
        this.program = program;
        this.writes = writes;
        int f = about.flipOn;
        for (int w : writes) if (w >= 0 && w < 16) f |= 1 << w;
        flips = f & ~about.flipOff;
    }

    /** Output {@code i} fills every pixel, so nothing of what was there before matters. */
    boolean covers(int i) {
        return about.scale == 1 && about.offsetX == 0 && about.offsetY == 0 && !program.t.discards && (program.t.written & 1 << i) != 0 && blend(i) == -1;
    }

    private int blend(int i) {
        if (about.blend == null) return -1;
        PackInfo.Blend b = about.blend.getOrDefault(writes[i], about.blend.get(-1));
        return b == null || b.off() ? -1 : World.blend(b);
    }

    long pipeline(long pass, int attachments) {
        if (pipeline == 0) {
            List<Integer> blend = new ArrayList<>(Collections.nCopies(attachments, -1));
            long mask = 0;
            for (int i = 0; i < attachments; i++) {
                if (i < writes.length) blend.set(i, blend(i));
                if ((program.t.written & 1 << i) != 0) mask |= 15L << i * 4;
            }
            pipeline = program.pipeline(new Program.State(pass, Program.Vertices.NONE, VK12.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP, false, 0, 0, 0, blend, mask, -1, false, false));
        }
        return pipeline;
    }

    // ---- descriptor sets of the pack's own things (set 0), kept as long as the images behind them are the same

    /** Where a resource of a program comes from right now. */
    interface Images {
        /** {@code out}: view, sampler. Returns the image behind them when it is one of ours that somebody draws into. */
        Image sampler(Translated.Resource r, long[] out);

        /** {@code out}: view. */
        Image image(Translated.Resource r, long[] out);

        Gpu.Buffer storage(Translated.Resource r);

        long uniforms();

        /** A uniform buffer with nothing in it. */
        long zeros();
    }

    /** One set and the images it reads or writes, for the barriers. */
    static final class Set {
        final long[] key;
        final long handle;
        final Image[] images;

        Set(long[] key, long handle, Image[] images) {
            this.key = key;
            this.handle = handle;
            this.images = images;
        }
    }

    /** The sets of one program so far, by what they point to. */
    static final class Kept {
        private final List<Set> sets = new ArrayList<>();
        private long[] now;
        private Image[] images;
    }

    /** The program's set for the images as they are now. */
    static Set set(Program p, Kept kept, Sets sets, Images from, long uniformSize) {
        List<Translated.Resource> all = p.t.resources;
        int n = all.size();
        if (kept.now == null) {
            kept.now = new long[n * 2];
            kept.images = new Image[n];
        }
        long[] k = kept.now, two = new long[2];
        for (int i = 0; i < n; i++) {
            Translated.Resource r = all.get(i);
            two[0] = two[1] = 0;
            Image behind = null;
            switch (r.type()) {
                case UNIFORMS -> two[0] = Program.own(r) ? from.zeros() : from.uniforms();
                case SAMPLER -> behind = from.sampler(r, two);
                case IMAGE -> behind = from.image(r, two);
                case STORAGE -> two[0] = from.storage(r).handle;
            }
            kept.images[i] = behind;
            k[i * 2] = two[0];
            k[i * 2 + 1] = two[1];
        }
        for (int i = 0; i < kept.sets.size(); i++) if (Arrays.equals(kept.sets.get(i).key, k)) return kept.sets.get(i);
        long set = sets.allocate(p.set);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var w = VkWriteDescriptorSet.calloc(Math.max(1, n), stack);
            int c = 0;
            for (int i = 0; i < n; i++) {
                Translated.Resource r = all.get(i);
                if (k[i * 2] == 0) continue;
                var x = w.get(c++).sType$Default().dstSet(set).dstBinding(r.binding()).descriptorCount(1).descriptorType(Program.type(r));
                switch (r.type()) {
                    case UNIFORMS -> x.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(k[i * 2]).range(Program.own(r) ? VK12.VK_WHOLE_SIZE : uniformSize));
                    case STORAGE -> x.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(k[i * 2]).range(VK12.VK_WHOLE_SIZE));
                    default -> x.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(k[i * 2]).sampler(k[i * 2 + 1]).imageLayout(Image.GENERAL));
                }
            }
            if (c > 0) VK12.vkUpdateDescriptorSets(Gpu.dev, w.limit(c), null);
        }
        Set made = new Set(k.clone(), set, kept.images.clone());
        kept.sets.add(made);
        return made;
    }

    static void bind(VkCommandBuffer c, int point, Program p, long set, int uniformOffset) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK12.vkCmdBindDescriptorSets(c, point, p.layout, 0, stack.longs(set), p.framed() ? stack.ints(uniformOffset) : null);
        }
    }

    void close() {
        if (program != null) program.close();
        if (quick != null) quick.close();
        if (side != null) side.close();
        if (choice != null) choice.close();
        for (Program p : computes) p.close();
    }
}

package rip.antimatter.shaders.vk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import java.nio.LongBuffer;

/** A Vulkan image of our own, always in layout GENERAL. */
final class Image {
    static final int GENERAL = VK12.VK_IMAGE_LAYOUT_GENERAL;

    final String name;
    final int format, width, height, depth, mips, aspect;
    final boolean storage;
    final long image;
    private final long allocation;
    /** Read by samplers: every mip level, alpha 1 where the pack's format has none. */
    final long view;
    /** Drawn into: the first level, as it is. */
    final long target;
    /** For image loads and stores: the first level. */
    final long store;
    private boolean closed;
    /** The smaller levels were made from the first as it is now. */
    boolean mipped;

    Image(String name, int format, int width, int height, int depth, int dimensions, int mips, boolean noAlpha, int usage) {
        this.name = name;
        this.format = format;
        this.width = width;
        this.height = height;
        this.depth = depth;
        // those of a depth are made by copying, which not every driver allows
        this.mips = mips = mips > 1 && depthFormat(format) && !Gpu.supports(format, VK12.VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK12.VK_FORMAT_FEATURE_BLIT_DST_BIT) ? 1 : mips;
        aspect = depthFormat(format) ? VK12.VK_IMAGE_ASPECT_DEPTH_BIT : VK12.VK_IMAGE_ASPECT_COLOR_BIT;
        storage = (usage & VK12.VK_IMAGE_USAGE_STORAGE_BIT) != 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo i = VkImageCreateInfo.calloc(stack).sType$Default().imageType(dimensions - 1).format(format).mipLevels(mips).arrayLayers(1).samples(1)
                    .tiling(VK12.VK_IMAGE_TILING_OPTIMAL).usage(usage).initialLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED);
            i.extent().set(width, height, depth);
            VmaAllocationCreateInfo a = VmaAllocationCreateInfo.calloc(stack).usage(Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
            if ((long) width * height > 512 * 512) a.flags(Vma.VMA_ALLOCATION_CREATE_DEDICATED_MEMORY_BIT);
            LongBuffer out = stack.callocLong(1);
            PointerBuffer at = stack.callocPointer(1);
            Gpu.check(Vma.vmaCreateImage(Gpu.vma, i, a, out, at, null));
            image = out.get(0);
            allocation = at.get(0);
            VkCommandBuffer c = Gpu.cmd();
            var b = VkImageMemoryBarrier.calloc(1, stack).sType$Default().oldLayout(VK12.VK_IMAGE_LAYOUT_UNDEFINED).newLayout(GENERAL).srcAccessMask(0)
                    .dstAccessMask(VK12.VK_ACCESS_MEMORY_READ_BIT | VK12.VK_ACCESS_MEMORY_WRITE_BIT).srcQueueFamilyIndex(-1).dstQueueFamilyIndex(-1).image(image);
            range(b.subresourceRange(), 0, mips);
            VK12.vkCmdPipelineBarrier(c, VK12.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK12.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, b);
        }
        view = view(dimensions, 0, mips, noAlpha);
        target = (usage & (VK12.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK12.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT)) != 0 ? noAlpha || mips > 1 ? view(dimensions, 0, 1, false) : view : 0;
        store = storage ? target != 0 ? target : noAlpha || mips > 1 ? view(dimensions, 0, 1, false) : view : 0;
    }

    static boolean depthFormat(int f) {
        return f >= VK12.VK_FORMAT_D16_UNORM && f <= VK12.VK_FORMAT_D32_SFLOAT_S8_UINT;
    }

    static final int DRAWN = VK12.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT,
            LOADED = VK12.VK_IMAGE_USAGE_SAMPLED_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;

    static Image color(String name, Format.F f, int w, int h, int mips, boolean storage) {
        return new Image(name, f.vk(), w, h, 1, 2, mips, f.noAlpha(), DRAWN | (storage ? VK12.VK_IMAGE_USAGE_STORAGE_BIT : 0));
    }

    static Image depth(String name, int w, int h, int mips) {
        return new Image(name, VK12.VK_FORMAT_D32_SFLOAT, w, h, 1, 2, mips, false, VK12.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK12.VK_IMAGE_USAGE_SAMPLED_BIT
                | VK12.VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK12.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
    }

    static int levels(int w, int h) {
        return 32 - Integer.numberOfLeadingZeros(Math.max(w, h));
    }

    private void range(VkImageSubresourceRange r, int from, int count) {
        r.aspectMask(aspect).baseMipLevel(from).levelCount(count).baseArrayLayer(0).layerCount(1);
    }

    private long view(int dimensions, int from, int count, boolean noAlpha) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo i = VkImageViewCreateInfo.calloc(stack).sType$Default().image(image).viewType(dimensions - 1).format(format);
            range(i.subresourceRange(), from, count);
            if (noAlpha) i.components().a(VK12.VK_COMPONENT_SWIZZLE_ONE);
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateImageView(Gpu.dev, i, null, out));
            return out.get(0);
        }
    }

    /** One of whole numbers, all bits as given. */
    void clear(VkCommandBuffer c, int bits) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageSubresourceRange all = VkImageSubresourceRange.calloc(stack);
            range(all, 0, mips);
            VkClearColorValue v = VkClearColorValue.calloc(stack);
            for (int i = 0; i < 4; i++) v.uint32(i, bits);
            VK12.vkCmdClearColorImage(c, image, GENERAL, v, all);
        }
    }

    void clear(VkCommandBuffer c, float r, float g, float b, float a) {
        mipped = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageSubresourceRange all = VkImageSubresourceRange.calloc(stack);
            range(all, 0, mips);
            if (aspect == VK12.VK_IMAGE_ASPECT_DEPTH_BIT) {
                VK12.vkCmdClearDepthStencilImage(c, image, GENERAL, VkClearDepthStencilValue.calloc(stack).depth(r), all);
            } else {
                VkClearColorValue v = VkClearColorValue.calloc(stack);
                if (integer(format)) v.int32(0, (int) r).int32(1, (int) g).int32(2, (int) b).int32(3, (int) a);
                else v.float32(0, r).float32(1, g).float32(2, b).float32(3, a);
                VK12.vkCmdClearColorImage(c, image, GENERAL, v, all);
            }
        }
    }

    static boolean integer(int f) {
        return switch (f) {
            case 13, 14, 20, 21, 27, 28, 41, 42, 74, 75, 81, 82, 88, 89, 95, 96, 98, 99, 101, 102, 104, 105, 107, 108, 68 -> true;
            default -> false;
        };
    }

    /** The first level of another image of the same format and size. */
    void copyFrom(VkCommandBuffer c, Image o) {
        copyFrom(c, o.image, Math.min(width, o.width), Math.min(height, o.height));
    }

    void copyFrom(VkCommandBuffer c, long other, int w, int h) {
        mipped = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var r = VkImageCopy.calloc(1, stack);
            r.srcSubresource().aspectMask(aspect).layerCount(1);
            r.dstSubresource().aspectMask(aspect).layerCount(1);
            r.extent().set(w, h, depth);
            VK12.vkCmdCopyImage(c, other, GENERAL, image, GENERAL, r);
        }
    }

    /** The first level of a smaller or larger image of the same format, pixel by pixel without mixing. False when this card cannot. */
    boolean stretch(VkCommandBuffer c, Image o) {
        if (!Gpu.supports(format, VK12.VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK12.VK_FORMAT_FEATURE_BLIT_DST_BIT)) return false;
        mipped = false;
        Gpu.full(c);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var b = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
            b.srcSubresource().aspectMask(aspect).layerCount(1);
            b.dstSubresource().aspectMask(aspect).layerCount(1);
            b.srcOffsets(1).set(o.width, o.height, 1);
            b.dstOffsets(1).set(width, height, 1);
            VK12.vkCmdBlitImage(c, o.image, GENERAL, image, GENERAL, b, VK12.VK_FILTER_NEAREST);
        }
        return true;
    }

    private long[] levels;

    /** A view of one level alone, to draw into or to read while the next is drawn ({@link Levels}). */
    long level(int i) {
        if (levels == null) levels = new long[mips];
        if (levels[i] == 0) levels[i] = view(2, i, 1, false);
        return levels[i];
    }

    /** Texels for one level, tightly packed, from memory of the ring just taken. */
    void upload(VkCommandBuffer c, Gpu.Buffer from, long offset, int level, int w, int h, int d) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var r = VkBufferImageCopy.calloc(1, stack).bufferOffset(offset);
            r.imageSubresource().aspectMask(aspect).mipLevel(level).layerCount(1);
            r.imageExtent().set(w, h, d);
            VK12.vkCmdCopyBufferToImage(c, from.handle, image, GENERAL, r);
        }
    }

    /** A texture from bytes. */
    static Image texture(String name, int format, int w, int h, int d, int dimensions, byte[]... levels) {
        return texture(name, format, w, h, d, dimensions, false, levels);
    }

    static Image texture(String name, int format, int w, int h, int d, int dimensions, boolean noAlpha, byte[]... levels) {
        Image i = new Image(name, format, w, h, d, dimensions, levels.length, noAlpha, LOADED);
        for (int l = 0; l < levels.length; l++) {
            boolean big = levels[l].length > 1 << 20; // the ring keeps the size it once had
            Gpu.Buffer b = big ? new Gpu.Buffer(levels[l].length, VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true, false) : Gpu.RING.take(levels[l].length, 16);
            Gpu.copy(levels[l], big ? b.address : Gpu.RING.address);
            i.upload(Gpu.cmd(), b, big ? 0 : Gpu.RING.offset, l, Math.max(1, w >> l), Math.max(1, h >> l), Math.max(1, d >> l));
            if (big) b.close();
        }
        Gpu.full(Gpu.cmd());
        return i;
    }

    void close() {
        if (closed) return;
        closed = true;
        Gpu.later(() -> {
            if (store != 0 && store != target && store != view) VK12.vkDestroyImageView(Gpu.dev, store, null);
            if (target != 0 && target != view) VK12.vkDestroyImageView(Gpu.dev, target, null);
            Kept.gone(view);
            VK12.vkDestroyImageView(Gpu.dev, view, null);
            if (levels != null) for (long l : levels) if (l != 0) VK12.vkDestroyImageView(Gpu.dev, l, null);
            Vma.vmaDestroyImage(Gpu.vma, image, allocation);
        });
    }
}

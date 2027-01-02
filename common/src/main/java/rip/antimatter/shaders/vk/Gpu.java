package rip.antimatter.shaders.vk;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import rip.antimatter.shaders.Log;
import rip.antimatter.lane.Lane;
import rip.antimatter.modern.Backend;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

/** The game's Vulkan device, and the few things everything here needs from it. Render thread, unless a method says otherwise. */
public final class Gpu {
    public static final long STAGE_ALL = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR, STAGE_COMPUTE = KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
            STAGE_FRAGMENT = KHRSynchronization2.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT_KHR, STAGE_VERTEX = KHRSynchronization2.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT_KHR,
            STAGE_COLOR = KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR,
            STAGE_DEPTH = KHRSynchronization2.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT_KHR | KHRSynchronization2.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT_KHR,
            STAGE_COPY = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT_KHR;
    public static final long READ = KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR, WRITE = KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR;

    static VulkanDevice game;
    static VkDevice dev;
    static VulkanCommandEncoder encoder;
    static long vma;
    private static String why;
    private static boolean asked;
    public static boolean geometry, tessellation, fragmentStores, vertexStores, imageFormats, gather, clip, depthClamp, depthBounds, independentBlend, imageReadAny, imageWriteAny;
    /** maxPerStageDescriptorSampledImages and so on are never a problem on what runs the game; these are. */
    public static int maxAttachments = 8, uniformAlign = 256, storageAlign = 256, pushSize = 128, maxUniforms = 1 << 14;
    public static String name = "";

    /** Drivers whose compiler takes the programs as they come (VkDriverId): NVIDIA's, and Mesa's for AMD, Intel, NVIDIA and the processor. */
    private static final java.util.Set<Integer> TRUSTED = java.util.Set.of(4, 3, 6, 24, 13);

    private Gpu() {
    }

    /** Null when packs can run on this device, else why not. */
    public static String missing() {
        if (!asked) {
            asked = true;
            try {
                why = setUp();
            } catch (Throwable t) {
                why = t.toString();
                Log.warn("Vulkan: " + t);
            }
        }
        return why;
    }

    private static String setUp() {
        if (!(((FrontendCommandEncoder) RenderSystem.getDevice().createCommandEncoder()).backend() instanceof VulkanCommandEncoder e)) return "opengl";
        encoder = e;
        game = ((EncoderAccess) e).antimatterShaders$device();
        dev = game.vkDevice();
        vma = game.vma();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFeatures f = VkPhysicalDeviceFeatures.calloc(stack);
            VK12.vkGetPhysicalDeviceFeatures(dev.getPhysicalDevice(), f);
            // What the device can do and the core asked for when it was made (mixin/vk/FeaturesMixin).
            boolean on = Features.asked;
            geometry = on && f.geometryShader();
            tessellation = on && f.tessellationShader();
            fragmentStores = on && f.fragmentStoresAndAtomics();
            vertexStores = on && f.vertexPipelineStoresAndAtomics();
            imageFormats = on && f.shaderStorageImageExtendedFormats();
            imageReadAny = on && f.shaderStorageImageReadWithoutFormat();
            imageWriteAny = on && f.shaderStorageImageWriteWithoutFormat();
            gather = on && f.shaderImageGatherExtended();
            clip = on && f.shaderClipDistance();
            depthClamp = on && f.depthClamp();
            depthBounds = on && f.depthBounds();
            independentBlend = on && f.independentBlend();
            VkPhysicalDeviceProperties p = VkPhysicalDeviceProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceProperties(dev.getPhysicalDevice(), p);
            maxAttachments = Math.min(16, p.limits().maxColorAttachments());
            uniformAlign = (int) p.limits().minUniformBufferOffsetAlignment();
            maxUniforms = (int) Math.min(1 << 16, Integer.toUnsignedLong(p.limits().maxUniformBufferRange()));
            storageAlign = (int) p.limits().minStorageBufferOffsetAlignment();
            pushSize = p.limits().maxPushConstantsSize();
            name = p.deviceNameString();
            var exact = org.lwjgl.vulkan.VkPhysicalDeviceFloatControlsProperties.calloc(stack).sType$Default();
            var driver = org.lwjgl.vulkan.VkPhysicalDeviceDriverProperties.calloc(stack).sType$Default();
            VK12.vkGetPhysicalDeviceProperties2(dev.getPhysicalDevice(), org.lwjgl.vulkan.VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(exact).pNext(driver));
            rip.antimatter.shaders.glsl.VulkanCompiler.OPTIMIZED = !TRUSTED.contains(driver.driverID());
            rip.antimatter.shaders.glsl.VulkanCompiler.INFINITY = exact.shaderSignedZeroInfNanPreserveFloat32();
        }
        if (!independentBlend) return "blend";
        Log.info("Packs run on Vulkan: " + name + ", geometry " + geometry + ", stores " + fragmentStores + ", attachments " + maxAttachments);
        return null;
    }

    static void check(int result) {
        if (result < 0) throw new IllegalStateException("Vulkan error " + result);
    }

    /** The buffer the game records into; everything recorded before by the game is finished for what comes now. */
    static VkCommandBuffer cmd() {
        return ((Backend.Encoder) encoder).antimatter$commands();
    }

    /** The running number of the submit being recorded: what a frame used is free again two submits later. */
    static long submit() {
        return ((EncoderAccess) encoder).antimatterShaders$submit();
    }

    /** Runs when the graphics card is done with everything recorded so far. */
    static void later(Runnable r) {
        Lane.join(); // Antimatter's drawing thread may just be going through the same list
        encoder.queueForDestroy(r::run);
    }

    static void barrier(VkCommandBuffer c, long from, long wrote, long to, long reads) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var b = VkMemoryBarrier2.calloc(1, stack).sType$Default().srcStageMask(from).srcAccessMask(wrote).dstStageMask(to).dstAccessMask(reads);
            KHRSynchronization2.vkCmdPipelineBarrier2KHR(c, VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(b));
        }
    }

    /** Everything before is finished and visible to everything after. */
    static void full(VkCommandBuffer c) {
        barrier(c, STAGE_ALL, WRITE, STAGE_ALL, READ | WRITE);
    }

    /** VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT. */
    static final int FILTERED = VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;

    static boolean supports(int format, int features) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties p = VkFormatProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceFormatProperties(dev.getPhysicalDevice(), format, p);
            return (p.optimalTilingFeatures() & features) == features;
        }
    }

    // ---- buffers

    /** A buffer of our own. {@code host}: written by the CPU, always mapped. */
    static final class Buffer {
        final long handle, allocation, address, size;
        private boolean closed;

        Buffer(long size, int usage, boolean host, boolean read) {
            this.size = size;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferCreateInfo b = VkBufferCreateInfo.calloc(stack).sType$Default().size(size).usage(usage);
                VmaAllocationCreateInfo a = VmaAllocationCreateInfo.calloc(stack).usage(host ? Vma.VMA_MEMORY_USAGE_AUTO : Vma.VMA_MEMORY_USAGE_AUTO_PREFER_DEVICE);
                if (host) a.flags(read ? Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT : Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT)
                        .requiredFlags(VK12.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK12.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
                LongBuffer out = stack.callocLong(1);
                PointerBuffer at = stack.callocPointer(1);
                check(Vma.vmaCreateBuffer(vma, b, a, out, at, null));
                handle = out.get(0);
                allocation = at.get(0);
                if (host) {
                    PointerBuffer p = stack.callocPointer(1);
                    check(Vma.vmaMapMemory(vma, allocation, p));
                    address = p.get(0);
                } else {
                    address = 0;
                }
            }
        }

        void close() {
            if (closed) return;
            closed = true;
            later(() -> {
                Kept.gone(handle);
                if (address != 0) Vma.vmaUnmapMemory(vma, allocation);
                Vma.vmaDestroyBuffer(vma, handle, allocation);
            });
        }
    }

    /** Memory for what the CPU writes in one frame: uniforms, tables, texture data. Grows by itself. */
    static final class Ring {
        private final int usage;
        private final Buffer[] buffers = new Buffer[3];
        private final long[] of = {-1, -1, -1};
        private int slot;
        private long used;
        /** Where the last {@link #take} landed. */
        long offset, address;

        Ring(int usage) {
            this.usage = usage;
        }

        /** Room for {@code size} bytes; {@link #offset} and {@link #address} say where. Returns the buffer. */
        Buffer take(long size, int align) {
            long now = submit();
            if (of[slot] != now) {
                slot = (slot + 1) % 3;
                of[slot] = now;
                used = 0;
            }
            long at = (used + align - 1) / align * align;
            Buffer b = buffers[slot];
            if (b == null || at + size > b.size) {
                long room = Math.max(1 << 18, Math.max(size * 2, b == null ? 0 : b.size * 2));
                if (b != null) b.close(); // freed only when the graphics card is done
                b = buffers[slot] = new Buffer(room, usage, true, false);
                at = 0;
            }
            used = at + size;
            offset = at;
            address = b.address + at;
            return b;
        }

        void close() {
            for (int i = 0; i < 3; i++) {
                if (buffers[i] != null) buffers[i].close();
                buffers[i] = null;
                of[i] = -1;
            }
        }
    }

    static final Ring RING = new Ring(VK12.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_TRANSFER_SRC_BIT
            | VK12.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK12.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);

    // ---- samplers

    private static final Map<Integer, Long> SAMPLERS = new HashMap<>();

    static final int NEAREST = 0, LINEAR = 1, MIPMAP = 2, CLAMP = 4, COMPARE = 8, MIP_NEAREST = 16, BORDER = 32, MIP_LINEAR = 64;
    /** How packs know the block atlas: hard pixels near by, one mip level blended into the next far away (GL_NEAREST_MIPMAP_LINEAR). */
    static final int ATLAS = NEAREST | MIPMAP | MIP_LINEAR | CLAMP;

    /** A sampler by flags, made once and kept. */
    static long sampler(int flags) {
        return sampler(flags, 0);
    }

    /** {@code finer}: by how many eighths of a mip level finer textures are read than the size on the screen asks for. */
    static synchronized long sampler(int flags, int finer) {
        int key = flags | finer << 16;
        Long s = SAMPLERS.get(key);
        if (s != null) return s;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int filter = (flags & LINEAR) != 0 ? VK12.VK_FILTER_LINEAR : VK12.VK_FILTER_NEAREST;
            int wrap = (flags & BORDER) != 0 ? VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER : (flags & CLAMP) != 0 ? VK12.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE : VK12.VK_SAMPLER_ADDRESS_MODE_REPEAT;
            VkSamplerCreateInfo i = VkSamplerCreateInfo.calloc(stack).sType$Default().minFilter(filter).magFilter(filter)
                    .mipmapMode((flags & MIP_NEAREST) != 0 || (flags & (LINEAR | MIP_LINEAR)) == 0 ? VK12.VK_SAMPLER_MIPMAP_MODE_NEAREST : VK12.VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(wrap).addressModeV(wrap).addressModeW(wrap).maxLod((flags & MIPMAP) != 0 ? VK12.VK_LOD_CLAMP_NONE : 0).mipLodBias(finer * -.125f)
                    .compareEnable((flags & COMPARE) != 0).compareOp(VK12.VK_COMPARE_OP_LESS_OR_EQUAL).borderColor(VK12.VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE);
            LongBuffer out = stack.callocLong(1);
            check(VK12.vkCreateSampler(dev, i, null, out));
            SAMPLERS.put(key, out.get(0));
            return out.get(0);
        }
    }

    /** The game quits. Everything kept for good goes with the last things the encoder gives back. */
    public static void end() {
        if (dev == null) return;
        LandTags.clear();
        RING.close();
        Distance.end();
        Passes.end();
        Sets.end();
        Geometry.end();
        Program.end();
        for (long s : SAMPLERS.values()) later(() -> VK12.vkDestroySampler(dev, s, null));
        SAMPLERS.clear();
    }

    static void copy(java.nio.ByteBuffer from, long to) {
        MemoryUtil.memCopy(MemoryUtil.memAddress(from), to, from.remaining());
    }

    static void copy(byte[] from, long to) {
        MemoryUtil.memByteBuffer(to, from.length).put(from);
    }
}

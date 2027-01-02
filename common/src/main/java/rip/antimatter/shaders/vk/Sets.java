package rip.antimatter.shaders.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

/** Descriptor sets: some for one submit, some that stay until everything of a kind is dropped. */
final class Sets {
    private final List<Long> pools = new ArrayList<>();
    private int at;

    private static long pool() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var s = VkDescriptorPoolSize.calloc(6, stack);
            s.get(0).type(VK12.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(4096);
            s.get(1).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).descriptorCount(1024);
            s.get(2).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER).descriptorCount(512);
            s.get(3).type(VK12.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1024);
            s.get(4).type(VK12.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(512);
            s.get(5).type(VK12.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(512);
            LongBuffer out = stack.callocLong(1);
            Gpu.check(VK12.vkCreateDescriptorPool(Gpu.dev, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(512).pPoolSizes(s), null, out));
            return out.get(0);
        }
    }

    long allocate(long layout) {
        while (true) {
            if (at == pools.size()) pools.add(pool());
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer out = stack.callocLong(1);
                int r = VK12.vkAllocateDescriptorSets(Gpu.dev, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pools.get(at)).pSetLayouts(stack.longs(layout)), out);
                if (r == 0) return out.get(0);
                if (r != -1000069000 && r != -12) Gpu.check(r);
                at++;
            }
        }
    }

    /** Everything allocated here is free again. Only when the graphics card is done with it. */
    void reset() {
        for (int i = 0; i <= Math.min(at, pools.size() - 1); i++) VK12.vkResetDescriptorPool(Gpu.dev, pools.get(i), 0);
        at = 0;
    }

    /** All pools go away once the card is done. */
    void close() {
        for (long p : pools) Gpu.later(() -> VK12.vkDestroyDescriptorPool(Gpu.dev, p, null));
        pools.clear();
        at = 0;
    }

    // ---- sets of one submit

    private static final Sets[] FRAME = {new Sets(), new Sets(), new Sets()};
    private static final long[] OF = {-1, -1, -1};
    private static int slot;

    static void end() {
        for (Sets s : FRAME) s.close();
    }

    /** A set for what is recorded now. */
    static long once(long layout) {
        long now = Gpu.submit();
        if (OF[slot] != now) {
            slot = (slot + 1) % 3;
            OF[slot] = now;
            FRAME[slot].reset();
        }
        return FRAME[slot].allocate(layout);
    }
}

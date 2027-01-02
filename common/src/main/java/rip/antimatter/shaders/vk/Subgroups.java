package rip.antimatter.shaders.vk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceSubgroupProperties;

import java.util.ArrayList;
import java.util.List;

/** What the graphics card can do across the invocations of a subgroup, by the names OpenGL has for it. */
public final class Subgroups {
    /** In the order of the bits of VkSubgroupFeatureFlagBits. */
    private static final String[] NAMES = {"basic", "vote", "arithmetic", "ballot", "shuffle", "shuffle_relative", "clustered", "quad"};

    private Subgroups() {
    }

    /** GL_KHR_shader_subgroup_* for what works in fragment and compute shaders, and GL_KHR_shader_subgroup when all that packs use is there. */
    public static List<String> extensions() {
        if (Gpu.missing() != null) return List.of();
        List<String> out = new ArrayList<>();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceSubgroupProperties s = VkPhysicalDeviceSubgroupProperties.calloc(stack).sType$Default();
            VK11.vkGetPhysicalDeviceProperties2(Gpu.dev.getPhysicalDevice(), VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(s));
            int stages = VK11.VK_SHADER_STAGE_FRAGMENT_BIT | VK11.VK_SHADER_STAGE_COMPUTE_BIT, all = 0b101111;
            if ((s.supportedStages() & stages) != stages) return out;
            for (int i = 0; i < NAMES.length; i++) {
                if ((s.supportedOperations() & 1 << i) != 0) out.add("GL_KHR_shader_subgroup_" + NAMES[i]);
            }
            if ((s.supportedOperations() & all) == all) out.add("GL_KHR_shader_subgroup");
        }
        return out;
    }
}

package rip.antimatter.shaders.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;

/** What the game's command encoder tells (mixin/vk/EncoderMixin). */
public interface EncoderAccess {
    VulkanDevice antimatterShaders$device();

    long antimatterShaders$submit();
}

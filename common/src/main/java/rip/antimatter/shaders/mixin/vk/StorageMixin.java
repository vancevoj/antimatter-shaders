package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import org.lwjgl.vulkan.VK12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Vertex buffers can be read as plain memory: a corner finds the other three of its quad. */
@Mixin(VulkanConst.class)
abstract class StorageMixin {
    @ModifyReturnValue(method = "bufferUsageToVk", at = @At("RETURN"))
    private static int antimatterShaders$read(int vk, int usage) {
        return (usage & GpuBuffer.USAGE_VERTEX) != 0 ? vk | VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT : vk;
    }
}

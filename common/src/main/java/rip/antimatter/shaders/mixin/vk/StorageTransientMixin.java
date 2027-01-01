package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import org.lwjgl.vulkan.VK12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** The same for memory that lives for a frame (the crowd's vertices). */
@Mixin(VulkanTransientMemory.class)
abstract class StorageTransientMixin {
    @ModifyConstant(method = "*", constant = @Constant(intValue = 471))
    private int antimatterShaders$read(int usage) {
        return usage | VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
    }
}

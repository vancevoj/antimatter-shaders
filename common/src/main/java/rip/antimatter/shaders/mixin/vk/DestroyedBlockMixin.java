package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanTransientMemory;
import rip.antimatter.shaders.vk.Destroyed;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The same for the big buffers that short lived ones are cut from. */
@Mixin(VulkanTransientMemory.class)
abstract class DestroyedBlockMixin {
    @WrapOperation(method = "freeVulkanBlock", at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/vma/Vma;vmaDestroyBuffer(JJJ)V"))
    private void antimatterShaders$gone(long allocator, long buffer, long allocation, Operation<Void> original) {
        Destroyed.gone(buffer);
        original.call(allocator, buffer, allocation);
    }
}

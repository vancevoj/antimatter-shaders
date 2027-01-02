package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import rip.antimatter.shaders.vk.Destroyed;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A buffer's number is free again: no descriptor set may go on naming it. */
@Mixin(targets = "com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer$Direct")
abstract class DestroyedBufferMixin {
    @WrapOperation(method = "destroy", at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/vma/Vma;vmaDestroyBuffer(JJJ)V"))
    private void antimatterShaders$gone(long allocator, long buffer, long allocation, Operation<Void> original) {
        Destroyed.gone(buffer);
        original.call(allocator, buffer, allocation);
    }
}

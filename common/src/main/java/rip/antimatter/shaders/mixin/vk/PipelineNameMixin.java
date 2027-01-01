package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import rip.antimatter.shaders.vk.PipelineName;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VulkanRenderPipeline.class)
abstract class PipelineNameMixin implements PipelineName {
    @Unique private String antimatterShaders$name;

    @Override
    public String antimatterShaders$name() {
        return antimatterShaders$name;
    }

    @Override
    public void antimatterShaders$name(String name) {
        antimatterShaders$name = name;
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private static void antimatterShaders$named(VulkanDevice device, CompiledRenderPipeline.CreateInfo info, CallbackInfoReturnable<VulkanRenderPipeline> ci) {
        ((PipelineName) (Object) ci.getReturnValue()).antimatterShaders$name(info.name());
    }
}

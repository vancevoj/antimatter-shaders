package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.pipeline.PipelineBuilder;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import rip.antimatter.shaders.vk.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Remembers what every pipeline was described with. */
@Mixin(PipelineBuilder.class)
abstract class PipelineSourceMixin {
    @Inject(method = "generateBackendCreateInfo", at = @At("HEAD"))
    private void antimatterShaders$source(RenderPipeline pipeline, RenderPassLayout.Subpass subpass, ShaderSource source, CallbackInfoReturnable<CompiledRenderPipeline.CreateInfo> ci) {
        Level.pipeline(pipeline);
    }
}

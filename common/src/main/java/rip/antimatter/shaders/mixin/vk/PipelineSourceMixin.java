package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.frontend.shaders.PipelineBuilder;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import rip.antimatter.shaders.vk.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Remembers what every pipeline was described with. */
@Mixin(PipelineBuilder.class)
abstract class PipelineSourceMixin {
    @Inject(method = "generateBackendCreateInfo", at = @At("HEAD"))
    private void antimatterShaders$source(RenderPipeline pipeline, ShaderSource source, it.unimi.dsi.fastutil.objects.ReferenceArrayList<?> stages, it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<String> names, CallbackInfoReturnable<BackendRenderPipeline.CreateInfo> ci) {
        Level.pipeline(pipeline);
    }
}

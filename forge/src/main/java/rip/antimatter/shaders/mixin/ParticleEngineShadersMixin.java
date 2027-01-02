package rip.antimatter.shaders.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import rip.antimatter.shaders.render.Draw;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Particles draw with gbuffers_particles, translucent particle types with gbuffers_particles_translucent. */
@Mixin(ParticleEngine.class)
abstract class ParticleEngineShadersMixin {
    @Unique
    private static final String RENDER = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;)V";
    @Unique
    private static int antimatterShaders$prevPhase;
    @Unique
    private static String antimatterShaders$labBack;

    @Inject(method = RENDER, at = @At("HEAD"))
    private void antimatterShaders$enter(CallbackInfo ci) {
        if (Draw.on) {
            antimatterShaders$prevPhase = Draw.phase;
            Draw.phase = Draw.PARTICLES;
            if (rip.antimatter.shaders.render.GpuPasses.ON) antimatterShaders$labBack = rip.antimatter.shaders.render.GpuPasses.mark("particles");
        }
    }

    @Inject(method = RENDER, at = @At("RETURN"))
    private void antimatterShaders$exit(CallbackInfo ci) {
        if (Draw.on && Draw.phase == Draw.PARTICLES) {
            Draw.phase = antimatterShaders$prevPhase;
            Draw.particleTranslucent = false;
            if (rip.antimatter.shaders.render.GpuPasses.ON && antimatterShaders$labBack != null) rip.antimatter.shaders.render.GpuPasses.mark(antimatterShaders$labBack);
        }
    }

    /** The shader is set before the type begins: it is asked for again once the type's translucency is known. */
    @Inject(method = RENDER, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleRenderType;begin(Lcom/mojang/blaze3d/vertex/BufferBuilder;Lnet/minecraft/client/renderer/texture/TextureManager;)V"))
    private void antimatterShaders$type(CallbackInfo ci, @Local ParticleRenderType type) {
        if (Draw.on && Draw.phase == Draw.PARTICLES) {
            Draw.particleTranslucent = rip.antimatter.shaders.plain.ParticlePass.blended(type);
            RenderSystem.setShader(GameRenderer::getParticleShader);
        }
    }
}

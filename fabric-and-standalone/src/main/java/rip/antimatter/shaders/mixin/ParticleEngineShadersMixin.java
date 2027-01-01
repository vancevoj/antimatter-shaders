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
    private static final String RENDER = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;F)V";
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
    @Inject(method = RENDER, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleRenderType;begin(Lcom/mojang/blaze3d/vertex/Tesselator;Lnet/minecraft/client/renderer/texture/TextureManager;)Lcom/mojang/blaze3d/vertex/BufferBuilder;"))
    private void antimatterShaders$type(CallbackInfo ci, @Local ParticleRenderType type) {
        if (Draw.on && Draw.phase == Draw.PARTICLES) {
            Draw.particleTranslucent = type != ParticleRenderType.PARTICLE_SHEET_OPAQUE && type != ParticleRenderType.PARTICLE_SHEET_LIT;
            RenderSystem.setShader(GameRenderer::getParticleShader);
        }
    }
}

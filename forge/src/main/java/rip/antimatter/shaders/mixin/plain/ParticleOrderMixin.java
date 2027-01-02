package rip.antimatter.shaders.mixin.plain;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.plain.ParticlePass;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.Pipeline;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** particles.ordering: with a pack, solid particles are drawn before translucent terrain and the deferred passes, the rest after. */
@Mixin(LevelRenderer.class)
abstract class ParticleOrderMixin {
    @Unique
    private static int antimatterShaders$order() {
        Pipeline p = Draw.on ? Shaders.frame() : null;
        return p == null ? -1 : p.particleOrdering;
    }

    /** The pose stack is the level's: it holds the camera's rotation unless Antimatter keeps that in the model view matrix. */
    @Inject(method = "renderLevel", at = @At(value = "CONSTANT", args = "stringValue=translucent", ordinal = 1))
    private void antimatterShaders$before(PoseStack pose, float partial, long nanos, boolean outline, Camera camera, GameRenderer renderer, LightTexture light, Matrix4f projection, CallbackInfo ci) {
        int order = antimatterShaders$order();
        if (order != Pipeline.PARTICLES_MIXED && order != Pipeline.PARTICLES_BEFORE) return;
        Minecraft mc = Minecraft.getInstance();
        ParticlePass.now = order == Pipeline.PARTICLES_MIXED ? ParticlePass.SOLID : ParticlePass.ALL;
        try {
            mc.particleEngine.render(pose, mc.renderBuffers().bufferSource(), light, camera, partial);
        } finally {
            ParticlePass.now = ParticlePass.ALL;
        }
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;)V", ordinal = 1))
    private void antimatterShaders$after(ParticleEngine engine, PoseStack pose, MultiBufferSource.BufferSource buffers, LightTexture light, Camera camera, float partial, net.minecraft.client.renderer.culling.Frustum frustum, Operation<Void> original) {
        int order = antimatterShaders$order();
        if (order == Pipeline.PARTICLES_BEFORE) return;
        ParticlePass.now = order == Pipeline.PARTICLES_MIXED ? ParticlePass.BLENDED : ParticlePass.ALL;
        try {
            original.call(engine, pose, buffers, light, camera, partial, frustum);
        } finally {
            ParticlePass.now = ParticlePass.ALL;
        }
    }
}

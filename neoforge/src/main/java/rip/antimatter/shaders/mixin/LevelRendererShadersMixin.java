package rip.antimatter.shaders.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.Pipeline;
import rip.antimatter.shaders.render.Roles;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.Predicate;

/**
 * The level render's frame points: start, after vanilla's clear, before each terrain layer; the sky, weather and
 * particle passes as {@link Draw} phases (their shaders are shared with the GUI or with each other), the sky draws'
 * render stages, and shaders.properties particles.ordering, sun, moon, sky, stars and weather.
 */
@Mixin(value = LevelRenderer.class, priority = 500)
abstract class LevelRendererShadersMixin {
    /** shaders.properties clouds=off: no vanilla (or Antimatter) clouds while the pack is on. */
    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$clouds(CallbackInfo ci) {
        if (Shaders.cloudsOff()) {
            ci.cancel();
        }
    }

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void antimatterShaders$begin(DeltaTracker delta, boolean outline, Camera camera, GameRenderer gameRenderer,
                                         LightTexture light, Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        Shaders.beginLevel(camera, view, projection, delta.getGameTimeDeltaPartialTick(false));
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V", shift = At.Shift.AFTER))
    private void antimatterShaders$cleared(DeltaTracker delta, boolean outline, Camera camera, GameRenderer gameRenderer,
                                           LightTexture light, Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        Shaders.afterClear();
    }

    /** Each entity of the level's loop starts with no scope open. */
    @Inject(method = "renderEntity", at = @At("HEAD"))
    private void antimatterShaders$entityTop(CallbackInfo ci) {
        if (Draw.on) {
            Draw.topLevel();
        }
    }

    /** Each block entity of the level's loops starts with no scope open. */
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher;render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V"), require = 0)
    private void antimatterShaders$blockEntityTop(CallbackInfo ci) {
        if (Draw.on) {
            Draw.topLevel();
        }
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void antimatterShaders$layer(RenderType type, double x, double y, double z, Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        Shaders.beforeLayer(type);
    }

    /** After a terrain layer. */
    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void antimatterShaders$layerDone(RenderType type, double x, double y, double z, Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        Shaders.afterLayer();
    }

    @Unique
    private static final Predicate<ParticleRenderType> ANTIMATTER_SHADERS$ALL = t -> true;

    @Unique
    private static int antimatterShaders$skyPrev;

    /** The sky pass: the position shaders are the pack's sky programs only in here (vanilla set the shader before the call). */
    @Inject(method = "renderSky", at = @At("HEAD"))
    private void antimatterShaders$skyEnter(CallbackInfo ci) {
        if (Draw.on) {
            Shaders.beforeSky();
            antimatterShaders$skyPrev = Draw.phase;
            Draw.phase = Draw.SKY;
            if (rip.antimatter.shaders.render.GpuPasses.ON) rip.antimatter.shaders.render.GpuPasses.mark("sky");
            RenderSystem.setShader(GameRenderer::getPositionShader);
        }
    }

    @Inject(method = "renderSky", at = @At("RETURN"))
    private void antimatterShaders$skyExit(CallbackInfo ci) {
        if (Draw.on && Draw.phase == Draw.SKY) {
            Draw.phase = antimatterShaders$skyPrev;
            Draw.skyStage = -1;
            if (rip.antimatter.shaders.render.GpuPasses.ON) rip.antimatter.shaders.render.GpuPasses.mark("world_other");
        }
    }

    @Unique
    private static void antimatterShaders$skyBuffer(int stage, boolean on, VertexBuffer buffer, Matrix4f modelView, Matrix4f projection,
                                                    ShaderInstance shader, Operation<Void> original) {
        if (!Draw.on || Draw.phase != Draw.SKY) {
            original.call(buffer, modelView, projection, shader);
            return;
        }
        if (on) {
            Draw.skyStage = stage;
            try {
                original.call(buffer, modelView, projection, shader);
            } finally {
                Draw.skyStage = -1;
            }
        }
    }

    @Unique
    private static void antimatterShaders$skyMesh(int stage, boolean on, MeshData mesh, Operation<Void> original) {
        if (!Draw.on || Draw.phase != Draw.SKY) {
            original.call(mesh);
            return;
        }
        if (!on) {
            mesh.close();
            return;
        }
        Draw.skyStage = stage;
        try {
            original.call(mesh);
        } finally {
            Draw.skyStage = -1;
        }
    }

    @Unique
    private static Pipeline antimatterShaders$frame() {
        Pipeline p = Shaders.frame();
        return p;
    }

    @WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lnet/minecraft/client/renderer/ShaderInstance;)V", ordinal = 0), require = 0)
    private void antimatterShaders$skyDisc(VertexBuffer buffer, Matrix4f modelView, Matrix4f projection, ShaderInstance shader, Operation<Void> original) {
        Pipeline p = antimatterShaders$frame();
        antimatterShaders$skyBuffer(Roles.ST_SKY, p == null || p.sky, buffer, modelView, projection, shader, original);
        if (p != null && p.sky && !rip.antimatter.shaders.render.Horizon.OFF && Draw.on && Draw.phase == Draw.SKY
                && shader instanceof rip.antimatter.shaders.render.PackInstance) {
            // the lower sky vanilla's disc leaves out: the pack's sky program there too (no band at the horizon)
            Draw.skyStage = Roles.ST_SKY;
            try {
                rip.antimatter.shaders.render.Horizon.draw(modelView, projection, shader);
            } finally {
                Draw.skyStage = -1;
            }
            buffer.bind(); // vanilla unbinds after its own draw
        }
    }

    @WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lnet/minecraft/client/renderer/ShaderInstance;)V", ordinal = 1), require = 0)
    private void antimatterShaders$stars(VertexBuffer buffer, Matrix4f modelView, Matrix4f projection, ShaderInstance shader, Operation<Void> original) {
        Pipeline p = antimatterShaders$frame();
        antimatterShaders$skyBuffer(Roles.ST_STARS, p == null || p.stars, buffer, modelView, projection, shader, original);
    }

    @WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lnet/minecraft/client/renderer/ShaderInstance;)V", ordinal = 2), require = 0)
    private void antimatterShaders$void(VertexBuffer buffer, Matrix4f modelView, Matrix4f projection, ShaderInstance shader, Operation<Void> original) {
        Pipeline p = antimatterShaders$frame();
        antimatterShaders$skyBuffer(Roles.ST_VOID, p == null || p.sky, buffer, modelView, projection, shader, original);
    }

    @WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/BufferUploader;drawWithShader(Lcom/mojang/blaze3d/vertex/MeshData;)V", ordinal = 0), require = 0)
    private void antimatterShaders$sunset(MeshData mesh, Operation<Void> original) {
        Pipeline p = antimatterShaders$frame();
        antimatterShaders$skyMesh(Roles.ST_SUNSET, p == null || p.sky, mesh, original);
    }

    @WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/BufferUploader;drawWithShader(Lcom/mojang/blaze3d/vertex/MeshData;)V", ordinal = 1), require = 0)
    private void antimatterShaders$sun(MeshData mesh, Operation<Void> original) {
        Pipeline p = antimatterShaders$frame();
        antimatterShaders$skyMesh(Roles.ST_SUN, p == null || p.sun, mesh, original);
    }

    @WrapOperation(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/BufferUploader;drawWithShader(Lcom/mojang/blaze3d/vertex/MeshData;)V", ordinal = 2), require = 0)
    private void antimatterShaders$moon(MeshData mesh, Operation<Void> original) {
        Pipeline p = antimatterShaders$frame();
        antimatterShaders$skyMesh(Roles.ST_MOON, p == null || p.moon, mesh, original);
    }

    /**
     * The celestial sphere turns by the pack's sunPathRotation (about Z, between vanilla's turn to the east and the time
     * of day), as sunPosition and the shadow light already do: the sun, moon and stars sit where the pack expects them.
     */
    @Inject(method = "renderSky", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;mulPose(Lorg/joml/Quaternionf;)V", ordinal = 4), require = 0)
    private void antimatterShaders$sunPath(CallbackInfo ci, @Local PoseStack poseStack) {
        if (Draw.on && Draw.phase == Draw.SKY) {
            Pipeline p = Shaders.frame();
            if (p != null && p.state.sunPathRotation != 0f) {
                poseStack.mulPose(com.mojang.math.Axis.ZP.rotationDegrees(p.state.sunPathRotation));
            }
        }
    }

    @Inject(method = "renderEndSky", at = @At("HEAD"), require = 0)
    private void antimatterShaders$endSky(CallbackInfo ci) {
        if (Draw.on && Draw.phase == Draw.SKY) {
            Draw.skyStage = Roles.ST_CUSTOM_SKY;
        }
    }

    /** Rain and snow: gbuffers_weather (the particle shader is shared), or nothing with weather=false. */
    @Inject(method = "renderSnowAndRain", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$weatherEnter(CallbackInfo ci) {
        Pipeline p = Draw.on ? Shaders.frame() : null;
        if (p == null) {
            return;
        }
        if (!p.weather) {
            ci.cancel();
            return;
        }
        Draw.phase = Draw.WEATHER;
        if (rip.antimatter.shaders.render.GpuPasses.ON) rip.antimatter.shaders.render.GpuPasses.mark("weather");
    }

    @Inject(method = "renderSnowAndRain", at = @At("RETURN"))
    private void antimatterShaders$weatherExit(CallbackInfo ci) {
        if (Draw.on && Draw.phase == Draw.WEATHER) {
            Draw.phase = Draw.WORLD;
            if (rip.antimatter.shaders.render.GpuPasses.ON) rip.antimatter.shaders.render.GpuPasses.mark("world_other");
        }
    }

    /** particles.ordering, Fancy path: this call runs before translucent terrain (where the deferred passes run). */
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V", ordinal = 1), require = 0)
    private void antimatterShaders$particlesBefore(ParticleEngine engine, LightTexture light, Camera camera, float partialTick, Frustum frustum,
                                                   Predicate<ParticleRenderType> types, Operation<Void> original) {
        Pipeline p = Draw.on ? Shaders.frame() : null;
        int order = p == null ? Pipeline.PARTICLES_MIXED : p.particleOrdering;
        if (order == Pipeline.PARTICLES_MIXED) {
            original.call(engine, light, camera, partialTick, frustum, types);
        } else if (order == Pipeline.PARTICLES_BEFORE) {
            original.call(engine, light, camera, partialTick, frustum, ANTIMATTER_SHADERS$ALL);
        }
    }

    /** particles.ordering, Fancy path: this call runs after translucent terrain. */
    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/particle/ParticleEngine;render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V", ordinal = 2), require = 0)
    private void antimatterShaders$particlesAfter(ParticleEngine engine, LightTexture light, Camera camera, float partialTick, Frustum frustum,
                                                  Predicate<ParticleRenderType> types, Operation<Void> original) {
        Pipeline p = Draw.on ? Shaders.frame() : null;
        int order = p == null ? Pipeline.PARTICLES_MIXED : p.particleOrdering;
        if (order == Pipeline.PARTICLES_MIXED) {
            original.call(engine, light, camera, partialTick, frustum, types);
        } else if (order == Pipeline.PARTICLES_AFTER) {
            original.call(engine, light, camera, partialTick, frustum, ANTIMATTER_SHADERS$ALL);
        }
    }
}

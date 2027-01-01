package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.render.Draw;
import rip.antimatter.shaders.render.Pipeline;
import rip.antimatter.api.ShaderBridge;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * An entity's vertices (body, layers, held items, fire, shadow) are written under its tag: its entityId, glowing or
 * not. Plain head and return hooks (nothing allocated per entity); applied after other mods' hooks (priority), so one
 * that cancels the render first leaves no scope open, and the level's loop closes any scope left open anyway.
 */
@Mixin(value = EntityRenderDispatcher.class, priority = 1100)
abstract class EntityRenderDispatcherShadersMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void antimatterShaders$enter(Entity entity, double x, double y, double z, float yaw, float partialTicks,
                                         com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                         int light, CallbackInfo ci) {
        if (Draw.on && !ShaderBridge.recording(buffer)) { // recorded for later: the tag comes with the draw, and this may be another core
            Pipeline p = Shaders.frame();
            if (p != null) {
                Draw.enter(p.entityTag(entity));
            } else {
                Draw.enter(Draw.NO_TAG);
            }
        }
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void antimatterShaders$exit(Entity entity, double x, double y, double z, float yaw, float partialTicks,
                                        com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                        int light, CallbackInfo ci) {
        if (Draw.on && !ShaderBridge.recording(buffer)) {
            Draw.exit();
        }
    }
}

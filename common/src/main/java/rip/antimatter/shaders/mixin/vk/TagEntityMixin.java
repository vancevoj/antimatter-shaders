package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What an entity notes down is its own. Called by the game and by every core of the crowd. */
@Mixin(EntityRenderDispatcher.class)
abstract class TagEntityMixin {
    @Inject(method = "submit", at = @At("HEAD"))
    private void antimatterShaders$enter(EntityRenderState state, CameraRenderState camera, double x, double y, double z, PoseStack poses, SubmitNodeCollector out, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.entity(state);
    }

    @Inject(method = "submit", at = @At("RETURN"))
    private void antimatterShaders$leave(EntityRenderState state, CameraRenderState camera, double x, double y, double z, PoseStack poses, SubmitNodeCollector out, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.leave();
    }
}

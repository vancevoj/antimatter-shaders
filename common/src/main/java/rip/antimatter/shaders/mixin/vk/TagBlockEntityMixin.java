package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What a block entity notes down is its own. */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class TagBlockEntityMixin {
    @Inject(method = "submit", at = @At("HEAD"))
    private void antimatterShaders$enter(BlockEntityRenderState state, PoseStack poses, SubmitNodeCollector out, CameraRenderState camera, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.block(state);
    }

    @Inject(method = "submit", at = @At("RETURN"))
    private void antimatterShaders$leave(BlockEntityRenderState state, PoseStack poses, SubmitNodeCollector out, CameraRenderState camera, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.leave();
    }
}

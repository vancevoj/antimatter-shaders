package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.sugar.Local;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MovingBlockFeatureRenderer.class)
abstract class BuildMovingMixin {
    @Inject(method = "buildGroup", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;setIdentity()V"))
    private void antimatterShaders$whose(CallbackInfo ci, @Local MovingBlockFeatureRenderer.Submit s) {
        if (Tagging.tagger != null) Tags.building(((Tags.Noted) s.movingBlockRenderState()).antimatterShaders$tag(), false);
    }

    @Inject(method = "buildGroup", at = @At("RETURN"))
    private void antimatterShaders$done(CallbackInfo ci) {
        Tagging.building = 0;
    }
}

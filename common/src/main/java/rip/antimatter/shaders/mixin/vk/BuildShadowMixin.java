package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.ShadowFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** And the round shadow under it. */
@Mixin(ShadowFeatureRenderer.class)
abstract class BuildShadowMixin {
    @Inject(method = "buildGroup", at = @At("HEAD"))
    private void antimatterShaders$whose(CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.shadows();
    }

    @Inject(method = "buildGroup", at = @At("RETURN"))
    private void antimatterShaders$done(CallbackInfo ci) {
        Tagging.building = 0;
    }
}

package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.sugar.Local;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TextFeatureRenderer.class)
abstract class BuildTextMixin {
    @Inject(method = "buildGroup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$Submit;pose()Lorg/joml/Matrix4fc;"))
    private void antimatterShaders$whose(CallbackInfo ci, @Local TextFeatureRenderer.Submit s) {
        if (Tagging.tagger != null) Tags.building(((Tags.Noted) (Object) s).antimatterShaders$tag(), false);
    }

    @Inject(method = "buildGroup", at = @At("RETURN"))
    private void antimatterShaders$done(CallbackInfo ci) {
        Tagging.building = 0;
    }
}

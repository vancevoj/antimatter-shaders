package rip.antimatter.shaders.mixin.vk;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.CustomFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CustomFeatureRenderer.class)
abstract class BuildCustomMixin {
    @Inject(method = "buildGroup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/CustomFeatureRenderer$Submit;renderType()Lnet/minecraft/client/renderer/rendertype/RenderType;"))
    private void antimatterShaders$whose(CallbackInfo ci, @Local CustomFeatureRenderer.Submit s) {
        if (Tagging.tagger != null) Tags.building(Tags.bitsOf(s.customGeometryRenderer()), s.renderType().format() == DefaultVertexFormat.ENTITY);
    }

    @Inject(method = "buildGroup", at = @At("RETURN"))
    private void antimatterShaders$done(CallbackInfo ci) {
        Tagging.building = 0;
    }
}

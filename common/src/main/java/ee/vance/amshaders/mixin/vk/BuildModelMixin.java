package ee.vance.amshaders.mixin.vk;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import ee.vance.amshaders.vk.Tags;
import ee.vance.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ModelFeatureRenderer.class)
abstract class BuildModelMixin {
    @Inject(method = "prepareModel", at = @At("HEAD"))
    private void antimatterShaders$whose(ModelFeatureRenderer.Submit<?> s, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.building(s.overlayCoords(), s.renderType().format() == DefaultVertexFormat.ENTITY);
    }

    @Inject(method = "prepareModel", at = @At("RETURN"))
    private void antimatterShaders$done(ModelFeatureRenderer.Submit<?> s, CallbackInfo ci) {
        Tagging.building = 0;
    }
}

package ee.vance.amshaders.mixin.vk;

import ee.vance.amshaders.vk.Tags;
import ee.vance.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemFeatureRenderer.class)
abstract class BuildItemMixin {
    @Inject(method = "prepareMainSubmit", at = @At("HEAD"))
    private void antimatterShaders$whose(ItemFeatureRenderer.Submit s, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.building(s.overlayCoords(), true);
    }

    @Inject(method = "prepareMainSubmit", at = @At("RETURN"))
    private void antimatterShaders$done(ItemFeatureRenderer.Submit s, CallbackInfo ci) {
        Tagging.building = 0;
    }
}

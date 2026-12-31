package ee.vance.amshaders.mixin.vk;

import ee.vance.amshaders.vk.Tags;
import ee.vance.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.FlameFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Packs know the fire on an entity as something of its own. */
@Mixin(FlameFeatureRenderer.class)
abstract class BuildFlameMixin {
    @Inject(method = "buildGroup", at = @At("HEAD"))
    private void antimatterShaders$whose(CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.flames();
    }

    @Inject(method = "buildGroup", at = @At("RETURN"))
    private void antimatterShaders$done(CallbackInfo ci) {
        Tagging.building = 0;
    }
}

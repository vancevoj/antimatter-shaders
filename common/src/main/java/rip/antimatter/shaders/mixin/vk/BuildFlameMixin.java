package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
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

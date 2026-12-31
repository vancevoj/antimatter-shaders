package ee.vance.amshaders.mixin;

import ee.vance.amshaders.Shaders;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep the layer, visibility updates and all mod events even on a sample hit. */
@Mixin(targets = "ee.vance.antimatter.terrain.TerrainGl", remap = false)
abstract class TerrainSampleMixin {
    @Inject(method = "multiDrawIndirect", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void antimatterShaders$terrainSample(CallbackInfo ci) {
        if (Shaders.terrainSampleDrawn()) ci.cancel();
    }
}

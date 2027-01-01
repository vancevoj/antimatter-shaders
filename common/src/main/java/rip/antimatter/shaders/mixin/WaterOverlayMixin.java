package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** underwaterOverlay=false: no underwater texture of the game over the screen while the pack is on. */
@Mixin(ScreenEffectRenderer.class)
abstract class WaterOverlayMixin {
    @Inject(method = "submitWater", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$water(CallbackInfo ci) {
        if (Shaders.packFlagOff("underwaterOverlay")) ci.cancel();
    }
}

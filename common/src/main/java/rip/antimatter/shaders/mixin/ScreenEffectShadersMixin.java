package rip.antimatter.shaders.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.Shaders;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ScreenEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** shaders.properties underwaterOverlay=false: no vanilla underwater texture over the screen while the pack is on. */
@Mixin(ScreenEffectRenderer.class)
abstract class ScreenEffectShadersMixin {
    @Inject(method = "renderWater", at = @At("HEAD"), cancellable = true, require = 0)
    private static void antimatterShaders$water(Minecraft mc, PoseStack poseStack, CallbackInfo ci) {
        if (Shaders.packFlagOff("underwaterOverlay")) {
            ci.cancel();
        }
    }
}

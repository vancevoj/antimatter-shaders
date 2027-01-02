package rip.antimatter.shaders.mixin.vk;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import rip.antimatter.shaders.vk.Hand;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The pack has drawn the hand already. */
@Mixin(GameRenderer.class)
abstract class HandGameMixin {
    @Inject(method = "renderItemInHand", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$drawn(CameraRenderState camera, PlayerRenderState player, GpuTextureView depth, CallbackInfo ci) {
        if (Hand.taken()) ci.cancel();
    }
}

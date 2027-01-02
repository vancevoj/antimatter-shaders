package rip.antimatter.shaders.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import rip.antimatter.shaders.Shaders;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * While the pack renders the world, binding the main target for drawing binds the pack's gbuffers framebuffer. With a
 * render scale below 1, other targets bound without a viewport get their own, and a copy of the main depth copies the
 * pack's scaled world depth.
 */
@Mixin(RenderTarget.class)
abstract class RenderTargetShadersMixin {
    @Inject(method = "_bindWrite", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$bindWrite(boolean setViewport, CallbackInfo ci) {
        if (Shaders.redirectMain((RenderTarget) (Object) this, setViewport)) {
            ci.cancel();
        }
    }

    @Inject(method = "_bindWrite", at = @At("RETURN"))
    private void antimatterShaders$boundWrite(boolean setViewport, CallbackInfo ci) {
        Shaders.afterBindWrite((RenderTarget) (Object) this, setViewport);
    }

    @Inject(method = "copyDepthFrom", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$copyDepth(RenderTarget from, CallbackInfo ci) {
        if (Shaders.copyDepthFrom((RenderTarget) (Object) this, from)) {
            ci.cancel();
        }
    }

    /** The main target's textures were made again: the pack's framebuffers holding its old depth must go. */
    @Inject(method = "createBuffers", at = @At("TAIL"))
    private void antimatterShaders$recreated(int width, int height, boolean clearError, CallbackInfo ci) {
        if ((Object) this == Minecraft.getInstance().getMainRenderTarget()) {
            Shaders.mainTargetRecreated();
        }
    }
}

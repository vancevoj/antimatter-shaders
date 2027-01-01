package rip.antimatter.shaders.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import rip.antimatter.shaders.render.Blending;
import rip.antimatter.shaders.render.FullSize;
import rip.antimatter.shaders.render.Pipeline;
import rip.antimatter.shaders.render.ShadowTiles;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Any framebuffer bind ends "a pack framebuffer is bound" (whoever binds one owns what is drawn next) and is followed.
 * Program binds, draws and clears feed the shadow tile guard (a static check outside the live caster window).
 */
@Mixin(value = GlStateManager.class, remap = false)
abstract class GlStateManagerShadersMixin {
    @Inject(method = "_glBindFramebuffer", at = @At("HEAD"))
    private static void antimatterShaders$bind(int target, int framebuffer, CallbackInfo ci) {
        Pipeline.packFboBound = false;
        if (target == 0x8D40 || target == 0x8CA9) { // GL_FRAMEBUFFER, GL_DRAW_FRAMEBUFFER
            Pipeline.boundDraw = framebuffer;
        }
    }

    @Inject(method = "_viewport", at = @At("RETURN"))
    private static void antimatterShaders$viewport(int x, int y, int w, int h, CallbackInfo ci) {
        FullSize.viewport(x, y, w, h);
    }

    @Inject(method = "_glUseProgram", at = @At("HEAD"))
    private static void antimatterShaders$useProgram(int program, CallbackInfo ci) {
        ShadowTiles.useProgram(program);
    }

    @Inject(method = "_drawElements", at = @At("HEAD"))
    private static void antimatterShaders$drawElements(int mode, int count, int type, long indices, CallbackInfo ci) {
        ShadowTiles.beforeDraw();
    }

    @Inject(method = "_enableBlend", at = @At("HEAD"))
    private static void antimatterShaders$blend(CallbackInfo ci) {
        Blending.game(true);
    }

    @Inject(method = "_disableBlend", at = @At("HEAD"))
    private static void antimatterShaders$noBlend(CallbackInfo ci) {
        Blending.game(false);
    }

    @Inject(method = "_blendFunc", at = @At("HEAD"))
    private static void antimatterShaders$blendFunc(int src, int dst, CallbackInfo ci) {
        Blending.game(src, dst, src, dst);
    }

    @Inject(method = "_blendFuncSeparate", at = @At("HEAD"))
    private static void antimatterShaders$blendFuncSeparate(int src, int dst, int srcAlpha, int dstAlpha, CallbackInfo ci) {
        Blending.game(src, dst, srcAlpha, dstAlpha);
    }

    @Inject(method = "_clear", at = @At("HEAD"))
    private static void antimatterShaders$clear(int mask, boolean checkError, CallbackInfo ci) {
        ShadowTiles.beforeClear();
    }
}

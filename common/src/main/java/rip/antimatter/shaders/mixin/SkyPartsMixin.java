package rip.antimatter.shaders.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import rip.antimatter.shaders.Shaders;
import rip.antimatter.shaders.vk.Moon;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** sun, moon, stars and sky of shaders.properties: parts of the game's sky the pack draws itself. */
@Mixin(SkyRenderer.class)
abstract class SkyPartsMixin {
    @Inject(method = "renderSun", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$sun(CallbackInfo ci) {
        if (Shaders.packFlagOff("sun")) ci.cancel();
    }

    @Inject(method = "renderMoon", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$moon(CallbackInfo ci) {
        if (Shaders.packFlagOff("moon")) ci.cancel();
        else Moon.now = true;
    }

    /** Sun and moon are drawn the same way; packs ask which of the two it is (MC_RENDER_STAGE_MOON). */
    @Inject(method = "renderMoon", at = @At("RETURN"))
    private void antimatterShaders$moonDone(CallbackInfo ci) {
        Moon.now = false;
    }

    /** The sky turns by the pack's sunPathRotation, between the game's turn to the east and the time of day, as the light and the shadows do. */
    @Inject(method = "renderSunMoonAndStars", at = @At(value = "INVOKE", ordinal = 0, shift = At.Shift.AFTER, target = "Lcom/mojang/blaze3d/vertex/PoseStack;rotateDegrees(Lcom/mojang/math/Axis;F)V"))
    private void antimatterShaders$path(CallbackInfo ci, @Local(argsOnly = true) PoseStack poses) {
        float turn = Shaders.sunPath();
        if (turn != 0) poses.rotateDegrees(Axis.ZP, turn);
    }

    @Inject(method = "renderStars", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$stars(CallbackInfo ci) {
        if (Shaders.packFlagOff("stars")) ci.cancel();
    }

    @Inject(method = {"renderSkyDisc", "renderSunriseAndSunset", "renderSkyOccluder"}, at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$sky(CallbackInfo ci) {
        if (Shaders.packFlagOff("sky")) ci.cancel();
    }
}

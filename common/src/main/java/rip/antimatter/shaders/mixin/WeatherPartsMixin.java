package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.client.renderer.state.level.WeatherRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** weather=false: the pack draws rain and snow itself. */
@Mixin(WeatherEffectRenderer.class)
abstract class WeatherPartsMixin {
    @Inject(method = "extractRenderState", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$weather(ClientLevel level, float partial, Vec3 camera, WeatherRenderState state, CallbackInfo ci) {
        if (Shaders.weatherOff(0)) ci.cancel(); // the state was emptied before
    }
}

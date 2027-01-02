package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** vignette=false: the pack draws its own (the game's darkens dark places a second time). */
@Mixin(Hud.class)
abstract class VignetteMixin {
    @Inject(method = "extractVignette", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$vignette(CallbackInfo ci) {
        if (Shaders.packFlagOff("vignette")) ci.cancel();
    }
}

package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** A pack replaces Fabulous graphics' transparency targets: the level renders as with Fancy while one is on. */
@Mixin(Minecraft.class)
abstract class MinecraftShadersMixin {
    @Inject(method = "useShaderTransparency", at = @At("HEAD"), cancellable = true)
    private static void antimatterShaders$noFabulous(CallbackInfoReturnable<Boolean> cir) {
        if (Shaders.active()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "runTick", at = @At("TAIL"))
    private void antimatterShaders$loading(boolean renderLevel, CallbackInfo ci) {
        Shaders.loading();
    }
}

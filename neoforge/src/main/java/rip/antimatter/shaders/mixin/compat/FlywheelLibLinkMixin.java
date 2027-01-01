package rip.antimatter.shaders.mixin.compat;

import rip.antimatter.shaders.compat.Flywheel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Flywheel's question to shader mods ("is a shader pack in use?"): yes while an OptiFine format pack is on, so its
 * backend is off and Create's parts draw through their block entity renderers with the pack ({@link Flywheel}).
 * Skipped when Flywheel is not installed (pseudo target, optional config).
 */
@Pseudo
@Mixin(targets = "dev.engine_room.flywheel.impl.FlwLibLinkImpl", remap = false)
abstract class FlywheelLibLinkMixin {
    @Inject(method = "isShaderPackInUse", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void antimatterShaders$packInUse(CallbackInfoReturnable<Boolean> cir) {
        if (Flywheel.answer()) {
            cir.setReturnValue(true);
        }
    }
}

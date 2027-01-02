package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.render.GeometryStage;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A pack's geometry stage goes into the program, also into Antimatter's copies of it. */
@Mixin(ShaderInstance.class)
abstract class ShaderInstanceStagesMixin {
    @Shadow
    public abstract int getId();

    @Inject(method = "attachToProgram", at = @At("TAIL"))
    private void antimatterShaders$geometry(CallbackInfo ci) {
        GeometryStage.attach(getId());
    }
}

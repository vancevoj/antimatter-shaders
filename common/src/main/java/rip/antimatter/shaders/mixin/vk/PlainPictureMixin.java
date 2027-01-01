package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Level;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.state.OptionsRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** With a pack the world is drawn in the classic order: improved transparency and improved fog are the pack's business. */
@Mixin(Options.class)
abstract class PlainPictureMixin {
    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void antimatterShaders$classic(OptionsRenderState state, CallbackInfo ci) {
        if (!Level.active()) return;
        state.improvedTransparency = false;
        state.improvedFog = false;
    }
}

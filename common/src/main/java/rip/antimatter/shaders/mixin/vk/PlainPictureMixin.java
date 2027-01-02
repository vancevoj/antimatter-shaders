package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Level;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** With a pack the world is drawn in the classic order: improved transparency and improved fog are the pack's business. */
@Mixin(GameRenderer.class)
abstract class PlainPictureMixin {
    @Inject(method = "extractOptions", at = @At("RETURN"))
    private void antimatterShaders$classic(CallbackInfo ci) {
        OptionsRenderState state = ((GameRenderer) (Object) this).gameRenderState().optionsRenderState;
        if (!Level.active()) return;
        state.improvedTransparency = false;
    }
}

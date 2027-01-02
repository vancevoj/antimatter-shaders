package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.OptionsRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** clouds=fast, fancy or off in shaders.properties stands in for the player's setting while the pack is on. */
@Mixin(GameRenderer.class)
abstract class OptionsStateMixin {
    @Inject(method = "extractOptions", at = @At("RETURN"))
    private void antimatterShaders$clouds(CallbackInfo ci) {
        OptionsRenderState state = ((GameRenderer) (Object) this).gameRenderState().optionsRenderState;
        String clouds = Shaders.clouds();
        if (clouds == null || state.cloudStatus == CloudStatus.OFF) return; // a player without clouds keeps none
        switch (clouds) {
            case "off", "none" -> state.cloudStatus = CloudStatus.OFF;
            case "fast" -> state.cloudStatus = CloudStatus.FAST;
            case "fancy" -> state.cloudStatus = CloudStatus.FANCY;
            default -> { }
        }
    }
}

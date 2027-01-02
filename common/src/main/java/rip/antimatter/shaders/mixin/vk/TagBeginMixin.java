package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Tags;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The game resolves both hands before extracting visible entities. Begin once so the pack
 * can identify the items while their render states are filled. */
@Mixin(LevelExtractor.class)
abstract class TagBeginMixin {
    @Inject(method = "extractPlayerState", at = @At("HEAD"))
    private void antimatterShaders$begin(Camera camera, DeltaTracker delta, float partial, PlayerRenderState out, CallbackInfo ci) {
        if (camera.isPanoramicMode()) Tags.end();
        else Tags.begin();
    }
}

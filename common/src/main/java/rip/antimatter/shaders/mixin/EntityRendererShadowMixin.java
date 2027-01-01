package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.render.Draw;
import net.minecraft.client.renderer.entity.EntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Name tags cast no shadow (the shadow entity pass skips them, as vanilla's text never reaches a shadow map).
 *
 * <p>Applied before Antimatter's own hooks (priority 1000): those gather name tags from the start of this method to its
 * end, and a start whose end is left out took everything drawn after it for a part of the name tag.
 */
@Mixin(value = EntityRenderer.class, priority = 900)
abstract class EntityRendererShadowMixin {
    @Inject(method = "renderNameTag", at = @At("HEAD"), cancellable = true)
    private void antimatterShaders$noTagInShadow(CallbackInfo ci) {
        if (Draw.phase == Draw.SHADOW) {
            ci.cancel();
        }
    }
}

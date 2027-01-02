package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.gui.NoticeView;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What happens to the shaders, over everything else of the game's interface. */
@Mixin(Hud.class)
abstract class NoticeMixin {
    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void amshaders$notice(GuiGraphicsExtractor g, net.minecraft.client.DeltaTracker delta, CallbackInfo ci) {
        NoticeView.draw(g);
    }
}

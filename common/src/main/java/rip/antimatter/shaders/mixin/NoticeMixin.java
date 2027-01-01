package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.gui.NoticeView;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What happens to the shaders, over everything else of the game's interface. */
@Mixin(Gui.class)
abstract class NoticeMixin {
    @Inject(method = "render", at = @At("TAIL"))
    private void amshaders$notice(GuiGraphics g, DeltaTracker delta, CallbackInfo ci) {
        NoticeView.draw(g);
    }
}

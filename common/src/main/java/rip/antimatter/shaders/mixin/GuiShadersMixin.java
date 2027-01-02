package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.Shaders;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** shaders.properties vignette=false: the pack draws its own (vanilla's darkens dark places a second time). */
@Mixin(Gui.class)
abstract class GuiShadersMixin {
    @Inject(method = "renderVignette", at = @At("HEAD"), cancellable = true, require = 0)
    private void antimatterShaders$vignette(GuiGraphics graphics, Entity entity, CallbackInfo ci) {
        if (Shaders.packFlagOff("vignette")) {
            ci.cancel();
        }
    }
}

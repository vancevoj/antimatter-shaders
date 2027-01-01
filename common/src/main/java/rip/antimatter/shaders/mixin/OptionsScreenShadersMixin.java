package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.AmShaders;
import rip.antimatter.shaders.gui.PackScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Older core versions only. "Shader Packs..." on the main Options screen: one full-width row under the grid of option screens. */
@Mixin(OptionsScreen.class)
abstract class OptionsScreenShadersMixin {
    @ModifyArg(method = "init", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/layouts/HeaderAndFooterLayout;addToContents(Lnet/minecraft/client/gui/layouts/LayoutElement;)Lnet/minecraft/client/gui/layouts/LayoutElement;"),
            require = 0)
    private LayoutElement antimatterShaders$packsRow(LayoutElement contents) {
        if (!AmShaders.integratedMenu() && contents instanceof GridLayout grid) {
            Screen self = (Screen) (Object) this;
            int[] n = {0};
            grid.visitChildren(c -> n[0]++);
            // the grid fills two columns row by row (vanilla: ten buttons, five rows): one more row across both
            grid.addChild(Button.builder(Component.translatable("antimatter_shaders.button"),
                    b -> Minecraft.getInstance().setScreen(new PackScreen(self))).width(308).build(), (n[0] + 1) / 2, 0, 1, 2);
        }
        return contents;
    }
}

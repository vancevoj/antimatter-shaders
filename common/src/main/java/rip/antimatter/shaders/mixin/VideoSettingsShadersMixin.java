package rip.antimatter.shaders.mixin;

import rip.antimatter.shaders.AmShaders;
import rip.antimatter.shaders.gui.PackScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Older core versions only. "Shader Packs..." as the first row of Video Settings, full width (where players look for it, as in other loaders). */
@Mixin(VideoSettingsScreen.class)
abstract class VideoSettingsShadersMixin extends OptionsSubScreen {
    private VideoSettingsShadersMixin(Screen lastScreen, Options options, Component title) {
        super(lastScreen, options, title);
    }

    @Inject(method = "addOptions", at = @At("HEAD"), require = 0)
    private void antimatterShaders$packsRow(CallbackInfo ci) {
        if (!AmShaders.integratedMenu() && list != null) {
            Screen self = this;
            list.addSmall(Button.builder(Component.translatable("antimatter_shaders.button"),
                    b -> Minecraft.getInstance().setScreen(new PackScreen(self))).width(310).build(), null);
        }
    }
}

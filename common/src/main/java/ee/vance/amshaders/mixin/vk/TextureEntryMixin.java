package ee.vance.amshaders.mixin.vk;

import ee.vance.amshaders.vk.Materials;
import net.minecraft.client.renderer.texture.TextureHandle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(targets = "net.minecraft.client.renderer.texture.TextureManager$Entry")
abstract class TextureEntryMixin implements Materials.Held {
    @Shadow private TextureHandle current;

    @Override
    public TextureHandle antimatterShaders$held() {
        return current;
    }
}

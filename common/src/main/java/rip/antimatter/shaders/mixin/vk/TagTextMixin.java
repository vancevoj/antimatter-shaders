package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Text remembers whose it is: a sign's, a text display's, or a name tag (what nobody claims). */
@Mixin(TextFeatureRenderer.Submit.class)
abstract class TagTextMixin implements Tags.Noted {
    @Unique private int antimatterShaders$bits;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void antimatterShaders$whose(CallbackInfo ci) {
        if (Tagging.tagger != null) antimatterShaders$bits = Tags.textBits();
    }

    @Override
    public int antimatterShaders$tag() {
        return antimatterShaders$bits;
    }

    @Override
    public void antimatterShaders$tag(int bits) {
        antimatterShaders$bits = bits;
    }
}

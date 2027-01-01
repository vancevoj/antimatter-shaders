package rip.antimatter.shaders.mixin.vk;

import com.mojang.blaze3d.vertex.PoseStack;
import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** An item knows its id in the pack, and what it notes down is the item's. */
@Mixin(ItemStackRenderState.class)
abstract class TagItemMixin implements Tags.Noted {
    @Unique private int antimatterShaders$item;

    @Override
    public int antimatterShaders$tag() {
        return antimatterShaders$item;
    }

    @Override
    public void antimatterShaders$tag(int id) {
        antimatterShaders$item = id;
    }

    @Inject(method = "clear", at = @At("RETURN"))
    private void antimatterShaders$clear(CallbackInfo ci) {
        antimatterShaders$item = 0;
    }

    @Inject(method = "submit", at = @At("HEAD"))
    private void antimatterShaders$enter(PoseStack poses, SubmitNodeCollector out, int light, int overlay, int outline, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.item(antimatterShaders$item);
    }

    @Inject(method = "submit", at = @At("RETURN"))
    private void antimatterShaders$leave(PoseStack poses, SubmitNodeCollector out, int light, int overlay, int outline, CallbackInfo ci) {
        if (Tagging.tagger != null) Tags.leave();
    }
}

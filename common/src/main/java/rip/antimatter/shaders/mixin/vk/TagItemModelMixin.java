package rip.antimatter.shaders.mixin.vk;

import rip.antimatter.shaders.vk.Tags;
import rip.antimatter.modern.Tagging;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Which item a drawable item was made from. */
@Mixin(ItemModelResolver.class)
abstract class TagItemModelMixin {
    @Inject(method = "updateForTopItem", at = @At("RETURN"))
    private void antimatterShaders$item(ItemStackRenderState out, ItemStack item, ItemDisplayContext context, Level level, ItemOwner owner, int seed, CallbackInfo ci) {
        if (Tagging.tagger != null) ((Tags.Noted) out).antimatterShaders$tag(Tags.item(item));
    }
}
